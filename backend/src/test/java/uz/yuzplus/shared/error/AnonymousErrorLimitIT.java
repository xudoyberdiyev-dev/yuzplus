package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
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
import org.springframework.test.web.servlet.MvcResult;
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

        /** Super admin kirishini taqlid qiladi: sessiyaga platforma hisobi va seans kaliti (PlatformAdmins kabi). */
        @GetMapping(PREFIX + "kirish/platforma")
        @PreAuthorize("permitAll()")
        String platformLogin(HttpServletRequest request) {
            HttpSession s = request.getSession(true);
            s.setAttribute("YUZPLUS_PLATFORM_ADMIN", 1L);
            s.setAttribute("YUZPLUS_PLATFORM_SESSION_KEY", "sinov-kalit");
            return "ok";
        }

        /** Kompaniyaga kirgan sessiyani taqlid qiladi: sessiyada kompaniya id si (kirishda yoziladigan atribut). */
        @GetMapping(PREFIX + "kirish/kompaniya")
        @PreAuthorize("permitAll()")
        String companyLogin(HttpServletRequest request) {
            request.getSession(true).setAttribute(uz.yuzplus.shared.tenant.TenantFilter.SESSION_ATTR, Tenant.DEFAULT.companyId());
            return "ok";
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

    @Autowired
    org.springframework.security.crypto.password.PasswordEncoder encoder;

    @BeforeEach
    @AfterEach
    void clean() {
        errors.resetContextlessLimit();
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("DELETE FROM system_error WHERE path LIKE :p OR path = :o")
                .param("p", PREFIX + "%")
                .param("o", ContextlessErrorLimit.OVERFLOW_KEY)
                .update());
        TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.system_error WHERE path LIKE :p OR path = :o")
                .param("p", PREFIX + "%")
                .param("o", ContextlessErrorLimit.OVERFLOW_KEY)
                .update());
    }

    private long occurrences(String sqlWhere) {
        return TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT coalesce(sum(occurrences), 0) FROM platform.system_error WHERE (path LIKE :p OR path = :o) AND " + sqlWhere)
                .param("p", PREFIX + "%")
                .param("o", ContextlessErrorLimit.OVERFLOW_KEY)
                .query(Long.class)
                .single());
    }

    /** Kompaniyasiz soʻrov yozuvlari — platforma jurnalida (P29). */
    private long rows(String sqlWhere) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.system_error WHERE (path LIKE :p OR path = :o) AND " + sqlWhere)
                .param("p", PREFIX + "%")
                .param("o", ContextlessErrorLimit.OVERFLOW_KEY)
                .query(Long.class)
                .single());
    }

    /** 1-kompaniya jurnalidagi shu sinov yozuvlari — kompaniyasiz soʻrovda har doim 0 boʻlishi kerak. */
    private long companyOneRows() {
        return TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM system_error WHERE path LIKE :p OR path = :o")
                .param("p", PREFIX + "%")
                .param("o", ContextlessErrorLimit.OVERFLOW_KEY)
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
        assertThat(occurrences("anonymous")).as("har bir urinish sanaladi").isEqualTo(50);
    }

    /**
     * Masalan, kirish yoʻli hamma uchun 5xx bersa: 150 ta urinish bitta (yoki oyna almashsa — ikkita) qatorga birlashadi, lekin
     * urinishlar soni 150 — monitoring 🟠 beradi, 🔴 yoʻq.
     */
    @Test
    void anonymousRepeatsAreCountedForOrangeAlert() throws Exception {
        HealthAlerts.ErrorCount before = HealthAlertsIT.bare(alerts(Long.MAX_VALUE, Long.MAX_VALUE)::recentErrors);
        HealthAlerts alerts = alerts(before.total() + 1, before.anonymous() + 100);
        for (int i = 0; i < 150; i++) {
            mvc.perform(get(PREFIX + (5000 + i))).andExpect(status().isInternalServerError());
        }
        assertThat(rows("true")).as("takrorlar yangi qator emas").isBetween(1L, 2L);
        assertThat(occurrences("anonymous")).isEqualTo(150);
        List<String> out = HealthAlertsIT.bare(alerts::check);
        assertThat(out).noneMatch(t -> t.startsWith("🔴"));
        assertThat(out).singleElement().asString().startsWith("🟠").contains("kirishsiz").contains("platforma jurnalida");
        assertThat(companyOneRows()).as("kirishsiz xato 1-kompaniya jurnaliga tushmaydi").isZero();
    }

    /** Super admin (platforma sessiyasi, Spring Authentication emas) xatosi — kirgan foydalanuvchi xatosi: anonim emas, cheklanmaydi. */
    @Test
    void platformAdminErrorIsNotAnonymous() throws Exception {
        MvcResult login = mvc.perform(get(PREFIX + "kirish/platforma")).andExpect(status().isOk()).andReturn();
        Cookie session = sessionCookie(login);
        for (int i = 0; i < 3; i++) {
            mvc.perform(get(PREFIX + "8").cookie(session)).andExpect(status().isInternalServerError());
        }
        assertThat(rows("NOT anonymous")).as("super admin xatosi — kontekstli, har biri alohida").isEqualTo(3);
        assertThat(rows("anonymous")).isZero();
        assertThat(companyOneRows()).as("super admin xatosi 1-kompaniya jurnaliga tushmaydi").isZero();
    }

    /** Musbat holat: haqiqiy kompaniya sessiyasi (sessiyada kompaniya bor) — xato oʻsha kompaniya jurnalida, platformada emas. */
    @Test
    void companySessionErrorGoesToCompanyJournal() throws Exception {
        MvcResult login = mvc.perform(get(PREFIX + "kirish/kompaniya")).andExpect(status().isOk()).andReturn();
        Cookie session = sessionCookie(login);
        for (int i = 0; i < 3; i++) {
            mvc.perform(get(PREFIX + "9").cookie(session).with(user("sinov"))).andExpect(status().isInternalServerError());
        }
        assertThat(companyOneRows()).as("kompaniya sessiyasi xatosi — kompaniya jurnalida").isEqualTo(3);
        assertThat(rows("true")).as("platforma jurnaliga tushmaydi").isZero();
    }

    /** Musbat holat: mobil (haydovchi) token — kompaniyani token oʻzi belgilaydi, xato kompaniya jurnalida, platformada emas. */
    @Test
    void mobileTokenErrorGoesToCompanyJournal() throws Exception {
        String loginName = "xj" + uz.yuzplus.UniqueCodes.hex(8);
        String password = "Boshlangich-123";
        try {
            TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, status, must_change_password)
                    SELECT :login, 'Sinov Haydovchi', id, :hash, 'ACTIVE', false FROM role WHERE code = 'DRIVER'""")
                    .param("login", loginName)
                    .param("hash", encoder.encode(password))
                    .update());
            String json = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/mobile/auth/login")
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                            .content("{\"login\":\"" + loginName + "\",\"password\":\"" + password + "\",\"device\":\"Sinov telefon\"}"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            String token = com.jayway.jsonpath.JsonPath.read(json, "$.token");
            for (int i = 0; i < 2; i++) {
                mvc.perform(get(PREFIX + "10").header("Authorization", "Bearer " + token)).andExpect(status().isInternalServerError());
            }
            assertThat(companyOneRows()).as("mobil token xatosi — kompaniya jurnalida").isEqualTo(2);
            assertThat(rows("true")).as("platforma jurnaliga tushmaydi").isZero();
        } finally {
            deleteTestEmployee(loginName);
        }
    }

    /** Sinov xodimi va uning izlari (mobil token, qurilma, platforma yoʻnaltirishi, hisob) — FK tartibida oʻchiriladi; audit qoladi. */
    private void deleteTestEmployee(String loginName) {
        List<Long[]> emp = TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT id, account_id FROM employee WHERE login = :l")
                .param("l", loginName)
                .query((rs, n) -> new Long[] {rs.getLong(1), rs.getObject(2) == null ? null : rs.getLong(2)})
                .list());
        for (Long[] e : emp) {
            List<String> hashes = TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql(
                            "SELECT token_hash FROM mobile_device_token WHERE employee_id = :e").param("e", e[0]).query(String.class).list());
            TenantContext.runAs(Tenant.DEFAULT, () -> {
                jdbc.sql("DELETE FROM mobile_device_token WHERE employee_id = :e").param("e", e[0]).update();
                jdbc.sql("DELETE FROM device_token WHERE employee_id = :e").param("e", e[0]).update();
                jdbc.sql("DELETE FROM employee WHERE id = :e").param("e", e[0]).update();
            });
            TenantContext.runPlatform(() -> {
                for (String h : hashes) {
                    jdbc.sql("DELETE FROM platform.device_route WHERE token_hash = :h").param("h", h).update();
                }
                if (e[1] != null) {
                    jdbc.sql("DELETE FROM platform.membership WHERE account_id = :a").param("a", e[1]).update();
                    jdbc.sql("DELETE FROM platform.account WHERE id = :a").param("a", e[1]).update();
                }
            });
        }
    }

    private static Cookie sessionCookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya cookie yoʻq");
    }

    @Test
    void anonymousDistinctPathsAreCappedAndNotRed() throws Exception {
        long before = HealthAlertsIT.bare(alerts(Long.MAX_VALUE, 100)::recentErrors).total();
        HealthAlerts alerts = alerts(before + 1, 100);
        for (int i = 0; i < 50; i++) {
            mvc.perform(get(PREFIX + word(i))).andExpect(status().isInternalServerError());
        }
        // oyna almashib qolsa ham: har oynada koʻpi bilan chegara + 1 (yigʻma) qator; urinishlar yoʻqolmaydi
        assertThat(rows("true")).as("oynada chegaradan koʻp emas").isBetween((long) ContextlessErrorLimit.DEFAULT_MAX + 1, 50L);
        assertThat(rows("path = '*'")).as("chegaradan ortiqlar — yigʻma yozuvda").isBetween(1L, 2L);
        assertThat(rows("NOT anonymous")).isZero();
        assertThat(occurrences("anonymous")).as("har bir urinish sanaladi").isEqualTo(50);
        List<String> out = HealthAlertsIT.bare(alerts::check);
        assertThat(out).as("kirishsiz xatolar 🔴 chaqirmaydi").noneMatch(t -> t.startsWith("🔴"));
    }

    @Test
    void authenticatedRepeatIsNotLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(get(PREFIX + "7").with(user("sinov"))).andExpect(status().isInternalServerError());
        }
        assertThat(rows("NOT anonymous")).as("kirgan foydalanuvchi xatosi cheklanmaydi").isEqualTo(5);
        assertThat(companyOneRows()).as("sessiyada kompaniya yoʻq — 1-kompaniya jurnaliga emas").isZero();
    }

    private HealthAlerts alerts(long threshold, long anonymousThreshold) {
        return new HealthAlerts(jdbc, errors, tenants, true, 10, threshold, anonymousThreshold, 0, 85);
    }
}
