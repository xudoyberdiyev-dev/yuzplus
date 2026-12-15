package uz.yuzplus.reporting;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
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
import uz.yuzplus.TestcontainersConfig;

/**
 * V1Y-6 DB1: direktor bosh sahifasi oy boshidan KPI — savdo, reja, chiziqli prognoz, yalpi foyda va marja (DH1 bilan bir manba, faqat
 * prices.cost), tushgan pul va inkassatsiya %, pul qoldigʻi necha kunga yetadi, filial doirasi.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class DirectorHomeDb1IT {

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
                SELECT id, :c, 'Bosh sahifa sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "bs" + UUID.randomUUID().toString().substring(0, 8);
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

    private long order(long branch, long warehouse, long customer, long createdBy, String status, String total, String payment) {
        String n = "BY-TST-" + UUID.randomUUID().toString().substring(0, 8);
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status,
                    approval_level, total, created_by, decided_by, decided_at, decision_reason)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', :p, :s,
                    CASE WHEN :s = 'PENDING_APPROVAL' THEN 'BRANCH' END, CAST(:a AS NUMERIC), :e,
                    CASE WHEN :s = 'REJECTED' THEN :e END, CASE WHEN :s = 'REJECTED' THEN now() END,
                    CASE WHEN :s = 'REJECTED' THEN 'Sinov' END)
                RETURNING id""")
                .param("n", n).param("b", branch).param("w", warehouse).param("c", customer).param("d", java.sql.Date.valueOf(today()))
                .param("p", payment).param("s", status).param("a", total).param("e", createdBy)
                .query(Long.class).single();
    }

    private long product(String name, Long category, Long maker) {
        return jdbc.sql("""
                INSERT INTO product (unit_id, code, name, category_id, manufacturer_id) SELECT id, :c, :n, :cat, :m FROM unit ORDER BY id LIMIT 1
                RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name + " " + UUID.randomUUID().toString().substring(0, 6)).param("cat", category).param("m", maker)
                .query(Long.class).single();
    }

    private long batch(long product, String cost) {
        return jdbc.sql("""
                INSERT INTO batch (product_id, number, expiry_date, cost, source_type) VALUES (:p, 'B1', :x, CAST(:c AS NUMERIC), 'TST') RETURNING id""")
                .param("p", product).param("x", java.sql.Date.valueOf(today().plusYears(1))).param("c", cost).query(Long.class).single();
    }

    /** Qator: {mahsulot, partiya, dona, narx, summa, QQS, tannarx (dona)}. */
    private record L(long product, long batch, int qty, String price, String amount, String vat, String cost) {}

    /** Buyurtma (qoralamada qatorlar → yetkazildi) + sotuv va sotuv qatorlari; sotuv qatori id'lari qaytadi. */
    private long[] sale(long branch, long warehouse, long customer, long createdBy, String status, L... lines) {
        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        java.math.BigDecimal vat = java.math.BigDecimal.ZERO;
        for (L l : lines) {
            total = total.add(new java.math.BigDecimal(l.amount()));
            vat = vat.add(new java.math.BigDecimal(l.vat()));
        }
        long o = order(branch, warehouse, customer, createdBy, "DRAFT", total.toPlainString(), "CASH");
        long[] orderLines = new long[lines.length];
        for (int i = 0; i < lines.length; i++) {
            orderLines[i] = jdbc.sql("""
                    INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price) VALUES (:o, :n, :p, :q, CAST(:pr AS NUMERIC))
                    RETURNING id""")
                    .param("o", o).param("n", i + 1).param("p", lines[i].product()).param("q", lines[i].qty()).param("pr", lines[i].price())
                    .query(Long.class).single();
        }
        jdbc.sql("UPDATE sales_order SET status = 'DELIVERED' WHERE id = :o").param("o", o).update();
        String n = UUID.randomUUID().toString().substring(0, 8);
        long s = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  status, created_by, cancelled_by, cancelled_at, cancel_reason)
                VALUES (:n, :i, :o, :b, :w, :c, :d, :a, :v, 0, :st, :e, CASE WHEN :st = 'CANCELLED' THEN :e END,
                        CASE WHEN :st = 'CANCELLED' THEN now() END, CASE WHEN :st = 'CANCELLED' THEN 'Yetkazilmadi' END) RETURNING id""")
                .param("n", "SV-TST-" + n).param("i", "HF-TST-" + n).param("o", o).param("b", branch).param("w", warehouse)
                .param("c", customer).param("d", java.sql.Date.valueOf(today())).param("a", total).param("v", vat).param("st", status)
                .param("e", createdBy)
                .query(Long.class).single();
        long[] ids = new long[lines.length + 2];
        ids[0] = s;
        ids[1] = o;
        for (int i = 0; i < lines.length; i++) {
            L l = lines[i];
            ids[i + 2] = jdbc.sql("""
                    INSERT INTO sale_line (sale_id, order_line_id, product_id, batch_id, qty, price, amount, vat_rate, vat_amount, cost)
                    VALUES (:s, :l, :p, :b, :q, CAST(:pr AS NUMERIC), CAST(:a AS NUMERIC), 12, CAST(:v AS NUMERIC), CAST(:c AS NUMERIC)) RETURNING id""")
                    .param("s", s).param("l", orderLines[i]).param("p", l.product()).param("b", l.batch()).param("q", l.qty())
                    .param("pr", l.price()).param("a", l.amount()).param("v", l.vat()).param("c", l.cost())
                    .query(Long.class).single();
        }
        return ids;
    }

    private void returned(long[] sale, int lineIndex, long branch, long warehouse, long customer, long createdBy, L l) {
        long r = jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, return_date, total, vat_total, cost_total,
                                          reason, created_by)
                VALUES (:n, :s, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), CAST(:v AS NUMERIC), 0, 'Qisman', :e) RETURNING id""")
                .param("n", "QM-TST-" + UUID.randomUUID().toString().substring(0, 8)).param("s", sale[0]).param("o", sale[1])
                .param("b", branch).param("w", warehouse).param("c", customer).param("d", java.sql.Date.valueOf(today()))
                .param("a", l.amount()).param("v", l.vat()).param("e", createdBy)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_return_line (return_id, sale_line_id, product_id, batch_id, qty, price, amount, vat_rate, vat_amount, cost)
                VALUES (:r, :sl, :p, :b, :q, CAST(:pr AS NUMERIC), CAST(:a AS NUMERIC), 12, CAST(:v AS NUMERIC), CAST(:c AS NUMERIC))""")
                .param("r", r).param("sl", sale[lineIndex + 2]).param("p", l.product()).param("b", l.batch()).param("q", l.qty())
                .param("pr", l.price()).param("a", l.amount()).param("v", l.vat()).param("c", l.cost())
                .update();
    }

    private void attr(long sale, Long zone, long operator) {
        jdbc.sql("INSERT INTO sale_operator_attr (sale_id, zone_id, operator_id) VALUES (:s, :z, :o)")
                .param("s", sale).param("z", zone).param("o", operator).update();
    }

    private void plan(long operator, String amount, long by) {
        LocalDate f = today().withDayOfMonth(1);
        jdbc.sql("""
                INSERT INTO sales_plan (operator_id, period_kind, date_from, date_to, plan_amount, kpi_pct, over_pct, created_by)
                VALUES (:o, 'MONTH', :f, :t, CAST(:a AS NUMERIC), 7.5, 10, :by)""")
                .param("o", operator).param("f", java.sql.Date.valueOf(f)).param("t", java.sql.Date.valueOf(f.plusMonths(1).minusDays(1)))
                .param("a", amount).param("by", by).update();
    }

    private long account(Cookie who, long branch) throws Exception {
        MvcResult r = mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(branch)).cookie(who))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$[0].id")).longValue();
    }

    private void cashOp(Cookie who, long branch, long account, String dir, String item, String amount) throws Exception {
        long itemId = jdbc.sql("SELECT id FROM expense_item WHERE name = :n").param("n", item).query(Long.class).single();
        mvc.perform(post("/api/cash-ops").with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"branchId\":" + branch + ",\"accountId\":" + account + ",\"direction\":\"" + dir + "\",\"itemId\":" + itemId
                                + ",\"amount\":\"" + amount + "\",\"opDate\":\"" + today() + "\"}"))
                .andExpect(status().isCreated());
    }

    private void payment(long branch, long customer, String amount) {
        long doc = 9_800_000L + ThreadLocalRandom.current().nextLong(1_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), 'MT', :i, :n)""")
                .param("b", branch).param("c", customer).param("a", amount).param("i", doc).param("n", "MT-TST-" + doc).update();
    }

    @Test
    void monthKpiForecastCollectionGrossAndRunway() throws Exception {
        long b = branch();
        long other = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        long w2 = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", other).query(Long.class).single();
        long pa = product("Paracetamol", null, null);
        long ba = batch(pa, "6000.00");
        Session director = loginAs("DIRECTOR", b);
        long op1 = loginAs("OPERATOR", b).id();
        long opOther = loginAs("OPERATOR", other).id();
        long c = customer();
        plan(op1, "1000000.00", director.id());
        plan(opOther, "9000000.00", director.id());

        // Savdo: 600 000 (QQS bilan) − qaytarish 100 000 = 500 000; boshqa filial savdosi kirmaydi
        long[] s1 = sale(b, w, c, director.id(), "POSTED", new L(pa, ba, 60, "10000.00", "600000.00", "64285.71", "6000.00"));
        returned(s1, 0, b, w, c, director.id(), new L(pa, ba, 10, "10000.00", "100000.00", "10714.29", "6000.00"));
        sale(other, w2, c, director.id(), "POSTED", new L(pa, ba, 99, "10000.00", "990000.00", "106071.43", "6000.00"));
        // Tushgan pul: 150 000 (shu filial), boshqa filialda 700 000 — kirmaydi
        payment(b, c, "-150000.00");
        payment(other, c, "-700000.00");

        // Pul: kirim 700 000, chiqim 300 000 × 2 → qoldiq 100 000; 30 kunda chiqim 600 000 → kuniga 20 000 → 5 kun
        Cookie cashier = loginAs("CASHIER", b).cookie();
        long k = account(cashier, b);
        cashOp(cashier, b, k, "IN", "Boshqa kirim", "700000.00");
        cashOp(cashier, b, k, "OUT", "Ijara", "300000.00");
        cashOp(cashier, b, k, "OUT", "Ijara", "300000.00");

        LocalDate t = today();
        YearMonth ym = YearMonth.from(t);
        String forecast = new BigDecimal("500000.00").multiply(BigDecimal.valueOf(ym.lengthOfMonth()))
                .divide(BigDecimal.valueOf(t.getDayOfMonth()), 2, RoundingMode.HALF_UP).toPlainString();
        int forecastPct = new BigDecimal(forecast).multiply(BigDecimal.valueOf(100)).divide(new BigDecimal("1000000.00"), 0, RoundingMode.HALF_UP)
                .intValue();

        // DH1 (Foyda va zarar) — joriy oy yalpi foydasi va marja: bosh sahifa shu manbadan
        MvcResult pnl = mvc.perform(get("/api/reports/director/profit-loss").param("branchId", "" + b).param("months", "1")
                        .cookie(director.cookie()))
                .andExpect(status().isOk()).andReturn();
        String gross = JsonPath.read(pnl.getResponse().getContentAsString(), "$.months[0].gross");
        String per100 = JsonPath.read(pnl.getResponse().getContentAsString(), "$.months[0].grossPer100");

        mvc.perform(get("/api/home/director").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.monthKpi.month").value(ym.toString()))
                .andExpect(jsonPath("$.monthKpi.elapsedDays").value(t.getDayOfMonth()))
                .andExpect(jsonPath("$.monthKpi.monthDays").value(ym.lengthOfMonth()))
                .andExpect(jsonPath("$.monthKpi.sales").value("500000.00"))
                .andExpect(jsonPath("$.monthKpi.plan").value("1000000.00"))
                .andExpect(jsonPath("$.monthKpi.planPct").value(50))
                .andExpect(jsonPath("$.monthKpi.forecast").value(forecast))
                .andExpect(jsonPath("$.monthKpi.forecastPct").value(forecastPct))
                .andExpect(jsonPath("$.monthKpi.gross").value(gross))
                .andExpect(jsonPath("$.monthKpi.marginPct").value(per100))
                .andExpect(jsonPath("$.monthKpi.collected").value("150000.00"))
                .andExpect(jsonPath("$.monthKpi.collectionPct").value(30))
                .andExpect(jsonPath("$.cashNow.total").value("100000.00"))
                .andExpect(jsonPath("$.monthKpi.avgDailyOut").value("20000.00"))
                .andExpect(jsonPath("$.monthKpi.cashDays").value(5))
                .andExpect(jsonPath("$.monthKpi.cashWarnDays").value(7));
        // P&L: 10 dona × 6 000 = tannarx 300 000 (QQS bilan yoki QQSsiz — DH1 qoidasi), yalpi foyda musbat
        org.assertj.core.api.Assertions.assertThat(new BigDecimal(gross)).isPositive();

        // Boshqa filial: oʻz rejasi va savdosi; 30 kunda chiqim yoʻq — necha kun hisoblanmaydi
        mvc.perform(get("/api/home/director").param("branchId", "" + other).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.monthKpi.sales").value("990000.00"))
                .andExpect(jsonPath("$.monthKpi.plan").value("9000000.00"))
                .andExpect(jsonPath("$.monthKpi.planPct").value(11))
                .andExpect(jsonPath("$.monthKpi.collected").value("700000.00"))
                .andExpect(jsonPath("$.monthKpi.avgDailyOut").doesNotExist())
                .andExpect(jsonPath("$.monthKpi.cashDays").doesNotExist());

        // Tannarx ruxsatisiz (reports.view bor, prices.cost yoʻq) — foyda va marja yoʻq, qolgani bor
        String code = "NOCOST" + ThreadLocalRandom.current().nextInt(1_000_000);
        long role = jdbc.sql("INSERT INTO role (code, name) VALUES (:c, :c) RETURNING id").param("c", code).query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'reports.view')").param("r", role).update();
        Cookie limited = loginAs(code, b).cookie();
        mvc.perform(get("/api/home/director").param("branchId", "" + b).cookie(limited))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.monthKpi.sales").value("500000.00"))
                .andExpect(jsonPath("$.monthKpi.forecast").value(forecast))
                .andExpect(jsonPath("$.monthKpi.collectionPct").value(30))
                .andExpect(jsonPath("$.monthKpi.gross").doesNotExist())
                .andExpect(jsonPath("$.monthKpi.marginPct").doesNotExist());
        // Oʻz filiali boshqa filialni koʻrmaydi
        mvc.perform(get("/api/home/director").param("branchId", "" + other).cookie(limited)).andExpect(status().isNotFound());
    }
}
