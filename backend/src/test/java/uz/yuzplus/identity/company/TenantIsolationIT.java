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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA0-4 izolyatsiya (reja 6-boʻlim, eng muhim): yangi kompaniya (B) yaratiladi; 1-kompaniyada (A) noyob belgili xodimlar.
 * B Direktori sessiyasi bilan OpenAPI dagi BARCHA parametrsiz GET soʻrovlar chaqiriladi — javobda A belgisi hech qachon
 * boʻlmasligi kerak; A xodimining id si bilan B dan soʻrov — topilmaydi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TenantIsolationIT {

    private static final Logger log = LoggerFactory.getLogger(TenantIsolationIT.class);
    private static final String PASSWORD = "Yangi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    CompanyProvisioner provisioner;

    @Autowired
    Tenants tenants;

    @Test
    void industryTemplateSetsModules() {
        // KS2: oziq-ovqat shabloni — farmatsevtika moduli oʻchiq, qolgan tayyor modullar yoqiq
        CompanyProvisioner.Created f = provisioner.create("FMCG shablon", null, CompanyProvisioner.Industry.FMCG,
                "Shablon Direktor", null);
        Tenant tf = new Tenant(f.companyId(), f.schema());
        try {
            assertThat(TenantContext.callAs(tf, () -> jdbc.sql("SELECT key FROM company_feature WHERE enabled AND left(key, 4) = 'mod_' ORDER BY key")
                    .query(String.class).list())).containsExactly("mod_batch_expiry", "mod_driver_app", "mod_marking");
            assertThat(TenantContext.callAs(tf, () -> jdbc.sql("SELECT enabled FROM company_feature WHERE key = 'mod_pharma'")
                    .query(Boolean.class).single())).isFalse();
            assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT industry FROM platform.company WHERE id = :c")
                    .param("c", f.companyId()).query(String.class).single())).isEqualTo("FMCG");
        } finally {
            TenantContext.runPlatform(() -> {
                jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", f.companyId()).update();
                jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", f.companyId()).update();
                jdbc.sql("DROP SCHEMA " + f.schema() + " CASCADE").update();
            });
            tenants.invalidate();
        }
    }

    @Test
    void secondCompanySeesNothingOfTheFirst() throws Exception {
        String marker = "IZOLYATSIYA" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        // A (1-kompaniya): belgili xodimlar (ism va login) — xodimlar roʻyxati, chat, audit, hisobotlar orqali koʻrinishi mumkin
        long aEmployee = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :f, id, :h, false FROM role WHERE code = 'DIRECTOR' RETURNING id""")
                .param("l", marker.toLowerCase()).param("f", marker + " Direktor").param("h", encoder.encode(PASSWORD))
                .query(Long.class).single();

        // KS2: qurilish va «boshqa» sohasi hali tayyor emas (partiya muddati ixtiyoriy — KS4)
        assertThatThrownBy(() -> provisioner.create("B", null, CompanyProvisioner.Industry.BUILDING, "B Direktor", null))
                .isInstanceOf(YuzplusException.class);
        String bName = "Ikkinchi" + UUID.randomUUID().toString().substring(0, 8);
        CompanyProvisioner.Created b = provisioner.create("B izolyatsiya", "123456789", CompanyProvisioner.Industry.PHARMA,
                bName, null);
        Tenant tb = new Tenant(b.companyId(), b.schema());
        try {
            assertThat(b.schema()).matches("c_[0-9]{4,}");
            assertThat(b.temporaryPassword()).hasSizeGreaterThanOrEqualTo(12);
            assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT status FROM platform.company WHERE id = :c")
                    .param("c", b.companyId()).query(String.class).single())).isEqualTo("TRIAL");
            assertThat(TenantContext.callAs(tb, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isEqualTo(1L);
            // KS2: farmatsevtika shabloni — barcha tayyor modullar yoqiq, «tez orada»lari oʻchiq
            assertThat(TenantContext.callAs(tb, () -> jdbc.sql("SELECT key FROM company_feature WHERE enabled AND left(key, 4) = 'mod_' ORDER BY key")
                    .query(String.class).list())).containsExactly("mod_batch_expiry", "mod_driver_app", "mod_marking", "mod_pharma");

            // B Direktori: vaqtinchalik parol → majburiy almashtirish → ish
            Cookie s = login(b.directorLogin(), b.temporaryPassword());
            mvc.perform(post("/api/auth/password").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"currentPassword\":\"" + b.temporaryPassword() + "\",\"newPassword\":\"" + PASSWORD + "\"}"))
                    .andExpect(status().is2xxSuccessful());
            s = login(b.directorLogin(), PASSWORD);
            mvc.perform(get("/api/auth/me").cookie(s))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.company.id").value((int) b.companyId()))
                    .andExpect(jsonPath("$.role.code").value("DIRECTOR"));

            // OpenAPI dagi barcha parametrsiz GET lar — A belgisi yoʻq
            String spec = mvc.perform(get("/api/openapi").cookie(s)).andReturn().getResponse().getContentAsString();
            Map<String, Map<String, Object>> paths = JsonPath.read(spec, "$.paths");
            List<String> checked = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            for (var e : paths.entrySet()) {
                String path = e.getKey();
                if (!e.getValue().containsKey("get") || path.contains("{") || path.contains("stream") || path.startsWith("/api/openapi") || path.startsWith("/api/docs") || !path.startsWith("/api/")) {
                    continue;
                }
                MvcResult r = mvc.perform(get(path).cookie(s)).andReturn();
                String body = r.getResponse().getContentAsString();
                assertThat(body).as("GET %s (%d)", path, r.getResponse().getStatus()).doesNotContain(marker)
                        .doesNotContain(marker.toLowerCase());
                if (r.getResponse().getStatus() >= 500) {
                    errors.add(path + " " + r.getResponse().getStatus());
                }
                checked.add(path);
            }
            log.info("SA0 izolyatsiya: {} ta GET tekshirildi; 5xx (B da boʻsh maʼlumot bilan): {}", checked.size(), errors);
            checkServerErrors(errors);
            assertThat(checked.size()).isGreaterThan(100);

            // A obyektining id si bilan B dan — topilmaydi (A xodimi B sxemasida yoʻq)
            MvcResult byId = mvc.perform(get("/api/employees/" + aEmployee + "/journal").cookie(s)).andReturn();
            assertThat(byId.getResponse().getStatus()).isLessThan(500);
            assertThat(byId.getResponse().getContentAsString()).doesNotContain(marker);

            // SERT: A sertifikat fayli — B dan id bilan ham ochilmaydi
            long aCertificate = jdbc.sql("""
                    INSERT INTO product_certificate (number, issuer, issued_on, valid_until, file_name, content_type, size_bytes, sha256, data, created_by)
                    VALUES (:n, 'X', DATE '2026-01-01', DATE '2030-01-01', 'a.pdf', 'application/pdf', 4, repeat('0', 64), '%PDF'::bytea, :e)
                    RETURNING id""").param("n", marker).param("e", aEmployee).query(Long.class).single();
            TenantContext.runAs(tb, () -> jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update());
            mvc.perform(get("/api/certificates").cookie(s)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
            mvc.perform(get("/api/certificates/" + aCertificate + "/file").cookie(s)).andExpect(status().isNotFound());

            // A Direktori — B maʼlumotini koʻrmaydi
            Cookie a = login(marker.toLowerCase(), PASSWORD);
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(jsonPath("$.company.id").value(1));
            String aEmployees = mvc.perform(get("/api/employees").cookie(a)).andReturn().getResponse().getContentAsString();
            assertThat(aEmployees).doesNotContain(bName).doesNotContain(b.directorLogin() + "\"");
        } finally {
            TenantContext.runPlatform(() -> {
                jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", b.companyId()).update();
                jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", b.companyId()).update();
                jdbc.sql("DROP SCHEMA " + b.schema() + " CASCADE").update();
            });
            tenants.invalidate();
        }
    }

    /** 5xx javoblar (B da boʻsh maʼlumot bilan): oddiy rejimda faqat logga; baza rollari bilan — {@link TenantIsolationRolesIT}. */
    protected void checkServerErrors(List<String> errors) {}

    private Cookie login(String login, String password) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }
}
