package uz.yuzplus.sales;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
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
 * OK2 operator zonasi ({@code clients.zoneOnly}): buyurtma kiritish yordamchilari, hisob-faktura (JSON/PDF/Excel, ommaviy PDF),
 * faktura shakllari, mijoz qaytarishlari (QM) va mijoz nomidagi kodlar — faqat oʻz zonasidagi mijozlar (yoki oʻzi yaratgan buyurtma).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OperatorZoneDocsIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private record Session(Cookie cookie, long id) {}

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Zona sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(700_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "zd" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :login, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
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

    private long customer(long branch, Long zone) {
        String name = "Dorixona zd " + UUID.randomUUID().toString().substring(0, 6);
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, search_text) VALUES (:t, :n, true, lower(:n)) RETURNING id")
                .param("t", String.valueOf(450_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", name)
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", id).param("b", branch).param("z", zone).update();
        return id;
    }

    private record Sold(long order, long sale) {}

    /** Yetkazilgan buyurtma + oʻtkazilgan sotuv (qatorsiz — hujjat sarlavhasi uchun yetarli). */
    private Sold sold(long branch, long warehouse, long customer, long by) {
        String n = UUID.randomUUID().toString().substring(0, 8);
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'CASH', 'DELIVERED', 100, :e) RETURNING id""")
                .param("n", "BY-ZD-" + n).param("b", branch).param("w", warehouse).param("c", customer).param("e", by)
                .query(Long.class).single();
        long sale = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  created_by)
                VALUES (:n, :i, :o, :b, :w, :c, CURRENT_DATE, 100, 0, 0, :e) RETURNING id""")
                .param("n", "SV-ZD-" + n).param("i", "HF-ZD-" + n).param("o", order).param("b", branch).param("w", warehouse)
                .param("c", customer).param("e", by)
                .query(Long.class).single();
        return new Sold(order, sale);
    }

    private long customerReturn(long branch, long warehouse, long customer, Sold s, long by) {
        return jdbc.sql("""
                INSERT INTO customer_return (number, branch_id, sale_id, order_id, customer_id, warehouse_id, return_date, total, created_by)
                VALUES (:n, :b, :s, :o, :c, :w, CURRENT_DATE, 10, :e) RETURNING id""")
                .param("n", "QM-ZD-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("s", s.sale())
                .param("o", s.order()).param("c", customer).param("w", warehouse).param("e", by)
                .query(Long.class).single();
    }

    /** Yetkazilgan, «Mijoz nomiga» kodli buyurtma: bitta qator va bitta sotilgan kod. */
    private long marked(long branch, long warehouse, long customer, long by) {
        String n = UUID.randomUUID().toString().substring(0, 8);
        long product = jdbc.sql("INSERT INTO product (unit_id, code, name) SELECT id, :c, 'Zona kod ' || :c FROM unit ORDER BY id LIMIT 1 RETURNING id")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .query(Long.class).single();
        long batch = jdbc.sql("""
                INSERT INTO batch (product_id, number, expiry_date, cost, source_type) VALUES (:p, 'B1', CURRENT_DATE + 365, 1, 'TST') RETURNING id""")
                .param("p", product).query(Long.class).single();
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', :e) RETURNING id""")
                .param("n", "BY-ZK-" + n).param("b", branch).param("w", warehouse).param("c", customer).param("e", by)
                .query(Long.class).single();
        long line = jdbc.sql("INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price) VALUES (:o, 1, :p, 1, 10) RETURNING id")
                .param("o", order).param("p", product).query(Long.class).single();
        jdbc.sql("UPDATE sales_order SET status = 'DELIVERED' WHERE id = :o").param("o", order).update();
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_raw, status, scanned_by,
                                              closed_by, closed_at)
                VALUES (:o, :l, :bt, '04601234567893', :s, 'L1', 'D', '(01)04601234567893(21)' || :s, '010460123456789321' || :s, 'SOLD', :e,
                        :e, now())""")
                .param("o", order).param("l", line).param("bt", batch).param("s", "Z" + n).param("e", by)
                .update();
        return order;
    }

    /** Faktura vazifasida har turdagi fayllar soni cheklangan — bir vaqtda yuklashda ham; TTN toʻlsa ham e-faktura yuklanadi. */
    @Test
    void invoiceTaskFileCountIsLimitedAlsoInParallel() throws Exception {
        long b = branch();
        long warehouse = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b)
                .query(Long.class).single();
        Session accountant = loginAs("ACCOUNTANT", b);
        long order = sold(b, warehouse, customer(b, null), accountant.id()).order();
        long task = jdbc.sql("INSERT INTO invoice_task (order_id, branch_id) VALUES (:o, :b) RETURNING id").param("o", order).param("b", b)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO invoice_task_file (task_id, kind, file_name, content_type, size_bytes, data, created_by)
                SELECT :t, 'TTN', 'f' || n || '.pdf', 'application/pdf', 4, '\\x25504446'::bytea, :e FROM generate_series(1, 18) n""")
                .param("t", task).param("e", accountant.id()).update();
        assertThat(uz.yuzplus.TestUploads.parallel(mvc, "/api/invoice-tasks/" + task + "/files?kind=TTN", accountant.cookie(), 6))
                .containsExactly(201, 201, 409, 409, 409, 409);
        assertThat(jdbc.sql("SELECT count(*) FROM invoice_task_file WHERE task_id = :t").param("t", task).query(Integer.class).single()).isEqualTo(20);
        mvc.perform(uz.yuzplus.TestUploads.pdf("/api/invoice-tasks/" + task + "/files?kind=TTN", accountant.cookie()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("invoiceTask.fileLimit"));
        // Chegara har turga alohida: TTN toʻlgan vazifa qulflanib qolmaydi
        mvc.perform(uz.yuzplus.TestUploads.pdf("/api/invoice-tasks/" + task + "/files?kind=EFAKTURA", accountant.cookie()))
                .andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT count(*) FROM invoice_task_file WHERE task_id = :t AND kind = 'EFAKTURA'").param("t", task)
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZoneDocuments() throws Exception {
        long b = branch();
        long warehouse = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b)
                .query(Long.class).single();
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        long other = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        long cIn = customer(b, own);
        long cOut = customer(b, other);

        Session boss = loginAs("BRANCH_MANAGER", b);
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_DOCS", "OPERATOR", "clients.zoneOnly", "orders.view",
                "orders.create", "qm.create", "qm.approve", "qm.cancelPosted", "clients.view", "prices.view", "prices.cost");
        Session op = loginAs(zoneRole, b);
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", own).param("e", op.id()).param("by", boss.id())
                .update();
        Sold sIn = sold(b, warehouse, cIn, boss.id());
        Sold sOut = sold(b, warehouse, cOut, boss.id());
        long rIn = customerReturn(b, warehouse, cIn, sIn, boss.id());
        long rOut = customerReturn(b, warehouse, cOut, sOut, boss.id());
        Cookie s = op.cookie();

        // T1: buyurtma kiritish yordamchilari
        mvc.perform(get("/api/orders/previous").cookie(s).param("customerId", String.valueOf(cIn))).andExpect(status().isOk());
        mvc.perform(get("/api/orders/previous").cookie(s).param("customerId", String.valueOf(cOut))).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/customer-credit").cookie(s).param("warehouseId", String.valueOf(warehouse))
                .param("customerId", String.valueOf(cOut))).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/default-payment-type").cookie(s).param("customerId", String.valueOf(cIn)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/orders/default-payment-type").cookie(s).param("customerId", String.valueOf(cOut)))
                .andExpect(status().isNotFound());

        // T2: hisob-faktura va faktura shakllari
        mvc.perform(get("/api/orders/" + sIn.order() + "/invoice").cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice/pdf").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice/xlsx").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/invoices/pdf").cookie(s).param("ids", String.valueOf(sOut.order()))).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/" + sIn.order() + "/invoice-forms").cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice-forms").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice-forms/WAREHOUSE2/xlsx").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/xlsx").cookie(s).param("ids", String.valueOf(sOut.order())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/pdf").cookie(s).param("ids", String.valueOf(sOut.order())))
                .andExpect(status().isNotFound());
        // Rahbar (cheklovsiz) — ikkalasi ham koʻrinadi
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice").cookie(boss.cookie())).andExpect(status().isOk());

        // Mijoz hujjatlari (hisob-faktura / taklif / spetsifikatsiya): begona zona — 404; oʻzi yaratgan buyurtma — koʻrinadi
        long mine = sold(b, warehouse, cOut, op.id()).order();
        mvc.perform(get("/api/orders/" + sIn.order() + "/client-docs").cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + mine + "/client-docs").cookie(s)).andExpect(status().isOk());
        for (String path : new String[] {"", "/INVOICE/xlsx", "/INVOICE/pdf", "/zip"}) {
            mvc.perform(get("/api/orders/" + sOut.order() + "/client-docs" + path).cookie(s)).andExpect(status().isNotFound());
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/orders/" + sOut.order() + "/client-docs/contract")
                        .with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON).content("{\"contractId\":1}"))
                .andExpect(status().isNotFound());

        // T2: mijoz qaytarishlari
        mvc.perform(get("/api/customer-returns").cookie(s).param("size", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem((int) rIn)))
                .andExpect(jsonPath("$.items[*].id", not(hasItem((int) rOut))));
        mvc.perform(get("/api/customer-returns/" + rOut).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/customer-returns/" + rIn).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/customer-returns/sales").cookie(s).param("customerId", String.valueOf(cOut))).andExpect(status().isNotFound());
        mvc.perform(get("/api/customer-returns/sales/" + sOut.sale() + "/lines").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(post("/api/customer-returns").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"saleId\":" + sOut.sale() + ",\"lines\":[{\"saleLineId\":1,\"qty\":1,\"reason\":\"OTHER\"}]}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/customer-returns").cookie(boss.cookie()).param("size", "200"))
                .andExpect(jsonPath("$.items[*].id", hasItem((int) rOut)));

        // Global qidiruv: begona zona QM raqami va mijozi chiqmaydi; oʻz zonasidagisi — chiqadi; rahbar — ikkalasini koʻradi
        String nIn = jdbc.sql("SELECT number FROM customer_return WHERE id = :id").param("id", rIn).query(String.class).single();
        String nOut = jdbc.sql("SELECT number FROM customer_return WHERE id = :id").param("id", rOut).query(String.class).single();
        mvc.perform(get("/api/search").cookie(s).param("q", nOut))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_RETURN')].title", not(hasItem(nOut))));
        mvc.perform(get("/api/search").cookie(s).param("q", nIn))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_RETURN')].title", hasItem(nIn)));
        mvc.perform(get("/api/search").cookie(boss.cookie()).param("q", nOut))
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_RETURN')].title", hasItem(nOut)));
        // Oʻzi yaratgan begona zona QM — roʻyxatdagidek qidiruvda ham koʻrinadi
        long rOwn = customerReturn(b, warehouse, cOut, sOut, op.id());
        String nOwn = jdbc.sql("SELECT number FROM customer_return WHERE id = :id").param("id", rOwn).query(String.class).single();
        mvc.perform(get("/api/search").cookie(s).param("q", nOwn))
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_RETURN')].title", hasItem(nOwn)));

        // QM amallari: begona zona qaytarishi — 404 (holatidan qatʼi nazar)
        mvc.perform(post("/api/customer-returns/" + rOut + "/approve").with(csrf()).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(post("/api/customer-returns/" + rOut + "/reject").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"sinov\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/customer-returns/" + rOut + "/cancel").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"sinov\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT status FROM customer_return WHERE id = :id").param("id", rOut).query(String.class).single())
                .isEqualTo("PENDING");

        // Aralash ids: ommaviy hisob-faktura PDF begonasini jim tashlaydi, faktura shakllari — 404
        mvc.perform(get("/api/orders/invoices/pdf").cookie(s).param("ids", sIn.order() + "," + sOut.order())).andExpect(status().isOk());
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/xlsx").cookie(s).param("ids", sIn.order() + "," + sOut.order()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/pdf").cookie(s).param("ids", sIn.order() + "," + sOut.order()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/xlsx").cookie(s).param("ids", String.valueOf(sIn.order())))
                .andExpect(status().isOk());

        // Faktura navbati: vazifa va fayl — begona zona buyurtmasi 404, roʻyxatda yoʻq
        long tIn = jdbc.sql("INSERT INTO invoice_task (order_id, branch_id) VALUES (:o, :b) RETURNING id").param("o", sIn.order())
                .param("b", b).query(Long.class).single();
        long tOut = jdbc.sql("INSERT INTO invoice_task (order_id, branch_id) VALUES (:o, :b) RETURNING id").param("o", sOut.order())
                .param("b", b).query(Long.class).single();
        long fOut = jdbc.sql("""
                INSERT INTO invoice_task_file (task_id, kind, file_name, content_type, size_bytes, data, created_by)
                VALUES (:t, 'EFAKTURA', 'f.pdf', 'application/pdf', 4, '\\x25504446'::bytea, :e) RETURNING id""")
                .param("t", tOut).param("e", boss.id()).query(Long.class).single();
        mvc.perform(get("/api/invoice-tasks/by-order/" + sIn.order()).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/invoice-tasks/by-order/" + sOut.order()).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/invoice-tasks/files/" + fOut).cookie(s)).andExpect(status().isNotFound());
        Session accountant = loginAs("ACCOUNTANT", b);
        mvc.perform(get("/api/invoice-tasks/files/" + fOut).cookie(accountant.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/invoice-tasks/by-order/" + sOut.order()).cookie(accountant.cookie()))
                .andExpect(jsonPath("$.task.id").value(tOut));
        assertThat(tIn).isPositive();

        // Mijoz nomidagi kodlar: begona zona mijozi — boʻsh; zonasiz kassir — koʻradi
        marked(b, warehouse, cIn, boss.id());
        marked(b, warehouse, cOut, boss.id());
        mvc.perform(get("/api/marking/customer-codes").cookie(s).param("customerId", String.valueOf(cIn)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/marking/customer-codes").cookie(s).param("customerId", String.valueOf(cOut)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        Session cashier = loginAs("CASHIER", b);
        mvc.perform(get("/api/marking/customer-codes").cookie(cashier.cookie()).param("customerId", String.valueOf(cOut)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));

        // Zonasiz omborchi — begona zona buyurtmasi hujjatlarini koʻradi
        Session keeper = loginAs("WAREHOUSE_MANAGER", b);
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice").cookie(keeper.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + sOut.order() + "/invoice-forms").cookie(keeper.cookie())).andExpect(status().isOk());
    }
}
