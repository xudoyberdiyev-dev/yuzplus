package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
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
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA0-5: super admin — faqat egasi (sozlamadagi login), parol + telefon ilovasi kodi (birinchi marta ulash), kompaniyalar
 * roʻyxati, yangi kompaniya, toʻxtatish (1-kompaniya — yoʻq); oddiy xodim va 2FA siz — yoʻq; kompaniya ichki API’si — yoʻq.
 */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformAdminIT {

    private static final String PASSWORD = "Egasi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Tenants tenants;

    @Test
    void ownerWith2faManagesCompaniesOnly() throws Exception {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT 'sa-egasi', 'Egasi', id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("h", encoder.encode(PASSWORD)).update();
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT 'sa-xodim', 'Xodim', id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("h", encoder.encode(PASSWORD)).update();

        // oddiy xodim (hatto Direktor) — super admin emas; 2FA siz — kirish yoʻq
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("sa-xodim", PASSWORD, null))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("sa-egasi", "notogri-parol-1", null))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/platform/companies")).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/platform/audit")).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/platform/companies/1")).andExpect(status().is4xxClientError());

        // birinchi kirish — ilovani ulash
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(body("sa-egasi", PASSWORD, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SETUP"))
                .andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        assertThat((String) JsonPath.read(setup.getResponse().getContentAsString(), "$.otpauthUri")).startsWith("otpauth://totp/");
        Cookie pending = cookie(setup);
        mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(pending).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"000000\"}")).andExpect(status().isUnauthorized());
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(pending).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + now(secret) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK"))
                .andReturn();
        Cookie admin = cookie(ok);
        assertThat(jdbc.sql("SELECT totp_secret FROM platform.account WHERE login = 'sa-egasi'").query(String.class).single())
                .startsWith("v1:").doesNotContain(secret);

        mvc.perform(get("/api/platform/me").cookie(admin))
                .andExpect(jsonPath("$.login").value("sa-egasi"))
                .andExpect(jsonPath("$.fullName").doesNotExist());
        jdbc.sql("""
                        UPDATE platform.platform_admin SET full_name = 'Dilshod Karimov'
                         WHERE account_id = (SELECT id FROM platform.account WHERE login = 'sa-egasi')""")
                .update();
        mvc.perform(get("/api/platform/me").cookie(admin))
                .andExpect(jsonPath("$.login").value("sa-egasi"))
                .andExpect(jsonPath("$.fullName").value("Dilshod Karimov"));
        mvc.perform(get("/api/platform/companies").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secondLayer").value(false))
                .andExpect(jsonPath("$.companies[0].id").value(1));
        // super admin sessiyasi — kompaniya ichki maʼlumotiga kira olmaydi
        mvc.perform(get("/api/employees").cookie(admin)).andExpect(status().isUnauthorized());

        MvcResult created = mvc.perform(post("/api/platform/companies").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Sinov MChJ\",\"tin\":\"305000111\",\"industry\":\"PHARMA\",\"directorName\":\"Sinov Direktor\"}"))
                .andExpect(status().isOk())
                .andReturn();
        long id = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.id")).longValue();
        try {
            assertThat((String) JsonPath.read(created.getResponse().getContentAsString(), "$.temporaryPassword")).hasSizeGreaterThanOrEqualTo(12);
            mvc.perform(post("/api/platform/companies/" + id + "/status").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"SUSPENDED\"}")).andExpect(status().isOk());
            assertThat(jdbc.sql("SELECT status FROM platform.company WHERE id = :c").param("c", id).query(String.class).single())
                    .isEqualTo("SUSPENDED");
            // kompaniya kartasi — umumiy holat (filiallar «xona»dan), platforma amallari; savdo/qarz yoʻq
            mvc.perform(get("/api/platform/companies/" + id).cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.company.name").value("Sinov MChJ"))
                    .andExpect(jsonPath("$.company.status").value("SUSPENDED"))
                    .andExpect(jsonPath("$.schema").value(uz.yuzplus.shared.tenant.Tenant.schemaFor(id)))
                    .andExpect(jsonPath("$.createdBy").value("sa-egasi"))
                    .andExpect(jsonPath("$.branches").isNumber())
                    .andExpect(jsonPath("$.recentAudit[0].action").value("platform.companyStatus"))
                    .andExpect(jsonPath("$.recentAudit[0].details").value("status=SUSPENDED"));
            mvc.perform(get("/api/platform/companies/999999").cookie(admin)).andExpect(status().isNotFound());
            // KS1: modullar — standart (farmatsevtika) hammasi yoqiq, «tez orada» oʻchiq va yoqilmaydi; oʻzgarish auditda
            mvc.perform(get("/api/platform/companies/" + id + "/modules").cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.key == 'mod_marking')].enabled").value(org.hamcrest.Matchers.contains(true)))
                    .andExpect(jsonPath("$[?(@.key == 'mod_tara')].enabled").value(org.hamcrest.Matchers.contains(false)))
                    .andExpect(jsonPath("$[?(@.key == 'mod_tara')].available").value(org.hamcrest.Matchers.contains(false)));
            mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_tara").with(csrf()).cookie(admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("module.soon"));
            mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_nomalum").with(csrf()).cookie(admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                    .andExpect(status().isNotFound());
            mvc.perform(put("/api/platform/companies/999999/modules/mod_marking").with(csrf()).cookie(admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isNotFound());
            mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_marking").with(csrf()).cookie(admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.key == 'mod_marking')].enabled").value(org.hamcrest.Matchers.contains(false)))
                    .andExpect(jsonPath("$[?(@.key == 'mod_batch_expiry')].enabled").value(org.hamcrest.Matchers.contains(true)));
            assertThat(uz.yuzplus.shared.tenant.TenantContext.callAs(new uz.yuzplus.shared.tenant.Tenant(id,
                    uz.yuzplus.shared.tenant.Tenant.schemaFor(id)), () -> jdbc.sql("SELECT enabled FROM company_feature WHERE key = 'mod_marking'")
                    .query(Boolean.class).single())).isFalse();
            // 1-kompaniyaga taʼsir qilmaydi
            mvc.perform(get("/api/platform/companies/1/modules").cookie(admin))
                    .andExpect(jsonPath("$[?(@.key == 'mod_marking')].enabled").value(org.hamcrest.Matchers.contains(true)));
            mvc.perform(get("/api/platform/audit?companyId=" + id).cookie(admin))
                    .andExpect(jsonPath("$.items[0].action").value("platform.companyModule"))
                    .andExpect(jsonPath("$.items[0].details").value("enabled=false, module=mod_marking"));
            // oddiy kompaniya xodimi / sessiyasiz — modullarni oʻzgartira olmaydi
            mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_marking").with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                    .andExpect(status().is4xxClientError());
            // KS3: atama — avtomatik (farmatsevtika → «dori»), oʻrnatish, nomaʼlum qiymat, avtomatikka qaytish
            mvc.perform(get("/api/platform/companies/" + id + "/term").cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.term").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.effective").value("dori"));
            mvc.perform(put("/api/platform/companies/" + id + "/term").with(csrf()).cookie(admin)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"term\":\"mahsulot\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.term").value("mahsulot"))
                    .andExpect(jsonPath("$.effective").value("mahsulot"));
            mvc.perform(get("/api/platform/audit?companyId=" + id).cookie(admin))
                    .andExpect(jsonPath("$.items[0].action").value("platform.companyTerm"));
            mvc.perform(put("/api/platform/companies/" + id + "/term").with(csrf()).cookie(admin)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"term\":\"dorixona\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("company.termUnknown"));
            mvc.perform(put("/api/platform/companies/" + id + "/modules/mod_pharma").with(csrf()).cookie(admin)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/platform/companies/" + id + "/term").with(csrf()).cookie(admin)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"term\":null}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.term").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.effective").value("tovar"));
            mvc.perform(get("/api/platform/companies/1").cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.schema").value("public"))
                    .andExpect(jsonPath("$.branches").isNumber());
            // platforma auditi — yangidan eskiga, sahifalash
            MvcResult page = mvc.perform(get("/api/platform/audit?limit=2").cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(2))
                    .andExpect(jsonPath("$.items[0].actor").value("sa-egasi"))
                    .andExpect(jsonPath("$.nextBeforeId").isNumber())
                    .andReturn();
            long before = ((Number) JsonPath.read(page.getResponse().getContentAsString(), "$.nextBeforeId")).longValue();
            long first = ((Number) JsonPath.read(page.getResponse().getContentAsString(), "$.items[0].id")).longValue();
            assertThat(first).isGreaterThan(before);
            mvc.perform(get("/api/platform/audit?limit=2&beforeId=" + before).cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(org.hamcrest.Matchers.lessThan((int) before)));
            mvc.perform(get("/api/platform/audit?companyId=" + id).cookie(admin))
                    .andExpect(jsonPath("$.items[?(@.companyId != " + id + ")]").isEmpty());

            mvc.perform(post("/api/platform/companies/1/status").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"SUSPENDED\"}")).andExpect(status().isConflict());
            assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action IN ('platform.companyCreate', 'platform.companyStatus')")
                    .query(Long.class).single()).isGreaterThanOrEqualTo(2);

            // SA1-1: rol ruxsatlari — har soʻrovda bazadan (Qoʻllab-quvvatlash: koʻradi, qoʻsha/toʻxtata/auditni koʻra olmaydi)
            jdbc.sql("UPDATE platform.platform_admin SET role = 'SUPPORT' WHERE account_id = (SELECT id FROM platform.account WHERE login = 'sa-egasi')")
                    .update();
            try {
                mvc.perform(get("/api/platform/companies").cookie(admin)).andExpect(status().isOk());
                mvc.perform(get("/api/platform/me").cookie(admin)).andExpect(status().isOk());
                mvc.perform(get("/api/platform/audit").cookie(admin)).andExpect(status().isForbidden());
                mvc.perform(post("/api/platform/companies/" + id + "/status").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACTIVE\"}")).andExpect(status().isForbidden());
                mvc.perform(post("/api/platform/companies").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Rad MChJ\",\"tin\":\"305000112\",\"industry\":\"PHARMA\",\"directorName\":\"Rad\"}"))
                        .andExpect(status().isForbidden());
                assertThat(jdbc.sql("SELECT status FROM platform.company WHERE id = :c").param("c", id).query(String.class).single())
                        .isEqualTo("SUSPENDED");
            } finally {
                jdbc.sql("UPDATE platform.platform_admin SET role = 'OWNER' WHERE account_id = (SELECT id FROM platform.account WHERE login = 'sa-egasi')")
                        .update();
            }

            // SA2-4: kartadan faollashtirish — sabab auditga yoziladi (tafsilot kalit boʻyicha tartiblangan)
            mvc.perform(post("/api/platform/companies/" + id + "/status").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"ACTIVE\",\"reason\":\" Toʻlov qabul qilindi \"}")).andExpect(status().isOk());
            mvc.perform(get("/api/platform/companies/" + id).cookie(admin))
                    .andExpect(jsonPath("$.company.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.recentAudit[0].details").value("reason=Toʻlov qabul qilindi, status=ACTIVE"));
            // TAB va yangi qatorli sabab — audit JSON’i buzilmaydi (500 emas), holat va audit birga saqlanadi
            mvc.perform(post("/api/platform/companies/" + id + "/status").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"SUSPENDED\",\"reason\":\"Toʻlov\\tyoʻq\\nqarz \\\"katta\\\"\"}")).andExpect(status().isOk());
            assertThat(jdbc.sql("""
                            SELECT details->>'reason' FROM platform.platform_audit
                            WHERE company_id = :c AND action = 'platform.companyStatus' ORDER BY id DESC LIMIT 1""")
                    .param("c", id).query(String.class).single()).isEqualTo("Toʻlov\tyoʻq\nqarz \"katta\"");
            assertThat(jdbc.sql("SELECT status FROM platform.company WHERE id = :c").param("c", id).query(String.class).single())
                    .isEqualTo("SUSPENDED");

            // chiqish — boshqa soʻrov yoʻq; qayta kirish — kod bilan
            mvc.perform(post("/api/platform/logout").with(csrf()).cookie(admin)).andExpect(status().isNoContent());
            mvc.perform(get("/api/platform/companies").cookie(admin)).andExpect(status().is4xxClientError());
            mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(body("sa-egasi", PASSWORD, "000000"))).andExpect(status().isUnauthorized());
            mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content(body("sa-egasi", PASSWORD, now(secret)))).andExpect(jsonPath("$.status").value("OK"));
        } finally {
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", id).update();
            jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", id).update();
            jdbc.sql("DROP SCHEMA IF EXISTS " + uz.yuzplus.shared.tenant.Tenant.schemaFor(id) + " CASCADE").update();
            tenants.invalidate();
        }
    }

    private static String now(String secret) {
        return TotpCodes.next(secret);
    }

    private static String body(String login, String password, String code) {
        return "{\"login\":\"" + login + "\",\"password\":\"" + password + "\"" + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}";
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
