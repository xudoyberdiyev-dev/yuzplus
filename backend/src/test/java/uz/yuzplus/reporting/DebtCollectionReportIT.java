package uz.yuzplus.reporting;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.hamcrest.Matchers;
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
 * DH2 · Qarz va undirish: jami/muddati o'tgan qarz (avans FIFO), DSO, 30 kunda kutilayotgan tushum, xavf balli va tavsiya, qarz manbai
 * (naqd buyurtma reysda pulsiz topshirilgan — haydovchi; qolgani — operator), filial doirasi, ruxsat va .xlsx.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class DebtCollectionReportIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/reports/director/debt-collection";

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
                SELECT id, :c, 'Qarz sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "dc" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Session(new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))), id);
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private long customer() {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Dorixona " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
    }

    private long order(long branch, long warehouse, long customer, long createdBy, String total, String payment) {
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', :p, 'DELIVERED', CAST(:a AS NUMERIC), :e) RETURNING id""")
                .param("n", "BY-TST-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("w", warehouse).param("c", customer)
                .param("d", java.sql.Date.valueOf(today())).param("a", total).param("e", createdBy).param("p", payment)
                .query(Long.class).single();
    }

    /** Sotuv (QQS to'lamaydigan filial — tannarx cost_total dan); [sale_id, order_id]. */
    /** Sotuv + qarz jurnali (SV, muddat bilan); [sale_id, order_id]. */
    private long[] sale(long branch, long warehouse, long customer, long by, String total, String payment, int dueInDays) {
        long o = order(branch, warehouse, customer, by, total, payment);
        String n = UUID.randomUUID().toString().substring(0, 8);
        LocalDate due = today().plusDays(dueInDays);
        long s = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  created_by, due_date)
                VALUES (:n, :i, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), 0, 1, :e, :due) RETURNING id""")
                .param("n", "SV-TST-" + n).param("i", "HF-TST-" + n).param("o", o).param("b", branch).param("w", warehouse)
                .param("c", customer).param("d", java.sql.Date.valueOf(today())).param("a", total).param("e", by)
                .param("due", java.sql.Date.valueOf(due))
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :due, 'SV', :s, :n)""")
                .param("b", branch).param("c", customer).param("a", total).param("due", java.sql.Date.valueOf(due)).param("s", s)
                .param("n", "SV-TST-" + n)
                .update();
        return new long[] {s, o};
    }

    /** Avans (bog'lanmagan to'lov). */
    private void advance(long branch, long customer, String amount) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', -CAST(:a AS NUMERIC), 'MT', :id, :n)""")
                .param("b", branch).param("c", customer).param("a", amount)
                .param("id", ThreadLocalRandom.current().nextLong(1_000_000, 9_000_000_000L))
                .param("n", "MT-TST-" + UUID.randomUUID().toString().substring(0, 8))
                .update();
    }

    private long employee(long branch, String role, String name) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, :n, id, :b, 'x', false FROM role WHERE code = :r RETURNING id""")
                .param("l", "dce" + UUID.randomUUID().toString().substring(0, 8)).param("n", name).param("b", branch).param("r", role)
                .query(Long.class).single();
    }

    /** Buyurtma reysda topshirildi (haydovchi). */
    private void delivered(long branch, long order, long driver) {
        long v = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Damas') RETURNING id")
                .param("b", branch).param("p", "01A" + (100 + ThreadLocalRandom.current().nextInt(899)) + "AA").query(Long.class).single();
        long t = jdbc.sql("""
                INSERT INTO trip (number, branch_id, vehicle_id, driver_id, trip_date, status, places, created_by)
                VALUES (:n, :b, :v, :d, :dt, 'DONE', 1, :d) RETURNING id""")
                .param("n", "RS-TST-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("v", v).param("d", driver)
                .param("dt", java.sql.Date.valueOf(today()))
                .query(Long.class).single();
        jdbc.sql("INSERT INTO trip_stop (trip_id, order_id, seq, places, outcome, outcome_at) VALUES (:t, :o, 1, 1, 'DELIVERED', now())")
                .param("t", t).param("o", order).update();
    }

    @Test
    void totalsRiskAndSources() throws Exception {
        long b = branch();
        long other = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        long w2 = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", other).query(Long.class).single();
        Session director = loginAs("DIRECTOR", b);
        Cookie cashier = loginAs("CASHIER", b).cookie();
        long op = employee(b, "OPERATOR", "Operator Ilasheva");
        long driver = employee(b, "DRIVER", "Haydovchi Rahimov");
        long a = customer();
        long c = customer();

        // A: naqd buyurtma reysda pulsiz topshirilgan (40 kun kechikkan) 300.000 + o'tkazma 200.000 (10 kundan keyin), avans 50.000
        long[] s1 = sale(b, w, a, op, "300000.00", "CASH", -40);
        delivered(b, s1[1], driver);
        sale(b, w, a, op, "200000.00", "TRANSFER", 10);
        advance(b, a, "50000.00");
        // B: o'tkazma 100.000 (20 kundan keyin); boshqa filialdagi qarz kirmaydi
        sale(b, w, c, op, "100000.00", "TRANSFER", 20);
        sale(other, w2, c, op, "999000.00", "TRANSFER", -90);

        mvc.perform(get(URL).cookie(cashier)).andExpect(status().isForbidden());
        mvc.perform(get(URL).param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(b))
                .andExpect(jsonPath("$.debt").value("550000.00"))
                .andExpect(jsonPath("$.customers").value(2))
                // avans eng eski qarzdan ayriladi: muddati o'tgani 300.000 − 50.000
                .andExpect(jsonPath("$.overdue").value("250000.00"))
                .andExpect(jsonPath("$.overduePct").value("45.5"))
                .andExpect(jsonPath("$.aging.notDue").value("300000.00"))
                .andExpect(jsonPath("$.aging.d31to60").value("250000.00"))
                // DSO: 550.000 / 600.000 × 90 = 82,5 → 83
                .andExpect(jsonPath("$.dso").value(83))
                .andExpect(jsonPath("$.contractDays").value(Matchers.nullValue()))
                // 30 kunda: A — 450.000 × 0,1 (to'lov intizomi) = 45.000; B — 100.000 × 0
                .andExpect(jsonPath("$.expected30.mid").value("45000.00"))
                .andExpect(jsonPath("$.operatorTotal").value("300000.00"))
                .andExpect(jsonPath("$.driverTotal").value("250000.00"))
                .andExpect(jsonPath("$.otherTotal").value("0.00"))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].counterpartyId").value(a))
                .andExpect(jsonPath("$.rows[0].debt").value("450000.00"))
                .andExpect(jsonPath("$.rows[0].maxOverdueDays").value(40))
                .andExpect(jsonPath("$.rows[0].silentDays").value(0))
                .andExpect(jsonPath("$.rows[0].score").value(66))
                .andExpect(jsonPath("$.rows[0].level").value("HIGH"))
                .andExpect(jsonPath("$.rows[0].advice").value("STOP_AND_RECONCILE"))
                .andExpect(jsonPath("$.rows[0].sources.driverTotal").value("250000.00"))
                .andExpect(jsonPath("$.rows[0].sources.drivers[0].employeeId").value(driver))
                .andExpect(jsonPath("$.rows[0].sources.drivers[0].name").value("Haydovchi Rahimov"))
                .andExpect(jsonPath("$.rows[0].sources.drivers[0].docs").value(1))
                .andExpect(jsonPath("$.rows[0].sources.operatorTotal").value("200000.00"))
                .andExpect(jsonPath("$.rows[0].sources.operators[0].employeeId").value(op))
                .andExpect(jsonPath("$.rows[1].counterpartyId").value(c))
                .andExpect(jsonPath("$.rows[1].level").value("MEDIUM"))
                .andExpect(jsonPath("$.rows[1].advice").value("CALL"))
                .andExpect(jsonPath("$.rows[1].silentDays").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.insights[?(@.kind == 'TOP_RISK')].score").value(Matchers.contains(66)))
                .andExpect(jsonPath("$.insights[?(@.kind == 'DRIVER_SHARE')].pct").value(Matchers.contains("45.5")));

        mvc.perform(get(URL + "/export").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", Matchers.startsWith("application/vnd.openxmlformats")));
    }

    @Test
    void branchManagerSeesOnlyOwnBranch() throws Exception {
        long b = branch();
        long other = branch();
        Cookie manager = loginAs("BRANCH_MANAGER", b).cookie();
        Boolean allowed = jdbc.sql("""
                SELECT count(*) = 2 FROM role_permission rp JOIN role r ON r.id = rp.role_id WHERE r.code = 'BRANCH_MANAGER'
                  AND rp.permission_key IN ('reports.view', 'cdebt.view')""").query(Boolean.class).single();
        if (Boolean.TRUE.equals(allowed)) {
            mvc.perform(get(URL).param("branchId", "" + other).cookie(manager)).andExpect(status().isNotFound());
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.branchId").value(b));
        } else {
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isForbidden());
        }
    }
}
