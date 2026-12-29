package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * Haqiqiy HTTP yoʻli: kirishsiz (permitAll) soʻrovda filtr {@code Tenant.DEFAULT} qoʻyadi — shunda ham xato jurnali uni
 * «kirishsiz» deb chegaralaydi: bir xil takror — bitta yozuv, turli yoʻllar — oynada chegaradan koʻp emas, monitoring 🔴 bermaydi.
 * Kirgan foydalanuvchi xatosi — cheklovsiz.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfig.class, AnonymousErrorLimitIT.BoomController.class})
class AnonymousErrorLimitIT {

    static final String PREFIX = "/api/platform/sinov-xato-jurnal/";

    /** Faqat shu test kontekstida: kirishsiz ochiq yoʻlda 5xx. */
    @RestController
    static class BoomController {
        @GetMapping(PREFIX + "{x}")
        @PreAuthorize("permitAll()")
        String boom(@PathVariable("x") String x) {
            throw new IllegalStateException("sinov " + x);
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    SystemErrors errors;

    @Autowired
    Tenants tenants;

    @BeforeEach
    @AfterEach
    void clean() {
        errors.resetContextlessLimit();
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("DELETE FROM system_error WHERE path LIKE :p").param("p", PREFIX + "%").update());
    }

    private long rows(String sqlWhere) {
        return TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM system_error WHERE path LIKE :p AND " + sqlWhere)
                .param("p", PREFIX + "%")
                .query(Long.class)
                .single());
    }

    /** a, b, …, z, ba, bb … — marshrut literaliga oʻxshash (andozada {id} ga aylanmaydi), har biri boshqa yoʻl. */
    private static String word(int i) {
        StringBuilder sb = new StringBuilder();
        do {
            sb.insert(0, (char) ('a' + i % 26));
            i /= 26;
        } while (i > 0);
        return "p" + sb;
    }

    @Test
    void anonymousRepeatIsMergedIntoOneRow() throws Exception {
        for (int i = 0; i < 50; i++) {
            mvc.perform(get(PREFIX + (1000 + i))).andExpect(status().isInternalServerError());
        }
        assertThat(rows("path = '" + PREFIX + "{id}'")).as("bir xil (metod, andoza, istisno) — bitta yozuv").isEqualTo(1);
        assertThat(rows("anonymous")).isEqualTo(1);
    }

    @Test
    void anonymousDistinctPathsAreCappedAndNotRed() throws Exception {
        long before = HealthAlertsIT.bare(alerts(Long.MAX_VALUE)::recentErrors).total();
        HealthAlerts alerts = alerts(before + 1);
        for (int i = 0; i < 50; i++) {
            mvc.perform(get(PREFIX + word(i))).andExpect(status().isInternalServerError());
        }
        assertThat(rows("true")).as("oynada chegaradan koʻp emas").isEqualTo(ContextlessErrorLimit.DEFAULT_MAX);
        assertThat(rows("anonymous")).isEqualTo(ContextlessErrorLimit.DEFAULT_MAX);
        List<String> out = HealthAlertsIT.bare(alerts::check);
        assertThat(out).as("kirishsiz xatolar 🔴 chaqirmaydi").noneMatch(t -> t.startsWith("🔴"));
    }

    @Test
    void authenticatedRepeatIsNotLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(get(PREFIX + "7").with(user("sinov"))).andExpect(status().isInternalServerError());
        }
        assertThat(rows("NOT anonymous")).as("kirgan foydalanuvchi xatosi cheklanmaydi").isEqualTo(5);
    }

    private HealthAlerts alerts(long threshold) {
        return new HealthAlerts(jdbc, errors, tenants, true, 10, threshold, 100, 0, 85);
    }
}
