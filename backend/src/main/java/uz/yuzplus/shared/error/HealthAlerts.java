package uz.yuzplus.shared.error;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * MON-2: ichki monitoring — har {@code yuzplus.monitoring.interval} da tekshiradi va muammo boʻlsa tizim Telegram chatiga
 * ({@code YUZPLUS_TELEGRAM_CHAT_ID} — faqat egasi) xabar yuboradi; tuzalganda «✅ tuzaldi». Bot tokeni yoʻq boʻlsa — jim (faqat log).
 *
 * <ul>
 *   <li>Server xatolari (5xx): oxirgi N daqiqada chegaradan koʻp ({@code system_error} jurnali; kirishsiz soʻrov xatolari —
 *   alohida, yuqori chegara bilan 🟠, 🔴 ga qoʻshilmaydi; birlashtirilgan takrorlar {@code occurrences} orqali sanaladi; 🟠 6 soatda
 *   koʻpi bilan bir marta, «tuzaldi» — 2 ta ketma-ket toza tekshiruvdan keyin).</li>
 *   <li>Baza javob bermayapti (soʻrov xatosi).</li>
 *   <li>Baza hajmi chegaraning 85% idan oshdi (chegara {@code YUZPLUS_DB_SIZE_LIMIT_MB} berilganda; 0 — oʻchiq).</li>
 * </ul>
 * Kunlik zaxira borligini dastur ichidan tekshirib boʻlmaydi (Railway API kaliti yoʻq) — bu Railway zaxira jadvali va
 * {@code docs/zaxira-tiklash.md} dagi qoʻlda tekshiruv bilan.
 *
 * <p><b>Kompaniya konteksti (qatʼiy rejim, baza rollari):</b> rejali oqimda kontekst yoʻq — kontekstsiz soʻrov boʻsh sxemaga
 * tushib yiqiladi. Shuning uchun baza tirikligi va hajmi platforma darajasida ({@link TenantContext#callPlatform}), 5xx soni
 * esa har faol kompaniya oʻz kontekstida ({@code system_error} — kompaniya sxemasida) sanab, jamlanadi; kompaniyaga bogʻlanmagan
 * xatolar (kirishsiz, super admin, kontekstsiz rejali ishlar — {@code platform.system_error}) platforma darajasida qoʻshiladi. Baza uzilishi faqat
 * platforma soʻrovi yiqilganda; bitta kompaniyada sanash xatosi «baza ishlamayapti» emas (log + qolganlari jamlanadi).
 */
@Component
class HealthAlerts {

    private static final Logger log = LoggerFactory.getLogger(HealthAlerts.class);

    private final JdbcClient jdbc;
    private final SystemErrors errors;
    private final Tenants tenants;
    private final boolean enabled;
    private final int windowMinutes;
    private final long errorsThreshold;
    private final long anonymousErrorsThreshold;
    private final long dbSizeLimitMb;
    private final int dbSizePercent;
    private final AlertLatch latch = new AlertLatch();
    /** Kirishsiz xatolar 🟠: «tuzaldi» uchun ketma-ket toza tekshiruvlar va qayta xabar oraligʻi. */
    static final int ANON_CLEAN_CHECKS = 2;
    static final long ANON_COOLDOWN_MILLIS = 6 * 3_600_000L;

    HealthAlerts(JdbcClient jdbc, SystemErrors errors, Tenants tenants, @Value("${yuzplus.monitoring.enabled:true}") boolean enabled,
            @Value("${yuzplus.monitoring.window-minutes:10}") int windowMinutes,
            @Value("${yuzplus.monitoring.errors-threshold:10}") long errorsThreshold,
            @Value("${yuzplus.monitoring.anonymous-errors-threshold:100}") long anonymousErrorsThreshold,
            @Value("${yuzplus.monitoring.db-size-limit-mb:0}") long dbSizeLimitMb,
            @Value("${yuzplus.monitoring.db-size-percent:85}") int dbSizePercent) {
        this.jdbc = jdbc;
        this.errors = errors;
        this.tenants = tenants;
        this.enabled = enabled;
        this.windowMinutes = windowMinutes;
        this.errorsThreshold = errorsThreshold;
        this.anonymousErrorsThreshold = anonymousErrorsThreshold;
        this.dbSizeLimitMb = dbSizeLimitMb;
        this.dbSizePercent = dbSizePercent;
    }

    @Scheduled(fixedDelayString = "${yuzplus.monitoring.interval:PT5M}", initialDelayString = "${yuzplus.monitoring.interval:PT5M}")
    void scheduled() {
        if (enabled) {
            check().forEach(text -> {
                if (!errors.telegram(text)) {
                    log.warn("Monitoring (Telegram sozlanmagan): {}", text);
                }
            });
        }
    }

    /** Bitta tekshiruv; yuborilishi kerak boʻlgan xabarlar (testlar uchun ochiq). */
    List<String> check() {
        List<String> out = new ArrayList<>();
        long sizeMb = 0;
        boolean dbDown = false;
        try {
            // platforma darajasida (kompaniya rolisiz): tiriklik + hajm — kontekst yoʻqligi bu yerda xato bermaydi
            sizeMb = TenantContext.callPlatform(() -> jdbc.sql("SELECT pg_database_size(current_database()) / 1048576")
                    .query(Long.class)
                    .single());
        } catch (RuntimeException e) {
            dbDown = true;
            log.warn("Monitoring: bazaga soʻrov xatosi: {}", e.getMessage());
        }
        latch.update("db", dbDown, "🔴 100+: baza javob bermayapti (dastur bazaga ulana olmadi). Railway → Postgres holatini tekshiring.",
                "✅ 100+: baza yana javob bermoqda.").ifPresent(out::add);
        if (!dbDown) {
            ErrorCount count = recentErrors();
            latch.update("count", count.failed() > 0,
                    "🟠 100+: " + count.failed() + " ta kompaniyada server xatolari sanalmadi (monitoring). Tafsilot: server logi.",
                    "✅ 100+: server xatolari yana barcha kompaniyalarda sanalmoqda.").ifPresent(out::add);
            String errorsText = "🔴 100+: oxirgi " + windowMinutes + " daqiqada " + count.total() + " ta server xatosi (chegara "
                    + errorsThreshold + "). Tafsilot: Sozlamalar → Xavfsizlik → Tizim holati.";
            boolean over = count.total() >= errorsThreshold;
            // Sanash toʻliq boʻlmasa — «errors» holati saqlanadi: chala son bilan yolgʻon «✅ tuzaldi» yoʻq; chala son ham
            // chegaradan oshsa — ogohlantirish baribir ochiladi.
            if (count.failed() == 0 || over) {
                latch.update("errors", over, errorsText, "✅ 100+: server xatolari odatdagi holatga qaytdi.").ifPresent(out::add);
            }
            // Kirishsiz soʻrov xatolari alohida (har kim chaqira oladi — 🔴 ga qoʻshilmaydi), yuqori chegara bilan 🟠
            boolean anonOver = count.anonymous() >= anonymousErrorsThreshold;
            if (count.failed() == 0 || anonOver) {
                // Yoqilib-oʻchib spam boʻlmasin: «tuzaldi» — 2 ta ketma-ket toza tekshiruvdan keyin, 🟠 — 6 soatda koʻpi bilan bir marta
                latch.updateDebounced("anonymous", anonOver, "🟠 100+: oxirgi " + windowMinutes + " daqiqada kirishsiz soʻrovlarda "
                                + count.anonymous() + " ta server xatosi (urinishlar; chegara " + anonymousErrorsThreshold
                                + "). Hujum yoki kirish sahifasi xatosi boʻlishi mumkin. Yozuvlar platforma jurnalida "
                                + "(platform.system_error, anonymous) — kompaniyalarning «Tizim holati» da koʻrinmaydi.",
                        "✅ 100+: kirishsiz soʻrovlardagi server xatolari odatdagi holatga qaytdi.", ANON_CLEAN_CHECKS,
                        ANON_COOLDOWN_MILLIS, System.currentTimeMillis()).ifPresent(out::add);
            }
            if (dbSizeLimitMb > 0) {
                long limit = dbSizeLimitMb * dbSizePercent / 100;
                latch.update("disk", sizeMb >= limit,
                        "🟠 100+: baza hajmi " + sizeMb + " MB — chegaraning " + dbSizePercent + "% idan oshdi (" + dbSizeLimitMb
                                + " MB). Railway’da hajmni oshirish kerak.",
                        "✅ 100+: baza hajmi chegaradan pastga tushdi (" + sizeMb + " MB).").ifPresent(out::add);
            }
        }
        return out;
    }

    /** Oxirgi oynadagi 5xx (urinishlar, {@code SUM(occurrences)}): kirgan/ichki, kirishsiz va sanab boʻlmagan kompaniyalar soni. */
    record ErrorCount(long total, long anonymous, int failed) {}

    /** Oxirgi oynadagi 5xx — barcha faol kompaniyalar boʻyicha jami (har biri oʻz kontekstida; testlar uchun ochiq). */
    ErrorCount recentErrors() {
        long total = 0;
        long anonymous = 0;
        int failed = 0;
        List<String> causes = new ArrayList<>();
        List<Tenant> companies = List.of();
        try {
            companies = tenants.active();
        } catch (RuntimeException e) {
            failed++;
            causes.add("roʻyxat:" + e.getClass().getSimpleName());
        }
        for (Tenant t : companies) {
            try {
                long[] c = TenantContext.callAs(t, () -> count(SystemErrors.COMPANY_TABLE));
                total += c[0];
                anonymous += c[1];
            } catch (RuntimeException e) {
                failed++;
                causes.add(t.companyId() + ":" + e.getClass().getSimpleName());
            }
        }
        try {
            long[] c = TenantContext.callPlatform(() -> count(SystemErrors.PLATFORM_TABLE));
            total += c[0];
            anonymous += c[1];
        } catch (RuntimeException e) {
            failed++;
            causes.add("platform:" + e.getClass().getSimpleName());
        }
        if (failed > 0) {
            log.warn("Monitoring: {} ta kompaniyada server xatolari sanalmadi: {}", failed, causes);
        }
        return new ErrorCount(total, anonymous, failed);
    }

    private long[] count(String table) {
        return jdbc.sql("""
                        SELECT coalesce(sum(occurrences) FILTER (WHERE NOT anonymous), 0) AS n,
                               coalesce(sum(occurrences) FILTER (WHERE anonymous), 0) AS a
                        FROM %s WHERE occurred_at > now() - make_interval(mins => :m)""".formatted(table))
                .param("m", windowMinutes)
                .query((rs, n) -> new long[] {rs.getLong("n"), rs.getLong("a")})
                .single();
    }
}
