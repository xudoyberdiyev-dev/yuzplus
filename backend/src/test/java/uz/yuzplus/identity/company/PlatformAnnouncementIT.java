package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 * SA6-4: eʼlonlar — ruxsat (faqat {@code settings.manage}: ERP foydalanuvchisi va Sotuv — 403), kompaniyalar devori (tanlangan eʼlonni
 * boshqa kompaniya koʻrmaydi va id bilan yopa olmaydi — 404; toʻxtatilgan kompaniya koʻrmaydi), qoralama → eʼlon qilish → yakunlash →
 * oʻchirish, foydalanuvchi boʻyicha yopish, til (ru / uz-Cyrl), HTML oʻzgarmay (matn sifatida) qaytadi, har amal auditda (zanjirda).
 */
// Kontekst PlatformSupportIT / PlatformMessageIT bilan bir xil (xuddi shu xususiyatlar) — kontekst keshi oshib ketmasin.
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ms-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformAnnouncementIT {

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
    PlatformAnnouncements announcements;

    private final List<Tenant> created = new ArrayList<>();
    private final List<Long> made = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long id : made) {
            jdbc.sql("DELETE FROM platform.announcement_dismissal WHERE announcement_id = :a").param("a", id).update();
            jdbc.sql("DELETE FROM platform.announcement_company WHERE announcement_id = :a").param("a", id).update();
            jdbc.sql("DELETE FROM platform.announcement WHERE id = :a").param("a", id).update();
        }
        made.clear();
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

    @Test
    void permissionsAndValidation() throws Exception {
        Tenant a = company("ACTIVE");
        Cookie ca = director(a);
        Cookie sales = staff("sa-an-sotuv", "SALES");
        Cookie owner = staff("sa-an-egasi", "OWNER");

        // ERP foydalanuvchisi va Sotuv — platforma eʼlonlari yopiq
        mvc.perform(get("/api/platform/announcements").cookie(ca)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/announcements").cookie(sales)).andExpect(status().isForbidden());
        create(sales, body("Sarlavha", "Matn", null, null, "ALL", List.of(), false, false)).andExpect(status().isForbidden());
        create(ca, body("Sarlavha", "Matn", null, null, "ALL", List.of(), false, false)).andExpect(status().isForbidden());
        // ERP endpointi platforma seansida ham faqat ERP xodimi uchun
        mvc.perform(get("/api/announcements")).andExpect(status().isUnauthorized());

        // tekshiruvlar
        create(owner, body("Sarlavha", "Matn", "Заголовок", null, "ALL", List.of(), false, false)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("announcement.ruPair"));
        create(owner, body(" ", "Matn", null, null, "ALL", List.of(), false, false)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("announcement.textRequired"));
        create(owner, body("Sarlavha", "Matn", null, null, "SELECTED", List.of(), false, false)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("announcement.companies"));
        create(owner, body("Sarlavha", "Matn", null, null, "SELECTED", List.of(999_999_999L), false, false)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("announcement.companies"));
        String past = "{\"titleLatn\":\"S\",\"bodyLatn\":\"M\",\"tone\":\"INFO\",\"dismissible\":true,\"audience\":\"ALL\",\"draft\":false,"
                + "\"endsAt\":\"" + Instant.now().minus(Duration.ofHours(1)) + "\"}";
        create(owner, past).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("announcement.period"));
        // juda uzun matn
        create(owner, body("S".repeat(PlatformAnnouncements.TITLE_MAX + 1), "Matn", null, null, "ALL", List.of(), false, false))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("announcement.tooLong"));
        create(owner, body("Sarlavha", "M".repeat(PlatformAnnouncements.BODY_MAX + 1), null, null, "ALL", List.of(), false, false))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("announcement.tooLong"));
        // 366 kundan uzun davr
        Instant from = Instant.now().plus(Duration.ofHours(1));
        create(owner, timed("S", from, from.plus(Duration.ofDays(367)))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("announcement.period"));
        // 501 kompaniya — oʻlcham birinchi tekshiriladi (sarlavha boʻsh boʻlsa ham «companies»)
        List<Long> many = new ArrayList<>();
        for (long i = 1; i <= PlatformAnnouncements.COMPANIES_MAX + 1; i++) {
            many.add(i);
        }
        create(owner, body(" ", "Matn", null, null, "SELECTED", many, false, false)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("announcement.companies"));
        assertThat(jdbc.sql("SELECT count(*) FROM platform.announcement WHERE title_latn IN ('Sarlavha', 'S', ' ') OR title_latn LIKE 'SSSS%'")
                .query(Long.class).single()).isZero();
    }

    @Test
    void cleanRemovesInvisibleFormatCharacters() {
        // U+202E (yoʻnalish almashtirish), U+200B (nol kenglik), U+0007 (boshqaruv) — olib tashlanadi; yangi qator qoladi
        assertThat(PlatformAnnouncements.clean("  Ser\u202Evis\u200B ishi\nertaga\u0007 ")).isEqualTo("Servis ishi\nertaga");
        assertThat(PlatformAnnouncements.clean("\u200B\u202E ")).isNull();
        assertThat(PlatformAnnouncements.clean(null)).isNull();
    }

    @Test
    void plannedAnnouncementHiddenUntilStartAndEndKeepsPeriod() throws Exception {
        Tenant a = company("ACTIVE");
        Cookie ca = director(a);
        Cookie owner = staff("sa-an-egasi", "OWNER");
        Instant starts = Instant.now().plus(Duration.ofDays(2)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant ends = starts.plus(Duration.ofDays(1));
        long planned = id(create(owner, timed("Rejali eʼlon", starts, ends)));

        // kelajakdagi boshlanish — ERP’da koʻrinmaydi, roʻyxatda PLANNED
        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) planned))));
        mvc.perform(get("/api/platform/announcements").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.announcements[?(@.id == " + planned + ")].status").value(hasItem("PLANNED")));
        // yopib ham boʻlmaydi (hali koʻrinmaydi)
        mvc.perform(post("/api/announcements/" + planned + "/dismiss").with(csrf()).cookie(ca)).andExpect(status().isNotFound());

        // PLANNED → yakunlash: davr oʻzgarmaydi, holat ENDED, ERP’da yoʻq; takror — 409
        mvc.perform(post("/api/platform/announcements/" + planned + "/end").with(csrf()).cookie(owner)).andExpect(status().isOk());
        record Period(Instant s, Instant e, boolean ended) {}
        Period p = jdbc.sql("SELECT starts_at, ends_at, ended_at IS NOT NULL FROM platform.announcement WHERE id = :a").param("a", planned)
                .query((rs, n) -> new Period(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2).toInstant(), rs.getBoolean(3))).single();
        assertThat(p.s()).isEqualTo(starts);
        assertThat(p.e()).isEqualTo(ends);
        assertThat(p.ended()).isTrue();
        mvc.perform(get("/api/platform/announcements").cookie(owner))
                .andExpect(jsonPath("$.announcements[?(@.id == " + planned + ")].status").value(hasItem("ENDED")));
        mvc.perform(post("/api/platform/announcements/" + planned + "/end").with(csrf()).cookie(owner)).andExpect(status().isConflict());
        // boshlanish vaqti kelgandek boʻlsa ham (vaqtni oʻtmishga surish) — yakunlangan eʼlon ERP’da koʻrinmaydi
        jdbc.sql("UPDATE platform.announcement SET starts_at = now() - interval '1 hour' WHERE id = :a").param("a", planned).update();
        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(jsonPath("$[*].id").value(not(hasItem((int) planned))));
    }

    @Test
    void companyWallLifecycleAndAudit() throws Exception {
        Tenant a = company("ACTIVE");
        Tenant b = company("TRIAL");
        Tenant off = company("ACTIVE");
        Cookie ca = director(a);
        Cookie ca2 = director(a);
        Cookie cb = director(b);
        Cookie owner = staff("sa-an-egasi", "OWNER");

        // tanlangan: faqat A
        long sel = id(create(owner, body("Faqat A uchun", "A kompaniyaga xabar", null, null, "SELECTED", List.of(a.companyId()), true, false)));
        // barcha: HTML matn sifatida saqlanadi va qaytadi
        String html = "<script>alert(1)</script><b>qalin</b>";
        long all = id(create(owner, body("Hammaga " + html, "Matn " + html, "Всем", "Текст для всех", "ALL", List.of(), true, false)));
        // yopib boʻlmaydigan
        long fixed = id(create(owner, body("Yopilmaydi", "Muhim xabar", null, null, "ALL", List.of(), false, false)));
        // qoralama — ERP’da koʻrinmaydi
        long draft = id(create(owner, body("Qoralama", "Hali emas", null, null, "ALL", List.of(), true, true)));
        // keyin toʻxtatiladigan kompaniya
        jdbc.sql("UPDATE platform.company SET status = 'SUSPENDED' WHERE id = :c").param("c", off.companyId()).update();

        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(hasItem((int) sel)))
                .andExpect(jsonPath("$[*].id").value(hasItem((int) all)))
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) draft))))
                .andExpect(jsonPath("$[?(@.id == " + all + ")].title").value(hasItem("Hammaga " + html)));
        // devor: B tanlangan eʼlonni koʻrmaydi va id bilan yopa olmaydi
        mvc.perform(get("/api/announcements").cookie(cb)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) sel))))
                .andExpect(jsonPath("$[*].id").value(hasItem((int) all)));
        mvc.perform(post("/api/announcements/" + sel + "/dismiss").with(csrf()).cookie(cb)).andExpect(status().isNotFound());
        mvc.perform(post("/api/announcements/" + draft + "/dismiss").with(csrf()).cookie(ca)).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.announcement_dismissal WHERE announcement_id = :a").param("a", sel)
                .query(Long.class).single()).isZero();
        // toʻxtatilgan kompaniya koʻrmaydi (kompaniya va xodim — xizmat orqali)
        assertThat(announcements.live(off.companyId(), 1L, Locale.forLanguageTag("uz-Latn"))).isEmpty();

        // til
        mvc.perform(get("/api/announcements").cookie(cb, new Cookie("YUZPLUS_LOCALE", "ru")))
                .andExpect(jsonPath("$[?(@.id == " + all + ")].title").value(hasItem("Всем")))
                .andExpect(jsonPath("$[?(@.id == " + fixed + ")].title").value(hasItem("Yopilmaydi")));
        mvc.perform(get("/api/announcements").cookie(cb, new Cookie("YUZPLUS_LOCALE", "uz-Cyrl")))
                .andExpect(jsonPath("$[?(@.id == " + fixed + ")].title").value(hasItem("Ёпилмайди")));

        // yopish — faqat shu foydalanuvchiga
        mvc.perform(post("/api/announcements/" + all + "/dismiss").with(csrf()).cookie(ca)).andExpect(status().isOk());
        mvc.perform(post("/api/announcements/" + all + "/dismiss").with(csrf()).cookie(ca)).andExpect(status().isOk());
        mvc.perform(post("/api/announcements/" + fixed + "/dismiss").with(csrf()).cookie(ca)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("announcement.notDismissible"));
        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(jsonPath("$[*].id").value(not(hasItem((int) all))))
                .andExpect(jsonPath("$[*].id").value(hasItem((int) fixed)));
        mvc.perform(get("/api/announcements").cookie(ca2)).andExpect(jsonPath("$[*].id").value(hasItem((int) all)));

        // roʻyxat: holatlar va qabul qiluvchilar
        mvc.perform(get("/api/platform/announcements").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.announcements[?(@.id == " + draft + ")].status").value(hasItem("DRAFT")))
                .andExpect(jsonPath("$.announcements[?(@.id == " + sel + ")].status").value(hasItem("ACTIVE")))
                .andExpect(jsonPath("$.announcements[?(@.id == " + sel + ")].recipients").value(hasItem(1)))
                .andExpect(jsonPath("$.announcements[?(@.id == " + sel + ")].companies[0].id").value(hasItem((int) a.companyId())));

        // qoralama → eʼlon qilish; ikkinchi marta — 409
        mvc.perform(post("/api/platform/announcements/" + draft + "/publish").with(csrf()).cookie(owner)).andExpect(status().isOk());
        mvc.perform(post("/api/platform/announcements/" + draft + "/publish").with(csrf()).cookie(owner)).andExpect(status().isConflict());
        mvc.perform(get("/api/announcements").cookie(cb)).andExpect(jsonPath("$[*].id").value(hasItem((int) draft)));
        // yakunlash → ERP’da yoʻq; takror — 409
        mvc.perform(post("/api/platform/announcements/" + draft + "/end").with(csrf()).cookie(owner)).andExpect(status().isOk());
        mvc.perform(post("/api/platform/announcements/" + draft + "/end").with(csrf()).cookie(owner)).andExpect(status().isConflict());
        mvc.perform(get("/api/announcements").cookie(cb)).andExpect(jsonPath("$[*].id").value(not(hasItem((int) draft))));
        // oʻchirish → roʻyxatda ham, ERP’da ham yoʻq
        mvc.perform(delete("/api/platform/announcements/" + sel).with(csrf()).cookie(owner)).andExpect(status().isOk());
        mvc.perform(delete("/api/platform/announcements/" + sel).with(csrf()).cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(jsonPath("$[*].id").value(not(hasItem((int) sel))));
        mvc.perform(get("/api/platform/announcements").cookie(owner))
                .andExpect(jsonPath("$.announcements[*].id").value(not(hasItem((int) sel))));

        // audit: har amal yozilgan va yaxlitlik zanjirida (xesh bazada)
        List<String> actions = jdbc.sql("""
                        SELECT action FROM platform.platform_audit WHERE details->>'announcement' IN (:ids) AND hash IS NOT NULL ORDER BY seq""")
                .param("ids", List.of(String.valueOf(sel), String.valueOf(draft))).query(String.class).list();
        assertThat(actions).containsExactly("platform.announcementCreate", "platform.announcementCreate", "platform.announcementPublish",
                "platform.announcementEnd", "platform.announcementDelete");
        mvc.perform(get("/api/platform/audit/integrity").cookie(owner)).andExpect(status().isOk());
    }

    // ===== yordamchi =====

    private static String body(String tl, String bl, String tr, String br, String audience, List<Long> companies, boolean dismissible,
            boolean draft) {
        StringBuilder sb = new StringBuilder("{\"titleLatn\":").append(q(tl)).append(",\"bodyLatn\":").append(q(bl))
                .append(",\"titleRu\":").append(q(tr)).append(",\"bodyRu\":").append(q(br))
                .append(",\"tone\":\"INFO\",\"dismissible\":").append(dismissible).append(",\"audience\":\"").append(audience)
                .append("\",\"companyIds\":").append(companies).append(",\"draft\":").append(draft)
                .append(",\"endsAt\":\"").append(Instant.now().plus(Duration.ofDays(3))).append("\"}");
        return sb.toString();
    }

    private static String timed(String title, Instant starts, Instant ends) {
        return "{\"titleLatn\":" + q(title) + ",\"bodyLatn\":\"Matn\",\"tone\":\"INFO\",\"dismissible\":true,\"audience\":\"ALL\","
                + "\"draft\":false,\"startsAt\":\"" + starts + "\",\"endsAt\":\"" + ends + "\"}";
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private ResultActions create(Cookie c, String json) throws Exception {
        return mvc.perform(post("/api/platform/announcements").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private long id(ResultActions r) throws Exception {
        MvcResult res = r.andExpect(status().isOk()).andReturn();
        long id = ((Number) JsonPath.read(res.getResponse().getContentAsString(), "$.id")).longValue();
        made.add(id);
        return id;
    }

    private long account(String login) {
        return jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
    }

    private Tenant company(String status) {
        long id = 9_500_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, :st)")
                .param("i", id).param("n", "Eʼlon " + id).param("s", t.schema()).param("st", status).update();
        jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        TenantContext.runAs(t, () -> jdbc.sql("INSERT INTO company (name) VALUES ('Eʼlon')").update());
        created.add(t);
        return t;
    }

    private Cookie director(Tenant t) throws Exception {
        String login = "an-d" + UUID.randomUUID().toString().substring(0, 8);
        TenantContext.runAs(t, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Rustam Xolmatov', id, :h, false FROM role WHERE code = 'DIRECTOR'""")
                .param("l", login).param("h", encoder.encode(PASSWORD)).update());
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(r);
    }

    /** Platforma xodimi (1-kompaniya ERP hisobi → platform.account), rol, 2FA ulash (PlatformSupportIT dagidek). */
    private Cookie staff(String login, String role) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                .param("a", account(login)).param("r", role).update();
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
