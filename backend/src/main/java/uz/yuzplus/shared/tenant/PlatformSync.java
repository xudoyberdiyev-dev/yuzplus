package uz.yuzplus.shared.tenant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 1-kompaniya xodimlarini «100+ ID» hisoblariga sinxronlash — joriy tranzaksiya ichida (SA0-2, 7a-12): yangi oʻrnatishda
 * boshlangʻich CEO hisobi yaratilgach darhol (aks holda u faqat keyingi ishga tushishda hisob olardi).
 */
@Component
public class PlatformSync {

    private final JdbcClient jdbc;

    PlatformSync(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void syncCompanyOne() {
        for (String sql : CompanyOneSync.STATEMENTS) {
            jdbc.sql(sql).update();
        }
    }
}
