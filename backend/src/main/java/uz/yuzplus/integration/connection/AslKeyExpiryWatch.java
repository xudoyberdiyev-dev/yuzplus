package uz.yuzplus.integration.connection;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import uz.yuzplus.integration.connection.IntegrationConnections.ExpiringKey;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * INT-1: Asl Belgisi API kaliti muddati nazorati — har kuni 07:10 (Toshkent), har kompaniyada, «Yangi imkoniyatlar» kaliti yoqiq
 * boʻlsa:
 *
 * <ol>
 *   <li>(sozlama {@code yuzplus.integration.asl-belgisi.key-check.enabled}, standart — oʻchiq) kaliti saqlangan har ulanishga
 *       {@code api-keys/check} — kuniga koʻpi bilan bitta (oxirgi 20 soatda qoʻlda tekshirilgan boʻlsa — soʻralmaydi); muddat
 *       ({@code key_expires_at}) va holat yangilanadi;
 *   <li>muddati oʻtgan «Ulangan» kalit — tashqi soʻrovsiz «Xato: kalit muddati tugagan»;
 *   <li>muddat tugashiga 14, 3 va 1 kun (yoki kamroq) qolganda va tugaganda — {@code integrations.manage} egalariga (Direktor, Bosh
 *       administrator) bildirishnoma (ilova + push). Har kalit muddati × bosqich uchun bir marta ({@code dedupKey}); kalit
 *       almashtirilsa (yangi muddat) — hisob qaytadan.
 * </ol>
 *
 * <p>Nega standart oʻchiq: soʻrov mijozning haqiqiy kaliti bilan davlat tizimiga ketadi — egasi va mijoz roziligidan keyin env’da
 * yoqiladi ({@code YUZPLUS_ASL_BELGISI_KEY_CHECK_ENABLED=true}). Oʻchiq boʻlsa ham ogohlantirishlar ishlaydi — muddat ulash va
 * qoʻlda «Ulanishni tekshirish» paytida saqlanadi.
 */
@Service
class AslKeyExpiryWatch {

    private static final Logger log = LoggerFactory.getLogger(AslKeyExpiryWatch.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    /** Kuniga bitta soʻrov: shu vaqt ichida (qoʻlda yoki avtomatik) tekshirilgan kalit qayta soʻralmaydi. */
    static final Duration MIN_INTERVAL = Duration.ofHours(20);
    static final String LINK = "/settings/integrations";

    private final Tenants tenants;
    private final Features features;
    private final IntegrationConnections connections;
    private final Notifications notifications;
    private volatile boolean checkEnabled;

    AslKeyExpiryWatch(Tenants tenants, Features features, IntegrationConnections connections, Notifications notifications,
            @Value("${yuzplus.integration.asl-belgisi.key-check.enabled:false}") boolean checkEnabled) {
        this.tenants = tenants;
        this.features = features;
        this.connections = connections;
        this.notifications = notifications;
        this.checkEnabled = checkEnabled;
    }

    record Result(int checked, int expired, int notified) {
        static final Result NONE = new Result(0, 0, 0);
    }

    @Scheduled(cron = "0 10 7 * * *", zone = "Asia/Tashkent")
    void daily() {
        tenants.forEachActive("AslKeyExpiryWatch.daily", this::run);
    }

    /** Bitta kompaniya uchun (joriy {@code TenantContext}). */
    Result run() {
        if (!features.isOn(Feature.NEW_FEATURES)) {
            return Result.NONE;
        }
        // avval muddati oʻtganlar «Xato» ga — ularga tashqi soʻrov ketmaydi
        int expired = connections.markExpired();
        int checked = checkEnabled ? connections.autoCheck(MIN_INTERVAL) : 0;
        int notified = 0;
        Instant now = connections.now();
        for (ExpiringKey k : connections.expiringKeys()) {
            try {
                notified += warn(k, now);
            } catch (RuntimeException e) {
                // bitta kalitdagi xato qolganlarini toʻxtatmaydi; logda kalit yoʻq
                log.warn("Kalit muddati bildirishnomasi yuborilmadi: ulanish {}, filial {} — {}", k.connectionId(), k.branchId(),
                        e.getClass().getSimpleName());
            }
        }
        if (checked + expired + notified > 0) {
            log.info("Asl Belgisi kalit muddati: {} ta tekshirildi, {} ta muddati tugadi, {} ta bildirishnoma", checked, expired, notified);
        }
        return new Result(checked, expired, notified);
    }

    private int warn(ExpiringKey k, Instant now) {
        boolean expired = !k.expiresAt().isAfter(now);
        int days = IntegrationConnections.daysLeft(k.expiresAt(), now);
        String stage = expired ? "expired" : String.valueOf(stage(days));
        LocalDate end = LocalDate.ofInstant(k.expiresAt(), IntegrationConnections.TASHKENT);
        String dedup = "intKey:" + k.connectionId() + ":" + end + ":" + stage;
        String text = expired ? "intKeyExpired" : "intKeyExpiring";
        return notifications.notify("integrations.manage", k.branchId(), List.of(),
                notifications.message("integration", text, LINK, dedup, k.branchName(), end.format(DAY), Math.max(days, 0)));
    }

    /** Ogohlantirish bosqichi: 14 → 3 → 1 kun (oraliq kunlarda — oldingi bosqich, takrorlanmaydi). */
    static int stage(int daysLeft) {
        if (daysLeft <= 1) {
            return 1;
        }
        return daysLeft <= 3 ? 3 : IntegrationConnections.EXPIRY_WARN_DAYS;
    }

    /** Sinov uchun. */
    void checkEnabled(boolean enabled) {
        this.checkEnabled = enabled;
    }
}
