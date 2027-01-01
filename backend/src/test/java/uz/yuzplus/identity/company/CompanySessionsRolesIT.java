package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.flywaydb.core.Flyway;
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
import uz.yuzplus.identity.employee.Employees;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.TenantRoles;
import uz.yuzplus.shared.tenant.Tenants;
import uz.yuzplus.UniqueCodes;

/**
 * Ikkinchi qavat yoqilgan holda (har ulanishda kompaniya baza roli) veb-seanslar: kirish, kompaniya almashtirish,
 * «Faol sessiyalar», parol almashtirish (ikki kompaniyali hisob) va login oʻzgarishi. Seanslar jadvaliga faqat platforma
 * darajasida murojaat qilinadi — hech bir soʻrov ruxsat xatosi (5xx) bilan yiqilmasligi shart.
 *
 * <p>Xususiyatlar {@link TenantIsolationRolesIT} bilan bir xil — Spring konteksti qayta ishlatiladi.
 */
@SpringBootTest(properties = {"yuzplus.tenant.db-roles=true", "yuzplus.tenant.require-isolation=true"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CompanySessionsRolesIT {

    private static final String PASSWORD = "Sinov-parol-2026";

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
    TenantRoles roles;

    @Autowired
    Employees employees;

    @Test
    void companyRoleCannotTouchSessionTables() {
        assertThat(roles.enabled()).isTrue();
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("""
                SELECT has_table_privilege(current_user, 'platform.spring_session', 'SELECT')
                    OR has_table_privilege(current_user, 'platform.spring_session_attributes', 'SELECT')
                    OR has_table_privilege(current_user, 'platform.login_throttle', 'SELECT')""")
                .query(Boolean.class).single())).isFalse();
    }

    @Test
    void loginSwitchAndActiveSessionsWorkWithRoles() throws Exception {
        Tenant b = company();
        try {
            String shared = uniq("rs-x");
            long employeeA = employee(shared, "OPERATOR", branch());
            long account = accountOf(shared);
            sharedEmployee(b, shared, account, TenantContext.callAs(b, this::branch));
            Cookie a1 = login(shared);
            Cookie a2 = login(shared);
            Cookie bs = switchTo(login(shared), b);
            mvc.perform(get("/api/auth/me").cookie(a1)).andExpect(jsonPath("$.company.id").value(1));
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(jsonPath("$.company.id").value((int) b.companyId()));

            // «Faol sessiyalar» — faqat shu kompaniyadagilar
            mvc.perform(get("/api/profile/sessions").cookie(a1)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
            mvc.perform(get("/api/profile/sessions").cookie(bs)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].current").value(true));

            // «Boshqalarini tugatish» — B dagi seans qoladi
            mvc.perform(post("/api/profile/sessions/end-others").with(csrf()).cookie(a1)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.ended").value(1));
            mvc.perform(get("/api/auth/me").cookie(a1)).andExpect(status().isOk());
            mvc.perform(get("/api/auth/me").cookie(a2)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isOk());

            // notoʻgʻri parol — kirish chegarasi hisoblanadi (platforma jadvali), toʻgʻri kirish uni tozalaydi
            long before = throttleRows();
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"login\":\"" + shared + "\",\"password\":\"notogri-parol\"}")).andExpect(status().isUnauthorized());
            assertThat(throttleRows()).isEqualTo(before + 1);
            login(shared);
            assertThat(throttleRows()).isEqualTo(before);
            assertThat(employeeA).isPositive();
        } finally {
            drop(b);
        }
    }

    /** Parol hisobda (hamma kompaniyada bitta): almashtirilganda boshqa kompaniyadagi seans va mobil token ham bekor. */
    @Test
    void passwordChangeEndsSessionsAndTokensInOtherCompany() throws Exception {
        Tenant b = company();
        try {
            String shared = uniq("pw-x");
            long employeeA = employee(shared, "OPERATOR", branch());
            long account = accountOf(shared);
            long employeeB = sharedEmployee(b, shared, account, TenantContext.callAs(b, this::branch));
            Cookie a1 = login(shared);
            Cookie a2 = login(shared);
            Cookie bs = switchTo(login(shared), b);
            String tokenA = TenantContext.callAs(Tenant.DEFAULT, () -> mobileToken(employeeA));
            String tokenB = TenantContext.callAs(b, () -> mobileToken(employeeB));

            Cookie a1renewed = cookie(mvc.perform(post("/api/auth/password").with(csrf()).cookie(a1).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026-x\"}"))
                    .andExpect(status().is2xxSuccessful())
                    .andReturn());
            mvc.perform(get("/api/auth/me").cookie(a1renewed)).andExpect(status().isOk());
            mvc.perform(get("/api/auth/me").cookie(a2)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> revoked(tokenA))).isTrue();
            assertThat(TenantContext.callAs(b, () -> revoked(tokenB))).isTrue();
            assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.spring_session WHERE principal_name = :l")
                    .param("l", shared).query(Long.class).single())).isEqualTo(1L);
        } finally {
            drop(b);
        }
    }

    /** Parolni oʻzi almashtirganda: ikkala kompaniyadagi push tokeni va Telegram bogʻlanishi ham bekor. */
    @Test
    void passwordChangeDisablesPushAndTelegramInAllCompanies() throws Exception {
        Tenant b = company();
        try {
            Shared s = shared(b, "pp-x");
            Cookie a1 = login(s.login());
            mvc.perform(post("/api/auth/password").with(csrf()).cookie(a1).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026-x\"}"))
                    .andExpect(status().is2xxSuccessful());
            assertAllEnded(s, b);
        } finally {
            drop(b);
        }
    }

    /** Admin (servis) parolni tiklaganda: ikkala kompaniyada push tokeni va Telegram bekor. */
    @Test
    void adminResetDisablesPushAndTelegramInAllCompanies() {
        Tenant b = company();
        try {
            Shared s = shared(b, "pa-x");
            long dirB = TenantContext.callAs(b, () -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                    SELECT :l, 'Direktor B', id, :h, false FROM role WHERE code = 'DIRECTOR' RETURNING id""")
                    .param("l", uniq("pa-d")).param("h", encoder.encode(PASSWORD)).query(Long.class).single());
            TenantContext.runAs(b, () -> employees.resetPassword(new Actor(dirB, null, true), s.employeeB(), "Vaqtincha-2026-x", null));
            assertAllEnded(s, b);
        } finally {
            drop(b);
        }
    }

    /** Platforma orqali tiklash (PlatformAccessController — imtiyozli blokda): ikkala kompaniyada bekor. */
    @Test
    void platformResetDisablesPushAndTelegramInAllCompanies() {
        Tenant b = company();
        try {
            Shared s = shared(b, "pr-x");
            int n = TenantContext.callPlatform(() -> jdbc.sql("SELECT platform.revoke_account_tokens(:a, 'REPLACED')")
                    .param("a", s.account()).query(Integer.class).single());
            assertThat(n).isEqualTo(2); // qaytariladigan son — faqat mobil kirish tokenlari (avvalgidek)
            assertAllEnded(s, b);
        } finally {
            drop(b);
        }
    }

    /** Kompaniya rolida chaqirilsa — faqat shu kompaniya: boshqa kompaniyadagi push tokeni va Telegram oʻzgarmaydi. */
    @Test
    void companyRoleRevokeKeepsOtherCompanyPushAndTelegram() {
        Tenant b = company();
        try {
            Shared s = shared(b, "pc-x");
            int n = TenantContext.callAs(b, () -> jdbc.sql("SELECT platform.revoke_account_tokens(:a, 'ADMIN')")
                    .param("a", s.account()).query(Integer.class).single());
            assertThat(n).isEqualTo(1);
            assertThat(TenantContext.callAs(b, () -> pushActive(s.pushB()))).isFalse();
            assertThat(TenantContext.callAs(b, () -> telegramLinks(s.employeeB()))).isZero();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> pushActive(s.pushA()))).isTrue();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> revoked(s.tokenA()))).isFalse();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> telegramLinks(s.employeeA()))).isEqualTo(2);
            assertThat(routes(s.chatA())).isEqualTo(1L);
        } finally {
            drop(b);
        }
    }

    private record Shared(String login, long account, long employeeA, long employeeB, String tokenA, String tokenB, String pushA,
            String pushB, long chatA, long chatB) {}

    /** Ikki kompaniyali hisob: har birida mobil kirish tokeni, push tokeni va Telegram bogʻlanishi (+ bogʻlash kodi). */
    private Shared shared(Tenant b, String prefix) {
        String login = uniq(prefix);
        long employeeA = employee(login, "OPERATOR", branch());
        long account = accountOf(login);
        long employeeB = sharedEmployee(b, login, account, TenantContext.callAs(b, this::branch));
        String tokenA = TenantContext.callAs(Tenant.DEFAULT, () -> mobileToken(employeeA));
        String tokenB = TenantContext.callAs(b, () -> mobileToken(employeeB));
        String pushA = TenantContext.callAs(Tenant.DEFAULT, () -> pushToken(employeeA));
        String pushB = TenantContext.callAs(b, () -> pushToken(employeeB));
        long chatA = TenantContext.callAs(Tenant.DEFAULT, () -> telegram(employeeA));
        long chatB = TenantContext.callAs(b, () -> telegram(employeeB));
        assertThat(routes(chatA) + routes(chatB)).isEqualTo(2L);
        return new Shared(login, account, employeeA, employeeB, tokenA, tokenB, pushA, pushB, chatA, chatB);
    }

    private void assertAllEnded(Shared s, Tenant b) {
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> revoked(s.tokenA()))).isTrue();
        assertThat(TenantContext.callAs(b, () -> revoked(s.tokenB()))).isTrue();
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> pushActive(s.pushA()))).isFalse();
        assertThat(TenantContext.callAs(b, () -> pushActive(s.pushB()))).isFalse();
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> telegramLinks(s.employeeA()))).isZero();
        assertThat(TenantContext.callAs(b, () -> telegramLinks(s.employeeB()))).isZero();
        assertThat(routes(s.chatA()) + routes(s.chatB())).isZero();
    }

    private String pushToken(long employee) {
        String token = "ExponentPushToken[" + UUID.randomUUID() + "]";
        jdbc.sql("INSERT INTO device_token (employee_id, token, platform) VALUES (:e, :t, 'ANDROID')")
                .param("e", employee).param("t", token).update();
        return token;
    }

    private boolean pushActive(String token) {
        return jdbc.sql("SELECT active FROM device_token WHERE token = :t").param("t", token).query(Boolean.class).single();
    }

    /** Telegram bogʻlanishi va bogʻlash kodi; chat id qaytadi. */
    private long telegram(long employee) {
        long chat = UniqueCodes.nextLong(7_000_000_000L, 7_000_000_000L + 999_999_999L);
        jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id) VALUES (:e, :c)").param("e", employee).param("c", chat).update();
        jdbc.sql("INSERT INTO telegram_link_code (code, employee_id, expires_at) VALUES (:k, :e, now() + interval '1 hour')")
                .param("k", UUID.randomUUID().toString().replace("-", "")).param("e", employee).update();
        return chat;
    }

    /** Xodimning Telegram bogʻlanishlari + bogʻlash kodlari soni. */
    private int telegramLinks(long employee) {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM employee_telegram WHERE employee_id = :e)
                     + (SELECT count(*) FROM telegram_link_code WHERE employee_id = :e)""")
                .param("e", employee).query(Integer.class).single();
    }

    private long routes(long chat) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.telegram_route WHERE chat_id = :c")
                .param("c", chat).query(Long.class).single());
    }

    /** Login oʻzgarsa: joriydan boshqa hamma seans (boshqa kompaniyadagi ham) tugaydi, joriysi yangi login bilan davom etadi. */
    @Test
    void loginChangeEndsOtherSessions() throws Exception {
        Tenant b = company();
        try {
            String old = uniq("ln-o");
            String renamed = uniq("ln-n");
            long id = employee(old, "OPERATOR", branch());
            sharedEmployee(b, old, accountOf(old), TenantContext.callAs(b, this::branch));
            Cookie s1 = login(old);
            Cookie s2 = login(old);
            Cookie bs = switchTo(login(old), b);
            // yangi kirish oxirgi kompaniyaga (B) tushadi — s1/s2 undan oldin ochilgan (1-kompaniya)
            changeLogin(s1, renamed);
            mvc.perform(get("/api/auth/me").cookie(s2)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(s1)).andExpect(status().isOk()).andExpect(jsonPath("$.login").value(renamed));
            assertThat(sessionsOf(old)).isZero();
            assertThat(sessionsOf(renamed)).isEqualTo(1L);
            mvc.perform(get("/api/profile/sessions").cookie(s1)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

            // kompaniya almashtirish — bazadagi (yangi) login bilan
            Cookie switched = switchTo(s1, b);
            mvc.perform(get("/api/auth/me").cookie(switched)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.company.id").value((int) b.companyId())).andExpect(jsonPath("$.login").value(renamed));
            assertThat(id).isPositive();
        } finally {
            drop(b);
        }
    }

    /** Login oʻzgargach bloklansa — login almashtirgan seansning oʻzi ham darhol yopiladi. */
    @Test
    void blockAfterLoginChangeEndsSession() throws Exception {
        String old = uniq("lb-o");
        long id = employee(old, "OPERATOR", branch());
        long dir = employee(uniq("lb-d"), "DIRECTOR", null);
        Cookie s1 = login(old);
        Cookie s2 = login(old);
        changeLogin(s1, uniq("lb-n"));
        mvc.perform(get("/api/auth/me").cookie(s2)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(s1)).andExpect(status().isOk());
        TenantContext.runAs(Tenant.DEFAULT, () -> employees.block(new Actor(dir, null, true), id, "sinov", null));
        mvc.perform(get("/api/auth/me").cookie(s1)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(s2)).andExpect(status().isUnauthorized());
    }

    /** Seans qatori saqlanib qolgan taqdirda ham: login, parol yoki holat bazada oʻzgargan boʻlsa keyingi soʻrov — 401, seans yopiladi. */
    @Test
    void staleSessionIsRejectedOnNextRequest() throws Exception {
        for (String change : new String[] {"login = login || 'x'", "password_hash = password_hash || 'x'",
                "status = 'BLOCKED', blocked_reason = 'sinov'"}) {
            String l = uniq("st-x");
            long id = employee(l, "OPERATOR", branch());
            Cookie s = login(l);
            mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isOk());
            TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("UPDATE employee SET " + change
                    + ", updated_at = now() - interval '1 minute' WHERE id = :id").param("id", id).update());
            mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isUnauthorized());
            assertThat(sessionsOf(l)).as(change).isZero();
        }
    }

    /** Oʻz parolini almashtirgan seans davom etadi, keyin login almashtirsa ham; boshqa parol qoʻyilsa — yopiladi. */
    @Test
    void ownPasswordChangeKeepsCurrentSession() throws Exception {
        String l = uniq("pk-x");
        long id = employee(l, "OPERATOR", branch());
        Cookie s = cookie(mvc.perform(post("/api/auth/password").with(csrf()).cookie(login(l)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Yangi-parol-2026-x\"}"))
                .andExpect(status().is2xxSuccessful()).andReturn());
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isOk());
        changeLogin(s, uniq("pk-n"));
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isOk());
        long dir = employee(uniq("pk-d"), "DIRECTOR", null);
        TenantContext.runAs(Tenant.DEFAULT, () -> employees.resetPassword(new Actor(dir, null, true), id, "Vaqtincha-2026-x", null));
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isUnauthorized());
    }

    private void changeLogin(Cookie session, String renamed) throws Exception {
        mvc.perform(put("/api/profile").with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + renamed + "\",\"lastName\":\"Sinov\",\"firstName\":\"Login\"}"))
                .andExpect(status().isOk());
    }

    private long sessionsOf(String login) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.spring_session WHERE principal_name = :l")
                .param("l", login).query(Long.class).single());
    }

    // ===== yordamchi (CompanyScopeIT dagidek; platforma jadvallari — imtiyozli blokda) =====

    private long throttleRows() {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.login_throttle").query(Long.class).single());
    }

    private long accountOf(String login) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login)
                .query(Long.class).single());
    }

    private long sharedEmployee(Tenant b, String login, long account, long bBranch) {
        // haqiqiy tizimdagidek: parol xeshi hisobda bitta — hamma kompaniyadagi xodim yozuvida aynan shu
        String hash = TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a")
                .param("a", account).query(String.class).single());
        long id = TenantContext.callAs(b, () -> jdbc.sql("SELECT nextval(pg_get_serial_sequence('employee', 'id'))")
                .query(Long.class).single());
        TenantContext.runPlatform(() -> jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, :e)")
                .param("a", account).param("c", b.companyId()).param("e", id).update());
        TenantContext.runAs(b, () -> jdbc.sql("""
                INSERT INTO employee (id, login, full_name, role_id, branch_id, password_hash, must_change_password, account_id)
                OVERRIDING SYSTEM VALUE SELECT :e, :l, 'B xodim', r.id, :b, :h, false, :a FROM role r WHERE r.code = 'OPERATOR'""")
                .param("e", id).param("l", login).param("b", bBranch).param("h", hash).param("a", account)
                .update());
        return id;
    }

    private Tenant company() {
        long id = UniqueCodes.nextInt(9_400_000, 9_400_000 + 99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        TenantContext.runPlatform(() -> {
            jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'B seans', :s, 'ACTIVE')")
                    .param("i", id).param("s", t.schema()).update();
            jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        });
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        roles.ensure(t);
        TenantContext.runAs(t, () -> jdbc.sql("INSERT INTO company (name) VALUES ('B seans')").update());
        return t;
    }

    private void drop(Tenant t) {
        TenantContext.runPlatform(() -> {
            jdbc.sql("DELETE FROM platform.device_route WHERE company_id = :c").param("c", t.companyId()).update();
            jdbc.sql("DELETE FROM platform.telegram_route WHERE company_id = :c").param("c", t.companyId()).update();
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", t.companyId()).update();
            jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", t.companyId()).update();
            jdbc.sql("DROP SCHEMA " + t.schema() + " CASCADE").update();
        });
        roles.drop(t);
        tenants.invalidate();
    }

    private long employee(String login, String role, Long branch) {
        return TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Sinov ' || :l, id, :b, :h, false FROM role WHERE code = :r RETURNING id""")
                .param("l", login).param("b", branch).param("h", encoder.encode(PASSWORD)).param("r", role)
                .query(Long.class).single());
    }

    /** Joriy kompaniya (kontekst yoʻq — 1-kompaniya) sxemasida yangi filial. */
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
