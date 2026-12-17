package uz.yuzplus.shared.tenant;

import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;

/**
 * Kompaniya konteksti ulanishlari (SA0-1).
 *
 * <ul>
 *   <li>Asosiy {@code dataSource} (Hikari) {@link TenantDataSource} bilan oʻraladi — JPA, JdbcClient, Flyway, Spring Session
 *       hammasi shu orqali ulanadi.</li>
 *   <li>{@link TenantFilter} — barcha filtrlardan oldin.</li>
 *   <li>{@code yuzplus.tenant.strict} (standart {@code false}, 1-reliz): kontekstsiz ulanish 1-kompaniyaga yoʻnaltiriladi va
 *       hisoblanadi; {@code true} — boʻsh sxemaga (xato).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class TenantConfig {

    @Bean
    static BeanPostProcessor tenantDataSourceWrapper() {
        return new Wrapper();
    }

    @Bean
    TenantFilter tenantFilter(PlatformDirectory directory) {
        return new TenantFilter(directory);
    }

    /** SA0-2: platforma + har kompaniya migratsiyalari (Spring Boot’ning oddiy {@code flyway.migrate()} oʻrniga). */
    @Bean
    TenantMigrations tenantMigrations() {
        return new TenantMigrations();
    }

    @EventListener(ApplicationReadyEvent.class)
    void ready() {
        TenantContext.markReady();
    }

    static final class Wrapper implements BeanPostProcessor, EnvironmentAware {

        @Override
        public void setEnvironment(Environment environment) {
            TenantContext.setStrict(environment.getProperty("yuzplus.tenant.strict", Boolean.class, false));
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if ("dataSource".equals(beanName) && bean instanceof DataSource ds && !(bean instanceof TenantDataSource)) {
                return new TenantDataSource(ds);
            }
            return bean;
        }
    }
}
