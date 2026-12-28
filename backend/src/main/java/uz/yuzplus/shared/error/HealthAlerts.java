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
 *   <li>Server xatolari (5xx): oxirgi N daqiqada chegaradan koʻp ({@code system_error} jurnali).</li>
 *   <li>Baza javob bermayapti (soʻrov xatosi).</li>
 *   <li>Baza hajmi chegaraning 85% idan oshdi (chegara {@code YUZPLUS_DB_SIZE_LIMIT_MB} berilganda; 0 — oʻchiq).</li>
 * </ul>
 * Kunlik zaxira borligini dastur ichidan tekshirib boʻlmaydi (Railway API kaliti yoʻq) — bu Railway zaxira jadvali va
 * {@code docs/zaxira-tiklash.md} dagi qoʻlda tekshiruv bilan.
 *
 * <p><b>Kompaniya konteksti (qatʼiy rejim, baza rollari):</b> rejali oqimda kontekst yoʻq — kontekstsiz soʻrov boʻsh sxemaga
 * tushib yiqiladi. Shuning uchun baza tirikligi va hajmi platforma darajasida ({@link TenantContext#callPlatform}), 5xx soni
 * esa har faol kompaniya oʻz kontekstida ({@code system_error} — kompaniya sxemasida) sanab, jamlanadi. Baza uzilishi faqat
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
    private final long dbSizeLimitMb;
    private final int dbSizePercent;
    private final AlertLatch latch = new AlertLatch();

    HealthAlerts(JdbcClient jdbc, SystemErrors errors, Tenants tenants, @Value("${yuzplus.monitoring.enabled:true}") boolean enabled,
            @Value("${yuzplus.monitoring.window-minutes:10}") int windowMinutes,
            @Value("${yuzplus.monitoring.errors-threshold:10}") long errorsThreshold,
            @Value("${yuzplus.monitoring.db-size-limit-mb:0}") long dbSizeLimitMb,
            @Value("${yuzplus.monitoring.db-size-percent:85}") int dbSizePercent) {
        this.jdbc = jdbc;
        this.errors = errors;
        this.tenants = tenants;
        this.enabled = enabled;
        this.windowMinutes = windowMinutes;
        this.errorsThreshold = errorsThreshold;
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
        long recent = dbDown ? 0 : recentErrors();
        latch.update("db", dbDown, "🔴 100+: baza javob bermayapti (dastur bazaga ulana olmadi). Railway → Postgres holatini tekshiring.",
                "✅ 100+: baza yana javob bermoqda.").ifPresent(out::add);
        if (!dbDown) {
            latch.update("errors", recent >= errorsThreshold,
                    "🔴 100+: oxirgi " + windowMinutes + " daqiqada " + recent + " ta server xatosi (chegara " + errorsThreshold
                            + "). Tafsilot: Sozlamalar → Xavfsizlik → Tizim holati.",
                    "✅ 100+: server xatolari odatdagi holatga qaytdi.").ifPresent(out::add);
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

    /** Oxirgi oynadagi 5xx — barcha faol kompaniyalar boʻyicha jami (har biri oʻz kontekstida). */
    private long recentErrors() {
        long total = 0;
        for (Tenant t : tenants.active()) {
            try {
                total += TenantContext.callAs(t, () -> jdbc.sql(
                                "SELECT count(*) FROM system_error WHERE occurred_at > now() - make_interval(mins => :m)")
                        .param("m", windowMinutes)
                        .query(Long.class)
                        .single());
            } catch (RuntimeException e) {
                log.warn("Monitoring: kompaniya {} xatolari sanalmadi: {}", t.companyId(), e.getMessage());
            }
        }
        return total;
    }
}
