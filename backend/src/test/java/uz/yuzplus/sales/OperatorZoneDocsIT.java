package uz.yuzplus.sales;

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
                "orders.create", "qm.create");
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
    }
}
