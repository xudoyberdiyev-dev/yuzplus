package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA-KARKAS: «Platforma holati» (design/superadmin «Platforma holati») — faqat dastur ichidan ishonchli biladigan, xavfsiz maʼlumot:
 * versiya (commit qisqa belgisi), ishga tushgan vaqt, baza javobi va hajmi, migratsiyalar (platforma va har kompaniya sxemasi),
 * oxirgi 24 soatdagi server xatolari (guruhlangan, xom matnsiz). Ulanish satri, host/IP, sozlama qiymatlari CHIQARILMAYDI.
 * Zaxira nusxa va fon vazifalari dastur ichida kuzatilmaydi (Railway; {@code docs/zaxira-tiklash.md}) — javobda yoʻq.
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformHealthController {

    private static final Logger log = LoggerFactory.getLogger(PlatformHealthController.class);
    /** Sxema nomi SQL’ga qoʻyilishidan oldin tekshiriladi (platform.company dan, lekin baribir). */
    private static final Pattern SCHEMA = Pattern.compile("^[a-z_][a-z0-9_]{0,62}$");
    static final int TOP_ERRORS = 10;

    record HealthError(@Schema(description = "Istisno turi (qisqa klass nomi)") String exception,
            @Schema(description = "Soʻrov yoʻli (method + path)") String path, long count,
            @Schema(description = "Taʼsirlangan kompaniyalar soni") int companies,
            @Schema(nullable = true, description = "Taʼsirlangan kompaniya — faqat bitta boʻlsa") Long companyId,
            @Schema(nullable = true) String companyName, Instant firstAt, Instant lastAt) {}

    record PlatformHealth(Instant checkedAt, Instant startedAt,
            @Schema(nullable = true, description = "Dastur versiyasi — commit qisqa belgisi (7 belgi); nomaʼlum — null") String version,
            @Schema(description = "Baza soʻrovga javob berdimi") boolean databaseOk,
            @Schema(description = "Baza javob vaqti, ms") long databaseMs,
            @Schema(nullable = true, description = "Baza hajmi, MB") Long databaseSizeMb,
            @Schema(nullable = true, description = "Platforma sxemasining oxirgi migratsiyasi (P-versiya)") String platformMigration,
            @Schema(nullable = true, description = "Kompaniya sxemalaridagi eng yangi migratsiya (V-versiya)") String companyMigration,
            @Schema(description = "Roʻyxatdagi kompaniyalar (sxemalar)") int companies,
            @Schema(description = "Eng yangi migratsiyadan orqada qolgan kompaniya sxemalari") int companiesBehind,
            @Schema(description = "Muvaffaqiyatsiz migratsiya yozuvlari (barcha sxemalar)") int failedMigrations,
            @Schema(description = "Oxirgi 24 soatdagi server xatolari (barcha kompaniyalar)") long errors24h,
            @Schema(description = "Xato guruhlari (koʻpi bilan 10)") List<HealthError> errors) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final String version;

    PlatformHealthController(JdbcClient jdbc, Clock clock,
            @Value("${yuzplus.version:${RAILWAY_GIT_COMMIT_SHA:}}") String version) {
        this.jdbc = jdbc;
        this.clock = clock;
        String v = version == null ? "" : version.strip();
        this.version = v.isEmpty() ? null : v.substring(0, Math.min(7, v.length()));
    }

    @GetMapping("/health")
    @PreAuthorize("@platformAdmins.can('system.health')")
    @Operation(summary = "SA-KARKAS: platforma holati", description = "Versiya, baza, migratsiyalar va 24 soatlik server xatolari. "
            + "Ichki sirlar, ulanish satri, host/IP yoʻq. Faqat «system.health» ruxsati bilan.")
    PlatformHealth health() {
        Instant now = Instant.now(clock);
        Instant started = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
        long t0 = System.nanoTime();
        boolean dbOk;
        Long sizeMb = null;
        try {
            TenantContext.callPlatform(() -> jdbc.sql("SELECT 1").query(Integer.class).single());
            dbOk = true;
        } catch (RuntimeException e) {
            log.warn("Platforma holati: baza javob bermadi: {}", e.getClass().getSimpleName());
            return new PlatformHealth(now, started, version, false, (System.nanoTime() - t0) / 1_000_000, null, null, null, 0, 0, 0, 0,
                    List.of());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        try {
            sizeMb = TenantContext.callPlatform(() -> jdbc.sql("SELECT pg_database_size(current_database()) / 1048576").query(Long.class).single());
        } catch (RuntimeException e) {
            log.debug("Platforma holati: baza hajmi oʻqilmadi", e);
        }
        String platformMig = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT version FROM platform.flyway_history WHERE success AND version IS NOT NULL
                        ORDER BY installed_rank DESC LIMIT 1""").query(String.class).optional().orElse(null));
        int failed = TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.flyway_history WHERE NOT success")
                .query(Integer.class).single());

        record Company(long id, String name, String schema) {}
        List<Company> companies = TenantContext.callPlatform(() -> jdbc.sql("SELECT id, name, schema_name FROM platform.company ORDER BY id")
                .query((rs, n) -> new Company(rs.getLong(1), rs.getString(2), rs.getString(3))).list());

        Map<Long, Integer> versions = new HashMap<>();
        int best = -1;
        String bestText = null;
        long errors24h = 0;
        record Key(String exception, String path) {}
        record Agg(long count, Set<Long> companies, Instant first, Instant last) {}
        Map<Key, Agg> groups = new HashMap<>();
        for (Company c : companies) {
            if (!SCHEMA.matcher(c.schema()).matches()) {
                continue;
            }
            String s = c.schema();
            try {
                record Mig(String version, int rank, long failed) {}
                Mig mig = TenantContext.callPlatform(() -> jdbc.sql("SELECT (SELECT version FROM " + s + ".flyway_schema_history "
                                + "WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1), "
                                + "(SELECT count(*) FROM " + s + ".flyway_schema_history WHERE success AND version IS NOT NULL), "
                                + "(SELECT count(*) FROM " + s + ".flyway_schema_history WHERE NOT success)")
                        .query((rs, n) -> new Mig(rs.getString(1), rs.getInt(2), rs.getLong(3))).single());
                versions.put(c.id(), mig.rank());
                failed += (int) mig.failed();
                if (mig.rank() > best) {
                    best = mig.rank();
                    bestText = mig.version();
                }
                record Row(String exception, String path, long n, Instant first, Instant last) {}
                List<Row> rows = TenantContext.callPlatform(() -> jdbc.sql("SELECT exception, method || ' ' || path, count(*), "
                                + "min(occurred_at), max(occurred_at) FROM " + s + ".system_error "
                                + "WHERE occurred_at > now() - interval '24 hours' GROUP BY exception, method, path")
                        .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getTimestamp(4).toInstant(),
                                rs.getTimestamp(5).toInstant())).list());
                for (Row r : rows) {
                    errors24h += r.n();
                    Key k = new Key(shortName(r.exception()), r.path());
                    Agg a = groups.get(k);
                    Set<Long> ids = a == null ? new HashSet<>() : a.companies();
                    ids.add(c.id());
                    groups.put(k, a == null ? new Agg(r.n(), ids, r.first(), r.last())
                            : new Agg(a.count() + r.n(), ids, a.first().isBefore(r.first()) ? a.first() : r.first(),
                                    a.last().isAfter(r.last()) ? a.last() : r.last()));
                }
            } catch (RuntimeException e) {
                log.warn("Platforma holati: kompaniya {} sxemasi oʻqilmadi: {}", c.id(), e.getClass().getSimpleName());
            }
        }
        final int top = best;
        int behind = (int) companies.stream().filter(c -> versions.getOrDefault(c.id(), -1) < top).count();
        Map<Long, String> names = new HashMap<>();
        companies.forEach(c -> names.put(c.id(), c.name()));
        List<HealthError> errors = new ArrayList<>();
        groups.entrySet().stream()
                .sorted(Comparator.<Map.Entry<Key, Agg>>comparingLong(e -> e.getValue().count()).reversed()
                        .thenComparing(e -> e.getValue().last(), Comparator.reverseOrder()))
                .limit(TOP_ERRORS)
                .forEach(e -> {
                    Agg a = e.getValue();
                    Long only = a.companies().size() == 1 ? a.companies().iterator().next() : null;
                    errors.add(new HealthError(e.getKey().exception(), e.getKey().path(), a.count(), a.companies().size(), only,
                            only == null ? null : names.get(only), a.first(), a.last()));
                });
        return new PlatformHealth(now, started, version, dbOk, ms, sizeMb, platformMig, bestText, companies.size(), behind, failed,
                errors24h, errors);
    }

    /** «org.springframework.dao.DataAccessException» → «DataAccessException» (paket nomlari kerak emas). */
    static String shortName(String exception) {
        if (exception == null) {
            return "?";
        }
        int dot = exception.lastIndexOf('.');
        return dot < 0 ? exception : exception.substring(dot + 1);
    }
}
