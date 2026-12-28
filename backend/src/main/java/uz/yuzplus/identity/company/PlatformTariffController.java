package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA2-1: tariflar (koʻrish), kompaniya tarifini oʻzgartirish va sinovni uzaytirish (docs/v2/SA2-reja.md, Qoidalar «Tariflar va limitlar», «Sinov»).
 * Tariflar roʻyxati — faqat {@code tariffs.view} ruxsati borlarga (SA1 matritsasi: Qoʻllab-quvvatlashda yoʻq). Tarifni tahrirlash — SA3.
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformTariffController {

    record TariffRow(long id, String code, String name,
            @Schema(nullable = true, description = "Oylik narx, soʻm («750000.00»); ruxsatsizlarga — null") String price,
            int maxBranches, int maxUsers, int maxWarehouses,
            @Schema(nullable = true, description = "Har qoʻshimcha filial, soʻm/oy; ruxsatsizlarga — null") String extraBranchPrice,
            @Schema(nullable = true, description = "Har qoʻshimcha foydalanuvchi, soʻm/oy; ruxsatsizlarga — null") String extraUserPrice,
            @Schema(description = "Tarifga kiritilgan modul kalitlari («mod_marking» …)") List<String> modules,
            @Schema(allowableValues = {"ACTIVE", "ARCHIVED"}) String status,
            @Schema(description = "Shu tarifdagi kompaniyalar soni") long companies,
            @Schema(description = "SA-KARKAS: shu tarifdagi faol (ACTIVE) kompaniyalar") long activeCompanies,
            @Schema(description = "SA-KARKAS: shu tarifdagi sinovdagi (TRIAL) kompaniyalar") long trialCompanies) {}

    record TariffChange(@NotBlank String tariff, @NotBlank @Size(max = 500) String reason) {}

    record TariffChanged(String tariff,
            @Schema(description = "Yangi tarifga kirmagani uchun oʻchirilgan modullar (maʼlumot oʻchmaydi — faqat yashiriladi)") List<String> disabledModules) {}

    record TrialExtend(@NotNull @Min(1) @Max(16) Integer days, @NotBlank @Size(max = 500) String reason) {}

    record TrialExtended(Instant trialEndsAt) {}

    private final PlatformAdmins admins;
    private final JdbcClient jdbc;
    private final Tenants tenants;
    private final TransactionTemplate tx;

    PlatformTariffController(PlatformAdmins admins, JdbcClient jdbc, Tenants tenants, TransactionTemplate tx) {
        this.tx = tx;
        this.admins = admins;
        this.jdbc = jdbc;
        this.tenants = tenants;
    }

    private static String money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    @GetMapping("/tariffs")
    @PreAuthorize("@platformAdmins.can('tariffs.view')")
    @Operation(summary = "SA2: tariflar", description = "Limitlar va modullar; narxlar faqat «tariffs.view» ruxsati bilan.")
    List<TariffRow> tariffs() {
        boolean prices = admins.can("tariffs.view");
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT t.id, t.code, t.name, t.price, t.max_branches, t.max_users, t.max_warehouses, t.extra_branch_price,
                               t.extra_user_price, t.modules, t.status, (SELECT count(*) FROM platform.company c WHERE c.tariff_id = t.id AND NOT c.technical),
                               (SELECT count(*) FROM platform.company c WHERE c.tariff_id = t.id AND c.status = 'ACTIVE' AND NOT c.technical),
                               (SELECT count(*) FROM platform.company c WHERE c.tariff_id = t.id AND c.status = 'TRIAL' AND NOT c.technical)
                        FROM platform.tariff t ORDER BY t.sort_order, t.id""")
                .query((rs, n) -> new TariffRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        prices ? money(rs.getBigDecimal(4)) : null, rs.getInt(5), rs.getInt(6), rs.getInt(7),
                        prices ? money(rs.getBigDecimal(8)) : null, prices ? money(rs.getBigDecimal(9)) : null,
                        List.of((String[]) rs.getArray(10).getArray()), rs.getString(11), rs.getLong(12), rs.getLong(13), rs.getLong(14)))
                .list());
    }

    @PutMapping("/companies/{id}/tariff")
    @PreAuthorize("@platformAdmins.can('companies.tariff')")
    @Operation(summary = "SA2: kompaniya tarifini oʻzgartirish", description = "Sabab majburiy. Yangi tarifga kirmagan yoqilgan modullar "
            + "oʻchiriladi (maʼlumot saqlanadi). Arxivlangan tarifga oʻtkazib boʻlmaydi. Platforma auditiga yoziladi.")
    TariffChanged changeTariff(@PathVariable long id, @Valid @RequestBody TariffChange body, HttpServletRequest request) {
        record Target(long id, String code, List<String> modules, int maxWarehouses) {}
        Target target = TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT id, code, modules, max_warehouses FROM platform.tariff WHERE code = :c AND status = 'ACTIVE'")
                .param("c", body.tariff().strip())
                .query((rs, n) -> new Target(rs.getLong(1), rs.getString(2), List.of((String[]) rs.getArray(3).getArray()), rs.getInt(4)))
                .optional().orElseThrow(() -> YuzplusException.badRequest("company.tariffUnknown")));
        record Current(String schema, String code) {}
        Current current = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT c.schema_name, t.code FROM platform.company c JOIN platform.tariff t ON t.id = c.tariff_id WHERE c.id = :c AND NOT c.technical""")
                .param("c", id).query((rs, n) -> new Current(rs.getString(1), rs.getString(2))).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound")));
        if (current.code().equals(target.code())) {
            return new TariffChanged(target.code(), List.of());
        }
        Tenant tenant = new Tenant(id, current.schema());
        List<String> disabled = TenantContext.callAs(tenant, () -> {
            // KS1-2: markirovka bosqichidagi buyurtmalar bor ekan — modul oʻchmaydi (avval tekshiriladi, hech narsa oʻzgarmasdan)
            if (!target.modules().contains(CompanyModule.MARKING.key())) {
                long busy = jdbc.sql("""
                        SELECT count(*) FROM sales_order WHERE status = 'MARKING'
                          AND EXISTS (SELECT 1 FROM company_feature WHERE key = 'mod_marking' AND enabled)""").query(Long.class).single();
                if (busy > 0) {
                    throw YuzplusException.conflict("module.markingBusy", busy);
                }
            }
            // SA2-2: omborlar limiti «xona»da (mavjud omborlar oʻchirilmaydi — faqat yangisi yaratilmaydi)
            jdbc.sql("UPDATE company SET max_warehouses = :w").param("w", target.maxWarehouses()).update();
            List<String> off = new ArrayList<>();
            for (CompanyModule m : CompanyModule.values()) {
                if (target.modules().contains(m.key())) {
                    continue;
                }
                off.addAll(jdbc.sql("""
                        UPDATE company_feature SET enabled = false, updated_by = NULL, updated_at = now()
                        WHERE key = :k AND enabled RETURNING key""").param("k", m.key()).query(String.class).list());
            }
            return off;
        });
        long me = admins.currentAccountId();
        // platforma qatori va audit — bitta tranzaksiyada (modullar kompaniya «xonasi»da, oldinroq oʻz tranzaksiyasida)
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            jdbc.sql("UPDATE platform.company SET tariff_id = :t, updated_at = now(), version = version + 1 WHERE id = :c")
                    .param("t", target.id()).param("c", id).update();
            admins.audit(me, "platform.companyTariff", id,
                    Map.of("from", current.code(), "to", target.code(), "reason", body.reason().strip(), "disabled", String.join(",", disabled)),
                    request.getRemoteAddr());
        }));
        tenants.invalidate();
        return new TariffChanged(target.code(), disabled);
    }

    @PostMapping("/companies/{id}/trial")
    @PreAuthorize("@platformAdmins.can('companies.trial')")
    @Operation(summary = "SA2: sinovni uzaytirish", description = "Faqat «Sinov» holatida; jami sinov yaratilgandan koʻpi bilan 30 kun. "
            + "Sabab majburiy, platforma auditiga yoziladi.")
    TrialExtended extendTrial(@PathVariable long id, @Valid @RequestBody TrialExtend body, HttpServletRequest request) {
        String status = TenantContext.callPlatform(() -> jdbc.sql("SELECT status FROM platform.company WHERE id = :c AND NOT technical")
                .param("c", id).query(String.class).optional().orElseThrow(() -> YuzplusException.notFound("error.notFound")));
        if (!"TRIAL".equals(status)) {
            throw YuzplusException.conflict("company.notTrial");
        }
        long me = admins.currentAccountId();
        // bitta UPDATE: parallel bosishda ham jami 30 kundan oshmaydi; audit bilan bitta tranzaksiyada
        Instant ends = TenantContext.callPlatform(() -> tx.execute(st -> {
            Instant until = jdbc.sql("""
                            UPDATE platform.company
                            SET trial_ends_at = COALESCE(trial_ends_at, created_at + INTERVAL '14 days') + make_interval(days => :d),
                                updated_at = now(), version = version + 1
                            WHERE id = :c AND status = 'TRIAL'
                              AND COALESCE(trial_ends_at, created_at + INTERVAL '14 days') + make_interval(days => :d)
                                  <= created_at + make_interval(days => :max)
                            RETURNING trial_ends_at""")
                    .param("d", body.days()).param("c", id).param("max", CompanyProvisioner.MAX_TRIAL_DAYS)
                    .query((rs, n) -> rs.getTimestamp(1).toInstant()).optional()
                    .orElseThrow(() -> YuzplusException.conflict("company.trialMax", CompanyProvisioner.MAX_TRIAL_DAYS));
            admins.audit(me, "platform.companyTrial", id,
                    Map.of("days", body.days(), "until", until.toString(), "reason", body.reason().strip()), request.getRemoteAddr());
            return until;
        }));
        return new TrialExtended(ends);
    }
}
