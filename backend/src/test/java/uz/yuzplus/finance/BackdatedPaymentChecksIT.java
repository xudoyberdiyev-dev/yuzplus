package uz.yuzplus.finance;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import uz.yuzplus.TestcontainersConfig;

/**
 * Orqa sanali toʻlov: (1) toʻlov intizomi (kechikish) — haqiqiy oʻtkazilgan kundan, hujjat sanasidan emas; (2) toʻlov sanasi filial BQ
 * kesish sanasidan oldin boʻlmaydi ({@code payment.dateTooOld}) — MT va YT, yaratishda va oʻtkazishda; BQ yoʻq filialda chegara yoʻq.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class BackdatedPaymentChecksIT {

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
                SELECT id, :c, 'Toʻlov tekshiruv ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long counterparty(String flag) {
        return jdbc.sql("INSERT INTO counterparty (tin, name, " + flag + ") VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(199_999_999L)))
                .param("n", "Sinov " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
    }

    private Cookie loginAs(String role, long branchId) throws Exception {
        String login = "yp" + UUID.randomUUID().toString().substring(0, 8);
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

    private ResultActions send(Cookie who, String path, String body) throws Exception {
        return mvc.perform(post(path).with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static long id(ResultActions r) throws Exception {
        return ((Number) JsonPath.read(r.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    private long kassa(Cookie who, long b) throws Exception {
        String json = mvc.perform(get("/api/money-accounts").param("branchId", "" + b).cookie(who)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        return ((Number) JsonPath.read(json, "$[0].id")).longValue();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    @Test
    void delayCountsFromActualPostingNotFromBackdatedPaymentDate() throws Exception {
        LocalDate t = today();
        long b = branch();
        long c = counterparty("is_customer");
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit, payment_days) VALUES (:c, :b, 100000, 30)")
                .param("c", c).param("b", b).update();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        long k = kassa(cashier, b);
        // Sotuv: muddati D = bugun − 10; toʻlov bugun (D + 10) kiritiladi, lekin «Toʻlov sanasi» = D − 5
        long sv = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (now() - INTERVAL '40 days', :b, :c, 'CUSTOMER', 900.00, :d, 'SV', :i, :n)""")
                .param("b", b).param("c", c).param("d", java.sql.Date.valueOf(t.minusDays(10))).param("i", sv).param("n", "SV-INT-" + sv)
                .update();
        long mt = id(send(cashier, "/api/payments/customer", "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":" + k
                + ",\"paymentDate\":\"" + t.minusDays(15) + "\",\"amount\":\"100\"}"));
        send(cashier, "/api/payments/customer/" + mt + "/post", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("POSTED"));

        long by = jdbc.sql("SELECT id FROM employee WHERE branch_id = :b ORDER BY id LIMIT 1").param("b", b).query(Long.class).single();
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status,
                    approval_level, approval_reasons, total, created_by, submitted_at)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', 'CASH', 'PENDING_APPROVAL', 'BRANCH', 'Limitdan oshadi', 50.00, :e, now())
                RETURNING id""")
                .param("n", "BY-INT-" + UUID.randomUUID().toString().substring(0, 8)).param("b", b).param("w", w).param("c", c)
                .param("d", java.sql.Date.valueOf(t)).param("e", by)
                .query(Long.class)
                .single();
        mvc.perform(get("/api/approvals/orders/" + order + "/credit").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avgDelayDays").value(10));
    }

    @Test
    void paymentDateBeforeOpeningCutoffIsRefusedForCustomerAndSupplier() throws Exception {
        LocalDate t = today();
        LocalDate cut = t.minusDays(20);
        long b = branch();
        long c = counterparty("is_customer");
        long s = counterparty("is_supplier");
        Cookie cashier = loginAs("CASHIER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = kassa(cashier, b);
        String mt = "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":" + k + ",\"paymentDate\":\"%s\",\"amount\":\"%s\"}";
        String yt = "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"paymentDate\":\"%s\",\"amount\":\"%s\"}";

        // BQ yoʻq — chegara yoʻq: qoralamalar istalgan oʻtgan sana bilan
        long early = id(send(cashier, "/api/payments/customer", mt.formatted(cut.minusDays(1), "100")));
        long earlyYt = id(send(cashier, "/api/payments/supplier", yt.formatted(cut.minusDays(1), "10")));

        long by = jdbc.sql("SELECT id FROM employee WHERE branch_id = :b ORDER BY id LIMIT 1").param("b", b).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO opening_finance (number, kind, branch_id, cutoff_date, status, created_by, posted_by, posted_at)
                VALUES (:n, 'MONEY', :b, :d, 'POSTED', :e, :e, now())""")
                .param("n", "BQ-INT-" + UUID.randomUUID().toString().substring(0, 8)).param("b", b).param("d", java.sql.Date.valueOf(cut))
                .param("e", by)
                .update();

        // Yaratishda: kesish sanasidan oldin — rad, kesish kunining oʻzi — mumkin
        send(cashier, "/api/payments/customer", mt.formatted(cut.minusDays(1), "100"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        send(cashier, "/api/payments/supplier", yt.formatted(cut.minusDays(1), "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        long ok = id(send(cashier, "/api/payments/customer", mt.formatted(cut, "100")));
        send(cashier, "/api/payments/customer/" + ok + "/post", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("POSTED"));

        // Oʻtkazishda: BQ dan oldin tuzilgan qoralama ham oʻtkazilmaydi (jurnalga hech narsa yozilmaydi)
        send(cashier, "/api/payments/customer/" + early + "/post", "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        send(director, "/api/payments/supplier/" + earlyYt + "/post", "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT count(*) FROM party_ledger WHERE (doc_type = 'MT' AND doc_id = :a) OR (doc_type = 'YT' AND doc_id = :y)")
                .param("a", early).param("y", earlyYt).query(Integer.class).single()).isZero();
    }
    private void opening(long b, String kind, LocalDate cut) {
        long by = jdbc.sql("SELECT id FROM employee WHERE branch_id = :b ORDER BY id LIMIT 1").param("b", b).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO opening_finance (number, kind, branch_id, cutoff_date, status, created_by, posted_by, posted_at)
                VALUES (:n, :k, :b, :d, 'POSTED', :e, :e, now())""")
                .param("n", "BQ-INT-" + UUID.randomUUID().toString().substring(0, 8)).param("k", kind).param("b", b)
                .param("d", java.sql.Date.valueOf(cut)).param("e", by)
                .update();
    }

    @Test
    void customerDebtOpeningLimitsOnlyCustomerPaymentsAndLatestCutoffWins() throws Exception {
        LocalDate t = today();
        long b = branch();
        long c = counterparty("is_customer");
        long s = counterparty("is_supplier");
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        String mt = "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":" + k + ",\"paymentDate\":\"%s\",\"amount\":\"10\"}";
        String yt = "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"paymentDate\":\"%s\",\"amount\":\"10\"}";
        // Faqat mijozlar qarzi BQ si (30 kun oldin): MT chegaralanadi, YT — yoʻq
        opening(b, "CUSTOMER_DEBT", t.minusDays(30));
        send(cashier, "/api/payments/customer", mt.formatted(t.minusDays(31)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        id(send(cashier, "/api/payments/customer", mt.formatted(t.minusDays(30))));
        id(send(cashier, "/api/payments/supplier", yt.formatted(t.minusDays(31))));
        // Pul BQ si keyinroq (10 kun oldin) — ikkovidan eng kechkisi chegara (MT ham, YT ham)
        opening(b, "MONEY", t.minusDays(10));
        send(cashier, "/api/payments/customer", mt.formatted(t.minusDays(15)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        send(cashier, "/api/payments/supplier", yt.formatted(t.minusDays(11)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("payment.dateTooOld"));
        id(send(cashier, "/api/payments/customer", mt.formatted(t.minusDays(10))));
    }

    @Test
    void cancelledPaymentIsNotLastPayment() throws Exception {
        LocalDate t = today();
        long b = branch();
        long c = counterparty("is_customer");
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = kassa(cashier, b);
        long sv = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (now() - INTERVAL '20 days', :b, :c, 'CUSTOMER', 900.00, :d, 'SV', :i, :n)""")
                .param("b", b).param("c", c).param("d", java.sql.Date.valueOf(t.plusDays(10))).param("i", sv).param("n", "SV-OT-" + sv)
                .update();
        String mt = "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":" + k + ",\"paymentDate\":\"%s\",\"amount\":\"%s\"}";
        long p1 = id(send(cashier, "/api/payments/customer", mt.formatted(t.minusDays(8), "100")));
        send(cashier, "/api/payments/customer/" + p1 + "/post", "{}").andExpect(status().isOk());
        long p2 = id(send(cashier, "/api/payments/customer", mt.formatted(t.minusDays(3), "50")));
        send(cashier, "/api/payments/customer/" + p2 + "/post", "{}").andExpect(status().isOk());
        send(manager, "/api/payments/customer/" + p2 + "/cancel", "{\"reason\":\"Xato kiritildi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        // «Oxirgi toʻlov» — bekor qilingan MT (va uning bugungi teskari yozuvi) emas, oldingi MT sanasi
        mvc.perform(get("/api/debts/customers").param("branchId", "" + b).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.counterpartyId == " + c + ")].lastPayment").value(org.hamcrest.Matchers.contains(t.minusDays(8).toString())));
    }
}
