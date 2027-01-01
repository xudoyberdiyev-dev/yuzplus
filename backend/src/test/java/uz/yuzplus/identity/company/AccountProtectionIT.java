package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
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
import uz.yuzplus.UniqueCodes;

/** Xodim va «100+ ID» / platforma hisoblari himoyasi: login bogʻlanishi, urinishlar cheklovi, ilovani ulash, oʻz paroli. */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-hm-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class AccountProtectionIT {

    private static final String PASSWORD = "Himoya-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    org.springframework.session.SessionRepository<? extends org.springframework.session.Session> sessions;

    @Test
    void createRejectsReservedLogin() throws Exception {
        String adminLogin = uniq("sa-hm-a");
        jdbc.sql("INSERT INTO platform.account (login, password_hash, must_change_password) VALUES (:l, :h, false)")
                .param("l", adminLogin).param("h", encoder.encode(PASSWORD)).update();
        long adminAccount = accountId(adminLogin);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", adminAccount).update();
        String orphan = uniq("hm-o");
        jdbc.sql("INSERT INTO platform.account (login, password_hash, must_change_password) VALUES (:l, :h, false)")
                .param("l", orphan).param("h", encoder.encode(PASSWORD)).update();
        String adminHash = hash(adminLogin);
        String orphanHash = hash(orphan);

        String dir = uniq("hm-d");
        employee(dir, "DIRECTOR", null);
        Cookie s = login(dir);
        long b = branch();
        for (String l : new String[] {adminLogin, orphan}) {
            mvc.perform(json(post("/api/employees"), s, """
                            {"login":"%s","lastName":"Sinov","firstName":"Yangi","roleCode":"OPERATOR","branchId":%d,
                             "temporaryPassword":"Abcdefgh23"}""".formatted(l, b)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("employee.loginUnavailable"));
        }
        // bazada ham: toʻgʻridan-toʻgʻri yozuv rad etiladi
        assertThatThrownBy(() -> employee(orphan, "OPERATOR", b)).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> employee(adminLogin, "OPERATOR", b)).isInstanceOf(DuplicateKeyException.class);
        assertThat(hash(adminLogin)).isEqualTo(adminHash);
        assertThat(hash(orphan)).isEqualTo(orphanHash);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.membership WHERE account_id = :a").param("a", adminAccount)
                .query(Long.class).single()).isZero();

        // oddiy yangi login — ishlaydi
        mvc.perform(json(post("/api/employees"), s, """
                        {"login":"%s","lastName":"Sinov","firstName":"Yangi","roleCode":"OPERATOR","branchId":%d,
                         "temporaryPassword":"Abcdefgh23"}""".formatted(uniq("hm-n"), b)))
                .andExpect(status().isCreated());
    }

    @Test
    void platformThrottleKeysAreSeparate() throws Exception {
        String l = uniq("sa-hm-t");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT')").param("a", id).update();
        grantSetup(id);
        String secret = enroll(l);
        for (int i = 0; i < 11; i++) {
            mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(platformBody(String.valueOf(id), "Notogri-parol-1", "123456")));
        }
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(platformBody(l, PASSWORD, code(secret))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK"));
    }

    @Test
    void setupRequiresGrant() throws Exception {
        String l = uniq("sa-hm-s");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SALES')").param("a", id).update();
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(platformBody(l, PASSWORD, null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.secret").doesNotExist());
        assertThat(jdbc.sql("SELECT totp_secret IS NULL FROM platform.account WHERE id = :a").param("a", id).query(Boolean.class).single())
                .isTrue();
        // muddati oʻtgan ruxsat ham ishlamaydi
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details, occurred_at)
                VALUES (:a, 'platform.staffTotpReset', jsonb_build_object('account', CAST(:a AS text)), now() - interval '3 days')""")
                .param("a", id).update();
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(platformBody(l, PASSWORD, null)))
                .andExpect(status().isUnauthorized());
        // ruxsat bilan — bir marta; ulangach qayta berilmaydi
        grantSetup(id);
        enroll(l);
        jdbc.sql("UPDATE platform.account SET totp_secret = NULL WHERE id = :a").param("a", id).update();
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(platformBody(l, PASSWORD, null)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void totpConfirmAttemptsAreLimited() throws Exception {
        String l = uniq("sa-hm-c");
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SALES')").param("a", id).update();
        grantSetup(id);
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(platformBody(l, PASSWORD, null)))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        Cookie c = cookie(setup);
        for (int i = 0; i < PlatformAdmins.TOTP_CONFIRM_MAX_ATTEMPTS; i++) {
            mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"" + wrong(secret) + "\"}")).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code(secret) + "\"}")).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT totp_secret IS NULL FROM platform.account WHERE id = :a").param("a", id).query(Boolean.class).single())
                .isTrue();
    }

    /** Ulash siri muddatli: muddati oʻtgach toʻgʻri kod ham qabul qilinmaydi. */
    @Test
    void totpSetupExpires() throws Exception {
        Setup s = setup("sa-hm-m");
        makePendingExpired(sessions, s.session());
        confirm(s).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("auth.unauthorized"));
        assertThat(totp(s.account())).isNull();
    }

    /** Ulash boshlangandan keyin parol almashsa, xodim bloklansa yoki ruxsat tugasa — tasdiqlanmaydi. */
    @Test
    void totpSetupRechecksAccountOnConfirm() throws Exception {
        Setup password = setup("sa-hm-x");
        jdbc.sql("UPDATE platform.account SET password_hash = :h WHERE id = :a").param("h", encoder.encode("Boshqa-parol-2026"))
                .param("a", password.account()).update();
        confirm(password).andExpect(status().isUnauthorized());
        assertThat(totp(password.account())).isNull();

        Setup blocked = setup("sa-hm-y");
        jdbc.sql("UPDATE platform.platform_admin SET status = 'BLOCKED', blocked_at = now(), blocked_reason = 'sinov' WHERE account_id = :a")
                .param("a", blocked.account()).update();
        confirm(blocked).andExpect(status().isUnauthorized());
        assertThat(totp(blocked.account())).isNull();
    }

    /** Ikki parallel ulash: birinchisi tasdiqlangach ikkinchisi ilovani almashtira olmaydi. */
    @Test
    void totpSetupCannotReplaceEnrolledApp() throws Exception {
        Setup first = setup("sa-hm-z");
        Setup second = startSetup(first.login(), first.account());
        confirm(first).andExpect(status().isOk());
        String enrolled = totp(first.account());
        assertThat(enrolled).isNotNull();
        grantSetup(first.account()); // ruxsat boʻlsa ham — ulangan ilova almashtirilmaydi
        confirm(second).andExpect(status().isUnauthorized());
        assertThat(totp(first.account())).isEqualTo(enrolled);
    }

    private record Setup(String login, long account, String secret, Cookie session) {}

    private Setup setup(String prefix) throws Exception {
        String l = uniq(prefix);
        employee(l, "DIRECTOR", null);
        long id = accountId(l);
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SALES')").param("a", id).update();
        grantSetup(id);
        return startSetup(l, id);
    }

    private Setup startSetup(String login, long account) throws Exception {
        MvcResult r = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(platformBody(login, PASSWORD, null)))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        return new Setup(login, account, JsonPath.read(r.getResponse().getContentAsString(), "$.secret"), cookie(r));
    }

    private org.springframework.test.web.servlet.ResultActions confirm(Setup s) throws Exception {
        return mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(s.session()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code(s.secret()) + "\"}"));
    }

    private String totp(long account) {
        return jdbc.sql("SELECT totp_secret FROM platform.account WHERE id = :a").param("a", account)
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getString(1))).single().orElse(null);
    }

    /** Sessiyadagi kutilayotgan sir muddatini oʻtmishga suradi (qolgan maydonlar oʻzgarmaydi). */
    private static <S extends org.springframework.session.Session> void makePendingExpired(
            org.springframework.session.SessionRepository<S> repository, Cookie cookie) {
        S session = repository.findById(new String(java.util.Base64.getDecoder().decode(cookie.getValue()),
                java.nio.charset.StandardCharsets.UTF_8));
        PendingTotp p = PendingTotp.parse(session.getAttribute(PlatformAdmins.PENDING_ATTR)).orElseThrow();
        assertThat(p.expired(Instant.now())).isFalse();
        session.setAttribute(PlatformAdmins.PENDING_ATTR,
                new PendingTotp(p.accountId(), Instant.now().minusSeconds(1), p.passwordStamp(), p.secret()).encode());
        repository.save(session);
    }

    @Test
    void resetPasswordRejectsSelf() throws Exception {
        String dir = uniq("hm-r");
        long id = employee(dir, "DIRECTOR", null);
        String before = jdbc.sql("SELECT password_hash FROM employee WHERE id = :id").param("id", id).query(String.class).single();
        mvc.perform(json(post("/api/employees/" + id + "/reset-password"), login(dir), "{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("employee.cannotResetOwnPassword"));
        assertThat(jdbc.sql("SELECT password_hash FROM employee WHERE id = :id").param("id", id).query(String.class).single())
                .isEqualTo(before);
    }

    @Test
    void currentPasswordAttemptsAreLimited() throws Exception {
        String l = uniq("hm-p");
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

        String p = uniq("hm-q");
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

    private String hash(String login) {
        return jdbc.sql("SELECT password_hash FROM platform.account WHERE login = :l").param("l", login).query(String.class).single();
    }

    private void grantSetup(long accountId) {
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                VALUES (:a, 'platform.staffTotpReset', jsonb_build_object('account', CAST(:a AS text)))""").param("a", accountId).update();
    }

    private String enroll(String login) throws Exception {
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(platformBody(login, PASSWORD, null)))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code(secret) + "\"}")).andExpect(status().isOk());
        return secret;
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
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

    private static String platformBody(String login, String password, String code) {
        return "{\"login\":\"" + login + "\",\"password\":\"" + password + "\"" + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}";
    }

    private static String code(String secret) {
        return TotpCodes.next(secret);
    }

    /** Joriy oynadagi va qoʻshni oynalardagi koddan farqli kod. */
    private static String wrong(String secret) {
        long step = Instant.now().getEpochSecond() / Totp.STEP_SECONDS;
        for (int i = 0; ; i++) {
            String c = String.format("%06d", i);
            if (!c.equals(Totp.code(secret, step - 1)) && !c.equals(Totp.code(secret, step)) && !c.equals(Totp.code(secret, step + 1))) {
                return c;
            }
        }
    }

    private static String uniq(String prefix) {
        return prefix + UniqueCodes.hex(6);
    }
}
