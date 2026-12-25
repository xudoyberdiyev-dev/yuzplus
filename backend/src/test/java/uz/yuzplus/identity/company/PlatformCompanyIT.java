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

    /** Birinchi kirish: ilovani ulash (SETUP → tasdiqlash). */
    private Cookie enroll(String login) throws Exception {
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
