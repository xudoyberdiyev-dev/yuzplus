package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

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

    /** Kompaniyaga bogʻlanmagan xatolar jurnali (platform.system_error) kompaniya baza roli bilan oʻqilmaydi. */
    @Test
    void companyRoleCannotReadPlatformErrors() {
        assertThatThrownBy(() -> TenantContext.callAs(Tenant.DEFAULT,
                () -> jdbc.sql("SELECT count(*) FROM platform.system_error").query(Long.class).single()))
                .as("kompaniya roli platforma xato jurnalini koʻrmaydi").isInstanceOf(RuntimeException.class);
    }
}
