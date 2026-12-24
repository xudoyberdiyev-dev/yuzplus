package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import uz.yuzplus.TestcontainersConfig;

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
}
