package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TOP-TOZA START (egasi qarori 28.12.2026): yangi BOʻSH bazada, qatʼiy rejim + kompaniya baza rollari bilan.
 * 1-kompaniya ({@code public}) — texnik: xodim, tashkilot va kirish yoʻli yoʻq; super admin roʻyxati, kartasi, tarif hisoblagichlari va
 * amallarida koʻrinmaydi. Super admin (env’dan, kompaniyasiz hisob) birinchi kirishda 2FA ulaydi, yangi kompaniya ochadi — uning
 * Direktori ERP’ga kiradi va parolini almashtiradi. Alohida kontekst — alohida (toza) baza.
 */
@SpringBootTest(properties = {
    "yuzplus.tenant.db-roles=true",
    "yuzplus.tenant.require-isolation=true",
    "yuzplus.tenant.technical-company-one=true",
    "yuzplus.platform.owner-login=sa-tz-egasi",
    "yuzplus.platform.secret-key=sinov-kaliti-2026",
    "yuzplus.bootstrap.login=sa-tz-egasi",
    "yuzplus.bootstrap.password=Egasi-parol-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TechnicalCompanyOneIT {

    private static final String OWNER = "sa-tz-egasi";
    private static final String PASSWORD = "Egasi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Test
    void emptyDatabaseStartsWithHiddenTechnicalCompanyAndOwnerOpensNewCompany() throws Exception {
        // 1) bazada: 1-kompaniya texnik, public boʻsh (xodim ham, tashkilot ham yoʻq)
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT technical FROM platform.company WHERE id = 1")
                .query(Boolean.class).single())).isTrue();
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isZero();
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM company").query(Long.class).single())).isZero();
        // super admin hisobi — env’dan, hech bir kompaniyaga aʼzo emas
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("""
                SELECT p.role || ':' || (SELECT count(*) FROM platform.membership m WHERE m.account_id = a.id)
                FROM platform.account a JOIN platform.platform_admin p ON p.account_id = a.id WHERE a.login = :l""")
                .param("l", OWNER).query(String.class).single())).isEqualTo("OWNER:0");

        // 2) ERP’ga kirish yoʻli yoʻq: super admin logini ham, istalgan login ham public’ga kira olmaydi
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + OWNER + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().is4xxClientError());

        // 3) super admin birinchi kirishi: parol (env) → ilovani ulash → seans
        Cookie owner = enrollOwner();

        // 4) texnik kompaniya panelda yoʻq: roʻyxat boʻsh, karta/amallar — 404, tarif hisoblagichlari 0
        mvc.perform(get("/api/platform/companies").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.companies.length()").value(0));
        mvc.perform(get("/api/platform/companies/1").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/1/modules").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/1/term").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/1/billing").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/1/support-access").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/companies/1/status").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"ACTIVE\",\"reason\":\"sinov\"}")).andExpect(status().isNotFound());
        mvc.perform(put("/api/platform/companies/1/tariff").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"tariff\":\"START\",\"reason\":\"sinov\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/companies/1/payments").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":\"1000.00\",\"method\":\"BANK\",\"paidOn\":\"2020-01-02\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/companies/1/trial").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"days\":5,\"reason\":\"sinov\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/companies/1/invoices").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"periodStart\":\"2027-01-01\",\"dueDate\":\"2027-01-10\"}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/1/billing/auto-invoice").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/announcements").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"titleLatn\":\"Sarlavha\",\"bodyLatn\":\"Matn\",\"tone\":\"INFO\",\"dismissible\":true,"
                        + "\"audience\":\"SELECTED\",\"companyIds\":[1],\"draft\":true,\"endsAt\":\""
                        + java.time.Instant.now().plus(java.time.Duration.ofDays(3)) + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(tariffCompanies(owner)).isZero();
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(Long.class).single())).isEqualTo(1);

        // 5) «Yangi kompaniya» → c_0002; roʻyxatda faqat u
        MvcResult made = mvc.perform(post("/api/platform/companies").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Toza Start MChJ\",\"tin\":\"305000002\",\"industry\":\"PHARMA\",\"directorName\":\"Direktor\","
                                + "\"tariff\":\"CORPORATE\",\"trialDays\":14}"))
                .andExpect(status().isOk()).andReturn();
        String json = made.getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(json, "$.id")).longValue();
        String director = JsonPath.read(json, "$.directorLogin");
        String temporary = JsonPath.read(json, "$.temporaryPassword");
        assertThat(id).isEqualTo(2);
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT schema_name || ':' || technical FROM platform.company WHERE id = :c")
                .param("c", id).query(String.class).single())).isEqualTo("c_0002:false");
        mvc.perform(get("/api/platform/companies").cookie(owner))
                .andExpect(jsonPath("$.companies.length()").value(1))
                .andExpect(jsonPath("$.companies[*].id").value(contains((int) id)));
        assertThat(tariffCompanies(owner)).isEqualTo(1);

        // 6) yangi kompaniya Direktori ERP’ga kiradi (oʻz kompaniyasida), parolini almashtiradi
        MvcResult login = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + director + "\",\"password\":\"" + temporary + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.login").value(director))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andReturn();
        Cookie erp = cookie(login);
        MvcResult changed = mvc.perform(post("/api/auth/password").with(csrf()).cookie(erp).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + temporary + "\",\"newPassword\":\"Direktor-yangi-2027\"}"))
                .andExpect(status().isNoContent()).andReturn();
        Cookie renewed = cookieOr(changed, erp);
        mvc.perform(get("/api/auth/me").cookie(renewed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.login").value(director))
                .andExpect(jsonPath("$.mustChangePassword").value(false));
        // Direktor public’da emas — c_0002 da; public hamon boʻsh
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isZero();
        assertThat(TenantContext.callPlatform(() -> jdbc.sql("""
                SELECT m.company_id FROM platform.membership m JOIN platform.account a ON a.id = m.account_id WHERE a.login = :l""")
                .param("l", director).query(Long.class).list())).isEqualTo(List.of(id));
    }

    /**
     * Oʻz parolini almashtirish (bootstrap paroli env’da qolmasin): kodsiz/notoʻgʻri kod va notoʻgʻri joriy parol — rad; toʻgʻrisi bilan —
     * oʻtadi, shu seans ishlayveradi, eski parol endi mos emas, yangi parol bilan kirish ishlaydi.
     */
    @Test
    void ownerChangesBootstrapPasswordWithCode() throws Exception {
        Cookie owner = enrollOwner();
        String secret = TenantContext.callPlatform(() -> jdbc.sql("SELECT totp_secret FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(String.class).single());
        assertThat(secret).isNotNull();
        String next = "Yangi-egasi-parol-2027";
        long accountId = TenantContext.callPlatform(() -> jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(Long.class).single());
        mvc.perform(post("/api/platform/password/change").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(change(PASSWORD, next, ""))).andExpect(status().isBadRequest());
        // notoʻgʻri kod va notoʻgʻri joriy parol — bir xil javob
        String wrongCode = mvc.perform(post("/api/platform/password/change").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(change(PASSWORD, next, "000000"))).andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        String wrongPassword = mvc.perform(post("/api/platform/password/change").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(change("Notogri-parol-2026", next, "000000"))).andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        assertThat(wrongPassword).isEqualTo(wrongCode);
        // notoʻgʻri joriy parol ham qulf hisoblagichiga yoziladi: chegarada qulf, keyin toʻgʻri maʼlumot ham — oʻsha javob
        String key = PlatformAdmins.codeThrottleKey(accountId);
        TenantContext.runPlatform(() -> jdbc.sql("UPDATE platform.login_throttle SET failed_count = :n, updated_at = now() WHERE login = :k")
                .param("n", PlatformAdmins.CODE_MAX_FAILURES - 1).param("k", key).update());
        mvc.perform(post("/api/platform/password/change").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(change("Notogri-parol-2026", next, "000000"))).andExpect(status().isUnauthorized());
        assertThat(TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT locked_until > now() FROM platform.login_throttle WHERE login = :k").param("k", key)
                .query(Boolean.class).single())).isTrue();
        String locked = mvc.perform(post("/api/platform/password/change").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(change(PASSWORD, next, "000000"))).andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        assertThat(locked).isEqualTo(wrongCode);
        assertThat(passwordIs(PASSWORD)).isTrue();
        TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.login_throttle WHERE login = :k").param("k", key).update());

        // ochiq tiklash havolasi — muvaffaqiyatli almashtirishda bekor qilinadi
        TenantContext.runPlatform(() -> jdbc.sql("""
                INSERT INTO platform.platform_password_reset (token_hash, account_id, created_by, expires_at)
                VALUES ('tz-sinov-havola', :a, :a, now() + interval '1 hour')""").param("a", accountId).update());

        MvcResult done = mvc.perform(post("/api/platform/password/change").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(change(PASSWORD, next, ownerCode()))).andExpect(status().isNoContent()).andReturn();
        owner = cookieOr(done, owner);
        ownerSession = owner;
        assertThat(passwordIs(PASSWORD)).isFalse();
        assertThat(passwordIs(next)).isTrue();
        assertThat(TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT revoked_at IS NOT NULL FROM platform.platform_password_reset WHERE token_hash = 'tz-sinov-havola'")
                .query(Boolean.class).single())).isTrue();
        mvc.perform(get("/api/platform/me").cookie(owner)).andExpect(status().isOk());
        MvcResult again = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + OWNER + "\",\"password\":\"" + next + "\",\"code\":\"" + ownerCode() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OK")).andReturn();
        mvc.perform(get("/api/platform/me").cookie(cookie(again))).andExpect(status().isOk());
        PASSWORD_NOW[0] = next;
    }

    @Autowired
    org.springframework.security.crypto.password.PasswordEncoder encoder;

    private boolean passwordIs(String raw) {
        String hash = TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(String.class).single());
        return encoder.matches(raw, hash);
    }

    private String ownerCode() {
        String stored = TenantContext.callPlatform(() -> jdbc.sql("SELECT totp_secret FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(String.class).single());
        return TotpCodes.next(admins.decryptSecret(stored));
    }

    @Autowired
    PlatformAdmins admins;

    private static String change(String current, String next, String code) {
        return "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\",\"code\":\"" + code + "\"}";
    }

    private long tariffCompanies(Cookie owner) throws Exception {
        String body = mvc.perform(get("/api/platform/tariffs").cookie(owner)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Number> all = JsonPath.read(body, "$[*].companies");
        List<Number> active = JsonPath.read(body, "$[*].activeCompanies");
        List<Number> trial = JsonPath.read(body, "$[*].trialCompanies");
        long a = active.stream().mapToLong(Number::longValue).sum();
        long t = trial.stream().mapToLong(Number::longValue).sum();
        long sum = all.stream().mapToLong(Number::longValue).sum();
        assertThat(a + t).isEqualTo(sum);
        return sum;
    }

    /** Seans test metodlari orasida qayta ishlatiladi (2FA bir marta ulanadi). */
    private static Cookie ownerSession;

    /** Joriy parol (ikkinchi test parolni almashtirsa). */
    private static final String[] PASSWORD_NOW = {PASSWORD};

    /** Egasining birinchi kirishi: env paroli bilan SETUP (ilovani ulash), keyin kod bilan tasdiqlash. */
    private Cookie enrollOwner() throws Exception {
        if (ownerSession != null) {
            return ownerSession;
        }
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + OWNER + "\",\"password\":\"" + PASSWORD_NOW[0] + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + TotpCodes.next(secret) + "\"}"))
                .andExpect(status().isOk()).andReturn();
        ownerSession = cookie(ok);
        return ownerSession;
    }

    private static Cookie cookieOr(MvcResult r, Cookie fallback) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        return fallback;
    }

    private static Cookie cookie(MvcResult r) {
        Cookie c = cookieOr(r, null);
        if (c == null) {
            throw new AssertionError("sessiya yoʻq");
        }
        return c;
    }
}
