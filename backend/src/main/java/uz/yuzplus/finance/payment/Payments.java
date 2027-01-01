package uz.yuzplus.finance.payment;

import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CashierGuard;
import uz.yuzplus.finance.CustomerPayments;
import uz.yuzplus.finance.MoneyLedger;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.finance.account.Accounts;
import uz.yuzplus.finance.payment.PaymentModels.PaymentAllocation;
import uz.yuzplus.finance.payment.PaymentModels.PaymentAllocationRequest;
import uz.yuzplus.finance.payment.PaymentModels.BankRefs;
import uz.yuzplus.finance.payment.PaymentModels.LastPayment;
import uz.yuzplus.finance.payment.PaymentModels.OpenDocView;
import uz.yuzplus.finance.payment.PaymentModels.DocPayment;
import uz.yuzplus.finance.payment.PaymentModels.DocPaymentLine;
import uz.yuzplus.finance.payment.PaymentModels.OpenDocs;
import uz.yuzplus.finance.payment.PaymentModels.PaymentDetail;
import uz.yuzplus.finance.payment.PaymentModels.PaymentRequest;
import uz.yuzplus.finance.payment.PaymentModels.PaymentSource;
import uz.yuzplus.finance.payment.PaymentModels.PaymentStatus;
import uz.yuzplus.finance.payment.PaymentModels.PaymentSummary;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.ClientRequests;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * Mijozdan to'lov — MT (SPEC 5.5): Qoralama → O'tkazilgan → Bekor qilingan. O'tkazish bitta tranzaksiyada: taqsimot (eng eski
 * qarzdan yoki qo'lda), qarz jurnali (har taqsimot — o'z hujjatiga, ortig'i — avans), pul jurnali (hisob qoldig'i), audit.
 * Bir mijozning to'lovlari parallel o'tkazilmaydi (advisory lock) — bitta qarz ikki marta yopilmaydi.
 */
@Service
class Payments implements CustomerPayments {

    static final String DOC_TYPE = "MT";
    private static final String SALE_DOC = "SV";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final ClientRequests clientRequests;
    private final PartyLedger parties;
    private final MoneyLedger money;
    private final AdvanceOffsets offsets;
    private final Accounts accounts;
    private final CashierGuard cashiers;
    private final DocumentSequenceService numbers;
    private final AuditLog audit;
    private final Clock clock;
    private final ClientZoneScope zoneScope;

    Payments(JdbcClient jdbc, PartyLedger parties, MoneyLedger money, Accounts accounts, CashierGuard cashiers, DocumentSequenceService numbers, AuditLog audit,
            Clock clock, ClientZoneScope zoneScope, ClientRequests clientRequests, AdvanceOffsets offsets) {
        this.offsets = offsets;
        this.zoneScope = zoneScope;
        this.clientRequests = clientRequests;
        this.jdbc = jdbc;
        this.parties = parties;
        this.money = money;
        this.accounts = accounts;
        this.cashiers = cashiers;
        this.numbers = numbers;
        this.audit = audit;
        this.clock = clock;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    // ===== Ochiq qarzlar =====

    /** Mijoz hujjati (masalan, SV) bo'yicha to'lov holati: summa, yopilgan, ochiq qism, muddat va taqsimlangan MT lar. */
    @Transactional(readOnly = true)
    DocPayment docPayment(Actor actor, String docType, long docId) {
        record Own(long branchId, long customerId, java.math.BigDecimal total, LocalDate due) {}
        Own own = jdbc.sql("""
                SELECT min(branch_id) AS branch_id, min(counterparty_id) AS customer_id, coalesce(sum(amount), 0) AS total, min(due_date) AS due
                FROM party_ledger
                WHERE doc_type = :t AND doc_id = :d AND applies_doc_type IS NULL AND side = 'CUSTOMER'""")
                .param("t", docType)
                .param("d", docId)
                .query((rs, n) -> new Own(rs.getLong("branch_id"), rs.getLong("customer_id"), rs.getBigDecimal("total"),
                        rs.getDate("due") == null ? null : rs.getDate("due").toLocalDate()))
                .single();
        if (own.branchId() == 0 || !actor.canAccessBranch(own.branchId()) || !docVisible(docType, docId, own.customerId())) {
            throw YuzplusException.notFound("error.notFound");
        }
        Money total = new Money(own.total());
        Money open = parties.docOpen(docType, docId);
        LocalDate today = today();
        int overdue = open.isPositive() && own.due() != null && own.due().isBefore(today)
                ? (int) java.time.temporal.ChronoUnit.DAYS.between(own.due(), today) : 0;
        List<DocPaymentLine> lines = jdbc.sql("""
                SELECT p.id, p.number, p.payment_date, a.name AS account, sum(al.amount) AS amount
                FROM customer_payment_alloc al JOIN customer_payment p ON p.id = al.payment_id JOIN money_account a ON a.id = p.account_id
                WHERE al.doc_type = :t AND al.doc_id = :d AND p.status = 'POSTED'
                GROUP BY p.id, p.number, p.payment_date, a.name ORDER BY p.payment_date, p.id""")
                .param("t", docType)
                .param("d", docId)
                .query((rs, n) -> new DocPaymentLine(rs.getLong("id"), rs.getString("number"), rs.getDate("payment_date").toLocalDate(),
                        rs.getString("account"), new Money(rs.getBigDecimal("amount")).toString()))
                .list();
        return new DocPayment(total.toString(), total.minus(open).toString(), open.toString(), own.due(), overdue, lines);
    }

    /**
     * OK2: hujjat joriy xodimga koʻrinadimi — mijozi operator zonasida; sotuv (SV) uchun buyurtmani operatorning oʻzi yaratgan boʻlsa ham.
     */
    private boolean docVisible(String docType, long docId, long customerId) {
        if (zoneScope.restrictedOperator().isEmpty()) {
            return true;
        }
        if (SALE_DOC.equals(docType)) {
            long createdBy = jdbc.sql("SELECT o.created_by FROM sale s JOIN sales_order o ON o.id = s.order_id WHERE s.id = :d")
                    .param("d", docId).query(Long.class).optional().orElse(-1L);
            return zoneScope.orderVisible(customerId, createdBy);
        }
        return zoneScope.visible(customerId);
    }

    /** Hujjat tarixi — audit jurnalidan (eng eskisi birinchi). Kirish huquqi — controllerda {@code find} bilan tekshiriladi. */
    @Transactional(readOnly = true)
    List<PaymentModels.PaymentHistoryEvent> history(long id) {
        return jdbc.sql("""
                SELECT a.occurred_at, e.full_name AS employee, a.action, a.reason
                FROM audit_log a LEFT JOIN employee e ON e.id = a.employee_id
                WHERE a.entity_type = 'customer_payment' AND a.entity_id = :id
                ORDER BY a.occurred_at, a.id""")
                .param("id", String.valueOf(id))
                .query((rs, n) -> new PaymentModels.PaymentHistoryEvent(rs.getTimestamp("occurred_at").toInstant(), rs.getString("employee"),
                        rs.getString("action"), rs.getString("reason")))
                .list();
    }

    @Transactional(readOnly = true)
    OpenDocs openDocs(Actor actor, long branchId, long customerId) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        LocalDate today = today();
        Money debt = Money.ZERO;
        Money advance = Money.ZERO;
        List<OpenDocView> docs = new ArrayList<>();
        for (PartyLedger.OpenDoc d : parties.openDocs(branchId, customerId, Side.CUSTOMER)) {
            debt = debt.plus(d.open());
            if (d.open().isNegative()) {
                advance = advance.minus(d.open());
                continue;
            }
            int overdue = d.dueDate() != null && d.dueDate().isBefore(today)
                    ? (int) java.time.temporal.ChronoUnit.DAYS.between(d.dueDate(), today) : 0;
            docs.add(new OpenDocView(d.type(), d.id(), d.number(), d.date(), d.dueDate(), d.open().toString(), overdue,
                    d.total().toString(), d.returned().toString(), d.paid().toString(), null));
        }
        LastPayment last = jdbc.sql("""
                SELECT id, number, payment_date, amount FROM customer_payment
                WHERE branch_id = :b AND customer_id = :c AND status = 'POSTED' ORDER BY payment_date DESC, id DESC LIMIT 1""")
                .param("b", branchId)
                .param("c", customerId)
                .query((rs, n) -> new LastPayment(rs.getLong("id"), rs.getString("number"), rs.getDate("payment_date").toLocalDate(),
                        new Money(rs.getBigDecimal("amount")).toString()))
                .optional().orElse(null);
        return new OpenDocs(debt.toString(), advance.toString(), docs, last);
    }

    // ===== Qoralama =====

    private record Checked(long branchId, long customerId, long accountId, LocalDate date, Money amount, String note, BankRefs refs) {}

    private Checked check(Actor actor, PaymentRequest r) {
        if (!actor.canAccessBranch(r.branchId())) {
            throw YuzplusException.notFound("error.notFound");
        }
        zoneScope.requireVisible(r.customerId()); // OK2: yozuvdan oldin
        boolean customer = jdbc.sql("SELECT EXISTS (SELECT 1 FROM counterparty WHERE id = :c AND is_customer)")
                .param("c", r.customerId()).query(Boolean.class).single();
        if (!customer) {
            throw YuzplusException.badRequest("payment.customerUnknown");
        }
        Accounts.Account acc = accounts.find(r.accountId())
                .filter(a -> a.branchId() == r.branchId() && a.active())
                .orElseThrow(() -> YuzplusException.badRequest("payment.accountUnknown"));
        cashiers.check(acc.id());
        Money amount;
        try {
            amount = Money.parseInput(r.amount()).orElseThrow();
        } catch (RuntimeException e) {
            throw YuzplusException.badRequest("payment.amountInvalid");
        }
        if (!amount.isPositive()) {
            throw YuzplusException.badRequest("payment.amountInvalid");
        }
        LocalDate date = r.paymentDate() == null ? today() : r.paymentDate();
        if (date.isAfter(today())) {
            throw YuzplusException.badRequest("payment.dateFuture");
        }
        PaymentDateFloor.check(jdbc, r.branchId(), "CUSTOMER_DEBT", date);
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        return new Checked(r.branchId(), r.customerId(), acc.id(), date, amount, note, BankRefs.of(r.payOrderNo(), r.bankDate(), r.checkNo()));
    }

    @Transactional
    long create(Actor actor, PaymentRequest r) {
        // Takror (javob yoʻqolgan) — oʻsha qoralama, yangisi yaratilmaydi
        Optional<Long> again = clientRequests.replay(ClientRequests.Doc.CUSTOMER_PAYMENT, r.clientRequestId(), actor.employeeId(),
                BankRefs.withNote(ClientRequests.fields("branch_id", r.branchId(), "customer_id", r.customerId(), "account_id", r.accountId(),
                        "amount", ClientRequests.amount(r.amount()), "payment_date", r.paymentDate()),
                        BankRefs.of(r.payOrderNo(), r.bankDate(), r.checkNo()), r.note()));
        if (again.isPresent()) {
            return again.get();
        }
        return insert(actor, check(actor, r), PaymentSource.MANUAL, null, r.clientRequestId());
    }

    private long insert(Actor actor, Checked c, PaymentSource source, String sourceRef) {
        return insert(actor, c, source, sourceRef, null);
    }

    private long insert(Actor actor, Checked c, PaymentSource source, String sourceRef, UUID clientRequestId) {
        String branchCode = jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", c.branchId()).query(String.class).single();
        String number = numbers.next(DocumentPrefix.MT, branchCode).toString();
        long id = jdbc.sql("""
                INSERT INTO customer_payment (number, branch_id, customer_id, account_id, payment_date, amount, source, source_ref, note, created_by,
                                              pay_order_no, bank_date, check_no, client_request_id)
                VALUES (:n, :b, :c, :a, :d, :amt, :src, :ref, :note, :by, :pon, :bd, :chk, :crid) RETURNING id""")
                .param("crid", clientRequestId)
                .param("pon", c.refs().payOrderNo())
                .param("bd", c.refs().bankDate() == null ? null : Date.valueOf(c.refs().bankDate()))
                .param("chk", c.refs().checkNo())
                .param("n", number)
                .param("b", c.branchId())
                .param("c", c.customerId())
                .param("a", c.accountId())
                .param("d", Date.valueOf(c.date()))
                .param("amt", c.amount().amount())
                .param("src", source.name())
                .param("ref", sourceRef)
                .param("note", c.note())
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        audit.record(AuditEntry.of("payment.create", "customer_payment", id).change(null, Map.of("number", number, "amount", c.amount().toString())));
        return id;
    }

    private record Head(long id, String number, long branchId, long customerId, long accountId, LocalDate date, Money amount, PaymentStatus status,
            long version) {}

    private Head lock(Actor actor, long id) {
        return jdbc.sql("""
                SELECT id, number, branch_id, customer_id, account_id, payment_date, amount, status, version FROM customer_payment
                WHERE id = :id FOR UPDATE""")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("customer_id"),
                        rs.getLong("account_id"), rs.getDate("payment_date").toLocalDate(), new Money(rs.getBigDecimal("amount")),
                        PaymentStatus.valueOf(rs.getString("status")), rs.getLong("version")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** OK2: qulflab, mijoz operator zonasida boʻlmasa — 404 (hech narsa yozilmaydi). */
    private Head lockVisible(Actor actor, long id) {
        Head h = lock(actor, id);
        zoneScope.requireVisible(h.customerId());
        return h;
    }

    @Transactional
    void update(Actor actor, long id, PaymentRequest r) {
        Head h = lockVisible(actor, id);
        if (h.status() != PaymentStatus.DRAFT) {
            throw YuzplusException.conflict("payment.notDraft");
        }
        Checked c = check(actor, r);
        if (c.branchId() != h.branchId()) {
            throw YuzplusException.badRequest("payment.branchChange");
        }
        jdbc.sql("""
                UPDATE customer_payment SET customer_id = :c, account_id = :a, payment_date = :d, amount = :amt, note = :note, updated_at = now(),
                       pay_order_no = :pon, bank_date = :bd, check_no = :chk, version = version + 1 WHERE id = :id""")
                .param("pon", c.refs().payOrderNo())
                .param("bd", c.refs().bankDate() == null ? null : Date.valueOf(c.refs().bankDate()))
                .param("chk", c.refs().checkNo())
                .param("c", c.customerId())
                .param("a", c.accountId())
                .param("d", Date.valueOf(c.date()))
                .param("amt", c.amount().amount())
                .param("note", c.note())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("payment.update", "customer_payment", id).change(Map.of("amount", h.amount().toString()),
                Map.of("amount", c.amount().toString())));
    }

    // ===== O'tkazish =====

    @Transactional
    void post(Actor actor, long id, List<PaymentAllocationRequest> manual) {
        Head h = lockVisible(actor, id);
        if (h.status() != PaymentStatus.DRAFT) {
            throw YuzplusException.conflict("payment.notDraft");
        }
        doPost(actor, h, manual);
    }

    private void doPost(Actor actor, Head h, List<PaymentAllocationRequest> manual) {
        // Bir mijozning (filialda) to'lovlari ketma-ket taqsimlanadi
        parties.lockParty(h.branchId(), h.customerId(), Side.CUSTOMER);
        // Qoralama BQ dan oldin tuzilgan boʻlishi mumkin — oʻtkazishda ham (qulfdan keyin)
        PaymentDateFloor.check(jdbc, h.branchId(), "CUSTOMER_DEBT", h.date());
        List<Allocator.Doc> docs = parties.openDocs(h.branchId(), h.customerId(), Side.CUSTOMER).stream()
                .filter(d -> d.open().isPositive())
                .map(d -> new Allocator.Doc(d.type(), d.id(), d.number(), d.open()))
                .toList();
        Allocator.Result res;
        try {
            if (manual == null) {
                res = Allocator.auto(docs, h.amount());
            } else {
                List<Allocator.Manual> wanted = new ArrayList<>();
                for (PaymentAllocationRequest a : manual) {
                    Money m;
                    try {
                        m = Money.parseInput(a.amount()).orElseThrow();
                    } catch (RuntimeException e) {
                        throw new Allocator.Invalid("payment.allocInvalid");
                    }
                    wanted.add(new Allocator.Manual(a.docType(), a.docId(), m));
                }
                res = Allocator.manual(docs, h.amount(), wanted);
            }
        } catch (Allocator.Invalid e) {
            throw YuzplusException.badRequest(e.code);
        }
        PartyLedger.DocRef self = new PartyLedger.DocRef(DOC_TYPE, h.id(), h.number());
        for (Allocator.Part p : res.parts()) {
            // Jurnal — hujjat sanasi bilan (kassa money_move.move_date kabi): orqa sanali MT o'z davri akt sverkasiga tushadi
            parties.recordDated(h.date(), self, h.branchId(), h.customerId(), Side.CUSTOMER, Money.ZERO.minus(p.amount()), null,
                    "Toʻlov → " + p.doc().number(), new PartyLedger.DocRef(p.doc().type(), p.doc().id(), p.doc().number()));
            jdbc.sql("INSERT INTO customer_payment_alloc (payment_id, doc_type, doc_id, doc_number, amount) VALUES (:p, :t, :i, :n, :a)")
                    .param("p", h.id())
                    .param("t", p.doc().type())
                    .param("i", p.doc().id())
                    .param("n", p.doc().number())
                    .param("a", p.amount().amount())
                    .update();
        }
        if (res.advance().isPositive()) {
            parties.recordDated(h.date(), self, h.branchId(), h.customerId(), Side.CUSTOMER, Money.ZERO.minus(res.advance()), null, "Avans", null);
        }
        money.post(h.accountId(), h.date(), h.amount(), new MoneyLedger.DocRef(DOC_TYPE, h.id(), h.number()), "MT");
        jdbc.sql("""
                UPDATE customer_payment SET status = 'POSTED', advance = :adv, posted_by = :by, posted_at = now(), updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("adv", res.advance().amount())
                .param("by", actor.employeeId())
                .param("id", h.id())
                .update();
        audit.record(AuditEntry.of("payment.post", "customer_payment", h.id()).change(Map.of("status", "DRAFT"),
                Map.of("status", "POSTED", "allocated", res.parts().size(), "advance", res.advance().toString())));
    }

    // ===== Bekor qilish =====

    @Transactional
    void cancel(Actor actor, long id, String reason) {
        Head h = lockVisible(actor, id);
        String why = reason.strip();
        if (h.status() == PaymentStatus.CANCELLED) {
            throw YuzplusException.conflict("payment.alreadyCancelled");
        }
        if (h.status() == PaymentStatus.POSTED) {
            parties.lockParty(h.branchId(), h.customerId(), Side.CUSTOMER);
            offsets.requireAdvanceUnused(DOC_TYPE, h.id(), h.branchId(), h.customerId(), Side.CUSTOMER);
            PartyLedger.DocRef self = new PartyLedger.DocRef(DOC_TYPE, h.id(), h.number());
            // Har yozuv teskarisi bilan: taqsimotlar o'z hujjatiga qaytadi, avans yopiladi
            // Teskari yozuv — bekor qilingan kun (now()), kassa storno (today()) va sotuv/BQ bekor qilish kabi: yopilgan davr o'zgarmaydi
            jdbc.sql("""
                    SELECT applies_doc_type, applies_doc_id, sum(amount) AS amt FROM party_ledger
                    WHERE doc_type = :t AND doc_id = :i GROUP BY applies_doc_type, applies_doc_id HAVING sum(amount) <> 0""")
                    .param("t", DOC_TYPE)
                    .param("i", h.id())
                    .query((rs, n) -> new Object[] {rs.getString("applies_doc_type"), (Long) rs.getObject("applies_doc_id"), rs.getBigDecimal("amt")})
                    .list()
                    .forEach(row -> {
                        String at = (String) row[0];
                        Long ai = (Long) row[1];
                        Money back = Money.ZERO.minus(new Money((java.math.BigDecimal) row[2]));
                        parties.record(self, h.branchId(), h.customerId(), Side.CUSTOMER, back, null, "Bekor: " + why,
                                at == null ? null : new PartyLedger.DocRef(at, ai, docNumber(at, ai)));
                    });
            money.post(h.accountId(), today(), Money.ZERO.minus(h.amount()), new MoneyLedger.DocRef(DOC_TYPE, h.id(), h.number()), "Bekor: " + why);
        }
        jdbc.sql("""
                UPDATE customer_payment SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("payment.cancel", "customer_payment", id).change(Map.of("status", h.status().name()),
                Map.of("status", "CANCELLED")).withReason(why));
    }

    private String docNumber(String type, long id) {
        return jdbc.sql("SELECT min(doc_number) FROM party_ledger WHERE doc_type = :t AND doc_id = :i")
                .param("t", type).param("i", id).query(String.class).single();
    }

    // ===== Haydovchidagi pul (ochiq API) =====

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Posted acceptDriverCash(Actor actor, long branchId, long customerId, long accountId, Money amount, String sourceRef, String note) {
        Accounts.Account acc = accounts.find(accountId)
                .filter(a -> a.branchId() == branchId && a.active() && a.kind() == Accounts.Kind.CASH)
                .orElseThrow(() -> YuzplusException.badRequest("payment.cashAccountRequired"));
        Checked c = new Checked(branchId, customerId, acc.id(), today(), amount, note, BankRefs.NONE);
        long id = insert(actor, c, PaymentSource.DRIVER, sourceRef);
        Head h = lock(actor, id);
        doPost(actor, h, null);
        return new Posted(id, h.number());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Posted acceptOnline(Actor actor, long branchId, long customerId, long accountId, Money amount, String sourceRef, String note) {
        Accounts.Account acc = accounts.find(accountId)
                .filter(a -> a.branchId() == branchId && a.active() && a.kind() != Accounts.Kind.CASH)
                .orElseThrow(() -> YuzplusException.badRequest("payment.onlineAccountRequired"));
        Checked c = new Checked(branchId, customerId, acc.id(), today(), amount, note, BankRefs.NONE);
        long id = insert(actor, c, PaymentSource.DRIVER, sourceRef);
        Head h = lock(actor, id);
        doPost(actor, h, null);
        return new Posted(id, h.number());
    }

    // ===== O'qish =====

    private static final String SUMMARY = """
            SELECT p.id, p.number, p.branch_id, p.customer_id, c.name AS customer, c.tin AS customer_tin, p.account_id, a.name AS account,
                   a.kind AS account_kind, p.payment_date, p.amount, p.advance, p.status, p.source, p.source_ref, p.note, cb.full_name AS created_by,
                   p.created_at, pb.full_name AS posted_by, p.posted_at, xb.full_name AS cancelled_by, p.cancelled_at, p.cancel_reason, p.version,
                   p.pay_order_no, p.bank_date, p.check_no
            FROM customer_payment p JOIN counterparty c ON c.id = p.customer_id JOIN money_account a ON a.id = p.account_id
            JOIN employee cb ON cb.id = p.created_by LEFT JOIN employee pb ON pb.id = p.posted_by LEFT JOIN employee xb ON xb.id = p.cancelled_by""";

    @Transactional(readOnly = true)
    List<PaymentSummary> list(Actor actor, Long branchId, PaymentStatus status, Long customerId) {
        Optional<Long> zoneOp = zoneScope.restrictedOperator(); // OK2
        String zone = zoneOp.isPresent() ? " AND " + ClientZoneScope.predicate("p.customer_id") : "";
        var q = jdbc.sql(SUMMARY + """
                 WHERE (CAST(:b AS BIGINT) IS NULL OR p.branch_id = :b) AND (CAST(:s AS VARCHAR) IS NULL OR p.status = :s)
                   AND (CAST(:c AS BIGINT) IS NULL OR p.customer_id = :c) %s
                ORDER BY p.payment_date DESC, p.id DESC LIMIT 300""".formatted(zone));
        if (zoneOp.isPresent()) {
            q = q.param(ClientZoneScope.PARAM, zoneOp.get());
        }
        return q
                .param("b", branchId)
                .param("s", status == null ? null : status.name())
                .param("c", customerId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new PaymentSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("customer_id"),
                                rs.getString("customer"), rs.getLong("account_id"), rs.getString("account"), rs.getString("account_kind"),
                                rs.getDate("payment_date").toLocalDate(), new Money(rs.getBigDecimal("amount")).toString(),
                                PaymentStatus.valueOf(rs.getString("status")), PaymentSource.valueOf(rs.getString("source")), rs.getString("created_by"),
                                rs.getTimestamp("created_at").toInstant())
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    @Transactional(readOnly = true)
    PaymentDetail find(Actor actor, long id) {
        List<PaymentAllocation> allocs = jdbc.sql("SELECT doc_type, doc_id, doc_number, amount FROM customer_payment_alloc WHERE payment_id = :p ORDER BY id")
                .param("p", id)
                .query((rs, n) -> new PaymentAllocation(rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        new Money(rs.getBigDecimal("amount")).toString()))
                .list();
        return jdbc.sql(SUMMARY + " WHERE p.id = :id")
                .param("id", id)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new PaymentDetail(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("customer_id"),
                                rs.getString("customer"), rs.getString("customer_tin"), rs.getLong("account_id"), rs.getString("account"),
                                rs.getString("account_kind"), rs.getDate("payment_date").toLocalDate(), new Money(rs.getBigDecimal("amount")).toString(),
                                rs.getBigDecimal("advance") == null ? null : new Money(rs.getBigDecimal("advance")).toString(),
                                PaymentStatus.valueOf(rs.getString("status")), PaymentSource.valueOf(rs.getString("source")), rs.getString("source_ref"),
                                rs.getString("note"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(), rs.getString("posted_by"),
                                rs.getTimestamp("posted_at") == null ? null : rs.getTimestamp("posted_at").toInstant(), rs.getString("cancelled_by"),
                                rs.getTimestamp("cancelled_at") == null ? null : rs.getTimestamp("cancelled_at").toInstant(),
                                rs.getString("cancel_reason"), rs.getLong("version"), allocs, rs.getString("pay_order_no"),
                                rs.getDate("bank_date") == null ? null : rs.getDate("bank_date").toLocalDate(), rs.getString("check_no"))
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .filter(d -> zoneScope.visible(d.customerId())) // OK2
                .findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }
}
