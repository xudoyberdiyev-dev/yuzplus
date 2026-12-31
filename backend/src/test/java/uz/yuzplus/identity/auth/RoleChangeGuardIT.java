package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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

/** Kirish himoyasi: rol berish va almashtirish huquqi, kirish maʼlumotlari bilan birga bekor qilinadigan bogʻlanishlar. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class RoleChangeGuardIT {

    private static final String PASSWORD = "Himoya-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Test
    void roleChangeAndCreateFollowCredentialRules() throws Exception {
        long b = branch();
        String code = "CR_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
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

    /** XV-2: rol berish va rol matritsasi bir xil imtiyozli kalitlar roʻyxatiga tayanadi (tasdiqlash amali — beruvchida boʻlishi shart). */
    @Test
    void approveKeyRoleNeedsGrantorKey() throws Exception {
        long b = branch();
        String hr = "AK_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long hrRole = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", hr).param("n", "AK " + hr).query(Long.class).single();
        String target = hr + "_T";
        long targetRole = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", target).param("n", "AK " + target).query(Long.class).single();
        for (String k : new String[] {"staff.view", "staff.edit", "orders.view"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", hrRole).param("k", k).update();
        }
        for (String k : new String[] {"orders.view", "orders.check"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", targetRole).param("k", k).update();
        }
        String hrLogin = uniq("ak-h");
        employee(hrLogin, hr, b);
        String create = """
                {"login":"%s","lastName":"Karimov","firstName":"Jasur","roleCode":"%s","branchId":%d,"temporaryPassword":"Abcdefgh23"}""";
        mvc.perform(json(post("/api/employees"), login(hrLogin), create.formatted(uniq("ak."), target, b)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("employee.roleExceedsOwn"));
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'orders.check')").param("r", hrRole).update();
        mvc.perform(json(post("/api/employees"), login(hrLogin), create.formatted(uniq("ak."), target, b)))
                .andExpect(status().isCreated());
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

    private void linkTelegram(long employeeId) {
        long chat = 7_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000_000L);
        jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id, username) VALUES (:e, :c, 'sinov')")
                .param("e", employeeId).param("c", chat).update();
        jdbc.sql("INSERT INTO telegram_link_code (code, employee_id, expires_at) VALUES (:c, :e, now() + interval '15 minutes')")
                .param("c", UUID.randomUUID().toString().replace("-", "").substring(0, 24)).param("e", employeeId).update();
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
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(500_000_000L + rnd.nextLong(99_999_999L)))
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
        return prefix + UUID.randomUUID().toString().substring(0, 6);
    }
}
