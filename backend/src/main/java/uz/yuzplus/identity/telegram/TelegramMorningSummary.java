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
import uz.yuzplus.identity.security.YuzplusPrincipal;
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
 * kompaniya boʻyicha; qolganlar — faqat oʻz filiali (biriktirilmagan boʻlsa — yuborilmaydi).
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

    TelegramMorningSummary(Tenants tenants, JdbcClient jdbc, TelegramApprovals telegram, SystemSettings settings, Clock clock) {
        this.tenants = tenants;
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
        record Recipient(long employeeId, Long branchId, boolean all) {}
        List<Recipient> to = jdbc.sql("""
                SELECT x.employee_id, e.branch_id, r.code, (e.all_branches OR r.scope = 'all') AS grant_all
                FROM telegram_report_recipient x JOIN employee e ON e.id = x.employee_id JOIN role r ON r.id = e.role_id
                WHERE e.status = 'ACTIVE' ORDER BY x.employee_id""")
                .query((rs, i) -> new Recipient(rs.getLong("employee_id"), (Long) rs.getObject("branch_id"),
                        YuzplusPrincipal.allBranches(rs.getString("code"), rs.getBoolean("grant_all"))))
                .list()
                .stream()
                .filter(r -> r.all() || r.branchId() != null)
                .toList();
        if (to.isEmpty()) {
            return 0;
        }
        LocalDate day = now.toLocalDate().minusDays(1);
        int claimed = jdbc.sql("INSERT INTO telegram_morning_sent (report_date) VALUES (:d) ON CONFLICT DO NOTHING")
                .param("d", Date.valueOf(day)).update();
        if (claimed == 0) {
            return 0;
        }
        Map<Long, String> branches = activeBranches();
        // Bir xil doira — bir marta hisoblanadi (null — barcha filiallar)
        Map<Long, String> texts = new HashMap<>();
        String allText = null;
        int sent = 0;
        for (Recipient r : to) {
            String text;
            if (r.all()) {
                if (allText == null) {
                    allText = MorningSummaryText.render(digest(day, null, branches));
                }
                text = allText;
            } else {
                text = texts.computeIfAbsent(r.branchId(), b -> MorningSummaryText.render(digest(day, b, branches)));
            }
            if (telegram.personal(r.employeeId(), text, "/reports/director", null)) {
                sent++;
            }
        }
        jdbc.sql("UPDATE telegram_morning_sent SET recipients = :n WHERE report_date = :d").param("n", sent).param("d", Date.valueOf(day))
                .update();
        return sent;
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
     */
    MorningSummaryText.Digest digest(LocalDate day, Long branchId, Map<Long, String> branches) {
        Date d = Date.valueOf(day);
        Date today = Date.valueOf(day.plusDays(1));
        record Sales(long count, BigDecimal total) {}
        Sales s = jdbc.sql("""
                SELECT count(*) AS n, coalesce(sum(total), 0) AS t FROM sale
                WHERE status = 'POSTED' AND sale_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", d).param("b", branchId)
                .query((rs, i) -> new Sales(rs.getLong("n"), rs.getBigDecimal("t"))).single();
        BigDecimal paid = jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM customer_payment
                WHERE status = 'POSTED' AND payment_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", d).param("b", branchId).query(BigDecimal.class).single();
        // Muddati oʻtgan qarz — ochiq sotuv hujjatlari (party_doc_balance, «Mijozlar qarzi» bilan bir manba), toʻlov kuni bugundan oldin
        record Overdue(BigDecimal amount, long customers) {}
        Overdue o = jdbc.sql("""
                SELECT coalesce(sum(open_amount), 0) AS amt, count(DISTINCT counterparty_id) AS n FROM party_doc_balance
                WHERE side = 'CUSTOMER' AND own_rows > 0 AND open_amount > 0 AND due_date IS NOT NULL AND due_date < :t
                  AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("t", today).param("b", branchId)
                .query((rs, i) -> new Overdue(rs.getBigDecimal("amt"), rs.getLong("n"))).single();
        // Kecha tugagan tovar: kecha filialdan chiqim boʻlgan va hozir shu filialda sotsa boʻladigan qoldigʻi (karantinsiz) 0
        boolean many = branchId == null && branches.size() > 1;
        List<String> out = jdbc.sql("""
                WITH moved AS (
                    SELECT DISTINCT product_id, branch_id FROM stock_move
                    WHERE qty < 0 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                      AND occurred_at >= CAST(CAST(:d AS DATE) AS TIMESTAMP) AT TIME ZONE 'Asia/Tashkent'
                      AND occurred_at < CAST(CAST(:t AS DATE) AS TIMESTAMP) AT TIME ZONE 'Asia/Tashkent')
                SELECT p.name AS product, m.branch_id FROM moved m JOIN product p ON p.id = m.product_id
                WHERE NOT EXISTS (SELECT 1 FROM stock_balance sb JOIN zone z ON z.id = sb.zone_id
                                  WHERE sb.product_id = m.product_id AND sb.branch_id = m.branch_id AND sb.qty > 0 AND z.type <> 'QUARANTINE')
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
        return new MorningSummaryText.Digest(day, scope, s.count(), s.total(), paid, o.amount(), o.customers(), out, orders, cash, closes);
    }
}
