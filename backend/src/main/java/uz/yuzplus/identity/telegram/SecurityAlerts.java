package uz.yuzplus.identity.telegram;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * XH-3: shubhali kirish haqida direktor(lar)ga Telegram xabari (bot va Telegram bogʻlangan boʻlsa). Kirish soʻrovini
 * kutdirmaslik uchun alohida (virtual) oqimda yuboriladi; xato kirishga taʼsir qilmaydi.
 */
@Component
public class SecurityAlerts {

    private static final Logger log = LoggerFactory.getLogger(SecurityAlerts.class);

    private final JdbcClient jdbc;
    /** Kechiktirilgan: {@link TelegramApprovals} → AuthService → SecurityAlerts halqasi boʻlmasin. */
    private final ObjectProvider<TelegramApprovals> telegramProvider;

    SecurityAlerts(JdbcClient jdbc, ObjectProvider<TelegramApprovals> telegram) {
        this.jdbc = jdbc;
        this.telegramProvider = telegram;
    }

    /** Joriy kompaniyaning faol direktorlariga {@code text} (ochiladigan sahifa — {@code path}). */
    public void toDirectors(String text, String path) {
        TelegramApprovals telegram = telegramProvider.getObject();
        if (!telegram.botEnabled()) {
            return;
        }
        var tenant = TenantContext.effective();
        Thread.ofVirtual().name("security-alert").start(() -> TenantContext.runAs(tenant, () -> {
            try {
                List<Long> to = jdbc.sql("""
                        SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id
                        WHERE e.status = 'ACTIVE' AND r.code = 'DIRECTOR' ORDER BY e.id""").query(Long.class).list();
                for (long e : to) {
                    telegram.personal(e, text, path, null);
                }
            } catch (RuntimeException ex) {
                log.warn("Xavfsizlik ogohlantirishi yuborilmadi: {}", ex.toString());
            }
        }));
    }
}
