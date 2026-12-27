package uz.yuzplus.identity.telegram;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.MoneyFormat;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * Q12-5 (egasi 12.12.2026): Telegram kunlik hisobot. Qabul qiluvchilar — Sozlamalar → Telegram (Telegram bogʻlagan faol
 * xodimlar orasidan, {@code settings.edit}); yuborish vaqti — {@code telegramReportTime} (standart 18:30, Toshkent). Kuniga bir marta
 * ({@code telegram_report_sent}); vaqt oʻtib server qayta ishga tushsa — oʻsha kuni kechroq boʻlsa ham yuboriladi. Matn — qabul qiluvchi
 * doirasida (kompaniya darajasidagi rahbar — jami, filial xodimi — oʻz filiali): sotuv, mijoz toʻlovlari, kassa chiqimlari, tasdiq
 * kutayotganlar; mijoz nomlari yoʻq.
 */
@RestController
@RequestMapping("/api/settings/telegram-report")
@Tag(name = "settings", description = "Sozlamalar")
class TelegramDailyReport {

    private static final Logger log = LoggerFactory.getLogger(TelegramDailyReport.class);
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    @Schema(description = "Kunlik hisobot qabul qiluvchisi boʻlishi mumkin boʻlgan xodim (Telegram bogʻlagan, faol)")
    record ReportCandidate(long employeeId, String name, String role, boolean selected) {}

    record ReportRecipients(List<ReportCandidate> candidates, boolean botEnabled, String reportTime,
            @Schema(nullable = true, description = "Oxirgi yuborilgan kun") LocalDate lastSent,
            @Schema(description = "TK-10: ertalabki xulosa yoqilganmi (sozlama telegramMorningOn)") boolean morningEnabled,
            @Schema(description = "TK-10: ertalabki xulosa vaqti, HH:MM") String morningTime,
            @Schema(nullable = true, description = "TK-10: oxirgi ertalabki xulosa qaysi kun haqida yuborilgan") LocalDate morningLastSent) {}

    record ReportRecipientsUpdate(@NotNull List<Long> employeeIds) {}

    /**
     * TK-10: kunlik hisobot / ertalabki xulosa qabul qiluvchisi boʻla oladi — roli hisobot koʻrish ruxsatiga ega
     * ({@code reports.view} yoki {@code reports.all}); {@code e} — employee jadvali taxallusi.
     */
    static final String CAN_VIEW_REPORTS =
            "EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = e.role_id AND rp.permission_key IN ('reports.view', 'reports.all'))";

    private final JdbcClient jdbc;
    private final TelegramApprovals telegram;
    private final SystemSettings settings;
    private final AuditLog audit;
    private final CurrentActor actor;
    private final Clock clock;

    private final Tenants tenants;

    TelegramDailyReport(Tenants tenants, JdbcClient jdbc, TelegramApprovals telegram, SystemSettings settings, AuditLog audit, CurrentActor actor,
            Clock clock) {
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.telegram = telegram;
        this.settings = settings;
        this.audit = audit;
        this.actor = actor;
        this.clock = clock;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('settings.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Telegram kunlik hisobot qabul qiluvchilari",
            description = "Telegram bogʻlagan faol xodimlar; tanlanganlar — belgilangan. Shu qabul qiluvchilarga ertalabki xulosa ham ketadi (TK-10).")
    ReportRecipients telegramReportRecipients() {
        List<ReportCandidate> list = jdbc.sql("""
                SELECT e.id, e.full_name, r.name AS role, (x.employee_id IS NOT NULL) AS selected
                FROM employee_telegram t JOIN employee e ON e.id = t.employee_id JOIN role r ON r.id = e.role_id
                LEFT JOIN telegram_report_recipient x ON x.employee_id = e.id
                WHERE e.status = 'ACTIVE' AND"""
                + " " + CAN_VIEW_REPORTS + " ORDER BY selected DESC, e.full_name")
                .query((rs, i) -> new ReportCandidate(rs.getLong("id"), rs.getString("full_name"), rs.getString("role"), rs.getBoolean("selected")))
                .list();
        LocalDate last = jdbc.sql("SELECT report_date FROM telegram_report_sent ORDER BY report_date DESC LIMIT 1")
                .query(LocalDate.class).optional().orElse(null);
        LocalDate morningLast = jdbc.sql("SELECT report_date FROM telegram_morning_sent ORDER BY report_date DESC LIMIT 1")
                .query(LocalDate.class).optional().orElse(null);
        return new ReportRecipients(list, telegram.botEnabled(), hhmm(settings.intValue(SettingKey.telegramReportTime)), last,
                settings.intValue(SettingKey.telegramMorningOn) == 1, hhmm(settings.intValue(SettingKey.telegramMorningTime)), morningLast);
    }

    private static String hhmm(int minutes) {
        return "%02d:%02d".formatted(minutes / 60, minutes % 60);
    }

    @PutMapping
    @PreAuthorize("hasAuthority('settings.edit')")
    @Transactional
    @Operation(summary = "Kunlik hisobot qabul qiluvchilarini saqlash", description = "Faqat Telegram bogʻlagan faol xodimlar. Audit: settings.telegramReport.")
    ReportRecipients saveTelegramReportRecipients(@Valid @RequestBody ReportRecipientsUpdate r) {
        Set<Long> ids = new LinkedHashSet<>(r.employeeIds());
        if (!ids.isEmpty()) {
            long ok = jdbc.sql("""
                    SELECT count(*) FROM employee_telegram t JOIN employee e ON e.id = t.employee_id
                    WHERE e.status = 'ACTIVE' AND e.id IN (:ids) AND"""
                + " " + CAN_VIEW_REPORTS).param("ids", ids).query(Long.class).single();
            if (ok != ids.size()) {
                throw YuzplusException.badRequest("settings.telegramReportNotLinked");
            }
        }
        List<Long> before = jdbc.sql("SELECT employee_id FROM telegram_report_recipient ORDER BY employee_id").query(Long.class).list();
        Long me = actor.current().map(a -> a.employeeId()).orElse(null);
        jdbc.sql("DELETE FROM telegram_report_recipient").update();
        for (Long id : ids) {
            jdbc.sql("INSERT INTO telegram_report_recipient (employee_id, added_by) VALUES (:e, :by)").param("e", id).param("by", me).update();
        }
        audit.record(AuditEntry.of("settings.telegramReport", "telegram_report", "recipients")
                .change(Map.of("employees", before), Map.of("employees", ids.stream().sorted().toList())));
        return telegramReportRecipients();
    }

    /** Har 5 daqiqada: belgilangan vaqtdan keyin, bugun hali yuborilmagan boʻlsa — bir marta yuboradi. */
    @Scheduled(cron = "0 */5 * * * *", zone = "Asia/Tashkent")
    void tick() {
        try {
            tenants.forEachActive("TelegramDailyReport.tick", this::sendIfDue);
        } catch (RuntimeException e) {
            log.warn("Telegram kunlik hisobot yuborilmadi: {}", e.getMessage());
        }
    }

    /** @return yuborilgan xodimlar soni; vaqti kelmagan / allaqachon yuborilgan / bot yoki qabul qiluvchi yoʻq — 0 */
    int sendIfDue() {
        return sendIfDue(LocalDateTime.now(clock.withZone(TASHKENT)));
    }

    /**
     * Filial doirasi (egasi qarori 27.12.2026, TK-10 5-band): Direktor, Bosh administrator va «barcha filiallar» belgili xodim —
     * kompaniya jami; filialga bogʻlangan xodim — faqat oʻz filiali; filiali biriktirilmagan yoki nofaol — yuborilmaydi.
     *
     * @param now Toshkent vaqti
     */
    int sendIfDue(LocalDateTime now) {
        int at = settings.intValue(SettingKey.telegramReportTime);
        if (now.getHour() * 60 + now.getMinute() < at || !telegram.botEnabled()) {
            return 0;
        }
        record Recipient(long employeeId, Long branchId) {}
        List<Recipient> to = jdbc.sql("""
                SELECT x.employee_id, e.branch_id, r.code, (e.all_branches OR r.scope = 'all') AS grant_all,
                       coalesce(b.active, false) AS branch_active
                FROM telegram_report_recipient x JOIN employee e ON e.id = x.employee_id JOIN role r ON r.id = e.role_id
                LEFT JOIN branch b ON b.id = e.branch_id
                WHERE e.status = 'ACTIVE' AND"""
                + " " + CAN_VIEW_REPORTS + " ORDER BY x.employee_id")
                .query((rs, i) -> {
                    boolean all = YuzplusPrincipal.allBranches(rs.getString("code"), rs.getBoolean("grant_all"));
                    Long branch = (Long) rs.getObject("branch_id");
                    return all || (branch != null && rs.getBoolean("branch_active"))
                            ? new Recipient(rs.getLong("employee_id"), all ? null : branch)
                            : null;
                })
                .list()
                .stream()
                .filter(java.util.Objects::nonNull)
                .toList();
        if (to.isEmpty()) {
            return 0;
        }
        LocalDate day = now.toLocalDate();
        if (jdbc.sql("SELECT count(*) > 0 FROM telegram_report_sent WHERE report_date = :d").param("d", day).query(Boolean.class).single()) {
            return 0;
        }
        // matnlar kun band qilinishidan OLDIN: hisobda xato boʻlsa kun «yuborilgan» boʻlib qolmasin
        Map<Long, String> branches = activeBranches();
        Map<Long, String> texts = new HashMap<>();
        Map<Long, String> byRecipient = new LinkedHashMap<>();
        for (Recipient r : to) {
            byRecipient.put(r.employeeId(), r.branchId() == null
                    ? texts.computeIfAbsent(0L, k -> text(day, null, branches))
                    : texts.computeIfAbsent(r.branchId(), k -> text(day, k, branches)));
        }
        int claimed = jdbc.sql("INSERT INTO telegram_report_sent (report_date) VALUES (:d) ON CONFLICT DO NOTHING").param("d", day).update();
        if (claimed == 0) {
            return 0;
        }
        int sent = 0;
        for (Map.Entry<Long, String> e : byRecipient.entrySet()) {
            if (telegram.personal(e.getKey(), e.getValue(), "/reports/director", null)) {
                sent++;
            }
        }
        jdbc.sql("UPDATE telegram_report_sent SET recipients = :n WHERE report_date = :d").param("n", sent).param("d", day).update();
        return sent;
    }

    private Map<Long, String> activeBranches() {
        Map<Long, String> m = new LinkedHashMap<>();
        jdbc.sql("SELECT id, name FROM branch WHERE active ORDER BY name").query((rs, i) -> m.put(rs.getLong(1), rs.getString(2))).list();
        return m;
    }

    /** Kompaniya boʻyicha jami matni. */
    String text(LocalDate day) {
        return text(day, null, activeBranches());
    }

    /**
     * Hisobot matni (oddiy matn, uz-Latn — boshqa Telegram xabarlari kabi).
     *
     * @param branchId {@code null} — kompaniya boʻyicha (barcha filiallar), aks holda faqat shu filial
     */
    String text(LocalDate day, Long branchId, Map<Long, String> branches) {
        record Sales(long count, BigDecimal total) {}
        Sales s = jdbc.sql("""
                        SELECT count(*) AS n, coalesce(sum(total), 0) AS t FROM sale
                        WHERE status = 'POSTED' AND sale_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", day).param("b", branchId).query((rs, i) -> new Sales(rs.getLong("n"), rs.getBigDecimal("t"))).single();
        BigDecimal paid = jdbc.sql("""
                        SELECT coalesce(sum(amount), 0) FROM customer_payment
                        WHERE status = 'POSTED' AND payment_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", day).param("b", branchId).query(BigDecimal.class).single();
        BigDecimal out = jdbc.sql("""
                        SELECT coalesce(sum(amount), 0) FROM cash_op
                        WHERE status = 'POSTED' AND direction = 'OUT' AND op_date = :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", day).param("b", branchId).query(BigDecimal.class).single();
        long orders = jdbc.sql("""
                        SELECT count(*) FROM sales_order WHERE status = 'PENDING_APPROVAL' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", branchId).query(Long.class).single();
        long cash = jdbc.sql("SELECT count(*) FROM cash_op WHERE status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)")
                .param("b", branchId).query(Long.class).single();
        long closes = jdbc.sql("""
                        SELECT count(*) FROM cash_day_close c JOIN money_account a ON a.id = c.account_id
                        WHERE c.status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b)""")
                .param("b", branchId).query(Long.class).single();
        String scope = branchId != null ? "Filial: " + branches.getOrDefault(branchId, "—")
                : branches.size() > 1 ? "Barcha filiallar" : null;
        List<String> lines = new java.util.ArrayList<>();
        lines.add("📊 100+ · kunlik hisobot · " + day.format(DATE));
        if (scope != null) {
            lines.add(scope);
        }
        lines.addAll(List.of("",
                "Sotuv: " + s.count() + " ta · " + money(s.total()) + " soʻm",
                "Mijoz toʻlovlari: " + money(paid) + " soʻm",
                "Kassa chiqimlari: " + money(out) + " soʻm",
                "",
                "Tasdiq kutmoqda: buyurtmalar — " + orders + ", kassa chiqimlari — " + cash + ", kun yopish — " + closes));
        return String.join("\n", lines);
    }

    private static String money(BigDecimal v) {
        return MoneyFormat.format(new Money(v));
    }
}
