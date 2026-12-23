package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.sales.MarkingCodeGate;

/**
 * INT-1: buyurtma kodlarini soxta Asl Belgisi serverida tekshirish (haqiqiy tizimga soʻrov yoʻq): 1 001 kod → 2 soʻrov, har tasnif
 * (topilmadi, egasi boshqa, holati, GTIN, takror, tekshirib boʻlmadi), xizmat ishlamasa — 200 va «tekshirib boʻlmadi» (buyurtma
 * toʻxtamaydi), qatʼiy rejim darvozasi, kalit javob/baza/audit/logda yoʻq, ruxsatsiz 403, boshqa filial buyurtmasi koʻrinmaydi.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class AslCodeCheckIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Soxta server rejimi: ECHO — kod seriyasining oxiriga qarab javob; DOWN — 503; REJECT — 401 (kalit rad etildi); BAD_FIRST —
     * birinchi soʻrov 400 (notoʻgʻri format), keyingilari ECHO; SLOW — har soʻrov 1,2 s; EMPTY — boʻsh roʻyxat.
     */
    enum Mode { ECHO, DOWN, REJECT, BAD_FIRST, SLOW, EMPTY }

    static final AtomicReference<Mode> MODE = new AtomicReference<>(Mode.ECHO);
    static final AtomicReference<String> OWNER = new AtomicReference<>("");
    static final AtomicReference<String> LAST_KEY = new AtomicReference<>();
    static final AtomicInteger CODE_CALLS = new AtomicInteger();
    static final List<Integer> BATCH_SIZES = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> RECEIVED = java.util.Collections.synchronizedList(new ArrayList<>());
    static final HttpServer SERVER = start();

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext(HttpAslBelgisiClient.CHECK_PATH, ex -> {
                try {
                    respond(ex, 200, "{\"tin\":\"" + OWNER.get() + "\",\"expireDate\":\"" + LocalDate.now().plusDays(60) + "T00:00:00+05:00\"}");
                } finally {
                    ex.close();
                }
            });
            s.createContext(HttpAslBelgisiClient.CODES_PATH, ex -> {
                try {
                    int call = CODE_CALLS.incrementAndGet();
                    LAST_KEY.set(ex.getRequestHeaders().getFirst("X-API-KEY"));
                    if (MODE.get() == Mode.DOWN) {
                        respond(ex, 503, "{\"error\":\"down\"}");
                        return;
                    }
                    if (MODE.get() == Mode.REJECT) {
                        respond(ex, 401, "{\"error\":\"unauthorized\"}");
                        return;
                    }
                    if (MODE.get() == Mode.BAD_FIRST && call == 1) {
                        respond(ex, 400, "{\"error\":\"bad code format\"}");
                        return;
                    }
                    if (MODE.get() == Mode.SLOW) {
                        try {
                            Thread.sleep(1_200);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    JsonNode req = JSON.readTree(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    JsonNode codes = req.get("codes");
                    BATCH_SIZES.add(codes.size());
                    for (int i = 0; i < codes.size(); i++) {
                        RECEIVED.add(codes.get(i).asString());
                    }
                    if (MODE.get() == Mode.EMPTY) {
                        respond(ex, 200, "{\"codes\":[]}");
                        return;
                    }
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (int i = 0; i < codes.size(); i++) {
                        String c = codes.get(i).asString();
                        String gtin = c.length() >= 16 ? c.substring(2, 16) : "";
                        String other = gtin.isEmpty() ? "" : gtin.substring(0, 13) + (gtin.charAt(13) == '9' ? '0' : (char) (gtin.charAt(13) + 1));
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("code", c);
                        if (c.endsWith("000001")) {
                            m.put("found", false);
                        } else if (c.endsWith("000002")) {
                            m.put("status", "INTRODUCED");
                            m.put("ownerTin", "309999999");
                            m.put("gtin", gtin);
                        } else if (c.endsWith("000003")) {
                            m.put("status", "RETIRED");
                            m.put("ownerTin", OWNER.get());
                            m.put("gtin", gtin);
                        } else if (c.endsWith("000004")) {
                            m.put("status", "INTRODUCED");
                            m.put("ownerTin", OWNER.get());
                            m.put("gtin", other);
                        } else if (c.endsWith("000005")) {
                            continue; // javobda yoʻq → «tekshirib boʻlmadi»
                        } else {
                            m.put("status", "INTRODUCED");
                            m.put("ownerTin", OWNER.get());
                            m.put("gtin", gtin);
                        }
                        out.add(m);
                    }
                    respond(ex, 200, JSON.writeValueAsString(Map.of("codes", out)));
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
        r.add("yuzplus.integration.check-interval-seconds", () -> "0");
        r.add("yuzplus.integration.codes-check-interval-seconds", () -> "0");
        // sekin xizmat sinovi uchun qisqa umumiy muddat (standart 60 s)
        r.add("yuzplus.integration.codes-check-total-seconds", () -> "2");
        // qatʼiy rejim sinovlari uchun ruxsat (standart — oʻchiq, PDF tasdiqlanguncha)
        r.add("yuzplus.integration.asl-belgisi.strict-codes-allowed", () -> "true");
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    MarkingCodeGate gate;

    @Autowired
    IntegrationConnections connections;

    /** Oxirgi {@link #loginAs} bilan yaratilgan xodim logini. */
    private String lastLogin;

    @BeforeEach
    void featureOn() {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        MODE.set(Mode.ECHO);
        CODE_CALLS.set(0);
        BATCH_SIZES.clear();
        RECEIVED.clear();
        connections.strictCodesAllowed(true);
    }

    @AfterEach
    void featureOff() {
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "acc" + UUID.randomUUID().toString().substring(0, 8);
        lastLogin = login;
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
        String tin = String.valueOf(300_000_000L + rnd.nextLong(9_999_999L));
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

    /** «Markirovkada» buyurtma: bitta markirovkali qator va {@code n} ta faol dona kodi (seriya …000001 …), tasodifiy GTIN bilan. */
    private long order(Branch b, int n) {
        var rnd = ThreadLocalRandom.current();
        long employee = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash)
                SELECT :l, 'Sinov markirovkachi', id, :b, 'x' FROM role WHERE code = 'MARKER' RETURNING id""")
                .param("l", "fx" + UUID.randomUUID().toString().substring(0, 8)).param("b", b.id()).query(Long.class).single();
        long warehouse = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b.id())
                .param("n", "Asosiy " + UUID.randomUUID().toString().substring(0, 8)).query(Long.class).single();
        long customer = jdbc.sql("INSERT INTO counterparty (name, tin, is_customer) VALUES (:n, :t, true) RETURNING id")
                .param("n", "Dorixona " + UUID.randomUUID()).param("t", String.valueOf(310_000_000L + rnd.nextLong(9_999_999L)))
                .query(Long.class).single();
        long product = jdbc.sql("INSERT INTO product (code, name, unit_id, marked) VALUES (:c, :n, (SELECT min(id) FROM unit), true) RETURNING id")
                .param("c", String.valueOf(10_000_000 + rnd.nextInt(89_999_999))).param("n", "Dori " + UUID.randomUUID())
                .query(Long.class).single();
        // mahsulot kartasidagi shtrix-kod (EAN-13, «2» — ichki prefiks: boshqa testlar bilan toʻqnashmaydi) → GTIN-14
        String barcode = "2" + String.format("%012d", rnd.nextLong(1_000_000_000_000L));
        String gtin = "0" + barcode;
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :bc)").param("p", product).param("bc", barcode).update();
        long batch = jdbc.sql("INSERT INTO batch (product_id, number, expiry_date, cost, source_type) VALUES (:p, 'L1', '2028-01-01', 0, 'TEST') RETURNING id")
                .param("p", product).query(Long.class).single();
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, created_by)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'DRAFT', :e) RETURNING id""")
                .param("n", "BY-AC-" + UUID.randomUUID().toString().substring(0, 8)).param("b", b.id()).param("w", warehouse).param("c", customer)
                .param("e", employee).query(Long.class).single();
        long line = jdbc.sql("INSERT INTO sales_order_line (order_id, line_no, product_id, qty) VALUES (:o, 1, :p, :q) RETURNING id")
                .param("o", order).param("p", product).param("q", n).query(Long.class).single();
        jdbc.sql("UPDATE sales_order SET status = 'MARKING', marker_id = :e, mark_started_at = now() WHERE id = :o").param("e", employee)
                .param("o", order).update();
        String prefix = "T" + rnd.nextInt(10_000, 99_999);
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_by)
                SELECT :o, :l, :bt, :g, :s || lpad(g::text, 6, '0'), 'L1', 'D', '(01)' || :g || '(21)' || :s || lpad(g::text, 6, '0'), :e
                FROM generate_series(1, :n) g""")
                .param("o", order).param("l", line).param("bt", batch).param("g", gtin).param("s", prefix).param("e", employee).param("n", n)
                .update();
        return order;
    }

    private String connect(Branch b, Cookie dir) throws Exception {
        OWNER.set(b.tin());
        String key = "sinov-" + UUID.randomUUID() + "-QWER1234";
        mvc.perform(put("/api/integrations/ASL_BELGISI").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + ",\"apiKey\":\"" + key + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.strictCodes").value(false));
        return key;
    }

    @Test
    void classifiesEveryCodeInBatchesOfThousandAndNeverLeaksKey(CapturedOutput output) throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        String key = connect(b, dir);
        long o = order(b, 1001);
        Cookie marker = loginAs("MARKER", b.id());

        mvc.perform(get("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.last").doesNotExist());

        String body = mvc.perform(post("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").with(csrf()).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1001))
                .andExpect(jsonPath("$.problems").value(4))
                .andExpect(jsonPath("$.unverified").value(1))
                .andExpect(jsonPath("$.ok").value(996))
                .andExpect(jsonPath("$.stale").value(false))
                .andExpect(jsonPath("$.strict").value(false))
                .andExpect(jsonPath("$.serviceErrorCode").doesNotExist())
                .andExpect(jsonPath("$.summary").value("4 ta kod muammoli, 1 tasini tekshirib boʻlmadi"))
                .andExpect(jsonPath("$.items.length()").value(5))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(CODE_CALLS.get()).isEqualTo(2);
        assertThat(BATCH_SIZES).containsExactlyInAnyOrder(1000, 1);
        assertThat(LAST_KEY.get()).isEqualTo(key);
        JsonNode items = JSON.readTree(body).get("items");
        List<String> issues = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            issues.add(items.get(i).get("issue").asString());
            assertThat(items.get(i).get("reason").asString()).isNotBlank();
            assertThat(items.get(i).get("action").asString()).isNotBlank();
        }
        assertThat(issues).containsExactly("NOT_FOUND", "FOREIGN_OWNER", "BAD_STATUS", "GTIN_MISMATCH", "UNVERIFIED");
        assertThat(items.get(2).get("status").asString()).isEqualTo("RETIRED");

        // oxirgi natija saqlanadi; kalit hech qayerda yoʻq
        mvc.perform(get("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").cookie(marker))
                .andExpect(jsonPath("$.last.problems").value(4))
                .andExpect(jsonPath("$.last.stale").value(false));
        assertThat(body).doesNotContain(key);
        String stored = jdbc.sql("SELECT items::text FROM integration_code_check WHERE order_id = :o ORDER BY id DESC LIMIT 1").param("o", o)
                .query(String.class).single();
        assertThat(stored).doesNotContain(key);
        String audit = jdbc.sql("SELECT coalesce(string_agg(coalesce(old_value::text, '') || coalesce(new_value::text, ''), ' '), '') FROM audit_log WHERE entity_id = :id")
                .param("id", String.valueOf(o)).query(String.class).single();
        assertThat(audit).doesNotContain(key);
        assertThat(output.getAll()).doesNotContain(key);

        // kod oʻzgarsa — natija «eskirgan»
        jdbc.sql("""
                UPDATE sales_order_mark SET status = 'REMOVED', closed_at = now(), closed_by = scanned_by, close_reason = 'sinov'
                WHERE id = (SELECT min(id) FROM sales_order_mark WHERE order_id = :o)""").param("o", o).update();
        mvc.perform(get("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").cookie(marker))
                .andExpect(jsonPath("$.last.stale").value(true));
    }

    @Test
    void duplicateInsideOrderIsAProblem() throws Exception {
        Branch b = branch();
        connect(b, loginAs("DIRECTOR", null));
        long o = order(b, 3);
        // eski «Q» qatori bilan bir xil koʻrinish — buyurtma ichida takror (bazadagi UNIQUE faqat (gtin, serial) boʻyicha)
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_by)
                SELECT order_id, line_id, batch_id, gtin, serial || 'X', batch_no, 'Q', '(01)' || gtin || '(21)' || serial, scanned_by
                FROM sales_order_mark WHERE order_id = :o ORDER BY id DESC LIMIT 1""").param("o", o).update();
        mvc.perform(post("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.problems").value(4))
                .andExpect(jsonPath("$.items[?(@.issue == 'DUPLICATE')]", hasSize(2)));
    }

    @Test
    void serviceDownKeepsOrderGoingAndStrictModeBlocksOnlyRealProblems() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connect(b, dir);
        long o = order(b, 6);
        Cookie marker = loginAs("MARKER", b.id());

        // ogohlantirish rejimi (standart): darvoza hech narsani toʻxtatmaydi
        assertThat(gate.blockFinish(o, b.id())).isEmpty();

        // qatʼiy rejim: faqat Direktor/Bosh admin yoqadi
        mvc.perform(put("/api/integrations/ASL_BELGISI/strict-codes").with(csrf()).cookie(marker).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + ",\"enabled\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/integrations/ASL_BELGISI/strict-codes").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + ",\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.strictCodes").value(true));
        assertThat(gate.blockFinish(o, b.id())).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("integration.codes.checkRequired"));

        // xizmat ishlamaydi → 200, hammasi «tekshirib boʻlmadi», roʻyxat boʻsh (faqat soni), buyurtma toʻxtamaydi
        MODE.set(Mode.DOWN);
        mvc.perform(post("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").with(csrf()).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unverified").value(6))
                .andExpect(jsonPath("$.problems").value(0))
                .andExpect(jsonPath("$.serviceErrorCode").value("integration.providerError"))
                .andExpect(jsonPath("$.serviceError").isNotEmpty())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.strict").value(true));
        assertThat(CODE_CALLS.get()).isEqualTo(1);
        assertThat(gate.blockFinish(o, b.id())).isEmpty();

        // xizmat ishlaydi, aniq muammolar bor → qatʼiy rejim toʻxtatadi
        MODE.set(Mode.ECHO);
        mvc.perform(post("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").with(csrf()).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.problems").value(4));
        assertThat(gate.blockFinish(o, b.id())).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("integration.codes.blocked");
            assertThat(e.args()).containsExactly("4");
        });

        // «Yangi imkoniyatlar» oʻchsa — qatʼiy rejim ham ishlamaydi (yashirin sozlama buyurtmani toʻxtatmasin)
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        assertThat(gate.blockFinish(o, b.id())).isEmpty();
    }

    @Test
    void notConnectedMeansUnverifiedWithoutAnyRequest() throws Exception {
        Branch b = branch();
        long o = order(b, 2);
        mvc.perform(post("/api/integrations/asl-belgisi/orders/" + o + "/codes-check").with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unverified").value(2))
                .andExpect(jsonPath("$.serviceErrorCode").value("integration.notConnected"));
        assertThat(CODE_CALLS.get()).isZero();
    }

    @Test
    void permissionsBranchScopeAndFeatureFlag() throws Exception {
        Branch b = branch();
        Branch other = branch();
        long o = order(b, 1);
        String path = "/api/integrations/asl-belgisi/orders/" + o + "/codes-check";
        mvc.perform(post(path).with(csrf()).cookie(loginAs("DRIVER", b.id()))).andExpect(status().isForbidden());
        mvc.perform(get(path).cookie(loginAs("DRIVER", b.id()))).andExpect(status().isForbidden());
        // boshqa filial markirovkachisi — buyurtma koʻrinmaydi
        Cookie stranger = loginAs("MARKER", other.id());
        mvc.perform(post(path).with(csrf()).cookie(stranger)).andExpect(status().isNotFound());
        mvc.perform(get(path).cookie(stranger)).andExpect(status().isNotFound());
        assertThat(CODE_CALLS.get()).isZero();
        // kalit oʻchiq — API yopiq
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(post(path).with(csrf()).cookie(loginAs("MARKER", b.id()))).andExpect(status().is4xxClientError());
    }

    private static final String CHECK = "/api/integrations/asl-belgisi/orders/%d/codes-check";

    private long employeeOfLastLogin() {
        return jdbc.sql("SELECT id FROM employee WHERE login = :l").param("l", lastLogin).query(Long.class).single();
    }

    private void strict(Branch b, Cookie dir, boolean on) throws Exception {
        mvc.perform(put("/api/integrations/ASL_BELGISI/strict-codes").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + ",\"enabled\":" + on + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.strictCodes").value(on));
    }

    /** Tanlangan faol kodlarni olib tashlab, oʻrniga seriyasiga {@code suffix} qoʻshilgan yangi kodlarni qoʻyadi (soni oʻzgarmaydi). */
    private void replaceMarks(long o, String where, String suffix) {
        List<Long> ids = jdbc.sql("SELECT id FROM sales_order_mark WHERE order_id = :o AND status = 'ACTIVE' AND " + where).param("o", o)
                .query(Long.class).list();
        jdbc.sql("""
                UPDATE sales_order_mark SET status = 'REMOVED', closed_at = now(), closed_by = scanned_by, close_reason = 'sinov'
                WHERE id IN (:ids)""").param("ids", ids).update();
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_by)
                SELECT order_id, line_id, batch_id, gtin, serial || :s, batch_no, kind, raw || :s, scanned_by
                FROM sales_order_mark WHERE id IN (:ids)""").param("s", suffix).param("ids", ids).update();
    }

    private String connectionStatus(Branch b) {
        return jdbc.sql("SELECT status || ':' || coalesce(last_error, '') FROM integration_connection WHERE branch_id = :b AND provider = 'ASL_BELGISI'")
                .param("b", b.id()).query(String.class).single();
    }

    @Test
    void keyRejectedMovesConnectionToErrorAndStopsRequests() throws Exception {
        Branch b = branch();
        connect(b, loginAs("DIRECTOR", null));
        long o = order(b, 1001);
        MODE.set(Mode.REJECT);
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unverified").value(1001))
                .andExpect(jsonPath("$.serviceErrorCode").value("integration.keyRejected"));
        assertThat(CODE_CALLS.get()).isEqualTo(1);
        assertThat(connectionStatus(b)).isEqualTo("ERROR:integration.keyRejected");
        // keyingi tekshiruv tashqi soʻrovsiz: ulanish «Xato»
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(jsonPath("$.serviceErrorCode").value("integration.keyRejected"));
        assertThat(CODE_CALLS.get()).isEqualTo(1);
    }

    @Test
    void rejectedBatchMarksOnlyItsOwnCodesUnverified() throws Exception {
        Branch b = branch();
        connect(b, loginAs("DIRECTOR", null));
        long o = order(b, 1001);
        MODE.set(Mode.BAD_FIRST);
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unverified").value(1000))
                .andExpect(jsonPath("$.ok").value(1))
                .andExpect(jsonPath("$.problems").value(0))
                .andExpect(jsonPath("$.serviceErrorCode").value("integration.codes.batchRejected"))
                .andExpect(jsonPath("$.items.length()").value(1000))
                .andExpect(jsonPath("$.truncated").value(false));
        assertThat(CODE_CALLS.get()).isEqualTo(2);
        assertThat(connectionStatus(b)).startsWith("CONNECTED");
    }

    @Test
    void slowServiceStopsAtTotalDeadline() throws Exception {
        Branch b = branch();
        connect(b, loginAs("DIRECTOR", null));
        long o = order(b, 3001);
        MODE.set(Mode.SLOW);
        // umumiy muddat 2 s (sinov sozlamasi): 2 ta soʻrov (har biri 1,2 s), uchinchisi yuborilmaydi
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceErrorCode").value("integration.providerTimeout"))
                .andExpect(jsonPath("$.total").value(3001));
        assertThat(CODE_CALLS.get()).isBetween(1, 2);
        // tekshirilmagan toʻplam kodlari roʻyxatga yozilmaydi (faqat soni)
        String unverified = jdbc.sql("SELECT unverified::text FROM integration_code_check WHERE order_id = :o ORDER BY id DESC LIMIT 1").param("o", o)
                .query(String.class).single();
        assertThat(Integer.parseInt(unverified)).isGreaterThanOrEqualTo(1001);
    }

    @Test
    void oldBoxCodeIsSentWithoutCryptoTailAndMatchesAnswer() throws Exception {
        Branch b = branch();
        connect(b, loginAs("DIRECTOR", null));
        long o = order(b, 1);
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_by)
                SELECT order_id, line_id, batch_id, gtin, serial || 'Q', batch_no, 'Q',
                       '(01)' || gtin || '(21)' || serial || 'Q' || chr(29) || '93AbCd', scanned_by
                FROM sales_order_mark WHERE order_id = :o ORDER BY id LIMIT 1""").param("o", o).update();
        // 1-kod seriyasi …000001 — «topilmadi»; «Q» kodi (…000001Q) — toʻgʻri: soʻrov va javob bir xil normallangan
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.ok").value(1))
                .andExpect(jsonPath("$.problems").value(1))
                .andExpect(jsonPath("$.unverified").value(0));
        assertThat(RECEIVED).hasSize(2).allSatisfy(c -> assertThat(c).doesNotContain("\u001d").doesNotContain("93AbCd").doesNotContain("("));
    }

    @Test
    void strictModeOnlyForAslBelgisiNeedsExplicitValueAndConfigFlag() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connect(b, dir);
        mvc.perform(put("/api/integrations/DIDOX/strict-codes").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + ",\"enabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("integration.codes.strictUnsupported"));
        mvc.perform(put("/api/integrations/ASL_BELGISI/strict-codes").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + "}"))
                .andExpect(status().isBadRequest());

        // yoqish va oʻchirish — audit «oldingi qiymat» bilan
        strict(b, dir, true);
        strict(b, dir, false);
        List<String> changes = jdbc.sql("""
                SELECT old_value::text || '>' || new_value::text FROM audit_log
                WHERE action = 'integration.strictCodes' AND entity_id = :id ORDER BY id""")
                .param("id", b.id() + ":ASL_BELGISI").query(String.class).list();
        assertThat(changes).hasSize(2);
        assertThat(changes.get(0)).contains("false}>").endsWith("true}");
        assertThat(changes.get(1)).contains("true}>").endsWith("false}");

        // bayroq oʻchiq (standart, PDF tasdiqlanguncha): yoqib boʻlmaydi, bazadagi yoqilgan qiymat ham hisobga olinmaydi
        strict(b, dir, true);
        long o = order(b, 2);
        connections.strictCodesAllowed(false);
        mvc.perform(get("/api/integrations").cookie(dir)).andExpect(jsonPath("$.strictCodesAvailable").value(false));
        assertThat(gate.blockFinish(o, b.id())).isEmpty();
        mvc.perform(get(CHECK.formatted(o)).cookie(loginAs("MARKER", b.id()))).andExpect(jsonPath("$.strict").value(false));
        strict(b, dir, false); // oʻchirish har doim mumkin
        mvc.perform(put("/api/integrations/ASL_BELGISI/strict-codes").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + b.id() + ",\"enabled\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("integration.codes.strictUnavailable"));
    }

    @Test
    void viewPermissionReadsButOnlyScanOrManageRunsCheck() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connect(b, dir);
        long o = order(b, 2);
        String code = "MV" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        long role = jdbc.sql("INSERT INTO role (code, name) VALUES (:c, :c) RETURNING id").param("c", code).query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'marking.view')").param("r", role).update();
        Cookie viewer = loginAs(code, b.id());
        mvc.perform(get(CHECK.formatted(o)).cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.last").doesNotExist())
                .andExpect(jsonPath("$.strict").value(false));
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(viewer)).andExpect(status().isForbidden());
        assertThat(CODE_CALLS.get()).isZero();
        // integratsiyani boshqaruvchi (Direktor) tekshira oladi
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(dir)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        // qatʼiy rejimda natija yoʻq boʻlsa ham GET «strict» ni qaytaradi
        strict(b, dir, true);
        long o2 = order(b, 1);
        mvc.perform(get(CHECK.formatted(o2)).cookie(viewer)).andExpect(jsonPath("$.last").doesNotExist()).andExpect(jsonPath("$.strict").value(true));
    }

    @Test
    void finishIsBlockedWith409InStrictModeAndStaleResultNeedsRecheck() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connect(b, dir);
        long o = order(b, 6);
        Cookie marker = loginAs("MARKER", b.id());
        jdbc.sql("UPDATE sales_order SET marker_id = :e, mark_exported_at = now() WHERE id = :o").param("e", employeeOfLastLogin()).param("o", o)
                .update();
        strict(b, dir, true);
        String finish = "/api/marking/orders/" + o + "/finish";

        // tekshiruv yoʻq → 409
        mvc.perform(post(finish).with(csrf()).cookie(marker).contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("integration.codes.checkRequired"));
        // aniq muammolar → 409
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(marker)).andExpect(jsonPath("$.problems").value(4));
        mvc.perform(post(finish).with(csrf()).cookie(marker).contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("integration.codes.blocked"));

        // muammoli kodlar (…000001–…000005) olib tashlanib, oʻrniga toʻgʻrilari skanerlandi → qayta tekshirilgach muammo yoʻq
        replaceMarks(o, "serial ~ '00000[1-5]$'", "R");
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(marker)).andExpect(jsonPath("$.problems").value(0)).andExpect(jsonPath("$.ok").value(6));

        // tekshiruvdan keyin kod almashdi → natija eskirgan → 409 checkRequired
        replaceMarks(o, "serial ~ '000006$'", "N");
        mvc.perform(get(CHECK.formatted(o)).cookie(marker)).andExpect(jsonPath("$.last.stale").value(true)).andExpect(jsonPath("$.strict").value(true));
        mvc.perform(post(finish).with(csrf()).cookie(marker).contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("integration.codes.checkRequired"));
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(marker)).andExpect(jsonPath("$.problems").value(0));
        mvc.perform(post(finish).with(csrf()).cookie(marker).contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :o").param("o", o).query(String.class).single()).isEqualTo("CHECKING");
    }

    @Test
    void tooManyCodesDoNotBlockFinishForever() throws Exception {
        Branch b = branch();
        Cookie dir = loginAs("DIRECTOR", null);
        connect(b, dir);
        long o = order(b, AslCodeChecks.MAX_CODES + 1);
        strict(b, dir, true);
        mvc.perform(post(CHECK.formatted(o)).with(csrf()).cookie(loginAs("MARKER", b.id())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("integration.codes.tooMany"));
        assertThat(CODE_CALLS.get()).isZero();
        assertThat(gate.blockFinish(o, b.id())).isEmpty();
    }

    @Test
    void truncatedOnlyWhenCodesWereReallyDropped() throws Exception {
        Branch b = branch();
        connect(b, loginAs("DIRECTOR", null));
        Cookie marker = loginAs("MARKER", b.id());
        MODE.set(Mode.EMPTY); // javobda hech narsa yoʻq → har kod «tekshirib boʻlmadi» va roʻyxatda
        long exact = order(b, AslCodeChecks.MAX_ITEMS);
        mvc.perform(post(CHECK.formatted(exact)).with(csrf()).cookie(marker))
                .andExpect(jsonPath("$.items.length()").value(AslCodeChecks.MAX_ITEMS))
                .andExpect(jsonPath("$.truncated").value(false));
        long more = order(b, AslCodeChecks.MAX_ITEMS + 1);
        mvc.perform(post(CHECK.formatted(more)).with(csrf()).cookie(marker))
                .andExpect(jsonPath("$.items.length()").value(AslCodeChecks.MAX_ITEMS))
                .andExpect(jsonPath("$.truncated").value(true));
        mvc.perform(get(CHECK.formatted(more)).cookie(marker))
                .andExpect(jsonPath("$.last.items.length()").value(AslCodeChecks.MAX_ITEMS))
                .andExpect(jsonPath("$.last.truncated").value(true));
    }
}
