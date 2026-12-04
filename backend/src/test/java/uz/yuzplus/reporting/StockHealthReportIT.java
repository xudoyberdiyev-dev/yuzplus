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
 * DH4 · Ombor salomatligi: ombor qiymati tannarxda, tezlik guruhlari (90 kunlik sotuv), o'lik tovar, aylanish, FEFO bo'yicha muddatigacha
 * sotilmaydigan partiya va tavsiya; ruxsat (prices.cost) va .xlsx.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class StockHealthReportIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/reports/director/stock-health";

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
                SELECT id, :c, 'Ombor sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "sh" + UUID.randomUUID().toString().substring(0, 8);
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

    private long product(String name) {
        return jdbc.sql("INSERT INTO product (unit_id, code, name) SELECT id, :c, :n FROM unit ORDER BY id LIMIT 1 RETURNING id")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999))).param("n", name)
                .query(Long.class).single();
    }

    private long batch(long product, String number, int expiryInDays, String cost) {
        return jdbc.sql("""
                INSERT INTO batch (product_id, number, expiry_date, cost, source_type, source_id)
                VALUES (:p, :n, :x, CAST(:c AS NUMERIC), 'KR', 1) RETURNING id""")
                .param("p", product).param("n", number)
                .param("x", java.sql.Date.valueOf(today().plusDays(expiryInDays))).param("c", cost)
                .query(Long.class).single();
    }

    private void stock(long branch, long warehouse, long zone, long product, long batch, int qty) {
        jdbc.sql("INSERT INTO stock_balance (branch_id, warehouse_id, zone_id, product_id, batch_id, qty) VALUES (:b, :w, :z, :p, :bt, :q)")
                .param("b", branch).param("w", warehouse).param("z", zone).param("p", product).param("bt", batch).param("q", qty).update();
    }

    /** O'tkazilgan sotuv: bitta qator (tannarx — dona uchun). */
    private void sold(long branch, long warehouse, long customer, long by, long product, long batch, int qty, String cost) {
        // Buyurtma qatorlari faqat qoralamada qo'shiladi (trigger): avval DRAFT, keyin DELIVERED
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', 'TRANSFER', 'DRAFT', 1, :e) RETURNING id""")
                .param("n", "BY-TST-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("w", warehouse).param("c", customer)
                .param("d", java.sql.Date.valueOf(today())).param("e", by)
                .query(Long.class).single();
        long ol = jdbc.sql("INSERT INTO sales_order_line (order_id, line_no, product_id, qty) VALUES (:o, 1, :p, :q) RETURNING id")
                .param("o", o).param("p", product).param("q", qty).query(Long.class).single();
        jdbc.sql("UPDATE sales_order SET status = 'DELIVERED' WHERE id = :o").param("o", o).update();
        String n = UUID.randomUUID().toString().substring(0, 8);
        long s = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total, created_by)
                VALUES (:n, :i, :o, :b, :w, :c, :d, 1, 0, 0, :e) RETURNING id""")
                .param("n", "SV-TST-" + n).param("i", "HF-TST-" + n).param("o", o).param("b", branch).param("w", warehouse).param("c", customer)
                .param("d", java.sql.Date.valueOf(today().minusDays(10))).param("e", by)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sale_line (sale_id, order_line_id, product_id, batch_id, qty, price, amount, vat_rate, vat_amount, cost)
                VALUES (:s, :ol, :p, :bt, :q, 1, 1, 0, 0, CAST(:c AS NUMERIC))""")
                .param("s", s).param("ol", ol).param("p", product).param("bt", batch).param("q", qty).param("c", cost).update();
    }

    @Test
    void valueSpeedAndRiskBatches() throws Exception {
        long b = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        long z = jdbc.sql("INSERT INTO zone (warehouse_id, type, name) VALUES (:w, 'MAIN', 'Asosiy zona') RETURNING id").param("w", w)
                .query(Long.class).single();
        Session director = loginAs("DIRECTOR", b);
        Cookie cashier = loginAs("CASHIER", b).cookie();
        long c = customer();
        // P1: 90 kunda 855 dona sotilgan (kuniga 9,5); qoldiq 100 (20 kun) + 1.240 (73 kun), tannarx 1.000
        long p1 = product("Ambroksol sinov");
        long b1 = batch(p1, "A1", 20, "1000.00");
        long b2 = batch(p1, "A2311", 73, "1000.00");
        stock(b, w, z, p1, b1, 100);
        stock(b, w, z, p1, b2, 1240);
        sold(b, w, c, director.id(), p1, b1, 855, "1000.00");
        // P2: sotilmagan (o'lik), 10 × 5.000, muddati 400 kundan keyin — baribir sotilmaydi
        long p2 = product("Oʻlik sinov");
        stock(b, w, z, p2, batch(p2, "D1", 400, "5000.00"), 10);

        mvc.perform(get(URL).cookie(cashier)).andExpect(status().isForbidden());
        mvc.perform(get(URL).param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("1390000.00"))
                .andExpect(jsonPath("$.products").value(2))
                .andExpect(jsonPath("$.batches").value(3))
                // 1.390.000 / (855.000 / 90) = 146,3
                .andExpect(jsonPath("$.turnoverDays").value(146))
                .andExpect(jsonPath("$.deadValue").value("50000.00"))
                .andExpect(jsonPath("$.deadProducts").value(1))
                .andExpect(jsonPath("$.deadPct").value("3.6"))
                .andExpect(jsonPath("$.groups[2].speed").value("SLOW"))
                .andExpect(jsonPath("$.groups[2].value").value("1340000.00"))
                .andExpect(jsonPath("$.groups[3].speed").value("DEAD"))
                // FEFO: 73 kunda 693 dona, 100 tasi birinchi partiyadan — A2311 dan 593 sotiladi, 647 × 1.000 xavfda
                .andExpect(jsonPath("$.atRiskBatches").value(2))
                .andExpect(jsonPath("$.atRiskValue").value("697000.00"))
                .andExpect(jsonPath("$.risks[0].batch").value("A2311"))
                .andExpect(jsonPath("$.risks[0].daysLeft").value(73))
                .andExpect(jsonPath("$.risks[0].daily").value("9.5"))
                .andExpect(jsonPath("$.risks[0].sellable").value(593))
                .andExpect(jsonPath("$.risks[0].sellablePct").value(47))
                .andExpect(jsonPath("$.risks[0].advice").value("PROMO"))
                .andExpect(jsonPath("$.risks[1].batch").value("D1"))
                .andExpect(jsonPath("$.risks[1].advice").value("RETURN_SUPPLIER"))
                .andExpect(jsonPath("$.insights[?(@.kind == 'AT_RISK')].amount").value(Matchers.contains("697000.00")));

        mvc.perform(get(URL + "/export").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", Matchers.startsWith("application/vnd.openxmlformats")));
    }

    @Test
    void branchManagerSeesOnlyOwnBranch() throws Exception {
        long b = branch();
        long other = branch();
        Cookie manager = loginAs("BRANCH_MANAGER", b).cookie();
        mvc.perform(get(URL).param("branchId", "" + other).cookie(manager)).andExpect(status().isNotFound());
        mvc.perform(get(URL).cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.branchId").value(b));
    }
}
