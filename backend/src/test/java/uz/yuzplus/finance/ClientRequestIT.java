package uz.yuzplus.finance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/**
 * 20-ssenariy «uzilgan soʻrov»: soʻrov serverda bajarildi, javob brauzerga yetmadi — xodim qayta bosadi. Bir {@code clientRequestId}
 * bilan ketma-ket va parallel yaratish — bitta hujjat, bitta jurnal yozuvi, qarz / kassa bir marta; kalitsiz — avvalgidek (har biri yangi);
 * begona xodim shu kalit bilan — 409.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ClientRequestIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Takror sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long customer() {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .param("n", "Dorixona " + UniqueCodes.hex(6))
                .query(Long.class)
                .single();
    }

    private void debt(long branch, long customer, long docId, String amount, LocalDate due) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, 'SV', :i, :n)""")
                .param("b", branch)
                .param("c", customer)
                .param("a", amount)
                .param("d", java.sql.Date.valueOf(due))
                .param("i", docId)
                .param("n", "SV-TST-" + docId)
                .update();
    }

    private Cookie loginAs(String role, long branchId) throws Exception {
        String login = "tk" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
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

    private ResultActions send(MockHttpServletRequestBuilder b, Cookie session, String body) throws Exception {
        return mvc.perform(b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private static long id(MvcResult r) throws Exception {
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private long kassa(Cookie who, long branch) throws Exception {
        MvcResult r = mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(branch)).cookie(who))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$[0].id")).longValue();
    }

    private String debtOf(long branch, long customer) {
        return jdbc.sql("SELECT coalesce(sum(amount), 0)::text FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = 'CUSTOMER'")
                .param("b", branch).param("c", customer).query(String.class).single();
    }

    private String balance(long account) {
        return jdbc.sql("SELECT balance::text FROM money_account WHERE id = :a").param("a", account).query(String.class).single();
    }

    private static String draft(long branch, long customer, long account, String amount) {
        return "{\"branchId\":" + branch + ",\"customerId\":" + customer + ",\"accountId\":" + account + ",\"amount\":\"" + amount + "\"}";
    }

    private long item(String name) {
        return jdbc.sql("SELECT id FROM expense_item WHERE name = :n").param("n", name).query(Long.class).single();
    }

    private long moves(String docType, long docId) {
        return jdbc.sql("SELECT count(*) FROM money_move WHERE doc_type = :t AND doc_id = :i").param("t", docType).param("i", docId)
                .query(Long.class).single();
    }

    private long count(String table, String key) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE client_request_id = CAST(:k AS uuid)").param("k", key).query(Long.class).single();
    }

    /** Bir kalitli {@code n} ta parallel soʻrov: hammasi {@code expected} holat (500 yoʻq), hammasi bitta id. */
    private long parallel(int n, Cookie who, String url, String body, int expected) throws Exception {
        ExecutorService pool = uz.yuzplus.TestTenants.pool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MvcResult>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return send(post(url), who, body).andReturn();
            }));
        }
        go.countDown();
        Set<Long> ids = new HashSet<>();
        for (Future<MvcResult> f : results) {
            MvcResult r = f.get(60, TimeUnit.SECONDS);
            assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
            ids.add(id(r));
        }
        pool.shutdown();
        assertThat(ids).hasSize(1);
        return ids.iterator().next();
    }

    @Test
    void customerPaymentDraftRetriedAfterLostResponseIsCreatedAndPostedOnce() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        debt(b, c, 9_290_001L, "50000.00", today().minusDays(3));
        String key = UUID.randomUUID().toString();
        String body = draft(b, c, k, "30000.15").replace("}", ",\"clientRequestId\":\"" + key + "\"}");

        long p = id(send(post("/api/payments/customer"), cashier, body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT")).andReturn());
        // Javob yoʻqoldi — qayta yaratish: oʻsha qoralama («30000.150» — oʻsha summa)
        send(post("/api/payments/customer"), cashier, body.replace("30000.15", "30000.150")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) p));
        // Xodim summani tuzatib qayta bosdi — eski qoralama jimgina qaytmaydi: 409, raqam va ref bilan
        send(post("/api/payments/customer"), cashier, body.replace("30000.15", "99.00")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"))
                .andExpect(jsonPath("$.ref.id").value((int) p));
        assertThat(count("customer_payment", key)).isEqualTo(1);
        send(post("/api/payments/customer/" + p + "/post"), cashier, "{}").andExpect(jsonPath("$.status").value("POSTED"));
        // «post» javobi yoʻqoldi — qayta «post»: tushunarli 409, ikkinchi marta yozilmaydi
        send(post("/api/payments/customer/" + p + "/post"), cashier, "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.notDraft"));
        // Sahifa yangilanmay qayta «Tasdiqlash» (yaratish + post): yaratish — oʻsha (POSTED) hujjat
        send(post("/api/payments/customer"), cashier, body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) p))
                .andExpect(jsonPath("$.status").value("POSTED"));
        send(post("/api/payments/customer"), cashier, body.replace("30000.15", "99.00")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        assertThat(moves("MT", p)).isEqualTo(1);
        assertThat(balance(k)).isEqualTo("30000.15");
        assertThat(debtOf(b, c)).isEqualTo("19999.85");

        // Begona xodim shu kalit bilan — 409, hujjat ochilmaydi
        Cookie other = loginAs("CASHIER", b);
        send(post("/api/payments/customer"), other, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));

        // Parallel: bir kalitli 4 soʻrov — bitta qoralama
        String key2 = UUID.randomUUID().toString();
        parallel(4, cashier, "/api/payments/customer", draft(b, c, k, "10.00").replace("}", ",\"clientRequestId\":\"" + key2 + "\"}"), 201);
        assertThat(count("customer_payment", key2)).isEqualTo(1);

        // Kalitsiz — avvalgidek: har soʻrov yangi qoralama (eski mijozlar)
        long before = jdbc.sql("SELECT count(*) FROM customer_payment WHERE customer_id = :c").param("c", c).query(Long.class).single();
        send(post("/api/payments/customer"), cashier, draft(b, c, k, "10.00")).andExpect(status().isCreated());
        send(post("/api/payments/customer"), cashier, draft(b, c, k, "10.00")).andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT count(*) FROM customer_payment WHERE customer_id = :c").param("c", c).query(Long.class).single())
                .isEqualTo(before + 2);
    }

    @Test
    void supplierPaymentRetriedWithSameKeyIsCreatedOnce() throws Exception {
        long b = branch();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB takror', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        String key = UUID.randomUUID().toString();
        String body = "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"amount\":\"5000\",\"clientRequestId\":\"" + key
                + "\"}";
        long y = id(send(post("/api/payments/supplier"), cashier, body).andExpect(status().isCreated()).andReturn());
        send(post("/api/payments/supplier"), cashier, body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) y));
        send(post("/api/payments/supplier"), cashier, body.replace("\"5000\"", "\"6000\"")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        assertThat(count("supplier_payment", key)).isEqualTo(1);
        String key2 = UUID.randomUUID().toString();
        parallel(3, cashier, "/api/payments/supplier", body.replace(key, key2), 201);
        assertThat(count("supplier_payment", key2)).isEqualTo(1);
    }

    @Test
    void cashOutflowRetriedAfterLostResponseIsWrittenOnce() throws Exception {
        long b = branch();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        String in = "{\"branchId\":" + b + ",\"accountId\":" + k + ",\"direction\":\"IN\",\"itemId\":" + item("Boshqa kirim")
                + ",\"amount\":\"20000.00\"}";
        send(post("/api/cash-ops"), cashier, in).andExpect(status().isCreated());
        String key = UUID.randomUUID().toString();
        String out = "{\"branchId\":" + b + ",\"accountId\":" + k + ",\"direction\":\"OUT\",\"itemId\":" + item("Ijara")
                + ",\"amount\":\"12345.60\",\"clientRequestId\":\"" + key + "\"}";

        long ko = id(send(post("/api/cash-ops"), cashier, out).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("POSTED")).andReturn());
        // Qayta «Oʻtkazish» — oʻsha operatsiya (qoldiq endi yetmasa ham rad etilmaydi: tekshiruv kalitdan keyin)
        send(post("/api/cash-ops"), cashier, out).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) ko));
        // Summa yoki modda boshqa — 409, ikkinchi chiqim yozilmaydi
        send(post("/api/cash-ops"), cashier, out.replace("12345.60", "2345.60")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        send(post("/api/cash-ops"), cashier, out.replace("\"itemId\":" + item("Ijara"), "\"itemId\":" + item("Ish haqi")))
                .andExpect(jsonPath("$.code").value("request.changed"));
        assertThat(count("cash_op", key)).isEqualTo(1);
        assertThat(moves("KO", ko)).isEqualTo(1);
        assertThat(balance(k)).isEqualTo("7654.40");

        // Parallel: bir kalitli 4 ta chiqim — bitta, qoldiq bir marta kamayadi
        String key2 = UUID.randomUUID().toString();
        long ko2 = parallel(4, cashier, "/api/cash-ops", out.replace(key, key2).replace("12345.60", "1000.00"), 201);
        assertThat(count("cash_op", key2)).isEqualTo(1);
        assertThat(moves("KO", ko2)).isEqualTo(1);
        assertThat(balance(k)).isEqualTo("6654.40");
        mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(b)).cookie(cashier)).andExpect(status().isOk());
    }

    @Test
    void moneyTransferRetriedWithSameKeyMovesMoneyOnce() throws Exception {
        long b = branch();
        Cookie cashier = loginAs("CASHIER", b);
        MvcResult accs = mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(b)).cookie(cashier)).andReturn();
        long from = ((Number) JsonPath.read(accs.getResponse().getContentAsString(), "$[0].id")).longValue();
        long to = ((Number) JsonPath.read(accs.getResponse().getContentAsString(), "$[1].id")).longValue();
        send(post("/api/cash-ops"), cashier, "{\"branchId\":" + b + ",\"accountId\":" + from + ",\"direction\":\"IN\",\"itemId\":"
                + item("Boshqa kirim") + ",\"amount\":\"5000.00\"}").andExpect(status().isCreated());
        String key = UUID.randomUUID().toString();
        String body = "{\"branchId\":" + b + ",\"fromAccountId\":" + from + ",\"toAccountId\":" + to + ",\"amount\":\"3000.00\","
                + "\"clientRequestId\":\"" + key + "\"}";
        long io = id(send(post("/api/money-transfers"), cashier, body).andExpect(status().isCreated()).andReturn());
        // Qayta yuborish — oʻsha oʻtkazma (qoldiq 2 000 — yetmasa ham rad etilmaydi)
        send(post("/api/money-transfers"), cashier, body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) io));
        send(post("/api/money-transfers"), cashier, body.replace("3000.00", "300.00")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        assertThat(count("money_transfer", key)).isEqualTo(1);
        assertThat(moves("IO", io)).isEqualTo(2);
        assertThat(balance(from)).isEqualTo("2000.00");
        assertThat(balance(to)).isEqualTo("3000.00");
        String key2 = UUID.randomUUID().toString();
        long io2 = parallel(4, cashier, "/api/money-transfers", body.replace(key, key2).replace("3000.00", "500.00"), 201);
        assertThat(moves("IO", io2)).isEqualTo(2);
        assertThat(balance(from)).isEqualTo("1500.00");
        assertThat(balance(to)).isEqualTo("3500.00");
    }
}
