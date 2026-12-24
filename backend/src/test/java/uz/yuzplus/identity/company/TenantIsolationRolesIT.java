package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA0-4 (7a-11): xuddi {@link TenantIsolationIT} — lekin ikkinchi qavat yoqilgan (har ulanishda kompaniya baza roli).
 * Butun oqim (kompaniya yaratish, Direktor kirishi, parol almashtirish, OpenAPI dagi barcha GET lar) rollar bilan ishlashi va
 * hech bir soʻrov ruxsat xatosi bilan yiqilmasligi shart.
 */
// yangi kompaniya yaratish himoyasi ham yoqilgan: qatʼiy rejim + baza rollari boʻlganda kompaniya yaratiladi
@SpringBootTest(properties = {"yuzplus.tenant.db-roles=true", "yuzplus.tenant.require-isolation=true"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TenantIsolationRolesIT extends TenantIsolationIT {

    @Override
    protected void checkServerErrors(List<String> errors) {
        assertThat(errors).as("baza rollari bilan 5xx").isEmpty();
    }

    /** Kompaniya rolida xodim yozuvi faqat shu kompaniyadagi oʻz aʼzoligi orqali hisobga bogʻlanadi (V195). */
    @Test
    void companyRoleLinksEmployeeOnlyToOwnMembership() {
        String other = "boshqa-" + UUID.randomUUID().toString().substring(0, 8);
        long foreign = TenantContext.callPlatform(() -> jdbc.sql("""
                INSERT INTO platform.account (login, password_hash, must_change_password) VALUES (:l, 'H-boshqa', false) RETURNING id""")
                .param("l", other).query(Long.class).single());
        String own = "oz-" + UUID.randomUUID().toString().substring(0, 8);
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT current_user").query(String.class).single()))
                .isEqualTo(Tenant.DEFAULT.dbRole());

        // yangi xodim — boshqa hisob id si bilan
        assertThatThrownBy(() -> TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password, account_id)
                SELECT :l, 'Sinov', id, 'H-yangi', false, :a FROM role WHERE code = 'PICKER'""")
                .param("l", own + "x").param("a", foreign).update()))
                .hasStackTraceContaining("tegishli emas");

        // mavjud xodimning hisobini almashtirish (parol bilan birga)
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Sinov', id, 'H-oz', false FROM role WHERE code = 'PICKER'""").param("l", own).update());
        assertThatThrownBy(() -> TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql(
                        "UPDATE employee SET account_id = :a, password_hash = 'H-yangi' WHERE login = :l")
                .param("a", foreign).param("l", own).update()))
                .hasStackTraceContaining("almashtirib");

        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a")
                .param("a", foreign).query(String.class).single())).isEqualTo("H-boshqa");
        // oʻz hisobi bilan parol yangilanishi — hisobga koʻchadi
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("UPDATE employee SET password_hash = 'H-oz2' WHERE login = :l")
                .param("l", own).update());
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE login = :l")
                .param("l", own).query(String.class).single())).isEqualTo("H-oz2");
    }

    /** V195: hisob haqidagi DEFINER funksiyalar faqat shu kompaniya xodimining hisobi uchun javob beradi. */
    @Test
    void accountFunctionsAnswerOnlyForOwnEmployees() {
        String other = "boshqa-" + UUID.randomUUID().toString().substring(0, 8);
        long company = 9_500_000 + java.util.concurrent.ThreadLocalRandom.current().nextInt(99_999);
        long foreign = TenantContext.callPlatform(() -> {
            jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'Boshqa', :s, 'SUSPENDED')")
                    .param("i", company).param("s", "c_" + company).update();
            long a = jdbc.sql("""
                    INSERT INTO platform.account (login, password_hash, must_change_password) VALUES (:l, 'H', false) RETURNING id""")
                    .param("l", other).query(Long.class).single();
            jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, 1)")
                    .param("a", a).param("c", company).update();
            jdbc.sql("INSERT INTO platform.platform_admin (account_id) VALUES (:a)").param("a", a).update();
            return a;
        });
        try {
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT yuzplus_account_shared(:a)").param("a", foreign)
                    .query(Boolean.class).single())).isFalse();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT yuzplus_account_is_platform(:a, 'yoq-login')")
                    .param("a", foreign).query(Boolean.class).single())).isFalse();
        } finally {
            TenantContext.runPlatform(() -> {
                jdbc.sql("DELETE FROM platform.platform_admin WHERE account_id = :a").param("a", foreign).update();
                jdbc.sql("DELETE FROM platform.membership WHERE account_id = :a").param("a", foreign).update();
                jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", company).update();
            });
        }
    }
}
