package uz.yuzplus.identity.telegram;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.yuzplus.finance.DebtSummaries;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.reporting.moneyalert.MoneyAlerts;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * TK-10 (egasi 23.12.2026 12:18): ertalabki Telegram xulosa — KECHAGI kun boʻyicha: savdo, tushum (mijoz toʻlovlari), muddati
 * oʻtgan qarz, kecha tugagan tovar, tasdiq kutayotganlar. Qabul qiluvchilar — kechki hisobot bilan bir xil
 * ({@code telegram_report_recipient}); alohida yoqiladi ({@code telegramMorningOn}, standart oʻchiq) va vaqti
 * ({@code telegramMorningTime}, standart 08:00 Toshkent). Kuniga bir marta ({@code telegram_morning_sent}; server qayta ishga tushsa
 * yoki bir nechta nusxa boʻlsa ham — PRIMARY KEY). Mijoz nomlari yoʻq.
 *
 * <p>Filial doirasi: «barcha filiallar» xodimi (Direktor, Bosh administrator, belgi berilgan Buxgalter yoki doirasi «all» rol) —
 * kompaniya boʻyicha; qolganlar — faqat oʻz filiali (biriktirilmagan yoki filiali nofaol boʻlsa — yuborilmaydi).
 *
 * <p>Ruxsat: xulosa faqat hisobot koʻrish ruxsati ({@code reports.view} / {@code reports.all}) bor rolga ketadi; muddati oʻtgan qarz
 * qatori — faqat {@code cdebt.view} bilan. Savdo — sof savdo (Direktor bosh sahifasi bilan bir manba); muddati oʻtgan qarz —
 * «Mijozlar qarzi» hisobining oʻzidan ({@link DebtSummaries}, avanslar hisobga olingan).
 *
 * <p>AI2-3 (egasi 27.12.2026): {@code alerts.money} li qabul qiluvchiga oxirida «Pul nazorati» boʻlimi — koʻrilmagan ogohlantirishlar
 * ({@link MoneyAlerts#newSummary}), xulosaning oʻsha filial doirasida; «Yangi imkoniyatlar» kaliti oʻchiq boʻlsa — boʻlim yoʻq.
 */
@Component
class TelegramMorningSummary {

    private static final Logger log = LoggerFactory.getLogger(TelegramMorningSummary.class);
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final TelegramApprovals telegram;
    private final SystemSettings settings;
    private final Clock clock;
    private final Tenants tenants;
    private final DebtSummaries debts;
    private final MoneyAlerts moneyAlerts;

    TelegramMorningSummary(Tenants tenants, JdbcClient jdbc, TelegramApprovals telegram, SystemSettings settings, Clock clock,
            DebtSummaries debts, MoneyAlerts moneyAlerts) {
        this.tenants = tenants;
        this.moneyAlerts = moneyAlerts;
        this.debts = debts;
        this.jdbc = jdbc;
        this.telegram = telegram;
        this.settings = settings;
        this.clock = clock;
    }

    /** Har 5 daqiqada: yoqilgan va belgilangan vaqt oʻtgan boʻlsa, kechagi kun uchun hali yuborilmagan boʻlsa — bir marta. */
    @Scheduled(cron = "30 */5 * * * *", zone = "Asia/Tashkent")
    void tick() {
        try {
            tenants.forEachActive("TelegramMorningSummary.tick", () -> sendIfDue(LocalDateTime.now(clock.withZone(TASHKENT))));
        } catch (RuntimeException e) {
            log.warn("Telegram ertalabki xulosa yuborilmadi: {}", e.getMessage());
        }
    }

    /**
     * @param now Toshkent vaqti
     * @return yuborilgan xodimlar soni; oʻchiq / vaqti kelmagan / allaqachon yuborilgan / bot yoki qabul qiluvchi yoʻq — 0
     */
    int sendIfDue(LocalDateTime now) {
        if (settings.intValue(SettingKey.telegramMorningOn) != 1 || !telegram.botEnabled()) {
            return 0;
        }
        int at = settings.intValue(SettingKey.telegramMorningTime);
        if (now.getHour() * 60 + now.getMinute() < at) {
            return 0;
        }
        record Recipient(long employeeId, Long branchId, boolean all, boolean debt, boolean money) {}
        List<Recipient> to = jdbc.sql("""
                SELECT x.employee_id, e.branch_id, r.code, (e.all_branches OR r.scope = 'all') AS grant_all,
                       coalesce(b.active, false) AS branch_active,
                       EXISTS (SELECT 1 FROM role_permission d WHERE d.role_id = e.role_id AND d.permission_key = 'cdebt.view') AS debt,
                       EXISTS (SELECT 1 FROM role_permission m WHERE m.role_id = e.role_id AND m.permission_key = 'alerts.money') AS money
                FROM telegram_report_recipient x JOIN employee e ON e.id = x.employee_id JOIN role r ON r.id = e.role_id
                LEFT JOIN branch b ON b.id = e.branch_id
                WHERE e.status = 'ACTIVE' AND"""
                + " " + TelegramDailyReport.CAN_VIEW_REPORTS + " ORDER BY x.employee_id")
                .query((rs, i) -> {
                    boolean all = YuzplusPrincipal.allBranches(rs.getString("code"), rs.getBoolean("grant_all"));
                    Long branch = (Long) rs.getObject("branch_id");
                    // filial xodimi: filiali biriktirilmagan yoki nofaol — doirasi yoʻq
                    return all || (branch != null && rs.getBoolean("branch_active"))
                            ? new Recipient(rs.getLong("employee_id"), all ? null : branch, all, rs.getBoolean("debt"),
                                    rs.getBoolean("money"))
                            : null;
                })
                .list()
                .stream()
                .filter(java.util.Objects::nonNull)
                .toList();
        if (to.isEmpty()) {
            return 0;
        }
        LocalDate day = now.toLocalDate().minusDays(1);
        if (sentRow(day)) {
            return 0;
        }
        // Matnlar kun band qilinishidan OLDIN tayyorlanadi: hisobda xato boʻlsa kun «yuborilgan» boʻlib qolmasin (keyingi urinishda qayta)
        Map<Long, String> branches = activeBranches();
        record Scope(Long branchId, boolean debt, boolean money) {}
        record Prepared(String text, boolean money) {}
        Map<Scope, Prepared> texts = new HashMap<>();
        Map<Long, String> byRecipient = new LinkedHashMap<>();
        Map<Long, Boolean> moneyButton = new HashMap<>();
        for (Recipient r : to) {
            Scope sc = new Scope(r.branchId(), r.debt(), r.money());
            Prepared p = texts.computeIfAbsent(sc, k -> {
                MoneyAlerts.NewSummary money = k.money() ? moneySection(k.branchId()) : null;
                MorningSummaryText.Digest d = digest(day, k.branchId(), branches,
                        k.debt() ? new Actor(r.employeeId(), r.branchId(), r.all()) : null);
                return new Prepared(MorningSummaryText.render(withMoney(d, money)), money != null);
            });
            byRecipient.put(r.employeeId(), p.text());
            moneyButton.put(r.employeeId(), p.money());
        }
        int claimed = jdbc.sql("INSERT INTO telegram_morning_sent (report_date) VALUES (:d) ON CONFLICT DO NOTHING")
                .param("d", Date.valueOf(day)).update();
        if (claimed == 0) {
            return 0;
        }
        int sent = 0;
        for (Map.Entry<Long, String> e : byRecipient.entrySet()) {
            boolean sentOne = moneyButton.getOrDefault(e.getKey(), false)
                    ? telegram.personalPaths(e.getKey(), e.getValue(), List.of(
                            Map.entry("Dasturda ochish", "/reports/director"), Map.entry("Pul nazoratini ochish", "/money-alerts")))
                    : telegram.personal(e.getKey(), e.getValue(), "/reports/director", null);
            if (sentOne) {
                sent++;
            }
        }
        jdbc.sql("UPDATE telegram_morning_sent SET recipients = :n WHERE report_date = :d").param("n", sent).param("d", Date.valueOf(day))
                .update();
        return sent;
    }

    /**
     * AI2-3: «Pul nazorati» boʻlimi (faqat {@code alerts.money} li qabul qiluvchiga; doira — xulosaning oʻzi bilan bir xil). Kalit oʻchiq
     * — {@code null} (boʻlim chiqmaydi). Boʻlimni tayyorlashda xato boʻlsa — ham {@code null} (logga yoziladi), xulosaning qolgani
     * yuboriladi.
     */
    MoneyAlerts.NewSummary moneySection(Long branchId) {
        try {
            return moneyAlerts.newSummary(branchId, MorningSummaryText.TOP_ALERTS).orElse(null);
        } catch (RuntimeException e) {
            // boʻlimdagi xato butun xulosani toʻxtatmasin: boʻlimsiz qolgani yuboriladi
            log.warn("Ertalabki xulosa: «Pul nazorati» boʻlimi tayyorlanmadi (filial {}): {}", branchId, e.toString());
            return null;
        }
    }

    private static MorningSummaryText.Digest withMoney(MorningSummaryText.Digest d, MoneyAlerts.NewSummary money) {
        return new MorningSummaryText.Digest(d.day(), d.scope(), d.companyWide(), d.salesCount(), d.salesTotal(), d.paid(), d.overdue(), d.overdueCustomers(),
                d.outOfStock(), d.pendingOrders(), d.pendingCash(), d.pendingCloses(), money);
    }

    private boolean sentRow(LocalDate day) {
        return jdbc.sql("SELECT count(*) > 0 FROM telegram_morning_sent WHERE report_date = :d").param("d", Date.valueOf(day))
                .query(Boolean.class).single();
    }

    Map<Long, String> activeBranches() {
        Map<Long, String> m = new LinkedHashMap<>();
        jdbc.sql("SELECT id, name FROM branch WHERE active ORDER BY name").query((rs, i) -> m.put(rs.getLong(1), rs.getString(2))).list();
        return m;
    }

    /**
     * Kechagi kun maʼlumoti.
     *
     * @param branchId {@code null} — kompaniya boʻyicha (barcha filiallar)
     * @param debtActor muddati oʻtgan qarz kimning nomidan hisoblanadi ({@code cdebt.view} bor qabul qiluvchi); {@code null} — qarz
     *                  qatori chiqmaydi
     */
    MorningSummaryText.Digest digest(LocalDate day, Long branchId, Map<Long, String> branches, Actor debtActor) {
        Date d = Date.valueOf(day);
        Date today = Date.valueOf(day.plusDays(1));
        // Sof savdo: oʻtkazilgan sotuv − qaytarishlar (bekor qilingani kirmaydi), hujjat sanasi boʻyicha — DirectorHome bilan bir manba
        record Sales(long count, BigDecimal total) {}
        Sales s = jdbc.sql("""
                SELECT coalesce(sum(docs), 0) AS n, coalesce(sum(amount), 0) AS t FROM (
                    SELECT 1 AS docs, total AS amount FROM sale
                    WHERE status = 'POSTED' AND sale_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                    UNION ALL
                    SELECT 0, -total FROM sales_return
                    WHERE cancelled_at IS NULL AND return_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                ) x""")
                .param("d", d).param("b", branchId)
                .query((rs, i) -> new Sales(rs.getLong("n"), rs.getBigDecimal("t"))).single();
        BigDecimal paid = jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM customer_payment
                WHERE status = 'POSTED' AND payment_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", d).param("b", branchId).query(BigDecimal.class).single();
        // Muddati oʻtgan qarz — «Mijozlar qarzi» hisobining oʻzidan (avans eng eski qarzdan ayriladi), bugungi holat
        BigDecimal overdue = null;
        long debtors = 0;
        if (debtActor != null) {
            overdue = Money.ofStored(debts.summary(debtActor, Side.CUSTOMER, branchId, 0).overdue()).amount();
            debtors = debts.byParty(debtActor, Side.CUSTOMER, branchId).values().stream()
                    .filter(p -> Money.ofStored(p.overdue()).isPositive())
                    .count();
        }
        // Kecha tugagan tovar: kecha filialdan chiqim boʻlgan va hozir shu filialning sotiladigan zonalarida (z.sellable) qoldigʻi 0
        boolean many = branchId == null && branches.size() > 1;
        List<String> out = jdbc.sql("""
                WITH moved AS (
                    SELECT DISTINCT product_id, branch_id FROM stock_move
                    WHERE qty < 0 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                      AND occurred_at >= CAST(CAST(:d AS DATE) AS TIMESTAMP) AT TIME ZONE 'Asia/Tashkent'
                      AND occurred_at < CAST(CAST(:t AS DATE) AS TIMESTAMP) AT TIME ZONE 'Asia/Tashkent')
                SELECT p.name AS product, m.branch_id FROM moved m JOIN product p ON p.id = m.product_id
                WHERE NOT EXISTS (SELECT 1 FROM stock_balance sb JOIN zone z ON z.id = sb.zone_id
                                  WHERE sb.product_id = m.product_id AND sb.branch_id = m.branch_id AND sb.qty > 0 AND z.sellable)
                ORDER BY p.name, m.branch_id""")
                .param("d", d).param("t", today).param("b", branchId)
                .query((rs, i) -> {
                    String name = rs.getString("product");
                    String br = branches.get(rs.getLong("branch_id"));
                    return many && br != null ? name + " (" + br + ")" : name;
                })
                .list();
        long orders = jdbc.sql("""
                SELECT count(*) FROM sales_order WHERE status = 'PENDING_APPROVAL' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Long.class).single();
        long cash = jdbc.sql("SELECT count(*) FROM cash_op WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)")
                .param("b", branchId).query(Long.class).single();
        long closes = jdbc.sql("""
                SELECT count(*) FROM cash_day_close c JOIN money_account a ON a.id = c.account_id
                WHERE c.status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b)""")
                .param("b", branchId).query(Long.class).single();
        String scope = branchId != null ? "Filial: " + branches.getOrDefault(branchId, "—") : many ? "Barcha filiallar" : null;
        return new MorningSummaryText.Digest(day, scope, branchId == null && many, s.count(), s.total(), paid, overdue, debtors, out, orders, cash, closes, null);
    }
}
