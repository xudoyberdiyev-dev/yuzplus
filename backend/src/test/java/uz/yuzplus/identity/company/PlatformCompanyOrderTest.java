package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** SA-KARKAS: kompaniyalar roʻyxatini saralash — tarif darajasi, holat tartibi, boʻsh qiymatlar doim oxirida. */
class PlatformCompanyOrderTest {

    private static final Map<String, Integer> RANK = Map.of("START", 1, "BUSINESS", 2, "CORPORATE", 3);

    private static PlatformController.CompanyRow row(long id, String tin, String status, String tariff, Instant lastActivity) {
        return new PlatformController.CompanyRow(id, "K" + id, tin, "PHARMA", status, Instant.parse("2026-01-01T00:00:00Z"), 1,
                lastActivity, tariff, null, null, null, null);
    }

    private static List<Long> ids(List<PlatformController.CompanyRow> rows, String sort, String dir) {
        return rows.stream().sorted(PlatformController.companyOrder(sort, dir, RANK)).map(PlatformController.CompanyRow::id).toList();
    }

    @Test
    void nullsLastInBothDirections() {
        Instant t1 = Instant.parse("2026-12-01T00:00:00Z");
        Instant t2 = Instant.parse("2026-12-02T00:00:00Z");
        List<PlatformController.CompanyRow> rows = List.of(
                row(1, null, "ACTIVE", "START", null),
                row(2, "300000002", "ACTIVE", "START", t2),
                row(3, "300000001", "ACTIVE", "START", t1),
                row(4, null, "ACTIVE", "START", null));
        assertThat(ids(rows, "tin", "asc")).containsExactly(3L, 2L, 1L, 4L);
        assertThat(ids(rows, "tin", "desc")).containsExactly(2L, 3L, 1L, 4L);
        assertThat(ids(rows, "lastActivity", "asc")).containsExactly(3L, 2L, 1L, 4L);
        assertThat(ids(rows, "lastActivity", "desc")).containsExactly(2L, 3L, 1L, 4L);
    }

    @Test
    void tariffByLevelNotAlphabet() {
        List<PlatformController.CompanyRow> rows = List.of(
                row(1, null, "ACTIVE", "CORPORATE", null),
                row(2, null, "ACTIVE", "START", null),
                row(3, null, "ACTIVE", "BUSINESS", null),
                row(4, null, "ACTIVE", "ZZZ", null));
        // alifbo boʻyicha BUSINESS < CORPORATE < START boʻlardi; daraja boʻyicha START < BUSINESS < CORPORATE, nomaʼlumi — oxirida
        assertThat(ids(rows, "tariff", "asc")).containsExactly(2L, 3L, 1L, 4L);
        assertThat(ids(rows, "tariff", "desc")).containsExactly(4L, 1L, 3L, 2L);
    }

    @Test
    void statusByLifecycleNotAlphabet() {
        List<PlatformController.CompanyRow> rows = List.of(
                row(1, null, "SUSPENDED", "START", null),
                row(2, null, "TRIAL", "START", null),
                row(3, null, "ACTIVE", "START", null),
                row(4, null, "TRIAL", "START", null));
        assertThat(ids(rows, "status", "asc")).containsExactly(3L, 2L, 4L, 1L);
        assertThat(ids(rows, "status", "desc")).containsExactly(1L, 2L, 4L, 3L);
    }
}
