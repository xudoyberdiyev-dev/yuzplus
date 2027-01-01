package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/**
 * INT-0: «Integratsiyalar» — ulash (javobda va bazada kalit yoʻq, faqat oxirgi 4 belgi), tekshirish soxta Asl Belgisi serveriga
 * (haqiqiy tizimga soʻrov yoʻq), STIR mos emas / rad / timeout → ERROR + sabab, uzish, Didox «tez kunda», ruxsatsiz 403,
 * «Yangi imkoniyatlar» kaliti, filial doirasi. Kompaniyalar sxema bilan ajraladi (jadval kompaniya sxemasida — SA0).
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class IntegrationConnectionIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    /** Soxta Asl Belgisi: har test oʻz javobini qoʻyadi. */
    record Fake(int status, String body, long delayMs) {}

    static final AtomicReference<Fake> FAKE = new AtomicReference<>(new Fake(200, "{}", 0));
    static final AtomicReference<String> LAST_KEY = new AtomicReference<>();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final HttpServer SERVER = start();

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext(HttpAslBelgisiClient.CHECK_PATH, ex -> {
                CALLS.incrementAndGet();
                LAST_KEY.set(ex.getRequestHeaders().getFirst("X-API-KEY"));
                Fake f = FAKE.get();
                try {
                    if (f.delayMs() > 0) {
                        Thread.sleep(f.delayMs());
                    }
                    byte[] b = f.body().getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "application/json");
                    ex.sendResponseHeaders(f.status(), b.length);
                    try (OutputStream o = ex.getResponseBody()) {
                        o.write(b);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (IOException ignored) {
                    // mijoz timeout bilan uzib qoʻydi
                } finally {
                    ex.close();
                }
            });
            s.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        SERVER.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        String master = Base64.getEncoder().encodeToString(k);
        r.add("yuzplus.integration.master-key", () -> master);
        r.add("yuzplus.integration.asl-belgisi.base-url", () -> "http://127.0.0.1:" + SERVER.getAddress().getPort());
        r.add("yuzplus.integration.asl-belgisi.timeout-ms", () -> "1500");
        // cheklov (daqiqasiga 1) — CheckThrottleTest da; bu yerda ketma-ket holatlar tekshiriladi
        r.add("yuzplus.integration.check-interval-seconds", () -> "0");
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    AslKeyExpiryWatch watch;

    @Autowired
    IntegrationConnections connections;

    @BeforeEach
    void featureOn() {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
    }

    @AfterEach
    void featureOff() {
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "intg" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("b", branchId)
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private record Branch(long id, String tin) {}

    private Branch branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        String tin = String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ORDER BY id LIMIT 1 ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", tin)
                .query(Long.class)
                .optional()
                .map(id -> new Branch(id, tin))
                .orElseGet(this::branch);
    }

    private static String future() {
        return LocalDate.now().plusDays(60) + "T00:00:00+05:00";
    }

    private static String connectBody(long branchId, String key) {
        return "{\"branchId\":" + branchId + ",\"apiKey\":\"" + key + "\"}";
    }

    @Test
    void connectCheckAndDisconnectNeverExposeKey() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        String key = "sinov-" + UUID.randomUUID() + "-WXYZ9876";

        mvc.perform(get("/api/integrations").param("branchId", String.valueOf(b.id())).cookie(dir))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.masterKeyConfigured").value(true))
                .andExpect(jsonPath("$.branches[0].tin").value(b.tin()))
                .andExpect(jsonPath("$.branches[0].connections[0].provider").value("ASL_BELGISI"))
                .andExpect(jsonPath("$.branches[0].connections[0].status").value("NOT_CONNECTED"))
                .andExpect(jsonPath("$.branches[0].connections[1].provider").value("DIDOX"))
                .andExpect(jsonPath("$.branches[0].connections[1].available").value(false));

        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + future() + "\"}", 0));
        String body = mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), key)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.keyLast4").value("9876"))
                .andExpect(jsonPath("$.keyExpiresAt").isNotEmpty())
                .andExpect(jsonPath("$.lastCheckedAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(key).doesNotContain("sinov-");
        assertThat(LAST_KEY.get()).isEqualTo(key); // kalit faqat soxta serverga sarlavhada ketdi

        String list = mvc.perform(get("/api/integrations").param("branchId", String.valueOf(b.id())).cookie(dir))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branches[0].connections[0].status").value("CONNECTED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain(key);

        // bazada ochiq matn yoʻq; auditda ham
        byte[] stored = jdbc.sql("SELECT key_cipher FROM integration_connection WHERE branch_id = :b AND provider = 'ASL_BELGISI'")
                .param("b", b.id()).query(byte[].class).single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("WXYZ9876");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE entity_id = :e AND action IN ('integration.connect', 'integration.check')""")
                .param("e", b.id() + ":ASL_BELGISI").query(Long.class).single()).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_id = :e AND (new_value::text LIKE '%sinov-%' OR old_value::text LIKE '%sinov-%')")
                .param("e", b.id() + ":ASL_BELGISI").query(Long.class).single()).isZero();

        // uzish — kalit oʻchadi
        mvc.perform(delete("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).param("branchId", String.valueOf(b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_CONNECTED"))
                .andExpect(jsonPath("$.keyLast4").doesNotExist());
        assertThat(jdbc.sql("SELECT count(*) FROM integration_connection WHERE branch_id = :b AND key_cipher IS NOT NULL")
                .param("b", b.id()).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_id = :e AND action = 'integration.disconnect'")
                .param("e", b.id() + ":ASL_BELGISI").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM integration_connection WHERE branch_id = :b
                  AND (last_checked_at IS NOT NULL OR connected_by IS NOT NULL OR connected_at IS NOT NULL OR last_error IS NOT NULL)""")
                .param("b", b.id()).query(Long.class).single()).isZero();
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", String.valueOf(b.id())))
                .andExpect(status().isConflict());
    }

    @Test
    void connectWithSilentProviderNeverShowsConnected() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + future() + "\"}", 4000));
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), "jim-xizmat-kalit-7777")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.providerTimeout"));
        assertThat(jdbc.sql("SELECT status FROM integration_connection WHERE branch_id = :b AND provider = 'ASL_BELGISI'")
                .param("b", b.id()).query(String.class).single()).isEqualTo("ERROR");
        // kalit saqlangan, lekin tekshirilmagan holat — «Ulangan» emas (server tekshiruvdan oldin qulasa ham)
        jdbc.sql("""
                UPDATE integration_connection SET status = 'ERROR', last_error = 'integration.notChecked'
                WHERE branch_id = :b AND provider = 'ASL_BELGISI'""").param("b", b.id()).update();
        mvc.perform(get("/api/integrations").param("branchId", String.valueOf(b.id())).cookie(dir))
                .andExpect(jsonPath("$.branches[0].connections[0].status").value("ERROR"))
                .andExpect(jsonPath("$.branches[0].connections[0].lastErrorCode").value("integration.notChecked"))
                .andExpect(jsonPath("$.branches[0].connections[0].lastError").isNotEmpty());
    }

    @Test
    void changedMasterKeyMakesStoredKeyUnreadable() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + future() + "\"}", 0));
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), "eski-master-kalit-5555")))
                .andExpect(jsonPath("$.status").value("CONNECTED"));
        // boshqa master-kalit bilan shifrlangan qiymat (master-kalit almashgandagi holat)
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        byte[] foreign = KeyCipher.fromBase64(Base64.getEncoder().encodeToString(k))
                .encrypt("eski-master-kalit-5555", IntegrationKeyVault.aad(1, b.id(), IntegrationModels.Provider.ASL_BELGISI));
        jdbc.sql("UPDATE integration_connection SET key_cipher = :c WHERE branch_id = :b AND provider = 'ASL_BELGISI'")
                .param("c", foreign).param("b", b.id()).update();
        int calls = CALLS.get();
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", String.valueOf(b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.keyUnreadable"));
        assertThat(CALLS.get()).isEqualTo(calls); // tashqi soʻrov ketmadi
    }

    @Test
    void checkErrorsBecomeErrorStatusWithReason() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("ADMIN", null);
        String id = String.valueOf(b.id());

        // STIR boshqa
        FAKE.set(new Fake(200, "{\"tin\":\"999999999\",\"expireDate\":\"" + future() + "\"}", 0));
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), "boshqa-stir-kalit-1111")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.tinMismatch"))
                .andExpect(jsonPath("$.lastError").isNotEmpty())
                .andExpect(jsonPath("$.keyLast4").value("1111"));

        // rad etildi (401)
        FAKE.set(new Fake(401, "{}", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.keyRejected"));

        // muddati oʻtgan
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"2020-01-01\"}", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastErrorCode").value("integration.keyExpired"));

        // xizmat sekin — timeout, ERP javob beradi
        FAKE.set(new Fake(200, "{}", 4000));
        long t0 = System.nanoTime();
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.providerTimeout"));
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(3900);

        // javobda STIR yoʻq — «Ulangan» emas (fail-closed)
        FAKE.set(new Fake(200, "{\"expireDate\":\"" + future() + "\"}", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.tinUnknown"));

        // 64 KB dan katta javob va notoʻgʻri JSON — ERROR, 500 emas
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"pad\":\"" + "x".repeat(70 * 1024) + "\"}", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.providerError"));
        FAKE.set(new Fake(200, "{notoʻgʻri json", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.providerError"));

        // xizmat 500 — keyin tuzaldi
        FAKE.set(new Fake(500, "oops", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(jsonPath("$.lastErrorCode").value("integration.providerError"));
        FAKE.set(new Fake(200, "{\"data\":{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + future() + "\"}}", 0));
        mvc.perform(post("/api/integrations/ASL_BELGISI/check").with(csrf()).cookie(dir).param("branchId", id))
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.lastErrorCode").doesNotExist());
    }

    @Test
    void validationDidoxPermissionFeatureAndBranchScope() throws Exception {
        Branch own = branch();
        Branch other = branch();
        Cookie dir = loginAs("DIRECTOR", null);

        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(own.id(), "bo sh joy bor")))
                .andExpect(status().isBadRequest());
        // koʻrinmas/kirill/nol belgi — HTTP sarlavhaga tushmaydi, 400
        for (String bad : new String[] {"abcd\u200Befgh1234", "kalit-\u043a\u0438\u0440-1234", "abcd\\u0000efgh1234"}) {
            mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                            .content(connectBody(own.id(), bad)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("integration.keyInvalid"));
        }
        int before = CALLS.get();
        mvc.perform(put("/api/integrations/DIDOX").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(own.id(), "didox-kalit-12345678")))
                .andExpect(status().isConflict());
        assertThat(CALLS.get()).isEqualTo(before);

        // ruxsatsiz (Operator) — 403
        Cookie op = loginAs("OPERATOR", own.id());
        mvc.perform(get("/api/integrations").cookie(op)).andExpect(status().isForbidden());
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(op).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(own.id(), "operator-kalit-12345678")))
                .andExpect(status().isForbidden());

        // «Yangi imkoniyatlar» oʻchiq — 403
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        try {
            mvc.perform(get("/api/integrations").cookie(dir)).andExpect(status().isForbidden());
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        }

        // filial doirasi: oʻz filiali biriktirilgan xodim (ruxsat vaqtincha berilgan) — boshqa filialga 403, roʻyxatda faqat oʻzi
        jdbc.sql("""
                INSERT INTO role_permission (role_id, permission_key) SELECT id, 'integrations.manage' FROM role WHERE code = 'BRANCH_MANAGER'
                ON CONFLICT DO NOTHING""").update();
        try {
            Cookie bm = loginAs("BRANCH_MANAGER", own.id());
            mvc.perform(get("/api/integrations").cookie(bm))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.branches.length()").value(1))
                    .andExpect(jsonPath("$.branches[0].branchId").value(own.id()));
            mvc.perform(get("/api/integrations").param("branchId", String.valueOf(other.id())).cookie(bm)).andExpect(status().isForbidden());
            mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(bm).contentType(MediaType.APPLICATION_JSON)
                            .content(connectBody(other.id(), "begona-filial-kalit-1234")))
                    .andExpect(status().isForbidden());
            mvc.perform(delete("/api/integrations/ASL_BELGISI").with(csrf()).cookie(bm).param("branchId", String.valueOf(other.id())))
                    .andExpect(status().isForbidden());
        } finally {
            jdbc.sql("""
                    DELETE FROM role_permission WHERE permission_key = 'integrations.manage'
                      AND role_id = (SELECT id FROM role WHERE code = 'BRANCH_MANAGER')""").update();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM integration_connection WHERE branch_id = :b").param("b", other.id()).query(Long.class).single())
                .isZero();
    }

    private static String inDays(int days) {
        return LocalDate.now(ZoneId.of("Asia/Tashkent")).plusDays(days) + "T12:00:00+05:00";
    }

    private long connectionId(Branch b) {
        return jdbc.sql("SELECT id FROM integration_connection WHERE branch_id = :b AND provider = 'ASL_BELGISI'")
                .param("b", b.id()).query(Long.class).single();
    }

    private long notices(long connectionId, String textKey) {
        return jdbc.sql("SELECT count(DISTINCT dedup_key) FROM notification WHERE dedup_key LIKE :d AND text_key = :t")
                .param("d", "intKey:" + connectionId + ":%").param("t", textKey).query(Long.class).single();
    }

    private long noticeRows(long connectionId) {
        return jdbc.sql("SELECT count(*) FROM notification WHERE dedup_key LIKE :d")
                .param("d", "intKey:" + connectionId + ":%").query(Long.class).single();
    }

    @Test
    void keyExpiryWarnsOncePerStageAndMarksExpiredKey() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + inDays(10) + "\"}", 0));
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), "muddat-kalit-4321")))
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.keyDaysLeft").value(10))
                .andExpect(jsonPath("$.keyExpiringSoon").value(true));
        long id = connectionId(b);

        // 14 kun bosqichi — bir marta; qayta ishga tushsa takrorlanmaydi
        watch.run();
        assertThat(notices(id, "intKeyExpiring")).isEqualTo(1);
        long rows = noticeRows(id);
        assertThat(rows).isPositive(); // Direktor (integrations.manage) oldi
        watch.run();
        assertThat(noticeRows(id)).isEqualTo(rows);

        // 2 kun qoldi — 3 kun bosqichi (yangi xabar)
        jdbc.sql("UPDATE integration_connection SET key_expires_at = now() + interval '2 days' WHERE id = :id").param("id", id).update();
        watch.run();
        assertThat(notices(id, "intKeyExpiring")).isEqualTo(2);

        // tugadi — tashqi soʻrovsiz «Xato: kalit muddati tugagan» + bitta xabar
        int calls = CALLS.get();
        jdbc.sql("UPDATE integration_connection SET key_expires_at = now() - interval '1 hour' WHERE id = :id").param("id", id).update();
        AslKeyExpiryWatch.Result r = watch.run();
        assertThat(r.expired()).isPositive();
        assertThat(CALLS.get()).isEqualTo(calls);
        assertThat(notices(id, "intKeyExpired")).isEqualTo(1);
        mvc.perform(get("/api/integrations").param("branchId", String.valueOf(b.id())).cookie(dir))
                .andExpect(jsonPath("$.branches[0].connections[0].status").value("ERROR"))
                .andExpect(jsonPath("$.branches[0].connections[0].lastErrorCode").value("integration.keyExpired"))
                .andExpect(jsonPath("$.branches[0].connections[0].keyExpiringSoon").value(false));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_id = :e AND action = 'integration.check' AND new_value::text LIKE '%keyExpired%'")
                .param("e", b.id() + ":ASL_BELGISI").query(Long.class).single()).isEqualTo(1);
        long all = noticeRows(id);
        watch.run();
        assertThat(noticeRows(id)).isEqualTo(all);

        // «Yangi imkoniyatlar» oʻchiq — hech narsa qilinmaydi
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        assertThat(watch.run()).isEqualTo(AslKeyExpiryWatch.Result.NONE);
    }

    @Test
    void autoCheckRunsOncePerDayOnlyWhenEnabled() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + inDays(60) + "\"}", 0));
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), "avto-tekshiruv-kalit-2468")))
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.keyExpiringSoon").value(false));
        // boshqa testlarning ulanishlari bugun tekshirilgan deb hisoblansin; bizniki — 21 soat oldin
        jdbc.sql("UPDATE integration_connection SET last_checked_at = now() WHERE branch_id <> :b AND key_cipher IS NOT NULL").param("b", b.id()).update();
        jdbc.sql("UPDATE integration_connection SET last_checked_at = now() - interval '21 hours' WHERE branch_id = :b").param("b", b.id()).update();

        int calls = CALLS.get();
        watch.checkEnabled(false);
        assertThat(watch.run().checked()).isZero(); // standart — oʻchiq: tashqi soʻrov yoʻq
        assertThat(CALLS.get()).isEqualTo(calls);

        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + inDays(5) + "\"}", 0));
        watch.checkEnabled(true);
        try {
            assertThat(watch.run().checked()).isEqualTo(1);
            assertThat(CALLS.get()).isEqualTo(calls + 1);
            // muddat yangilandi → shu kuni ogohlantirish ham
            assertThat(notices(connectionId(b), "intKeyExpiring")).isEqualTo(1);
            mvc.perform(get("/api/integrations").param("branchId", String.valueOf(b.id())).cookie(dir))
                    .andExpect(jsonPath("$.branches[0].connections[0].keyDaysLeft").value(5))
                    .andExpect(jsonPath("$.branches[0].connections[0].keyExpiringSoon").value(true));
            // shu kuni qayta — soʻrov ketmaydi (100 / sutka cheklovi)
            watch.run();
            assertThat(CALLS.get()).isEqualTo(calls + 1);
        } finally {
            watch.checkEnabled(false);
        }
    }

    @Test
    void stagesAndDaysLeft() {
        assertThat(AslKeyExpiryWatch.stage(14)).isEqualTo(14);
        assertThat(AslKeyExpiryWatch.stage(4)).isEqualTo(14);
        assertThat(AslKeyExpiryWatch.stage(3)).isEqualTo(3);
        assertThat(AslKeyExpiryWatch.stage(2)).isEqualTo(3);
        assertThat(AslKeyExpiryWatch.stage(1)).isEqualTo(1);
        assertThat(AslKeyExpiryWatch.stage(0)).isEqualTo(1);
        java.time.Instant now = java.time.Instant.parse("2026-12-22T20:00:00Z"); // Toshkentda 23.12 01:00
        assertThat(IntegrationConnections.daysLeft(java.time.Instant.parse("2027-01-01T10:00:00Z"), now)).isEqualTo(9);
        assertThat(IntegrationConnections.daysLeft(null, now)).isNull();
        assertThat(IntegrationConnections.expiringSoon(java.time.Instant.parse("2027-01-06T10:00:00Z"), now)).isTrue();
        assertThat(IntegrationConnections.expiringSoon(java.time.Instant.parse("2027-01-07T10:00:00Z"), now)).isFalse();
        assertThat(IntegrationConnections.expiringSoon(java.time.Instant.parse("2026-12-22T19:00:00Z"), now)).isFalse();
    }

    private long employee(String role, long branchId) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", "intx" + UniqueCodes.hex(8))
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("b", branchId)
                .query(Long.class)
                .single();
    }

    private void connectWith(Cookie dir, Branch b, String key, int days) throws Exception {
        FAKE.set(new Fake(200, "{\"tin\":\"" + b.tin() + "\",\"expireDate\":\"" + inDays(days) + "\"}", 0));
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content(connectBody(b.id(), key)))
                .andExpect(jsonPath("$.status").value("CONNECTED"));
    }

    private void onlyDue(Branch b) {
        jdbc.sql("UPDATE integration_connection SET last_checked_at = now() WHERE branch_id <> :b AND key_cipher IS NOT NULL").param("b", b.id()).update();
        jdbc.sql("UPDATE integration_connection SET last_checked_at = now() - interval '21 hours' WHERE branch_id = :b").param("b", b.id()).update();
    }

    private String lastError(Branch b) {
        return jdbc.sql("SELECT status || ':' || coalesce(last_error, '') FROM integration_connection WHERE branch_id = :b AND provider = 'ASL_BELGISI'")
                .param("b", b.id()).query(String.class).single();
    }

    @Test
    void autoCheckSkipsExpiredKeyAndSurvivesProviderFailures() throws Exception {
        Cookie dir = loginAs("DIRECTOR", null);
        watch.checkEnabled(true);
        try {
            // muddati oʻtgan kalit — tashqi soʻrov yoʻq, «Xato: muddati tugagan»
            Branch expired = branch();
            connectWith(dir, expired, "eskirgan-kalit-1357", 30);
            jdbc.sql("UPDATE integration_connection SET key_expires_at = now() - interval '1 hour' WHERE branch_id = :b").param("b", expired.id()).update();
            onlyDue(expired);
            int calls = CALLS.get();
            AslKeyExpiryWatch.Result r = watch.run();
            assertThat(CALLS.get()).isEqualTo(calls);
            assertThat(r.checked()).isZero();
            assertThat(lastError(expired)).isEqualTo("ERROR:integration.keyExpired");
            // ertasi kuni ham soʻralmaydi (yangi kalit kiritilguncha)
            onlyDue(expired);
            watch.run();
            assertThat(CALLS.get()).isEqualTo(calls);

            // xizmat 500 — vazifa yiqilmaydi, ERROR + sabab
            Branch b = branch();
            connectWith(dir, b, "xizmat-xato-kalit-8642", 30);
            onlyDue(b);
            FAKE.set(new Fake(500, "oops", 0));
            assertThat(watch.run().checked()).isEqualTo(1);
            assertThat(lastError(b)).isEqualTo("ERROR:integration.providerError");

            // xizmat jim (timeout) — ham yiqilmaydi
            onlyDue(b);
            FAKE.set(new Fake(200, "{}", 4000));
            assertThat(watch.run().checked()).isEqualTo(1);
            assertThat(lastError(b)).isEqualTo("ERROR:integration.providerTimeout");
        } finally {
            watch.checkEnabled(false);
            FAKE.set(new Fake(200, "{}", 0));
        }
    }

    @Test
    void expiryNoticeGoesOnlyToBranchScopeHolders() throws Exception {
        Branch own = branch();
        Branch other = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connectWith(dir, own, "doira-kalit-9753", 5);
        long id = connectionId(own);
        jdbc.sql("""
                INSERT INTO role_permission (role_id, permission_key) SELECT id, 'integrations.manage' FROM role WHERE code = 'BRANCH_MANAGER'
                ON CONFLICT DO NOTHING""").update();
        try {
            long ownManager = employee("BRANCH_MANAGER", own.id());
            long otherManager = employee("BRANCH_MANAGER", other.id());
            watch.run();
            String q = "SELECT count(*) FROM notification WHERE employee_id = :e AND dedup_key LIKE :d";
            assertThat(jdbc.sql(q).param("e", ownManager).param("d", "intKey:" + id + ":%").query(Long.class).single()).isEqualTo(1);
            assertThat(jdbc.sql(q).param("e", otherManager).param("d", "intKey:" + id + ":%").query(Long.class).single()).isZero();
        } finally {
            jdbc.sql("""
                    DELETE FROM role_permission WHERE permission_key = 'integrations.manage'
                      AND role_id = (SELECT id FROM role WHERE code = 'BRANCH_MANAGER')""").update();
        }
    }

    private java.sql.Timestamp claimNow(long id) {
        return jdbc.sql("UPDATE integration_connection SET last_checked_at = now() WHERE id = :id RETURNING last_checked_at")
                .param("id", id).query(java.sql.Timestamp.class).single();
    }

    private java.sql.Timestamp checkedAt(long id) {
        return jdbc.sql("SELECT last_checked_at FROM integration_connection WHERE id = :id").param("id", id).query(java.sql.Timestamp.class)
                .optional().orElse(null);
    }

    @Test
    void releaseClaimRestoresPreviousValueOnlyIfUntouched() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connectWith(dir, b, "band-qilish-kalit-1122", 60);
        long id = connectionId(b);

        // (a) oldingi qiymat NULL — NULL ga qaytadi
        jdbc.sql("UPDATE integration_connection SET last_checked_at = NULL WHERE id = :id").param("id", id).update();
        java.sql.Timestamp claimed = claimNow(id);
        assertThat(connections.releaseClaim(id, claimed, null)).isEqualTo(1);
        assertThat(checkedAt(id)).isNull();

        // (a) oldingi qiymat bor — oʻshanga qaytadi
        jdbc.sql("UPDATE integration_connection SET last_checked_at = now() - interval '2 days' WHERE id = :id").param("id", id).update();
        java.sql.Timestamp old = checkedAt(id);
        claimed = claimNow(id);
        assertThat(connections.releaseClaim(id, claimed, old)).isEqualTo(1);
        assertThat(checkedAt(id)).isEqualTo(old);

        // (b) orada boshqa yozuv (masalan qoʻlda tekshiruv) — tegilmaydi
        claimed = claimNow(id);
        jdbc.sql("UPDATE integration_connection SET last_checked_at = now() + interval '1 second' WHERE id = :id").param("id", id).update();
        java.sql.Timestamp fresh = checkedAt(id);
        assertThat(connections.releaseClaim(id, claimed, old)).isZero();
        assertThat(checkedAt(id)).isEqualTo(fresh);
    }
}
