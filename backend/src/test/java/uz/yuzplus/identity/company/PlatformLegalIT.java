package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.ResultActions;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA6-6: hujjat versiyalari — ruxsat (super admin: faqat {@code settings.manage}; ERP qabul: faqat administrator), eʼlon ≥ 30 kun (400),
 * takror versiya (409), eʼlon qilingan versiya va qabul yozuvi oʻzgarmaydi (trigger), qabul faqat oʻz kompaniyasi nomidan,
 * kuchga kirgan versiya — blocking, rejalashtirilgan — yoʻq; auditda.
 */
// Kontekst PlatformMaintenanceIT bilan bir xil (xuddi shu xususiyatlar) — kontekst keshi oshib ketmasin.
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ms-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformLegalIT {

    private static final String PASSWORD = "Egasi-parol-2026";
    private static final Map<String, Cookie> SESSIONS = new ConcurrentHashMap<>();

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

    private final List<Tenant> created = new ArrayList<>();

    @AfterEach
    void cleanup() {
        // Jadvallar faqat qoʻshiladi — sinov tozalashi uchun trigger vaqtincha oʻchiriladi (bitta tranzaksiyada)
        jdbc.sql("""
                ALTER TABLE platform.legal_acceptance DISABLE TRIGGER USER;
                ALTER TABLE platform.legal_document DISABLE TRIGGER USER;
                DELETE FROM platform.legal_acceptance;
                DELETE FROM platform.legal_document;
                ALTER TABLE platform.legal_acceptance ENABLE TRIGGER USER;
                ALTER TABLE platform.legal_document ENABLE TRIGGER USER""").update();
        for (Tenant t : created) {
            TenantContext.runPlatform(() -> jdbc.sql("""
                    DELETE FROM platform.device_route WHERE company_id = %1$d;
                    DELETE FROM platform.membership WHERE company_id = %1$d;
                    DELETE FROM platform.company WHERE id = %1$d;
                    DROP SCHEMA %2$s CASCADE""".formatted(t.companyId(), t.schema())).update());
        }
        created.clear();
        tenants.invalidate();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    @Test
    void publishRulesPermissionsAndImmutability() throws Exception {
        Tenant a = company();
        Cookie director = cookie(login(employee(a, "DIRECTOR")).andExpect(status().isOk()).andReturn());
        Cookie sales = staff("sa-lg-sotuv", "SALES");
        Cookie owner = staff("sa-lg-egasi", "OWNER");

        // ERP foydalanuvchisi va Sotuv — yopiq
        mvc.perform(get("/api/platform/legal").cookie(director)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/legal").cookie(sales)).andExpect(status().isForbidden());
        publish(sales, "OFFER", "2.2", today().plusDays(40)).andExpect(status().isForbidden());
        publish(director, "OFFER", "2.2", today().plusDays(40)).andExpect(status().isForbidden());

        // standartda hech qanday versiya yoʻq
        mvc.perform(get("/api/platform/legal").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.kinds.length()").value(3))
                .andExpect(jsonPath("$.kinds[0].current").doesNotExist())
                .andExpect(jsonPath("$.kinds[0].versions.length()").value(0))
                .andExpect(jsonPath("$.earliestEffective").value(today().plusDays(30).toString()));

        // 30 kundan kam — 400; notoʻgʻri versiya — 400
        publish(owner, "OFFER", "2.2", today().plusDays(29)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("legal.tooEarly"));
        publish(owner, "OFFER", "2.2", today()).andExpect(status().isBadRequest());
        publish(owner, "OFFER", "v2", today().plusDays(40)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("legal.version"));
        assertThat(jdbc.sql("SELECT count(*) FROM platform.legal_document").query(Long.class).single()).isZero();

        long id = id(publish(owner, "OFFER", "2.2", today().plusDays(30)));
        // takror versiya, oldingi sana — 409
        publish(owner, "OFFER", "2.2", today().plusDays(60)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("legal.versionExists"));
        publish(owner, "OFFER", "2.3", today().plusDays(30)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("legal.notAfterLast"));
        publish(owner, "OFFER", "2.10", today().plusDays(31)).andExpect(status().isOk());

        mvc.perform(get("/api/platform/legal").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.kinds[0].kind").value("OFFER"))
                .andExpect(jsonPath("$.kinds[0].versions.length()").value(2))
                .andExpect(jsonPath("$.kinds[0].versions[1].status").value("PLANNED"))
                .andExpect(jsonPath("$.kinds[0].versions[1].accepted").value(0));
        mvc.perform(get("/api/platform/legal/" + id).cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.bodyLatn").value("Oferta matni"));
        mvc.perform(get("/api/platform/legal/" + id).cookie(sales)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/legal/" + id + "/not-accepted").cookie(sales)).andExpect(status().isForbidden());

        // eʼlon qilingan versiya oʻzgarmaydi va oʻchirilmaydi
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.legal_document SET body_latn = 'boshqa' WHERE id = :id").param("id", id).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.legal_document WHERE id = :id").param("id", id).update())
                .hasStackTraceContaining("faqat qoʻshiladi");

        // auditda
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.legalPublish' AND details ->> 'document' = :d")
                .param("d", String.valueOf(id)).query(Long.class).single()).isOne();
    }

    @Test
    void acceptOnlyForOwnCompanyAndAppendOnly() throws Exception {
        Tenant a = company();
        Tenant b = company();
        Cookie dirA = cookie(login(employee(a, "DIRECTOR")).andExpect(status().isOk()).andReturn());
        Cookie dirB = cookie(login(employee(b, "DIRECTOR")).andExpect(status().isOk()).andReturn());
        Cookie accountant = cookie(login(employee(a, "ACCOUNTANT")).andExpect(status().isOk()).andReturn());
        Cookie owner = staff("sa-lg-egasi", "OWNER");

        // versiya yoʻq — hech kim bloklanmaydi
        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        // kuchga kirgan versiya (40 kun oldin eʼlon qilingan) + rejalashtirilgan
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-lg-egasi'").query(Long.class).single();
        long current = jdbc.sql("""
                        INSERT INTO platform.legal_document (kind, version, summary_latn, body_latn, effective_on, published_at, published_by)
                        VALUES ('PRIVACY', '1.3', E'• Telegram maʼlumotlari\n• Saqlash muddati', 'Siyosat matni', :e, now() - interval '40 days', :a)
                        RETURNING id""")
                .param("e", java.sql.Date.valueOf(today().minusDays(5))).param("a", account).query(Long.class).single();
        long planned = id(publish(owner, "OFFER", "2.2", today().plusDays(35)));

        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(current))
                .andExpect(jsonPath("$[0].blocking").value(true))
                .andExpect(jsonPath("$[0].changes.length()").value(2))
                .andExpect(jsonPath("$[0].changes[0]").value("Telegram maʼlumotlari"))
                .andExpect(jsonPath("$[1].id").value(planned))
                .andExpect(jsonPath("$[1].blocking").value(false));

        // administrator boʻlmagan xodim — roʻyxat boʻsh (ishlayveradi), qabul qila olmaydi
        mvc.perform(get("/api/legal/pending").cookie(accountant)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        accept(accountant, current).andExpect(status().isForbidden());

        // A qabul qiladi (soʻrovda boshqa kompaniya koʻrsatilsa ham — faqat oʻz kompaniyasi nomidan)
        mvc.perform(post("/api/legal/" + current + "/accept").with(csrf()).cookie(dirA).header("User-Agent", "SinovBrauzer/1.0")
                        .param("companyId", String.valueOf(b.companyId())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companyId\":" + b.companyId() + "}"))
                .andExpect(status().isOk());
        accept(dirA, current).andExpect(status().isOk()); // takror — jim
        assertThat(jdbc.sql("SELECT company_id FROM platform.legal_acceptance WHERE document_id = :d").param("d", current)
                .query(Long.class).list()).containsExactly(a.companyId());
        assertThat(jdbc.sql("SELECT user_agent FROM platform.legal_acceptance WHERE document_id = :d").param("d", current)
                .query(String.class).single()).isEqualTo("SinovBrauzer/1.0");

        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(planned));
        // B hali qabul qilmagan — bloklangan
        mvc.perform(get("/api/legal/pending").cookie(dirB)).andExpect(jsonPath("$[0].id").value(current))
                .andExpect(jsonPath("$[0].blocking").value(true));
        mvc.perform(get("/api/platform/legal/" + current + "/not-accepted").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.companyId == " + b.companyId() + ")]").exists())
                .andExpect(jsonPath("$[?(@.companyId == " + a.companyId() + ")]").doesNotExist());

        // yoʻq versiya — 404
        accept(dirA, 999_999_999L).andExpect(status().isNotFound());

        // qabul yozuvi faqat qoʻshiladi
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.legal_acceptance SET company_id = :b").param("b", b.companyId()).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.legal_acceptance").update()).hasStackTraceContaining("faqat qoʻshiladi");

        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.legalAccept' AND company_id = :c")
                .param("c", a.companyId()).query(Long.class).single()).isOne();
    }

    /** Bitta turda arxiv + amaldagi + ikkita rejalashtirilgan: hammasi toʻgʻri holatda, ikkala rejalashtirilgan ham kutilmoqda. */
    @Test
    void allPlannedVersionsArePendingInOrderAndArchiveIsRejected() throws Exception {
        Tenant a = company();
        Cookie dirA = cookie(login(employee(a, "DIRECTOR")).andExpect(status().isOk()).andReturn());
        Cookie owner = staff("sa-lg-egasi", "OWNER");
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-lg-egasi'").query(Long.class).single();

        long archived = doc(account, "1.0", today().minusDays(20));
        long current = doc(account, "1.1", today().minusDays(5));
        long v2 = id(publish(owner, "OFFER", "2.0", today().plusDays(35)));
        long v3 = id(publish(owner, "OFFER", "3.0", today().plusDays(60)));

        mvc.perform(get("/api/platform/legal").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.kinds[0].kind").value("OFFER"))
                .andExpect(jsonPath("$.kinds[0].current").value("1.1"))
                .andExpect(jsonPath("$.kinds[0].versions.length()").value(4))
                .andExpect(jsonPath("$.kinds[0].versions[0].status").value("PLANNED"))
                .andExpect(jsonPath("$.kinds[0].versions[1].status").value("PLANNED"))
                .andExpect(jsonPath("$.kinds[0].versions[2].status").value("CURRENT"))
                .andExpect(jsonPath("$.kinds[0].versions[3].status").value("ARCHIVED"));

        // amaldagi (bloklaydi) → v2 (01.02) → v3 (01.03): ikkala rejalashtirilgan ham, erta kuchga kiradigani oldin; arxiv yoʻq
        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].id").value(current))
                .andExpect(jsonPath("$[0].blocking").value(true))
                .andExpect(jsonPath("$[1].id").value(v2))
                .andExpect(jsonPath("$[1].blocking").value(false))
                .andExpect(jsonPath("$[2].id").value(v3))
                .andExpect(jsonPath("$[2].blocking").value(false));

        // arxivni qabul qilib boʻlmaydi
        accept(dirA, archived).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal.archived"));
        assertThat(jdbc.sql("SELECT count(*) FROM platform.legal_acceptance WHERE document_id = :d").param("d", archived)
                .query(Long.class).single()).isZero();

        // v2 qabul qilinsa — v3 qoladi
        accept(dirA, current).andExpect(status().isOk());
        accept(dirA, v2).andExpect(status().isOk());
        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(v3));
    }

    /** Kuchga kirgan (oʻtmishdagi) OFFER versiyasi — eʼlon qoidasini chetlab, toʻgʻridan-toʻgʻri bazaga. */
    private long doc(long account, String version, LocalDate on) {
        return jdbc.sql("""
                        INSERT INTO platform.legal_document (kind, version, summary_latn, body_latn, effective_on, published_at, published_by)
                        VALUES ('OFFER', :v, 'Oʻzgarish', 'Oferta matni', :e, now() - interval '60 days', :a) RETURNING id""")
                .param("v", version).param("e", java.sql.Date.valueOf(on)).param("a", account).query(Long.class).single();
    }

    private ResultActions publish(Cookie c, String kind, String version, LocalDate on) throws Exception {
        return mvc.perform(post("/api/platform/legal").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"" + kind + "\",\"version\":\"" + version + "\",\"effectiveOn\":\"" + on
                        + "\",\"summaryLatn\":\"Narxlar boʻlimi aniqlashtirildi\",\"bodyLatn\":\"Oferta matni\"}"));
    }

    private ResultActions accept(Cookie c, long id) throws Exception {
        return mvc.perform(post("/api/legal/" + id + "/accept").with(csrf()).cookie(c));
    }

    private static long id(ResultActions r) throws Exception {
        MvcResult res = r.andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(res.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private ResultActions login(String login) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"));
    }

    private Tenant company() {
        long id = 9_700_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, 'ACTIVE')")
                .param("i", id).param("n", "Hujjat " + id).param("s", t.schema()).update();
        jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        TenantContext.runAs(t, () -> jdbc.sql("INSERT INTO company (name) VALUES ('Hujjat')").update());
        created.add(t);
        return t;
    }

    /** Kompaniya xodimi (login qaytariladi). */
    private String employee(Tenant t, String role) {
        String login = "lg-" + UUID.randomUUID().toString().substring(0, 8);
        TenantContext.runAs(t, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Jasur Toshmatov', id, :h, false FROM role WHERE code = :r""")
                .param("l", login).param("h", encoder.encode(PASSWORD)).param("r", role).update());
        return login;
    }

    /** Platforma xodimi (1-kompaniya ERP hisobi → platform.account), rol, 2FA ulash (PlatformAnnouncementIT dagidek). */
    private Cookie staff(String login, String role) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                .param("a", account).param("r", role).update();
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", login).update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + TotpCodes.next(secret) + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie session = cookie(ok);
        SESSIONS.put(login, session);
        return session;
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }
}
