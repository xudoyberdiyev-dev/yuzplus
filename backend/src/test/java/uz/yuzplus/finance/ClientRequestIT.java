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
        String code = UniqueCodes.letters(3);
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

    /** Bir kalitli {@code n} ta parallel soʻrov natijalari (500 yoʻq). */
    private List<MvcResult> burst(int n, Cookie who, String url, String body) throws Exception {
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
        List<MvcResult> out = new ArrayList<>();
        for (Future<MvcResult> f : results) {
            out.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return out;
    }

    private List<Integer> parallelStatuses(int n, Cookie who, String url, String body) throws Exception {
        return burst(n, who, url, body).stream().map(r -> r.getResponse().getStatus()).toList();
    }

    /** Hammasi {@code expected} holat, hammasi bitta id. */
    private long parallel(int n, Cookie who, String url, String body, int expected) throws Exception {
        Set<Long> ids = new HashSet<>();
        for (MvcResult r : burst(n, who, url, body)) {
            assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
            ids.add(id(r));
        }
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
                + ",\"amount\":\"12345.60\",\"party\":\" Egasi \",\"note\":\"Yanvar\",\"baseNo\":\"B-1\",\"clientRequestId\":\"" + key + "\"}";

        long ko = id(send(post("/api/cash-ops"), cashier, out).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("POSTED")).andReturn());
        // Qayta «Oʻtkazish» — oʻsha operatsiya (qoldiq endi yetmasa ham rad etilmaydi: tekshiruv kalitdan keyin)
        send(post("/api/cash-ops"), cashier, out).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) ko));
        // Summa yoki modda boshqa — 409, ikkinchi chiqim yozilmaydi
        send(post("/api/cash-ops"), cashier, out.replace("12345.60", "2345.60")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        // Kimga, izoh, asos — oʻzgargani ham, oʻchirilgani ham
        for (String other : List.of(out.replace(" Egasi ", "Boshqa"), out.replace("Yanvar", "Fevral"), out.replace("Yanvar", ""),
                out.replace("\"baseNo\":\"B-1\",", ""))) {
            assertThat(other).isNotEqualTo(out);
            send(post("/api/cash-ops"), cashier, other).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("request.changed"));
        }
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
        send(post("/api/money-transfers"), cashier, body.replace("\"clientRequestId\"", "\"note\":\"Inkassa\",\"clientRequestId\""))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("request.changed"));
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

    private static String keyed(String body, String key) {
        return body.substring(0, body.length() - 1) + ",\"clientRequestId\":\"" + key + "\"}";
    }

    private String advanceOf(long branch, long customer, Cookie who) throws Exception {
        return JsonPath.read(mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + branch).param("customerId", "" + customer)
                .cookie(who)).andReturn().getResponse().getContentAsString(), "$.advance");
    }

    @Test
    void paymentRefsNoteAndUnreadableAmountAreNotSilentlyReplayed() throws Exception {
        long b = branch();
        long c = customer();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB rekvizit', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        for (String url : List.of("/api/payments/customer", "/api/payments/supplier")) {
            String party = url.endsWith("customer") ? "\"customerId\":" + c : "\"supplierId\":" + s;
            String body = keyed("{\"branchId\":" + b + "," + party + ",\"accountId\":" + k + ",\"amount\":\"5000\",\"payOrderNo\":\"77\","
                    + "\"bankDate\":\"2026-12-01\",\"checkNo\":\"15\",\"note\":\"Birinchi\"}", UUID.randomUUID().toString());
            long id = id(send(post(url), cashier, body).andExpect(status().isCreated()).andReturn());
            send(post(url), cashier, body.replace("\"77\"", "\" 77 \"")).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) id));
            // Rekvizit yoki izoh boshqa / olib tashlangan — jimgina eski hujjat qaytmaydi
            for (String changed : List.of(body.replace("\"77\"", "\"78\""), body.replace("2026-12-01", "2026-12-02"), body.replace("\"15\"", "\"16\""),
                    body.replace("Birinchi", "Ikkinchi"), body.replace(",\"note\":\"Birinchi\"", ""), body.replace("\"payOrderNo\":\"77\",", ""))) {
                send(post(url), cashier, changed).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("request.changed"))
                        .andExpect(jsonPath("$.ref.id").value((int) id));
            }
            // Kalit bor, summa oʻqib boʻlmaydi — 400 (eski hujjat qaytmaydi)
            send(post(url), cashier, body.replace("\"5000\"", "\"besh ming\"")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("payment.amountInvalid"));
            send(post(url), cashier, body.replace("\"5000\"", "null")).andExpect(status().isBadRequest());
        }
        send(post("/api/cash-ops"), cashier, keyed("{\"branchId\":" + b + ",\"accountId\":" + k + ",\"direction\":\"IN\",\"itemId\":"
                + item("Boshqa kirim") + ",\"amount\":\"1,2,3\"}", UUID.randomUUID().toString())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.amountInvalid"));
    }

    @Test
    void advanceOffsetRetriedWithSameKeyIsAppliedOnce() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "4000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("4000.00"));
        debt(b, c, 9_291_001L, "3000.00", today().minusDays(40));
        debt(b, c, 9_291_002L, "3000.00", today().plusDays(5));
        String url = "/api/advance-offsets/customer";
        String base = "{\"branchId\":" + b + ",\"counterpartyId\":" + c;
        String lines = base + ",\"allocations\":[{\"docType\":\"SV\",\"docId\":9291001,\"amount\":\"600\"},"
                + "{\"docType\":\"SV\",\"docId\":9291002,\"amount\":\"400\"}]}";
        String key = UUID.randomUUID().toString();
        String body = keyed(lines, key);
        long ah = id(send(post(url), cashier, body).andExpect(status().isCreated()).andExpect(jsonPath("$.amount").value("1000.00")).andReturn());
        send(post(url), cashier, body.replace("\"600\"", "\"600.00\"")).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) ah));
        // Jami oʻsha, taqsimot boshqa — farq ushlanadi; izoh va taqsimotsiz ham
        for (String changed : List.of(body.replace("\"600\"", "\"500\"").replace("\"400\"", "\"500\""), body.replace("\"400\"", "\"401\""),
                keyed(base + ",\"amount\":\"1000\"}", key), keyed(base + ",\"note\":\"x\"" + lines.substring(base.length()), key))) {
            send(post(url), cashier, changed).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("request.changed"))
                    .andExpect(jsonPath("$.ref.id").value((int) ah));
        }
        send(post(url), cashier, body.replace("\"400\"", "\"x\"")).andExpect(status().isBadRequest());
        send(post(url), loginAs("CASHIER", b), body).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("request.keyReused"));
        assertThat(count("advance_offset", key)).isEqualTo(1);
        assertThat(advanceOf(b, c, cashier)).isEqualTo("3000.00");

        // Parallel, «koʻpi bilan» summa: bitta AH, avans bir marta kamayadi
        String key2 = UUID.randomUUID().toString();
        long ah2 = parallel(4, cashier, url, keyed(base + ",\"amount\":\"500\"}", key2), 201);
        assertThat(count("advance_offset", key2)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM party_ledger WHERE doc_type = 'AH' AND doc_id = :i").param("i", ah2).query(Long.class).single())
                .isEqualTo(2);
        assertThat(advanceOf(b, c, cashier)).isEqualTo("2500.00");

        // Soʻralgan summa avansdan katta (yozilgani — 2 500): takror — oʻsha AH; boshqa chegara yoki «hammasi» — 409
        String key3 = UUID.randomUUID().toString();
        String cap = keyed(base + ",\"amount\":\"9000\"}", key3);
        long ah3 = id(send(post(url), cashier, cap).andExpect(status().isCreated()).andExpect(jsonPath("$.amount").value("2500.00")).andReturn());
        send(post(url), cashier, cap).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) ah3));
        send(post(url), cashier, cap.replace("9000", "8000")).andExpect(jsonPath("$.code").value("request.changed"));
        send(post(url), cashier, keyed(base + "}", key3)).andExpect(jsonPath("$.code").value("request.changed"));
        assertThat(advanceOf(b, c, cashier)).isEqualTo("0.00");
        assertThat(debtOf(b, c)).isEqualTo("2000.00");
    }

    @Test
    void branchPaymentRetriedWithSameKeyMovesMoneyAndDebtOnce() throws Exception {
        long a = branch();
        long b = branch();
        Cookie manager = loginAs("BRANCH_MANAGER", a);
        long ka = kassa(manager, a);
        long kb = kassa(loginAs("BRANCH_MANAGER", b), b);
        jdbc.sql("""
                INSERT INTO branch_ledger (debtor_branch_id, creditor_branch_id, amount, doc_type, doc_id, doc_number, created_by)
                SELECT :d, :c, 10000, 'FS', 1, 'FS-TST-000001', min(id) FROM employee WHERE branch_id = :d""")
                .param("d", a).param("c", b).update();
        send(post("/api/cash-ops"), manager, "{\"branchId\":" + a + ",\"accountId\":" + ka + ",\"direction\":\"IN\",\"itemId\":"
                + item("Boshqa kirim") + ",\"amount\":\"8000\"}").andExpect(status().isCreated());
        String key = UUID.randomUUID().toString();
        String body = keyed("{\"payerBranchId\":" + a + ",\"payeeBranchId\":" + b + ",\"fromAccountId\":" + ka + ",\"toAccountId\":" + kb
                + ",\"amount\":\"6000\"}", key);
        long p = id(send(post("/api/branch-payments"), manager, body).andExpect(status().isCreated()).andReturn());
        // Qoldiq (2 000) va qarz (4 000) endi yetmaydi — takror baribir oʻsha toʻlov
        send(post("/api/branch-payments"), manager, body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) p));
        send(post("/api/branch-payments"), manager, body.replace("\"6000\"", "\"600\"")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed")).andExpect(jsonPath("$.ref.id").value((int) p));
        send(post("/api/branch-payments"), manager, body.replace("\"6000\"", "\"6000\",\"note\":\"x\""))
                .andExpect(jsonPath("$.code").value("request.changed"));
        send(post("/api/branch-payments"), loginAs("BRANCH_MANAGER", a), body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));
        // Boshqa filial nomidan — kalit bilan ham 404
        send(post("/api/branch-payments"), loginAs("BRANCH_MANAGER", b), body).andExpect(status().isNotFound());
        assertThat(count("branch_payment", key)).isEqualTo(1);
        assertThat(moves("FIO", p)).isEqualTo(2);
        assertThat(balance(ka)).isEqualTo("2000.00");

        String key2 = UUID.randomUUID().toString();
        long p2 = parallel(4, manager, "/api/branch-payments", body.replace(key, key2).replace("\"6000\"", "\"500\""), 201);
        assertThat(moves("FIO", p2)).isEqualTo(2);
        assertThat(balance(ka)).isEqualTo("1500.00");
        assertThat(balance(kb)).isEqualTo("6500.00");
        assertThat(jdbc.sql("SELECT sum(amount)::numeric(18, 2)::text FROM branch_ledger WHERE debtor_branch_id = :a AND creditor_branch_id = :b")
                .param("a", a).param("b", b).query(String.class).single()).isEqualTo("3500.00");
    }

    private String shortageLeft(long branch, long employee) {
        return jdbc.sql("SELECT balance::text FROM employee_shortage_balance WHERE branch_id = :b AND employee_id = :e")
                .param("b", branch).param("e", employee).query(String.class).single();
    }

    @Test
    void shortageRepayAndWriteOffRetriedWithSameKeyAreWrittenOnce() throws Exception {
        long b = branch();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie director = loginAs("DIRECTOR", b);
        loginAs("DRIVER", b);
        long driver = jdbc.sql("SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE e.branch_id = :b AND r.code = 'DRIVER'")
                .param("b", b).query(Long.class).single();
        long k = kassa(cashier, b);
        jdbc.sql("INSERT INTO employee_shortage_balance (branch_id, employee_id, balance) VALUES (:b, :e, 1000)")
                .param("b", b).param("e", driver).update();

        String key = UUID.randomUUID().toString();
        String repay = keyed("{\"branchId\":" + b + ",\"employeeId\":" + driver + ",\"accountId\":" + k + ",\"amount\":\"300\"}", key);
        String ko = JsonPath.read(send(post("/api/shortages/repay"), cashier, repay).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(), "$.cashOp");
        send(post("/api/shortages/repay"), cashier, repay).andExpect(status().isOk()).andExpect(jsonPath("$.cashOp").value(ko));
        // Farq — 409, xabarda KO raqami; kassa boshqa boʻlsa ham
        for (String changed : List.of(repay.replace("\"300\"", "\"200\""), repay.replace("\"accountId\":" + k, "\"accountId\":" + (k + 1)),
                repay.replace("\"300\"", "\"300\",\"note\":\"x\""))) {
            MvcResult r = send(post("/api/shortages/repay"), cashier, changed).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("request.changed")).andReturn();
            assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains(ko);
        }
        send(post("/api/shortages/repay"), cashier, repay.replace("\"300\"", "\"x\"")).andExpect(status().isBadRequest());
        send(post("/api/shortages/repay"), loginAs("CASHIER", b), repay).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));
        assertThat(shortageLeft(b, driver)).isEqualTo("700.00");
        assertThat(balance(k)).isEqualTo("300.00");

        String key2 = UUID.randomUUID().toString();
        assertThat(parallelStatuses(4, cashier, "/api/shortages/repay", repay.replace(key, key2).replace("\"300\"", "\"100\""))).containsOnly(200);
        assertThat(count("employee_shortage", key2)).isEqualTo(1);
        assertThat(shortageLeft(b, driver)).isEqualTo("600.00");
        assertThat(balance(k)).isEqualTo("400.00");

        String key3 = UUID.randomUUID().toString();
        String off = keyed("{\"branchId\":" + b + ",\"employeeId\":" + driver + ",\"amount\":\"250\",\"reason\":\"Kechirildi\"}", key3);
        send(post("/api/shortages/write-off"), director, off).andExpect(status().isOk());
        send(post("/api/shortages/write-off"), director, off).andExpect(status().isOk());
        MvcResult changed = send(post("/api/shortages/write-off"), director, off.replace("\"250\"", "\"150\"")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed")).andReturn();
        assertThat(changed.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("250,00");
        send(post("/api/shortages/write-off"), director, off.replace("Kechirildi", "Boshqa sabab")).andExpect(status().isConflict());
        send(post("/api/shortages/write-off"), loginAs("DIRECTOR", b), off).andExpect(jsonPath("$.code").value("request.keyReused"));
        assertThat(count("employee_shortage", key3)).isEqualTo(1);
        String key4 = UUID.randomUUID().toString();
        assertThat(parallelStatuses(4, director, "/api/shortages/write-off", off.replace(key3, key4).replace("\"250\"", "\"50\""))).containsOnly(200);
        assertThat(count("employee_shortage", key4)).isEqualTo(1);
        assertThat(shortageLeft(b, driver)).isEqualTo("300.00");
        assertThat(balance(k)).isEqualTo("400.00");
    }

    /** Kassa kunini yopish kalitsiz ham takrorlanmaydi: ikkinchi soʻrov holat tekshiruvida toʻxtaydi. */
    @Test
    void cashCloseRetryNeverClosesTwice() throws Exception {
        long b = branch();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        String body = "{\"accountId\":" + k + ",\"denominations\":[]}";
        List<Integer> statuses = parallelStatuses(3, cashier, "/api/cash-close", body);
        assertThat(statuses.stream().filter(s -> s < 300).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(2);
        send(post("/api/cash-close"), cashier, body).andExpect(jsonPath("$.code").value("cashClose.pendingExists"));
        assertThat(jdbc.sql("SELECT count(*) FROM cash_day_close WHERE account_id = :a").param("a", k).query(Long.class).single()).isEqualTo(1);
    }
}
