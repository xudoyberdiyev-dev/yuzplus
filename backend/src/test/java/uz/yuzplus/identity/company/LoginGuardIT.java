package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.identity.employee.Employees;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/** Kirish himoyasi: platforma Egasi logini, urinishlar cheklovi kalitlari, kirish maʼlumotlarini boshqarish huquqi, ilova kodi. */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-lg-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class LoginGuardIT {

    private static final String OWNER = "sa-lg-egasi";
    private static final String PASSWORD = "Himoya-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    CompanyProvisioner provisioner;

    @Autowired
    Tenants tenants;

    @Autowired
    Employees employees;

    @Test
    void ownerLoginIsReservedInOtherCompanies() throws Exception {
        CompanyProvisioner.Created b = provisioner.create("LG himoya", null, CompanyProvisioner.Industry.PHARMA, "LG Direktor", null);
        Tenant tb = new Tenant(b.companyId(), b.schema());
        try {
            long branch = TenantContext.callAs(tb, () -> branchIn());
            Cookie s = login(b.directorLogin(), b.temporaryPassword());
            mvc.perform(json(post("/api/auth/password"), s,
                    "{\"currentPassword\":\"" + b.temporaryPassword() + "\",\"newPassword\":\"" + PASSWORD + "\"}"))
                    .andExpect(status().is2xxSuccessful());
            s = login(b.directorLogin(), PASSWORD);
            String body = """
                    {"login":"%s","lastName":"Sinov","firstName":"Yangi","roleCode":"OPERATOR","branchId":%d,"temporaryPassword":"Abcdefgh23"}""";
            mvc.perform(json(post("/api/employees"), s, body.formatted(OWNER, branch)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("employee.loginUnavailable"));
            // bazada ham
            assertThatThrownBy(() -> TenantContext.callAs(tb, () -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                    SELECT :l, 'X', id, :b, 'h', false FROM role WHERE code = 'OPERATOR'""")
                    .param("l", OWNER).param("b", branch).update())).isInstanceOf(DuplicateKeyException.class);

            // mavjud xodim loginini Egasi loginiga oʻzgartirish
            String l = uniq("lg-b");
            MvcResult created = mvc.perform(json(post("/api/employees"), s, body.formatted(l, branch)))
                    .andExpect(status().isCreated()).andReturn();
            long id = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.id")).longValue();
            mvc.perform(json(put("/api/employees/" + id), s, """
                            {"login":"%s","lastName":"Sinov","firstName":"Yangi","roleCode":"OPERATOR","branchId":%d}""".formatted(OWNER, branch)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("employee.loginUnavailable"));
            // oʻz profilida ham
            mvc.perform(json(put("/api/profile"), s, """
                            {"login":"%s","lastName":"Direktor","firstName":"LG"}""".formatted(OWNER)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("employee.loginUnavailable"));
            assertThat(TenantContext.callPlatform(() -> jdbc.sql("""
                    SELECT count(*) FROM platform.membership m JOIN platform.account a ON a.id = m.account_id
                    WHERE a.login = :l AND m.company_id = :c""").param("l", OWNER).param("c", b.companyId()).query(Long.class).single())).isZero();
        } finally {
            TenantContext.runPlatform(() -> {
                jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", b.companyId()).update();
                jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", b.companyId()).update();
                jdbc.sql("DROP SCHEMA " + b.schema() + " CASCADE").update();
            });
            tenants.invalidate();
        }
    }

    @Test
    void ownerCredentialsAreNotResetInCompany() throws Exception {
        String dir = uniq("lg-d");
        employee(dir, "DIRECTOR", null);
        Cookie s = login(dir, PASSWORD);
        // 1-kompaniyada Egasi loginli yangi xodim — kompaniya ichidan yaratilmaydi
        mvc.perform(json(post("/api/employees"), s, """
                        {"login":"%s","lastName":"Sinov","firstName":"Yangi","roleCode":"OPERATOR","branchId":%d,
                         "temporaryPassword":"Abcdefgh23"}""".formatted(OWNER, branch())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("employee.loginUnavailable"));

        // Egasi 1-kompaniya xodimi, platformaga hali kirmagan
        long owner = employee(OWNER, "DIRECTOR", null);
        String before = jdbc.sql("SELECT password_hash FROM employee WHERE id = :id").param("id", owner).query(String.class).single();
        mvc.perform(json(post("/api/employees/" + owner + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("employee.platformAccount"));
        mvc.perform(post("/api/employees/" + owner + "/reset-pin").with(csrf()).cookie(s)).andExpect(status().isForbidden());
        mvc.perform(post("/api/employees/" + owner + "/end-sessions").with(csrf()).cookie(s)).andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT password_hash FROM employee WHERE id = :id").param("id", owner).query(String.class).single())
                .isEqualTo(before);

        // vaqtinchalik parol bilan (oʻzi oʻrnatmagan) — ilovani ulash berilmaydi
        jdbc.sql("UPDATE employee SET must_change_password = true WHERE id = :id").param("id", owner).update();
        mvc.perform(platformLogin(OWNER, PASSWORD, null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.secret").doesNotExist());
        jdbc.sql("UPDATE employee SET must_change_password = false WHERE id = :id").param("id", owner).update();
        mvc.perform(platformLogin(OWNER, PASSWORD, null)).andExpect(jsonPath("$.status").value("SETUP"));
    }

    @Test
    void throttleKeysCannotBeForged() throws Exception {
        String l = uniq("sa-lg-t");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", id).update();
        grantSetup(id);
        String secret = enroll(l);
        for (String forged : new String[] {"platform-admin:id:" + id, "platform-login:id:" + id}) {
            for (int i = 0; i < 12; i++) {
                mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + forged + "\",\"password\":\"Notogri-parol-1\"}"))
                        .andExpect(status().isUnauthorized());
            }
        }
        // boshqa manzildan koʻp notoʻgʻri urinish — Egasi oʻz manzilidan kiradi
        for (int i = 0; i < 12; i++) {
            mvc.perform(platformLogin(l, "Notogri-parol-1", "123456").with(r -> {
                r.setRemoteAddr("203.0.113.7");
                return r;
            }));
        }
        mvc.perform(platformLogin(l, PASSWORD, TotpCodes.next(secret)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK"));

        // joriy parol tekshiruvi kaliti
        String victim = uniq("lg-v");
        employee(victim, "OPERATOR", branch());
        for (int i = 0; i < 12; i++) {
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"login\":\"current-password:" + victim + "\",\"password\":\"Notogri-parol-1\"}"))
                    .andExpect(status().isUnauthorized());
        }
        Cookie v = login(victim, PASSWORD);
        mvc.perform(json(post("/api/auth/password"), v, "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().is2xxSuccessful());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.login_throttle WHERE login LIKE '%:%:%'").query(Long.class).single()).isZero();
    }

    @Test
    void setupDeniedAnswersLikeWrongPassword() throws Exception {
        String l = uniq("sa-lg-s");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SALES')").param("a", id).update();
        String right = mvc.perform(platformLogin(l, PASSWORD, "123456")).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        String wrong = mvc.perform(platformLogin(l, "Notogri-parol-1", "123456")).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(right, "$.code")).isEqualTo("platform.loginWrong").isEqualTo(JsonPath.read(wrong, "$.code"));
        assertThat((String) JsonPath.read(right, "$.detail")).isEqualTo(JsonPath.read(wrong, "$.detail"));
    }

    @Test
    void staffEditorNeedsAllTargetPermissions() throws Exception {
        long b = branch();
        String code = "LG_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "LG " + code).query(Long.class).single();
        for (String k : new String[] {"staff.view", "staff.edit"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
        }
        String hrA = uniq("lg-ha");
        employee(hrA, code, b);
        long hrB = employee(uniq("lg-hb"), code, b);
        long op = employee(uniq("lg-op"), "OPERATOR", b);
        Cookie s = login(hrA, PASSWORD);
        // teng huquqli — faqat Direktor; pul amallari boʻlgan rol (beruvchida yoʻq) — umuman boshqarib boʻlmaydi
        for (long t : new long[] {hrB, op}) {
            mvc.perform(json(post("/api/employees/" + t + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(t == hrB ? "employee.credentialsDirectorOnly" : "employee.manageForbidden"));
            mvc.perform(post("/api/employees/" + t + "/reset-pin").with(csrf()).cookie(s)).andExpect(status().isForbidden());
        }
        // nishon rolining barcha ruxsatlari beruvchida boʻlsa — mumkin
        jdbc.sql("""
                INSERT INTO role_permission (role_id, permission_key)
                SELECT :r, rp.permission_key FROM role_permission rp JOIN role x ON x.id = rp.role_id WHERE x.code = 'OPERATOR'
                ON CONFLICT DO NOTHING""").param("r", roleId).update();
        s = login(hrA, PASSWORD);
        mvc.perform(json(post("/api/employees/" + op + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isOk());
        mvc.perform(json(post("/api/employees/" + hrB + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void totpCodeIsSingleUse() throws Exception {
        String l = uniq("sa-lg-r");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", id).update();
        grantSetup(id);
        String secret = enroll(l);
        String c = TotpCodes.next(secret);
        mvc.perform(platformLogin(l, PASSWORD, c)).andExpect(jsonPath("$.status").value("OK"));
        mvc.perform(platformLogin(l, PASSWORD, c))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("platform.loginWrong"));
    }

    @Test
    void currentPasswordCounterSurvivesLoginChange() throws Exception {
        String l = uniq("lg-c");
        employee(l, "OPERATOR", branch());
        Cookie s = login(l, PASSWORD);
        String wrongBody = "{\"currentPassword\":\"Notogri-parol-1\",\"newPassword\":\"Yangi-parol-2026x\"}";
        for (int i = 0; i < 4; i++) {
            mvc.perform(json(post("/api/auth/password"), s, wrongBody)).andExpect(status().isBadRequest());
        }
        // loginni parolsiz almashtirish hisoblagichni nolga tushirmaydi
        mvc.perform(json(put("/api/profile"), s, """
                        {"login":"%s","lastName":"Sinov","firstName":"Yangi"}""".formatted(uniq("lg-c2"))))
                .andExpect(status().is2xxSuccessful());
        mvc.perform(json(post("/api/auth/password"), s, wrongBody)).andExpect(status().isTooManyRequests());
        mvc.perform(json(post("/api/auth/password"), s, "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void platformAccountCannotChangeOwnLoginInProfile() {
        String l = uniq("sa-lg-p");
        long emp = employee(l, "DIRECTOR", null);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", accountId(l)).update();
        assertThatThrownBy(() -> employees.updateSelf(emp, new Employees.SelfChange(uniq("lg-p2"), "Sinov", "Yangi", null, null, null, null, null)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("employee.platformAccount"));
        assertThat(jdbc.sql("SELECT login FROM employee WHERE id = :id").param("id", emp).query(String.class).single()).isEqualTo(l);
        // loginsiz oʻzgarishlar — ishlaydi
        employees.updateSelf(emp, new Employees.SelfChange(l, "Sinov", "Boshqa", null, null, null, null, null));
    }

    @Test
    void loginCheckReportsUnavailableLogins() throws Exception {
        String dir = uniq("lg-k");
        employee(dir, "DIRECTOR", null);
        Cookie s = login(dir, PASSWORD);
        String orphan = uniq("lg-o");
        jdbc.sql("INSERT INTO platform.account (login, password_hash, must_change_password) VALUES (:l, :h, false)")
                .param("l", orphan).param("h", encoder.encode(PASSWORD)).update();
        mvc.perform(get("/api/employees/login-check").param("login", orphan).cookie(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.takenBy").doesNotExist())
                .andExpect(jsonPath("$.alternatives[0]").value(orphan + "2"));
        mvc.perform(get("/api/employees/login-check").param("login", OWNER).cookie(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false));
        mvc.perform(get("/api/employees/login-check").param("login", uniq("lg-f")).cookie(s))
                .andExpect(jsonPath("$.available").value(true));
    }

    @Test
    void codeStageIsLimitedPerAccountAcrossAddresses() throws Exception {
        String l = uniq("sa-lg-m");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", id).update();
        grantSetup(id);
        String secret = enroll(l);
        for (int i = 0; i < PlatformAdmins.CODE_MAX_FAILURES; i++) {
            String ip = "203.0.113." + (40 + i / 8);
            mvc.perform(platformLogin(l, PASSWORD, wrongCode(secret)).with(r -> {
                r.setRemoteAddr(ip);
                return r;
            })).andExpect(status().isUnauthorized());
        }
        // yangi manzildan toʻgʻri kod ham rad etiladi
        mvc.perform(platformLogin(l, PASSWORD, TotpCodes.next(secret)).with(r -> {
            r.setRemoteAddr("198.51.100.9");
            return r;
        })).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.loginWrong"));
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND action = 'platform.loginCodeLocked'")
                .param("a", id).query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void sharedAccountCredentialsChangeOnlyBySelf() throws Exception {
        String x = uniq("lg-x");
        long xid = employee(x, "CASHIER", branch());
        long cid = linkOtherCompany(accountId(x));
        try {
            sharedAccountChecks(x, xid);
        } finally {
            unlink(cid);
        }
    }

    private void sharedAccountChecks(String x, long xid) throws Exception {
        String dir = uniq("lg-d");
        employee(dir, "DIRECTOR", null);
        Cookie s = login(dir, PASSWORD);
        mvc.perform(json(post("/api/employees/" + xid + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("employee.sharedAccount"));
        mvc.perform(post("/api/employees/" + xid + "/reset-pin").with(csrf()).cookie(s)).andExpect(status().isForbidden());
        // oʻzi — mumkin
        mvc.perform(json(post("/api/auth/password"), login(x, PASSWORD),
                        "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().is2xxSuccessful());
    }

    @Test
    void internalAddressDoesNotLockAccount() throws Exception {
        String l = uniq("sa-lg-i");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", id).update();
        grantSetup(id);
        String secret = enroll(l);
        for (int i = 0; i < 12; i++) {
            mvc.perform(platformLogin(l, "Notogri-parol-1", "123456")).andExpect(status().isUnauthorized());
        }
        mvc.perform(platformLogin(l, PASSWORD, TotpCodes.next(secret)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK"));
    }

    @Test
    void platformAccountSharedWithOtherCompanyCannotLogIn() throws Exception {
        String l = uniq("sa-lg-o");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", id).update();
        grantSetup(id);
        long cid = linkOtherCompany(id);
        try {
            mvc.perform(platformLogin(l, PASSWORD, null))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.secret").doesNotExist());
        } finally {
            unlink(cid);
        }
    }

    /** Eski (tekshiruvdan oldingi) bogʻlanish: hisob boshqa kompaniyada ham aʼzo. */
    private long linkOtherCompany(long accountId) {
        long cid = 900_000 + ThreadLocalRandom.current().nextInt(99_999);
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'LG eski', :s, 'SUSPENDED')")
                .param("i", cid).param("s", "c_" + cid).update();
        jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, 1)")
                .param("a", accountId).param("c", cid).update();
        return cid;
    }

    private void unlink(long cid) {
        jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", cid).update();
        jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", cid).update();
    }

    // ===== yordamchi =====

    private long employee(String login, String role, Long branch) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Sinov ' || :l, id, :b, :h, false FROM role WHERE code = :r RETURNING id""")
                .param("l", login).param("b", branch).param("h", encoder.encode(PASSWORD)).param("r", role)
                .query(Long.class).single();
    }

    private long accountId(String login) {
        return jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
    }

    private void grantSetup(long accountId) {
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                VALUES (:a, 'platform.staffTotpReset', jsonb_build_object('account', CAST(:a AS text)))""").param("a", accountId).update();
    }

    private String enroll(String login) throws Exception {
        MvcResult setup = mvc.perform(platformLogin(login, PASSWORD, null)).andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + TotpCodes.next(secret) + "\"}")).andExpect(status().isOk());
        return secret;
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        return branchIn();
    }

    /** Joriy kompaniya sxemasida yangi filial. */
    private long branchIn() {
        jdbc.sql("INSERT INTO company (name) SELECT 'LG' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ORDER BY id LIMIT 1 ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(500_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branchIn);
    }

    private Cookie login(String login, String password) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return cookie(r);
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie s, String body) {
        return b.with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder platformLogin(String login, String password, String code) {
        return post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + password + "\"" + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}");
    }

    /** Joriy va qoʻshni oynalardagi koddan farqli kod. */
    private static String wrongCode(String secret) {
        long step = Instant.now().getEpochSecond() / Totp.STEP_SECONDS;
        for (int i = 0; ; i++) {
            String c = String.format("%06d", i);
            if (!c.equals(Totp.code(secret, step - 1)) && !c.equals(Totp.code(secret, step)) && !c.equals(Totp.code(secret, step + 1))) {
                return c;
            }
        }
    }

    private static String uniq(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 6);
    }
}
