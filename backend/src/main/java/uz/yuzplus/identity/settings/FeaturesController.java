package uz.yuzplus.identity.settings;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * Sozlamalar → «Yangi imkoniyatlar» (SA0-1, reja 2.6): kompaniya kalitlari. Koʻrish — settings.view; yoqish/oʻchirish —
 * faqat Direktor (settings.edit). Har oʻzgarish audit jurnaliga yoziladi.
 */
@RestController
@RequestMapping("/api/settings/features")
@Tag(name = "settings", description = "Sozlamalar")
class FeaturesController {

    record FeatureRow(@Schema(description = "Kalit, masalan «new_features»") String key, boolean enabled,
            @Schema(nullable = true) Instant updatedAt, @Schema(nullable = true) String updatedBy) {}

    record FeatureUpdate(@NotNull Boolean enabled) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final CurrentActor actor;

    FeaturesController(JdbcClient jdbc, AuditLog audit, CurrentActor actor) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.actor = actor;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('settings.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Kompaniya kalitlari", description = "«Yangi imkoniyatlar» va keyingi modul kalitlari; standart — oʻchiq.")
    List<FeatureRow> list() {
        Map<String, FeatureRow> rows = jdbc.sql("""
                SELECT f.key, f.enabled, CASE WHEN f.updated_by IS NULL THEN NULL ELSE f.updated_at END AS at, e.full_name
                FROM company_feature f LEFT JOIN employee e ON e.id = f.updated_by""")
                .query((rs, n) -> new FeatureRow(rs.getString(1), rs.getBoolean(2),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant(), rs.getString(4)))
                .list().stream().collect(java.util.stream.Collectors.toMap(FeatureRow::key, r -> r));
        return Arrays.stream(Feature.values())
                .map(f -> rows.getOrDefault(f.key(), new FeatureRow(f.key(), false, null, null)))
                .toList();
    }

    @PutMapping("/{key}")
    @PreAuthorize("hasAuthority('settings.edit')")
    @Transactional
    @Operation(summary = "Kalitni yoqish yoki oʻchirish", description = "Faqat Direktor. Audit — eski → yangi.")
    List<FeatureRow> update(@PathVariable String key, @Valid @RequestBody FeatureUpdate body) {
        Feature f = Arrays.stream(Feature.values()).filter(x -> x.key().equals(key)).findFirst()
                .orElseThrow(() -> YuzplusException.notFound("feature.unknown"));
        Boolean old = jdbc.sql("SELECT enabled FROM company_feature WHERE key = :k FOR UPDATE").param("k", f.key()).query(Boolean.class)
                .optional().orElse(null);
        boolean value = body.enabled();
        if (old == null || old != value) {
            jdbc.sql("""
                    INSERT INTO company_feature (key, enabled, updated_by, updated_at) VALUES (:k, :v, :e, now())
                    ON CONFLICT (key) DO UPDATE SET enabled = EXCLUDED.enabled, updated_by = EXCLUDED.updated_by, updated_at = now()""")
                    .param("k", f.key()).param("v", value).param("e", actor.current().map(a -> a.employeeId()).orElse(null)).update();
            audit.record(AuditEntry.of("settings.feature", "company_feature", f.key())
                    .change(Map.of("enabled", String.valueOf(old != null && old)), Map.of("enabled", String.valueOf(value))));
        }
        return list();
    }
}
