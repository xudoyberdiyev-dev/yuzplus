package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TOP-TOZA START — orqaga moslik: qatʼiy rejim oʻchiq boʻlsa (texnik rejim unga ergashadi) toza bazada eski xatti-harakat:
 * 1-kompaniya oddiy, boshlangʻich CEO {@code public} da yaratiladi va «100+ ID» orqali 1-kompaniyaga aʼzo. Alohida kontekst — toza baza.
 */
@SpringBootTest(properties = {
    "yuzplus.tenant.strict=false",
    "yuzplus.tenant.technical-company-one=${yuzplus.tenant.strict}",
    "yuzplus.bootstrap.login=sa-eski-ceo",
    "yuzplus.bootstrap.password=Eski-parol-2026"})
@Import(TestcontainersConfig.class)
class CompanyOneLegacyBootstrapIT {

    @Autowired
    JdbcClient jdbc;

    /** Kontekst yaratilganda qatʼiy rejim (statik) oʻchirildi — keyingi test sinflari uchun qaytariladi. */
    @AfterAll
    static void restoreStrict() {
        TenantContext.setStrict(true);
    }

    @Test
    void strictOffKeepsOldBootstrap() {
        assertThat(jdbc.sql("SELECT name || ':' || technical FROM platform.company WHERE id = 1").query(String.class).single())
                .isEqualTo("100+:false");
        assertThat(jdbc.sql("SELECT r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.login = 'sa-eski-ceo'")
                .query(String.class).single()).isEqualTo("DIRECTOR");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.membership m JOIN platform.account a ON a.id = m.account_id
                WHERE a.login = 'sa-eski-ceo' AND m.company_id = 1""").query(Long.class).single()).isEqualTo(1);
    }
}
