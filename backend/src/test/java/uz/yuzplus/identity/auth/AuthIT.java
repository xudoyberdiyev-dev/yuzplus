package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import uz.yuzplus.TestcontainersConfig;

/** Kirish, sessiya (Spring Session JDBC), CSRF, bloklangan xodim, birinchi kirishda parol almashtirish. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class AuthIT {

    private static final String PASSWORD = "Boshlangich-123";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private String newEmployee(String status, boolean mustChange) {
        String login = "u" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, status, must_change_password)
                SELECT :login, 'Sinov Xodim', id, :hash, :status, :must FROM role WHERE code = 'OPERATOR'""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("status", status)
                .param("must", mustChange)
                .update();
        return login;
    }

    private static String json(String login, String password) {
        return "{\"login\":\"" + login + "\",\"password\":\"" + password + "\"}";
    }

    /** Spring Session cookie'ni Set-Cookie sarlavhasi orqali yozadi. */
    private static Cookie sessionCookie(MvcResult result) {
        for (String header : result.getResponse().getHeaders("Set-Cookie")) {
            if (header.startsWith("YUZPLUS_SESSION=")) {
                String value = header.substring("YUZPLUS_SESSION=".length(), header.indexOf(';'));
                return new Cookie("YUZPLUS_SESSION", value);
            }
        }
        throw new AssertionError("YUZPLUS_SESSION cookie yo'q");
    }

    private Cookie login(String login) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(login, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return sessionCookie(result);
    }

    @Test
    void loginCreatesSessionAndMeWorks() throws Exception {
        String login = newEmployee("ACTIVE", false);
        MvcResult result = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(login.toUpperCase(), PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.login").value(login))
                .andExpect(jsonPath("$.role.code").value("OPERATOR"))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andReturn();

        String setCookie = String.join("\n", result.getResponse().getHeaders("Set-Cookie"));
        assertThat(setCookie).contains("YUZPLUS_SESSION=").contains("HttpOnly").containsIgnoringCase("SameSite=Lax");

        mvc.perform(get("/api/auth/me").cookie(sessionCookie(result)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Sinov Xodim"));

        Integer sessions = jdbc.sql("SELECT count(*) FROM platform.spring_session")
                .query(Integer.class)
                .single();
        assertThat(sessions).isPositive();

        Long lastLogin = jdbc.sql("SELECT count(*) FROM employee WHERE login = :l AND last_login_at IS NOT NULL")
                .param("l", login)
                .query(Long.class)
                .single();
        assertThat(lastLogin).isEqualTo(1L);

        Long audited = jdbc.sql("""
                SELECT count(*) FROM audit_log a JOIN employee e ON a.employee_id = e.id
                WHERE e.login = :l AND a.action = 'auth.login' AND a.entity_type = 'employee'""")
                .param("l", login)
                .query(Long.class)
                .single();
        assertThat(audited).isEqualTo(1L);
    }

    @Test
    void unauthenticatedRequestGets401Problem() throws Exception {
        mvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("auth.unauthorized"))
                .andExpect(jsonPath("$.detail").isNotEmpty());
    }

    @Test
    void wrongPasswordIsCountedAndRejected() throws Exception {
        String login = newEmployee("ACTIVE", false);
        mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(login, "noto'g'ri-parol")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("auth.badCredentialsLeft"));
        Integer failed = jdbc.sql("SELECT failed_login_count FROM employee WHERE login = :l")
                .param("l", login)
                .query(Integer.class)
                .single();
        assertThat(failed).isEqualTo(1);
        Long audited = jdbc.sql("""
                SELECT count(*) FROM audit_log a JOIN employee e ON a.employee_id = e.id
                WHERE e.login = :l AND a.action = 'auth.loginFailed'""")
                .param("l", login)
                .query(Long.class)
                .single();
        assertThat(audited).isEqualTo(1L);

        mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json("mavjud-emas", PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("auth.badCredentialsLeft"));
    }

    @Test
    void fiveWrongAttemptsLockLoginEvenForCorrectPassword() throws Exception {
        String login = newEmployee("ACTIVE", false);
        for (int left = 4; left >= 1; left--) {
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, "xato-parol-1")))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("auth.badCredentialsLeft"))
                    .andExpect(jsonPath("$.detail").value("Login yoki parol notoʻgʻri. Qolgan urinishlar: " + left + "."));
        }
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, "xato-parol-1")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("auth.locked"))
                .andExpect(jsonPath("$.detail").value("Juda koʻp notoʻgʻri urinish. 15 daqiqadan keyin qayta urining yoki administratorga murojaat qiling."));
        // To'g'ri parol bilan ham yopiq
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, PASSWORD)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("auth.locked"));
        // Muddati o'tgach — kirish mumkin, hisoblagich tozalanadi
        jdbc.sql("UPDATE platform.login_throttle SET locked_until = now() - interval '1 minute' WHERE login = :l")
                .param("l", uz.yuzplus.identity.security.ThrottleKeys.of("employee-login", login)).update();
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, PASSWORD)))
                .andExpect(status().isOk());
        Long rows = jdbc.sql("SELECT count(*) FROM platform.login_throttle WHERE login = :l")
                .param("l", uz.yuzplus.identity.security.ThrottleKeys.of("employee-login", login)).query(Long.class).single();
        assertThat(rows).isZero();
    }

    @Test
    void parallelLoginAttemptsCounted() throws Exception {
        String login = newEmployee("ACTIVE", false);
        int n = 20;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                                    .content(json(login, "xato-parol-2")))
                            .andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            int unauthorized = 0;
            for (var f : futures) {
                int st = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(st).isIn(401, 429);
                if (st == 401) {
                    unauthorized++;
                }
            }
            assertThat(unauthorized).isLessThan(5);
        } finally {
            pool.shutdownNow();
        }
        Long checked = jdbc.sql("""
                SELECT count(*) FROM audit_log a JOIN employee e ON a.employee_id = e.id
                WHERE e.login = :l AND a.action = 'auth.loginFailed'""")
                .param("l", login)
                .query(Long.class)
                .single();
        assertThat(checked).isEqualTo(5L);
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, PASSWORD)))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void unknownLoginIsThrottledTheSameWay() throws Exception {
        String login = "yoq-login-" + System.nanoTime();
        for (int i = 0; i < 4; i++) {
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, PASSWORD)))
                    .andExpect(jsonPath("$.code").value("auth.badCredentialsLeft"));
        }
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json(login, PASSWORD)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("auth.locked"));
    }

    @Test
    void blockedEmployeeCannotLogin() throws Exception {
        String login = newEmployee("BLOCKED", false);
        mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(login, PASSWORD)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("auth.blocked"));
    }

    @Test
    void loginWithoutCsrfIsRejected() throws Exception {
        String login = newEmployee("ACTIVE", false);
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(json(login, PASSWORD)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("auth.csrf"));
    }

    @Test
    void csrfEndpointIssuesCookie() throws Exception {
        // MockMvc'da spring-security-test CSRF repozitoriysini o'zining test repozitoriysi bilan o'raydi,
        // shuning uchun bu yerda faqat token berilishi tekshiriladi (cookie nomi — e2e testda).
        mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headerName").isNotEmpty())
                .andExpect(jsonPath("$.token").isNotEmpty());
    }

    @Test
    void validationErrorsAreFieldMapped() throws Exception {
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json("", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation.failed"))
                .andExpect(jsonPath("$.errors.login").isNotEmpty())
                .andExpect(jsonPath("$.errors.password").isNotEmpty());
    }

    @Test
    void firstLoginRequiresPasswordChange() throws Exception {
        String login = newEmployee("ACTIVE", true);
        Cookie session = login(login);

        // Parol almashtirilmaguncha boshqa API yopiq.
        mvc.perform(get("/api/boshqa").cookie(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("auth.passwordChangeRequired"));

        mvc.perform(post("/api/auth/password")
                        .with(csrf())
                        .cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"xato\",\"newPassword\":\"Yangi-parol-2026\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("auth.currentPasswordWrong"));

        mvc.perform(post("/api/auth/password")
                        .with(csrf())
                        .cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"qisqa\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").isNotEmpty());

        // Prototip talablari: kamida bitta raqam va bitta harf
        for (String weak : new String[] {"faqatharflardan", "1234567890"}) {
            mvc.perform(post("/api/auth/password")
                            .with(csrf())
                            .cookie(session)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + weak + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.newPassword").value("Parolda kamida bitta harf va bitta raqam boʻlishi kerak. Ularni qoʻshing."));
        }

        MvcResult changed = mvc.perform(post("/api/auth/password")
                        .with(csrf())
                        .cookie(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026\"}"))
                .andExpect(status().isNoContent())
                .andReturn();
        // parol almashgach seans identifikatori yangilanadi: eskisi ishlamaydi
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isUnauthorized());
        session = sessionCookie(changed);

        mvc.perform(get("/api/auth/me").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false));

        // Endi boshqa API ochiq (mavjud bo'lmagan yo'l — 404, 403 emas).
        mvc.perform(get("/api/boshqa").cookie(session))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("error.notFound"));
    }

    @Test
    void passwordChangeEndsOtherSessions() throws Exception {
        String login = newEmployee("ACTIVE", false);
        Cookie first = login(login);
        Cookie second = login(login);
        Cookie renewed = sessionCookie(mvc.perform(post("/api/auth/password").with(csrf()).cookie(first).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2027\"}"))
                .andExpect(status().isNoContent())
                .andReturn());
        mvc.perform(get("/api/auth/me").cookie(renewed)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(first)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(second)).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutEndsSession() throws Exception {
        String login = newEmployee("ACTIVE", false);
        Cookie session = login(login);
        mvc.perform(post("/api/auth/logout").with(csrf()).cookie(session)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isUnauthorized());
    }
}
