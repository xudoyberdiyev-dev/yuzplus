package uz.yuzplus.shared.tenant;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.LocaleResolver;

/**
 * Kompaniya konteksti ulanishlari (SA0-1).
 *
 * <ul>
 *   <li>Asosiy {@code dataSource} (Hikari) {@link TenantDataSource} bilan oʻraladi — JPA, JdbcClient, Flyway hammasi shu orqali
 *       ulanadi; Spring Session — shu hovuzdan, lekin doim platforma darajasida ({@link PlatformSessionConfig}).</li>
 *   <li>{@link TenantFilter} — barcha filtrlardan oldin.</li>
 *   <li>{@code yuzplus.tenant.strict} (standart {@code false}, 1-reliz): kontekstsiz ulanish 1-kompaniyaga yoʻnaltiriladi va
 *       hisoblanadi; {@code true} — boʻsh sxemaga (xato).</li>
 *   <li>{@code yuzplus.tenant.db-roles} (standart {@code false}): ulanishda kompaniya baza roli ({@link TenantRoles}).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class TenantConfig {

    @Bean
    static BeanPostProcessor tenantDataSourceWrapper() {
        return new Wrapper();
    }

    @Bean
    TenantFilter tenantFilter(PlatformDirectory directory, @Lazy LocaleResolver locales,
            @Lazy @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        return new TenantFilter(directory, locales, resolver);
    }

    /** SA0-2: platforma + har kompaniya migratsiyalari (Spring Boot’ning oddiy {@code flyway.migrate()} oʻrniga). */
    @Bean
    TenantMigrations tenantMigrations(Environment env) {
        return new TenantMigrations(dbRoles(env), technicalCompanyOne(env));
    }

    /** SA0-4: kompaniya baza rollari (ikkinchi qavat). */
    @Bean
    TenantRoles tenantRoles(DataSource dataSource, Environment env) {
        return new TenantRoles(dataSource, dbRoles(env));
    }

    /**
     * TOP-TOZA START: toza bazada 1-kompaniya ({@code public}) — texnik joy (xodimsiz, platforma roʻyxatlarida yoʻq).
     * {@code yuzplus.tenant.technical-company-one}; berilmagan boʻlsa — qatʼiy rejim qiymati.
     */
    static boolean technicalCompanyOne(Environment env) {
        return env.getProperty("yuzplus.tenant.technical-company-one", Boolean.class,
                env.getProperty("yuzplus.tenant.strict", Boolean.class, false));
    }

    static boolean dbRoles(Environment env) {
        return env.getProperty("yuzplus.tenant.db-roles", Boolean.class, false);
    }

    static final class Wrapper implements BeanPostProcessor, EnvironmentAware {

        private boolean roles;

        @Override
        public void setEnvironment(Environment environment) {
            TenantContext.setStrict(environment.getProperty("yuzplus.tenant.strict", Boolean.class, false));
            roles = dbRoles(environment);
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if ("dataSource".equals(beanName) && bean instanceof DataSource ds && !(bean instanceof TenantDataSource)) {
                return new TenantDataSource(ds, roles);
            }
            return bean;
        }
    }
}
