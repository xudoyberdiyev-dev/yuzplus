package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.List;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.TestRoles;
import uz.yuzplus.TestcontainersConfig;

/**
 * TZ5-1: {@code GET /api/shell} har bir tizim roli uchun oltita alohida endpoint bilan aynan bir xil maʼlumot qaytaradi; ruxsat yoʻq qism
 * (xabarlar) null; kirmagan foydalanuvchiga 401.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ShellIT {

    private static final String PASSWORD = "Boshlangich-123";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Long branchId;

    /** Sinov filiali (bir marta yaratiladi). */
    private long branch() {
        if (branchId == null) {
            jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
            branchId = jdbc.sql("""
                    INSERT INTO branch (company_id, code, name, legal_name, tin)
                    SELECT id, 'QBQ', 'Qobiq sinov', 'MChJ', '309999001' FROM company ON CONFLICT DO NOTHING RETURNING id""")
                    .query(Long.class)
                    .optional()
                    .orElseGet(() -> jdbc.sql("SELECT id FROM branch WHERE code = 'QBQ'").query(Long.class).single());
        }
        return branchId;
    }

    private String newEmployee(String role) {
        String login = "s" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, status, must_change_password, branch_id)
                SELECT :login, 'Qobiq Sinov', r.id, :hash, 'ACTIVE', false, :b
                FROM role r WHERE r.code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("b", branch())
                .update();
        return login;
    }

    private Cookie login(String login) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String header : result.getResponse().getHeaders("Set-Cookie")) {
            if (header.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", header.substring("YUZPLUS_SESSION=".length(), header.indexOf(';')));
            }
        }
        throw new AssertionError("YUZPLUS_SESSION cookie yo'q");
    }

    private record Res(int status, JsonNode body) {}

    private Res call(Cookie session, String url) throws Exception {
        MvcResult r = mvc.perform(get(url).cookie(session)).andReturn();
        String text = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), text.isBlank() ? null : JSON.readTree(text));
    }

    private void assertShellMatches(String role) throws Exception {
        Cookie s = login(newEmployee(role));
        Res shell = call(s, "/api/shell");
        assertThat(shell.status()).as(role).isEqualTo(200);
        JsonNode b = shell.body();
        assertThat(b.get("me")).as(role + " me").isEqualTo(call(s, "/api/auth/me").body());
        assertThat(b.get("profile")).as(role + " profile").isEqualTo(call(s, "/api/profile").body());
        assertThat(b.get("branches")).as(role + " branches").isEqualTo(call(s, "/api/branches").body());
        assertThat(b.get("badges")).as(role + " badges").isEqualTo(call(s, "/api/nav/badges").body());
        assertThat(b.get("notifications")).as(role + " notifications").isEqualTo(call(s, "/api/notifications").body());
        Res unread = call(s, "/api/messages/unread");
        if (unread.status() == 200) {
            assertThat(b.get("unread")).as(role + " unread").isEqualTo(unread.body());
        } else {
            assertThat(unread.status()).as(role + " unread status").isEqualTo(403);
            assertThat(b.get("unread") == null || b.get("unread").isNull()).as(role + " unread null").isTrue();
        }
        // Filial parametri bilan nishonlar ham bir xil
        long branch = branch();
        assertThat(call(s, "/api/shell?branchId=" + branch).body().get("badges")).as(role + " badges(branch)")
                .isEqualTo(call(s, "/api/nav/badges?branchId=" + branch).body());
    }

    @Test
    void shellEqualsSeparateEndpointsForEverySystemRole() throws Exception {
        List<String> roles = jdbc.sql("SELECT code FROM role WHERE system ORDER BY code").query(String.class).list();
        assertThat(roles).isNotEmpty();
        for (String role : roles) {
            assertShellMatches(role);
        }
    }

    @Test
    void roleWithoutMessagesGetsNullUnread() throws Exception {
        String role = TestRoles.copy(jdbc, "T_SHELL_NO_MSG", "OPERATOR");
        jdbc.sql("DELETE FROM role_permission WHERE permission_key = 'messages.use' AND role_id = (SELECT id FROM role WHERE code = :c)")
                .param("c", role)
                .update();
        Cookie s = login(newEmployee(role));
        assertThat(call(s, "/api/messages/unread").status()).isEqualTo(403);
        assertShellMatches(role);
    }

    @Test
    void anonymousGets401() throws Exception {
        mvc.perform(get("/api/shell")).andExpect(status().isUnauthorized());
    }
}
