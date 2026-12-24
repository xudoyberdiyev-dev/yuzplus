package uz.yuzplus.reporting.kpi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestRoles;
import uz.yuzplus.TestcontainersConfig;

/**
 * OK1–OK6 (egasi 01.12.2026): zona → operator, operator mijoz cheklovi (serverda), savdo rejasi va KPI hisobi (jurnaldan).
 * Ikki rol: Direktor va Operator (zona cheklovi bilan — {@code clients.zoneOnly}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OperatorKpiIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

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
                SELECT id, :c, 'KPI sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "ok" + UUID.randomUUID().toString().substring(0, 8);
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

    private ResultActions send(MockHttpServletRequestBuilder b, Cookie session, String body) throws Exception {
        return mvc.perform(b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static LocalDate today() {
        return LocalDate.now(TASHKENT);
    }

    private long zone(long branch, String name) {
        return jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch).param("n", name)
                .query(Long.class).single();
    }

    private long customer(String tag, long branch, Long zone) {
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, search_text) VALUES (:t, :n, true, lower(:n)) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Dorixona " + tag + " " + UUID.randomUUID().toString().substring(0, 4))
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", id).param("b", branch).param("z", zone).update();
        return id;
    }

    /** Sotuv (jurnal): buyurtma + SV + mijoz qarzi yozuvi. */
    private long sale(long branch, long warehouse, long customer, long by, LocalDate date, String total, LocalDate due) {
        String n = UUID.randomUUID().toString().substring(0, 8);
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', 'TRANSFER', 'DELIVERED', CAST(:a AS NUMERIC), :e) RETURNING id""")
                .param("n", "BY-OK-" + n).param("b", branch).param("w", warehouse).param("c", customer).param("d", java.sql.Date.valueOf(date))
                .param("a", total).param("e", by).query(Long.class).single();
        long sale = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  due_date, created_by)
                VALUES (:n, :i, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), 0, 0, :due, :e) RETURNING id""")
                .param("n", "SV-OK-" + n).param("i", "HF-OK-" + n).param("o", order).param("b", branch).param("w", warehouse)
                .param("c", customer).param("d", java.sql.Date.valueOf(date)).param("a", total)
                .param("due", due == null ? null : java.sql.Date.valueOf(due)).param("e", by)
                .query(Long.class).single();
        ledger(branch, customer, total, "SV", sale, null, date);
        return sale;
    }

    private void ledger(long branch, long customer, String amount, String type, long docId, Long appliesSale, LocalDate date) {
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number,
                                          applies_doc_type, applies_doc_id)
                VALUES (:at, :b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :t, :d, :n, :at2, :ai)""")
                .param("at", java.sql.Timestamp.from(ZonedDateTime.of(date.atTime(12, 0), TASHKENT).toInstant()))
                .param("b", branch).param("c", customer).param("a", amount).param("t", type).param("d", docId)
                .param("n", type + "-OK-" + docId).param("at2", appliesSale == null ? null : "SV").param("ai", appliesSale)
                .update();
    }

    @Test
    void zonesRestrictOperatorAndKpiFollowsCashAndPlan() throws Exception {
        long b = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        String zoneRole = TestRoles.copy(jdbc, "T_OPERATOR_ZONE", "OPERATOR", "clients.zoneOnly");
        Session director = loginAs("DIRECTOR", b);
        Session op1 = loginAs(zoneRole, b);
        Session op2 = loginAs(zoneRole, b);
        String tag = UUID.randomUUID().toString().substring(0, 6);
        long z1 = zone(b, "Chilonzor " + tag);
        long z2 = zone(b, "Yunusobod " + tag);
        long c1 = customer(tag, b, z1);
        long c2 = customer(tag, b, z2);
        long c3 = customer(tag, b, null);
        LocalDate today = today();
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate prevStart = monthStart.minusMonths(1);

        // OK1: faqat Direktor biriktiradi; operator — 403
        send(post("/api/sales-zones/" + z1 + "/owner"), op1.cookie(), "{\"employeeId\":" + op1.id() + "}").andExpect(status().isForbidden());
        send(post("/api/sales-zones/" + z1 + "/owner"), director.cookie(), "{\"employeeId\":" + op1.id() + ",\"validFrom\":\"" + prevStart + "\"}")
                .andExpect(status().isOk());
        send(post("/api/sales-zones/" + z2 + "/owner"), director.cookie(), "{\"employeeId\":" + op2.id() + ",\"validFrom\":\"" + prevStart + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].kind").value("OWNER"));
        mvc.perform(get("/api/sales-zones").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(jsonPath("$[?(@.id == " + z1 + ")].operatorId").value(org.hamcrest.Matchers.contains((int) op1.id())));

        // OK2: operator faqat oʻz zonasi mijozlarini koʻradi va faqat ulardan buyurtma oladi; Direktor — hammasini
        mvc.perform(get("/api/counterparties").param("role", "CUSTOMER").param("q", tag).cookie(op1.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(c1));
        mvc.perform(get("/api/counterparties").param("role", "CUSTOMER").param("q", tag).cookie(director.cookie()))
                .andExpect(jsonPath("$.total").value(3));
        mvc.perform(get("/api/counterparties/" + c2).cookie(op1.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + c3).cookie(op1.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + c1).cookie(op1.cookie())).andExpect(status().isOk());
        send(post("/api/orders"), op1.cookie(), "{\"warehouseId\":" + w + ",\"customerId\":" + c2 + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\",\"lines\":[]}")
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/sales-zones/unassigned").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.withoutZone").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        // Vaqtincha oʻtkazish (taʼtil): z2 → op1 bugundan 3 kun; bekor qilinsa — qaytadi
        MvcResult temp = send(post("/api/sales-zones/" + z2 + "/temp"), director.cookie(),
                        "{\"employeeId\":" + op1.id() + ",\"validFrom\":\"" + today + "\",\"validTo\":\"" + today.plusDays(3) + "\",\"note\":\"Taʼtil\"}")
                .andExpect(status().isOk()).andReturn();
        mvc.perform(get("/api/counterparties/" + c2).cookie(op1.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + c2).cookie(op2.cookie())).andExpect(status().isNotFound());
        long tempId = ((Number) com.jayway.jsonpath.JsonPath.read(temp.getResponse().getContentAsString(), "$[0].id")).longValue();
        send(post("/api/sales-zones/" + z2 + "/operators/" + tempId + "/cancel"), director.cookie(), "{}").andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + c2).cookie(op1.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + c2).cookie(op2.cookie())).andExpect(status().isOk());

        // OK3: reja — oshgan qism foizi majburiy; kesishgan reja — 409 (parallel ham)
        LocalDate monthEnd = today.withDayOfMonth(today.lengthOfMonth());
        String plan = "{\"operatorId\":" + op1.id() + ",\"periodKind\":\"MONTH\",\"dateFrom\":\"" + monthStart + "\",\"dateTo\":\"" + monthEnd
                + "\",\"planAmount\":\"100000000\",\"kpiPct\":\"7,5\"%s}";
        send(post("/api/sales-plans"), director.cookie(), plan.formatted("")).andExpect(status().isBadRequest());
        // NUMERIC(18,2) ga sigʻmaydigan reja summasi — 500 emas, salesPlan.badAmount
        send(post("/api/sales-plans"), director.cookie(),
                plan.replace("\"100000000\"", "\"99999999999999999999.99\"").formatted(",\"overPct\":\"10\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("salesPlan.badAmount"));
        send(post("/api/sales-plans"), op1.cookie(), plan.formatted(",\"overPct\":\"10\"")).andExpect(status().isForbidden());
        ExecutorService pool = uz.yuzplus.TestTenants.pool(2);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                fs.add(pool.submit(() -> send(post("/api/sales-plans"), director.cookie(), plan.formatted(",\"overPct\":\"10\"")).andReturn()
                        .getResponse().getStatus()));
            }
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : fs) {
                codes.add(f.get());
            }
            assertThat(codes).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdown();
        }

        // OK4: egasining misoli — reja 100 mln, savdo 120 mln, tushum 90 mln, 7,5% / 10% → 7 125 000
        long s1 = sale(b, w, c1, op1.id(), today, "120000000.00", null);
        ledger(b, c1, "-90000000.00", "MT", s1 + 900_000, s1, today);
        mvc.perform(get("/api/kpi/me").cookie(op1.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.planAmount").value("100000000.00"))
                .andExpect(jsonPath("$.sales").value("120000000.00"))
                .andExpect(jsonPath("$.percent").value(120))
                .andExpect(jsonPath("$.tone").value("DONE"))
                .andExpect(jsonPath("$.remaining").value("0.00"))
                .andExpect(jsonPath("$.cash").value("90000000.00"))
                .andExpect(jsonPath("$.paid").value("90000000.00"))
                .andExpect(jsonPath("$.debtCurrent").value("30000000.00"))
                .andExpect(jsonPath("$.kpi").value("7125000.00"))
                // pul tushsa yana: 30 mln → 25 mln × 7,5% + 5 mln × 10% = 2 375 000
                .andExpect(jsonPath("$.kpiPotential").value("2375000.00"))
                .andExpect(jsonPath("$.unpaid[0].saleId").value(s1));

        // Qaytarish KPI berilgandan keyin: op2 — oʻtgan oy sotuvi va puli, bu oy qaytarish → manfiy tuzatish
        String prevPlan = "{\"operatorId\":" + op2.id() + ",\"periodKind\":\"MONTH\",\"dateFrom\":\"" + prevStart + "\",\"dateTo\":\""
                + monthStart.minusDays(1) + "\",\"planAmount\":\"10000000\",\"kpiPct\":\"5\",\"overPct\":\"5\"}";
        send(post("/api/sales-plans"), director.cookie(), prevPlan).andExpect(status().isCreated());
        long s0 = sale(b, w, c2, op2.id(), prevStart, "10000000.00", prevStart.plusDays(10));
        ledger(b, c2, "-10000000.00", "MT", s0 + 900_000, s0, prevStart.plusDays(2));
        ledger(b, c2, "-2000000.00", "QM", s0 + 800_000, s0, today);
        mvc.perform(get("/api/kpi/me").cookie(op2.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tone").value("NO_PLAN"))
                .andExpect(jsonPath("$.kpiCorrection").value("-100000.00"))
                .andExpect(jsonPath("$.kpi").value("-100000.00"));

        // OK6: Direktor — «Operatorlar KPI» va Excel; operator — 403
        mvc.perform(get("/api/kpi/operators").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.operatorId == " + op1.id() + ")].kpi").value(org.hamcrest.Matchers.contains("7125000.00")))
                .andExpect(jsonPath("$.rows[?(@.operatorId == " + op1.id() + ")].zones[0]").value(org.hamcrest.Matchers.contains("Chilonzor " + tag)));
        mvc.perform(get("/api/kpi/operators/export").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        mvc.perform(get("/api/kpi/operators").cookie(op1.cookie())).andExpect(status().isForbidden());

        // Tarix faqat qoʻshiladi
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM sales_zone_operator WHERE zone_id = :z").param("z", z1).update())
                .isInstanceOf(Exception.class);
    }

    private long order(long branch, long warehouse, long customer, long by, String status) {
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', :s, 1000, :e) RETURNING id""")
                .param("n", "BY-V1T-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("w", warehouse)
                .param("c", customer).param("s", status).param("e", by).query(Long.class).single();
    }

    /** V1T-2(a): operator (clients.zoneOnly) — faqat oʻz zonasi mijozlari buyurtmalari va oʻzi yaratganlar; Direktor — hammasi. */
    @Test
    void operatorSeesOnlyZoneAndOwnOrders() throws Exception {
        long b = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        String zoneRole = TestRoles.copy(jdbc, "T_OPERATOR_ZONE", "OPERATOR", "clients.zoneOnly");
        Session director = loginAs("DIRECTOR", b);
        Session op1 = loginAs(zoneRole, b);
        String tag = UUID.randomUUID().toString().substring(0, 6);
        long z1 = zone(b, "Sergeli " + tag);
        long z2 = zone(b, "Olmazor " + tag);
        long c1 = customer(tag, b, z1);
        long c2 = customer(tag, b, z2);
        long c3 = customer(tag, b, null);
        send(post("/api/sales-zones/" + z1 + "/owner"), director.cookie(), "{\"employeeId\":" + op1.id() + ",\"validFrom\":\"" + today() + "\"}")
                .andExpect(status().isOk());
        long inZone = order(b, w, c1, director.id(), "QUEUED");
        long otherZone = order(b, w, c2, director.id(), "QUEUED");
        long own = order(b, w, c3, op1.id(), "DRAFT");

        mvc.perform(get("/api/orders").param("branchId", "" + b).param("size", "100").cookie(op1.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == " + inZone + ")]").exists())
                .andExpect(jsonPath("$.items[?(@.id == " + own + ")]").exists())
                .andExpect(jsonPath("$.items[?(@.id == " + otherZone + ")]").doesNotExist())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/orders").param("branchId", "" + b).param("size", "100").cookie(director.cookie()))
                .andExpect(jsonPath("$.total").value(3));
        mvc.perform(get("/api/orders/" + otherZone).cookie(op1.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders/" + inZone).cookie(op1.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + own).cookie(op1.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + otherZone).cookie(director.cookie())).andExpect(status().isOk());
        // Eksport — roʻyxat bilan bir xil soʻrov (Orders.list), shu doirada
        mvc.perform(get("/api/orders/export").param("branchId", "" + b).cookie(op1.cookie())).andExpect(status().isOk());
    }
}
