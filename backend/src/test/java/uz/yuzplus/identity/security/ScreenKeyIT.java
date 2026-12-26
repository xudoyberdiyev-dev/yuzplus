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
        // Sozlama oʻchiq — kalit «ishlatilmagan»: last_used_at va screen.keyUsed auditi yozilmaydi
        assertThat(jdbc.sql("SELECT last_used_at IS NULL FROM screen_key WHERE id = :id").param("id", keyId(key)).query(Boolean.class).single()).isTrue();
        assertThat(audits("screen.keyUsed", keyId(key))).isZero();
        // Notoʻgʻri kalit — sozlama oʻchiq boʻlsa ham oddiy «kalit yaroqsiz» (holat oshkor boʻlmaydi)
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, "tv1.1.notogri"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("screen.keyInvalid"));
    }

    @Test
    void managerKeyNeedsMoneyAndDebtViewRights() throws Exception {
        long b = branch();
        String code = "SK_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "SK " + code).query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'settings.security')").param("r", roleId).update();
        Cookie admin = loginAs(code, b);
        mvc.perform(post("/api/screen-keys").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Rahbar TV\",\"kind\":\"MANAGER\",\"branchId\":" + b + "}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("auth.forbidden"));
        assertThat(jdbc.sql("SELECT count(*) FROM screen_key WHERE name = 'Rahbar TV' AND branch_id = :b").param("b", b)
                .query(Long.class).single()).isZero();
        mvc.perform(post("/api/screen-keys").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ombor TV\",\"kind\":\"WAREHOUSE\",\"branchId\":" + b + "}"))
                .andExpect(status().isCreated());

        // Faqat hisobot ruxsati (qarzsiz) — hali ham yoʻq; ikkalasi bilan — boʻladi
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'reports.view')").param("r", roleId).update();
        Cookie withReports = loginAs(code, b);
        mvc.perform(post("/api/screen-keys").with(csrf()).cookie(withReports).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Rahbar TV\",\"kind\":\"MANAGER\",\"branchId\":" + b + "}"))
                .andExpect(status().isForbidden());
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'cdebt.view')").param("r", roleId).update();
        Cookie full = loginAs(code, b);
        mvc.perform(post("/api/screen-keys").with(csrf()).cookie(full).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Rahbar TV\",\"kind\":\"MANAGER\",\"branchId\":" + b + "}"))
                .andExpect(status().isCreated());
    }

    @Test
    void keyFollowsCreatorStatusAndRights() throws Exception {
        long b = branch();
        String code = "SKC_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "SKC " + code).query(Long.class).single();
        for (String perm : new String[] {"settings.security", "reports.view", "cdebt.view"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :p)").param("r", roleId).param("p", perm).update();
        }
        Cookie admin = loginAs(code, b);
        String mg = createKey(admin, "MANAGER", b);
        String wh = createKey(admin, "WAREHOUSE", b);
        mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, mg)).andExpect(status().isOk());

        // Qarz koʻrish ruxsati olib tashlandi — rahbar kaliti darhol ishlamaydi, ombor kaliti ishlayveradi
        jdbc.sql("DELETE FROM role_permission WHERE role_id = :r AND permission_key = 'cdebt.view'").param("r", roleId).update();
        long usedBefore = audits("screen.keyUsed", keyId(mg));
        mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, mg))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("screen.keyInvalid"));
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, mg)).andExpect(status().isUnauthorized());
        assertThat(audits("screen.keyUsed", keyId(mg))).isEqualTo(usedBefore);
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, wh)).andExpect(status().isOk());

        // Ruxsat qaytdi — yana ishlaydi; yaratuvchi bloklandi — ikkala kalit ham ishlamaydi
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'cdebt.view')").param("r", roleId).update();
        mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, mg)).andExpect(status().isOk());
        jdbc.sql("UPDATE employee SET status = 'BLOCKED' WHERE id = (SELECT created_by FROM screen_key WHERE id = :id)")
                .param("id", keyId(mg)).update();
        mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, mg)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, wh)).andExpect(status().isUnauthorized());
    }

    @Test
    void keyFollowsCreatorBranchScopeAndSecurityRight() throws Exception {
        long b = branch();
        long c = branch();
        String code = "SKB_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'all') RETURNING id")
                .param("c", code).param("n", "SKB " + code).query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'settings.security')").param("r", roleId).update();
        Cookie admin = loginAs(code, b);
        String all = createKey(admin, "WAREHOUSE", null);
        String own = createKey(admin, "WAREHOUSE", b);
        long creator = jdbc.sql("SELECT created_by FROM screen_key WHERE id = :id").param("id", keyId(own)).query(Long.class).single();
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, all)).andExpect(status().isOk());
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, own)).andExpect(status().isOk());

        // «Barcha filiallar» olib tashlandi — butun kompaniya kaliti ishlamaydi, oʻz filiali kaliti ishlayveradi
        jdbc.sql("UPDATE role SET scope = 'own' WHERE id = :r").param("r", roleId).update();
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, all))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("screen.keyInvalid"));
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, own)).andExpect(status().isOk());

        // Yaratuvchi boshqa filialga oʻtkazildi — eski filial kaliti ishlamaydi; qaytarildi — yana ishlaydi
        jdbc.sql("UPDATE employee SET branch_id = :c WHERE id = :e").param("c", c).param("e", creator).update();
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, own))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("screen.keyInvalid"));
        jdbc.sql("UPDATE employee SET branch_id = :b WHERE id = :e").param("b", b).param("e", creator).update();
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, own)).andExpect(status().isOk());

        // Tizim xavfsizligi ruxsati olindi — kalit ishlamaydi
        jdbc.sql("DELETE FROM role_permission WHERE role_id = :r AND permission_key = 'settings.security'").param("r", roleId).update();
        mvc.perform(get("/api/screen/info").header(ScreenKeys.HEADER, own))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("screen.keyInvalid"));
    }

    // --- Rahbar ekrani raqamlari ---

    /** Oʻtkazilgan MT: hisob turi (CASH / BANK / TERMINAL) va qarz jurnali yozuvi. */
    private void payment(long branch, long customer, String kind, String amount, long by) {
        String n = UUID.randomUUID().toString().substring(0, 8);
        long acct = jdbc.sql("""
                INSERT INTO money_account (branch_id, kind, code, name, account_no) VALUES (:b, :k, :c, :n, CAST(:no AS VARCHAR)) RETURNING id""")
                .param("b", branch).param("k", kind).param("c", "TM" + n).param("n", kind + " " + n)
                .param("no", "BANK".equals(kind) ? "2020800000" + n.replaceAll("[^0-9]", "0") : null)
                .query(Long.class).single();
        long p = jdbc.sql("""
                INSERT INTO customer_payment (number, branch_id, customer_id, account_id, payment_date, amount, status, created_by, posted_by, posted_at)
                VALUES (:n, :b, :c, :a, current_date, CAST(:s AS NUMERIC), 'POSTED', :e, :e, now()) RETURNING id""")
                .param("n", "MT-TM-" + n).param("b", branch).param("c", customer).param("a", acct).param("s", amount).param("e", by)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', -CAST(:s AS NUMERIC), 'MT', :p, :n)""")
                .param("b", branch).param("c", customer).param("s", amount).param("p", p).param("n", "MT-TM-" + n).update();
    }

    /** Reys (bugun) va manzillari: har biri — natija (DELIVERED / PARTIAL / null). */
    private void trip(long branch, long w, long customer, long by, String status, String... outcomes) {
        long driver = employee("DRIVER", branch, "Haydovchi Sinov");
        long v = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Damas') RETURNING id")
                .param("b", branch).param("p", "01T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase(java.util.Locale.ROOT)).query(Long.class).single();
        long t = jdbc.sql("""
                INSERT INTO trip (number, branch_id, vehicle_id, driver_id, trip_date, status, places, created_by, cancel_reason, cancelled_at, cancelled_by)
                VALUES (:n, :b, :v, :d, :dt, :s, 5, :d, CASE WHEN :s = 'CANCELLED' THEN 'Sinov' END,
                        CASE WHEN :s = 'CANCELLED' THEN now() END, CASE WHEN :s = 'CANCELLED' THEN CAST(:d AS BIGINT) END) RETURNING id""")
                .param("n", "RS-TM-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("v", v).param("d", driver)
                .param("dt", java.sql.Date.valueOf(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tashkent")))).param("s", status)
                .query(Long.class).single();
        for (int i = 0; i < outcomes.length; i++) {
            long o = order(branch, w, customer, by, "IN_TRANSIT", java.time.Instant.now(), null, null);
            jdbc.sql("""
                    INSERT INTO trip_stop (trip_id, order_id, seq, places, active, outcome, outcome_at, outcome_reason)
                    VALUES (:t, :o, :q, 1, :act, CAST(:oc AS VARCHAR), CASE WHEN CAST(:oc AS VARCHAR) IS NOT NULL THEN now() END,
                            CASE WHEN CAST(:oc AS VARCHAR) = 'PARTIAL' THEN 'Qisman' END)""")
                    .param("t", t).param("o", o).param("q", i + 1).param("act", !"CANCELLED".equals(status)).param("oc", outcomes[i]).update();
        }
    }

    private long warehouseOf(long branch) {
        return jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", branch).query(Long.class).single();
    }

    private long order(long branch, long w, long customer, long by, String status, java.time.Instant changedAt, Long picker,
            java.time.Instant pickFinished) {
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total,
                                         created_by, status_changed_at, picker_id, pick_finished_at)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', :s, 0, :e, :ch, CAST(:p AS BIGINT), CAST(:pf AS TIMESTAMPTZ)) RETURNING id""")
                .param("n", "BY-TM-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("w", w).param("c", customer)
                .param("s", status).param("e", by).param("ch", java.sql.Timestamp.from(changedAt)).param("p", picker)
                .param("pf", pickFinished == null ? null : java.sql.Timestamp.from(pickFinished))
                .query(Long.class).single();
    }

    /** Sotuv hujjati; {sale id, order id}. */
    private long[] sale(long branch, long w, long customer, long by, java.time.LocalDate day, String total, String status,
            java.time.Instant createdAt) {
        long o = order(branch, w, customer, by, "DELIVERED", java.time.Instant.now(), null, null);
        String n = UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  status, created_by, cancelled_by, cancelled_at, cancel_reason, created_at)
                VALUES (:n, :i, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), 0, 0, :st, :e, CASE WHEN :st = 'CANCELLED' THEN :e END,
                        CASE WHEN :st = 'CANCELLED' THEN now() END, CASE WHEN :st = 'CANCELLED' THEN 'Yetkazilmadi' END, :ca) RETURNING id""")
                .param("n", "SV-TM-" + n).param("i", "HF-TM-" + n).param("o", o).param("b", branch).param("w", w).param("c", customer)
                .param("d", java.sql.Date.valueOf(day)).param("a", total).param("st", status).param("e", by)
                .param("ca", java.sql.Timestamp.from(createdAt)).query(Long.class).single();
        return new long[] {id, o};
    }

    private void ledger(long branch, long customer, String amount, java.time.LocalDate due, String docType) {
        long id = 900_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, :t, :i, :n)""")
                .param("b", branch).param("c", customer).param("a", amount).param("d", due == null ? null : java.sql.Date.valueOf(due))
                .param("t", docType).param("i", id).param("n", docType + "-TM-" + id).update();
    }

    private static java.math.BigDecimal num(String json, String path) {
        Object v = JsonPath.read(json, path);
        return new java.math.BigDecimal(String.valueOf(v));
    }

    @Test
    void managerScreenFigures() throws Exception {
        java.time.ZoneId tashkent = java.time.ZoneId.of("Asia/Tashkent");
        java.time.LocalDate today = java.time.LocalDate.now(tashkent);
        java.time.Instant now = java.time.Instant.now();
        long a = branch();
        long other = branch();
        long wa = warehouseOf(a);
        long wo = warehouseOf(other);
        long by = employee("OPERATOR", a, "Operator Sinov");
        long c = customer("Rahbar Dorixona");

        // Bugun: oʻtkazilgan 1 000 000 − qaytarish 200 000 = 800 000; bekor qilingan sotuv hisobga kirmaydi
        long[] posted = sale(a, wa, c, by, today, "1000000.00", "POSTED", now);
        sale(a, wa, c, by, today, "500000.00", "CANCELLED", now);
        jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, return_date, total, vat_total, cost_total,
                                          reason, created_by)
                VALUES (:n, :s, :o, :b, :w, :c, :d, 200000.00, 0, 0, 'Qisman', :e)""")
                .param("n", "QM-TM-" + UUID.randomUUID().toString().substring(0, 8)).param("s", posted[0]).param("o", posted[1])
                .param("b", a).param("w", wa).param("c", c).param("d", java.sql.Date.valueOf(today)).param("e", by).update();
        // Kecha: shu vaqtgacha kiritilgani (25 soat oldin) kiradi, keyin kiritilgani (23 soat oldin) — yoʻq
        sale(a, wa, c, by, today.minusDays(1), "300000.00", "POSTED", now.minus(java.time.Duration.ofHours(25)));
        sale(a, wa, c, by, today.minusDays(1), "700000.00", "POSTED", now.minus(java.time.Duration.ofHours(23)));
        // Boshqa filial — juda katta sotuv: bu filial ekraniga kirmaydi, butun kompaniya ekranida eng yaxshi filial
        long co = customer("Begona Dorixona");
        sale(other, wo, co, by, today, "90000000000.00", "POSTED", now);
        ledger(other, co, "-55555.55", null, "MT");
        ledger(other, co, "4444444.44", today.minusDays(10), "SV");

        // MT toʻlovi bugun (boshqa mijoz — avans) va muddati oʻtgan qarz
        long payer = customer("Toʻlovchi Dorixona");
        payment(a, payer, "CASH", "150000.00", by);
        payment(a, payer, "TERMINAL", "100000.00", by);
        payment(other, co, "BANK", "33333.33", by);
        long debtor = customer("Qarzdor Dorixona");
        ledger(a, debtor, "600000.00", today.minusDays(10), "SV");
        ledger(a, debtor, "100000.00", today.plusDays(5), "SV"); // muddati kelmagan

        // Kechikkan: faqat uzoq navbatda turgan (QUEUED); eski yigʻilayotgani va yangi navbatdagisi — yoʻq
        java.time.Instant old = now.minus(java.time.Duration.ofDays(60));
        order(a, wa, c, by, "QUEUED", old, null, null);
        order(a, wa, c, by, "QUEUED", now, null, null);
        order(a, wa, c, by, "PICKING", old, by, null);
        order(other, wo, co, by, "QUEUED", old, null, null);

        // Tasdiq kutayotgan: Direktor darajasidagi buyurtma (bu filial) — 1; boshqa filialdagisi kirmaydi
        for (long br : new long[] {a, other}) {
            jdbc.sql("""
                    INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status,
                                             approval_level, total, created_by)
                    VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'PENDING_APPROVAL', 'DIRECTOR', 1000, :e)""")
                    .param("n", "BY-TA-" + UUID.randomUUID().toString().substring(0, 8)).param("b", br).param("w", br == a ? wa : wo)
                    .param("c", br == a ? c : co).param("e", by).update();
        }

        // Yetkazish: yoʻldagi reys (yetkazildi + qisman + kutilmoqda), tugagan reys (1 yetkazildi), bekor qilingan reys va boshqa filial — kirmaydi
        trip(a, wa, c, by, "IN_TRANSIT", "DELIVERED", "PARTIAL", null);
        trip(a, wa, c, by, "DONE", "DELIVERED");
        trip(a, wa, c, by, "CANCELLED", (String) null);
        trip(other, wo, co, by, "IN_TRANSIT", "DELIVERED", null);

        Cookie director = loginAs("DIRECTOR", null);
        String key = createKey(director, "MANAGER", a);
        String body = mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attention.lateOrders").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(num(body, "$.sales.today")).isEqualByComparingTo("800000.00");
        assertThat(num(body, "$.sales.yesterdaySameTime")).isEqualByComparingTo("300000.00");
        assertThat(num(body, "$.collectedToday")).isEqualByComparingTo("250000.00");
        assertThat(num(body, "$.collectedBy.cash")).isEqualByComparingTo("150000.00");
        assertThat(num(body, "$.collectedBy.bank")).isEqualByComparingTo("0.00");
        assertThat(num(body, "$.collectedBy.card")).isEqualByComparingTo("100000.00");
        assertThat((Integer) JsonPath.read(body, "$.attention.overdueCustomers")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(body, "$.attention.approvals")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(body, "$.delivery.delivered")).isEqualTo(3);
        assertThat((Integer) JsonPath.read(body, "$.delivery.total")).isEqualTo(4);
        assertThat((Integer) JsonPath.read(body, "$.delivery.driversOnRoad")).isEqualTo(1);
        assertThat(num(body, "$.attention.overdueDebt")).isEqualByComparingTo("600000.00");
        Object best = JsonPath.read(body, "$.bestBranch");
        assertThat(best).isNull();
        assertThat(body).doesNotContain("90000000000").doesNotContain("55555.55").doesNotContain("4444444.44").doesNotContain("33333.33");

        // Butun kompaniya ekrani — eng yaxshi filial
        String all = createKey(director, "MANAGER", null);
        String company = mvc.perform(get("/api/screen/manager").header(ScreenKeys.HEADER, all))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String otherName = jdbc.sql("SELECT name FROM branch WHERE id = :b").param("b", other).query(String.class).single();
        assertThat((String) JsonPath.read(company, "$.bestBranch.name")).isEqualTo(otherName);
        assertThat(num(company, "$.bestBranch.sales")).isGreaterThanOrEqualTo(new java.math.BigDecimal("90000000000.00"));
    }

    @Test
    void warehouseLeadersAreTopThree() throws Exception {
        long b = branch();
        long w = warehouseOf(b);
        long by = employee("OPERATOR", b, "Operator Sinov");
        long c = customer("Yetakchi Dorixona");
        java.time.Instant now = java.time.Instant.now();
        String[] names = {"Aziz Karimov", "Bobur Toshev", "Dilshod Umarov", "Eldor Rasulov"};
        int[] counts = {4, 3, 2, 1};
        for (int i = 0; i < names.length; i++) {
            long picker = employee("PICKER", b, names[i]);
            for (int k = 0; k < counts[i]; k++) {
                order(b, w, c, by, "LOADING", now, picker, now);
            }
        }
        Cookie director = loginAs("DIRECTOR", null);
        String key = createKey(director, "WAREHOUSE", b);
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leaders.length()").value(3))
                .andExpect(jsonPath("$.leaders[0].name").value("Aziz K."))
                .andExpect(jsonPath("$.leaders[0].orders").value(4))
                .andExpect(jsonPath("$.leaders[2].name").value("Dilshod U."));
    }

    @Test
    void warehouseOnTimeShare() throws Exception {
        long b = branch();
        long w = warehouseOf(b);
        long by = employee("OPERATOR", b, "Operator Sinov");
        long picker = employee("PICKER", b, "Vaqt Sinov");
        long c = customer("Vaqt Dorixona");
        java.time.Instant now = java.time.Instant.now();
        Cookie director = loginAs("DIRECTOR", null);
        String key = createKey(director, "WAREHOUSE", b);
        // Bugun vaqti belgilangan yigʻish yoʻq — null (ekranda karta koʻrinmaydi)
        String empty = mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, key)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Object onTime = JsonPath.read(empty, "$.onTime");
        assertThat(onTime).isNull();

        // 10 daqiqa berilgan: 8 da — oʻz vaqtida, 10 da — oʻz vaqtida, 15 da — kechikdi; vaqti berilmagani hisobga kirmaydi
        int[][] picks = {{10, 8}, {10, 10}, {10, 15}, {-1, 5}};
        for (int[] p : picks) {
            java.time.Instant finished = now.minusSeconds(60);
            jdbc.sql("""
                    INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total,
                                             created_by, picker_id, pick_started_at, pick_finished_at, pick_minutes)
                    VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'MARKING', 0, :e, :p, :ps, :pf, CAST(:m AS INTEGER))""")
                    .param("n", "BY-TO-" + UUID.randomUUID().toString().substring(0, 8)).param("b", b).param("w", w).param("c", c).param("e", by)
                    .param("p", picker).param("ps", java.sql.Timestamp.from(finished.minusSeconds(p[1] * 60L)))
                    .param("pf", java.sql.Timestamp.from(finished)).param("m", p[0] < 0 ? null : p[0]).update();
        }
        mvc.perform(get("/api/screen/warehouse").header(ScreenKeys.HEADER, key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onTime.onTime").value(2))
                .andExpect(jsonPath("$.onTime.measured").value(3))
                .andExpect(jsonPath("$.onTime.pct").value(67));
    }
}
