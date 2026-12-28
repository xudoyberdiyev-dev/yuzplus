package uz.yuzplus.shared.error;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import uz.yuzplus.TestcontainersConfig;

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
class HealthAlertsRolesIT extends HealthAlertsIT {}
