package uz.yuzplus.reporting;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.sql.Date;
import java.sql.Timestamp;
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
import uz.yuzplus.TestRoles;
import uz.yuzplus.TestcontainersConfig;

/** V2-M3 Buxgalteriya paneli: oy summalari (kirim, YB qaytarishi, sotuv, mijoz qaytarishi), faktura navbati, filial devori, tannarx. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class AccountingSummaryIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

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
                SELECT id, :c, 'Buxgalteriya sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "bx" + UUID.randomUUID().toString().substring(0, 8);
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

    private static String rnd() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private long party(boolean supplier) {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, :c, :s) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Kontragent " + rnd())
                .param("c", !supplier)
                .param("s", supplier)
                .query(Long.class)
                .single();
    }

    private long product() {
        return jdbc.sql("INSERT INTO product (unit_id, code, name) SELECT id, :c, :n FROM unit ORDER BY id LIMIT 1 RETURNING id")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", "Paracetamol " + rnd())
                .query(Long.class)
                .single();
    }

    /** Ombor (oʻz zonasi bilan). */
    private long[] warehouse(long branch) {
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch).param("n", "Asosiy " + rnd())
                .query(Long.class).single();
        long z = jdbc.sql("INSERT INTO zone (warehouse_id, type, name, sellable) VALUES (:w, 'MAIN', 'Asosiy', true) RETURNING id").param("w", w)
                .query(Long.class).single();
        return new long[] {w, z};
    }

    /** Kirim: qoralamada qatorlar → qabul → holat (POSTED yoki DRAFT qoladi). */
    private long receipt(long branch, long[] wz, long supplier, long product, long by, LocalDate date, String status, int qty, String price) {
        long r = jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, due_date, created_by)
                VALUES (:n, :b, :w, :s, :d, 'TRANSFER', :d, :e) RETURNING id""")
                .param("n", "KR-TST-" + rnd()).param("b", branch).param("w", wz[0]).param("s", supplier).param("d", Date.valueOf(date))
                .param("e", by).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO receipt_line (receipt_id, line_no, product_id, batch_number, expiry_date, zone_id, qty, price)
                VALUES (:r, 1, :p, 'B1', :x, :z, :q, CAST(:pr AS NUMERIC))""")
                .param("r", r).param("p", product).param("x", Date.valueOf(date.plusYears(2))).param("z", wz[1]).param("q", qty).param("pr", price)
                .update();
        if ("POSTED".equals(status)) {
            jdbc.sql("UPDATE receipt SET status = 'ACCEPTED', accepted_by = :e, accepted_at = now() WHERE id = :r").param("e", by).param("r", r).update();
            jdbc.sql("UPDATE receipt SET status = 'POSTED', posted_by = :e, posted_at = now(), debt_amount = 0 WHERE id = :r")
                    .param("e", by).param("r", r).update();
        }
        return r;
    }

    private void supplierReturn(long branch, long[] wz, long supplier, long receipt, long by, Timestamp postedAt, String total) {
        jdbc.sql("""
                INSERT INTO supplier_return (number, branch_id, warehouse_id, zone_id, supplier_id, receipt_id, reason, total_amount, from_bonus,
                                             status, created_by, posted_by, posted_at)
                VALUES (:n, :b, :w, :z, :s, :r, 'DAMAGED', CAST(:a AS NUMERIC), false, 'POSTED', :e, :e, :at)""")
                .param("n", "QY-TST-" + rnd()).param("b", branch).param("w", wz[0]).param("z", wz[1]).param("s", supplier).param("r", receipt)
                .param("a", total).param("e", by).param("at", postedAt).update();
    }

    private long order(long branch, long warehouse, long customer, long by, String finalStatus) {
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', 'DRAFT', 0, :e) RETURNING id""")
                .param("n", "BY-TST-" + rnd()).param("b", branch).param("w", warehouse).param("c", customer).param("e", by)
                .query(Long.class).single();
        jdbc.sql("UPDATE sales_order SET status = :s, cancel_reason = CASE WHEN :s = 'CANCELLED' THEN 'Sinov' END WHERE id = :o")
                .param("s", finalStatus).param("o", o).update();
        return o;
    }

    /** Sotuv (POSTED) — sotuv id. */
    private long sale(long branch, long warehouse, long customer, long by, long order, LocalDate date, String total, String vat) {
        String n = rnd();
        return jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  status, created_by)
                VALUES (:n, :i, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), CAST(:v AS NUMERIC), 0, 'POSTED', :e) RETURNING id""")
                .param("n", "SV-TST-" + n).param("i", "HF-TST-" + n).param("o", order).param("b", branch).param("w", warehouse)
                .param("c", customer).param("d", Date.valueOf(date)).param("a", total).param("v", vat).param("e", by)
                .query(Long.class).single();
    }

    private void salesReturn(long branch, long warehouse, long customer, long by, long sale, long order, LocalDate date, String total) {
        jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, return_date, total, vat_total, cost_total,
                                          reason, created_by)
                VALUES (:n, :s, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), 0, 0, 'DAMAGED', :e)""")
                .param("n", "QM-TST-" + rnd()).param("s", sale).param("o", order).param("b", branch).param("w", warehouse).param("c", customer)
                .param("d", Date.valueOf(date)).param("a", total).param("e", by).update();
    }

    private void invoiceTask(long branch, long order, Timestamp openedAt, Long sentBy) {
        jdbc.sql("""
                INSERT INTO invoice_task (order_id, branch_id, status, opened_at, efaktura_number, efaktura_date, sent_by, sent_at)
                VALUES (:o, :b, :st, :at, :ef, CASE WHEN :st = 'SENT' THEN CURRENT_DATE END, :e, CASE WHEN :st = 'SENT' THEN now() END)""")
                .param("o", order).param("b", branch).param("st", sentBy == null ? "PENDING" : "SENT").param("at", openedAt)
                .param("ef", sentBy == null ? null : "EF-" + rnd()).param("e", sentBy).update();
    }

    private static Timestamp at(LocalDate d, int hour) {
        return Timestamp.from(d.atTime(hour, 0).atZone(TASHKENT).toInstant());
    }

    /** Bitta filialga maʼlumot: shu oyda va oldingi oyda (oy chegarasini tekshirish uchun). */
    private void seed(long b, Session who, YearMonth month, int scale) {
        long[] wz = warehouse(b);
        long sup = party(true);
        long cust = party(false);
        long p = product();
        LocalDate d = month.atDay(1);
        LocalDate prev = month.minusMonths(1).atEndOfMonth();
        // Kirim: 2 ta oʻtkazilgan (10 × 1 500,50 + 4 × 250) shu oyda, qoralama va oldingi oy — hisobga kirmaydi
        long r1 = receipt(b, wz, sup, p, who.id(), d, "POSTED", 10 * scale, "1500.50");
        receipt(b, wz, sup, p, who.id(), month.atEndOfMonth(), "POSTED", 4 * scale, "250.00");
        receipt(b, wz, sup, p, who.id(), d, "DRAFT", 100, "999.00");
        receipt(b, wz, sup, p, who.id(), prev, "POSTED", 100, "999.00");
        // YB qaytarishi: oy boshi 00:30 Toshkent (UTC boʻyicha oldingi oy) — shu oyga; oldingi oy 23:30 — kirmaydi
        supplierReturn(b, wz, sup, r1, who.id(), Timestamp.from(d.atTime(0, 30).atZone(TASHKENT).toInstant()), "3000.00");
        supplierReturn(b, wz, sup, r1, who.id(), Timestamp.from(prev.atTime(23, 30).atZone(TASHKENT).toInstant()), "7000.00");
        // Sotuv: 2 ta shu oyda, 1 ta oldingi oyda; qaytarish 1 ta shu oyda
        long o1 = order(b, wz[0], cust, who.id(), "DELIVERED");
        long s1 = sale(b, wz[0], cust, who.id(), o1, d, "1120000.00", "120000.00");
        long o2 = order(b, wz[0], cust, who.id(), "DELIVERED");
        sale(b, wz[0], cust, who.id(), o2, month.atEndOfMonth(), "560000.00", "60000.00");
        long o3 = order(b, wz[0], cust, who.id(), "DELIVERED");
        sale(b, wz[0], cust, who.id(), o3, prev, "999999.00", "0.00");
        salesReturn(b, wz[0], cust, who.id(), s1, o1, d, "112000.00");
        // Fakturalar: shu oyda 1 yuborilgan + 1 kutilayotgan (hozir — muddati oʻtmagan), oldingi oyda 1 kutilayotgan (eski), bekor qilingan buyurtmaniki — koʻrinmaydi
        invoiceTask(b, o1, at(d, 10), who.id());
        // «Hozir»dan 1 daqiqa oldin, lekin oy boshidan erta emas: oy 1-kuni 00:00:00–00:00:59 Toshkentda ham shu oyga tushsin
        java.time.Instant monthStart = d.atStartOfDay(TASHKENT).toInstant();
        java.time.Instant recent = java.time.Instant.now().minusSeconds(60);
        invoiceTask(b, o2, Timestamp.from(recent.isBefore(monthStart) ? monthStart : recent), null);
        // Oldingi oy oxiridan bir kun oldin: oy 1-kuni 00:00–09:00 da ham «1 kundan eski» boʻlib qolsin (31.12 09:00 → 01.01 00:30 — 15,5 soat)
        invoiceTask(b, o3, at(prev.minusDays(1), 9), null);
        invoiceTask(b, order(b, wz[0], cust, who.id(), "CANCELLED"), at(d, 12), null);
    }

    private void newFeatures(boolean on) {
        jdbc.sql("UPDATE company_feature SET enabled = :on WHERE key = 'new_features'").param("on", on).update();
    }

    @Test
    void monthTotalsBranchWallAndCost() throws Exception {
        newFeatures(true);
        try {
            scenario();
        } finally {
            newFeatures(false);
        }
    }

    private void scenario() throws Exception {
        long b = branch();
        long other = branch();
        Session accountant = loginAs("ACCOUNTANT", b);
        Session otherAcc = loginAs("ACCOUNTANT", other);
        YearMonth month = YearMonth.from(LocalDate.now(TASHKENT));
        seed(b, accountant, month, 1);
        seed(other, otherAcc, month, 3);

        // Oʻz filiali (branchId bermasa ham): boshqa filial maʼlumoti kirmaydi
        mvc.perform(get("/api/accounting/summary").param("month", month.toString()).cookie(accountant.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.month").value(month.toString()))
                .andExpect(jsonPath("$.from").value(month.atDay(1).toString()))
                .andExpect(jsonPath("$.to").value(month.atEndOfMonth().toString()))
                .andExpect(jsonPath("$.branchId").value(b))
                .andExpect(jsonPath("$.receipts.count").value(2))
                .andExpect(jsonPath("$.receipts.amount").value("16005.00"))
                .andExpect(jsonPath("$.supplierReturns.count").value(1))
                .andExpect(jsonPath("$.supplierReturns.amount").value("3000.00"))
                .andExpect(jsonPath("$.sales.count").value(2))
                .andExpect(jsonPath("$.sales.amount").value("1680000.00"))
                .andExpect(jsonPath("$.salesVat").value("180000.00"))
                .andExpect(jsonPath("$.salesReturns.count").value(1))
                .andExpect(jsonPath("$.salesReturns.amount").value("112000.00"))
                .andExpect(jsonPath("$.netSales").value("1568000.00"))
                .andExpect(jsonPath("$.invoices.pending").value(1))
                .andExpect(jsonPath("$.invoices.sent").value(1))
                .andExpect(jsonPath("$.invoices.pendingAll").value(2))
                .andExpect(jsonPath("$.invoices.overdueAll").value(1));

        // Boshqa filial — 404; oy formati notoʻgʻri — 400
        mvc.perform(get("/api/accounting/summary").param("branchId", "" + other).cookie(accountant.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/accounting/summary").param("month", "2026-13").cookie(accountant.cookie())).andExpect(status().isBadRequest());
        // Yil chegarasi: 2000 ≤ yil ≤ joriy + 1
        mvc.perform(get("/api/accounting/summary").param("month", "+999999999-12").cookie(accountant.cookie())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("accounting.monthInvalid"));
        mvc.perform(get("/api/accounting/summary").param("month", "1999-12").cookie(accountant.cookie())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/accounting/summary").param("month", month.plusYears(2).toString()).cookie(accountant.cookie()))
                .andExpect(status().isBadRequest());

        // Oldingi oy: shu filialning oldingi oy hujjatlari
        mvc.perform(get("/api/accounting/summary").param("month", month.minusMonths(1).toString()).cookie(accountant.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receipts.count").value(1))
                .andExpect(jsonPath("$.receipts.amount").value("99900.00"))
                .andExpect(jsonPath("$.supplierReturns.amount").value("7000.00"))
                .andExpect(jsonPath("$.sales.amount").value("999999.00"))
                .andExpect(jsonPath("$.invoices.pending").value(1))
                .andExpect(jsonPath("$.invoices.sent").value(0));

        // Direktor: tanlangan filial boʻyicha (ikkinchi filial — 3 baravar kirim miqdori)
        Session director = loginAs("DIRECTOR", b);
        mvc.perform(get("/api/accounting/summary").param("branchId", "" + other).param("month", month.toString()).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(other))
                .andExpect(jsonPath("$.receipts.amount").value("48015.00"))
                .andExpect(jsonPath("$.sales.count").value(2));
        mvc.perform(get("/api/accounting/summary").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").doesNotExist());

        // Tannarx va hisobot ruxsatisiz (invoices.view bor, prices.cost va reports.* yoʻq): kirim, YB qaytarishi, sotuv, QQS, sof sotuv
        // va qaytarish summasi yuborilmaydi — sonlar va fakturalar qoladi
        Session noCost = loginAs(TestRoles.copy(jdbc, "T_OPERATOR_INVOICES", "OPERATOR", "invoices.view"), b);
        mvc.perform(get("/api/accounting/summary").param("month", month.toString()).cookie(noCost.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receipts.count").value(2))
                .andExpect(jsonPath("$.receipts.amount").doesNotExist())
                .andExpect(jsonPath("$.supplierReturns.amount").doesNotExist())
                .andExpect(jsonPath("$.sales.count").value(2))
                .andExpect(jsonPath("$.sales.amount").doesNotExist())
                .andExpect(jsonPath("$.salesVat").doesNotExist())
                .andExpect(jsonPath("$.netSales").doesNotExist())
                .andExpect(jsonPath("$.salesReturns.count").value(1))
                .andExpect(jsonPath("$.salesReturns.amount").doesNotExist())
                .andExpect(jsonPath("$.invoices.sent").value(1));

        // Faqat hisobot ruxsati qoʻshilsa (reports.view) — sotuv summalari qaytadi, kirim summasi esa yoʻq (prices.cost yoʻq)
        Session reportsOnly = loginAs(TestRoles.copy(jdbc, "T_OPERATOR_INV_REP", "OPERATOR", "invoices.view", "reports.view"), b);
        mvc.perform(get("/api/accounting/summary").param("month", month.toString()).cookie(reportsOnly.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sales.amount").value("1680000.00"))
                .andExpect(jsonPath("$.netSales").value("1568000.00"))
                .andExpect(jsonPath("$.receipts.amount").doesNotExist());

        // Ruxsatsiz rol — 403
        Session cashier = loginAs("CASHIER", b);
        mvc.perform(get("/api/accounting/summary").cookie(cashier.cookie())).andExpect(status().isForbidden());

        // «Yangi imkoniyatlar» kaliti oʻchiq — ruxsati bor buxgalterga ham 403 feature.off
        newFeatures(false);
        mvc.perform(get("/api/accounting/summary").param("month", month.toString()).cookie(accountant.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("feature.off"));
    }
}
