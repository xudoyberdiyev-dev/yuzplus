package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

/**
 * XH-3 / XH-5: kirish himoyasi — IP boʻyicha cheklov (koʻp loginga parol terish), oson parol rad etiladi, yangi qurilmadan
 * kirish ishlaydi (xabar fon oqimida), sessiya cookie va xavfsizlik sarlavhalari.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class LoginProtectionIT {

    private static final String PASSWORD = "Boshlangich-123";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Long branchId;

    private long branch() {
        if (branchId == null) {
            jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
            branchId = jdbc.sql("""
                    INSERT INTO branch (company_id, code, name, legal_name, tin)
                    SELECT id, 'KHM', 'Kirish himoyasi', 'MChJ', '309999002' FROM company ON CONFLICT DO NOTHING RETURNING id""")
                    .query(Long.class)
                    .optional()
                    .orElseGet(() -> jdbc.sql("SELECT id FROM branch WHERE code = 'KHM'").query(Long.class).single());
        }
        return branchId;
    }

    private String newEmployee(String role) {
        String login = "k" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, status, must_change_password, branch_id)
                SELECT :login, 'Kirish Sinov', r.id, :hash, 'ACTIVE', false, :b
                FROM role r WHERE r.code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("b", branch())
                .update();
        return login;
    }

    private static MockHttpServletRequestBuilder loginRequest(String login, String password, String ip, String userAgent) {
        return post("/api/auth/login")
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                })
                .header("User-Agent", userAgent)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + password + "\"}");
    }

    private static Cookie session(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("YUZPLUS_SESSION cookie yoʻq");
    }

    @Test
    void sprayingFromOneAddressLocksThatAddressOnly() throws Exception {
        String ip = "203.0.113.77";
        String good = newEmployee("OPERATOR");
        // 10 xil (mavjud boʻlmagan) login × 3 urinish = 30 — login boʻyicha cheklovga (5) yetmaydi, IP boʻyicha yetadi
        String prefix = "yoq" + UUID.randomUUID().toString().substring(0, 6);
        for (int i = 0; i < 30; i++) {
            mvc.perform(loginRequest(prefix + (i % 10), "Notogri-parol-1", ip, "Sinov/1.0"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(loginRequest(good, PASSWORD, ip, "Sinov/1.0"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("auth.ipLocked"));
        // boshqa manzildan shu xodim kira oladi
        mvc.perform(loginRequest(good, PASSWORD, "198.51.100.77", "Sinov/1.0")).andExpect(status().isOk());
    }

    @Test
    void commonPasswordIsRejected() throws Exception {
        String login = newEmployee("OPERATOR");
        Cookie s = session(mvc.perform(loginRequest(login, PASSWORD, "127.0.0.1", "Sinov/1.0")).andExpect(status().isOk()).andReturn());
        mvc.perform(post("/api/auth/password")
                        .with(csrf())
                        .cookie(s)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Password123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation.password.common"));
    }

    @Test
    void directorLoginFromNewDeviceWorks() throws Exception {
        String login = newEmployee("DIRECTOR");
        mvc.perform(loginRequest(login, PASSWORD, "127.0.0.1", "Mozilla/5.0 Chrome/131.0 Safari/537.36")).andExpect(status().isOk());
        mvc.perform(loginRequest(login, PASSWORD, "127.0.0.1", "Mozilla/5.0 Chrome/132.0 Safari/537.36")).andExpect(status().isOk());
        mvc.perform(loginRequest(login, PASSWORD, "127.0.0.1", "Mozilla/5.0 Firefox/120.0")).andExpect(status().isOk());
    }

    @Test
    void sessionCookieAndSecurityHeaders() throws Exception {
        String login = newEmployee("OPERATOR");
        MvcResult r = mvc.perform(loginRequest(login, PASSWORD, "127.0.0.1", "Sinov/1.0"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
                .andReturn();
        String cookie = r.getResponse().getHeaders("Set-Cookie").stream()
                .filter(h -> h.startsWith("YUZPLUS_SESSION="))
                .findFirst()
                .orElseThrow();
        assertThat(cookie).contains("HttpOnly").contains("Secure").contains("SameSite=Lax");
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
    }
}
