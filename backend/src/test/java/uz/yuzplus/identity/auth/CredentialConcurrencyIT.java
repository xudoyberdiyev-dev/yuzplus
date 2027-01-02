package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/**
 * Parol va xodim holati parallel oʻzgarishda: soʻrov xodim qatorini kutib turganida boshqa tranzaksiya yakunlanadi —
 * natija yangi holatga mos boʻlishi kerak.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CredentialConcurrencyIT {

    private static final String PASSWORD = "Boshlangich-123";
    private static final String NEXT = "Yangi-parol-2026";
    private static final String ADMIN_SET = "Vaqtincha-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void ownPasswordChangeKeepsParallelReset() throws Exception {
        String login = newEmployee("OPERATOR", false);
        Cookie session = webLogin(login);
        String reset = encoder.encode(ADMIN_SET);

        var response = whileWaiting(
                post("/api/auth/password").with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + NEXT + "\"}"),
                () -> resetPassword(login, reset));

        assertThat(hash(login)).isEqualTo(reset);
        assertThat(mustChange(login)).isTrue();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("auth.currentPasswordWrong");
    }

    @Test
    void mobileLoginSeesParallelReset() throws Exception {
        String login = newEmployee("DRIVER", false);
        String reset = encoder.encode(ADMIN_SET);

        var response = whileWaiting(mobileLogin(login), () -> resetPassword(login, reset));

        assertThat(tokens(login)).isZero();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("auth.badCredentials");
    }

    @Test
    void mobileLoginSeesParallelBlock() throws Exception {
        String login = newEmployee("DRIVER", false);

        var response = whileWaiting(mobileLogin(login), () -> block(login));

        assertThat(tokens(login)).isZero();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("auth.blocked");
    }

    @Test
    void mobileLoginSeesParallelRoleChange() throws Exception {
        String login = newEmployee("DRIVER", false);

        var response = whileWaiting(mobileLogin(login), () -> jdbc.sql("""
                UPDATE employee SET role_id = (SELECT id FROM role WHERE code = 'OPERATOR'), version = version + 1 WHERE login = :l""")
                .param("l", login).update());

        assertThat(tokens(login)).isZero();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("mobile.driverOnly");
    }

    @Test
    void mobilePasswordChangeSeesParallelBlock() throws Exception {
        String login = newEmployee("DRIVER", true);
        String before = hash(login);

        var response = whileWaiting(
                post("/api/mobile/auth/password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + NEXT
                                + "\",\"device\":\"Sinov telefon\"}"),
                () -> block(login));

        assertThat(tokens(login)).isZero();
        assertThat(hash(login)).isEqualTo(before);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("auth.blocked");
    }

    /** Parallel oʻzgarish boʻlmasa — token odatdagidek beriladi (oddiy qator yangilanishi xalaqit bermaydi). */
    @Test
    void mobileLoginPassesWhenCredentialsAreUnchanged() throws Exception {
        String login = newEmployee("DRIVER", false);

        var response = whileWaiting(mobileLogin(login),
                () -> jdbc.sql("UPDATE employee SET updated_at = now() WHERE login = :l").param("l", login).update());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(tokens(login)).isEqualTo(1);
    }

    /** {@code change} tranzaksiyasi ochiq turganda soʻrov yuboriladi; soʻrov shu tranzaksiyani kuta boshlagach — commit. */
    private MockHttpServletResponse whileWaiting(RequestBuilder request, Runnable change) throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MockHttpServletResponse> response = new TransactionTemplate(transactions).execute(st -> {
                change.run();
                var f = pool.submit(() -> mvc.perform(request).andReturn().getResponse());
                awaitBlockedByMe(f);
                return f;
            });
            return response.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private void awaitBlockedByMe(Future<?> request) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted AND pg_backend_pid() = ANY (pg_blocking_pids(pid)))")
                .query(Boolean.class).single()) {
            assertThat(request.isDone()).as("soʻrov xodim qatorini kutmay tugadi").isFalse();
            assertThat(System.nanoTime()).as("soʻrov xodim qatoriga yetib kelmadi").isLessThan(deadline);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private void resetPassword(String login, String hash) {
        jdbc.sql("UPDATE employee SET password_hash = :h, must_change_password = true, updated_at = now(), version = version + 1 WHERE login = :l")
                .param("h", hash).param("l", login).update();
    }

    private void block(String login) {
        jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'sinov', version = version + 1 WHERE login = :l")
                .param("l", login).update();
    }

    private static RequestBuilder mobileLogin(String login) {
        return post("/api/mobile/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\",\"device\":\"Sinov telefon\"}");
    }

    private Cookie webLogin(String login) throws Exception {
        var result = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(h -> h.startsWith("YUZPLUS_SESSION="))
                .map(h -> new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))))
                .findFirst().orElseThrow();
    }

    private String newEmployee(String role, boolean mustChange) {
        String login = "c" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, status, must_change_password)
                SELECT :login, 'Sinov Xodim', id, :hash, 'ACTIVE', :must FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("must", mustChange)
                .param("role", role)
                .update();
        return login;
    }

    private String hash(String login) {
        return jdbc.sql("SELECT password_hash FROM employee WHERE login = :l").param("l", login).query(String.class).single();
    }

    private boolean mustChange(String login) {
        return jdbc.sql("SELECT must_change_password FROM employee WHERE login = :l").param("l", login).query(Boolean.class).single();
    }

    private long tokens(String login) {
        return jdbc.sql("SELECT count(*) FROM mobile_device_token t JOIN employee e ON e.id = t.employee_id WHERE e.login = :l")
                .param("l", login).query(Long.class).single();
    }
}
