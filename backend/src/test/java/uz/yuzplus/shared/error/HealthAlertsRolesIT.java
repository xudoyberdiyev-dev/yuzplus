package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantRoles;

/**
 * MON-2 + SA0-4: xuddi {@link HealthAlertsIT} — qatʼiy rejim va kompaniya baza rollari yoqilgan (2.01 dagi production holati):
 * sogʻlom bazada yolgʻon «baza ishlamayapti» yoʻq, 5xx chegarasi va hajm ogohlantirishi ishlaydi.
 */
@SpringBootTest(properties = {
    "yuzplus.test.isolation=branch-admin",
    "yuzplus.tenant.strict=true",
    "yuzplus.tenant.db-roles=true",
    "yuzplus.tenant.require-isolation=true"})
@Import(TestcontainersConfig.class)
class HealthAlertsRolesIT extends HealthAlertsIT {

    @Autowired
    TenantRoles roles;

    /** Kompaniyaga bogʻlanmagan xatolar jurnali (platform.system_error) kompaniya baza roli bilan oʻqilmaydi va yozilmaydi. */
    @Test
    void companyRoleCannotReadPlatformErrors() {
        assertDenied(Tenant.DEFAULT);
    }

    /** 1-kompaniyadan boshqa (DEFAULT boʻlmagan) kompaniya roli ham platforma xato jurnalini koʻrmaydi. */
    @Test
    void otherCompanyRoleCannotReadPlatformErrors() {
        int id = UniqueCodes.nextInt(9_600_000, 9_699_999);
        Tenant other = new Tenant(id, Tenant.schemaFor(id));
        try {
            TenantContext.runPlatform(() -> jdbc.sql("CREATE SCHEMA IF NOT EXISTS " + other.schema()).update());
            TenantContext.runPlatform(() -> roles.ensure(other));
            assertThat(TenantContext.callAs(other, () -> jdbc.sql("SELECT current_user").query(String.class).single()))
                    .as("soʻrov haqiqatan shu kompaniya roli bilan").isEqualTo(other.dbRole());
            assertDenied(other);
        } finally {
            TenantContext.runPlatform(() -> roles.drop(other));
            TenantContext.runPlatform(() -> jdbc.sql("DROP SCHEMA IF EXISTS " + other.schema() + " CASCADE").update());
        }
    }

    private void assertDenied(Tenant tenant) {
        denied(tenant, "SELECT", () -> jdbc.sql("SELECT count(*) FROM platform.system_error").query(Long.class).single());
        denied(tenant, "INSERT", () -> jdbc.sql("""
                INSERT INTO platform.system_error (method, path, exception, message) VALUES ('GET', '/sinov', 'x.Sinov', 'sinov')""")
                .update());
        denied(tenant, "UPDATE", () -> jdbc.sql("UPDATE platform.system_error SET occurrences = occurrences + 1 WHERE id = -1").update());
    }

    private static void denied(Tenant tenant, String what, Supplier<?> sql) {
        assertThatThrownBy(() -> TenantContext.callAs(tenant, sql))
                .as("kompaniya roli platforma xato jurnalida %s qila olmaydi (%s)", what, tenant.schema())
                .isInstanceOf(RuntimeException.class)
                .hasStackTraceContaining("permission denied");
    }
}
