package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA0-3: {@code POST /api/auth/company} — kompaniyani almashtirish: yangi seans yangi kompaniyada (eski seans va eski kompaniya
 * maʼlumoti yoʻq), aʼzo boʻlmagan / bloklangan aʼzolik / toʻxtatilgan kompaniya / bloklangan xodim — rad (eski seans qoladi),
 * kirishsiz — 401, CSRF talabi, audit; shu brauzerdagi oldingi seans atributlari yangi kirishga oʻtmasligi; chiqish auditi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CompanySwitchIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String UA = "Firefox 133 · Linux";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Flyway flyway;

    @Autowired
    Tenants tenants;

    private final List<Tenant> created = new ArrayList<>();

    /** Ikkala kompaniyadagi bitta «100+ ID»: A (1-kompaniya) va B dagi xodim id lari. */
    private record Person(String login, long employeeA, long employeeB) {}

    @AfterEach
    void dropCompanies() {
        for (Tenant t : created) {
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", t.companyId()).update();
            jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", t.companyId()).update();
            jdbc.sql("DROP SCHEMA " + t.schema() + " CASCADE").update();
        }
        created.clear();
        tenants.invalidate();
    }

    @Test
    void switchMovesSessionToNewCompanyAndIsAudited() throws Exception {
        Tenant b = company("Ikkinchi B");
        Person p = member(b, "DIRECTOR");
        String branchA = branchInDefault();
        Cookie a = login(p.login());
        mvc.perform(get("/api/branches").cookie(a)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.name == '" + branchA + "')]").isNotEmpty());

        MvcResult r = switchTo(a, b.companyId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value((int) p.employeeB()))
                .andExpect(jsonPath("$.fullName").value("B Direktor"))
                .andExpect(jsonPath("$.company.id").value((int) b.companyId()))
                .andReturn();
        Cookie bs = sessionCookie(r);
        assertThat(bs.getValue()).isNotEqualTo(a.getValue());
        // eski seans yopilgan; yangi seansda A maʼlumoti yoʻq
        mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isOk())
                .andExpect(jsonPath("$.company.id").value((int) b.companyId()));
        mvc.perform(get("/api/branches").cookie(bs)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.name == '" + branchA + "')]").isEmpty());
        mvc.perform(get("/api/auth/companies").cookie(bs)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + b.companyId() + ")].current").value(true));

        // audit — yangi kompaniya jurnalida: qurilma; boshqa kompaniya identifikatori yozilmaydi (kompaniyalar devori)
        assertThat(TenantContext.callAs(b, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'auth.companySwitch' AND employee_id = :e
                  AND new_value ->> 'fromCompany' IS NULL AND new_value ->> 'device' = :ua""")
                .param("e", p.employeeB()).param("ua", UA).query(Long.class).single())).isEqualTo(1L);
        assertThat(TenantContext.callAs(b, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'auth.companySwitch' AND new_value ->> 'fromCompany' IS NOT NULL""")
                .query(Long.class).single())).isZero();
        // «Faol sessiyalar»: almashtirilgan seansda ham qurilma va IP
        mvc.perform(get("/api/profile/sessions").cookie(bs)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].current").value(true))
                .andExpect(jsonPath("$[0].device").value(UA))
                .andExpect(jsonPath("$[0].ip").isNotEmpty());

        // joriy kompaniyaning oʻzi — seans oʻzgarmaydi
        MvcResult same = switchTo(bs, b.companyId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.company.id").value((int) b.companyId())).andReturn();
        assertThat(same.getResponse().getHeaders("Set-Cookie").stream().noneMatch(h -> h.startsWith("YUZPLUS_SESSION="))).isTrue();
        mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isOk());

        // orqaga A ga — A jurnalida ham yozuv
        Cookie back = sessionCookie(switchTo(bs, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value((int) p.employeeA())).andReturn());
        mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(back)).andExpect(status().isOk()).andExpect(jsonPath("$.company.id").value(1));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'auth.companySwitch' AND employee_id = :e
                  AND new_value ->> 'fromCompany' IS NULL AND new_value ->> 'device' = :ua""")
                .param("e", p.employeeA()).param("ua", UA).query(Long.class).single()).isEqualTo(1L);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'auth.companySwitch' AND employee_id = :e
                  AND position(:b IN COALESCE(new_value::text, '')) > 0""")
                .param("e", p.employeeA()).param("b", String.valueOf(b.companyId())).query(Long.class).single()).isZero();
    }

    @Test
    void switchDeniedWithoutMembershipAndOldSessionStays() throws Exception {
        Tenant b = company("Begona B");
        Tenant c = company("Aʼzo C");
        Person p = member(c, "OPERATOR");
        Cookie a = login(p.login());

        // aʼzo emas (kompaniya bor) va umuman yoʻq kompaniya — bir xil javob (kompaniya borligi oshkor boʻlmaydi)
        switchTo(a, b.companyId()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.companyDenied"));
        switchTo(a, 987_654_321L).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.companyDenied"));

        // aʼzolik bloklangan
        jdbc.sql("UPDATE platform.membership SET status = 'BLOCKED' WHERE company_id = :c").param("c", c.companyId()).update();
        switchTo(a, c.companyId()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.companyDenied"));
        jdbc.sql("UPDATE platform.membership SET status = 'ACTIVE' WHERE company_id = :c").param("c", c.companyId()).update();

        // kompaniya toʻxtatilgan
        jdbc.sql("UPDATE platform.company SET status = 'SUSPENDED' WHERE id = :c").param("c", c.companyId()).update();
        tenants.invalidate();
        switchTo(a, c.companyId()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.companyDenied"));
        jdbc.sql("UPDATE platform.company SET status = 'ACTIVE' WHERE id = :c").param("c", c.companyId()).update();
        tenants.invalidate();

        // u kompaniyadagi xodim yozuvi bloklangan (V160: aʼzolik ham bloklanadi)
        TenantContext.runAs(c, () -> jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'sinov' WHERE id = :e")
                .param("e", p.employeeB()).update());
        switchTo(a, c.companyId()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.companyDenied"));

        // rad etilgan urinishlardan keyin eski seans ishlaydi, kompaniya oʻzgarmagan, C jurnalida almashtirish yoʻq
        mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isOk()).andExpect(jsonPath("$.company.id").value(1))
                .andExpect(jsonPath("$.id").value((int) p.employeeA()));
        assertThat(TenantContext.callAs(c, () -> jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'auth.companySwitch'")
                .query(Long.class).single())).isZero();
    }

    @Test
    void switchNeedsLoginAndCsrf() throws Exception {
        Tenant b = company("CSRF B");
        Person p = member(b, "DIRECTOR");
        String body = "{\"companyId\":" + b.companyId() + "}";
        // kirishsiz
        mvc.perform(post("/api/auth/company").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        Cookie a = login(p.login());
        // CSRF tokenisiz va notoʻgʻri token bilan — 403, seans oʻsha kompaniyada qoladi
        mvc.perform(post("/api/auth/company").cookie(a).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.csrf"));
        mvc.perform(post("/api/auth/company").with(csrf().useInvalidToken()).cookie(a).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("auth.csrf"));
        mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isOk()).andExpect(jsonPath("$.company.id").value(1));
        // notoʻgʻri soʻrov tanasi
        mvc.perform(post("/api/auth/company").with(csrf()).cookie(a).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isOk());
    }

    /** Shu brauzerdagi oldingi xodim seansining atributlari (qurilma va h.k.) keyingi xodim kirishiga oʻtmaydi. */
    @Test
    void loginOverExistingSessionStartsCleanSession() throws Exception {
        String x = employeeInDefault("OPERATOR");
        String y = employeeInDefault("OPERATOR");
        Cookie xs = login(x, "Brauzer X");
        // parol almashtirish seansga qurilma/IP atributini yozadi (va seans identifikatorini yangilaydi)
        MvcResult changed = mvc.perform(post("/api/auth/password").with(csrf()).cookie(xs).header("User-Agent", "Brauzer X")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Boshqa-Sinov-7391\"}"))
                .andExpect(status().isNoContent()).andReturn();
        Cookie xs2 = sessionCookieOr(changed, xs);

        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).cookie(xs2).header("User-Agent", "Brauzer Y")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"login\":\"" + y + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie ys = sessionCookie(r);
        assertThat(ys.getValue()).isNotEqualTo(xs2.getValue());
        mvc.perform(get("/api/auth/me").cookie(xs2)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(ys)).andExpect(status().isOk()).andExpect(jsonPath("$.login").value(y));
        mvc.perform(get("/api/profile/sessions").cookie(ys)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].device").value("Brauzer Y"));
    }

    @Test
    void logoutIsAuditedAndNeedsCsrf() throws Exception {
        String login = employeeInDefault("OPERATOR");
        long id = jdbc.sql("SELECT id FROM employee WHERE login = :l").param("l", login).query(Long.class).single();
        Cookie s = login(login);
        mvc.perform(post("/api/auth/logout").cookie(s)).andExpect(status().isForbidden());
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isOk());
        assertThat(logouts(id)).isZero();
        mvc.perform(post("/api/auth/logout").with(csrf()).cookie(s).header("User-Agent", UA)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isUnauthorized());
        assertThat(logouts(id)).isEqualTo(1L);
        // seanssiz chiqish — xato emas, yozuv yoʻq
        mvc.perform(post("/api/auth/logout").with(csrf())).andExpect(status().isNoContent());
        assertThat(logouts(id)).isEqualTo(1L);
    }

    /** Almashtirish auditi yozilmasa — 5xx, yangi seans qolmaydi (auditsiz almashtirish yoʻq), B jurnalida yozuv yoʻq. */
    @Test
    void switchAuditFailureLeavesNoSession() throws Exception {
        Tenant b = company("Auditsiz B");
        Person p = member(b, "DIRECTOR");
        Cookie a = login(p.login());
        failAuditIn(b, "auth.companySwitch");
        MvcResult r = switchTo(a, b.companyId()).andExpect(status().is5xxServerError()).andReturn();
        Cookie fresh = sessionCookieOr(r, null);
        if (fresh != null) {
            mvc.perform(get("/api/auth/me").cookie(fresh)).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isUnauthorized());
        assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'auth.companySwitch'")
                .query(Long.class).single())).isZero();
    }

    /** Chiqish auditi yozilmasa ham chiqish 2xx va seans yopiladi. */
    @Test
    void logoutAuditFailureStillLogsOut() throws Exception {
        Tenant b = company("Chiqish B");
        Person p = member(b, "OPERATOR");
        Cookie bs = sessionCookie(switchTo(login(p.login()), b.companyId()).andExpect(status().isOk()).andReturn());
        failAuditIn(b, "auth.logout");
        mvc.perform(post("/api/auth/logout").with(csrf()).cookie(bs).header("User-Agent", UA)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
        assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'auth.logout'")
                .query(Long.class).single())).isZero();
    }

    /** Faqat shu kompaniya sxemasida (test oxirida sxema oʻchiriladi): berilgan amal audit_log ga yozilmaydi. */
    private void failAuditIn(Tenant t, String action) {
        TenantContext.runAs(t, () -> jdbc.sql("""
                CREATE FUNCTION sinov_audit_xato() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.action = '%s' THEN
                        RAISE EXCEPTION 'sinov: audit yozilmadi';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER sinov_audit_xato BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION sinov_audit_xato()"""
                .formatted(action)).update());
    }

    private long logouts(long employeeId) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'auth.logout' AND employee_id = :e").param("e", employeeId)
                .query(Long.class).single();
    }

    private ResultActions switchTo(Cookie session, long companyId) throws Exception {
        return mvc.perform(post("/api/auth/company").with(csrf()).cookie(session).header("User-Agent", UA)
                .contentType(MediaType.APPLICATION_JSON).content("{\"companyId\":" + companyId + "}"));
    }

    private Tenant company(String name) {
        long id = 9_600_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, 'ACTIVE')")
                .param("i", id).param("n", name).param("s", t.schema()).update();
        jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        created.add(t);
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        return t;
    }

    private String employeeInDefault(String role) {
        String login = "csw" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'A Direktor', id, :h, false FROM role WHERE code = :r""")
                .param("l", login).param("h", encoder.encode(PASSWORD)).param("r", role).update();
        return login;
    }

    /** 1-kompaniyadagi xodim (V159 trigger → «100+ ID» hisobi) va xuddi shu hisob bilan {@code b} dagi xodim + aʼzolik. */
    private Person member(Tenant b, String roleInB) {
        String login = employeeInDefault("DIRECTOR");
        long employeeA = jdbc.sql("SELECT id FROM employee WHERE login = :l").param("l", login).query(Long.class).single();
        String hash = jdbc.sql("SELECT password_hash FROM employee WHERE id = :e").param("e", employeeA).query(String.class).single();
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
        long employeeB = TenantContext.callAs(b, () -> jdbc.sql("SELECT nextval(pg_get_serial_sequence('employee', 'id'))")
                .query(Long.class).single());
        jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, :e)")
                .param("a", account).param("c", b.companyId()).param("e", employeeB).update();
        TenantContext.runAs(b, () -> jdbc.sql("""
                INSERT INTO employee (id, login, full_name, role_id, password_hash, must_change_password, account_id)
                OVERRIDING SYSTEM VALUE SELECT :e, :l, 'B Direktor', id, :h, false, :a FROM role WHERE code = :r""")
                .param("e", employeeB).param("l", login).param("h", hash).param("a", account).param("r", roleInB).update());
        return new Person(login, employeeA, employeeB);
    }

    /** 1-kompaniyada noyob nomli filial. */
    private String branchInDefault() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Almash ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING name""")
                .param("c", code)
                .param("t", String.valueOf(500_000_000L + rnd.nextLong(99_999_999L)))
                .query(String.class)
                .optional()
                .orElseGet(this::branchInDefault);
    }

    private Cookie login(String login) throws Exception {
        return login(login, UA);
    }

    private Cookie login(String login, String userAgent) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).header("User-Agent", userAgent).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return sessionCookie(r);
    }

    private static Cookie sessionCookie(MvcResult r) {
        Cookie c = sessionCookieOr(r, null);
        if (c == null) {
            throw new AssertionError("sessiya yoʻq");
        }
        return c;
    }

    private static Cookie sessionCookieOr(MvcResult r, Cookie fallback) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        return fallback;
    }
}
