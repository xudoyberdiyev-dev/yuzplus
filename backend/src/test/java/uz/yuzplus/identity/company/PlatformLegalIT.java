package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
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

    @Autowired
    PlatformLegal legal;

    @Autowired
    PlatformAdmins admins;

    @Autowired
    CompanyProvisioner provisioner;

    private final List<Tenant> created = new ArrayList<>();

    @AfterEach
    void cleanup() {
        // Jadvallar faqat qoʻshiladi — sinov tozalashi uchun trigger vaqtincha oʻchiriladi (bitta tranzaksiyada)
        jdbc.sql("""
                ALTER TABLE platform.legal_acceptance DISABLE TRIGGER USER;
                ALTER TABLE platform.legal_document DISABLE TRIGGER USER;
                ALTER TABLE platform.legal_draft DISABLE TRIGGER USER;
                DELETE FROM platform.legal_acceptance;
                DELETE FROM platform.legal_draft;
                DELETE FROM platform.legal_document;
                ALTER TABLE platform.legal_acceptance ENABLE TRIGGER USER;
                ALTER TABLE platform.legal_document ENABLE TRIGGER USER;
                ALTER TABLE platform.legal_draft ENABLE TRIGGER USER""").update();
        for (Tenant t : created) {
            TenantContext.runPlatform(() -> jdbc.sql("""
                    DELETE FROM platform.device_route WHERE company_id = %1$d;
                    DELETE FROM platform.membership WHERE company_id = %1$d;
                    DELETE FROM platform.company WHERE id = %1$d;
                    DROP SCHEMA IF EXISTS %2$s CASCADE""".formatted(t.companyId(), t.schema())).update());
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

    /** SA6-6b: qoralama — hech kimga koʻrinmaydi/bloklamaydi, tahrirlanadi, eʼlondan keyin qotadi (API va bazada). */
    @Test
    void draftIsHiddenEditableAndFrozenAfterPublish() throws Exception {
        Tenant a = company();
        Cookie dirA = cookie(login(employee(a, "DIRECTOR")).andExpect(status().isOk()).andReturn());
        Cookie sales = staff("sa-lg-sotuv", "SALES");
        Cookie owner = staff("sa-lg-egasi", "OWNER");

        draftCreate(sales, "{\"kind\":\"OFFER\"}").andExpect(status().isForbidden());
        draftCreate(owner, "{\"version\":\"2.2\"}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("legal.kindRequired"));
        draftCreate(owner, "{\"kind\":\"OFFER\",\"version\":\"v2\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("legal.version"));
        long draft = id(draftCreate(owner, "{\"kind\":\"OFFER\",\"version\":\"2.2\",\"summaryLatn\":\"Narxlar\"}"));
        // bir turda bittagina ochiq qoralama
        draftCreate(owner, "{\"kind\":\"OFFER\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal.draftExists"));

        // super adminga «Qoralama» koʻrinadi, versiyalar roʻyxatida yoʻq; ERP’da — hech narsa
        mvc.perform(get("/api/platform/legal").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.kinds[0].kind").value("OFFER"))
                .andExpect(jsonPath("$.kinds[0].draft.id").value(draft))
                .andExpect(jsonPath("$.kinds[0].draft.version").value("2.2"))
                .andExpect(jsonPath("$.kinds[0].versions.length()").value(0))
                .andExpect(jsonPath("$.kinds[1].draft").doesNotExist());
        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/platform/legal/drafts/" + draft).cookie(sales)).andExpect(status().isForbidden());

        // tahrirlash: optimistik qulf
        MvcResult read = mvc.perform(get("/api/platform/legal/drafts/" + draft).cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summaryLatn").value("Narxlar"))
                .andExpect(jsonPath("$.bodyLatn").doesNotExist()).andReturn();
        long rv = ((Number) JsonPath.read(read.getResponse().getContentAsString(), "$.rowVersion")).longValue();
        draftUpdate(owner, draft, "{\"version\":\"2.2\",\"summaryLatn\":\"Narxlar\",\"rowVersion\":" + (rv + 5) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal.draftStale"));
        // matnsiz qoralamani eʼlon qilib boʻlmaydi (eʼlon qoidalari toʻliq)
        mvc.perform(post("/api/platform/legal/drafts/" + draft + "/publish").with(csrf()).cookie(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("legal.textRequired"));
        draftUpdate(owner, draft, "{\"version\":\"2.2\",\"effectiveOn\":\"" + today().plusDays(10) + "\",\"summaryLatn\":\"Narxlar\","
                + "\"bodyLatn\":\"Oferta matni\\nIkkinchi band\",\"rowVersion\":" + rv + "}").andExpect(status().isOk());
        mvc.perform(post("/api/platform/legal/drafts/" + draft + "/publish").with(csrf()).cookie(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("legal.tooEarly"));
        draftUpdate(owner, draft, "{\"version\":\"2.2\",\"effectiveOn\":\"" + today().plusDays(30) + "\",\"summaryLatn\":\"Narxlar\","
                + "\"bodyLatn\":\"Oferta matni\\nIkkinchi band\"}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.legal_document").query(Long.class).single()).isZero();
        mvc.perform(post("/api/platform/legal/drafts/" + draft + "/publish").with(csrf()).cookie(sales)).andExpect(status().isForbidden());
        // eskirgan rowVersion bilan eʼlon — 409 (koʻrilmagan oʻzgarish eʼlon qilinmaydi)
        mvc.perform(post("/api/platform/legal/drafts/" + draft + "/publish").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rowVersion\":" + rv + "}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal.draftStale"));
        long doc = id(mvc.perform(post("/api/platform/legal/drafts/" + draft + "/publish").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"rowVersion\":" + (rv + 2) + "}")));

        // eʼlondan keyin: versiya roʻyxatda, qoralama yoʻq; ERP’da rejalashtirilgan sifatida koʻrinadi
        mvc.perform(get("/api/platform/legal").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.kinds[0].draft").doesNotExist())
                .andExpect(jsonPath("$.kinds[0].versions.length()").value(1))
                .andExpect(jsonPath("$.kinds[0].versions[0].id").value(doc))
                .andExpect(jsonPath("$.kinds[0].versions[0].status").value("PLANNED"));
        mvc.perform(get("/api/legal/pending").cookie(dirA)).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(doc)).andExpect(jsonPath("$[0].blocking").value(false));

        // qotgan qoralama: API — 404/409, bazada — trigger
        mvc.perform(get("/api/platform/legal/drafts/" + draft).cookie(owner)).andExpect(status().isNotFound());
        draftUpdate(owner, draft, "{\"version\":\"2.3\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("legal.draftPublished"));
        mvc.perform(delete("/api/platform/legal/drafts/" + draft).with(csrf()).cookie(owner)).andExpect(status().isConflict());
        mvc.perform(post("/api/platform/legal/drafts/" + draft + "/publish").with(csrf()).cookie(owner)).andExpect(status().isConflict());
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.legal_draft SET version = '9.9' WHERE id = :id").param("id", draft).update())
                .hasStackTraceContaining("eʼlon qilingan qoralama");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.legal_draft WHERE id = :id").param("id", draft).update())
                .hasStackTraceContaining("eʼlon qilingan qoralama");

        // yangi qoralama — oʻchirsa boʻladi
        long second = id(draftCreate(owner, "{\"kind\":\"OFFER\",\"version\":\"2.3\"}"));
        mvc.perform(delete("/api/platform/legal/drafts/" + second).with(csrf()).cookie(owner)).andExpect(status().isOk());
        mvc.perform(get("/api/platform/legal/drafts/" + second).cookie(owner)).andExpect(status().isNotFound());

        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.legalPublish' AND details ->> 'draft' = :d")
                .param("d", String.valueOf(draft)).query(Long.class).single()).isOne();
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.legalDraftSave' AND details ->> 'draft' = :d")
                .param("d", String.valueOf(draft)).query(Long.class).single()).isEqualTo(3L);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.legalDraftDelete' AND details ->> 'draft' = :d")
                .param("d", String.valueOf(second)).query(Long.class).single()).isOne();
    }

    /** SA6-6b: «Qabul qilmaganlar» — kompaniya administratori ismi va oxirgi kirishi; administrator boʻlmagan xodim hisobga olinmaydi. */
    @Test
    void notAcceptedShowsAdminNameAndLastLogin() throws Exception {
        Tenant a = company();
        Tenant b = company();
        login(employee(a, "DIRECTOR")).andExpect(status().isOk());
        login(employee(a, "ACCOUNTANT")).andExpect(status().isOk());
        employee(b, "ACCOUNTANT"); // B da administrator yoʻq
        Cookie owner = staff("sa-lg-egasi", "OWNER");
        long id = id(publish(owner, "OFFER", "2.2", today().plusDays(30)));

        mvc.perform(get("/api/platform/legal/" + id + "/not-accepted").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.companyId == " + a.companyId() + ")].adminName").value(contains("Jasur Toshmatov")))
                .andExpect(jsonPath("$[?(@.companyId == " + a.companyId() + ")].adminLastLoginAt").value(everyItem(notNullValue())))
                .andExpect(jsonPath("$[?(@.companyId == " + b.companyId() + ")].companyId").value(contains((int) b.companyId())))
                .andExpect(jsonPath("$[?(@.companyId == " + b.companyId() + ")].adminName").value(everyItem(nullValue())));
    }

    /** SA6-6b: yangi kompaniya ustasi — amaldagi versiyalar majburiy, kompaniya nomidan qabul qilinadi (Direktor), auditda. */
    @Test
    void onboardingAcceptsCurrentVersions() throws Exception {
        Cookie owner = staff("sa-lg-egasi", "OWNER");
        Cookie sales = staff("sa-lg-sotuv", "SALES");
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-lg-egasi'").query(Long.class).single();
        long archived = doc(account, "1.0", today().minusDays(20));
        long current = doc(account, "1.1", today().minusDays(5));
        long planned = id(publish(owner, "OFFER", "2.0", today().plusDays(35)));

        // Sotuv kompaniya yaratadi — amaldagi versiyalarni koʻradi (faqat amaldagi)
        mvc.perform(get("/api/platform/legal/current").cookie(sales)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(current))
                .andExpect(jsonPath("$[0].version").value("1.1"));

        String tin = String.valueOf(300000000L + (System.nanoTime() % 99999999L));
        long before = jdbc.sql("SELECT count(*) FROM platform.company").query(Long.class).single();
        createCompany(sales, tin, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("legal.onboardingRequired"));
        createCompany(sales, tin, List.of(planned)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal.onboardingStale"));
        createCompany(sales, tin, List.of(current, archived)).andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.company").query(Long.class).single()).isEqualTo(before);

        long company = id(createCompany(sales, tin, List.of(current)));
        record Acc(long document, long employee, String name) {}
        List<Acc> acc = jdbc.sql("SELECT document_id, employee_id, full_name FROM platform.legal_acceptance WHERE company_id = :c")
                .param("c", company).query((rs, n) -> new Acc(rs.getLong(1), rs.getLong(2), rs.getString(3))).list();
        assertThat(acc).hasSize(1);
        assertThat(acc.get(0).document()).isEqualTo(current);
        assertThat(acc.get(0).name()).isEqualTo("Direktor");
        Tenant t = new Tenant(company, Tenant.schemaFor(company));
        long director = TenantContext.callAs(t, () -> jdbc.sql("SELECT id FROM employee WHERE login = :l").param("l", "direktor" + company)
                .query(Long.class).single());
        assertThat(acc.get(0).employee()).isEqualTo(director);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.legalAccept' AND company_id = :c
                          AND details ->> 'onboarding' = 'true' AND account_id IS NOT NULL""")
                .param("c", company).query(Long.class).single()).isOne();
        // «kompaniya yaratildi» auditi — qabul bilan bitta tranzaksiyada
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.companyCreate' AND company_id = :c")
                .param("c", company).query(Long.class).single()).isOne();

        // amaldagi — qabul qilingan; rejalashtirilgan — hali kutilmoqda (bloklamaydi)
        mvc.perform(get("/api/platform/legal/" + current + "/not-accepted").cookie(owner))
                .andExpect(jsonPath("$[?(@.companyId == " + company + ")]").doesNotExist());
        mvc.perform(get("/api/platform/legal/" + planned + "/not-accepted").cookie(owner))
                .andExpect(jsonPath("$[?(@.companyId == " + company + ")]").exists());
    }

    /**
     * SA6-6b keyin: «Qabul qilmaganlar» administratorlari partiyalab (UNION ALL) — natija har kompaniya alohida oʻqilgandek; bitta
     * sxema oʻqilmasa (yoʻq) — partiya eski usulga tushadi, qolganlari baribir topiladi, oʻqilmagani — administratorsiz.
     */
    @Test
    void notAcceptedAdminsBatchedAndBrokenSchemaTolerated() throws Exception {
        Tenant a = company();
        Tenant b = company();
        String first = employee(a, "DIRECTOR");
        login(first).andExpect(status().isOk());
        employee(a, "DIRECTOR"); // hali kirmagan — oxirgi kirgani tanlanadi
        employee(b, "ACCOUNTANT");
        Cookie owner = staff("sa-lg-egasi", "OWNER");
        long id = id(publish(owner, "OFFER", "2.2", today().plusDays(30)));
        long brokenId = 9_800_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant broken = new Tenant(brokenId, Tenant.schemaFor(brokenId));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, 'ACTIVE')")
                .param("i", brokenId).param("n", "Hujjat " + brokenId).param("s", broken.schema()).update(); // sxemasi yoʻq
        created.add(broken);

        Map<Long, PlatformLegal.CompanyAdmin> ok = legal.companyAdmins(List.of(a, b));
        assertThat(ok).containsOnlyKeys(a.companyId());
        assertThat(ok.get(a.companyId()).name()).isEqualTo("Jasur Toshmatov");
        assertThat(ok.get(a.companyId()).lastLoginAt()).isNotNull();

        Map<Long, PlatformLegal.CompanyAdmin> mixed = legal.companyAdmins(List.of(broken, a, b));
        assertThat(mixed).isEqualTo(ok);
        assertThat(legal.companyAdmins(List.of())).isEmpty();

        mvc.perform(get("/api/platform/legal/" + id + "/not-accepted").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.companyId == " + a.companyId() + ")].adminName").value(contains("Jasur Toshmatov")))
                .andExpect(jsonPath("$[?(@.companyId == " + brokenId + ")].companyId").value(contains((int) brokenId)))
                .andExpect(jsonPath("$[?(@.companyId == " + brokenId + ")].adminName").value(everyItem(nullValue())));
    }

    /**
     * SA6-6b keyin: ustada qabul (yoki «kompaniya yaratildi» auditi) yiqilsa — kompaniya ham yaratilmaydi: sxema, yozuv, qabul va audit
     * qolmaydi (yarim holat yoʻq).
     */
    @Test
    void onboardingFailureRollsBackCompany() throws Exception {
        staff("sa-lg-egasi", "OWNER");
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-lg-egasi'").query(Long.class).single();
        long current = doc(account, "1.1", today().minusDays(5));
        String name = "Usta yiqildi " + UUID.randomUUID().toString().substring(0, 8);
        java.util.concurrent.atomic.AtomicLong companyId = new java.util.concurrent.atomic.AtomicLong();

        // birinchi qabul yoziladi, ikkinchisi (yoʻq versiya) — tashqi kalit xatosi: audit ham, birinchi qabul ham orqaga qaytadi
        assertThatThrownBy(() -> provisioner.create(name, null, CompanyProvisioner.Industry.PHARMA, "Direktor", account, "START", 14, c -> {
            companyId.set(c.companyId());
            legal.acceptOnboarding(new Tenant(c.companyId(), c.schema()), c.directorLogin(), List.of(current, 999_999_999L), account,
                    "127.0.0.1", "SinovBrauzer/1.0",
                    () -> admins.audit(account, "platform.companyCreate", c.companyId(), Map.of("name", name), "127.0.0.1"));
        })).isInstanceOf(RuntimeException.class);

        long cid = companyId.get();
        assertThat(cid).isPositive();
        assertThat(jdbc.sql("SELECT count(*) FROM platform.company WHERE id = :c OR name = :n").param("c", cid).param("n", name)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM information_schema.schemata WHERE schema_name = :s").param("s", Tenant.schemaFor(cid))
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM platform.legal_acceptance WHERE company_id = :c").param("c", cid).query(Long.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.companyCreate' AND company_id = :c")
                .param("c", cid).query(Long.class).single()).isZero();
        tenants.invalidate();
    }

    /** SA6-6b: PDF — Egasi (oʻzbekcha / ruscha), Sotuv (ustada), ERP foydalanuvchisi (oʻz tilida); ruxsatsiz — 403, yoʻq versiya — 404. */
    @Test
    void pdfDownload() throws Exception {
        Tenant a = company();
        Cookie accountant = cookie(login(employee(a, "ACCOUNTANT")).andExpect(status().isOk()).andReturn());
        Cookie sales = staff("sa-lg-sotuv", "SALES");
        Cookie support = staff("sa-lg-yordam", "SUPPORT");
        Cookie owner = staff("sa-lg-egasi", "OWNER");
        long id = id(publish(owner, "OFFER", "2.2", today().plusDays(30)));

        MvcResult r = mvc.perform(get("/api/platform/legal/" + id + "/pdf").cookie(owner)).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string("Content-Disposition", containsString("oferta-2.2.pdf"))).andReturn();
        assertThat(new String(r.getResponse().getContentAsByteArray(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        mvc.perform(get("/api/platform/legal/" + id + "/pdf").param("lang", "ru").cookie(owner)).andExpect(status().isOk());
        // SA6-6b keyin: eʼlon qilingan versiya PDF i keshdan — takror soʻrov qayta yasamaydi, til — alohida yozuv
        int cached = legal.pdfCached();
        byte[] again = mvc.perform(get("/api/platform/legal/" + id + "/pdf").cookie(owner)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray();
        mvc.perform(get("/api/platform/legal/" + id + "/pdf").param("lang", "ru").cookie(owner)).andExpect(status().isOk());
        assertThat(legal.pdfCached()).isEqualTo(cached);
        assertThat(again).isEqualTo(r.getResponse().getContentAsByteArray());
        // Sotuv — ustada mijozni tanishtirish uchun ochadi; Qoʻllab-quvvatlash — yopiq
        mvc.perform(get("/api/platform/legal/" + id + "/pdf").cookie(sales)).andExpect(status().isOk());
        mvc.perform(get("/api/platform/legal/" + id + "/pdf").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/legal/current").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/legal/999999999/pdf").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/legal/" + id + "/pdf").cookie(accountant)).andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF));
    }

    private ResultActions draftCreate(Cookie c, String json) throws Exception {
        return mvc.perform(post("/api/platform/legal/drafts").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions draftUpdate(Cookie c, long id, String json) throws Exception {
        return mvc.perform(put("/api/platform/legal/drafts/" + id).with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions createCompany(Cookie c, String tin, List<Long> legal) throws Exception {
        return mvc.perform(post("/api/platform/companies").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Usta " + tin + "\",\"tin\":\"" + tin + "\",\"industry\":\"PHARMA\",\"directorName\":\"Direktor\","
                        + "\"tariff\":\"START\",\"trialDays\":14" + (legal == null ? "" : ",\"legalAccepted\":" + legal) + "}"));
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
