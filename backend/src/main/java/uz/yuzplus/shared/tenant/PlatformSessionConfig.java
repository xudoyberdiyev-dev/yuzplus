package uz.yuzplus.shared.tenant;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.session.jdbc.config.annotation.SpringSessionDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Veb-seanslar (Spring Session JDBC, {@code platform.spring_session*}) — har doim platforma darajasida: kompaniya baza roli
 * oʻrnatilmaydi ({@link TenantRoles}), soʻrov qaysi kompaniya kontekstida boʻlishidan qatʼi nazar. Kompaniya rollariga bu
 * jadvallar ruxsati berilmaydi.
 *
 * <p>Ulanishlar asosiy hovuzdan, lekin {@link TenantDataSource} orqali imtiyozli blokda olinadi — fizik ulanishdagi rol/sxema
 * eslab qolinishi buzilmaydi. Seans tranzaksiyasi alohida ({@code REQUIRES_NEW}, shu DataSource boʻyicha) — soʻrovdagi kompaniya
 * tranzaksiyasi ulanishi ishlatilmaydi.
 *
 * <p>Ikkala bean ham {@code defaultCandidate = false}: asosiy {@code dataSource} va {@code TransactionTemplate} avtomatik
 * sozlamasi oʻzgarmaydi, ular faqat Spring Session’ning malakali (qualifier) kirish nuqtalariga beriladi.
 */
@Configuration(proxyBeanMethods = false)
class PlatformSessionConfig {

    static final String TX = "springSessionTransactionOperations";

    @Bean(defaultCandidate = false)
    @SpringSessionDataSource
    DataSource platformSessionDataSource(DataSource dataSource) {
        return new PlatformDataSource(dataSource);
    }

    @Bean(name = TX, defaultCandidate = false)
    @Qualifier(TX)
    TransactionOperations springSessionTransactionOperations(@SpringSessionDataSource DataSource platformSessionDataSource) {
        TransactionTemplate t = new TransactionTemplate(new DataSourceTransactionManager(platformSessionDataSource));
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return t;
    }

    /** Har ulanish — platforma darajasida ({@link TenantContext#callPlatform}). */
    static final class PlatformDataSource extends DelegatingDataSource {

        PlatformDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return platform(() -> obtainTargetDataSource().getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return platform(() -> obtainTargetDataSource().getConnection(username, password));
        }

        private interface Open {
            Connection get() throws SQLException;
        }

        private static Connection platform(Open open) throws SQLException {
            SQLException[] failure = new SQLException[1];
            Connection c = TenantContext.callPlatform(() -> {
                try {
                    return open.get();
                } catch (SQLException e) {
                    failure[0] = e;
                    return null;
                }
            });
            if (failure[0] != null) {
                throw failure[0];
            }
            return c;
        }
    }
}
