package uz.yuzplus.shared.tenant;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.event.ApplicationFailedEvent;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;

/**
 * Ishga tushish davri (SA0-4): muhit tayyor boʻlgandan ilova tayyor boʻlguncha (Flyway, Hibernate tekshiruvi, boshlangʻich
 * hisob) kontekstsiz ulanish 1-kompaniyada — qatʼiy rejimda ham. {@code META-INF/spring.factories} orqali roʻyxatga olinadi
 * (kontekst yaratilishidan oldingi hodisalar uchun).
 */
public class TenantStartupListener implements ApplicationListener<ApplicationEvent> {

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (event instanceof ApplicationEnvironmentPreparedEvent) {
            TenantContext.startupBegan();
        } else if (event instanceof ApplicationReadyEvent) {
            TenantContext.markReady();
            TenantContext.startupEnded();
        } else if (event instanceof ApplicationFailedEvent) {
            TenantContext.startupEnded();
        }
    }
}
