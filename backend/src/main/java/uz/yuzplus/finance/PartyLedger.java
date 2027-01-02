package uz.yuzplus.finance;

import java.sql.Date;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.ColumnText;

/**
 * Kontragentlar bilan hisob-kitob jurnali — finance modulining ochiq API'si (SPEC 6-10: qarz, avans faqat hujjatlardan).
 * Faqat qo'shiladi. Chaqiruvchi hujjat tranzaksiyasiga qo'shiladi (REQUIRED): hujjat qaytsa, yozuv ham qaytadi.
 */
@Service
public class PartyLedger {

    /** SUPPLIER — kompaniya YB ga qarzdor; CUSTOMER — mijoz kompaniyaga qarzdor. */
    public enum Side { SUPPLIER, CUSTOMER }

    /** Hujjat: turi (KR, YT, SV, MT, ...), id va raqami. */
    public record DocRef(String type, long id, String number) {
        public DocRef {
            Objects.requireNonNull(type);
            Objects.requireNonNull(number);
        }
    }

    private static final java.time.ZoneId TASHKENT = java.time.ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final CurrentActor currentActor;
    private final java.time.Clock clock;

    PartyLedger(JdbcClient jdbc, CurrentActor currentActor, java.time.Clock clock) {
        this.jdbc = jdbc;
        this.currentActor = currentActor;
        this.clock = clock;
    }

    /**
     * Jurnal maydoni (filial, tomon) qulfi. Har yozuvchi hujjat — umumiy (bir-birini kuttirmaydi), qarz BQ — eksklyuziv
     * ({@link #lockForOpening}): BQ ning davr tekshiruvi bilan yozuvi orasiga boshqa hujjat tushmaydi. Bitta qulf — BQ dagi
     * kontragentlar soniga bogʻliq emas (tartib masalasi va qulflar jadvalining toʻlishi yoʻq).
     */
    private static final String SPACE_KEY = "hashtextextended('party-space:' || :s || ':' || :b, 0) # yuzplus_lock_salt()";

    /** BQ qulfni kutish chegarasi: undan keyin 409 {@code opening.fin.busy}. */
    static final long OPENING_WAIT_MS = 5_000;

    private void joinSpace(long branchId, Side side) {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock_shared(" + SPACE_KEY + ")) x")
                .param("s", side.name())
                .param("b", branchId)
                .query(Integer.class)
                .single();
    }

    /**
     * Kontragent hisob-kitobi ketma-ket (MT, YT, AH): ochiq hujjatlarni oʻqishdan OLDIN olinadi. Tartib: maydon (umumiy) →
     * kontragent → pul hisobi qatori.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockParty(long branchId, long counterpartyId, Side side) {
        joinSpace(branchId, side);
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('party:' || :s || ':' || :b || ':' || :c, 0) # yuzplus_lock_salt())) x")
                .param("s", side.name())
                .param("b", branchId)
                .param("c", counterpartyId)
                .query(Integer.class)
                .single();
    }

    /**
     * Qarz BQ uchun eksklyuziv qulf — davr tekshiruvidan OLDIN. Olingach: oldin boshlangan hujjatlar tugagan (tekshiruvda koʻrinadi),
     * keyingilari BQ tugashini kutadi. Navbatda turmaydi ({@code pg_try_…} qayta urinish, tranzaksiya sozlamalari oʻzgarmaydi) —
     * qoldiq yoki hisob qatorini ushlab turgan hujjatlar bilan deadlock bermaydi; {@link #OPENING_WAIT_MS} dan keyin 409.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForOpening(long branchId, Side side) {
        long deadline = System.nanoTime() + OPENING_WAIT_MS * 1_000_000L;
        long pause = 10;
        while (!jdbc.sql("SELECT pg_try_advisory_xact_lock(" + SPACE_KEY + ")")
                .param("s", side.name())
                .param("b", branchId)
                .query(Boolean.class)
                .single()) {
            long left = (deadline - System.nanoTime()) / 1_000_000L;
            if (left <= 0) {
                throw uz.yuzplus.shared.error.YuzplusException.conflict("opening.fin.busy");
            }
            try {
                Thread.sleep(Math.min(pause, left));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw uz.yuzplus.shared.error.YuzplusException.conflict("opening.fin.busy");
            }
            pause = Math.min(pause * 2, 100);
        }
    }

    /** Yozuv: musbat — qarz oshdi, manfiy — kamaydi. Nol summa yozilmaydi. */
    @Transactional(propagation = Propagation.REQUIRED)
    public void record(DocRef doc, long branchId, long counterpartyId, Side side, Money amount, LocalDate dueDate, String note) {
        record(doc, branchId, counterpartyId, side, amount, dueDate, note, null);
    }

    /**
     * Yozuv boshqa hujjatni yopadi (appliesTo): MT taqsimoti — sotuvni, QM — o'z sotuvini. appliesTo = null — hujjatning o'z qarzi
     * yoki (manfiy bo'lsa) avans.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void record(DocRef doc, long branchId, long counterpartyId, Side side, Money amount, LocalDate dueDate, String note, DocRef appliesTo) {
        insert(doc, branchId, counterpartyId, side, amount, dueDate, note, appliesTo, null);
    }

    /**
     * Sanasi berilgan yozuv (boshlang'ich qoldiq — BQ): jurnalga o'tkazilgan kun emas, kesish sanasi bilan yoziladi (kassa BQ kabi —
     * {@code money_move.move_date}). Vaqt — shu kunning boshi (Asia/Tashkent): akt sverka va sana bo'yicha hisobotlarda kesish kuniga
     * tushadi va o'sha kunning boshqa yozuvlaridan oldin turadi.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void recordOn(LocalDate date, DocRef doc, long branchId, long counterpartyId, Side side, Money amount, LocalDate dueDate, String note) {
        Objects.requireNonNull(date);
        if (date.isAfter(LocalDate.now(clock.withZone(TASHKENT)))) {
            throw uz.yuzplus.shared.error.YuzplusException.badRequest("opening.futureDate");
        }
        insert(doc, branchId, counterpartyId, side, amount, dueDate, note, null, date.atStartOfDay(TASHKENT).toOffsetDateTime());
    }

    /**
     * Hujjat sanasi bilan yozuv (MT/YT — {@code paymentDate}; kassa {@code money_move.move_date} bilan bir xil kun): hujjat sanasi bugun
     * (Asia/Tashkent) bo'lsa — o'tkazilgan payt (ilova soati, kun ichidagi tartib saqlanadi); orqa sana bo'lsa — o'sha kunning oxiri
     * (23:59:59.999999, Asia/Tashkent): akt sverka va sana bo'yicha hisobotlarda hujjat kuniga tushadi va o'sha kunning haqiqiy yozuvlaridan
     * keyin turadi (bir kunning bir nechta orqa sanali yozuvi — {@code id} tartibida). Kelajak sana — xato (hujjat tekshiruvida ham taqiqlangan).
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void recordDated(LocalDate docDate, DocRef doc, long branchId, long counterpartyId, Side side, Money amount, LocalDate dueDate,
            String note, DocRef appliesTo) {
        Objects.requireNonNull(docDate);
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        if (docDate.isAfter(today)) {
            throw uz.yuzplus.shared.error.YuzplusException.badRequest("payment.dateFuture");
        }
        // Bugun — ilova soati (clock): money_move.move_date (today() — xuddi shu clock) bilan yarim tunda ham bir kun
        java.time.OffsetDateTime at = docDate.isBefore(today)
                ? docDate.plusDays(1).atStartOfDay(TASHKENT).minus(1, java.time.temporal.ChronoUnit.MICROS).toOffsetDateTime()
                : java.time.OffsetDateTime.now(clock.withZone(TASHKENT)).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        insert(doc, branchId, counterpartyId, side, amount, dueDate, note, appliesTo, at);
    }

    private void insert(DocRef doc, long branchId, long counterpartyId, Side side, Money amount, LocalDate dueDate, String note, DocRef appliesTo,
            java.time.OffsetDateTime occurredAt) {
        if (amount.isZero()) {
            return;
        }
        joinSpace(branchId, side);
        Long employee = currentActor.current().map(a -> a.employeeId()).orElse(null);
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number, employee_id,
                                          note, applies_doc_type, applies_doc_id)
                VALUES (coalesce(CAST(:occ AS TIMESTAMPTZ), now()), :b, :c, :s, :a, :due, :dt, :di, :dn, :e, :note, :at, :ai)""")
                .param("occ", occurredAt)
                .param("at", appliesTo == null ? null : appliesTo.type())
                .param("ai", appliesTo == null ? null : appliesTo.id())
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .param("a", amount.amount())
                .param("due", dueDate == null ? null : Date.valueOf(dueDate))
                .param("dt", doc.type())
                .param("di", doc.id())
                .param("dn", doc.number())
                .param("e", employee)
                .param("note", ColumnText.fit(note, ColumnText.LEDGER_NOTE))
                .update();
    }

    /** Saldo (filial bo'yicha): musbat — qarz, manfiy — avans. */
    @Transactional(readOnly = true)
    public Money balance(long branchId, long counterpartyId, Side side) {
        return new Money(jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = :s""")
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .query(java.math.BigDecimal.class)
                .single());
    }

    /** Hujjat bo'yicha yozuvlar yig'indisi (bekor qilishda teskari yozuv uchun). */
    @Transactional(readOnly = true)
    public Money docTotal(String docType, long docId) {
        return new Money(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE doc_type = :t AND doc_id = :d")
                .param("t", docType)
                .param("d", docId)
                .query(java.math.BigDecimal.class)
                .single());
    }

    /** Hujjat bo'yicha ochiq qoldiq: o'z yozuvlari + unga qo'llangan to'lovlar (musbat — hali to'lanmagan qism). */
    @Transactional(readOnly = true)
    public Money docOpen(String docType, long docId) {
        return new Money(jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM party_ledger
                WHERE (doc_type = :t AND doc_id = :d AND applies_doc_type IS NULL) OR (applies_doc_type = :t AND applies_doc_id = :d)""")
                .param("t", docType)
                .param("d", docId)
                .query(java.math.BigDecimal.class)
                .single());
    }

    /** Kredit holati: qarz, muddati o'tgan qismi va eng eski muddati o'tgan qarz kunlari. */
    public record CreditState(Money debt, Money overdue, int overdueDays) {}

    /** Ochiq hujjat: o'z yozuvlari + uni yopgan yozuvlar. open > 0 — qarz, open < 0 — avans (taqsimlanmagan to'lov). */
    public record OpenDoc(String type, long id, String number, LocalDate dueDate, LocalDate date, Money open, Money total, Money returned, Money paid) {
        public DocRef ref() {
            return new DocRef(type, id, number);
        }
    }

    /** Hujjatlar bo'yicha ochiq qoldiq, eng eskisi birinchi (muddati, bo'lmasa yozilgan sanasi bo'yicha). */
    @Transactional(readOnly = true)
    public java.util.List<OpenDoc> openDocs(long branchId, long counterpartyId, Side side) {
        return jdbc.sql("""
                WITH own AS (SELECT doc_type, doc_id, min(doc_number) AS doc_number, min(due_date) AS due, min(occurred_at) AS at, sum(amount) AS amt
                             FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = :s AND applies_doc_type IS NULL
                             GROUP BY doc_type, doc_id),
                     app AS (SELECT applies_doc_type AS t, applies_doc_id AS i, sum(amount) AS amt,
                                    sum(amount) FILTER (WHERE doc_type IN ('MT', 'YT', 'AH')) AS pay
                             FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = :s AND applies_doc_type IS NOT NULL
                             GROUP BY applies_doc_type, applies_doc_id)
                SELECT own.doc_type, own.doc_id, own.doc_number, own.due, (own.at AT TIME ZONE 'Asia/Tashkent')::date AS d,
                       own.amt + coalesce(app.amt, 0) AS open, own.amt AS total,
                       coalesce(app.pay, 0) AS pay, coalesce(app.amt, 0) - coalesce(app.pay, 0) AS ret
                FROM own LEFT JOIN app ON app.t = own.doc_type AND app.i = own.doc_id
                WHERE own.amt + coalesce(app.amt, 0) <> 0
                ORDER BY coalesce(own.due, (own.at AT TIME ZONE 'Asia/Tashkent')::date), own.at, own.doc_id""")
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .query((rs, n) -> new OpenDoc(rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        rs.getDate("due") == null ? null : rs.getDate("due").toLocalDate(), rs.getDate("d").toLocalDate(),
                        new Money(rs.getBigDecimal("open")), new Money(rs.getBigDecimal("total")),
                        Money.ZERO.minus(new Money(rs.getBigDecimal("ret"))), Money.ZERO.minus(new Money(rs.getBigDecimal("pay")))))
                .list();
    }

    /**
     * Hujjatlarning FIFO dan keyingi ochiq qarzi: taqsimlanmagan to'lov (avans) eng eski qarzlardan ayriladi ({@link #creditState}
     * bilan bir xil qoida). Kalit — «turi:id»; faqat hali qarzi qolgan (&gt; 0) hujjatlar. S1 (23.11.2026): eslatmalar to'langan
     * hujjatlarni qayta eslatmasin.
     */
    @Transactional(readOnly = true)
    public java.util.Map<String, Money> remainingDebts(long branchId, long counterpartyId, Side side) {
        java.util.List<OpenDoc> docs = openDocs(branchId, counterpartyId, side);
        Money left = Money.ZERO;
        for (OpenDoc d : docs) {
            if (d.open().isNegative()) {
                left = left.minus(d.open());
            }
        }
        java.util.Map<String, Money> out = new java.util.LinkedHashMap<>();
        for (OpenDoc d : docs) {
            if (!d.open().isPositive()) {
                continue;
            }
            Money open = d.open();
            if (left.isPositive()) {
                Money used = left.compareTo(open) >= 0 ? open : left;
                open = open.minus(used);
                left = left.minus(used);
            }
            if (open.isPositive()) {
                out.put(d.type() + ":" + d.id(), open);
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public CreditState creditState(long branchId, long counterpartyId, Side side, LocalDate today) {
        java.util.List<OpenDoc> docs = openDocs(branchId, counterpartyId, side);
        Money debt = Money.ZERO;
        Money advance = Money.ZERO;
        for (OpenDoc d : docs) {
            debt = debt.plus(d.open());
            if (d.open().isNegative()) {
                advance = advance.minus(d.open());
            }
        }
        // Taqsimlanmagan to'lov (avans) eng eski qarzlardan ayriladi (FIFO)
        Money overdue = Money.ZERO;
        int days = 0;
        Money left = advance;
        for (OpenDoc d : docs) {
            if (d.open().isNegative()) {
                continue;
            }
            Money open = d.open();
            if (!left.isZero()) {
                Money used = left.compareTo(open) >= 0 ? open : left;
                open = open.minus(used);
                left = left.minus(used);
            }
            if (!open.isZero() && d.dueDate() != null && d.dueDate().isBefore(today)) {
                overdue = overdue.plus(open);
                days = Math.max(days, (int) java.time.temporal.ChronoUnit.DAYS.between(d.dueDate(), today));
            }
        }
        return new CreditState(debt, overdue, days);
    }
}
