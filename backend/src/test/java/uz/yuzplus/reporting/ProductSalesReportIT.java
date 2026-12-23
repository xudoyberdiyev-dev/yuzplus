package uz.yuzplus.reporting;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import uz.yuzplus.TestcontainersConfig;

/** Mahsulotlar savdosi va yalpi foyda (SPEC 8): sotuv − qaytarish qatorlari, guruhlar, mijoz filtri, tannarx/rentabellik faqat prices.cost bilan, reports.own. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProductSalesReportIT {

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

    @Test
    void productsCategoriesMakersProfitAndScope() throws Exception {
        long b = branch();
        long other = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        long cat = jdbc.sql("INSERT INTO category (name) VALUES (:n) RETURNING id").param("n", "Analgetik " + UUID.randomUUID().toString().substring(0, 4))
                .query(Long.class).single();
        long maker = jdbc.sql("INSERT INTO manufacturer (name) VALUES (:n) RETURNING id").param("n", "KRKA " + UUID.randomUUID().toString().substring(0, 4))
                .query(Long.class).single();
        long pa = product("Paracetamol", cat, maker);
        long pb = product("Vitamin C", null, null);
        long ba = batch(pa, "8000.00");
        long bb = batch(pb, "5000.00");
        Session op1 = loginAs(uz.yuzplus.TestRoles.operatorWithOwnReports(jdbc), b);
        Session op2 = loginAs(uz.yuzplus.TestRoles.operatorWithOwnReports(jdbc), b);
        Cookie director = loginAs("DIRECTOR", b).cookie();
        Cookie manager = loginAs("BRANCH_MANAGER", b).cookie();
        Cookie cashier = loginAs("CASHIER", b).cookie();
        long c1 = customer();
        long c2 = customer();

        long[] s1 = sale(b, w, c1, op1.id(), "POSTED", new L(pa, ba, 10, "15000.00", "150000.00", "16071.43", "8000.00"),
                new L(pb, bb, 4, "8000.00", "32000.00", "3428.57", "5000.00"));
        returned(s1, 0, b, w, c1, op1.id(), new L(pa, ba, 2, "15000.00", "30000.00", "3214.29", "8000.00"));
        sale(b, w, c2, op2.id(), "POSTED", new L(pa, ba, 5, "15000.00", "75000.00", "8035.71", "8000.00"));
        // Bekor qilingan sotuv (yetkazilmadi) — kirmaydi
        sale(b, w, c2, op2.id(), "CANCELLED", new L(pa, ba, 100, "15000.00", "1500000.00", "160714.29", "8000.00"));
        String t = today().toString();

        mvc.perform(get("/api/reports/product-sales").cookie(cashier)).andExpect(status().isForbidden());
        // Mahsulot bo'yicha: A — 15 sotildi, 2 qaytdi; sof 195 000; QQSsiz 174 107,15; tannarx QQSsiz (HQ1, QQS to'lovchi filial):
        // 71 428,57 + 35 714,29 − 14 285,71 = 92 857,15; foyda 81 250,00 (46,7%)
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("to", t).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupBy").value("PRODUCT"))
                .andExpect(jsonPath("$.costVisible").value(true))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].key").value(String.valueOf(pa)))
                .andExpect(jsonPath("$.rows[0].code").isNotEmpty())
                .andExpect(jsonPath("$.rows[0].qtySold").value(15))
                .andExpect(jsonPath("$.rows[0].qtyReturned").value(2))
                .andExpect(jsonPath("$.rows[0].qtyNet").value(13))
                .andExpect(jsonPath("$.rows[0].net").value("195000.00"))
                .andExpect(jsonPath("$.rows[0].cost").value("92857.15"))
                .andExpect(jsonPath("$.rows[0].profit").value("81250.00"))
                .andExpect(jsonPath("$.rows[0].margin").value("46.7"))
                .andExpect(jsonPath("$.rows[1].profit").value("10714.29"))
                .andExpect(jsonPath("$.rows[1].margin").value("37.5"))
                .andExpect(jsonPath("$.total.qtyNet").value(17))
                .andExpect(jsonPath("$.total.net").value("227000.00"))
                .andExpect(jsonPath("$.total.profit").value("91964.29"));
        // HQ1: QQS to'lovchi bo'lmagan filialda tannarx — kirim narxida (QQS ajratilmaydi)
        jdbc.sql("UPDATE branch SET vat_payer = false WHERE id = :b").param("b", b).update();
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("to", t).cookie(director))
                .andExpect(jsonPath("$.rows[0].cost").value("104000.00"))
                .andExpect(jsonPath("$.total.profit").value("78678.58"));
        jdbc.sql("UPDATE branch SET vat_payer = true WHERE id = :b").param("b", b).update();
        // Kategoriya va ishlab chiqaruvchi: ko'rsatilmagani — bo'sh kalit
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("groupBy", "CATEGORY").cookie(director))
                .andExpect(jsonPath("$.rows[0].key").value(String.valueOf(cat)))
                .andExpect(jsonPath("$.rows[0].code").doesNotExist())
                .andExpect(jsonPath("$.rows[1].key").value(""))
                .andExpect(jsonPath("$.rows[1].net").value("32000.00"));
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("groupBy", "MANUFACTURER").cookie(director))
                .andExpect(jsonPath("$.rows[0].key").value(String.valueOf(maker)));
        // Kategoriya / ishlab chiqaruvchi filtri: kategoriyasiz mahsulot (32 000) chiqib ketadi
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("categoryId", "" + cat).cookie(director))
                .andExpect(jsonPath("$.categoryId").value(cat))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.total.net").value("195000.00"));
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("manufacturerId", "" + maker)
                .param("groupBy", "CATEGORY").cookie(director))
                .andExpect(jsonPath("$.manufacturerId").value(maker));
        // Mijoz filtri
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("customerId", "" + c2).cookie(director))
                .andExpect(jsonPath("$.customerId").value(c2))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].qtySold").value(5))
                .andExpect(jsonPath("$.total.net").value("75000.00"));
        // Operator (reports.own): faqat o'z buyurtmalari, tannarxsiz
        mvc.perform(get("/api/reports/product-sales").param("from", t).cookie(op1.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mineOnly").value(true))
                .andExpect(jsonPath("$.costVisible").value(false))
                .andExpect(jsonPath("$.total.net").value("152000.00"))
                .andExpect(jsonPath("$.rows[0].cost").doesNotExist())
                .andExpect(jsonPath("$.rows[0].margin").doesNotExist());
        // Filial rahbari: boshqa filial — yopiq
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + other).cookie(manager)).andExpect(status().isNotFound());
        mvc.perform(get("/api/reports/product-sales/export").param("branchId", "" + b).param("from", t).param("groupBy", "CATEGORY").cookie(director))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
    }

    /** V2-M2: «Menejer» filtri — buyurtmaga yozilgan masʼul boʻyicha; kalit oʻchiq boʻlsa eʼtiborsiz. */
    @Test
    void managerFilter() throws Exception {
        long b = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        long pa = product("Ibuprofen", null, null);
        long ba = batch(pa, "1000.00");
        Session op = loginAs(uz.yuzplus.TestRoles.operatorWithOwnReports(jdbc), b);
        Session mgr = loginAs("OPERATOR", b);
        Cookie director = loginAs("DIRECTOR", b).cookie();
        long c1 = customer();
        long c2 = customer();
        jdbc.sql("UPDATE counterparty SET manager_employee_id = :m WHERE id = :c").param("m", mgr.id()).param("c", c1).update();
        sale(b, w, c1, op.id(), "POSTED", new L(pa, ba, 3, "2000.00", "6000.00", "0.00", "1000.00"));
        sale(b, w, c2, op.id(), "POSTED", new L(pa, ba, 2, "2000.00", "4000.00", "0.00", "1000.00"));
        String t = today().toString();

        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("managerId", "" + mgr.id()).cookie(director))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.managerId").value(mgr.id()))
                    .andExpect(jsonPath("$.total.qtySold").value(3))
                    .andExpect(jsonPath("$.total.net").value("6000.00"))
                    .andExpect(jsonPath("$.managers.length()").value(1))
                    .andExpect(jsonPath("$.managers[0].id").value(mgr.id()));
            mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("noManager", "true").cookie(director))
                    .andExpect(jsonPath("$.noManager").value(true))
                    .andExpect(jsonPath("$.total.qtySold").value(2));
            mvc.perform(get("/api/reports/product-sales/export").param("branchId", "" + b).param("from", t).param("managerId", "" + mgr.id())
                            .cookie(director))
                    .andExpect(status().isOk());
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
        mvc.perform(get("/api/reports/product-sales").param("branchId", "" + b).param("from", t).param("managerId", "" + mgr.id()).cookie(director))
                .andExpect(jsonPath("$.total.qtySold").value(5))
                .andExpect(jsonPath("$.managerId").doesNotExist())
                .andExpect(jsonPath("$.managers").doesNotExist());
    }
}
