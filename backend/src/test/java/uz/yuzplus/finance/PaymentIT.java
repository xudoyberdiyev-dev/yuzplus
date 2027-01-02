package uz.yuzplus.finance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/** MT: qoralama → o'tkazish (eng eski qarzdan / qo'lda, ortig'i avans, kassa qoldig'i) → bekor qilish; parallel o'tkazish. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PaymentIT {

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
                SELECT id, :c, 'MT sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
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
        String login = "mt" + UniqueCodes.hex(8);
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

    @Test
    void postAllocatesOldestFirstAdvanceAndCancelReverses() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie picker = loginAs("PICKER", b);
        long k = kassa(cashier, b);
        debt(b, c, 9_100_001L, "5000.00", today().minusDays(40));
        debt(b, c, 9_100_002L, "4000.00", today().plusDays(5));

        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.debt").value("9000.00"))
                .andExpect(jsonPath("$.lastPayment").doesNotExist())
                .andExpect(jsonPath("$.docs[0].docNumber").value("SV-TST-9100001"))
                .andExpect(jsonPath("$.docs[0].overdueDays").value(40));
        send(post("/api/payments/customer"), picker, draft(b, c, k, "7000")).andExpect(status().isForbidden());
        send(post("/api/payments/customer"), cashier, draft(b, c, k, "0")).andExpect(jsonPath("$.code").value("payment.amountInvalid"));

        // Avtomatik: 5 000 → eski, 2 000 → keyingisi
        long p1 = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "7000"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number", matchesPattern("MT-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn());
        assertThat(debtOf(b, c)).isEqualTo("9000.00");
        send(put("/api/payments/customer/" + p1), cashier, draft(b, c, k, "7000.00")).andExpect(status().isOk());
        send(post("/api/payments/customer/" + p1 + "/post"), cashier, "{}")
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.allocations[0].docNumber").value("SV-TST-9100001"))
                .andExpect(jsonPath("$.allocations[0].amount").value("5000.00"))
                .andExpect(jsonPath("$.allocations[1].amount").value("2000.00"))
                .andExpect(jsonPath("$.advance").value("0.00"));
        assertThat(debtOf(b, c)).isEqualTo("2000.00");
        assertThat(balance(k)).isEqualTo("7000.00");
        send(post("/api/payments/customer/" + p1 + "/post"), cashier, "{}").andExpect(jsonPath("$.code").value("payment.notDraft"));
        mvc.perform(get("/api/payments/customer/" + p1 + "/history").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("payment.create"))
                .andExpect(jsonPath("$[1].action").value("payment.update"))
                .andExpect(jsonPath("$[2].action").value("payment.post"))
                .andExpect(jsonPath("$[0].employee").isNotEmpty());
        mvc.perform(get("/api/payments/customer/" + p1 + "/history").cookie(picker)).andExpect(status().isForbidden());
        assertThatThrownBy(() -> jdbc.sql("UPDATE customer_payment SET amount = 1 WHERE id = :p").param("p", p1).update())
                .hasMessageContaining("oʻzgarmaydi");

        // Qo'lda taqsimot: ochiq qarzdan ko'p — xato; 1 500 → hujjatga, 1 500 — avans
        long p2 = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "3000")).andReturn());
        String alloc = "{\"allocations\":[{\"docType\":\"SV\",\"docId\":9100002,\"amount\":\"%s\"}]}";
        send(post("/api/payments/customer/" + p2 + "/post"), cashier, alloc.formatted("2500")).andExpect(jsonPath("$.code").value("payment.allocOverOpen"));
        send(post("/api/payments/customer/" + p2 + "/post"), cashier, alloc.formatted("1500"))
                .andExpect(jsonPath("$.allocations[0].amount").value("1500.00"))
                .andExpect(jsonPath("$.advance").value("1500.00"));
        assertThat(debtOf(b, c)).isEqualTo("-1000.00");
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.advance").value("1500.00"))
                .andExpect(jsonPath("$.docs[0].open").value("500.00"))
                .andExpect(jsonPath("$.docs[0].total").value("4000.00"))
                .andExpect(jsonPath("$.docs[0].returned").value("0.00"))
                .andExpect(jsonPath("$.docs[0].paid").value("3500.00"))
                .andExpect(jsonPath("$.lastPayment.id").value(p2))
                .andExpect(jsonPath("$.lastPayment.amount").value("3000.00"));
        // V2-M4-4: «Taqsimlanmagan pullar» — MT dagi 1 500 hech bir hujjatga yopilmagan; mijozda 500 ochiq qarz (AH bilan yopish mumkin)
        mvc.perform(get("/api/custody/unallocated").param("branchId", "" + b).cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/custody/unallocated").param("branchId", "" + b).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.docId == " + p2 + " && @.docType == 'MT')].amount").value(org.hamcrest.Matchers.hasItem("1500.00")))
                .andExpect(jsonPath("$[?(@.docId == " + p2 + ")].customerDebt").value(org.hamcrest.Matchers.hasItem("500.00")))
                .andExpect(jsonPath("$[?(@.docId == " + p2 + ")].days").value(org.hamcrest.Matchers.hasItem(0)))
                .andExpect(jsonPath("$[?(@.docId == " + p2 + ")].source").value(org.hamcrest.Matchers.hasItem("MANUAL")))
                .andExpect(jsonPath("$[?(@.docId == " + p2 + ")].acceptedBy").value(org.hamcrest.Matchers.hasItem("Sinov CASHIER")))
                .andExpect(jsonPath("$[?(@.docId == " + p1 + ")]").isEmpty());
        mvc.perform(get("/api/custody/unallocated").param("branchId", "" + b).param("minDays", "3").cookie(manager))
                .andExpect(jsonPath("$[?(@.docId == " + p2 + ")]").isEmpty());
        // V2-M4-5: yuk xati boʻyicha qarz — SV 9100002 da 500 ochiq, oxirgi toʻlovni kassir oʻtkazgan; 9100001 yopilgan — roʻyxatda yoʻq
        mvc.perform(get("/api/custody/waybills").param("branchId", "" + b).cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/custody/waybills").param("branchId", "" + b).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.saleId == 9100002)].debt").value(org.hamcrest.Matchers.hasItem("500.00")))
                .andExpect(jsonPath("$[?(@.saleId == 9100002)].total").value(org.hamcrest.Matchers.hasItem("4000.00")))
                .andExpect(jsonPath("$[?(@.saleId == 9100002)].cashier").value(org.hamcrest.Matchers.hasItem("Sinov CASHIER")))
                .andExpect(jsonPath("$[?(@.saleId == 9100001)]").isEmpty());
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "9100001").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value("5000.00"))
                .andExpect(jsonPath("$.settled").value("5000.00"))
                .andExpect(jsonPath("$.open").value("0.00"))
                .andExpect(jsonPath("$.overdueDays").value(0))
                .andExpect(jsonPath("$.payments.length()").value(1))
                .andExpect(jsonPath("$.payments[0].amount").value("5000.00"));
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "9100002").cookie(manager))
                .andExpect(jsonPath("$.total").value("4000.00"))
                .andExpect(jsonPath("$.settled").value("3500.00"))
                .andExpect(jsonPath("$.open").value("500.00"))
                .andExpect(jsonPath("$.payments.length()").value(2));
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "9199999").cookie(cashier))
                .andExpect(status().isNotFound());

        // Bekor qilish: faqat ruxsat bilan; qarz va kassa teskari
        send(post("/api/payments/customer/" + p2 + "/cancel"), cashier, "{\"reason\":\"Xato\"}").andExpect(status().isForbidden());
        send(post("/api/payments/customer/" + p2 + "/cancel"), manager, "{\"reason\":\"Xato summa\"}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(get("/api/custody/unallocated").param("branchId", "" + b).cookie(manager))
                .andExpect(jsonPath("$[?(@.docId == " + p2 + " && @.docType == 'MT')]").isEmpty());
        assertThat(debtOf(b, c)).isEqualTo("2000.00");
        assertThat(balance(k)).isEqualTo("7000.00");
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.advance").value("0.00"))
                .andExpect(jsonPath("$.docs[0].open").value("2000.00"));
        assertThat(jdbc.sql("SELECT count(*) FROM money_move WHERE account_id = :a").param("a", k).query(Long.class).single()).isEqualTo(3);
        mvc.perform(get("/api/payments/customer").param("branchId", "" + b).cookie(cashier)).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void tooLargeOrOverPreciseAmountIsRejectedWith400AndNothingIsCreated() throws Exception {
        // NUMERIC(18,2) ga sigʻmaydigan summa avval bazada «numeric field overflow» → 500 berardi.
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        for (String bad : List.of("99999999999999999999.99", "10000000000000000", "9999999999999999.995", "1E999999999", "1.005")) {
            send(post("/api/payments/customer"), cashier, draft(b, c, k, bad))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("payment.amountInvalid"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM customer_payment WHERE customer_id = :c").param("c", c).query(Long.class).single()).isZero();
        // chegaraning oʻzi sigʻadi (qoralama yaratiladi)
        send(post("/api/payments/customer"), cashier, draft(b, c, k, "9999999999999999.99")).andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT amount::text FROM customer_payment WHERE customer_id = :c").param("c", c).query(String.class).single())
                .isEqualTo("9999999999999999.99");
    }

    @Test
    void cancelFailsWhenCashAlreadySpentAndParallelPostsNeverOverAllocate() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        debt(b, c, 9_200_001L, "5000.00", today().minusDays(1));

        int n = 6;
        List<Long> ids = new ArrayList<>();
        List<Cookie> who = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ids.add(id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "2000")).andReturn()));
            who.add(loginAs("CASHIER", b));
        }
        ExecutorService pool = uz.yuzplus.TestTenants.pool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long id = ids.get(i);
            Cookie session = who.get(i);
            Callable<Integer> task = () -> {
                go.await();
                return send(post("/api/payments/customer/" + id + "/post"), session, "{}").andReturn().getResponse().getStatus();
            };
            results.add(pool.submit(task));
        }
        go.countDown();
        for (Future<Integer> f : results) {
            assertThat(f.get()).isEqualTo(200);
        }
        pool.shutdown();
        // 6 × 2 000 = 12 000: hujjatga aniq 5 000 taqsimlangan, 7 000 — avans
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM customer_payment_alloc WHERE doc_id = 9200001").query(String.class).single())
                .isEqualTo("5000.00");
        assertThat(jdbc.sql("SELECT sum(advance)::text FROM customer_payment WHERE id IN (:ids)").param("ids", ids).query(String.class).single())
                .isEqualTo("7000.00");
        assertThat(debtOf(b, c)).isEqualTo("-7000.00");
        assertThat(balance(k)).isEqualTo("12000.00");

        // Kassadan pul chiqib ketgan bo'lsa — bekor qilinmaydi (qoldiq manfiy bo'lmaydi)
        jdbc.sql("UPDATE money_account SET balance = 1000 WHERE id = :a").param("a", k).update();
        send(post("/api/payments/customer/" + ids.getFirst() + "/cancel"), manager, "{\"reason\":\"Qaytarish\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("money.insufficient"));
        assertThat(debtOf(b, c)).isEqualTo("-7000.00");
        assertThatThrownBy(() -> jdbc.sql("UPDATE money_account SET balance = -1 WHERE id = :a").param("a", k).update())
                .hasMessageContaining("check");
    }

    @Test
    void supplierPaymentApprovalFlowAllocatesReceiptsAndChecksCash() throws Exception {
        long b = branch();
        long c = customer();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB sinov', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        Cookie admin = loginAs("ADMIN", b);
        long k = kassa(cashier, b);
        for (long[] kr : new long[][] {{9_300_001L, 8000, -10}, {9_300_002L, 3000, 5}}) {
            jdbc.sql("""
                    INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                    VALUES (:b, :s, 'SUPPLIER', :a, :d, 'KR', :i, :n)""")
                    .param("b", b).param("s", s).param("a", kr[1]).param("d", java.sql.Date.valueOf(today().plusDays(kr[2])))
                    .param("i", kr[0]).param("n", "KR-TST-" + kr[0]).update();
        }
        String body = "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"amount\":\"%s\"}";
        send(post("/api/payments/supplier"), cashier, body.formatted("5000").replace("\"supplierId\":" + s, "\"supplierId\":" + c))
                .andExpect(jsonPath("$.code").value("payment.supplierUnknown"));
        long y1 = id(send(post("/api/payments/supplier"), cashier, body.formatted("5000"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number", matchesPattern("YT-[A-Z]{3}-\\d{6}")))
                .andReturn());
        send(post("/api/payments/supplier/" + y1 + "/send"), cashier, "").andExpect(jsonPath("$.status").value("PENDING"));
        // Bildirishnoma: YT tasdig'i kutmoqda — payments.ytApprove egalariga (Q12-4: Direktor va Bosh admin; Filial rahbariga emas)
        assertThat(jdbc.sql("""
                SELECT count(*) FROM notification n JOIN employee e ON e.id = n.employee_id JOIN role r ON r.id = e.role_id
                WHERE n.kind = 'ytpayment.approval' AND n.title LIKE :t AND r.code = 'BRANCH_MANAGER'""")
                .param("t", "%" + jdbc.sql("SELECT number FROM supplier_payment WHERE id = :id").param("id", y1).query(String.class).single())
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("""
                SELECT count(*) FROM notification n JOIN employee e ON e.id = n.employee_id JOIN role r ON r.id = e.role_id
                WHERE n.kind = 'ytpayment.approval' AND n.title LIKE :t AND r.code = 'ADMIN'""")
                .param("t", "%" + jdbc.sql("SELECT number FROM supplier_payment WHERE id = :id").param("id", y1).query(String.class).single())
                .query(Integer.class).single()).isPositive();
        send(post("/api/payments/supplier/" + y1 + "/approve"), cashier, "{}").andExpect(status().isForbidden());
        send(post("/api/payments/supplier/" + y1 + "/approve"), manager, "{}").andExpect(status().isForbidden());
        // Kassada pul yo'q — o'tkazilmaydi
        send(post("/api/payments/supplier/" + y1 + "/approve"), admin, "{}").andExpect(jsonPath("$.code").value("money.insufficient"));
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "20000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.status").value("POSTED"));
        send(post("/api/payments/supplier/" + y1 + "/approve"), admin, "{}")
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.allocations[0].docNumber").value("KR-TST-9300001"))
                .andExpect(jsonPath("$.allocations[0].amount").value("5000.00"));
        assertThat(balance(k)).isEqualTo("15000.00");
        String supplierDebt = "SELECT sum(amount)::text FROM party_ledger WHERE branch_id = :b AND counterparty_id = :s AND side = 'SUPPLIER'";
        assertThat(jdbc.sql(supplierDebt).param("b", b).param("s", s).query(String.class).single()).isEqualTo("6000.00");

        // Tasdiqsiz o'tkazish — faqat ytDirect (Direktor); ortig'i avans
        long y2 = id(send(post("/api/payments/supplier"), cashier, body.formatted("7000")).andReturn());
        send(post("/api/payments/supplier/" + y2 + "/post"), cashier, "{}").andExpect(status().isForbidden());
        send(post("/api/payments/supplier/" + y2 + "/post"), director, "{}")
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.allocations.length()").value(2))
                .andExpect(jsonPath("$.advance").value("1000.00"));
        assertThat(balance(k)).isEqualTo("8000.00");
        assertThat(jdbc.sql(supplierDebt).param("b", b).param("s", s).query(String.class).single()).isEqualTo("-1000.00");

        // Qaytarish (sabab bilan) va bekor qilish (teskari)
        long y3 = id(send(post("/api/payments/supplier"), cashier, body.formatted("100")).andReturn());
        send(post("/api/payments/supplier/" + y3 + "/send"), cashier, "").andExpect(status().isOk());
        send(post("/api/payments/supplier/" + y3 + "/return"), manager, "{\"reason\":\"x\"}").andExpect(status().isForbidden());
        send(post("/api/payments/supplier/" + y3 + "/return"), director, "{\"reason\":\"Hisob raqami xato\"}")
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.returnedReason").value("Hisob raqami xato"));
        send(post("/api/payments/supplier/" + y2 + "/cancel"), manager, "{\"reason\":\"Ikki marta toʻlandi\"}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(balance(k)).isEqualTo("15000.00");
        assertThat(jdbc.sql(supplierDebt).param("b", b).param("s", s).query(String.class).single()).isEqualTo("6000.00");
        mvc.perform(get("/api/payments/supplier/open-docs").param("branchId", "" + b).param("supplierId", "" + s).cookie(cashier))
                .andExpect(jsonPath("$.docs[0].open").value("3000.00"))
                .andExpect(jsonPath("$.docs[1].open").value("3000.00"))
                .andExpect(jsonPath("$.advance").value("0.00"));
    }

    /** Avansi AH da ishlatilgan MT bekor qilinmaydi; AH bekor qilingach yoki avansi ishlatilmagan boshqa MT — bekor boʻladi. Parallel ham. */
    @Test
    void paymentWithOffsetAdvanceIsNotCancelledUntilOffsetIs() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        List<Long> mt = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            long id = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "1000")).andReturn());
            send(post("/api/payments/customer/" + id + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("1000.00"));
            mt.add(id);
        }
        debt(b, c, 9_650_001L, "800.00", today().minusDays(3));
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":" + c + "}";
        MvcResult ah = send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("800.00")).andReturn();
        String number = JsonPath.read(ah.getResponse().getContentAsString(), "$.number");
        long used = jdbc.sql("SELECT advance_doc_id FROM advance_offset_line WHERE offset_id = :o").param("o", id(ah)).query(Long.class).single();
        long free = mt.stream().filter(x -> x != used).findFirst().orElseThrow();

        send(post("/api/payments/customer/" + used + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.advanceUsed"))
                .andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString(number)));
        assertThat(debtOf(b, c)).isEqualTo("-1200.00");
        assertThat(balance(k)).isEqualTo("2000.00");
        send(post("/api/payments/customer/" + free + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/advance-offsets/" + id(ah) + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/payments/customer/" + used + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(debtOf(b, c)).isEqualTo("800.00");
        assertThat(docOpen(9_650_001L)).isEqualTo("800.00");

        // Parallel: AH yaratish va toʻlovni bekor qilish — aynan bittasi oʻtadi
        ExecutorService pool = uz.yuzplus.TestTenants.pool(2);
        try {
            for (int round = 0; round < 5; round++) {
                long c2 = customer();
                long doc = 9_650_010L + round;
                long id = id(send(post("/api/payments/customer"), cashier, draft(b, c2, k, "1000")).andReturn());
                send(post("/api/payments/customer/" + id + "/post"), cashier, "{}").andExpect(status().isOk());
                debt(b, c2, doc, "1000.00", today());
                CountDownLatch go = new CountDownLatch(1);
                Future<Integer> offset = pool.submit(() -> {
                    go.await();
                    return send(post("/api/advance-offsets/customer"), cashier, "{\"branchId\":" + b + ",\"counterpartyId\":" + c2 + "}")
                            .andReturn().getResponse().getStatus();
                });
                Future<Integer> cancel = pool.submit(() -> {
                    go.await();
                    return send(post("/api/payments/customer/" + id + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                            .andReturn().getResponse().getStatus();
                });
                go.countDown();
                assertThat(List.of(offset.get(), cancel.get())).isIn(List.of(201, 409), List.of(409, 200));
                boolean cancelled = cancel.get() == 200;
                assertThat(docOpen(doc)).isEqualTo(cancelled ? "1000.00" : "0.00");
                assertThat(debtOf(b, c2)).isEqualTo(cancelled ? "1000.00" : "0.00");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Hujjatning ochiq qismi (oʻzi + unga qoʻllanganlar). */
    private String docOpen(long docId) {
        return jdbc.sql("""
                SELECT sum(amount)::text FROM party_ledger
                WHERE (doc_type = 'SV' AND doc_id = :d AND applies_doc_type IS NULL) OR (applies_doc_type = 'SV' AND applies_doc_id = :d)""")
                .param("d", docId).query(String.class).single();
    }

    /** YT: avansi AH da ishlatilgan toʻlov — AH bekor qilinmaguncha bekor boʻlmaydi. */
    @Test
    void supplierPaymentWithOffsetAdvanceIsNotCancelledUntilOffsetIs() throws Exception {
        long b = branch();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB avans', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = kassa(cashier, b);
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, customer(), k, "5000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(status().isOk());
        long yt = id(send(post("/api/payments/supplier"), cashier,
                "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"amount\":\"1000\"}").andReturn());
        send(post("/api/payments/supplier/" + yt + "/post"), director, "{}").andExpect(jsonPath("$.advance").value("1000.00"));
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :s, 'SUPPLIER', 1500, current_date, 'KR', 9650101, 'KR-TST-9650101')""")
                .param("b", b).param("s", s).update();
        long ah = id(send(post("/api/advance-offsets/supplier"), cashier, "{\"branchId\":" + b + ",\"counterpartyId\":" + s + "}")
                .andExpect(jsonPath("$.amount").value("1000.00")).andReturn());

        send(post("/api/payments/supplier/" + yt + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.advanceUsed"));
        assertThat(balance(k)).isEqualTo("4000.00");
        send(post("/api/advance-offsets/" + ah + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/payments/supplier/" + yt + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(balance(k)).isEqualTo("5000.00");
    }

    /**
     * Eng uzun sabab (300 belgi): «Bekor: » + sabab = 307 — jurnal izohi ustunlari ({@code party_ledger.note}, {@code money_move.note},
     * VARCHAR 300) ga qisqartirilib yoziladi (avval 500 berardi); toʻliq sabab hujjatning {@code cancel_reason} ida.
     */
    @Test
    void longestCancelReasonFitsLedgerNotesForAdvanceOffsetAndSupplierPayment() throws Exception {
        long b = branch();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB uzun sabab', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = kassa(cashier, b);
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, customer(), k, "5000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(status().isOk());
        long yt = id(send(post("/api/payments/supplier"), cashier,
                "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"amount\":\"1000\"}").andReturn());
        send(post("/api/payments/supplier/" + yt + "/post"), director, "{}").andExpect(jsonPath("$.advance").value("1000.00"));
        long kr = UniqueCodes.nextLong(1_000_000L, 9_000_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :s, 'SUPPLIER', 1500, current_date, 'KR', :i, :n)""")
                .param("b", b).param("s", s).param("i", kr).param("n", "KR-TST-" + kr).update();
        long ah = id(send(post("/api/advance-offsets/supplier"), cashier, "{\"branchId\":" + b + ",\"counterpartyId\":" + s + "}").andReturn());
        String why = "ʻ".repeat(300);
        String body = "{\"reason\":\"" + why + "\"}";

        send(post("/api/advance-offsets/" + ah + "/cancel"), manager, body).andExpect(status().isOk());
        send(post("/api/payments/supplier/" + yt + "/cancel"), manager, body).andExpect(status().isOk());

        for (String type : List.of("AH", "YT")) {
            long doc = type.equals("AH") ? ah : yt;
            List<String> notes = jdbc.sql("SELECT note FROM party_ledger WHERE doc_type = :t AND doc_id = :i AND note LIKE 'Bekor: %'")
                    .param("t", type).param("i", doc).query(String.class).list();
            assertThat(notes).as(type).isNotEmpty().allSatisfy(n -> assertThat(n).startsWith("Bekor: ʻ").endsWith("ʻ…").hasSize(300));
        }
        assertThat(jdbc.sql("SELECT note FROM money_move WHERE doc_type = 'YT' AND doc_id = :i AND note LIKE 'Bekor: %'").param("i", yt)
                .query(String.class).list()).hasSize(1).allSatisfy(n -> assertThat(n).startsWith("Bekor: ʻ").endsWith("ʻ…").hasSize(300));
        assertThat(jdbc.sql("SELECT cancel_reason FROM advance_offset WHERE id = :i").param("i", ah).query(String.class).single()).isEqualTo(why);
        assertThat(jdbc.sql("SELECT cancel_reason FROM supplier_payment WHERE id = :i").param("i", yt).query(String.class).single()).isEqualTo(why);
        assertThat(balance(k)).isEqualTo("5000.00");
    }

    /** Hujjatga qoʻllangan yozuv (masalan, toʻliq qaytarish) — toʻlangan hujjatda avans hosil qiladi. */
    private void returned(long branch, long party, String side, String type, long docId, String appliesType, long appliesId, String amount) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number, applies_doc_type, applies_doc_id)
                VALUES (:b, :c, :s, CAST(:a AS NUMERIC), :t, :i, :n, :at, :ai)""")
                .param("b", branch).param("c", party).param("s", side).param("a", amount).param("t", type).param("i", docId)
                .param("n", type + "-TST-" + docId).param("at", appliesType).param("ai", appliesId)
                .update();
    }

    private void receiptDebt(long branch, long supplier, long docId, String amount) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :s, 'SUPPLIER', CAST(:a AS NUMERIC), current_date, 'KR', :i, :n)""")
                .param("b", branch).param("s", supplier).param("a", amount).param("i", docId).param("n", "KR-TST-" + docId)
                .update();
    }

    private String receiptOpen(long docId) {
        return jdbc.sql("""
                SELECT sum(amount)::text FROM party_ledger
                WHERE (doc_type = 'KR' AND doc_id = :d AND applies_doc_type IS NULL) OR (applies_doc_type = 'KR' AND applies_doc_id = :d)""")
                .param("d", docId).query(String.class).single();
    }

    /** Bilvosita: MT → SV1, SV1 toʻliq qaytgan, avansi AH bilan SV2 ga oʻtgan — AH bekor boʻlmaguncha MT bekor qilinmaydi. */
    @Test
    void paymentWhoseReturnedSaleAdvanceIsOffsetIsNotCancelledUntilOffsetIs() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        long sv1 = 9_651_001L;
        long sv2 = 9_651_002L;
        long sv3 = 9_651_003L;
        debt(b, c, sv1, "1000.00", today().minusDays(5));
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "1000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("0.00"));
        debt(b, c, sv3, "500.00", today().minusDays(4));
        long other = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "500")).andReturn());
        send(post("/api/payments/customer/" + other + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("0.00"));
        returned(b, c, "CUSTOMER", "QM", 9_651_004L, "SV", sv1, "-1000.00");
        debt(b, c, sv2, "1000.00", today());
        MvcResult ah = send(post("/api/advance-offsets/customer"), cashier, "{\"branchId\":" + b + ",\"counterpartyId\":" + c + "}")
                .andExpect(jsonPath("$.amount").value("1000.00")).andReturn();
        String number = JsonPath.read(ah.getResponse().getContentAsString(), "$.number");

        send(post("/api/payments/customer/" + mt + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.advanceUsed"))
                .andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString(number)));
        assertThat(docOpen(sv1)).isEqualTo("0.00");
        assertThat(docOpen(sv2)).isEqualTo("0.00");
        assertThat(balance(k)).isEqualTo("1500.00");
        // AH ga aloqasi yoʻq toʻlov toʻsilmaydi
        send(post("/api/payments/customer/" + other + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(docOpen(sv3)).isEqualTo("500.00");

        send(post("/api/advance-offsets/" + id(ah) + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/payments/customer/" + mt + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(docOpen(sv1)).isEqualTo("0.00");
        assertThat(docOpen(sv2)).isEqualTo("1000.00");
        assertThat(debtOf(b, c)).isEqualTo("1500.00");
        assertThat(balance(k)).isEqualTo("0.00");
    }

    /** YT → KR1, KR1 toʻliq qaytgan, avansi AH bilan KR2 ga: ketma-ket ham, parallel ham KR2 soxta toʻlangan boʻlib qolmaydi. */
    @Test
    void supplierPaymentWhoseReturnedReceiptAdvanceIsOffsetIsNotCancelled() throws Exception {
        long b = branch();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = kassa(cashier, b);
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, customer(), k, "9000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(status().isOk());
        ExecutorService pool = uz.yuzplus.TestTenants.pool(2);
        try {
            for (int round = 0; round < 6; round++) {
                long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB qaytgan', true) RETURNING id")
                        .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                        .query(Long.class).single();
                long kr1 = 9_651_100L + round * 10L;
                long kr2 = kr1 + 1;
                receiptDebt(b, s, kr1, "1000.00");
                long yt = id(send(post("/api/payments/supplier"), cashier,
                        "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"amount\":\"1000\"}").andReturn());
                send(post("/api/payments/supplier/" + yt + "/post"), director, "{}").andExpect(jsonPath("$.advance").value("0.00"));
                returned(b, s, "SUPPLIER", "QY", kr1 + 2, "KR", kr1, "-1000.00");
                receiptDebt(b, s, kr2, "1000.00");
                String offsetBody = "{\"branchId\":" + b + ",\"counterpartyId\":" + s + "}";
                if (round == 0) {
                    long ah = id(send(post("/api/advance-offsets/supplier"), cashier, offsetBody)
                            .andExpect(jsonPath("$.amount").value("1000.00")).andReturn());
                    send(post("/api/payments/supplier/" + yt + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                            .andExpect(status().isConflict())
                            .andExpect(jsonPath("$.code").value("payment.advanceUsed"));
                    assertThat(receiptOpen(kr1)).isEqualTo("0.00");
                    send(post("/api/advance-offsets/" + ah + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
                    send(post("/api/payments/supplier/" + yt + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
                    assertThat(receiptOpen(kr1)).isEqualTo("0.00");
                    assertThat(receiptOpen(kr2)).isEqualTo("1000.00");
                    continue;
                }
                CountDownLatch go = new CountDownLatch(1);
                Future<Integer> offset = pool.submit(() -> {
                    go.await();
                    return send(post("/api/advance-offsets/supplier"), cashier, offsetBody).andReturn().getResponse().getStatus();
                });
                Future<Integer> cancel = pool.submit(() -> {
                    go.await();
                    return send(post("/api/payments/supplier/" + yt + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                            .andReturn().getResponse().getStatus();
                });
                go.countDown();
                assertThat(List.of(offset.get(), cancel.get())).isIn(List.of(201, 409), List.of(409, 200));
                assertThat(receiptOpen(kr1)).isEqualTo("0.00");
                assertThat(receiptOpen(kr2)).isEqualTo(cancel.get() == 200 ? "1000.00" : "0.00");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Bitta BQ da ikki mijoz: B ning BQ avansidan qilingan AH si A ning shu BQ ga taqsimlangan MT sini toʻsmaydi, A ning oʻz AH si — toʻsadi. */
    @Test
    void foreignOffsetOnSharedOpeningDocDoesNotBlockPaymentCancel() throws Exception {
        long b = branch();
        long a = customer();
        long other = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        long bq = 9_652_001L;
        opening(b, a, bq, "1000.00");
        opening(b, other, bq, "-700.00");
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, a, k, "1000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("0.00"));
        debt(b, other, 9_652_002L, "700.00", today());
        send(post("/api/advance-offsets/customer"), cashier, "{\"branchId\":" + b + ",\"counterpartyId\":" + other + "}")
                .andExpect(jsonPath("$.amount").value("700.00"));
        returned(b, a, "CUSTOMER", "QM", 9_652_003L, "BQ", bq, "-400.00");
        debt(b, a, 9_652_004L, "400.00", today());
        long own = id(send(post("/api/advance-offsets/customer"), cashier, "{\"branchId\":" + b + ",\"counterpartyId\":" + a + "}")
                .andExpect(jsonPath("$.amount").value("400.00")).andReturn());

        send(post("/api/payments/customer/" + mt + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.advanceUsed"));
        send(post("/api/advance-offsets/" + own + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/payments/customer/" + mt + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(debtOf(b, a)).isEqualTo("1000.00");
        assertThat(debtOf(b, other)).isEqualTo("0.00");
        assertThat(docOpen(9_652_002L)).isEqualTo("0.00");
        assertThat(balance(k)).isEqualTo("0.00");
    }

    private void opening(long branch, long customer, long docId, String amount) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), 'BQ', :i, :n)""")
                .param("b", branch).param("c", customer).param("a", amount).param("i", docId).param("n", "BQ-TST-" + docId)
                .update();
    }

    /** MT → AH1 → SV2 → qaytarish → AH2 → SV3: AH1 bekor boʻlmaydi, zanjir oxiridan — boʻladi. */
    @Test
    void offsetWhoseClosedSaleAdvanceIsOffsetAgainIsCancelledOnlyFromTheEnd() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        long sv2 = 9_652_011L;
        long sv3 = 9_652_012L;
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":" + c + "}";
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "1000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("1000.00"));
        debt(b, c, sv2, "1000.00", today());
        long ah1 = id(send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("1000.00")).andReturn());
        returned(b, c, "CUSTOMER", "QM", 9_652_013L, "SV", sv2, "-1000.00");
        debt(b, c, sv3, "1000.00", today());
        MvcResult second = send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("1000.00")).andReturn();
        String number = JsonPath.read(second.getResponse().getContentAsString(), "$.number");

        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("advance.usedLater"))
                .andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString(number)));
        assertThat(docOpen(sv2)).isEqualTo("0.00");
        assertThat(docOpen(sv3)).isEqualTo("0.00");

        send(post("/api/advance-offsets/" + id(second) + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/payments/customer/" + mt + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(docOpen(sv2)).isEqualTo("0.00");
        assertThat(docOpen(sv3)).isEqualTo("1000.00");
        assertThat(debtOf(b, c)).isEqualTo("1000.00");
        assertThat(balance(k)).isEqualTo("0.00");
    }

    /**
     * Aylanma: AH1 SV1 avansini SV2 ga oʻtkazgan, keyin SV2 qaytgan, SV1 qaytarilishi bekor boʻlgan va AH2 SV2 avansi bilan SV1 ni yopgan.
     * Ikkala AH bir-birining hujjatini ishlatadi, lekin boshi berk emas: avval AH2, soʻng AH1 bekor boʻladi.
     */
    @Test
    void circularOffsetsAreCancelledFromTheLatest() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        long sv1 = 9_652_041L;
        long sv2 = 9_652_042L;
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":" + c + "}";
        debt(b, c, sv1, "1000.00", today());
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "1000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("0.00"));
        returned(b, c, "CUSTOMER", "QM", 9_652_043L, "SV", sv1, "-1000.00");
        debt(b, c, sv2, "1000.00", today());
        long ah1 = id(send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("1000.00")).andReturn());
        returned(b, c, "CUSTOMER", "QM", 9_652_044L, "SV", sv2, "-1000.00");
        returned(b, c, "CUSTOMER", "QM", 9_652_043L, "SV", sv1, "1000.00");
        long ah2 = id(send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("1000.00")).andReturn());
        assertThat(docOpen(sv1)).isEqualTo("0.00");
        assertThat(docOpen(sv2)).isEqualTo("0.00");

        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("advance.usedLater"));
        send(post("/api/advance-offsets/" + ah2 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(docOpen(sv1)).isEqualTo("1000.00");
        assertThat(docOpen(sv2)).isEqualTo("-1000.00");
        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(docOpen(sv1)).isEqualTo("0.00");
        assertThat(docOpen(sv2)).isEqualTo("0.00");
        assertThat(debtOf(b, c)).isEqualTo("0.00");
        assertThat(balance(k)).isEqualTo("1000.00");
    }

    /** Bitta MT avansidan ikki mustaqil AH: birinchisi ikkinchisiga qaramay bekor boʻladi. */
    @Test
    void independentOffsetsOfOnePaymentAreCancelledSeparately() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":" + c + "}";
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "1000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("1000.00"));
        debt(b, c, 9_652_021L, "400.00", today());
        long ah1 = id(send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("400.00")).andReturn());
        debt(b, c, 9_652_022L, "600.00", today());
        send(post("/api/advance-offsets/customer"), cashier, body).andExpect(jsonPath("$.amount").value("600.00"));

        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(docOpen(9_652_021L)).isEqualTo("400.00");
        assertThat(docOpen(9_652_022L)).isEqualTo("0.00");
        assertThat(debtOf(b, c)).isEqualTo("0.00");
    }

    /** YB tomoni: YT → AH1 → KR2 → qaytarish → AH2 → KR3 — xuddi shu qoida. */
    @Test
    void supplierOffsetChainIsCancelledOnlyFromTheEnd() throws Exception {
        long b = branch();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'YB zanjir', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = kassa(cashier, b);
        long kr2 = 9_652_031L;
        long kr3 = 9_652_032L;
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, customer(), k, "5000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(status().isOk());
        long yt = id(send(post("/api/payments/supplier"), cashier,
                "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"amount\":\"1000\"}").andReturn());
        send(post("/api/payments/supplier/" + yt + "/post"), director, "{}").andExpect(jsonPath("$.advance").value("1000.00"));
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":" + s + "}";
        receiptDebt(b, s, kr2, "1000.00");
        long ah1 = id(send(post("/api/advance-offsets/supplier"), cashier, body).andExpect(jsonPath("$.amount").value("1000.00")).andReturn());
        returned(b, s, "SUPPLIER", "QY", 9_652_033L, "KR", kr2, "-1000.00");
        receiptDebt(b, s, kr3, "1000.00");
        long ah2 = id(send(post("/api/advance-offsets/supplier"), cashier, body).andExpect(jsonPath("$.amount").value("1000.00")).andReturn());

        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("advance.usedLater"));
        send(post("/api/advance-offsets/" + ah2 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/advance-offsets/" + ah1 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(receiptOpen(kr2)).isEqualTo("0.00");
        assertThat(receiptOpen(kr3)).isEqualTo("1000.00");
    }

    @Test
    void advanceOffsetClosesOldestDebtsAndParallelNeverOverOffsets() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        // Avval to'lov (hammasi avans), keyin qarzlar
        long mt = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "4000")).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(jsonPath("$.advance").value("4000.00"));
        debt(b, c, 9_600_001L, "3000.00", today().minusDays(40));
        debt(b, c, 9_600_002L, "2000.00", today().plusDays(5));
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":" + c + "%s}";

        mvc.perform(get("/api/advance-offsets/customer/preview").param("branchId", "" + b).param("counterpartyId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.advance").value("4000.00"))
                .andExpect(jsonPath("$.debt").value("5000.00"))
                .andExpect(jsonPath("$.available").value("4000.00"))
                .andExpect(jsonPath("$.lines.length()").value(2));
        send(post("/api/advance-offsets/customer"), cashier, body.formatted(",\"amount\":\"1000\""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number", matchesPattern("AH-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.lines[0].debtDocNumber").value("SV-TST-9600001"))
                .andExpect(jsonPath("$.amount").value("1000.00"));
        long ah2 = id(send(post("/api/advance-offsets/customer"), cashier, body.formatted(""))
                .andExpect(jsonPath("$.amount").value("3000.00"))
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andReturn());
        assertThat(debtOf(b, c)).isEqualTo("1000.00");
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.advance").value("0.00"))
                .andExpect(jsonPath("$.docs.length()").value(1))
                .andExpect(jsonPath("$.docs[0].docNumber").value("SV-TST-9600002"))
                .andExpect(jsonPath("$.docs[0].open").value("1000.00"));
        send(post("/api/advance-offsets/customer"), cashier, body.formatted("")).andExpect(jsonPath("$.code").value("advance.nothing"));

        // Bekor qilish: faqat ruxsat bilan; avans va qarzlar qaytadi, saldo o'zgarmaydi
        send(post("/api/advance-offsets/" + ah2 + "/cancel"), cashier, "{\"reason\":\"x\"}").andExpect(status().isForbidden());
        send(post("/api/advance-offsets/" + ah2 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(debtOf(b, c)).isEqualTo("1000.00");
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.advance").value("3000.00"))
                .andExpect(jsonPath("$.docs[0].open").value("2000.00"));
        mvc.perform(get("/api/advance-offsets/" + ah2).cookie(cashier))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelledBy").isNotEmpty());

        // Qo'lda taqsimot (prototip AdvanceDoc): faqat tanlangan hujjat, qoldiqdan oshmaydi, avansdan oshmaydi
        String manual = ",\"allocations\":[{\"docType\":\"SV\",\"docId\":%d,\"amount\":\"%s\"}]";
        send(post("/api/advance-offsets/customer"), cashier, body.formatted(manual.formatted(9_600_099L, "1")))
                .andExpect(jsonPath("$.code").value("advance.docUnknown"));
        send(post("/api/advance-offsets/customer"), cashier, body.formatted(manual.formatted(9_600_002L, "2000.01")))
                .andExpect(jsonPath("$.code").value("advance.overDoc"));
        send(post("/api/advance-offsets/customer"), cashier, body.formatted(manual.formatted(9_600_002L, "500")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value("500.00"))
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].debtDocNumber").value("SV-TST-9600002"));

        // Parallel: faqat bittasi hisobga oladi, qolganlari — «hisobga oladigan narsa yo'q»
        int n = 4;
        List<Cookie> who = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            who.add(loginAs("CASHIER", b));
        }
        ExecutorService pool = uz.yuzplus.TestTenants.pool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (Cookie session : who) {
            Callable<Integer> task = () -> {
                go.await();
                return send(post("/api/advance-offsets/customer"), session, body.formatted("")).andReturn().getResponse().getStatus();
            };
            results.add(pool.submit(task));
        }
        go.countDown();
        int created = 0;
        for (Future<Integer> f : results) {
            int st = f.get();
            assertThat(st).isIn(201, 409);
            created += st == 201 ? 1 : 0;
        }
        pool.shutdown();
        assertThat(created).isEqualTo(1);
        assertThat(debtOf(b, c)).isEqualTo("1000.00");
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(jsonPath("$.advance").value("0.00"))
                .andExpect(jsonPath("$.docs[0].open").value("1000.00"));
    }
    @Test
    void overviewListsMtAndYtInBranchScope() throws Exception {
        long b = branch();
        long other = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie stranger = loginAs("BRANCH_MANAGER", other);
        long k = kassa(cashier, b);
        debt(b, c, 9_300_001L, "1000.00", today().minusDays(3));
        String withRefs = draft(b, c, k, "1500").replace("}", ",\"payOrderNo\":\" 0702 \",\"bankDate\":\"" + today() + "\",\"checkNo\":\"\"}");
        long p1 = id(send(post("/api/payments/customer"), cashier, withRefs).andReturn());
        mvc.perform(get("/api/payments/customer/" + p1).cookie(cashier))
                .andExpect(jsonPath("$.payOrderNo").value("0702"))
                .andExpect(jsonPath("$.bankDate").value(today().toString()))
                .andExpect(jsonPath("$.checkNo").doesNotExist());
        send(post("/api/payments/customer/" + p1 + "/post"), cashier, "{}").andExpect(jsonPath("$.status").value("POSTED"));
        long sup = customer();
        String ytNo = "YT-TST-" + p1;
        jdbc.sql("""
                INSERT INTO supplier_payment (number, branch_id, supplier_id, account_id, payment_date, amount, status, created_by)
                SELECT :n, :b, :s, :a, :d, 700, 'PENDING', id FROM employee ORDER BY id LIMIT 1""")
                .param("n", ytNo).param("b", b).param("s", sup).param("a", k).param("d", java.sql.Date.valueOf(today())).update();

        mvc.perform(get("/api/payments/overview").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value(today().toString()))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[?(@.kind == 'MT')].amount").value("1500.00"))
                .andExpect(jsonPath("$.rows[?(@.kind == 'MT')].allocated").value("1000.00"))
                .andExpect(jsonPath("$.rows[?(@.kind == 'MT')].advance").value("500.00"))
                .andExpect(jsonPath("$.rows[?(@.kind == 'MT')].status").value("POSTED"))
                .andExpect(jsonPath("$.rows[?(@.kind == 'MT')].accountKind").value("CASH"))
                .andExpect(jsonPath("$.rows[?(@.kind == 'MT')].payOrderNo").value("0702"))
                .andExpect(jsonPath("$.rows[?(@.kind == 'YT')].number").value(ytNo))
                .andExpect(jsonPath("$.rows[?(@.kind == 'YT')].status").value("PENDING"));
        mvc.perform(get("/api/payments/overview").param("from", today().plusDays(1).toString()).cookie(cashier))
                .andExpect(jsonPath("$.rows.length()").value(0));
        // Boshqa filial xodimi filial parametrini bersa ham koʻrmaydi
        mvc.perform(get("/api/payments/overview").param("branchId", "" + b).cookie(stranger))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(0));
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
    private static final byte[] PDF = "%PDF-1.4 sinov".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private ResultActions upload(long payment, Cookie who, String name, String type, byte[] data) throws Exception {
        return mvc.perform(multipart("/api/payments/customer/" + payment + "/receipts").file(new MockMultipartFile("file", name, type, data))
                .with(csrf()).cookie(who));
    }

    /** V2-M4-8: MT cheki — tur/hajm/mazmun tekshiruvi, 5 ta chegarasi, filial, oʻchirish faqat qoralamada, bekor qilinganga qoʻshilmaydi. */
    @Test
    void paymentReceiptsAreEvidenceOnlyDraftCanDelete() throws Exception {
        long b = branch();
        long other = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie stranger = loginAs("CASHIER", other);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie picker = loginAs("PICKER", b);
        long k = kassa(cashier, b);
        debt(b, c, 9_300_001L, "5000.00", today().minusDays(3));
        long p = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "3000")).andExpect(status().isCreated()).andReturn());

        // Notoʻgʻri tur, mazmuni mos kelmaydigan fayl, boʻsh fayl
        upload(p, cashier, "a.txt", "text/plain", "salom".getBytes()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.receiptInvalid"));
        upload(p, cashier, "a.png", "image/png", "%PDF-soxta".getBytes()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.receiptInvalid"));
        upload(p, cashier, "a.png", "image/png", new byte[0]).andExpect(status().isBadRequest());
        upload(p, cashier, "a.jpg", "image/jpeg", PNG).andExpect(status().isBadRequest());
        upload(p, cashier, "a.webp", "image/webp", PNG).andExpect(status().isBadRequest());
        byte[] big = new byte[5 * 1024 * 1024 + 1];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        upload(p, cashier, "big.png", "image/png", big).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.receiptInvalid"));
        // Boshqa filial — koʻrinmaydi; ruxsatsiz rol — 403
        upload(p, stranger, "a.png", "image/png", PNG).andExpect(status().isNotFound());
        upload(p, picker, "a.png", "image/png", PNG).andExpect(status().isForbidden());

        long r1 = id(upload(p, cashier, "chek.png", "image/png", PNG).andExpect(status().isCreated()).andReturn());
        long r2 = id(upload(p, cashier, "bank.pdf", "application/pdf", PDF).andExpect(status().isCreated()).andReturn());
        mvc.perform(get("/api/payments/customer/" + p + "/receipts").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(r1))
                .andExpect(jsonPath("$[0].contentType").value("image/png"))
                .andExpect(jsonPath("$[1].contentType").value("application/pdf"))
                .andExpect(jsonPath("$[1].sizeBytes").value(PDF.length));
        mvc.perform(get("/api/payments/customer/" + p + "/receipts").cookie(stranger)).andExpect(status().isNotFound());
        MvcResult f = mvc.perform(get("/api/payments/customer/" + p + "/receipts/" + r1).cookie(cashier))
                .andExpect(status().isOk()).andReturn();
        assertThat(f.getResponse().getContentType()).isEqualTo("image/png");
        assertThat(f.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(f.getResponse().getContentAsByteArray()).isEqualTo(PNG);
        mvc.perform(get("/api/payments/customer/" + p + "/receipts/" + r1).cookie(stranger)).andExpect(status().isNotFound());

        // 5 tadan ortigʻi — yoʻq
        for (int i = 0; i < 3; i++) {
            upload(p, cashier, "x.png", "image/png", PNG).andExpect(status().isCreated());
        }
        upload(p, cashier, "x.png", "image/png", PNG).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.receiptTooMany"));

        // Qoralamada oʻchirish mumkin (tarixda qoladi); faqat payments.mt bilan
        mvc.perform(delete("/api/payments/customer/" + p + "/receipts/" + r2).with(csrf()).cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/payments/customer/" + p + "/receipts/" + r2).with(csrf()).cookie(cashier)).andExpect(status().isNoContent());
        mvc.perform(delete("/api/payments/customer/" + p + "/receipts/" + r2).with(csrf()).cookie(cashier)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/" + p + "/history").cookie(manager))
                .andExpect(jsonPath("$[?(@.action == 'payment.receiptAdd')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.action == 'payment.receiptDelete')]").isNotEmpty());

        // Oʻtkazilgandan keyin oʻchirib boʻlmaydi (servis ham, baza trigger’i ham), lekin qoʻshish mumkin
        send(post("/api/payments/customer/" + p + "/post"), cashier, "{}").andExpect(status().isOk());
        mvc.perform(delete("/api/payments/customer/" + p + "/receipts/" + r1).with(csrf()).cookie(cashier)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.receiptLocked"));
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM customer_payment_receipt WHERE id = :r").param("r", r1).update())
                .hasMessageContaining("qoralama");
        assertThatThrownBy(() -> jdbc.sql("UPDATE customer_payment_receipt SET size_bytes = 1 WHERE id = :r").param("r", r1).update())
                .hasMessageContaining("oʻzgartirib");

        // Bekor qilingan MT ga yangi chek qoʻshilmaydi
        long p2 = id(send(post("/api/payments/customer"), cashier, draft(b, c, k, "1000")).andReturn());
        send(post("/api/payments/customer/" + p2 + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        upload(p2, cashier, "c.png", "image/png", PNG).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("payment.receiptLocked"));
    }

    private long employeeOf(String role, long branch) {
        return jdbc.sql("SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = :r AND e.branch_id = :b ORDER BY e.id LIMIT 1")
                .param("r", role).param("b", branch).query(Long.class).single();
    }

    private void advance(long branch, long customer, long docId, String amount) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), 'MT', :i, :n)""")
                .param("b", branch).param("c", customer).param("a", amount).param("i", docId).param("n", "MT-TST-" + docId)
                .update();
    }

    /**
     * OK2: {@code clients.zoneOnly} operator — avansni hisobga olish (roʻyxat, ochish, oldindan koʻrish, tuzish, bekor qilish) va mijoz
     * ochiq qarzlari/avansi faqat oʻz zonasidagi mijozlar boʻyicha; zonasi yoʻq operator — hech narsa; Direktor — hammasi.
     */
    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZoneAdvanceOffsets() throws Exception {
        long b = branch();
        String sfx = UniqueCodes.hex(6);
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona " + sfx).query(Long.class).single();
        long foreign = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona " + sfx).query(Long.class).single();
        long cIn = customer();
        long cOut = customer();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", cIn).param("b", b).param("z", own).update();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", cOut).param("b", b).param("z", foreign).update();
        long doc = 9_900_000L + UniqueCodes.nextLong(9_000L) * 10;
        advance(b, cIn, doc + 1, "-500.00");
        advance(b, cOut, doc + 2, "-500.00");
        debt(b, cIn, doc + 3, "1000.00", today().minusDays(3));
        debt(b, cOut, doc + 4, "1000.00", today().minusDays(3));
        Cookie dir = loginAs("DIRECTOR", b);
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_AH", "OPERATOR", "clients.zoneOnly", "payments.view", "payments.mt",
                "payments.cancel");
        Cookie op = loginAs(zoneRole, b);
        long opId = employeeOf(zoneRole, b);
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :e)""")
                .param("z", own).param("e", opId)
                .update();
        Cookie noZone = loginAs(zoneRole, b);
        String body = "{\"branchId\":" + b + ",\"counterpartyId\":%d}";

        // Oʻz zonasi — oldindan koʻrish, ochiq qarzlar, tuzish
        mvc.perform(get("/api/advance-offsets/customer/preview").param("branchId", "" + b).param("counterpartyId", "" + cIn).cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value("500.00"));
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + cIn).cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.advance").value("500.00"));
        long ahIn = id(send(post("/api/advance-offsets/customer"), op, body.formatted(cIn)).andExpect(status().isCreated()).andReturn());
        // Begona zona — 404, hech narsa yozilmaydi
        mvc.perform(get("/api/advance-offsets/customer/preview").param("branchId", "" + b).param("counterpartyId", "" + cOut).cookie(op))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + cOut).cookie(op))
                .andExpect(status().isNotFound());
        send(post("/api/advance-offsets/customer"), op, body.formatted(cOut)).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM advance_offset WHERE counterparty_id = :c").param("c", cOut).query(Long.class).single()).isZero();
        long ahOut = id(send(post("/api/advance-offsets/customer"), dir, body.formatted(cOut)).andExpect(status().isCreated()).andReturn());

        // Roʻyxat va ochish
        mvc.perform(get("/api/advance-offsets/customer").param("branchId", "" + b).cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(ahIn));
        mvc.perform(get("/api/advance-offsets/" + ahIn).cookie(op)).andExpect(status().isOk());
        mvc.perform(get("/api/advance-offsets/" + ahOut).cookie(op)).andExpect(status().isNotFound());
        send(post("/api/advance-offsets/" + ahOut + "/cancel"), op, "{\"reason\":\"Xato\"}").andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT status FROM advance_offset WHERE id = :i").param("i", ahOut).query(String.class).single()).isNotEqualTo("CANCELLED");

        // Zonasi yoʻq operator
        mvc.perform(get("/api/advance-offsets/customer").param("branchId", "" + b).cookie(noZone)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/advance-offsets/" + ahIn).cookie(noZone)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + cIn).cookie(noZone))
                .andExpect(status().isNotFound());

        // Direktor — hammasi
        mvc.perform(get("/api/advance-offsets/customer").param("branchId", "" + b).cookie(dir)).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/advance-offsets/" + ahIn).cookie(dir)).andExpect(status().isOk());
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + cOut).cookie(dir))
                .andExpect(status().isOk());
    }

    /**
     * OK2: {@code clients.zoneOnly} operator — mijoz toʻlovlari (MT): roʻyxat, ochish, tarix, cheklar, tuzish, tahrirlash, oʻtkazish, bekor
     * qilish va hujjat boʻyicha toʻlov holati faqat oʻz zonasidagi mijozlar boʻyicha; begona zona — 404 va bazaga hech narsa yozilmaydi;
     * zonasi yoʻq operator — hech narsa; Direktor — hammasi.
     */
    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZoneCustomerPayments() throws Exception {
        long b = branch();
        String sfx = UniqueCodes.hex(6);
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona " + sfx).query(Long.class).single();
        long foreign = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona " + sfx).query(Long.class).single();
        long cIn = customer();
        long cOut = customer();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", cIn).param("b", b).param("z", own).update();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", cOut).param("b", b).param("z", foreign).update();
        long doc = 9_800_000L + UniqueCodes.nextLong(9_000L) * 10;
        debt(b, cIn, doc + 1, "1000.00", today().minusDays(3));
        debt(b, cOut, doc + 2, "1000.00", today().minusDays(3));
        Cookie dir = loginAs("DIRECTOR", b);
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_MT", "OPERATOR", "clients.zoneOnly", "payments.view", "payments.mt",
                "payments.cancel");
        Cookie op = loginAs(zoneRole, b);
        long opId = employeeOf(zoneRole, b);
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :e)""")
                .param("z", own).param("e", opId)
                .update();
        Cookie noZone = loginAs(zoneRole, b);
        long k = kassa(dir, b);

        // Direktor — begona zona mijoziga qoralama (chek bilan) va oʻtkazilgan MT
        long outDraft = id(send(post("/api/payments/customer"), dir, draft(b, cOut, k, "100")).andExpect(status().isCreated()).andReturn());
        long outReceipt = id(upload(outDraft, dir, "chek.png", "image/png", PNG).andExpect(status().isCreated()).andReturn());
        long outPosted = id(send(post("/api/payments/customer"), dir, draft(b, cOut, k, "300")).andExpect(status().isCreated()).andReturn());
        send(post("/api/payments/customer/" + outPosted + "/post"), dir, "{}").andExpect(status().isOk());
        String kassaBefore = balance(k);
        String outDebt = debtOf(b, cOut);

        // Begona zona — 404 va bazaga hech narsa yozilmaydi
        send(post("/api/payments/customer"), op, draft(b, cOut, k, "50")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM customer_payment WHERE customer_id = :c").param("c", cOut).query(Long.class).single()).isEqualTo(2);
        mvc.perform(get("/api/payments/customer/" + outDraft).cookie(op)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/" + outPosted + "/history").cookie(op)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/" + outDraft + "/receipts").cookie(op)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/" + outDraft + "/receipts/" + outReceipt).cookie(op)).andExpect(status().isNotFound());
        upload(outDraft, op, "x.png", "image/png", PNG).andExpect(status().isNotFound());
        mvc.perform(delete("/api/payments/customer/" + outDraft + "/receipts/" + outReceipt).with(csrf()).cookie(op))
                .andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM customer_payment_receipt WHERE payment_id = :p").param("p", outDraft).query(Long.class).single())
                .isEqualTo(1);
        send(put("/api/payments/customer/" + outDraft), op, draft(b, cOut, k, "999")).andExpect(status().isNotFound());
        send(put("/api/payments/customer/" + outDraft), op, draft(b, cIn, k, "999")).andExpect(status().isNotFound());
        send(post("/api/payments/customer/" + outDraft + "/post"), op, "{}").andExpect(status().isNotFound());
        send(post("/api/payments/customer/" + outPosted + "/cancel"), op, "{\"reason\":\"Xato\"}").andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT status || ':' || amount::text || ':' || customer_id FROM customer_payment WHERE id = :p").param("p", outDraft)
                .query(String.class).single()).isEqualTo("DRAFT:100.00:" + cOut);
        assertThat(jdbc.sql("SELECT status FROM customer_payment WHERE id = :p").param("p", outPosted).query(String.class).single())
                .isEqualTo("POSTED");
        assertThat(balance(k)).isEqualTo(kassaBefore);
        assertThat(debtOf(b, cOut)).isEqualTo(outDebt);
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "" + (doc + 2)).cookie(op))
                .andExpect(status().isNotFound());

        // Oʻz zonasi — ishlaydi
        long inDraft = id(send(post("/api/payments/customer"), op, draft(b, cIn, k, "400")).andExpect(status().isCreated()).andReturn());
        send(put("/api/payments/customer/" + inDraft), op, draft(b, cIn, k, "450")).andExpect(status().isOk());
        send(put("/api/payments/customer/" + inDraft), op, draft(b, cOut, k, "450")).andExpect(status().isNotFound());
        upload(inDraft, op, "chek.png", "image/png", PNG).andExpect(status().isCreated());
        mvc.perform(get("/api/payments/customer/" + inDraft + "/receipts").cookie(op)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        send(post("/api/payments/customer/" + inDraft + "/post"), op, "{}").andExpect(status().isOk());
        mvc.perform(get("/api/payments/customer/" + inDraft).cookie(op)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        mvc.perform(get("/api/payments/customer/" + inDraft + "/history").cookie(op)).andExpect(status().isOk());
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "" + (doc + 1)).cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settled").value("450.00"));
        mvc.perform(get("/api/payments/customer").param("branchId", "" + b).cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(inDraft));
        mvc.perform(get("/api/payments/customer").param("branchId", "" + b).param("customerId", "" + cOut).cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        send(post("/api/payments/customer/" + inDraft + "/cancel"), op, "{\"reason\":\"Xato\"}").andExpect(status().isOk());

        // Zonasi yoʻq operator — hech narsa
        mvc.perform(get("/api/payments/customer").param("branchId", "" + b).cookie(noZone)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/payments/customer/" + inDraft).cookie(noZone)).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "" + (doc + 1)).cookie(noZone))
                .andExpect(status().isNotFound());
        send(post("/api/payments/customer"), noZone, draft(b, cIn, k, "50")).andExpect(status().isNotFound());

        // Direktor — hammasi
        mvc.perform(get("/api/payments/customer").param("branchId", "" + b).cookie(dir)).andExpect(jsonPath("$.length()").value(3));
        mvc.perform(get("/api/payments/customer/" + outDraft).cookie(dir)).andExpect(status().isOk());
        mvc.perform(get("/api/payments/customer/" + outDraft + "/receipts/" + outReceipt).cookie(dir)).andExpect(status().isOk());
        mvc.perform(get("/api/payments/customer/doc").param("docType", "SV").param("docId", "" + (doc + 2)).cookie(dir))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settled").value("300.00"));
    }
}
