package uz.yuzplus.finance.payment;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Date;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.finance.ReceiptAdvances;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.ClientRequests;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;
import uz.yuzplus.shared.text.NumberList;

/**
 * Avansni hisobga olish — AH (SPEC 7): kontragentning taqsimlanmagan to'lovi (avans) eng eski qarzlariga yopiladi. Bitta
 * tranzaksiyada: har qator uchun qarz jurnaliga ikki yozuv (avans hujjatiga +x, qarz hujjatiga −x), qatorlar, audit. Saldo
 * o'zgarmaydi, faqat qaysi hujjat ochiqligi o'zgaradi. Kontragent bo'yicha advisory lock (MT/YT bilan bir xil kalit).
 */
@Service
class AdvanceOffsets implements ReceiptAdvances {

    static final String DOC_TYPE = "AH";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    record OffsetRequest(@NotNull(message = "{validation.required}") Long branchId,
            @NotNull(message = "{validation.required}") Long counterpartyId,
            @Schema(nullable = true, description = "Eng ko'pi bilan shu summa; bo'sh — butun avans") @Size(max = 24) String amount,
            @Schema(nullable = true) @Size(max = 500) String note,
            @Schema(nullable = true, description = "Qo'lda taqsimot (prototip AdvanceDoc): qaysi qarz hujjatiga qancha; bo'sh — eng eskisidan")
            @Size(max = 200) List<@Valid Allocation> allocations,
            @Schema(nullable = true, description = "Takroriy yuborishdan himoya: forma ochilganda yaratilgan kalit — shu kalit bilan hujjat bor "
                    + "boʻlsa, yangisi yaratilmaydi, mavjudi qaytadi") UUID clientRequestId) {}

    /** Qarz hujjatiga hisoblanadigan summa (qo'lda taqsimot). */
    record Allocation(@NotNull(message = "{validation.required}") @Size(max = 8) String docType,
            @NotNull(message = "{validation.required}") Long docId,
            @NotNull(message = "{validation.required}") @Size(max = 24) String amount) {}

    record OffsetLine(String advanceDocNumber, String debtDocType, long debtDocId, String debtDocNumber, String amount) {}

    record OffsetPreview(String advance, String debt, String available, List<OffsetLine> lines) {}

    record Offset(long id, String number, long branchId, long counterpartyId, String counterparty, Side side, LocalDate offsetDate, String amount,
            @Schema(nullable = true) String note, String status, String createdBy, Instant createdAt, @Schema(nullable = true) String cancelReason,
            List<OffsetLine> lines,
            @Schema(nullable = true) String cancelledBy,
            @Schema(nullable = true) Instant cancelledAt) {}

    private final JdbcClient jdbc;
    private final PartyLedger parties;
    private final DocumentSequenceService numbers;
    private final AuditLog audit;
    private final Clock clock;
    private final ClientZoneScope zoneScope;
    private final ClientRequests clientRequests;

    AdvanceOffsets(JdbcClient jdbc, PartyLedger parties, DocumentSequenceService numbers, AuditLog audit, Clock clock, ClientZoneScope zoneScope,
            ClientRequests clientRequests) {
        this.jdbc = jdbc;
        this.parties = parties;
        this.numbers = numbers;
        this.audit = audit;
        this.clock = clock;
        this.zoneScope = zoneScope;
        this.clientRequests = clientRequests;
    }

    /** OK2: zona cheklovi faqat mijoz tomoniga (YB — oʻzgarishsiz). */
    private boolean zoneVisible(Side side, long counterpartyId) {
        return side != Side.CUSTOMER || zoneScope.visible(counterpartyId);
    }

    private void checkZone(Side side, long counterpartyId) {
        if (!zoneVisible(side, counterpartyId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    private List<Offsetter.Line> plan(Side side, long branchId, long counterpartyId, Money cap) {
        List<Allocator.Doc> docs = parties.openDocs(branchId, counterpartyId, side).stream()
                .map(d -> new Allocator.Doc(d.type(), d.id(), d.number(), d.open()))
                .toList();
        return Offsetter.plan(docs, cap);
    }

    private static OffsetLine view(Offsetter.Line l) {
        return new OffsetLine(l.advance().number(), l.debt().type(), l.debt().id(), l.debt().number(), l.amount().toString());
    }

    private void checkBranch(Actor actor, long branchId) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    @Transactional(readOnly = true)
    OffsetPreview preview(Actor actor, Side side, long branchId, long counterpartyId) {
        checkBranch(actor, branchId);
        checkZone(side, counterpartyId);
        Money advance = Money.ZERO;
        Money debt = Money.ZERO;
        for (PartyLedger.OpenDoc d : parties.openDocs(branchId, counterpartyId, side)) {
            if (d.open().isNegative()) {
                advance = advance.minus(d.open());
            } else {
                debt = debt.plus(d.open());
            }
        }
        List<Offsetter.Line> lines = plan(side, branchId, counterpartyId, null);
        return new OffsetPreview(advance.toString(), debt.toString(), Offsetter.total(lines).toString(), lines.stream().map(AdvanceOffsets::view).toList());
    }

    @Transactional
    long create(Actor actor, Side side, OffsetRequest r) {
        checkBranch(actor, r.branchId());
        checkZone(side, r.counterpartyId());
        Money cap = null;
        if (r.amount() != null && !r.amount().isBlank()) {
            try {
                cap = Money.parseInput(r.amount()).orElseThrow();
            } catch (RuntimeException e) {
                throw YuzplusException.badRequest("payment.amountInvalid");
            }
            if (!cap.isPositive()) {
                throw YuzplusException.badRequest("payment.amountInvalid");
            }
        }
        boolean manual = r.allocations() != null && !r.allocations().isEmpty();
        Map<String, Money> wanted = new java.util.LinkedHashMap<>();
        if (manual) {
            for (Allocation al : r.allocations()) {
                Money m;
                try {
                    m = Money.parseInput(al.amount()).orElseThrow();
                } catch (RuntimeException e) {
                    throw YuzplusException.badRequest("payment.amountInvalid");
                }
                if (m.isNegative()) {
                    throw YuzplusException.badRequest("payment.amountInvalid");
                }
                if (m.isPositive()) {
                    wanted.merge(al.docType() + ":" + al.docId(), m, Money::plus);
                }
            }
        }
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        String terms = r.clientRequestId() == null ? null : terms(cap, manual, wanted);
        // Takror (javob yoʻqolgan) — oʻsha AH, avans ikki marta hisobga olinmaydi
        Optional<Long> again = clientRequests.replay(ClientRequests.Doc.ADVANCE_OFFSET, r.clientRequestId(), actor.employeeId(),
                ClientRequests.fields("branch_id", r.branchId(), "counterparty_id", r.counterpartyId(), "side", side.name(),
                        "client_request_terms", terms, "note", ClientRequests.exact(note)));
        if (again.isPresent()) {
            return again.get();
        }
        parties.lockParty(r.branchId(), r.counterpartyId(), side);
        List<Offsetter.Line> lines;
        if (manual) {
            List<Allocator.Doc> docs = parties.openDocs(r.branchId(), r.counterpartyId(), side).stream()
                    .map(d -> new Allocator.Doc(d.type(), d.id(), d.number(), d.open()))
                    .toList();
            List<Allocator.Doc> restricted;
            try {
                restricted = Offsetter.restrict(docs, wanted);
            } catch (IllegalArgumentException e) {
                throw YuzplusException.badRequest(e.getMessage());
            }
            lines = Offsetter.plan(restricted, cap);
            if (Offsetter.total(lines).compareTo(wanted.values().stream().reduce(Money.ZERO, Money::plus)) != 0) {
                throw YuzplusException.badRequest("advance.overAdvance");
            }
        } else {
            lines = plan(side, r.branchId(), r.counterpartyId(), cap);
        }
        if (lines.isEmpty()) {
            throw YuzplusException.conflict("advance.nothing");
        }
        return write(actor, side, r.branchId(), r.counterpartyId(), lines, note, r.clientRequestId(), terms);
    }

    /** AH hujjati, qatorlari va jurnal yozuvlari. Chaqiruvchi {@link PartyLedger#lockParty} ni olgan, {@code lines} boʻsh emas. */
    private long write(Actor actor, Side side, long branchId, long counterpartyId, List<Offsetter.Line> lines, String note, UUID clientRequestId,
            String terms) {
        Money total = Offsetter.total(lines);
        String branchCode = jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", branchId).query(String.class).single();
        String number = numbers.next(DocumentPrefix.AH, branchCode).toString();
        long id = jdbc.sql("""
                INSERT INTO advance_offset (number, branch_id, counterparty_id, side, offset_date, amount, note, created_by, client_request_id,
                                            client_request_terms)
                VALUES (:n, :b, :c, :s, :d, :a, :note, :by, :crid, :terms) RETURNING id""")
                .param("crid", clientRequestId)
                .param("terms", terms)
                .param("n", number)
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .param("d", Date.valueOf(LocalDate.now(clock.withZone(TASHKENT))))
                .param("a", total.amount())
                .param("note", note)
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        PartyLedger.DocRef self = new PartyLedger.DocRef(DOC_TYPE, id, number);
        for (Offsetter.Line l : lines) {
            Allocator.Doc a = l.advance();
            Allocator.Doc d = l.debt();
            parties.record(self, branchId, counterpartyId, side, l.amount(), null, "Avans " + a.number() + " → " + d.number(),
                    new PartyLedger.DocRef(a.type(), a.id(), a.number()));
            parties.record(self, branchId, counterpartyId, side, Money.ZERO.minus(l.amount()), null, "Avansdan: " + a.number(),
                    new PartyLedger.DocRef(d.type(), d.id(), d.number()));
            jdbc.sql("""
                    INSERT INTO advance_offset_line (offset_id, advance_doc_type, advance_doc_id, advance_doc_number, debt_doc_type, debt_doc_id,
                                                     debt_doc_number, amount)
                    VALUES (:o, :at, :ai, :an, :dt, :di, :dn, :a)""")
                    .param("o", id)
                    .param("at", a.type())
                    .param("ai", a.id())
                    .param("an", a.number())
                    .param("dt", d.type())
                    .param("di", d.id())
                    .param("dn", d.number())
                    .param("a", l.amount().amount())
                    .update();
        }
        audit.record(AuditEntry.of("advance.offset.create", "advance_offset", id)
                .change(null, Map.of("number", number, "amount", total.toString(), "lines", lines.size())));
        return id;
    }

    /** Kirim oʻtkazilganda avtomatik yozilgan AH belgisi ({@code client_request_terms}; kalitsiz — qoʻlda AH shartlari bilan toʻqnashmaydi). */
    private static String autoTerms(PartyLedger.DocRef receipt) {
        return "AUTO " + receipt.type() + ":" + receipt.id();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void settle(Actor actor, PartyLedger.DocRef receipt, long branchId, long supplierId) {
        parties.lockParty(branchId, supplierId, Side.SUPPLIER);
        List<Allocator.Doc> docs = parties.openDocs(branchId, supplierId, Side.SUPPLIER).stream()
                .filter(d -> d.open().isNegative() || (d.type().equals(receipt.type()) && d.id() == receipt.id()))
                .map(d -> new Allocator.Doc(d.type(), d.id(), d.number(), d.open()))
                .toList();
        List<Offsetter.Line> lines = Offsetter.plan(docs, null);
        if (!lines.isEmpty()) {
            write(actor, Side.SUPPLIER, branchId, supplierId, lines, "Oldindan toʻlangan kirim " + receipt.number(), null, autoTerms(receipt));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Money openAdvance(long branchId, long supplierId) {
        Money advance = Money.ZERO;
        for (PartyLedger.OpenDoc d : parties.openDocs(branchId, supplierId, Side.SUPPLIER)) {
            if (d.open().isNegative()) {
                advance = advance.minus(d.open());
            }
        }
        return advance;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Actor actor, PartyLedger.DocRef receipt, long branchId, long supplierId) {
        // Sarlavha qulfi (cancel bilan bir xil tartib: AH qatori → kontragent qulfi; id boʻyicha — oʻzaro kutib qolmaydi). Parallel bekor
        // qilishda kutgan soʻrov qatorni qayta oʻqiydi: allaqachon CANCELLED boʻlsa tanlanmaydi — avans ikki marta qaytarilmaydi.
        jdbc.sql("""
                SELECT id FROM advance_offset
                WHERE branch_id = :b AND counterparty_id = :c AND side = 'SUPPLIER' AND status = 'POSTED' AND client_request_id IS NULL
                  AND client_request_terms = :t
                ORDER BY id FOR UPDATE""")
                .param("b", branchId)
                .param("c", supplierId)
                .param("t", autoTerms(receipt))
                .query(Long.class)
                .list()
                .forEach(id -> cancel(actor, id, "Kirim bekor qilindi: " + receipt.number()));
    }

    /** Soʻralgan shart bir xil koʻrinishda: «koʻpi bilan» summa (yoʻq — «*») va qoʻlda taqsimot (hujjat tartibidan qatʼi nazar). */
    private static String terms(Money cap, boolean manual, Map<String, Money> wanted) {
        return (cap == null ? "*" : cap.toString()) + (manual ? " " + new TreeMap<>(wanted) : "");
    }

    @Transactional
    void cancel(Actor actor, long id, String reason) {
        record H(String number, long branchId, long counterpartyId, Side side, String status) {}
        H h = jdbc.sql("SELECT number, branch_id, counterparty_id, side, status FROM advance_offset WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new H(rs.getString("number"), rs.getLong("branch_id"), rs.getLong("counterparty_id"), Side.valueOf(rs.getString("side")),
                        rs.getString("status")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()) && zoneVisible(x.side(), x.counterpartyId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if ("CANCELLED".equals(h.status())) {
            throw YuzplusException.conflict("payment.alreadyCancelled");
        }
        String why = reason.strip();
        parties.lockParty(h.branchId(), h.counterpartyId(), h.side());
        requireDebtDocsUnused(id, h.branchId(), h.counterpartyId(), h.side());
        PartyLedger.DocRef self = new PartyLedger.DocRef(DOC_TYPE, id, h.number());
        record Back(String type, long docId, String number, Money amount) {}
        jdbc.sql("""
                SELECT applies_doc_type, applies_doc_id, min(doc_number) AS n, sum(amount) AS amt FROM party_ledger
                WHERE doc_type = :t AND doc_id = :i GROUP BY applies_doc_type, applies_doc_id HAVING sum(amount) <> 0""")
                .param("t", DOC_TYPE)
                .param("i", id)
                .query((rs, n) -> new Back(rs.getString("applies_doc_type"), rs.getLong("applies_doc_id"), rs.getString("n"),
                        new Money(rs.getBigDecimal("amt"))))
                .list()
                .forEach(b -> parties.record(self, h.branchId(), h.counterpartyId(), h.side(), Money.ZERO.minus(b.amount()), null, "Bekor: " + why,
                        new PartyLedger.DocRef(b.type(), b.docId(), appliedNumber(id, b.type(), b.docId()))));
        jdbc.sql("""
                UPDATE advance_offset SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r, version = version + 1
                WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("advance.offset.cancel", "advance_offset", id).change(Map.of("status", "POSTED"), Map.of("status", "CANCELLED"))
                .withReason(why));
    }

    /**
     * Avansi faol AH da ishlatilgan toʻlov (MT/YT) bekor qilinmaydi: aks holda AH qolib, sotuv/kirim toʻlangan koʻrinardi. Bilvosita ham:
     * toʻlov taqsimlangan hujjat (masalan, toʻlangan va qaytarilgan sotuv) avansi AH da ishlatilgan boʻlsa. Chaqiruvchi
     * {@link PartyLedger#lockParty} ni OLDIN oladi — AH yaratish va bekor qilish xuddi shu qulfda, poyga yoʻq. Faqat toʻlovning oʻz filiali,
     * kontragenti va tomoni: bitta BQ da koʻp kontragent bor, begona AH toʻsmaydi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void requireAdvanceUnused(String paymentType, long paymentId, long branchId, long counterpartyId, Side side) {
        List<String> used = jdbc.sql("""
                SELECT o.number FROM advance_offset o
                WHERE o.status = 'POSTED' AND o.branch_id = :b AND o.counterparty_id = :c AND o.side = :s AND EXISTS (
                    SELECT 1 FROM advance_offset_line l WHERE l.offset_id = o.id
                       AND ((l.advance_doc_type = :t AND l.advance_doc_id = :i)
                            OR (l.advance_doc_type, l.advance_doc_id) IN (
                                SELECT p.applies_doc_type, p.applies_doc_id FROM party_ledger p
                                WHERE p.doc_type = :t AND p.doc_id = :i AND p.applies_doc_type IS NOT NULL
                                   AND p.branch_id = :b AND p.counterparty_id = :c AND p.side = :s
                                GROUP BY p.applies_doc_type, p.applies_doc_id HAVING sum(p.amount) <> 0)))
                ORDER BY o.id""")
                .param("t", paymentType)
                .param("i", paymentId)
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .query(String.class)
                .list();
        if (!used.isEmpty()) {
            throw YuzplusException.conflict("payment.advanceUsed", NumberList.of(used));
        }
    }

    /**
     * Shu AH yopgan qarz hujjati keyin avansga aylanib (masalan, sotuv qaytarilgan), keyingi faol AH da ishlatilgan boʻlsa — avval keyingisi
     * bekor qilinadi. Faqat keyingi (id katta; id qulf ostida beriladi) AH: oldingisi bunga bogʻliq emas va ikkalasi bir-birini toʻsib qolmaydi.
     * Avans tomoni tekshirilmaydi — bitta toʻlovdan ikki mustaqil AH alohida bekor boʻladi.
     */
    private void requireDebtDocsUnused(long id, long branchId, long counterpartyId, Side side) {
        List<String> later = jdbc.sql("""
                SELECT o.number FROM advance_offset o
                WHERE o.status = 'POSTED' AND o.id > :id AND o.branch_id = :b AND o.counterparty_id = :c AND o.side = :s AND EXISTS (
                    SELECT 1 FROM advance_offset_line l JOIN advance_offset_line mine
                        ON mine.debt_doc_type = l.advance_doc_type AND mine.debt_doc_id = l.advance_doc_id
                    WHERE l.offset_id = o.id AND mine.offset_id = :id)
                ORDER BY o.id""")
                .param("id", id)
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .query(String.class)
                .list();
        if (!later.isEmpty()) {
            throw YuzplusException.conflict("advance.usedLater", NumberList.of(later));
        }
    }

    private String appliedNumber(long offsetId, String type, long docId) {
        return jdbc.sql("""
                SELECT min(n) FROM (
                  SELECT advance_doc_number AS n FROM advance_offset_line WHERE offset_id = :o AND advance_doc_type = :t AND advance_doc_id = :d
                  UNION ALL
                  SELECT debt_doc_number FROM advance_offset_line WHERE offset_id = :o AND debt_doc_type = :t AND debt_doc_id = :d) x""")
                .param("o", offsetId)
                .param("t", type)
                .param("d", docId)
                .query(String.class)
                .single();
    }

    // ===== O'qish =====

    private List<OffsetLine> lines(long id) {
        return jdbc.sql("""
                SELECT advance_doc_number, debt_doc_type, debt_doc_id, debt_doc_number, amount FROM advance_offset_line WHERE offset_id = :o ORDER BY id""")
                .param("o", id)
                .query((rs, n) -> new OffsetLine(rs.getString("advance_doc_number"), rs.getString("debt_doc_type"), rs.getLong("debt_doc_id"),
                        rs.getString("debt_doc_number"), new Money(rs.getBigDecimal("amount")).toString()))
                .list();
    }

    private static final String SELECT = """
            SELECT o.id, o.number, o.branch_id, o.counterparty_id, c.name AS counterparty, o.side, o.offset_date, o.amount, o.note, o.status,
                   e.full_name AS created_by, o.created_at, o.cancel_reason, ce.full_name AS cancelled_by, o.cancelled_at
            FROM advance_offset o JOIN counterparty c ON c.id = o.counterparty_id JOIN employee e ON e.id = o.created_by
            LEFT JOIN employee ce ON ce.id = o.cancelled_by""";

    private record Row(long id, String number, long branchId, long counterpartyId, String counterparty, Side side, LocalDate date, String amount,
            String note, String status, String createdBy, Instant createdAt, String cancelReason, String cancelledBy, Instant cancelledAt) {

        Offset with(List<OffsetLine> lines) {
            return new Offset(id, number, branchId, counterpartyId, counterparty, side, date, amount, note, status, createdBy, createdAt, cancelReason, lines,
                    cancelledBy, cancelledAt);
        }
    }

    private static Row row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Row(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("counterparty_id"), rs.getString("counterparty"),
                Side.valueOf(rs.getString("side")), rs.getDate("offset_date").toLocalDate(), new Money(rs.getBigDecimal("amount")).toString(),
                rs.getString("note"), rs.getString("status"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("cancel_reason"), rs.getString("cancelled_by"),
                rs.getTimestamp("cancelled_at") == null ? null : rs.getTimestamp("cancelled_at").toInstant());
    }

    @Transactional(readOnly = true)
    List<Offset> list(Actor actor, Side side, Long branchId) {
        Long zoneOp = side == Side.CUSTOMER ? zoneScope.restrictedOperator().orElse(null) : null;
        String zone = zoneOp == null ? "" : " AND " + ClientZoneScope.predicate("o.counterparty_id");
        return jdbc.sql(SELECT + " WHERE o.side = :s AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)" + zone
                        + " ORDER BY o.offset_date DESC, o.id DESC LIMIT 300")
                .param("s", side.name())
                .param("b", branchId)
                .param(ClientZoneScope.PARAM, zoneOp)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? row(rs) : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .map(r -> r.with(lines(r.id())))
                .toList();
    }

    @Transactional(readOnly = true)
    Offset find(Actor actor, long id) {
        return jdbc.sql(SELECT + " WHERE o.id = :id")
                .param("id", id)
                .query((rs, n) -> row(rs))
                .optional()
                .filter(r -> actor.canAccessBranch(r.branchId()) && zoneVisible(r.side(), r.counterpartyId()))
                .map(r -> r.with(lines(r.id())))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }
}
