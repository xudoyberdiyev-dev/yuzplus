package uz.yuzplus.finance.debt;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * Mijozlar qarzi va yetkazib beruvchilar qarzi (SPEC 5.5): faqat qarz jurnalidan, muddat guruhlari bilan. Filial tanlanmasa —
 * barcha filiallar (faqat barcha filiallarni ko'radigan xodim uchun), har filial alohida hisoblanib qo'shiladi.
 */
@Service
class Debts {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    record Buckets(String debt, String advance, String notDue, String d1to30, String d31to60, String d61to90, String d90plus, String overdue) {

        static Buckets of(Aging.Result r) {
            return new Buckets(r.debt().toString(), r.advance().toString(), r.notDue().toString(), r.d1to30().toString(), r.d31to60().toString(),
                    r.d61to90().toString(), r.d90plus().toString(), r.overdue().toString());
        }
    }

    record DebtRow(long counterpartyId, String name, String tin, @Schema(nullable = true) String phone, Buckets buckets, int maxOverdueDays,
            @Schema(nullable = true, description = "Kredit limiti (faqat bitta filial tanlanganda; mijoz)") String creditLimit,
            @Schema(nullable = true, description = "Qolgan limit = limit − qarz (avans ayirilgan) − joʻnatilmagan ochiq buyurtmalar — buyurtma "
                    + "kredit nazorati bilan bir xil; manfiy — limitdan oshgan. Limit yoʻq — null") String limitLeft,
            @Schema(nullable = true) LocalDate lastPayment, @Schema(nullable = true, description = "Hudud (mijoz kartochkasidan)") String region,
            @Schema(nullable = true, description = "Masʼul operator (filial shartidan; filial tanlanmasa — barcha filiallardagilar)")
            String operator,
            @Schema(nullable = true, description = "To'lov sharti, kun (faqat bitta filial tanlanganda)") Integer paymentDays,
            @Schema(nullable = true, description = "Mijoz: savdo zonasi (O6; filial tanlanmasa — barcha filiallardagilar)") String salesZone,
            @Schema(nullable = true, description = "V2-M2: mijozning hozirgi masʼul menejeri (xodim id); kalit oʻchiq yoki masʼuli yoʻq — null")
            Long managerId,
            @Schema(nullable = true, description = "V2-M2: mijozning hozirgi masʼul menejeri (ism)") String manager) {}

    record DebtReport(@Schema(nullable = true) Long branchId, LocalDate today, Buckets totals, List<DebtRow> rows,
            @Schema(description = "Guruh ichidagi (filiallararo, FS) ochiq qarz — jamiga kirmaydi") String groupDebt,
            @Schema(description = "Guruh ichidagi qarz juftliklari (faqat musbat) — «Guruh ichidagini yashirish» oʻchirilganda qator") List<GroupDebtRow> groupRows,
            @Schema(nullable = true, description = "V2-M2: menejer filtri tanlovi — hisobotdagi (filtrsiz) qarzdor mijozlarning masʼullari; kalit oʻchiq yoki YB — null")
            List<DebtManagerOption> managers,
            @Schema(nullable = true, description = "V2-M2: qoʻllangan menejer filtri (xodim id)") Long managerId,
            @Schema(description = "V2-M2: «Masʼuli yoʻq» filtri qoʻllandimi") boolean noManager) {}

    @Schema(description = "V2-M2: menejer filtri tanlovi")
    record DebtManagerOption(long id, String name) {}

    @Schema(description = "Filiallararo qarz: debitor filial kreditor filialga qarzdor")
    record GroupDebtRow(long debtorId, String debtor, long creditorId, String creditor, String amount) {}

    record DebtDoc(long branchId, String branch, String docType, long docId, String docNumber, LocalDate date, @Schema(nullable = true) LocalDate dueDate,
            String open, int overdueDays, @Schema(description = "Hujjat summasi") String total,
            @Schema(description = "Qaytarishlar") String returned, @Schema(description = "To'langan (avans hisobga olinishi bilan)") String paid) {}

    record ActLine(java.time.Instant occurredAt, LocalDate date, String docType, long docId, String docNumber, @Schema(nullable = true) String note,
            @Schema(description = "Qarz oshdi") String debit, @Schema(description = "Qarz kamaydi") String credit, String balance,
            @Schema(nullable = true, description = "HQ2: shu kirimdagi shikastlangan tovar summasi (qarz ichida)") String damaged) {}

    record Act(long counterpartyId, String name, String tin, long branchId, String branch, LocalDate from, LocalDate to, String opening,
            String debitTotal, String creditTotal, String closing, List<ActLine> lines,
            @Schema(nullable = true, description = "HQ2: davrdagi kirimlarda shikastlangan tovar summasi (qarz ichida); yoʻq — null") String damaged,
            @Schema(nullable = true, description = "CH1: chegirma (bonus) hisobi — faqat taʼminotchi aktida, harakat/balans boʻlmasa null; qarzga taʼsir qilmaydi")
            ActBonus bonus) {}

    @Schema(description = "CH1: bonus balans harakati. amount — balans oʻzgarishi (+ oshdi, − kamaydi)")
    record ActBonusLine(LocalDate date, String docType, long docId, String docNumber,
            @Schema(nullable = true, description = "BNS — chegirma olingan kirim; KR — bonus hisobidan kirimning oʻzi") Long receiptId,
            @Schema(nullable = true) String receiptNumber, @Schema(nullable = true) LocalDate receiptDate, String amount) {}

    @Schema(description = "CH1: davr boshi + tasdiqlangan chegirmalar − bonus hisobidan olingan tovar = davr oxiri")
    record ActBonus(String opening, @Schema(description = "Davrda tasdiqlangan chegirmalar (BNS, bekor qilish bilan)") String accrued,
            @Schema(description = "Davrda bonus hisobidan olingan tovar (kirim; YB ga qaytarish — ayriladi)") String used, String closing,
            List<ActBonusLine> accruals, List<ActBonusLine> uses) {}

    record SupplierInvoice(long receiptId, String number, long branchId, String branch, long supplierId, String supplier, LocalDate date,
            String paymentType, @Schema(nullable = true) String owner, @Schema(nullable = true) LocalDate dueDate, boolean prepaid,
            String sum, String paid, String left, @Schema(nullable = true, description = "Toʻlov kunigacha qolgan kun (manfiy — kechikkan)") Integer days,
            @Schema(nullable = true, description = "HQ2: qarzdagi shikastlangan tovar summasi (kirim narxida); yoʻq — null") String damaged) {}

    record SupplierInvoices(LocalDate today, List<SupplierInvoice> rows) {}

    private final JdbcClient jdbc;
    private final PartyLedger parties;
    private final Clock clock;

    Debts(JdbcClient jdbc, PartyLedger parties, Clock clock) {
        this.jdbc = jdbc;
        this.parties = parties;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    private record Open(long branchId, long counterpartyId, LocalDate due, Money open) {}

    /**
     * Kontragent boʻyicha qarz yoshi (ochiq hujjatlar, avans FIFO bilan) — hisobot va bosh sahifa xulosalari uchun; kontragent
     * maʼlumotlarisiz (S1: bosh sahifalar faqat jami va top-N uchun toʻliq hisobotni — kontragent maʼlumoti soʻrovi bilan — chaqirardi).
     */
    @Transactional(readOnly = true)
    Map<Long, Map<Long, Aging.Result>> agingByBranch(Actor actor, Side side, Long branchId, LocalDate today) {
        return agingByBranch(actor, side, branchId, null, today);
    }

    /** {@link #agingByBranch} — bitta kontragent uchun (counterpartyId ≠ null): kartochka filialdagi hammasini hisoblamasin (S1). */
    @Transactional(readOnly = true)
    Map<Long, Map<Long, Aging.Result>> agingByBranch(Actor actor, Side side, Long branchId, Long counterpartyId, LocalDate today) {
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        // PartyLedger.openDocs bilan bir xil qoida, lekin filialdagi barcha kontragentlar uchun bitta so'rovda.
        // S1: jurnalni guruhlash oʻrniga hosila jadval party_doc_balance (V107: jurnal bilan bitta tranzaksiyada, trigger)
        // Filial sharti alohida matn: «(:b IS NULL OR branch_id = :b)» umumiy (generic) rejada indekssiz boʻlib qolardi (S1 yuklama)
        var q = jdbc.sql("""
                SELECT branch_id, counterparty_id, due_date AS due, open_amount AS open
                FROM party_doc_balance
                WHERE side = :s AND own_rows > 0 AND open_amount <> 0%s
                ORDER BY branch_id, counterparty_id, coalesce(due_date, (first_at AT TIME ZONE 'Asia/Tashkent')::date), first_at, doc_id"""
                        .formatted((branchId == null ? "" : " AND branch_id = :b") + (counterpartyId == null ? "" : " AND counterparty_id = :c")))
                .param("s", side.name());
        if (branchId != null) {
            q = q.param("b", branchId);
        }
        if (counterpartyId != null) {
            q = q.param("c", counterpartyId);
        }
        List<Open> open = q.query((rs, n) -> new Open(rs.getLong("branch_id"), rs.getLong("counterparty_id"),
                        rs.getDate("due") == null ? null : rs.getDate("due").toLocalDate(), new Money(rs.getBigDecimal("open"))))
                .list();
        Map<Long, Map<Long, Aging.Result>> byBranch = new LinkedHashMap<>();
        int i = 0;
        while (i < open.size()) {
            Open first = open.get(i);
            List<Aging.Doc> docs = new ArrayList<>();
            while (i < open.size() && open.get(i).branchId() == first.branchId() && open.get(i).counterpartyId() == first.counterpartyId()) {
                docs.add(new Aging.Doc(open.get(i).due(), open.get(i).open()));
                i++;
            }
            byBranch.computeIfAbsent(first.branchId(), k -> new LinkedHashMap<>()).put(first.counterpartyId(), Aging.of(docs, today));
        }
        return byBranch;
    }

    /** Kontragent boʻyicha qarz yoshi: filiallardagi natijalar qoʻshiladi (filial tartibida). */
    @Transactional(readOnly = true)
    Map<Long, Aging.Result> aging(Actor actor, Side side, Long branchId, LocalDate today) {
        Map<Long, Aging.Result> byParty = new LinkedHashMap<>();
        agingByBranch(actor, side, branchId, today).values()
                .forEach(m -> m.forEach((party, r) -> byParty.merge(party, r, Aging.Result::plus)));
        return byParty;
    }

    @Transactional(readOnly = true)
    DebtReport report(Actor actor, Side side, Long branchId) {
        return report(actor, side, branchId, false, null, false);
    }

    /**
     * V2-M2: {@code withManager} («Yangi imkoniyatlar» kaliti yoqilgan, faqat mijozlar) — har qatorda mijozning hozirgi masʼuli va
     * {@code managerId} / {@code noManager} filtri (jamilar ham filtrdan keyin). Kalit oʻchiq — filtr eʼtiborsiz, maydonlar null.
     * Filtr qoʻllanganda guruh ichidagi (filiallararo) qarz koʻrsatilmaydi — u mijozga emas, filialga tegishli.
     */
    @Transactional(readOnly = true)
    DebtReport report(Actor actor, Side side, Long branchId, boolean withManager, Long managerId, boolean noManager) {
        return report(actor, side, branchId, withManager, managerId, noManager, null);
    }

    /**
     * OK2: {@code zoneOperator} ≠ null ({@code clients.zoneOnly}, faqat mijozlar) — faqat shu operatorning bugungi zonalaridagi
     * mijozlar; jamilar ham shulardan, guruh ichidagi (filiallararo) qarz koʻrsatilmaydi.
     */
    @Transactional(readOnly = true)
    DebtReport report(Actor actor, Side side, Long branchId, boolean withManager, Long managerId, boolean noManager, Long zoneOperator) {
        boolean wm = withManager && side == Side.CUSTOMER;
        Long mgId = wm && !noManager ? managerId : null;
        boolean mgNone = wm && noManager;
        Long zoneOp = side == Side.CUSTOMER ? zoneOperator : null;
        boolean filtered = mgId != null || mgNone || zoneOp != null;
        LocalDate today = today();
        Map<Long, Aging.Result> byParty = aging(actor, side, branchId, today);
        if (zoneOp != null && !byParty.isEmpty()) {
            List<Long> visible = jdbc.sql("SELECT c.id FROM counterparty c WHERE c.id IN (:ids) AND " + ClientZoneScope.predicate("c.id"))
                    .param("ids", byParty.keySet())
                    .param(ClientZoneScope.PARAM, zoneOp)
                    .query(Long.class)
                    .list();
            byParty.keySet().retainAll(new java.util.HashSet<>(visible));
        }
        if (byParty.isEmpty()) {
            List<GroupDebtRow> group = filtered ? List.of() : groupRows(side, branchId);
            return new DebtReport(branchId, today, Buckets.of(Aging.Result.EMPTY), List.of(), groupSum(group), group, wm ? List.of() : null,
                    mgId, mgNone);
        }
        record Info(String name, String tin, String phone, BigDecimal limit, LocalDate lastPayment, String region, String operator, Integer days,
                String zone, Long managerId, String manager) {}
        String payDoc = side == Side.CUSTOMER ? "MT" : "YT";
        Map<Long, Info> info = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT c.id, c.name, c.tin, c.phone, t.credit_limit, t.%s AS pay_days,
                       (SELECT max((p.occurred_at AT TIME ZONE 'Asia/Tashkent')::date) FROM party_ledger p
                        WHERE p.counterparty_id = c.id AND p.side = :s AND p.doc_type = :pd AND p.amount < 0
                          -- Bekor qilingan toʻlov (teskari yozuvi bor) — oxirgi toʻlov emas
                          AND NOT EXISTS (SELECT 1 FROM party_ledger r WHERE r.doc_type = p.doc_type AND r.doc_id = p.doc_id AND r.amount > 0)
                          AND (CAST(:b AS BIGINT) IS NULL OR p.branch_id = :b)) AS last_pay,
                       rg.name AS region,
                       (SELECT string_agg(DISTINCT e.full_name, ', ') FROM counterparty_branch_terms ot JOIN employee e ON e.id = ot.operator_employee_id
                        WHERE ot.counterparty_id = c.id AND (CAST(:b AS BIGINT) IS NULL OR ot.branch_id = :b)) AS operator,
                       (SELECT string_agg(DISTINCT sz.name, ', ') FROM counterparty_branch_terms zt JOIN sales_zone sz ON sz.id = zt.sales_zone_id
                        WHERE zt.counterparty_id = c.id AND (CAST(:b AS BIGINT) IS NULL OR zt.branch_id = :b)) AS zone,
                       c.manager_employee_id AS manager_id, mg.full_name AS manager
                FROM counterparty c LEFT JOIN counterparty_branch_terms t ON t.counterparty_id = c.id AND t.branch_id = :b
                LEFT JOIN region rg ON rg.id = c.region_id
                LEFT JOIN employee mg ON mg.id = c.manager_employee_id
                WHERE c.id IN (:ids)""".formatted(side == Side.CUSTOMER ? "payment_days" : "supplier_payment_days"))
                .param("s", side.name())
                .param("pd", payDoc)
                .param("b", branchId)
                .param("ids", byParty.keySet())
                .query((rs, n) -> {
                    info.put(rs.getLong("id"), new Info(rs.getString("name"), rs.getString("tin"), rs.getString("phone"),
                            side == Side.CUSTOMER ? rs.getBigDecimal("credit_limit") : null,
                            rs.getDate("last_pay") == null ? null : rs.getDate("last_pay").toLocalDate(), rs.getString("region"),
                            side == Side.CUSTOMER ? rs.getString("operator") : null, Rows.intOrNull(rs, "pay_days"),
                            side == Side.CUSTOMER ? rs.getString("zone") : null, wm ? rs.getObject("manager_id", Long.class) : null,
                            wm ? rs.getString("manager") : null));
                    return 0;
                })
                .list();
        Map<Long, Money> openOrders = side == Side.CUSTOMER && branchId != null ? openOrders(branchId, byParty.keySet()) : Map.of();
        Aging.Result total = Aging.Result.EMPTY;
        List<DebtRow> rows = new ArrayList<>();
        // Filtr tanlovi — filtrdan oldingi barcha qarzdorlar masʼullari (hisobot doirasidagi mijozlar)
        Map<Long, String> managers = new LinkedHashMap<>();
        for (Map.Entry<Long, Aging.Result> e : byParty.entrySet()) {
            Aging.Result r = e.getValue();
            Info c = info.get(e.getKey());
            if (c.managerId() != null) {
                managers.putIfAbsent(c.managerId(), c.manager());
            }
            if (mgNone ? c.managerId() != null : mgId != null && !mgId.equals(c.managerId())) {
                continue;
            }
            total = total.plus(r);
            rows.add(new DebtRow(e.getKey(), c.name(), c.tin(), c.phone(), Buckets.of(r), r.maxOverdueDays(),
                    c.limit() == null ? null : new Money(c.limit()).toString(),
                    c.limit() == null ? null : limitLeft(new Money(c.limit()), r, openOrders.getOrDefault(e.getKey(), Money.ZERO)).toString(),
                    c.lastPayment(), c.region(), c.operator(), c.days(), c.zone(),
                    c.managerId(), c.manager()));
        }
        List<DebtManagerOption> managerOptions = wm
                ? managers.entrySet().stream().map(m -> new DebtManagerOption(m.getKey(), m.getValue()))
                        .sorted(Comparator.comparing(DebtManagerOption::name).thenComparingLong(DebtManagerOption::id)).toList()
                : null;
        // Eng ko'p muddati o'tgan qarz birinchi, keyin umumiy qarz
        rows.sort(Comparator.comparing((DebtRow r) -> Money.ofStored(r.buckets().overdue())).reversed()
                .thenComparing((DebtRow r) -> Money.ofStored(r.buckets().debt()), Comparator.reverseOrder()));
        List<GroupDebtRow> group = filtered ? List.of() : groupRows(side, branchId);
        return new DebtReport(branchId, today, Buckets.of(total), rows, groupSum(group), group, managerOptions, mgId, mgNone);
    }

    /** Ochiq (hali sotuvga aylanmagan) buyurtma statuslari — sales {@code Orders.OPEN_STATUSES} bilan bir xil ({@code OpenOrderStatusesTest}). */
    static final String OPEN_STATUSES = "'PENDING_APPROVAL', 'QUEUED', 'PICKING', 'MARKING', 'CHECKING', 'DOCUMENTING', 'LOADING'";

    /** Qolgan limit — buyurtma kredit nazorati (sales {@code Orders}) qoidasi: limit − sof qarz (qarz − avans) − ochiq buyurtmalar. */
    static Money limitLeft(Money limit, Aging.Result r, Money openOrders) {
        return limit.minus(r.debt().minus(r.advance())).minus(openOrders);
    }

    /** Filialdagi mijozlarning hali sotuvga (qarzga) aylanmagan ochiq buyurtmalari summasi (mijoz boʻyicha). */
    private Map<Long, Money> openOrders(long branchId, java.util.Collection<Long> customers) {
        Map<Long, Money> m = new java.util.HashMap<>();
        jdbc.sql("""
                SELECT o.customer_id, coalesce(sum(o.total), 0) AS s FROM sales_order o
                WHERE o.branch_id = :b AND o.customer_id IN (:ids) AND o.status IN (""" + OPEN_STATUSES + """
                ) AND NOT EXISTS (SELECT 1 FROM sale x WHERE x.order_id = o.id AND x.status = 'POSTED')
                GROUP BY o.customer_id""")
                .param("b", branchId)
                .param("ids", customers)
                .query((rs, n) -> m.put(rs.getLong("customer_id"), new Money(rs.getBigDecimal("s"))))
                .list();
        return m;
    }

    /**
     * Filiallararo (FS) ochiq qarz, juftlik bo'yicha musbat qoldiq: mijozlar tomoni — boshqa filiallar bizga (kreditor = filial), YB
     * tomoni — biz boshqa filiallarga (debitor = filial); filial tanlanmasa — barcha juftliklar.
     */
    private List<GroupDebtRow> groupRows(Side side, Long branchId) {
        String col = side == Side.CUSTOMER ? "creditor_branch_id" : "debtor_branch_id";
        return jdbc.sql("""
                SELECT x.debtor_branch_id, d.name AS debtor, x.creditor_branch_id, c.name AS creditor, x.amt FROM (
                    SELECT debtor_branch_id, creditor_branch_id, sum(amount) AS amt FROM branch_ledger
                    WHERE CAST(:b AS BIGINT) IS NULL OR %s = :b GROUP BY 1, 2) x
                JOIN branch d ON d.id = x.debtor_branch_id JOIN branch c ON c.id = x.creditor_branch_id
                WHERE x.amt > 0 ORDER BY x.amt DESC, d.name""".formatted(col))
                .param("b", branchId)
                .query((rs, n) -> new GroupDebtRow(rs.getLong("debtor_branch_id"), rs.getString("debtor"), rs.getLong("creditor_branch_id"),
                        rs.getString("creditor"), new Money(rs.getBigDecimal("amt")).toString()))
                .list();
    }

    private static String groupSum(List<GroupDebtRow> rows) {
        return rows.stream().map(r -> Money.ofStored(r.amount())).reduce(Money.ZERO, Money::plus).toString();
    }

    /**
     * YB qarzi — kirim (KR) boʻyicha (prototip Payables): summa, toʻlangan, qoldiq, toʻlov kuni, toʻlov turi, kim nomiga. Ochiq kirimlar va
     * oxirgi 30 kundagi oldindan toʻlangan kirimlar. Boshlangʻich qarz (BQ) — har YB uchun alohida qator (bitta hujjatda koʻp YB):
     * kirimi yoʻq, shuning uchun {@code receiptId} = 0, toʻlov turi boʻsh, egasi null.
     */
    @Transactional(readOnly = true)
    SupplierInvoices supplierInvoices(Actor actor, Long branchId) {
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        LocalDate today = today();
        List<SupplierInvoice> rows = jdbc.sql("""
                WITH d AS (SELECT doc_id, sum(own_amount) AS own_amt, sum(applied_amount) AS app_amt FROM party_doc_balance
                           WHERE side = 'SUPPLIER' AND doc_type = 'KR' AND own_rows > 0 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                           GROUP BY doc_id)
                SELECT r.id, r.number, r.receipt_date AS sort_date, r.id AS sort_id, r.branch_id, b.name AS bname, c.id AS cid, c.name AS cname,
                       coalesce(r.invoice_date, r.receipt_date) AS doc_date, r.payment_type, e.full_name,
                       r.due_date, r.prepaid, d.own_amt AS total, -d.app_amt AS paid, d.own_amt + d.app_amt AS left_amt,
                       (SELECT coalesce(sum(yuzplus_qty_amount(dl.price, dl.damaged_qty, dl.product_id)), 0) FROM receipt_line dl WHERE dl.receipt_id = r.id AND dl.damaged_qty > 0 AND dl.price IS NOT NULL) AS damaged
                FROM d JOIN receipt r ON r.id = d.doc_id JOIN branch b ON b.id = r.branch_id JOIN counterparty c ON c.id = r.supplier_id
                     LEFT JOIN employee e ON e.id = r.owner_id
                WHERE d.own_amt + d.app_amt > 0 OR (r.prepaid AND r.receipt_date >= :since)
                UNION ALL
                SELECT 0, p.doc_number, (p.first_at AT TIME ZONE 'Asia/Tashkent')::date, p.doc_id, p.branch_id, b.name, c.id, c.name,
                       (p.first_at AT TIME ZONE 'Asia/Tashkent')::date, '', NULL, p.due_date, false,
                       p.own_amount, -p.applied_amount, p.open_amount, 0
                FROM party_doc_balance p JOIN branch b ON b.id = p.branch_id JOIN counterparty c ON c.id = p.counterparty_id
                WHERE p.side = 'SUPPLIER' AND p.doc_type = 'BQ' AND p.own_rows > 0 AND p.open_amount > 0
                  AND (CAST(:b AS BIGINT) IS NULL OR p.branch_id = :b)
                ORDER BY due_date NULLS LAST, sort_date, sort_id, cid
                LIMIT 2000""")
                .param("b", branchId)
                .param("since", java.sql.Date.valueOf(today.minusDays(30)))
                .query((rs, n) -> {
                    Money left = new Money(rs.getBigDecimal("left_amt"));
                    LocalDate due = rs.getDate("due_date") == null ? null : rs.getDate("due_date").toLocalDate();
                    Integer days = due == null || !left.isPositive() ? null : (int) java.time.temporal.ChronoUnit.DAYS.between(today, due);
                    return new SupplierInvoice(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("bname"),
                            rs.getLong("cid"), rs.getString("cname"), rs.getDate("doc_date").toLocalDate(), rs.getString("payment_type"),
                            rs.getString("full_name"), due, rs.getBoolean("prepaid"), new Money(rs.getBigDecimal("total")).toString(),
                            new Money(rs.getBigDecimal("paid")).toString(), left.isPositive() ? left.toString() : "0.00", days,
                            rs.getBigDecimal("damaged").signum() > 0 && left.isPositive()
                                    ? (new Money(rs.getBigDecimal("damaged")).compareTo(left) > 0 ? left : new Money(rs.getBigDecimal("damaged"))).toString()
                                    : null);
                })
                .list();
        return new SupplierInvoices(today, rows);
    }

    @Transactional(readOnly = true)
    List<DebtDoc> docs(Actor actor, Side side, Long branchId, long counterpartyId) {
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        LocalDate today = today();
        List<Long> branches = branchId != null ? List.of(branchId)
                : jdbc.sql("SELECT DISTINCT branch_id FROM party_ledger WHERE counterparty_id = :c AND side = :s ORDER BY 1")
                        .param("c", counterpartyId).param("s", side.name()).query(Long.class).list();
        List<DebtDoc> out = new ArrayList<>();
        for (long b : branches) {
            String name = jdbc.sql("SELECT name FROM branch WHERE id = :b").param("b", b).query(String.class).single();
            for (PartyLedger.OpenDoc d : parties.openDocs(b, counterpartyId, side)) {
                int overdue = d.dueDate() != null && d.dueDate().isBefore(today) && d.open().isPositive()
                        ? (int) java.time.temporal.ChronoUnit.DAYS.between(d.dueDate(), today) : 0;
                out.add(new DebtDoc(b, name, d.type(), d.id(), d.number(), d.date(), d.dueDate(), d.open().toString(), overdue,
                        d.total().toString(), d.returned().toString(), d.paid().toString()));
            }
        }
        return out;
    }

    /**
     * Akt sverka (prototip holatida, SPEC 5.5): davr boshi qoldig'i, har hujjat (qarz oshdi / kamaydi) va davr oxiri. Musbat qoldiq —
     * mijoz (yoki kompaniya YB ga) qarzdor, manfiy — avans.
     */
    @Transactional(readOnly = true)
    Act act(Actor actor, Side side, long branchId, long counterpartyId, LocalDate from, LocalDate to) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        LocalDate t = to == null ? today() : to;
        LocalDate f = from == null ? t.withDayOfMonth(1) : from;
        if (f.isAfter(t)) {
            throw YuzplusException.badRequest("cash.periodInvalid");
        }
        record Party(String name, String tin) {}
        Party p = jdbc.sql("SELECT name, tin FROM counterparty WHERE id = :c")
                .param("c", counterpartyId)
                .query((rs, n) -> new Party(rs.getString("name"), rs.getString("tin")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        String branch = jdbc.sql("SELECT name FROM branch WHERE id = :b").param("b", branchId).query(String.class).single();
        Money opening = new Money(jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = :s
                  AND (occurred_at AT TIME ZONE 'Asia/Tashkent')::date < :f""")
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .param("f", java.sql.Date.valueOf(f))
                .query(BigDecimal.class)
                .single());
        record Raw(java.time.Instant at, LocalDate date, String type, long id, String number, String note, Money amount, BigDecimal damaged) {}
        List<Raw> raw = jdbc.sql("""
                SELECT pl.occurred_at, coalesce(rc.invoice_date, ek.waybill_date, (pl.occurred_at AT TIME ZONE 'Asia/Tashkent')::date) AS d,
                       pl.doc_type, pl.doc_id, pl.doc_number, pl.note, pl.amount,
                       CASE WHEN rc.id IS NOT NULL AND pl.amount > 0 THEN (SELECT coalesce(sum(yuzplus_qty_amount(dl.price, dl.damaged_qty, dl.product_id)), 0) FROM receipt_line dl
                            WHERE dl.receipt_id = rc.id AND dl.damaged_qty > 0 AND dl.price IS NOT NULL) ELSE 0 END AS damaged
                FROM party_ledger pl
                     LEFT JOIN receipt rc ON pl.side = 'SUPPLIER' AND pl.doc_type = 'KR' AND rc.id = pl.doc_id
                     -- O15: KK qarzi hujjat sanasi — yuk xati sanasi (tuzatish/bekor qilish yozuvlari — o'z sanasida)
                     LEFT JOIN expected_receipt ek ON pl.side = 'SUPPLIER' AND pl.doc_type = 'KK' AND pl.note IS NULL AND ek.id = pl.doc_id
                WHERE pl.branch_id = :b AND pl.counterparty_id = :c AND pl.side = :s
                  AND (pl.occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t
                ORDER BY pl.occurred_at, pl.id LIMIT 5000""")
                .param("b", branchId)
                .param("c", counterpartyId)
                .param("s", side.name())
                .param("f", java.sql.Date.valueOf(f))
                .param("t", java.sql.Date.valueOf(t))
                .query((rs, n) -> new Raw(rs.getTimestamp("occurred_at").toInstant(), rs.getDate("d").toLocalDate(), rs.getString("doc_type"),
                        rs.getLong("doc_id"), rs.getString("doc_number"), rs.getString("note"), new Money(rs.getBigDecimal("amount")),
                        rs.getBigDecimal("damaged")))
                .list();
        Money balance = opening;
        Money debit = Money.ZERO;
        Money credit = Money.ZERO;
        Money damaged = Money.ZERO;
        List<ActLine> lines = new ArrayList<>();
        for (Raw r : raw) {
            balance = balance.plus(r.amount());
            Money abs = r.amount().isNegative() ? Money.ZERO.minus(r.amount()) : r.amount();
            if (r.amount().isNegative()) {
                credit = credit.plus(abs);
            } else {
                debit = debit.plus(abs);
            }
            boolean dmg = r.damaged() != null && r.damaged().signum() > 0;
            if (dmg) {
                damaged = damaged.plus(new Money(r.damaged()));
            }
            lines.add(new ActLine(r.at(), r.date(), r.type(), r.id(), r.number(), r.note(), r.amount().isNegative() ? "0.00" : abs.toString(),
                    r.amount().isNegative() ? abs.toString() : "0.00", balance.toString(), dmg ? new Money(r.damaged()).toString() : null));
        }
        return new Act(counterpartyId, p.name(), p.tin(), branchId, branch, f, t, opening.toString(), debit.toString(), credit.toString(),
                balance.toString(), lines,
                // Qarzdagi qismi: yakuniy qarzdan oshmaydi; qarz yoʻq (yoki avans) — koʻrsatilmaydi
                damaged.isPositive() && balance.isPositive() ? (damaged.compareTo(balance) > 0 ? balance : damaged).toString() : null,
                side == Side.SUPPLIER ? bonus(branchId, counterpartyId, f, t) : null);
    }

    /**
     * CH1 (egasi 04.12.2026): taʼminotchi aktida chegirma (bonus) hisobi — `supplier_bonus_ledger` dan (filial boʻyicha). Chegirma
     * qarzdan ayrilmaydi (SPEC 5.1), shuning uchun qarz jadvaliga qoʻshilmaydi — alohida, maʼlumot uchun.
     */
    ActBonus bonus(long branchId, long supplierId, LocalDate f, LocalDate t) {
        Money opening = new Money(jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM supplier_bonus_ledger WHERE branch_id = :b AND supplier_id = :s
                  AND (occurred_at AT TIME ZONE 'Asia/Tashkent')::date < :f""")
                .param("b", branchId)
                .param("s", supplierId)
                .param("f", java.sql.Date.valueOf(f))
                .query(BigDecimal.class)
                .single());
        record Raw(LocalDate date, String type, long id, String number, Long receiptId, String receiptNumber, LocalDate receiptDate, Money amount) {}
        List<Raw> raw = jdbc.sql("""
                SELECT (l.occurred_at AT TIME ZONE 'Asia/Tashkent')::date AS d, l.doc_type, l.doc_id, l.doc_number, r.id AS receipt_id,
                       r.number AS receipt_number, r.receipt_date, l.amount
                FROM supplier_bonus_ledger l
                     LEFT JOIN supplier_bonus sb ON l.doc_type = 'BNS' AND sb.id = l.doc_id
                     LEFT JOIN receipt r ON r.id = CASE WHEN l.doc_type = 'BNS' THEN sb.receipt_id WHEN l.doc_type = 'KR' THEN l.doc_id END
                WHERE l.branch_id = :b AND l.supplier_id = :s AND (l.occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t
                ORDER BY l.occurred_at, l.id LIMIT 5000""")
                .param("b", branchId)
                .param("s", supplierId)
                .param("f", java.sql.Date.valueOf(f))
                .param("t", java.sql.Date.valueOf(t))
                .query((rs, n) -> new Raw(rs.getDate("d").toLocalDate(), rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        rs.getObject("receipt_id", Long.class), rs.getString("receipt_number"),
                        rs.getDate("receipt_date") == null ? null : rs.getDate("receipt_date").toLocalDate(), new Money(rs.getBigDecimal("amount"))))
                .list();
        if (raw.isEmpty() && opening.isZero()) {
            return null;
        }
        Money accrued = Money.ZERO;
        Money used = Money.ZERO;
        List<ActBonusLine> accruals = new ArrayList<>();
        List<ActBonusLine> uses = new ArrayList<>();
        for (Raw r : raw) {
            ActBonusLine line = new ActBonusLine(r.date(), r.type(), r.id(), r.number(), r.receiptId(), r.receiptNumber(), r.receiptDate(),
                    r.amount().toString());
            if ("BNS".equals(r.type())) {
                accrued = accrued.plus(r.amount());
                accruals.add(line);
            } else {
                used = used.minus(r.amount());
                uses.add(line);
            }
        }
        return new ActBonus(opening.toString(), accrued.toString(), used.toString(), opening.plus(accrued).minus(used).toString(),
                List.copyOf(accruals), List.copyOf(uses));
    }
}
