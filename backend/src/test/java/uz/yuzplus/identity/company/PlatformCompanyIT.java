package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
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
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA2-1: tariflar (narx — faqat «tariffs.view»), yangi kompaniya tarif va sinov kuni bilan, STIR takrorlanmaydi, tarifda yoʻq modul yoqilmaydi,
 * tarifni pasaytirishda ortiqcha modullar oʻchadi, sinov jami ≤ 30 kun; roʻyxatda tarif, sinov tugashi, filial/ombor soni.
 */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-co-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformCompanyIT {

    private static final String PASSWORD = "Egasi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Test
    void tariffsTrialAndModules() throws Exception {
        employee("sa-co-egasi");
        employee("sa-co-yordam");
        Cookie owner = enroll("sa-co-egasi");
        long supportId = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-co-yordam'").query(Long.class).single();
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT') ON CONFLICT DO NOTHING")
                .param("a", supportId).update();
        Cookie support = enroll("sa-co-yordam");
        employee("sa-co-hisob");
        long accountantId = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-co-hisob'").query(Long.class).single();
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'ACCOUNTANT') ON CONFLICT DO NOTHING")
                .param("a", accountantId).update();
        Cookie accountant = enroll("sa-co-hisob");

        mvc.perform(get("/api/platform/tariffs").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("START"))
                .andExpect(jsonPath("$[0].price").value("750000.00"))
                .andExpect(jsonPath("$[0].maxWarehouses").value(1))
                .andExpect(jsonPath("$[1].modules").value(hasItem("mod_marking")));
        // Qoʻllab-quvvatlash — tariflar roʻyxati yoʻq (SA1: tariffs.view yoʻq); tarifni oʻzgartira olmaydi
        mvc.perform(get("/api/platform/tariffs").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/tariffs").cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].price").value("750000.00"))
                .andExpect(jsonPath("$[0].maxUsers").value(10));

        String tin = String.valueOf(300000000L + (System.nanoTime() % 99999999L));
        mvc.perform(post("/api/platform/companies").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(company("Tarif A", tin, "START", 40))).andExpect(status().isBadRequest());
        MvcResult made = mvc.perform(post("/api/platform/companies").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(company("Tarif A", tin, "START", 14)))
                .andExpect(status().isOk()).andReturn();
        long id = ((Number) JsonPath.read(made.getResponse().getContentAsString(), "$.id")).longValue();
        // bir STIR bilan ikkinchi kompaniya — yoʻq
        mvc.perform(post("/api/platform/companies").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(company("Tarif B", tin, "START", 14))).andExpect(status().isConflict());

        // Start — markirovka va haydovchi ilovasi tarifda yoʻq: soha shablonida boʻlsa ham oʻchiq, yoqib boʻlmaydi
        mvc.perform(get("/api/platform/companies/" + id + "/modules").cookie(owner))
                .andExpect(jsonPath("$[?(@.key == 'mod_marking')].enabled").value(contains(false)))
                .andExpect(jsonPath("$[?(@.key == 'mod_marking')].inTariff").value(contains(false)))
                .andExpect(jsonPath("$[?(@.key == 'mod_pharma')].enabled").value(contains(true)));
        mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_marking").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")).andExpect(status().isConflict());

        mvc.perform(get("/api/platform/companies").cookie(owner))
                .andExpect(jsonPath("$.companies[?(@.id == " + id + ")].tariff").value(contains("START")))
                .andExpect(jsonPath("$.companies[?(@.id == " + id + ")].branches").value(contains(0)))
                .andExpect(jsonPath("$.companies[?(@.id == " + id + ")].warehouses").value(contains(0)))
                .andExpect(jsonPath("$.companies[?(@.id == 1)].tariff").value(contains("CORPORATE")));
        Instant created = jdbc.sql("SELECT created_at FROM platform.company WHERE id = :c").param("c", id)
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).single();

        // sinov: 14 + 10 = 24 ✓; yana 10 → 34 > 30 ✗; 6 → 30 ✓; Qoʻllab-quvvatlash — yoʻq
        mvc.perform(post("/api/platform/companies/" + id + "/trial").with(csrf()).cookie(support).contentType(MediaType.APPLICATION_JSON)
                .content(trial(5))).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/companies/" + id + "/trial").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(trial(10))).andExpect(status().isOk());
        mvc.perform(post("/api/platform/companies/" + id + "/trial").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(trial(10))).andExpect(status().isConflict());
        MvcResult last = mvc.perform(post("/api/platform/companies/" + id + "/trial").with(csrf()).cookie(owner)
                        .contentType(MediaType.APPLICATION_JSON).content(trial(6)))
                .andExpect(status().isOk()).andReturn();
        Instant ends = Instant.parse(JsonPath.read(last.getResponse().getContentAsString(), "$.trialEndsAt"));
        assertThat(Duration.between(created, ends).toDays()).isEqualTo(30);

        // tarif: Qoʻllab-quvvatlash — yoʻq; sababsiz — yoʻq; Biznes → markirovka yoqiladi; Start ga qaytish → oʻchadi
        mvc.perform(put("/api/platform/companies/" + id + "/tariff").with(csrf()).cookie(support).contentType(MediaType.APPLICATION_JSON)
                .content(tariff("BUSINESS", "sinov"))).andExpect(status().isForbidden());
        mvc.perform(put("/api/platform/companies/" + id + "/tariff").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(tariff("BUSINESS", " "))).andExpect(status().isBadRequest());
        mvc.perform(put("/api/platform/companies/" + id + "/tariff").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(tariff("NOPE", "sinov"))).andExpect(status().isBadRequest());
        mvc.perform(put("/api/platform/companies/" + id + "/tariff").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(tariff("BUSINESS", "mijoz markirovka soʻradi")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tariff").value("BUSINESS"));
        mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_marking").with(csrf()).cookie(owner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")).andExpect(status().isOk());
        mvc.perform(put("/api/platform/companies/" + id + "/tariff").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(tariff("START", "arzonroq tarif")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.disabledModules").value(hasItem("mod_marking")));
        mvc.perform(get("/api/platform/companies/" + id + "/modules").cookie(owner))
                .andExpect(jsonPath("$[?(@.key == 'mod_marking')].enabled").value(contains(false)));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.platform_audit WHERE company_id = :c AND action IN ('platform.companyTariff', 'platform.companyTrial')""")
                .param("c", id).query(Long.class).single()).isEqualTo(4);

        // SA2-3: Excel eksport — faqat companies.export (Qoʻllab-quvvatlashda yoʻq); roʻyxat filtrlari bilan, auditga yoziladi
        mvc.perform(get("/api/platform/companies/export").param("q", tin).cookie(support)).andExpect(status().isForbidden());
        MvcResult xlsx = mvc.perform(get("/api/platform/companies/export").param("q", tin).param("tariff", "START").cookie(accountant))
                .andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx.getResponse().getContentAsByteArray()))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("Kompaniya");
            assertThat(sheet.getLastRowNum()).isEqualTo(1);
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("Tarif A");
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo(tin);
        }
        MvcResult none = mvc.perform(get("/api/platform/companies/export").param("q", tin).param("status", "SUSPENDED").cookie(owner))
                .andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(none.getResponse().getContentAsByteArray()))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isZero();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.companiesExport' AND details->>'q' = :q")
                .param("q", tin).query(Long.class).single()).isEqualTo(2);
    }

    /** SA-KARKAS: roʻyxatni serverda saralash (whitelist), tariflarda faol/sinov soni, «Platforma holati» (system.health, sirlarsiz). */
    @Test
    void sortTariffCountsAndHealth() throws Exception {
        employee("sa-co-egasi");
        employee("sa-co-yordam");
        employee("sa-co-hisob");
        Cookie owner = enroll("sa-co-egasi");
        for (String[] r : new String[][] {{"sa-co-yordam", "SUPPORT"}, {"sa-co-hisob", "ACCOUNTANT"}}) {
            jdbc.sql("""
                    INSERT INTO platform.platform_admin (account_id, role) SELECT id, :r FROM platform.account WHERE login = :l
                    ON CONFLICT DO NOTHING""").param("l", r[0]).param("r", r[1]).update();
        }
        Cookie support = enroll("sa-co-yordam");
        Cookie accountant = enroll("sa-co-hisob");
        for (String n : new String[] {"Saralash Alfa", "saralash beta"}) {
            String tin = String.valueOf(400000000L + (System.nanoTime() % 99999999L));
            mvc.perform(post("/api/platform/companies").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                    .content(company(n, tin, "START", 14))).andExpect(status().isOk());
        }

        // saralash: nom boʻyicha (katta-kichik harf farqsiz), teskari; nomaʼlum ustun/yoʻnalish — 400 (SQL’ga hech narsa qoʻshilmaydi)
        java.util.List<String> asc = JsonPath.read(mvc.perform(get("/api/platform/companies").param("sort", "name").cookie(owner))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.companies[*].name");
        java.util.List<String> desc = JsonPath.read(mvc.perform(get("/api/platform/companies").param("sort", "name").param("dir", "desc")
                .cookie(owner)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.companies[*].name");
        java.util.Comparator<String> lower = java.util.Comparator.comparing(x -> x.toLowerCase(java.util.Locale.ROOT));
        assertThat(asc).isSortedAccordingTo(lower);
        assertThat(desc).isSortedAccordingTo(lower.reversed());
        assertThat(asc.indexOf("Saralash Alfa")).isLessThan(asc.indexOf("saralash beta"));
        mvc.perform(get("/api/platform/companies").param("sort", "users").param("dir", "desc").cookie(owner)).andExpect(status().isOk());
        mvc.perform(get("/api/platform/companies").param("sort", "schema_name").cookie(owner)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/platform/companies").param("sort", "name").param("dir", "1;DROP").cookie(owner))
                .andExpect(status().isBadRequest());

        // tariflar: faol va sinovdagi kompaniyalar soni (yangilari — sinovda)
        mvc.perform(get("/api/platform/tariffs").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("START"))
                .andExpect(jsonPath("$[0].trialCompanies").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$[0].activeCompanies").isNumber());

        // platforma holati: faqat system.health (Egasi, Qoʻllab-quvvatlash); Buxgalterda yoʻq.
        // Sanoq — SUM(occurrences) (HealthAlerts/SystemErrors bilan bir xil): birlashtirilgan yozuv (4) + oddiy (1) = 5, qatorlar soni (2) emas
        // aralash guruh: bir xil xato ham kompaniya, ham platforma (kompaniyasiz) jurnalida — platforma qismi alohida sanaladi
        try {
            jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/sinov-holat', 'java.lang.IllegalStateException', 'x')")
                    .update();
            jdbc.sql("""
                    INSERT INTO system_error (method, path, exception, message, anonymous, occurrences)
                    VALUES ('GET', '/api/sinov-holat', 'java.lang.IllegalStateException', 'x', true, 4)""").update();
            jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/sinov-aralash', 'java.lang.IllegalStateException', 'x')")
                    .update();
            TenantContext.runPlatform(() -> jdbc.sql("""
                    INSERT INTO platform.system_error (method, path, exception, message, anonymous, occurrences)
                    VALUES ('POST', '/api/sinov-platforma', 'java.lang.IllegalArgumentException', 'x', true, 3)""").update());
            TenantContext.runPlatform(() -> jdbc.sql("""
                    INSERT INTO platform.system_error (method, path, exception, message) VALUES
                        ('GET', '/api/sinov-aralash', 'java.lang.IllegalStateException', 'x'),
                        ('GET', '/api/sinov-aralash', 'java.lang.IllegalStateException', 'x')""").update());
            mvc.perform(get("/api/platform/health").cookie(accountant)).andExpect(status().isForbidden());
            // errors24h ≥ 5 (sinov-holat) + 3 (sinov-platforma) + 3 (sinov-aralash) = 11
            MvcResult health = mvc.perform(get("/api/platform/health").cookie(support))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.databaseOk").value(true))
                    .andExpect(jsonPath("$.platformMigration").isString())
                    .andExpect(jsonPath("$.companyMigration").isString())
                    .andExpect(jsonPath("$.companiesBehind").isNumber())
                    .andExpect(jsonPath("$.failedMigrations").value(0))
                    .andExpect(jsonPath("$.errors24h").value(org.hamcrest.Matchers.greaterThanOrEqualTo(11)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-holat')].exception").value(contains("IllegalStateException")))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-holat')].companyId").value(contains(1)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-holat')].count").value(contains(5)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-holat')].platformCount").value(contains(0)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'POST /api/sinov-platforma')].count").value(contains(3)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'POST /api/sinov-platforma')].platformCount").value(contains(3)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-aralash')].count").value(contains(3)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-aralash')].companies").value(contains(1)))
                    .andExpect(jsonPath("$.errors[?(@.path == 'GET /api/sinov-aralash')].platformCount").value(contains(2)))
                    .andReturn();
            String body = health.getResponse().getContentAsString();
            assertThat(body).doesNotContain("jdbc:").doesNotContain("password").doesNotContain("localhost").doesNotContain("schema");

            // 30 soniyalik kesh: yangi xato qoʻshilsa ham ikkinchi chaqiruv — oʻsha javob (sxemalar qayta aylanilmaydi)
            jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/sinov-kesh/42', 'java.lang.IllegalStateException', 'x')")
                    .update();
            String again = mvc.perform(get("/api/platform/health").cookie(owner)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(again).isEqualTo(body).doesNotContain("sinov-kesh");
        } finally {
            jdbc.sql("DELETE FROM system_error WHERE path IN ('/api/sinov-holat', '/api/sinov-aralash', '/api/sinov-kesh/42')").update();
            TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.system_error WHERE path IN ('/api/sinov-platforma', '/api/sinov-aralash')")
                    .update());
        }
    }

    private static String company(String name, String tin, String tariff, int days) {
        return "{\"name\":\"" + name + "\",\"tin\":\"" + tin + "\",\"industry\":\"PHARMA\",\"directorName\":\"Direktor\",\"tariff\":\"" + tariff
                + "\",\"trialDays\":" + days + "}";
    }

    private static String trial(int days) {
        return "{\"days\":" + days + ",\"reason\":\"mijoz soʻradi\"}";
    }

    private static String tariff(String code, String reason) {
        return "{\"tariff\":\"" + code + "\",\"reason\":\"" + reason + "\"}";
    }

    private void employee(String login) {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
    }

    /** Seanslar test metodlari orasida qayta ishlatiladi (bir xil TOTP kodi bilan qayta ulash rad etiladi). */
    private static final java.util.Map<String, Cookie> SESSIONS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Birinchi kirish: ilovani ulash (SETUP → tasdiqlash). */
    private Cookie enroll(String login) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        Cookie made = enrollNew(login);
        SESSIONS.put(login, made);
        return made;
    }

    private Cookie enrollNew(String login) throws Exception {
        // ilovani ulashga bir martalik ruxsat (Egasi 2FA’ni qayta oʻrnatgandek)
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", login).update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        String code = TotpCodes.next(secret);
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(ok);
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
