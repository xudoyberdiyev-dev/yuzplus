package uz.yuzplus.reporting.home;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.DebtSummaries;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.reporting.director.DirectorHomeKpis;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * Direktor / Admin / Buxgalter bosh sahifasi (barcha filiallar) va Filial rahbari bosh sahifasi (o'z filiali) (SPEC 8): 4 karta (Savdo — sof, Mijozlar qarzi, Ta'minotchilarga qarz, Xarajatlar), filiallar kesimi,
 * «Diqqat talab qiladi», eng katta qarzdorlar. Savdo = sotuv − qaytarishlar (QM) − yetkazilmaganlar (bekor qilingan sotuv), QQS bilan
 * (SPEC 6). To'lov turi: Naqd / Perechisleniye / Online — sotuvda buyurtmaning to'lov turi, xarajatda hisob turi (kassa / bank / Terminal).
 * Qarzlar — finance modulining {@link DebtSummaries} API'sidan («Mijozlar qarzi» sahifasi bilan bir manba).
 */
@Service
class DirectorHome {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final int TOP = 5;
    /** «Hammasi» filtridagi 11 katak (Rad etilgan va Bekor qilingan kirmaydi). */
    static final List<String> STATUSES = List.of("DRAFT", "PENDING_APPROVAL", "QUEUED", "PICKING", "MARKING", "CHECKING", "DOCUMENTING",
            "LOADING", "IN_TRANSIT", "DELIVERED", "UNDELIVERED");

    /** Jami va to'lov turi bo'yicha: Naqd / Perechisleniye / Online. */
    record ByPayment(String total, String cash, String transfer, String online) {}

    record DebtCard(String debt, String overdue, String advance) {}

    /**
     * Filial qatori: jamlar va to'lov turi bo'yicha (prototip «To'lov turlari bo'yicha» jadvali), muddati o'tgan mijoz qarzi, qoldiq
     * tannarxda (faqat prices.cost bilan), pul — filialning barcha faol kassa / bank / terminal hisoblari qoldig'i.
     */
    record BranchRow(long id, String name, String sales, String customerDebt, String supplierDebt, String expenses, ByPayment salesBy,
            ByPayment customerDebtBy, ByPayment supplierDebtBy, ByPayment expensesBy, String overdue,
            @Schema(nullable = true, description = "Faqat tannarx ko'rish ruxsati (prices.cost) bilan") String stockValue, String money,
            @Schema(description = "DB2-4: shu filialda foydalanuvchi tasdigʻini kutayotgan hujjatlar soni") int approvals) {}

    /**
     * DB2-1 «Tasdigʻingizni kutmoqda» qatori — faqat foydalanuvchi tasdiqlay oladigan tur (ruxsat boʻyicha), soni 0 boʻlsa ham.
     * kind: CASH_OUT (kassa/bank chiqimi), YT (taʼminotchiga toʻlov), DAY_CLOSE (kassa kunini yopish), WRITE_OFF (hisobdan chiqarish),
     * INVENTORY (inventarizatsiya tekshiruvi), ORDER (limitdan oshgan buyurtma, Direktor darajasi), BELOW_COST (TK-9: tannarxdan past
     * sotuvli buyurtma — Direktor yoki Bosh admin).
     */
    record Approval(String kind, int count,
            @Schema(nullable = true, description = "Summa; hisobdan chiqarishda — tannarx (faqat prices.cost bilan), inventarizatsiyada — yoʻq") String amount,
            @Schema(nullable = true, description = "Faqat DAY_CLOSE: sanalgan va kutilgan naqd farqi (jami)") String diff,
            @Schema(nullable = true, description = "Faqat DAY_CLOSE: bitta kassa boʻlsa — filial nomi") String branchName,
            String href) {}

    /** DB2-2 «Kassada hozir»: faol hisoblar qoldigʻi — naqd (kassa) va bank (bank + terminal). */
    record CashNow(String total, String cash, String bank) {}

    /**
     * V1Y-6 DB1: oy boshidan (1-kundan bugungacha, Asia/Tashkent) KPI — tanlangan davrdan qatʼi nazar. Savdo — Savdo kartasi bilan bir manba
     * (sof, QQS bilan); reja — operator rejalari yigʻindisi (DH5); prognoz — savdo ÷ oʻtgan kunlar × oydagi kunlar; yalpi foyda va marja —
     * DH1 (faqat prices.cost); tushgan pul — mijoz toʻlovlari (DH6); inkassatsiya — tushgan pul ÷ savdo; pul necha kunga yetadi — kassa +
     * bank qoldigʻi (cashNow) ÷ oxirgi 30 kun oʻrtacha kunlik chiqimi (pul jurnali, ichki oʻtkazmasiz).
     */
    record MonthKpi(@Schema(description = "YYYY-MM") String month, int elapsedDays, int monthDays, String sales,
            @Schema(nullable = true, description = "Oy rejasi (QQS bilan); reja yoʻq — null") String plan,
            @Schema(nullable = true, description = "Savdo ÷ reja, %") Integer planPct,
            @Schema(description = "Oy oxiri prognozi (chiziqli)") String forecast,
            @Schema(nullable = true, description = "Prognoz ÷ reja, %") Integer forecastPct,
            @Schema(nullable = true, description = "Yalpi foyda (QQSsiz) — faqat tannarx koʻrish ruxsati (prices.cost) bilan") String gross,
            @Schema(nullable = true, description = "Marja % (1 kasr) — faqat prices.cost bilan; savdo yoʻq — null") String marginPct,
            @Schema(description = "Oy boshidan mijozlardan tushgan pul") String collected,
            @Schema(nullable = true, description = "Inkassatsiya: tushgan pul ÷ savdo, %; savdo yoʻq — null") Integer collectionPct,
            @Schema(nullable = true, description = "Oxirgi 30 kun oʻrtacha kunlik chiqim (kassa/bank); chiqim yoʻq — null") String avgDailyOut,
            @Schema(nullable = true, description = "Pul qoldigʻi necha kunga yetadi; 30 kunda chiqim yoʻq — null") Integer cashDays,
            @Schema(description = "cashDays ≤ shu chegara — ogohlantirish") int cashWarnDays) {}

    /** branches — qarzi bor filiallar kodlari (vergul bilan). */
    record Debtor(long id, String name, String debt, String overdue, int maxOverdueDays, String branches) {}

    /** Savdo dinamikasi: kun bo'yicha sof savdo va sotuv hujjatlari soni. */
    record SalesDay(LocalDate date, String amount, int docs) {}

    record CountAmount(int count, String amount) {}

    record ExpiringBatches(int d0to30, int d31to60, int d61to90, int expired) {}

    record Attention(String overdue1to30, String overdue31to60, String overdue61to90, String overdue90plus, CountAmount directorOrders,
            CountAmount branchOrders, CountAmount cashApprovals, ExpiringBatches expiring, String supplierOverdue, String supplierToday, String supplierNext3Days,
            int receiptsToPost, String driverCash, int bonusDue, int zoneTransfersPending, int transfersInTransit,
            int writeOffsPending, int transferShortagesOpen, int inventoryCheck, int inventoryCounting, int supplierReturnsPending,
            int branchSalesToReceive, int branchSaleShortagesOpen,
            @Schema(description = "NQ: qizil chegaradan (filial sozlamasi, standart 48 soat) uzoq kutayotgan buyurtmalar") int stuckOrders) {}

    /**
     * Buyurtma holati katagi: soni va summasi — Hammasi / Bugungi (bugun kiritilgan) / Kechikkanlar (holatda 2 kundan
     * oshgan). Faol holatlar — hozirgi; Yetkazildi / Yetkazilmadi — davr ichida.
     */
    record StatusCell(String status, int count, String amount, int todayCount, String todayAmount, int staleCount, String staleAmount) {}

    /** Operator: sof savdo (QQS bilan) — o'zi kiritgan buyurtmalar bo'yicha. */
    record OperatorRow(long id, String name, String sales, int docs, @Schema(description = "Oxirgi 30 kunda sotuvi bor") boolean active) {}

    /** Ta'minotchi (xodim — «Kim nomiga» yoki korxona) hisobi, tannarxda (SPEC 6): davrda olib keldi / sotildi, hozir qoldi. */
    record SupplierStat(long id, String name, String brought, String sold, String left) {}

    /** Aktiv — davrda kirim qilgan; Passiv — davrda kirim yo'q, lekin qoldig'i bor. Har biri top 5. */
    record SupplierBlock(List<SupplierStat> active, List<SupplierStat> passive) {}

    record Home(LocalDate from, LocalDate to, LocalDate today, @Schema(nullable = true) Long branchId, ByPayment sales, DebtCard customerDebt,
            DebtCard supplierDebt, ByPayment expenses, ByPayment customerDebtBy, ByPayment supplierDebtBy, List<BranchRow> branches,
            Attention attention, List<Debtor> topDebtors, List<SalesDay> daily, int salesDocs, String avgSale,
            @Schema(description = "Filiallararo (guruh ichidagi) ochiq qarz — jamilarga kirmaydi") String groupDebt,
            int staleDays, List<StatusCell> orderStatuses, List<OperatorRow> operators,
            @Schema(nullable = true, description = "Faqat tannarx ko'rish ruxsati (prices.cost) bilan") SupplierBlock supplierStaff,
            @Schema(nullable = true, description = "Faqat tannarx ko'rish ruxsati (prices.cost) bilan") SupplierBlock supplierCompanies,
            @Schema(description = "Oldingi teng davr sof savdosi (U9: ↑/↓ %)") String salesPrev,
            @Schema(description = "Oldingi teng davr xarajatlari") String expensesPrev, List<Approval> approvals, CashNow cashNow,
            @Schema(description = "V1Y-6 DB1: oy boshidan KPI") MonthKpi monthKpi) {}

    private final JdbcClient jdbc;
    private final DebtSummaries debts;
    private final Clock clock;

    private final SystemSettings settings;
    private final DirectorHomeKpis kpis;

    DirectorHome(JdbcClient jdbc, DebtSummaries debts, Clock clock, SystemSettings settings, DirectorHomeKpis kpis) {
        this.settings = settings;
        this.kpis = kpis;
        this.jdbc = jdbc;
        this.debts = debts;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    static Money m(BigDecimal v) {
        return new Money(v == null ? BigDecimal.ZERO : v);
    }

    /** (filial, to'lov turi) → summa. */
    record Amount(long branchId, String kind, BigDecimal amount) {}

    @Transactional(readOnly = true)
    Home home(Actor actor, Set<String> perms, Long branchId, LocalDate from, LocalDate to) {
        boolean canSeeCost = perms.contains("prices.cost");
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        LocalDate today = today();
        LocalDate t = to == null ? today : to;
        LocalDate f = from == null ? t : from;
        if (f.isAfter(t)) {
            throw YuzplusException.badRequest("home.periodInvalid");
        }
        if (f.plusDays(366).isBefore(t)) {
            throw YuzplusException.badRequest("home.periodTooLong");
        }

        // Sof savdo: o'tkazilgan sotuv (bekor qilingan — yetkazilmagan — kirmaydi) − qaytarishlar, davr sanasi bo'yicha
        List<Amount> sales = salesByPayment(f, t, branchId);
        // Xarajatlar: o'tkazilgan chiqim (KO/BO, OUT); hisob turi → to'lov turi
        List<Amount> expenses = expensesByPayment(f, t, branchId);

        // U9: oldingi teng davr (masalan, 1–18.11 → 14–31.10) — asosiy raqamlarda ↑/↓ %
        long days = ChronoUnit.DAYS.between(f, t) + 1;
        LocalDate pf = f.minusDays(days);
        LocalDate pt = f.minusDays(1);
        String salesPrev = byPaymentTotal(salesByPayment(pf, pt, branchId)).toString();
        String expensesPrev = byPaymentTotal(expensesByPayment(pf, pt, branchId)).toString();

        DebtSummaries.Summary customers = debts.summary(actor, Side.CUSTOMER, branchId, TOP);
        DebtSummaries.Summary suppliers = debts.summary(actor, Side.SUPPLIER, branchId, 0);

        List<Amount> customerOpen = openByPayment("CUSTOMER", branchId);
        List<Amount> supplierOpen = openByPayment("SUPPLIER", branchId);
        Map<Long, BigDecimal> stock = canSeeCost ? perBranch("""
                SELECT sb.branch_id AS id, sum(yuzplus_qty_amount(b.cost, sb.qty, sb.product_id)) AS amount FROM stock_balance sb JOIN batch b ON b.id = sb.batch_id
                WHERE sb.qty > 0 AND (CAST(:b AS BIGINT) IS NULL OR sb.branch_id = :b) GROUP BY sb.branch_id""", branchId) : Map.of();
        Map<Long, BigDecimal> money = perBranch("""
                SELECT branch_id AS id, sum(balance) AS amount FROM money_account
                WHERE active AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY branch_id""", branchId);

        // Filiallar kesimi
        record Branch(long id, String name) {}
        List<Branch> branchList = jdbc.sql("""
                SELECT id, name FROM branch WHERE (CAST(:b AS BIGINT) IS NULL AND active) OR id = :b ORDER BY name""")
                .param("b", branchId).query(Branch.class).list();
        List<BranchRow> rows = new ArrayList<>();
        List<ApprovalRaw> approvalRaw = approvalRaw(perms, branchId, canSeeCost);
        // S1: barcha filiallar — har tomon uchun bitta soʻrov (avval har filialga alohida: 2 × filiallar soni)
        List<Long> ids = branchList.stream().map(Branch::id).toList();
        Map<Long, DebtSummaries.Summary> cBy = branchId == null ? debts.summaryByBranch(actor, Side.CUSTOMER, ids) : Map.of();
        Map<Long, DebtSummaries.Summary> sBy = branchId == null ? debts.summaryByBranch(actor, Side.SUPPLIER, ids) : Map.of();
        for (Branch b : branchList) {
            DebtSummaries.Summary c = branchId == null ? cBy.get(b.id()) : customers;
            DebtSummaries.Summary s = branchId == null ? sBy.get(b.id()) : suppliers;
            rows.add(new BranchRow(b.id(), b.name(), sum(sales, b.id()).toString(), c.debt(), s.debt(), sum(expenses, b.id()).toString(),
                    byPayment(only(sales, b.id())), byPayment(only(customerOpen, b.id())), byPayment(only(supplierOpen, b.id())),
                    byPayment(only(expenses, b.id())), c.overdue(), canSeeCost ? m(stock.get(b.id())).toString() : null,
                    m(money.get(b.id())).toString(),
                    approvalRaw.stream().filter(a -> a.branchId() == b.id()).mapToInt(ApprovalRaw::count).sum()));
        }

        // Savdo dinamikasi: kun bo'yicha sof savdo (Savdo kartasi bilan bir manba) va sotuv hujjatlari soni
        Map<LocalDate, BigDecimal> dayAmount = new HashMap<>();
        Map<LocalDate, Integer> dayDocs = new HashMap<>();
        jdbc.sql("""
                SELECT d, sum(amount) AS amount, sum(docs) AS docs FROM (
                    SELECT s.sale_date AS d, s.total AS amount, 1 AS docs FROM sale s
                    WHERE s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                    UNION ALL
                    SELECT r.return_date, -r.total, 0 FROM sales_return r
                    WHERE r.cancelled_at IS NULL AND r.return_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)
                ) x GROUP BY d""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query((rs, n) -> {
                    LocalDate d = rs.getDate("d").toLocalDate();
                    dayAmount.put(d, rs.getBigDecimal("amount"));
                    dayDocs.put(d, rs.getInt("docs"));
                    return d;
                })
                .list();
        List<SalesDay> daily = new ArrayList<>();
        int salesDocs = 0;
        for (LocalDate d = f; !d.isAfter(t); d = d.plusDays(1)) {
            int docs = dayDocs.getOrDefault(d, 0);
            salesDocs += docs;
            daily.add(new SalesDay(d, m(dayAmount.get(d)).toString(), docs));
        }
        Money net = byPaymentTotal(sales);
        String avgSale = salesDocs == 0 ? "0.00" : new Money(net.amount().divide(BigDecimal.valueOf(salesDocs), Money.SCALE, Money.ROUNDING)).toString();

        // Filiallararo ochiq qarz (FS): juftlik bo'yicha qoldiq, faqat musbat
        BigDecimal group = jdbc.sql("""
                SELECT coalesce(sum(greatest(x.amt, 0)), 0) FROM (
                    SELECT debtor_branch_id, creditor_branch_id, sum(amount) AS amt FROM branch_ledger
                    WHERE CAST(:b AS BIGINT) IS NULL OR debtor_branch_id = :b GROUP BY 1, 2) x""")
                .param("b", branchId).query(BigDecimal.class).single();

        Attention attention = attention(actor, branchId, today, customers);
        List<Debtor> top = customers.top().stream()
                .map(x -> new Debtor(x.counterpartyId(), x.name(), x.debt(), x.overdue(), x.maxOverdueDays(), debtorBranches(x.counterpartyId(), branchId)))
                .toList();
        CashNow cashNow = cashNow(branchId);
        return new Home(f, t, today, branchId, byPayment(sales), new DebtCard(customers.debt(), customers.overdue(), customers.advance()),
                new DebtCard(suppliers.debt(), suppliers.overdue(), suppliers.advance()), byPayment(expenses), byPayment(customerOpen),
                byPayment(supplierOpen), rows, attention, top, daily, salesDocs, avgSale, m(group).toString(),
                staleDays(), statuses(branchId, null, f, t, today), operators(branchId, f, t, today),
                canSeeCost ? suppliers(branchId, f, t, "owner_id", "employee", "full_name") : null,
                canSeeCost ? suppliers(branchId, f, t, "supplier_id", "counterparty", "name") : null, salesPrev, expensesPrev,
                approvals(perms, approvalRaw, canSeeCost), cashNow, monthKpi(actor, branchId, today, canSeeCost, cashNow));
    }

    /** V1Y-6 DB1: oy boshidan KPI (filial doirasi home() da tekshirilgan). */
    private MonthKpi monthKpi(Actor actor, Long branchId, LocalDate today, boolean canSeeCost, CashNow cashNow) {
        YearMonth month = YearMonth.from(today);
        int elapsed = today.getDayOfMonth();
        int days = month.lengthOfMonth();
        Money sales = byPaymentTotal(salesByPayment(month.atDay(1), today, branchId));
        Money plan = kpis.monthPlan(month, branchId);
        Money forecast = DirectorKpiMath.forecast(sales, elapsed, days);
        DirectorHomeKpis.Gross gross = canSeeCost ? kpis.currentMonthGross(actor, branchId) : null;
        Money collected = kpis.collectedThisMonth(actor, branchId);
        // Oxirgi 30 kun (bugun bilan) kassa / bank / terminal chiqimlari — pul jurnalidan, hisoblar orasidagi ichki oʻtkazma (IO) kirmaydi
        Money out = m(jdbc.sql("""
                SELECT coalesce(-sum(m.amount), 0) FROM money_move m JOIN money_account a ON a.id = m.account_id
                WHERE m.amount < 0 AND m.doc_type <> 'IO' AND m.move_date BETWEEN :f AND :t
                  AND (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b)""")
                .param("f", Date.valueOf(today.minusDays(DirectorKpiMath.OUT_WINDOW_DAYS - 1L))).param("t", Date.valueOf(today))
                .param("b", branchId).query(BigDecimal.class).single());
        Money avg = DirectorKpiMath.avgDailyOut(out);
        return new MonthKpi(month.toString(), elapsed, days, sales.toString(), plan == null ? null : plan.toString(),
                DirectorKpiMath.pct(sales, plan), forecast.toString(), DirectorKpiMath.pct(forecast, plan), gross == null ? null : gross.gross(),
                gross == null ? null : gross.marginPct(), collected.toString(), DirectorKpiMath.pct(collected, sales),
                avg == null ? null : avg.toString(), DirectorKpiMath.runwayDays(Money.ofStored(cashNow.total()), out), DirectorKpiMath.RUNWAY_WARN_DAYS);
    }

    /** (tur, filial) → soni, summasi, farqi; DAY_CLOSE da bitta yozuv boʻlsa — kassa va sana (havola uchun). */
    record ApprovalRaw(String kind, long branchId, int count, BigDecimal amount, BigDecimal diff, Long accountId, LocalDate closeDate,
            String branchName) {}

    /** Approval.kind tartibi va ruxsati: tur → kerakli ruxsatlardan biri. */
    static final List<String> APPROVAL_KINDS = List.of("CASH_OUT", "YT", "DAY_CLOSE", "WRITE_OFF", "INVENTORY", "ORDER", "BELOW_COST");

    static boolean canApprove(Set<String> perms, String kind) {
        return switch (kind) {
            case "CASH_OUT" -> perms.contains("cash.approve");
            case "YT" -> perms.contains("payments.ytApprove");
            case "DAY_CLOSE" -> perms.contains("cash.closeApprove");
            case "WRITE_OFF" -> perms.contains("hc.approve") || perms.contains("hc.director");
            case "INVENTORY" -> perms.contains("inventory.approve") || perms.contains("inventory.director");
            case "ORDER" -> perms.contains("approvals.director");
            case "BELOW_COST" -> perms.contains("approvals.director") || perms.contains("approvals.belowCost");
            default -> false;
        };
    }

    /**
     * DB2-1: foydalanuvchi tasdigʻini kutayotgan hujjatlar — filial va tur boʻyicha (filial filtri bilan). Hisobdan chiqarish: Direktor
     * darajasidagisi (needs_director) faqat hc.director bilan, qolgani hc.approve bilan (BranchHome.approvals bilan bir qoida).
     */
    List<ApprovalRaw> approvalRaw(Set<String> perms, Long branchId, boolean canSeeCost) {
        List<String> parts = new ArrayList<>();
        if (canApprove(perms, "CASH_OUT")) {
            parts.add("""
                    SELECT 'CASH_OUT' AS kind, branch_id, count(*) AS cnt, sum(amount) AS amount, CAST(NULL AS NUMERIC) AS diff,
                           CAST(NULL AS BIGINT) AS acct, CAST(NULL AS DATE) AS close_date
                    FROM (SELECT branch_id, amount FROM cash_op WHERE status = 'PENDING'
                          UNION ALL SELECT branch_id, amount FROM money_transfer WHERE status = 'PENDING') x
                    WHERE CAST(:b AS BIGINT) IS NULL OR branch_id = :b GROUP BY branch_id""");
        }
        if (canApprove(perms, "YT")) {
            parts.add("""
                    SELECT 'YT', branch_id, count(*), sum(amount), NULL, NULL, NULL
                    FROM supplier_payment WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY branch_id""");
        }
        if (canApprove(perms, "DAY_CLOSE")) {
            parts.add("""
                    SELECT 'DAY_CLOSE', a.branch_id, count(*), sum(c.counted), sum(c.diff), min(c.account_id), min(c.close_date)
                    FROM cash_day_close c JOIN money_account a ON a.id = c.account_id
                    WHERE c.status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b) GROUP BY a.branch_id""");
        }
        if (canApprove(perms, "WRITE_OFF")) {
            parts.add("""
                    SELECT 'WRITE_OFF', branch_id, count(*), %s, NULL, NULL, NULL
                    FROM write_off WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                      AND ((needs_director AND :hcDir) OR (NOT needs_director AND :hc)) GROUP BY branch_id"""
                    .formatted(canSeeCost ? "sum(total_cost)" : "CAST(NULL AS NUMERIC)"));
        }
        if (canApprove(perms, "INVENTORY")) {
            parts.add("""
                    SELECT 'INVENTORY', branch_id, count(*), NULL, NULL, NULL, NULL
                    FROM inventory_count WHERE status = 'CHECK' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY branch_id""");
        }
        if (canApprove(perms, "ORDER")) {
            parts.add("""
                    SELECT 'ORDER', branch_id, count(*), sum(total), NULL, NULL, NULL
                    FROM sales_order WHERE status = 'PENDING_APPROVAL' AND approval_level = 'DIRECTOR' AND below_cost_reason IS NULL
                      AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY branch_id""");
        }
        if (canApprove(perms, "BELOW_COST")) {
            parts.add("""
                    SELECT 'BELOW_COST', branch_id, count(*), sum(total), NULL, NULL, NULL
                    FROM sales_order WHERE status = 'PENDING_APPROVAL' AND below_cost_reason IS NOT NULL
                      AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY branch_id""");
        }
        if (parts.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT x.*, br.name AS branch_name FROM (" + String.join("\nUNION ALL\n", parts) + ") x(kind, branch_id, cnt, amount, diff, acct, close_date) JOIN branch br ON br.id = x.branch_id")
                .param("b", branchId)
                .param("hcDir", perms.contains("hc.director"))
                .param("hc", perms.contains("hc.approve"))
                .query((rs, n) -> {
                    Date d = rs.getDate("close_date");
                    long acct = rs.getLong("acct");
                    return new ApprovalRaw(rs.getString("kind"), rs.getLong("branch_id"), rs.getInt("cnt"), rs.getBigDecimal("amount"),
                            rs.getBigDecimal("diff"), rs.wasNull() ? null : acct, d == null ? null : d.toLocalDate(), rs.getString("branch_name"));
                })
                .list();
    }

    static List<Approval> approvals(Set<String> perms, List<ApprovalRaw> raw, boolean canSeeCost) {
        List<Approval> out = new ArrayList<>();
        for (String kind : APPROVAL_KINDS) {
            if (!canApprove(perms, kind)) {
                continue;
            }
            List<ApprovalRaw> of = raw.stream().filter(r -> r.kind().equals(kind)).toList();
            int count = of.stream().mapToInt(ApprovalRaw::count).sum();
            boolean money = !"INVENTORY".equals(kind) && (!"WRITE_OFF".equals(kind) || canSeeCost);
            Money amount = Money.ZERO;
            Money diff = Money.ZERO;
            for (ApprovalRaw r : of) {
                amount = amount.plus(m(r.amount()));
                diff = diff.plus(m(r.diff()));
            }
            boolean single = "DAY_CLOSE".equals(kind) && count == 1;
            ApprovalRaw one = single ? of.getFirst() : null;
            String href = switch (kind) {
                case "CASH_OUT" -> "/cash?tab=ops";
                case "YT" -> "/payments?tab=yt";
                case "DAY_CLOSE" -> one != null && one.accountId() != null ? "/cash/close?acct=" + one.accountId() + "&date=" + one.closeDate() : "/cash";
                case "WRITE_OFF" -> "/write-offs?status=PENDING";
                case "INVENTORY" -> "/inventory-counts?status=CHECK";
                default -> "/approvals";
            };
            out.add(new Approval(kind, count, money ? amount.toString() : null, "DAY_CLOSE".equals(kind) ? diff.toString() : null,
                    one != null ? one.branchName() : null, href));
        }
        return out;
    }

    /** DB2-2: faol hisoblar qoldigʻi — naqd (CASH) va bank (BANK + TERMINAL). */
    private CashNow cashNow(Long branchId) {
        record Split(BigDecimal cash, BigDecimal bank) {}
        Split s = jdbc.sql("""
                SELECT coalesce(sum(balance) FILTER (WHERE kind = 'CASH'), 0) AS cash, coalesce(sum(balance) FILTER (WHERE kind <> 'CASH'), 0) AS bank
                FROM money_account WHERE active AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Split.class).single();
        Money cash = m(s.cash());
        Money bank = m(s.bank());
        return new CashNow(cash.plus(bank).toString(), cash.toString(), bank.toString());
    }

    /** Sof savdo: o'tkazilgan sotuv (bekor qilingan — yetkazilmagan — kirmaydi) − qaytarishlar, davr sanasi bo'yicha. */
    List<Amount> salesByPayment(LocalDate f, LocalDate t, Long branchId) {
        return jdbc.sql("""
                SELECT branch_id, kind, sum(amount) AS amount FROM (
                    SELECT s.branch_id, o.payment_type AS kind, s.total AS amount
                    FROM sale s JOIN sales_order o ON o.id = s.order_id
                    WHERE s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                    UNION ALL
                    SELECT r.branch_id, o.payment_type, -r.total
                    FROM sales_return r JOIN sales_order o ON o.id = r.order_id
                    WHERE r.cancelled_at IS NULL AND r.return_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)
                ) x GROUP BY branch_id, kind""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query(Amount.class).list();
    }

    /** Xarajatlar: o'tkazilgan chiqim (KO/BO, OUT); hisob turi → to'lov turi. */
    private List<Amount> expensesByPayment(LocalDate f, LocalDate t, Long branchId) {
        return jdbc.sql("""
                SELECT c.branch_id,
                       CASE a.kind WHEN 'CASH' THEN 'CASH' WHEN 'BANK' THEN 'TRANSFER' ELSE 'ONLINE' END AS kind,
                       sum(c.amount) AS amount
                FROM cash_op c JOIN money_account a ON a.id = c.account_id
                WHERE c.direction = 'OUT' AND c.status = 'POSTED' AND c.source NOT IN ('SHORTAGE', 'ADVANCE') AND c.op_date BETWEEN :f AND :t
                  AND (CAST(:b AS BIGINT) IS NULL OR c.branch_id = :b)
                GROUP BY 1, 2""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query(Amount.class).list();
    }

    /** Buyurtma kechikishi (kun) — Sozlamalar → Savdo ({@code orderLateDays}). */
    int staleDays() {
        return settings.intValue(SettingKey.orderLateDays);
    }

    /** Buyurtma holatlari: createdBy berilsa — faqat shu xodim kiritgan buyurtmalar (Operator bosh sahifasi). */
    List<StatusCell> statuses(Long branchId, Long createdBy, LocalDate f, LocalDate t, LocalDate today) {
        Map<String, StatusCell> by = new HashMap<>();
        jdbc.sql("""
                SELECT status, count(*) AS cnt, sum(total) AS amt,
                       count(*) FILTER (WHERE (created_at AT TIME ZONE 'Asia/Tashkent')::date = :d) AS today_cnt,
                       sum(total) FILTER (WHERE (created_at AT TIME ZONE 'Asia/Tashkent')::date = :d) AS today_amt,
                       count(*) FILTER (WHERE status NOT IN ('DELIVERED', 'UNDELIVERED') AND status_changed_at < :stale) AS stale_cnt,
                       sum(total) FILTER (WHERE status NOT IN ('DELIVERED', 'UNDELIVERED') AND status_changed_at < :stale) AS stale_amt
                FROM sales_order
                WHERE status NOT IN ('REJECTED', 'CANCELLED') AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                  AND (CAST(:e AS BIGINT) IS NULL OR created_by = :e)
                  AND (status NOT IN ('DELIVERED', 'UNDELIVERED') OR (status_changed_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t)
                GROUP BY status""")
                .param("d", Date.valueOf(today))
                .param("stale", Timestamp.from(clock.instant().minus(Duration.ofDays(staleDays()))))
                .param("b", branchId)
                .param("e", createdBy)
                .param("f", Date.valueOf(f))
                .param("t", Date.valueOf(t))
                .query((rs, n) -> {
                    String st = rs.getString("status");
                    by.put(st, new StatusCell(st, rs.getInt("cnt"), m(rs.getBigDecimal("amt")).toString(), rs.getInt("today_cnt"),
                            m(rs.getBigDecimal("today_amt")).toString(), rs.getInt("stale_cnt"), m(rs.getBigDecimal("stale_amt")).toString()));
                    return st;
                })
                .list();
        return STATUSES.stream().map(st -> by.getOrDefault(st, new StatusCell(st, 0, "0.00", 0, "0.00", 0, "0.00"))).toList();
    }

    private record SupplierRaw(long id, BigDecimal brought, BigDecimal sold, BigDecimal remain) {}

    /** key — receipt ustuni (owner_id / supplier_id), nameTable/nameColumn — nom manbai. Faqat ichki konstantalar bilan chaqiriladi. */
    private SupplierBlock suppliers(Long branchId, LocalDate f, LocalDate t, String key, String nameTable, String nameColumn) {
        List<SupplierRaw> raw = jdbc.sql("""
                WITH src AS (SELECT b.id AS batch_id, b.cost, r.%1$s AS party
                             FROM batch b JOIN receipt_line l ON l.id = b.source_id JOIN receipt r ON r.id = l.receipt_id
                             WHERE b.source_type = 'KR' AND r.%1$s IS NOT NULL AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)),
                     mv AS (SELECT m.batch_id,
                                   sum(m.qty) FILTER (WHERE m.doc_type = 'KR') AS brought,
                                   -sum(m.qty) FILTER (WHERE m.doc_type IN ('SV', 'QM')) AS sold
                            FROM stock_move m JOIN src ON src.batch_id = m.batch_id
                            WHERE (m.occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t
                            GROUP BY m.batch_id),
                     bal AS (SELECT sb.batch_id, sum(sb.qty) AS qty FROM stock_balance sb JOIN src ON src.batch_id = sb.batch_id GROUP BY sb.batch_id)
                SELECT src.party AS id, sum(coalesce(mv.brought, 0) * src.cost) AS brought, sum(coalesce(mv.sold, 0) * src.cost) AS sold,
                       sum(coalesce(bal.qty, 0) * src.cost) AS remain
                FROM src LEFT JOIN mv ON mv.batch_id = src.batch_id LEFT JOIN bal ON bal.batch_id = src.batch_id
                GROUP BY src.party""".formatted(key))
                .param("b", branchId).param("f", Date.valueOf(f)).param("t", Date.valueOf(t))
                .query(SupplierRaw.class).list();
        if (raw.isEmpty()) {
            return new SupplierBlock(List.of(), List.of());
        }
        Map<Long, String> names = new HashMap<>();
        jdbc.sql("SELECT id, %s AS name FROM %s WHERE id IN (:ids)".formatted(nameColumn, nameTable))
                .param("ids", raw.stream().map(SupplierRaw::id).toList())
                .query((rs, n) -> names.put(rs.getLong("id"), rs.getString("name")))
                .list();
        java.util.function.Function<SupplierRaw, SupplierStat> stat = r -> new SupplierStat(r.id(), names.getOrDefault(r.id(), "—"),
                m(r.brought()).toString(), m(r.sold()).toString(), m(r.remain()).toString());
        List<SupplierStat> active = raw.stream().filter(r -> m(r.brought()).isPositive())
                .sorted(java.util.Comparator.comparing((SupplierRaw r) -> m(r.brought())).reversed())
                .limit(TOP).map(stat).toList();
        List<SupplierStat> passive = raw.stream().filter(r -> !m(r.brought()).isPositive() && m(r.remain()).isPositive())
                .sorted(java.util.Comparator.comparing((SupplierRaw r) -> m(r.remain())).reversed())
                .limit(TOP).map(stat).toList();
        return new SupplierBlock(active, passive);
    }

    private List<OperatorRow> operators(Long branchId, LocalDate f, LocalDate t, LocalDate today) {
        // Savdo kartasi bilan bir manba: o'tkazilgan sotuv − qaytarishlar, buyurtmani kiritgan xodim bo'yicha
        return jdbc.sql("""
                SELECT e.id, e.full_name AS name, sum(x.amount) AS amount, sum(x.docs) AS docs,
                       EXISTS (SELECT 1 FROM sale s2 JOIN sales_order o2 ON o2.id = s2.order_id
                               WHERE o2.created_by = e.id AND s2.status = 'POSTED' AND s2.sale_date BETWEEN :d30 AND :d
                                 AND (CAST(:b AS BIGINT) IS NULL OR s2.branch_id = :b)) AS active
                FROM (
                    SELECT o.created_by AS emp, s.total AS amount, 1 AS docs
                    FROM sale s JOIN sales_order o ON o.id = s.order_id
                    WHERE s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                    UNION ALL
                    SELECT o.created_by, -r.total, 0
                    FROM sales_return r JOIN sales_order o ON o.id = r.order_id
                    WHERE r.cancelled_at IS NULL AND r.return_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)
                ) x JOIN employee e ON e.id = x.emp
                GROUP BY e.id, e.full_name ORDER BY amount DESC, e.full_name LIMIT :top""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId).param("top", TOP)
                .param("d", Date.valueOf(today)).param("d30", Date.valueOf(today.minusDays(29)))
                .query((rs, n) -> new OperatorRow(rs.getLong("id"), rs.getString("name"), m(rs.getBigDecimal("amount")).toString(),
                        rs.getInt("docs"), rs.getBoolean("active")))
                .list();
    }

    private Attention attention(Actor actor, Long branchId, LocalDate today, DebtSummaries.Summary customers) {
        record Ca(int count, BigDecimal amount) {}
        Ca orders = jdbc.sql("""
                SELECT count(*) AS count, sum(total) AS amount FROM sales_order
                WHERE status = 'PENDING_APPROVAL' AND approval_level = 'DIRECTOR' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Ca.class).single();
        Ca branchOrders = jdbc.sql("""
                SELECT count(*) AS count, sum(total) AS amount FROM sales_order
                WHERE status = 'PENDING_APPROVAL' AND approval_level = 'BRANCH' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Ca.class).single();
        Ca cash = jdbc.sql("""
                SELECT count(*) AS count, sum(amount) AS amount FROM cash_op
                WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Ca.class).single();
        // Muddati tugaydigan partiyalar (qoldig'i bor): 0–30 / 31–60 / 61–90 kun; muddati o'tganlar alohida
        ExpiringBatches expiring = jdbc.sql("""
                SELECT count(*) FILTER (WHERE e.expiry_date >= :d AND e.expiry_date <= :d30) AS d0to30,
                       count(*) FILTER (WHERE e.expiry_date > :d30 AND e.expiry_date <= :d60) AS d31to60,
                       count(*) FILTER (WHERE e.expiry_date > :d60 AND e.expiry_date <= :d90) AS d61to90,
                       count(*) FILTER (WHERE e.expiry_date < :d) AS expired
                FROM (SELECT DISTINCT sb.branch_id, b.id, b.expiry_date
                      FROM stock_balance sb JOIN batch b ON b.id = sb.batch_id
                      WHERE sb.qty > 0 AND b.expiry_date <= :d90 AND (CAST(:b AS BIGINT) IS NULL OR sb.branch_id = :b)) e""")
                .param("d", Date.valueOf(today)).param("d30", Date.valueOf(today.plusDays(30)))
                .param("d60", Date.valueOf(today.plusDays(60))).param("d90", Date.valueOf(today.plusDays(90))).param("b", branchId)
                .query(ExpiringBatches.class).single();
        int receipts = jdbc.sql("""
                SELECT count(*) FROM receipt WHERE status = 'ACCEPTED' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        BigDecimal driver = jdbc.sql("""
                SELECT coalesce(sum(s.cash_collected), 0) FROM trip_stop s JOIN trip t ON t.id = s.trip_id
                WHERE s.active AND s.cash_collected > 0 AND s.cash_payment_id IS NULL AND s.cash_accept_id IS NULL AND t.status IN ('IN_TRANSIT', 'RETURN_WAIT')
                  AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)""")
                .param("b", branchId).query(BigDecimal.class).single();
        // Bonus tasdig'i (SPEC 8): chegirmali o'tkazilgan kirim, BNS hali yo'q, tasdiqlash sanasi kelgan
        int bonusDue = jdbc.sql("""
                SELECT count(*) FROM receipt r
                WHERE r.status = 'POSTED' AND r.discount_kind IS NOT NULL AND r.discount_date <= :d
                  AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)
                  AND NOT EXISTS (SELECT 1 FROM supplier_bonus sb WHERE sb.receipt_id = r.id)
                  AND NOT EXISTS (SELECT 1 FROM supplier_bonus_decline sd WHERE sd.receipt_id = r.id)""")
                .param("d", Date.valueOf(today)).param("b", branchId).query(Integer.class).single();
        // Karantindan sotuvga ochiq zonaga ko'chirish — tasdiq kutmoqda (ZK, transfer.quar)
        int zonePending = jdbc.sql("""
                SELECT count(*) FROM zone_transfer WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        // Yo'ldagi ombor ko'chirishlari (OK: jo'natilgan, hali qabul qilinmagan) — SPEC 7 «Diqqat»
        int inTransit = jdbc.sql("""
                SELECT count(*) FROM warehouse_transfer WHERE status = 'IN_TRANSIT' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        // Filiallararo savdo: xaridor filialga yo'lda (FS, transfer.receive) — filial tanlanganda shu filial xaridor bo'lganlari
        int branchSalesToReceive = jdbc.sql("""
                SELECT count(*) FROM branch_sale WHERE status = 'IN_TRANSIT' AND (CAST(:b AS BIGINT) IS NULL OR buyer_branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        // Hisobdan chiqarish — tasdiq kutmoqda (HC, hc.approve / hc.director)
        int writeOffPending = jdbc.sql("""
                SELECT count(*) FROM write_off WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        // YB ga qaytarish — tasdiq kutmoqda (QY, qy.approve)
        int supplierReturnPending = jdbc.sql("""
                SELECT count(*) FROM supplier_return WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        // OK kamomadi hal qilinmagan (qaytarilmagan va hisobdan chiqarish rad etilmagan hujjati yo'q) — transfer.resolve
        int shortagesOpen = jdbc.sql("""
                SELECT count(*) FROM warehouse_transfer t
                WHERE t.status = 'RECEIVED' AND t.shortage_qty > 0 AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)
                  AND NOT EXISTS (SELECT 1 FROM warehouse_transfer_resolution r LEFT JOIN write_off w ON w.id = r.write_off_id
                                  WHERE r.transfer_id = t.id AND (r.kind = 'RETURN' OR w.status <> 'REJECTED'))""")
                .param("b", branchId).query(Integer.class).single();
        // FS kamomadi: hal qilinmagan yoki oxirgi HC rad etilgan (xaridor yoki sotuvchi filial — ikkalasi ham hal qilishi mumkin)
        int branchSaleShortagesOpen = jdbc.sql("""
                SELECT count(*) FROM branch_sale t
                WHERE t.status = 'RECEIVED' AND t.shortage_qty > 0
                  AND (CAST(:b AS BIGINT) IS NULL OR t.buyer_branch_id = :b OR t.seller_branch_id = :b)
                  AND NOT EXISTS (SELECT 1 FROM branch_sale_resolution r LEFT JOIN write_off w ON w.id = r.write_off_id
                                  WHERE r.sale_id = t.id AND (r.kind = 'RETURN' OR w.status <> 'REJECTED'))""")
                .param("b", branchId).query(Integer.class).single();
        // Inventarizatsiya: tekshiruvda (tasdiq kutmoqda) va sanoq ketmoqda — zona qulfi (T12-audit №23, qotib qolish nuqtasi)
        record InCounts(int check, int counting) {}
        InCounts inv = jdbc.sql("""
                SELECT count(*) FILTER (WHERE status = 'CHECK') AS chk, count(*) FILTER (WHERE status = 'COUNTING') AS cnt
                FROM inventory_count WHERE status IN ('CHECK', 'COUNTING') AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query((rs, n) -> new InCounts(rs.getInt("chk"), rs.getInt("cnt"))).single();
        // NQ: qizil chegaradan uzoq kutayotgan (yoʻlga chiqmagan) buyurtmalar
        int stuckOrders = jdbc.sql("""
                SELECT count(*) FROM sales_order o LEFT JOIN branch_queue_sla q ON q.branch_id = o.branch_id
                WHERE o.status IN ('PENDING_APPROVAL', 'QUEUED', 'PICKING', 'MARKING', 'CHECKING', 'DOCUMENTING', 'LOADING')
                  AND coalesce(o.submitted_at, o.created_at) <= now() - make_interval(hours => coalesce(q.alert_hours, 48))
                  AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)""")
                .param("b", branchId).query(Integer.class).single();
        DebtSummaries.DueSoon due = debts.supplierDue(actor, branchId, today);
        return new Attention(customers.d1to30(), customers.d31to60(), customers.d61to90(), customers.d90plus(),
                new CountAmount(orders.count(), m(orders.amount()).toString()),
                new CountAmount(branchOrders.count(), m(branchOrders.amount()).toString()), new CountAmount(cash.count(), m(cash.amount()).toString()),
                expiring, due.overdue(), due.today(), due.next3Days(), receipts, m(driver).toString(), bonusDue, zonePending, inTransit,
                writeOffPending, shortagesOpen, inv.check(), inv.counting(), supplierReturnPending, branchSalesToReceive,
                branchSaleShortagesOpen, stuckOrders);
    }

    /**
     * Ochiq hujjatlar (qoldig'i > 0) to'lov turi bo'yicha: sotuv — buyurtmaning to'lov turi, kirim — kirimning to'lov turi; turi
     * bo'lmagan hujjat (masalan, boshlang'ich qoldiq) — Perechisleniye. Avans (qo'llanmagan to'lov) kirmaydi — Debts.due bilan bir qoida.
     */
    private List<Amount> openByPayment(String side, Long branchId) {
        return jdbc.sql("""
                WITH open AS (SELECT branch_id, doc_type, doc_id, open_amount AS open FROM party_doc_balance
                              WHERE side = :side AND own_rows > 0 AND open_amount <> 0 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b))
                SELECT o.branch_id, coalesce(so.payment_type, r.payment_type, 'TRANSFER') AS kind, sum(o.open) AS amount
                FROM open o
                LEFT JOIN sale s ON o.doc_type = 'SV' AND s.id = o.doc_id
                LEFT JOIN sales_order so ON so.id = s.order_id
                LEFT JOIN receipt r ON o.doc_type = 'KR' AND r.id = o.doc_id
                WHERE o.open > 0
                GROUP BY 1, 2""")
                .param("side", side).param("b", branchId)
                .query(Amount.class).list();
    }

    private Map<Long, BigDecimal> perBranch(String sql, Long branchId) {
        Map<Long, BigDecimal> out = new HashMap<>();
        jdbc.sql(sql).param("b", branchId).query((rs, n) -> out.put(rs.getLong("id"), rs.getBigDecimal("amount"))).list();
        return out;
    }

    /** Qarzi bor filiallar kodlari (bosh sahifa «Eng katta qarzdorlar» — Filial ustuni). */
    private String debtorBranches(long counterpartyId, Long branchId) {
        return String.join(", ", jdbc.sql("""
                SELECT b.code FROM party_ledger l JOIN branch b ON b.id = l.branch_id
                WHERE l.side = 'CUSTOMER' AND l.counterparty_id = :c AND (CAST(:b AS BIGINT) IS NULL OR l.branch_id = :b)
                GROUP BY b.code HAVING sum(l.amount) > 0 ORDER BY b.code""")
                .param("c", counterpartyId).param("b", branchId).query(String.class).list());
    }

    private static List<Amount> only(List<Amount> list, long branchId) {
        return list.stream().filter(a -> a.branchId() == branchId).toList();
    }

    static Money byPaymentTotal(List<Amount> list) {
        Money total = Money.ZERO;
        for (Amount a : list) {
            total = total.plus(m(a.amount()));
        }
        return total;
    }

    private static Money sum(List<Amount> list, long branchId) {
        Money total = Money.ZERO;
        for (Amount a : list) {
            if (a.branchId() == branchId) {
                total = total.plus(m(a.amount()));
            }
        }
        return total;
    }

    static ByPayment byPayment(List<Amount> list) {
        Map<String, Money> by = new HashMap<>();
        for (Amount a : list) {
            by.merge(a.kind(), m(a.amount()), Money::plus);
        }
        Money cash = by.getOrDefault("CASH", Money.ZERO);
        Money transfer = by.getOrDefault("TRANSFER", Money.ZERO);
        Money online = by.getOrDefault("ONLINE", Money.ZERO);
        return new ByPayment(cash.plus(transfer).plus(online).toString(), cash.toString(), transfer.toString(), online.toString());
    }
}
