package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * TVM-1: «ekran kaliti» — faqat ruxsatli admin yaratadi/bekor qiladi, token bazada faqat xesh, bir marta koʻrsatiladi; kalit faqat
 * /api/screen/** ga kiradi (boshqa API'ga — yoʻq), filial va kompaniya devori, bekor qilingani darhol ishlamaydi, audit, ombor
 * ekranida pul/tannarx yoʻq, «Yangi imkoniyatlar» kaliti ortida.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ScreenKeyIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @BeforeEach
    void featureOn() {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
    }

    @AfterEach
    void featureOff() {
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'TV filial ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(700_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long employee(String role, Long branchId, String fullName) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, :name, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", "tv" + UUID.randomUUID().toString().substring(0, 8))
                .param("name", fullName)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        long id = employee(role, branchId, "Sinov Admin");
        String login = jdbc.sql("SELECT login FROM employee WHERE id = :id").param("id", id).query(String.class).single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private String createKey(Cookie admin, String kind, Long branchId) throws Exception {
        String json = mvc.perform(post("/api/screen-keys").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ombor TV\",\"kind\":\"" + kind + "\",\"branchId\":" + branchId + "}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.token");
    }

    private long keyId(String token) {
        return jdbc.sql("SELECT id FROM screen_key WHERE token_hash = :h").param("h", MobileTokens.hash(token)).query(Long.class).single();
    }

    private long audits(String action, long keyId) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE action = :a AND entity_type = 'screen_key' AND entity_id = :id")
                .param("a", action).param("id", String.valueOf(keyId)).query(Long.class).single();
    }

    private long customer(String name) {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", name)
                .query(Long.class)
                .single();
    }

    private void queuedOrder(long branch, String number, String customerName, long by) {
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", branch).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'QUEUED', 777777.77, :e)""")
                .param("n", number).param("b", branch).param("w", w).param("c", customer(customerName)).param("e", by)
                .update();
    }

    @Test
    void onlyAdminCreatesTokenIsHashedAndShownOnce() throws Exception {
        long b = branch();
        Cookie director = loginAs("DIRECTOR", null);
        String json = mvc.perform(post("/api/screen-keys").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ombor TV\",\"kind\":\"WAREHOUSE\",\"branchId\":" + b + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key.kind").value("WAREHOUSE"))
                .andExpect(jsonPath("$.key.branchId").value(b))
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(json, "$.token");
        assertThat(token).startsWith("tv1.1.").hasSizeGreaterThan(40);
        String hash = jdbc.sql("SELECT token_hash FROM screen_key WHERE id = :id").param("id", keyId(token)).query(String.class).single();
        assertThat(hash).hasSize(64).isNotEqualTo(token).isEqualTo(MobileTokens.hash(token));
        assertThat(audits("screen.keyCreated", keyId(token))).isEqualTo(1);

        // Roʻyxatda token ham, xesh ham yoʻq
        String list = mvc.perform(get("/api/screen-keys").cookie(director)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(list).contains("Ombor TV").doesNotContain(token).doesNotContain(hash);

        // Ruxsatsiz (Filial rahbari, Yigʻuvchi) — yaratolmaydi va roʻyxatni koʻrmaydi
        for (String role : new String[] {"BRANCH_MANAGER", "PICKER"}) {
            Cookie other = loginAs(role, b);
            mvc.perform(post("/api/screen-keys").with(csrf()).cookie(other).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"X\",\"kind\":\"WAREHOUSE\",\"branchId\":" + b + "}"))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/screen-keys").cookie(other)).andExpect(status().isForbidden());
        }
        // Notoʻgʻri tur
        mvc.perform(post("/api/screen-keys").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"X\",\"kind\":\"OFFICE\",\"branchId\":" + b + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void keyEntersOnlyScreenEndpoints() throws Exception {
        long b = branch();
        Cookie director = loginAs("DIRECTOR", null);
        String wh = createKey(director, "WAREHOUSE", b);
        String mg = createKey(director, "MANAGER", null);

        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, wh)).andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("WAREHOUSE"));
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, wh)).andExpect(status().isOk());
        mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, mg)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sales.today").exists());

        // Boshqa turdagi ekran — yoʻq
        mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, wh)).andExpect(status().isForbidden());
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, mg)).andExpect(status().isForbidden());

        // Boshqa hech qanday API — yoʻq (kalit eʼtiborga olinmaydi → kirilmagan)
        for (String path : new String[] {"/api/auth/me", "/api/counterparties", "/api/products", "/api/home/director", "/api/screen-keys",
                "/api/branches", "/api/notifications", "/api/stock/product-card/1"}) {
            mvc.perform(get(path).header(ScreenKeys.HEADER, mg)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/screen-keys").header(ScreenKeys.HEADER, mg).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"X\",\"kind\":\"MANAGER\",\"branchId\":null}"))
                .andExpect(status().is4xxClientError());
        assertThat(jdbc.sql("SELECT count(*) FROM screen_key WHERE name = 'X'").query(Long.class).single()).isZero();

        // Xodim sessiyasi (hatto direktor) ekran endpointiga kirmaydi — bu ruxsatlar rolda yoʻq
        mvc.perform(get("/api/screen/manager").cookie(director)).andExpect(status().isForbidden());
        // Kalitsiz — kirilmagan
        mvc.perform(get("/api/screen/warehouse")).andExpect(status().isUnauthorized());

        // Ishlatish — auditda (soatiga bir marta)
        assertThat(audits("screen.keyUsed", keyId(wh))).isEqualTo(1);
    }

    @Test
    void revokedKeyStopsImmediately() throws Exception {
        long b = branch();
        Cookie director = loginAs("DIRECTOR", null);
        String wh = createKey(director, "WAREHOUSE", b);
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, wh)).andExpect(status().isOk());

        mvc.perform(post("/api/screen-keys/" + keyId(wh) + "/revoke").with(csrf()).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedAt").exists());
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, wh))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("screen.keyInvalid"));
        assertThat(audits("screen.keyRevoked", keyId(wh))).isEqualTo(1);
        // Bazada ham qayta tiklab boʻlmaydi
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> jdbc.sql(
                "UPDATE screen_key SET revoked_at = NULL, revoked_by = NULL WHERE id = :id").param("id", keyId(wh)).update());
    }

    @Test
    void branchAndCompanyWall() throws Exception {
        long a = branch();
        long other = branch();
        long by = employee("OPERATOR", a, "Operator Sinov");
        String na = "BY-TV-" + UUID.randomUUID().toString().substring(0, 8);
        String nb = "BY-TV-" + UUID.randomUUID().toString().substring(0, 8);
        queuedOrder(a, na, "Shifo Dori A", by);
        queuedOrder(other, nb, "Begona Dorixona", by);
        Cookie director = loginAs("DIRECTOR", null);
        String key = createKey(director, "WAREHOUSE", a);

        String body = mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queued").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains(na).doesNotContain(nb).doesNotContain("Begona Dorixona");
        // Ombor ekranida pul va tannarx yoʻq — javobda ham
        assertThat(body).doesNotContain("777777").doesNotContain("\"total\"").doesNotContain("\"amount\"").doesNotContain("\"cost\"")
                .doesNotContain("\"price\"").doesNotContain("\"sales\"");

        // Kompaniya devori: sir toʻgʻri, lekin boshqa (mavjud boʻlmagan) kompaniya raqami — kirilmaydi
        String foreign = key.replaceFirst("^tv1\\.1\\.", "tv1.999.");
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, foreign)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, "tv1.1.notogri")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, "boshqa")).andExpect(status().isUnauthorized());
    }

    @Test
    void behindNewFeaturesSwitch() throws Exception {
        long b = branch();
        Cookie director = loginAs("DIRECTOR", null);
        String key = createKey(director, "WAREHOUSE", b);
        featureOff();
        mvc.perform(post("/api/screen-keys").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ombor TV\",\"kind\":\"WAREHOUSE\",\"branchId\":" + b + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, key)).andExpect(status().isForbidden());
    }
}
