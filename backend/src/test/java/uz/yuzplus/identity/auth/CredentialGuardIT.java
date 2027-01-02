package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.shared.tenant.TenantContext;

/** Kirish himoyasi: joriy parol urinishlari, oʻz parolini tiklash, kirish maʼlumotlarini boshqarish huquqi, cheklov kalitlari. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CredentialGuardIT {

    private static final String PASSWORD = "Himoya-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Test
    void resetPasswordRejectsSelf() throws Exception {
        String dir = uniq("cg-r");
        long id = employee(dir, "DIRECTOR", null);
        String before = hash(id);
        mvc.perform(json(post("/api/employees/" + id + "/reset-password"), login(dir), "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("employee.cannotResetOwnPassword"));
        assertThat(hash(id)).isEqualTo(before);
    }

    @Test
    void currentPasswordAttemptsAreLimited() throws Exception {
        String l = uniq("cg-p");
        employee(l, "OPERATOR", branch());
        Cookie s = login(l);
        int last = 0;
        for (int i = 0; i < 11; i++) {
            last = mvc.perform(json(post("/api/auth/password"), s,
                    "{\"currentPassword\":\"Notogri-parol-1\",\"newPassword\":\"Yangi-parol-2026x\"}")).andReturn().getResponse().getStatus();
        }
        assertThat(last).isEqualTo(429);
        mvc.perform(json(post("/api/auth/password"), s, "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isTooManyRequests());

        String p = uniq("cg-q");
        employee(p, "OPERATOR", branch());
        Cookie s2 = login(p);
        for (int i = 0; i < 11; i++) {
            last = mvc.perform(json(put("/api/profile/pin"), s2, "{\"currentPassword\":\"Notogri-parol-1\",\"pin\":\"4825\"}"))
                    .andReturn().getResponse().getStatus();
        }
        assertThat(last).isEqualTo(429);
        mvc.perform(json(put("/api/profile/pin"), s2, "{\"currentPassword\":\"" + PASSWORD + "\",\"pin\":\"4825\"}"))
                .andExpect(status().isTooManyRequests());
        assertThat(jdbc.sql("SELECT pin_hash IS NULL FROM employee WHERE login = :l").param("l", p).query(Boolean.class).single()).isTrue();
    }

    @Test
    void currentPasswordCounterSurvivesLoginChange() throws Exception {
        String l = uniq("cg-c");
        employee(l, "OPERATOR", branch());
        Cookie s = login(l);
        String wrongBody = "{\"currentPassword\":\"Notogri-parol-1\",\"newPassword\":\"Yangi-parol-2026x\"}";
        for (int i = 0; i < 4; i++) {
            mvc.perform(json(post("/api/auth/password"), s, wrongBody)).andExpect(status().isBadRequest());
        }
        // loginni parolsiz almashtirish hisoblagichni nolga tushirmaydi
        mvc.perform(json(put("/api/profile"), s, """
                        {"login":"%s","lastName":"Sinov","firstName":"Yangi"}""".formatted(uniq("cg-c2"))))
                .andExpect(status().is2xxSuccessful());
        mvc.perform(json(post("/api/auth/password"), s, wrongBody)).andExpect(status().isTooManyRequests());
        mvc.perform(json(post("/api/auth/password"), s, "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void staffEditorNeedsAllTargetPermissions() throws Exception {
        long b = branch();
        String code = "CG_" + UniqueCodes.hex(6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "CG " + code).query(Long.class).single();
        for (String k : new String[] {"staff.view", "staff.edit"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
        }
        String hrA = uniq("cg-ha");
        employee(hrA, code, b);
        long hrB = employee(uniq("cg-hb"), code, b);
        long op = employee(uniq("cg-op"), "OPERATOR", b);
        Cookie s = login(hrA);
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
        s = login(hrA);
        mvc.perform(json(post("/api/employees/" + op + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isOk());
        mvc.perform(json(post("/api/employees/" + hrB + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void throttleKeysCannotBeForged() throws Exception {
        String victim = uniq("cg-v");
        employee(victim, "OPERATOR", branch());
        long id = jdbc.sql("SELECT id FROM employee WHERE login = :l").param("l", victim).query(Long.class).single();
        for (String forged : new String[] {"current-password:" + victim, "current-password:employee:" + id}) {
            for (int i = 0; i < 12; i++) {
                mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                                .content("{\"login\":\"" + forged + "\",\"password\":\"Notogri-parol-1\"}"))
                        .andExpect(status().isUnauthorized());
            }
        }
        Cookie v = login(victim);
        mvc.perform(json(post("/api/auth/password"), v, "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().is2xxSuccessful());
        // notoʻgʻri formatdagi login uchun cheklov yozuvi yaratilmaydi
        assertThat(jdbc.sql("SELECT count(*) FROM login_throttle WHERE login IN (:a, :b)")
                .param("a", "current-password:" + victim).param("b", "current-password:employee:" + id)
                .query(Long.class).single()).isZero();
    }

    @Test
    void roleChangeAndCreateFollowCredentialRules() throws Exception {
        long b = branch();
        String code = "CR_" + UniqueCodes.hex(6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "CR " + code).query(Long.class).single();
        for (String k : new String[] {"staff.view", "staff.edit"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
        }
        String hrA = uniq("cr-ha");
        employee(hrA, code, b);
        String create = """
                {"login":"%s","lastName":"Karimov","firstName":"Jasur","roleCode":"%s","branchId":%d,"temporaryPassword":"Abcdefgh23"}""";
        // pul amallari boʻlgan rol — beruvchida ular yoʻq
        mvc.perform(json(post("/api/employees"), login(hrA), create.formatted(uniq("cr."), "OPERATOR", b)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("employee.roleExceedsOwn"));
        jdbc.sql("""
                INSERT INTO role_permission (role_id, permission_key)
                SELECT :r, rp.permission_key FROM role_permission rp JOIN role x ON x.id = rp.role_id WHERE x.code = 'OPERATOR'
                ON CONFLICT DO NOTHING""").param("r", roleId).update();
        Cookie s = login(hrA);
        mvc.perform(json(post("/api/employees"), s, create.formatted(uniq("cr."), "ACCOUNTANT", b)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("employee.roleExceedsOwn"));

        String accLogin = uniq("cr-acc");
        long acc = employee(accLogin, "ACCOUNTANT", b);
        String accHash = hash(acc);
        String upd = """
                {"login":"%s","lastName":"Sinov","firstName":"Yangi","roleCode":"%s","branchId":%d}""";
        mvc.perform(json(put("/api/employees/" + acc), s, upd.formatted(accLogin, "OPERATOR", b)))
                .andExpect(status().isForbidden());
        mvc.perform(json(post("/api/employees/" + acc + "/reset-password"), s, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isForbidden());
        assertThat(hash(acc)).isEqualTo(accHash);
        assertThat(roleOf(acc)).isEqualTo("ACCOUNTANT");

        // teng huquqli xodim rolini tushirib boʻlmaydi
        String hrBLogin = uniq("cr-hb");
        long hrB = employee(hrBLogin, code, b);
        mvc.perform(json(put("/api/employees/" + hrB), s, upd.formatted(hrBLogin, "OPERATOR", b)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("employee.credentialsDirectorOnly"));
        assertThat(roleOf(hrB)).isEqualTo(code);

        // oddiy xodim — mumkin
        mvc.perform(json(post("/api/employees"), s, create.formatted(uniq("cr."), "OPERATOR", b)))
                .andExpect(status().isCreated());

        // Direktor — istalgan rolni
        String dir = uniq("cr-d");
        employee(dir, "DIRECTOR", null);
        mvc.perform(json(put("/api/employees/" + acc), login(dir), upd.formatted(accLogin, "OPERATOR", b)))
                .andExpect(status().isOk());
        assertThat(roleOf(acc)).isEqualTo("OPERATOR");
    }

    @Test
    void telegramLinkEndsWithCredentialChanges() throws Exception {
        String dir = uniq("tg-d");
        employee(dir, "DIRECTOR", null);
        Cookie d = login(dir);
        long b = branch();
        String opLogin = uniq("tg-o");
        long op = employee(opLogin, "OPERATOR", b);

        linkTelegram(op);
        mvc.perform(json(post("/api/employees/" + op + "/reset-password"), d, "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isOk());
        assertThat(telegramLinks(op)).isZero();

        linkTelegram(op);
        mvc.perform(post("/api/employees/" + op + "/end-sessions").with(csrf()).cookie(d)).andExpect(status().isOk());
        assertThat(telegramLinks(op)).isZero();

        String selfLogin = uniq("tg-s");
        long self = employee(selfLogin, "OPERATOR", b);
        Cookie s = login(selfLogin);
        linkTelegram(self);
        mvc.perform(json(post("/api/auth/password"), s, "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().is2xxSuccessful());
        assertThat(telegramLinks(self)).isZero();
    }

    @Test
    void telegramLinkEndsWhenBlocked() throws Exception {
        String dir = uniq("tg-bd");
        employee(dir, "DIRECTOR", null);
        Cookie d = login(dir);
        long op = employee(uniq("tg-bo"), "OPERATOR", branch());

        long chat = linkTelegram(op);
        assertThat(telegramRoutes(chat)).isOne();
        mvc.perform(json(post("/api/employees/" + op + "/block"), d, "{\"reason\":\"Sinov\"}"))
                .andExpect(status().isOk());
        assertThat(telegramLinks(op)).isZero();
        assertThat(telegramRoutes(chat)).isZero();
        mvc.perform(post("/api/employees/" + op + "/unblock").with(csrf()).cookie(d)).andExpect(status().isOk());
        assertThat(telegramLinks(op)).isZero();
    }

    private long linkTelegram(long employeeId) {
        long chat = UniqueCodes.nextLong(7_000_000_000L, 7_000_000_000L + 1_000_000_000L);
        jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id, username) VALUES (:e, :c, 'sinov')")
                .param("e", employeeId).param("c", chat).update();
        jdbc.sql("INSERT INTO telegram_link_code (code, employee_id, expires_at) VALUES (:c, :e, now() + interval '15 minutes')")
                .param("c", UUID.randomUUID().toString().replace("-", "").substring(0, 24)).param("e", employeeId).update();
        return chat;
    }

    private long telegramRoutes(long chat) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.telegram_route WHERE chat_id = :c")
                .param("c", chat).query(Long.class).single());
    }

    private long telegramLinks(long employeeId) {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM employee_telegram WHERE employee_id = :e)
                     + (SELECT count(*) FROM telegram_link_code WHERE employee_id = :e)""")
                .param("e", employeeId).query(Long.class).single();
    }

    private String roleOf(long id) {
        return jdbc.sql("SELECT r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :id")
                .param("id", id).query(String.class).single();
    }

    // ===== yordamchi =====

    private long employee(String login, String role, Long branch) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Sinov ' || :l, id, :b, :h, false FROM role WHERE code = :r RETURNING id""")
                .param("l", login).param("b", branch).param("h", encoder.encode(PASSWORD)).param("r", role)
                .query(Long.class).single();
    }

    private String hash(long id) {
        return jdbc.sql("SELECT password_hash FROM employee WHERE id = :id").param("id", id).query(String.class).single();
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Cookie login(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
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

    private static String uniq(String prefix) {
        return prefix + UniqueCodes.hex(6);
    }
}
