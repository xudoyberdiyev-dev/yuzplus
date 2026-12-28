package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;

/**
 * SA0-2: platforma sxemasi (P1–P3), pg_trgm → ext, 1-kompaniya roʻyxati va «100+ ID» hisoblar sinxroni (takror
 * xavfsiz), V-migratsiyalarning boʻsh kompaniya sxemasiga toʻliq qoʻllanishi va kompaniyalar orasida maʼlumot ajralishi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformMigrationsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    Flyway flyway;

    @Test
    void platformSchemaAndCompanyOne() {
        assertThat(jdbc.sql("SELECT schema_name || ':' || status || ':' || industry FROM platform.company WHERE id = 1").query(String.class)
                .single()).isEqualTo("public:ACTIVE:PHARMA");
        assertThat(jdbc.sql("SELECT extnamespace::regnamespace::text FROM pg_extension WHERE extname = 'pg_trgm'").query(String.class)
                .single()).isEqualTo("ext");
        assertThat(jdbc.sql("SELECT similarity('paracetamol', 'paracetamol')").query(Double.class).single()).isEqualTo(1.0);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.flyway_history WHERE success").query(Long.class).single()).isGreaterThanOrEqualTo(3);
        // platforma auditi — faqat qoʻshiladi
        jdbc.sql("INSERT INTO platform.platform_audit (action) VALUES ('test')").update();
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.platform_audit").update()).hasStackTraceContaining("faqat qoʻshiladi");
    }

    /** TOP-TOZA START: texnik rejim mavjud bazaga taʼsir qilmaydi — 1-kompaniya qatori bor, belgi va nom oʻzgarmaydi. */
    @Test
    void technicalModeDoesNotTouchExistingCompanyOne() {
        String before = jdbc.sql("SELECT name || ':' || technical FROM platform.company WHERE id = 1").query(String.class).single();
        assertThat(before).endsWith(":false");
        CompanyOneSync.run(dataSource, true);
        assertThat(jdbc.sql("SELECT name || ':' || technical FROM platform.company WHERE id = 1").query(String.class).single())
                .isEqualTo(before);
    }

    @Test
    void companyOneSyncIsIdempotentAndFollowsEmployee() {
        String login = "sa" + UUID.randomUUID().toString().substring(0, 8);
        long emp = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'SA0 Sinov', id, 'hash-1', false FROM role WHERE code = 'PICKER' RETURNING id""")
                .param("l", login).query(Long.class).single();

        CompanyOneSync.run(dataSource);
        CompanyOneSync.run(dataSource);

        Long account = jdbc.sql("SELECT account_id FROM employee WHERE id = :e").param("e", emp).query(Long.class).single();
        assertThat(account).isNotNull();
        assertThat(jdbc.sql("SELECT count(*) FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT employee_id FROM platform.membership WHERE account_id = :a AND company_id = 1").param("a", account)
                .query(Long.class).single()).isEqualTo(emp);

        jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'sinov', password_hash = 'hash-2' WHERE id = :e")
                .param("e", emp).update();
        CompanyOneSync.run(dataSource);
        // hisob faol qoladi (boshqa kompaniyalarda ishlay oladi), parol — yangilandi; bloklash — faqat shu kompaniya aʼzoligida
        assertThat(jdbc.sql("SELECT status || ':' || password_hash FROM platform.account WHERE id = :a").param("a", account)
                .query(String.class).single()).isEqualTo("ACTIVE:hash-2");
        assertThat(jdbc.sql("SELECT status FROM platform.membership WHERE account_id = :a").param("a", account).query(String.class)
                .single()).isEqualTo("BLOCKED");
    }

    @Test
    void allCompanyMigrationsApplyToEmptySchemaAndDataStaysSeparate() {
        Tenant t = new Tenant(9901, "c_9901");
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash)
                SELECT :l, 'SA0 Bir', id, 'h' FROM role WHERE code = 'PICKER'""")
                .param("l", "sb" + UUID.randomUUID().toString().substring(0, 8)).update();
        jdbc.sql("CREATE SCHEMA c_9901").update();
        try {
            TenantMigrations.migrateCompany(flyway.getConfiguration(), t);

            long expected = jdbc.sql("SELECT count(*) FROM public.flyway_schema_history WHERE success").query(Long.class).single();
            assertThat(jdbc.sql("SELECT count(*) FROM c_9901.flyway_schema_history WHERE success").query(Long.class).single())
                    .isEqualTo(expected);
            long publicEmployees = jdbc.sql("SELECT count(*) FROM public.employee").query(Long.class).single();
            assertThat(publicEmployees).isPositive();
            // kompaniya kontekstida — faqat oʻz sxemasi (boʻsh), 1-kompaniya xodimlari koʻrinmaydi
            assertThat(TenantContext.callAs(t, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isZero();
            assertThat(TenantContext.callAs(t, () -> jdbc.sql("SELECT similarity('a', 'a')").query(Double.class).single())).isEqualTo(1.0);
            // 7a-14: qulf kalitlari — 1-kompaniyada avvalgidek (tuz 0), boshqa kompaniyada boshqa
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT yuzplus_lock_salt()").query(Long.class).single())).isZero();
            assertThat(TenantContext.callAs(t, () -> jdbc.sql("SELECT yuzplus_lock_salt()").query(Long.class).single())).isNotZero();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single()))
                    .isEqualTo(publicEmployees);
        } finally {
            jdbc.sql("DROP SCHEMA c_9901 CASCADE").update();
        }
    }
}
