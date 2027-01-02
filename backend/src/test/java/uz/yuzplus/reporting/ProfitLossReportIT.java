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
import uz.yuzplus.UniqueCodes;

/**
 * DH1 · Foyda va zarar: joriy oy ustuni (savdo/qaytarish QQSsiz, sof tannarx, xarajat guruhlari — tizim moddasi nomi bo'yicha, kamomad va
 * o'tkazilmagan KO kirmaydi), filial doirasi, ruxsat (prices.cost shart), prognoz va .xlsx.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProfitLossReportIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/reports/director/profit-loss";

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
                SELECT id, :c, 'Foyda sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "pl" + UniqueCodes.hex(8);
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
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .param("n", "Dorixona " + UniqueCodes.hex(6))
                .query(Long.class)
                .single();
    }

    private long order(long branch, long warehouse, long customer, long createdBy, String total) {
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', 'CASH', 'DELIVERED', CAST(:a AS NUMERIC), :e) RETURNING id""")
                .param("n", "BY-TST-" + UniqueCodes.hex(8)).param("b", branch).param("w", warehouse).param("c", customer)
                .param("d", java.sql.Date.valueOf(today())).param("a", total).param("e", createdBy)
                .query(Long.class).single();
    }

    /** Sotuv (QQS to'lamaydigan filial — tannarx cost_total dan); [sale_id, order_id]. */
    private long[] sale(long branch, long warehouse, long customer, long by, String total, String vat, String cost) {
        long o = order(branch, warehouse, customer, by, total);
        String n = UniqueCodes.hex(8);
        long s = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total, created_by)
                VALUES (:n, :i, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), CAST(:v AS NUMERIC), CAST(:k AS NUMERIC), :e) RETURNING id""")
                .param("n", "SV-TST-" + n).param("i", "HF-TST-" + n).param("o", o).param("b", branch).param("w", warehouse)
                .param("c", customer).param("d", java.sql.Date.valueOf(today())).param("a", total).param("v", vat).param("k", cost).param("e", by)
                .query(Long.class).single();
        return new long[] {s, o};
    }

    private void saleReturn(long[] sale, long branch, long warehouse, long customer, long by, String total, String vat, String cost) {
        jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, return_date, total, vat_total, cost_total,
                                          reason, created_by)
                VALUES (:n, :s, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), CAST(:v AS NUMERIC), CAST(:k AS NUMERIC), 'Sinov', :e)""")
                .param("n", "QM-TST-" + UniqueCodes.hex(8)).param("s", sale[0]).param("o", sale[1])
                .param("b", branch).param("w", warehouse).param("c", customer).param("d", java.sql.Date.valueOf(today()))
                .param("a", total).param("v", vat).param("k", cost).param("e", by)
                .update();
    }

    private long account(long branch) {
        return jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", branch).param("c", "T-" + UniqueCodes.hex(8))
                .query(Long.class).single();
    }

    private long systemItem(String name) {
        return jdbc.sql("SELECT id FROM expense_item WHERE direction = 'EXPENSE' AND system AND name = :n").param("n", name).query(Long.class).single();
    }

    private long customItem() {
        return jdbc.sql("INSERT INTO expense_item (direction, name) VALUES ('EXPENSE', :n) RETURNING id")
                .param("n", "Reklama " + UniqueCodes.hex(6)).query(Long.class).single();
    }

    private void op(long branch, long account, long item, String amount, String status, long by) {
        jdbc.sql("""
                INSERT INTO cash_op (number, doc_type, branch_id, account_id, op_date, direction, expense_item_id, amount, status, created_by,
                                     posted_at, cancel_reason)
                VALUES (:n, 'KO', :b, :a, :d, 'OUT', :i, CAST(:amt AS NUMERIC), :s, :by, CASE WHEN :s = 'POSTED' THEN now() END,
                        CASE WHEN :s IN ('CANCELLED', 'REJECTED') THEN 'Sinov' END)""")
                .param("n", "KO-TST-" + UniqueCodes.hex(8)).param("b", branch).param("a", account)
                .param("d", java.sql.Date.valueOf(today())).param("i", item).param("amt", amount).param("s", status).param("by", by)
                .update();
    }

    @Test
    void currentMonthLinesGroupsScopeAndPermissions() throws Exception {
        long b = branch();
        long other = branch();
        jdbc.sql("UPDATE branch SET vat_payer = false WHERE id IN (:a, :b)").param("a", b).param("b", other).update();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        long w2 = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", other).query(Long.class).single();
        Session director = loginAs("DIRECTOR", b);
        Cookie cashier = loginAs("CASHIER", b).cookie();
        long by = director.id();
        long c = customer();

        // Savdo QQSsiz 1.000.000, qaytarish QQSsiz 100.000, sof tannarx 700.000 − 60.000 = 640.000 → yalpi 260.000 (har 100 so'mdan 26,0)
        long[] s = sale(b, w, c, by, "1200000.00", "200000.00", "700000.00");
        saleReturn(s, b, w, c, by, "120000.00", "20000.00", "60000.00");
        sale(other, w2, c, by, "999000.00", "0.00", "1.00");

        long cash = account(b);
        op(b, cash, systemItem("Ish haqi"), "50000.00", "POSTED", by);
        op(b, cash, systemItem("Ijara"), "20000.00", "POSTED", by);
        op(b, cash, systemItem("Kommunal"), "10000.00", "POSTED", by);
        op(b, cash, systemItem("Transport va yoqilgʻi"), "15000.00", "POSTED", by);
        op(b, cash, systemItem("Yoʻl toʻlovi va parkovka"), "5000.00", "POSTED", by);
        op(b, cash, customItem(), "7000.00", "POSTED", by);
        op(b, cash, systemItem("Boshqa"), "3000.00", "POSTED", by);
        op(b, cash, systemItem("Ish haqi"), "999000.00", "PENDING", by);
        op(other, account(other), systemItem("Ijara"), "555000.00", "POSTED", by);

        // CH2: taʼminotchi chegirmasi (BNS) — maʼlumot qatori, sof foydaga qoʻshilmaydi
        long sup = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'Bonus YB', true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L))).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO supplier_bonus_ledger (branch_id, supplier_id, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :s, 70000.00, 'BNS', :id, 'BNS-TST')""")
                .param("b", b).param("s", sup).param("id", UniqueCodes.nextLong(1_000_000, 9_000_000_000L)).update();
        // Oʻtgan oyda tasdiqlangan, kirimi shu oyda bekor qilingan chegirma — shu oyda ayriladi; bonus ishlatilishi (KR) qatorga kirmaydi
        long bns = UniqueCodes.nextLong(1_000_000, 9_000_000_000L);
        jdbc.sql("""
                INSERT INTO supplier_bonus_ledger (occurred_at, branch_id, supplier_id, amount, doc_type, doc_id, doc_number)
                VALUES (:prev, :b, :s, 30000.10, 'BNS', :id, 'BNS-TST2'), (now(), :b, :s, -30000.10, 'BNS', :id, 'BNS-TST2'),
                       (now(), :b, :s, -5000.00, 'KR', :id, 'KR-TST2')""")
                .param("prev", today().withDayOfMonth(1).minusDays(1).atTime(23, 30).atZone(ZoneId.of("Asia/Tashkent")).toOffsetDateTime())
                .param("b", b).param("s", sup).param("id", bns).update();

        mvc.perform(get(URL).cookie(cashier)).andExpect(status().isForbidden());
        mvc.perform(get(URL).param("branchId", "" + b).param("months", "3").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(b))
                .andExpect(jsonPath("$.months.length()").value(3))
                .andExpect(jsonPath("$.months[2].month").value(today().toString().substring(0, 7)))
                .andExpect(jsonPath("$.months[2].partial").value(true))
                .andExpect(jsonPath("$.months[2].sales").value("1000000.00"))
                .andExpect(jsonPath("$.months[2].returns").value("100000.00"))
                .andExpect(jsonPath("$.months[2].cost").value("640000.00"))
                .andExpect(jsonPath("$.months[2].gross").value("260000.00"))
                .andExpect(jsonPath("$.months[2].grossPer100").value("26.0"))
                .andExpect(jsonPath("$.months[2].salary").value("50000.00"))
                .andExpect(jsonPath("$.months[2].rent").value("30000.00"))
                .andExpect(jsonPath("$.months[2].delivery").value("20000.00"))
                .andExpect(jsonPath("$.months[2].other").value("10000.00"))
                .andExpect(jsonPath("$.months[2].expenses").value("110000.00"))
                .andExpect(jsonPath("$.months[2].net").value("150000.00"))
                .andExpect(jsonPath("$.months[2].bonusReceived").value("39999.90"))
                .andExpect(jsonPath("$.months[1].bonusReceived").value("30000.10"))
                .andExpect(jsonPath("$.months[2].bonusGoodsProfit").value("0.00"))
                .andExpect(jsonPath("$.months[1].sales").value("0.00"))
                .andExpect(jsonPath("$.months[1].grossPer100").value(Matchers.nullValue()))
                // O'tgan oylarda xarajat yo'q — doimiy xarajatlar oy oxirida ham hozirgidek; o'tgan oy savdosi yo'q — oraliq standart ±10 %
                .andExpect(jsonPath("$.forecast.salary.mid").value("50000.00"))
                .andExpect(jsonPath("$.forecast.rent.mid").value("30000.00"))
                .andExpect(jsonPath("$.forecast.history").value(false))
                .andExpect(jsonPath("$.forecast.spreadPct").value("10.0"))
                .andExpect(jsonPath("$.forecast.elapsedDays").value(today().getDayOfMonth()))
                .andExpect(jsonPath("$.forecast.monthDays").value(today().lengthOfMonth()))
                .andExpect(jsonPath("$.insights[?(@.kind == 'NET_FORECAST')]").exists());

        // Barcha filiallar: boshqa filial savdosi va ijarasi ham qo'shiladi
        mvc.perform(get(URL).param("months", "1").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.months.length()").value(1))
                .andExpect(jsonPath("$.months[0].sales").value(Matchers.notNullValue()));

        mvc.perform(get(URL + "/export").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", Matchers.startsWith("application/vnd.openxmlformats")));
    }

    @Test
    void branchManagerSeesOnlyOwnBranch() throws Exception {
        long b = branch();
        long other = branch();
        Cookie manager = loginAs("BRANCH_MANAGER", b).cookie();
        Boolean hasCost = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM role_permission rp JOIN role r ON r.id = rp.role_id WHERE r.code = 'BRANCH_MANAGER'
                                 AND rp.permission_key = 'prices.cost')""").query(Boolean.class).single();
        if (Boolean.TRUE.equals(hasCost)) {
            mvc.perform(get(URL).param("branchId", "" + other).cookie(manager)).andExpect(status().isNotFound());
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.branchId").value(b));
        } else {
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isForbidden());
        }
    }
}
