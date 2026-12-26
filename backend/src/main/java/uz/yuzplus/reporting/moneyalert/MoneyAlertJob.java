package uz.yuzplus.reporting.moneyalert;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.Tenants;

/** AI2-1: har 15 daqiqada har faol kompaniyada qoidalarni tekshiradi — faqat «Yangi imkoniyatlar» kaliti yoqilgan kompaniyada. */
@Component
class MoneyAlertJob {

    private static final Logger log = LoggerFactory.getLogger(MoneyAlertJob.class);

    private final Tenants tenants;
    private final MoneyAlerts alerts;
    private final Clock clock;

    MoneyAlertJob(Tenants tenants, MoneyAlerts alerts, Clock clock) {
        this.tenants = tenants;
        this.alerts = alerts;
        this.clock = clock;
    }

    @Scheduled(cron = "0 7/15 * * * *", zone = "Asia/Tashkent")
    void tick() {
        try {
            // «Yangi imkoniyatlar» kaliti oʻchiq kompaniyada scan oʻzi hech narsa qilmaydi
            tenants.forEachActive("MoneyAlertJob.tick", () -> alerts.scan(clock.instant()));
        } catch (RuntimeException e) {
            log.warn("Pul nazorati tekshiruvi bajarilmadi: {}", e.getMessage());
        }
    }
}
