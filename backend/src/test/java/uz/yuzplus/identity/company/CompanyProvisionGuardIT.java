package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantRoles;
import uz.yuzplus.UniqueCodes;

/** Yangi kompaniya faqat kompaniyalarni ajratish toʻliq yoqilganda (qatʼiy rejim + baza rollari) yaratiladi. */
@SpringBootTest(properties = "yuzplus.tenant.require-isolation=true")
@Import(TestcontainersConfig.class)
class CompanyProvisionGuardIT {

    @Autowired
    CompanyProvisioner provisioner;

    @Autowired
    TenantRoles roles;

    @Autowired
    JdbcClient jdbc;

    @Test
    void refusedWithoutDatabaseRoles() {
        assertThat(roles.enabled()).isFalse();
        assertThat(roles.secondLayer()).isFalse();
        assertThatThrownBy(() -> provisioner.create("Himoyasiz", null, CompanyProvisioner.Industry.PHARMA, "Direktor", null))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.code()).isEqualTo("company.isolationOff");
                });
        assertThat(jdbc.sql("SELECT count(*) FROM platform.company WHERE name = 'Himoyasiz'").query(Long.class).single()).isZero();
    }

    @Test
    void suspendedCompanyIsNotResumedWithoutIsolation() {
        long id = UniqueCodes.nextInt(9_400_000, 9_400_000 + 99_999);
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'Toʻxtatilgan', :s, 'SUSPENDED')")
                .param("i", id).param("s", "c_" + id).update();
        try {
            assertThatThrownBy(() -> provisioner.checkResume(id))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> {
                        assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(e.code()).isEqualTo("company.isolationOffResume");
                    });
            // toʻxtatilmagan kompaniya — tekshiruvsiz
            provisioner.checkResume(1);
        } finally {
            jdbc.sql("DELETE FROM platform.company WHERE id = :i").param("i", id).update();
        }
    }
}
