package uz.yuzplus.reporting.setup;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * U16: Direktor bosh sahifasidagi «Sozlash roʻyxati» — ishga tushirish uchun asosiy maʼlumotlar kiritilganmi.
 * Hammasi bajarilgach frontend kartani yashiradi.
 */
@RestController
@RequestMapping("/api/setup-checklist")
@Tag(name = "setup-checklist", description = "Ishga tushirish: sozlash roʻyxati")
class SetupChecklistController {

    enum Step { COMPANY, BRANCHES, WAREHOUSES, EMPLOYEES, PRICES, CUSTOMERS, PRODUCTS, OPENING_STOCK }

    record ChecklistItem(Step step, boolean done, @Schema(description = "Hozirgi soni (kompaniya — 0/1)") long count, String link) {}

    record SetupChecklist(List<ChecklistItem> items, int donePercent) {}

    private final JdbcClient jdbc;

    SetupChecklistController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('DIRECTOR')")
    @Operation(summary = "Sozlash roʻyxati: kompaniya, filiallar, omborlar, xodimlar, narxlar, mijozlar, mahsulotlar, boshlangʻich qoldiq")
    SetupChecklist checklist() {
        List<ChecklistItem> items = List.of(
                item(Step.COMPANY, "SELECT count(*) FROM company WHERE setup_completed_at IS NOT NULL", 1, "/company"),
                item(Step.BRANCHES, "SELECT count(*) FROM branch WHERE active", 1, "/settings/branches"),
                item(Step.WAREHOUSES, "SELECT count(*) FROM warehouse WHERE active", 1, "/settings/warehouses"),
                item(Step.EMPLOYEES, "SELECT count(*) FROM employee WHERE status = 'ACTIVE'", 2, "/settings/employees"),
                item(Step.PRICES, "SELECT count(*) FROM price", 1, "/prices"),
                item(Step.CUSTOMERS, "SELECT count(*) FROM counterparty WHERE is_customer", 1, "/customers"),
                item(Step.PRODUCTS, "SELECT count(*) FROM product", 1, "/products"),
                item(Step.OPENING_STOCK, """
                        SELECT (SELECT count(*) FROM opening_balance WHERE status = 'POSTED')
                             + (SELECT count(*) FROM stock_balance WHERE qty > 0)""", 1, "/opening"));
        long done = items.stream().filter(ChecklistItem::done).count();
        return new SetupChecklist(items, (int) (done * 100 / items.size()));
    }

    /** UI-2 «Ishga tushirish» roʻyxati qadamlari (tartib — ishga tushirish tartibi). */
    enum LaunchStep { COMPANY, BRANCHES, WAREHOUSES, EMPLOYEES, PRODUCTS, OPENING_STOCK, CUSTOMERS, RESERVE_CODES }

    record LaunchItem(
            LaunchStep step,
            boolean done,
            @Schema(description = "Hozirgi soni (kompaniya — 0/1; mijozlar — mijozlar soni)") long count,
            @Schema(description = "Faqat CUSTOMERS: oʻtkazilgan eski qarz hujjatlari (boshlangʻich qarz + koʻchish)") long extra,
            @Schema(description = "Ixtiyoriy qadam — yakunlanish foiziga kirmaydi") boolean optional,
            String link) {}

    record LaunchChecklist(List<LaunchItem> items, int donePercent, @Schema(description = "Barcha majburiy qadamlar bajarilgan") boolean complete) {}

    /**
     * UI-2 (egasi 16.12.2026; «Yangi imkoniyatlar» kaliti): Sozlamalar → «Ishga tushirish» — 8 qadam, holat avtomatik.
     * Faqat sonlar (pul/tannarx yoʻq); qadamlardan birini koʻra oladigan har bir rol uchun.
     */
    @GetMapping("/launch")
    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyAuthority('settings.view', 'company.view', 'branches.view', 'warehouses.view', 'staff.view', "
            + "'opening.list', 'opening.view', 'zcodes.view', 'migration.run')")
    @Operation(summary = "Ishga tushirish roʻyxati: kompaniya → filiallar → omborlar → xodimlar → mahsulotlar → boshlangʻich qoldiq → mijozlar va eski qarz → zaxira kodlar")
    LaunchChecklist launch() {
        long oldDebt = count("""
                SELECT (SELECT count(*) FROM opening_finance WHERE kind = 'CUSTOMER_DEBT' AND status = 'POSTED')
                     + (SELECT count(*) FROM migration_run WHERE status IN ('APPLIED', 'POSTED'))""");
        List<LaunchItem> items = List.of(
                launchItem(LaunchStep.COMPANY, "SELECT count(*) FROM company WHERE setup_completed_at IS NOT NULL", 1, false, "/company"),
                launchItem(LaunchStep.BRANCHES, "SELECT count(*) FROM branch WHERE active", 1, false, "/settings/branches"),
                launchItem(LaunchStep.WAREHOUSES, "SELECT count(*) FROM warehouse WHERE active", 1, false, "/settings/warehouses"),
                launchItem(LaunchStep.EMPLOYEES, "SELECT count(*) FROM employee WHERE status = 'ACTIVE'", 2, false, "/settings/employees"),
                launchItem(LaunchStep.PRODUCTS, "SELECT count(*) FROM product", 1, false, "/products"),
                launchItem(LaunchStep.OPENING_STOCK, """
                        SELECT (SELECT count(*) FROM opening_balance WHERE status = 'POSTED')
                             + (SELECT count(*) FROM stock_balance WHERE qty > 0)""", 1, false, "/opening"),
                withExtra(launchItem(LaunchStep.CUSTOMERS, "SELECT count(*) FROM counterparty WHERE is_customer", 1, false, "/customers"), oldDebt),
                launchItem(LaunchStep.RESERVE_CODES, "SELECT count(*) FROM reserve_code", 1, true, "/reserve-codes"));
        List<LaunchItem> required = items.stream().filter(i -> !i.optional()).toList();
        long done = required.stream().filter(LaunchItem::done).count();
        return new LaunchChecklist(items, (int) (done * 100 / required.size()), done == required.size());
    }

    private LaunchItem launchItem(LaunchStep step, String sql, long need, boolean optional, String link) {
        long n = count(sql);
        return new LaunchItem(step, n >= need, n, 0, optional, link);
    }

    private static LaunchItem withExtra(LaunchItem i, long extra) {
        return new LaunchItem(i.step(), i.done(), i.count(), extra, i.optional(), i.link());
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private ChecklistItem item(Step step, String sql, long need, String link) {
        long count = jdbc.sql(sql).query(Long.class).single();
        return new ChecklistItem(step, count >= need, count, link);
    }
}
