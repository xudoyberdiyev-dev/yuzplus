package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.identity.employee.Employees;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;
import uz.yuzplus.UniqueCodes;

/**
 * Kompaniya doirasi: push kompaniya kontekstida, xodim seanslari va mobil tokenlari faqat joriy kompaniya boʻyicha tugatiladi,
 * login → kompaniya faqat faol hisob uchun.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CompanyScopeIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final BlockingQueue<String> PUSHES = new LinkedBlockingQueue<>();
    private static final HttpServer EXPO = expo();

    @DynamicPropertySource
    static void expoUrl(DynamicPropertyRegistry r) {
        r.add("yuzplus.push.expo-url", () -> "http://127.0.0.1:" + EXPO.getAddress().getPort() + "/push");
    }

    @AfterAll
    static void stopExpo() {
        EXPO.stop(0);
    }

    private static HttpServer expo() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/push", ex -> {
                PUSHES.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] ok = "{\"data\":[{\"status\":\"ok\",\"id\":\"t\"}]}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, ok.length);
                ex.getResponseBody().write(ok);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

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

    @Autowired
    Notifications notifications;

    @Autowired
    PlatformDirectory directory;

    @Autowired
    Employees employees;

    @Test
    void pushGoesToTokensOfNotifyingCompany() throws Exception {
        Tenant b = company();
        try {
            // ikki kompaniyada bir xil id li xodim
            long id = employee(uniq("ps-a"), "OPERATOR", branch());
            long bBranch = TenantContext.callAs(b, this::branch);
            TenantContext.runAs(b, () -> jdbc.sql("""
                    INSERT INTO employee (id, login, full_name, role_id, branch_id, password_hash, must_change_password)
                    OVERRIDING SYSTEM VALUE SELECT :id, :l, 'B xodim', r.id, :b, 'x', false FROM role r WHERE r.code = 'OPERATOR'""")
                    .param("id", id).param("l", uniq("ps-b")).param("b", bBranch).update());
            String tokenA = "ExponentPushToken[A-" + UUID.randomUUID() + "]";
            String tokenB = "ExponentPushToken[B-" + UUID.randomUUID() + "]";
            deviceToken(id, tokenA);
            TenantContext.runAs(b, () -> deviceToken(id, tokenB));
            PUSHES.clear();

            TenantContext.runAs(b, () -> notifications.notifyEmployees(List.of(id),
                    notifications.message("CHAT", "chat.comment", "/chat", "push-b-" + UUID.randomUUID(), "B", "Sinov", "salom")));
            String sent = PUSHES.poll(10, TimeUnit.SECONDS);
            assertThat(sent).isNotNull().contains(tokenB).doesNotContain(tokenA);

            // 1-kompaniyada ham (qatʼiy rejim)
            notifications.notifyEmployees(List.of(id),
                    notifications.message("CHAT", "chat.comment", "/chat", "push-a-" + UUID.randomUUID(), "A", "Sinov", "salom"));
            sent = PUSHES.poll(10, TimeUnit.SECONDS);
            assertThat(sent).isNotNull().contains(tokenA).doesNotContain(tokenB);
        } finally {
            drop(b);
        }
    }

    @Test
    void endingSessionsInOneCompanyKeepsOtherCompany() throws Exception {
        Tenant b = company();
        try {
            String shared = uniq("ss-x");
            long employeeA = employee(shared, "OPERATOR", branch());
            long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", shared).query(Long.class).single();
            long bBranch = TenantContext.callAs(b, this::branch);
            long employeeB = sharedEmployee(b, shared, account, bBranch);
            String directorB = uniq("ss-d");
            TenantContext.runAs(b, () -> employee(directorB, "DIRECTOR", null));
            Cookie dir = login(directorB);
            mvc.perform(get("/api/auth/me").cookie(dir)).andExpect(jsonPath("$.company.id").value((int) b.companyId()));

            Cookie a = login(shared);
            Cookie bs = switchTo(login(shared), b);
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(jsonPath("$.company.id").value(1));
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(jsonPath("$.company.id").value((int) b.companyId()));
            String tokenA = mobileToken(employeeA);
            String tokenB = TenantContext.callAs(b, () -> mobileToken(employeeB));

            mvc.perform(post("/api/employees/" + employeeB + "/end-sessions").with(csrf()).cookie(dir))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ended").value(2));
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isOk());
            assertThat(revoked(tokenA)).isFalse();
            assertThat(TenantContext.callAs(b, () -> revoked(tokenB))).isTrue();

            // bloklash — ham faqat shu kompaniyada
            Cookie bs2 = switchTo(login(shared), b);
            mvc.perform(post("/api/employees/" + employeeB + "/block").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"reason\":\"sinov\"}")).andExpect(status().isOk());
            mvc.perform(get("/api/auth/me").cookie(bs2)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isOk());
            assertThat(revoked(tokenA)).isFalse();
        } finally {
            drop(b);
        }
    }

    @Test
    void loginRoutesOnlyActiveAccount() {
        Tenant b = company();
        try {
            String l = uniq("fl-b");
            TenantContext.runAs(b, () -> employee(l, "DIRECTOR", null));
            assertThat(directory.forLogin(l)).isEqualTo(b);
            jdbc.sql("UPDATE platform.account SET status = 'BLOCKED' WHERE login = :l").param("l", l).update();
            assertThat(directory.forLogin(l)).isEqualTo(Tenant.DEFAULT);
        } finally {
            drop(b);
        }
    }

    @Test
    void resetPasswordEndsSessionsAndTokensInAllCompanies() throws Exception {
        Tenant b = company();
        try {
            String shared = uniq("rp-x");
            long employeeA = employee(shared, "OPERATOR", branch());
            long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", shared).query(Long.class).single();
            long bBranch = TenantContext.callAs(b, this::branch);
            long employeeB = sharedEmployee(b, shared, account, bBranch);
            String directorB = uniq("rp-d");
            long dirB = TenantContext.callAs(b, () -> employee(directorB, "DIRECTOR", null));
            Cookie a = login(shared);
            Cookie bs = switchTo(login(shared), b);
            String tokenA = mobileToken(employeeA);
            String tokenB = TenantContext.callAs(b, () -> mobileToken(employeeB));

            // API orqali: umumiy hisob paroli boshqa kompaniya Direktori tomonidan tiklanmaydi
            mvc.perform(post("/api/employees/" + employeeB + "/reset-password").with(csrf()).cookie(login(directorB))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"temporaryPassword\":\"Vaqtincha-2026-x\"}"))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isOk());

            // parol tiklansa (servis, beruvchi cheklovisiz) — parol hisobda: hamma kompaniyadagi seanslar va tokenlar tugaydi
            TenantContext.runAs(b, () -> employees.resetPassword(new Actor(dirB, null, true), employeeB, "Vaqtincha-2026-x", null));
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
            assertThat(revoked(tokenA)).isTrue();
            assertThat(TenantContext.callAs(b, () -> revoked(tokenB))).isTrue();
        } finally {
            drop(b);
        }
    }

    @Test
    void blockedAccountCannotLoginOrUseMobileToken() throws Exception {
        String web = uniq("bl-w");
        employee(web, "OPERATOR", branch());
        String driver = uniq("bl-d");
        long driverId = employee(driver, "DRIVER", branch());
        String raw = UUID.randomUUID() + "-" + UUID.randomUUID();
        jdbc.sql("INSERT INTO mobile_device_token (employee_id, token_hash) VALUES (:e, :h)")
                .param("e", driverId).param("h", sha256(raw)).update();
        login(web);
        int before = mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + raw)).andReturn().getResponse().getStatus();
        assertThat(before).isNotEqualTo(401);

        jdbc.sql("UPDATE platform.account SET status = 'BLOCKED' WHERE login IN (:l)").param("l", List.of(web, driver)).update();
        try {
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"login\":\"" + web + "\",\"password\":\"" + PASSWORD + "\"}"))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + raw)).andExpect(status().isUnauthorized());
        } finally {
            jdbc.sql("UPDATE platform.account SET status = 'ACTIVE' WHERE login IN (:l)").param("l", List.of(web, driver)).update();
        }
    }

    @Test
    void endOthersKeepsSessionsOfOtherCompany() throws Exception {
        Tenant b = company();
        try {
            String shared = uniq("eo-x");
            employee(shared, "OPERATOR", branch());
            long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", shared).query(Long.class).single();
            long bBranch = TenantContext.callAs(b, this::branch);
            sharedEmployee(b, shared, account, bBranch);
            Cookie a1 = login(shared);
            Cookie a2 = login(shared);
            Cookie bs = switchTo(login(shared), b);
            // 1-kompaniyada «boshqalarini tugatish» — B dagi seans qoladi
            mvc.perform(post("/api/profile/sessions/end-others").with(csrf()).cookie(a1)).andExpect(status().is2xxSuccessful());
            mvc.perform(get("/api/auth/me").cookie(a1)).andExpect(status().isOk());
            mvc.perform(get("/api/auth/me").cookie(a2)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isOk());
        } finally {
            drop(b);
        }
    }

    @Test
    void sessionWithoutCompanyAttributeCountsAsCompanyOne() {
        String l = uniq("na-x");
        String p = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO platform.spring_session (primary_id, session_id, creation_time, last_access_time, max_inactive_interval,
                                                     expiry_time, principal_name)
                VALUES (:p, :s, 0, 0, 1800, 9999999999999, :l)""").param("p", p).param("s", UUID.randomUUID().toString()).param("l", l).update();
        try {
            assertThat(jdbc.sql("SELECT platform.company_sessions(:l, 2, NULL, false)").param("l", l).query(Integer.class).single())
                    .isZero();
            assertThat(jdbc.sql("SELECT platform.company_sessions(:l, 1, NULL, false)").param("l", l).query(Integer.class).single())
                    .isEqualTo(1);
        } finally {
            jdbc.sql("DELETE FROM platform.spring_session WHERE primary_id = :p").param("p", p).update();
        }
    }

    private static String sha256(String raw) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.getBytes(StandardCharsets.UTF_8)));
    }

    // ===== yordamchi =====

    /** Toʻxtatilgan kompaniyaga yoʻnaltirilgan mobil token — boshqa (1-) kompaniyada tekshirilmaydi, 401. */
    @Test
    void mobileTokenOfSuspendedCompanyFailsClosed() throws Exception {
        Tenant b = company();
        String raw = UUID.randomUUID() + "-" + UUID.randomUUID();
        String hash = sha256(raw);
        try {
            long driverId = employee(uniq("sp-d"), "DRIVER", branch());
            jdbc.sql("INSERT INTO mobile_device_token (employee_id, token_hash) VALUES (:e, :h)").param("e", driverId).param("h", hash).update();
            jdbc.sql("""
                    INSERT INTO platform.device_route (token_hash, company_id) VALUES (:h, :c)
                    ON CONFLICT (token_hash) DO UPDATE SET company_id = EXCLUDED.company_id""").param("h", hash).param("c", b.companyId()).update();
            assertThat(directory.forDeviceToken(hash)).isEqualTo(b);

            jdbc.sql("UPDATE platform.company SET status = 'SUSPENDED' WHERE id = :c").param("c", b.companyId()).update();
            tenants.invalidate();
            assertThat(directory.forDeviceToken(hash)).isEqualTo(Tenant.NONE);
            mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + raw)).andExpect(status().isUnauthorized());
            // yoʻnaltirishsiz eski token — avvalgidek 1-kompaniya
            assertThat(directory.forDeviceToken(sha256("yoq-" + raw))).isEqualTo(Tenant.DEFAULT);
        } finally {
            jdbc.sql("DELETE FROM mobile_device_token WHERE token_hash = :h").param("h", hash).update();
            drop(b);
        }
    }

    /** Mavjud hisob B kompaniyaga: avval aʼzolik (shu xodim id si bilan), keyin xodim yozuvi (V195 talabi). */
    private long sharedEmployee(Tenant b, String login, long account, long bBranch) {
        // haqiqiy tizimdagidek: parol xeshi hisobda bitta — hamma kompaniyadagi xodim yozuvida aynan shu
        String hash = TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a")
                .param("a", account).query(String.class).single());
        long id = TenantContext.callAs(b, () -> jdbc.sql("SELECT nextval(pg_get_serial_sequence('employee', 'id'))")
                .query(Long.class).single());
        jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, :e)")
                .param("a", account).param("c", b.companyId()).param("e", id).update();
        TenantContext.runAs(b, () -> jdbc.sql("""
                INSERT INTO employee (id, login, full_name, role_id, branch_id, password_hash, must_change_password, account_id)
                OVERRIDING SYSTEM VALUE SELECT :e, :l, 'B xodim', r.id, :b, :h, false, :a FROM role r WHERE r.code = 'OPERATOR'""")
                .param("e", id).param("l", login).param("b", bBranch).param("h", hash).param("a", account)
                .update());
        return id;
    }

    private Tenant company() {
        long id = UniqueCodes.nextInt(9_300_000, 9_300_000 + 99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'B doira', :s, 'ACTIVE')")
                .param("i", id).param("s", t.schema()).update();
        jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        TenantContext.runAs(t, () -> jdbc.sql("INSERT INTO company (name) VALUES ('B doira')").update());
        return t;
    }

    private void drop(Tenant t) {
        jdbc.sql("DELETE FROM platform.device_route WHERE company_id = :c").param("c", t.companyId()).update();
        jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", t.companyId()).update();
        jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", t.companyId()).update();
        jdbc.sql("DROP SCHEMA " + t.schema() + " CASCADE").update();
        tenants.invalidate();
    }

    private long employee(String login, String role, Long branch) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Sinov ' || :l, id, :b, :h, false FROM role WHERE code = :r RETURNING id""")
                .param("l", login).param("b", branch).param("h", encoder.encode(PASSWORD)).param("r", role)
                .query(Long.class).single();
    }

    /** Joriy kompaniya sxemasida yangi filial. */
    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ORDER BY id LIMIT 1 ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private void deviceToken(long employee, String token) {
        jdbc.sql("INSERT INTO device_token (employee_id, token, platform) VALUES (:e, :t, 'ANDROID')")
                .param("e", employee).param("t", token).update();
    }

    private String mobileToken(long employee) {
        String hash = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        jdbc.sql("INSERT INTO mobile_device_token (employee_id, token_hash) VALUES (:e, :h)").param("e", employee).param("h", hash).update();
        return hash;
    }

    private boolean revoked(String hash) {
        return jdbc.sql("SELECT revoked_at IS NOT NULL FROM mobile_device_token WHERE token_hash = :h").param("h", hash)
                .query(Boolean.class).single();
    }

    private Cookie login(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return cookie(r);
    }

    private Cookie switchTo(Cookie session, Tenant t) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/company").with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companyId\":" + t.companyId() + "}"))
                .andExpect(status().isOk())
                .andReturn();
        // joriy kompaniyaning oʻzi — seans oʻzgarmaydi (yangi cookie yoʻq)
        return r.getResponse().getHeaders("Set-Cookie").stream().anyMatch(h -> h.startsWith("YUZPLUS_SESSION=")) ? cookie(r) : session;
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private static String uniq(String prefix) {
        return prefix + UniqueCodes.hex(8);
    }
}
