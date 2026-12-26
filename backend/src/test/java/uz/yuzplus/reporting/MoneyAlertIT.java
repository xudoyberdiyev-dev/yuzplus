package uz.yuzplus.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
import uz.yuzplus.TestRoles;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.reporting.moneyalert.MoneyAlerts;

/** AI2-1 Qarz va pul nazorati: 3 qoida, «bir holat — bir marta», filial devori, faqat alerts.money, kalit oʻchiq — 403. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class MoneyAlertIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    MoneyAlerts alerts;

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Pul nazorati ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private long employee(String role, long branchId, String name) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, :name, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", "pn" + rnd())
                .param("name", name)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
    }

    private Session loginAs(String role, long branchId) throws Exception {
        long id = employee(role, branchId, "Sinov " + role);
        String login = jdbc.sql("SELECT login FROM employee WHERE id = :id").param("id", id).query(String.class).single();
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

    private long customer(String name) {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", name)
                .query(Long.class)
                .single();
    }

    /** Mijoz qarzi (sotuv hujjati) — party_ledger orqali (party_doc_balance trigger bilan). */
    private void debt(long branch, long customer, String amount, LocalDate due, String number) {
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (now() - INTERVAL '60 days', :b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, 'SALE', :id, :n)""")
                .param("b", branch).param("c", customer).param("a", amount).param("d", Date.valueOf(due))
                .param("id", ThreadLocalRandom.current().nextLong(1_000_000, 900_000_000)).param("n", number)
                .update();
    }

    private long custody(long branch, String event, String fromType, long fromId, String toType, long toId, String amount, Instant at) {
        return jdbc.sql("""
                INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount, created_at)
                VALUES (:b, :ev, :ft, :fi, :tt, :ti, CAST(:a AS NUMERIC), :at) RETURNING id""")
                .param("b", branch).param("ev", event).param("ft", fromType).param("fi", fromId).param("tt", toType).param("ti", toId)
                .param("a", amount).param("at", Timestamp.from(at))
                .query(Long.class).single();
    }

    private long order(long branch, long customer, long by, String discountPct, String listPrice, String price) {
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch).param("n", "Asosiy " + rnd())
                .query(Long.class).single();
        long p = jdbc.sql("INSERT INTO product (unit_id, code, name) SELECT id, :c, :n FROM unit ORDER BY id LIMIT 1 RETURNING id")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", "Paracetamol " + rnd())
                .query(Long.class).single();
        String number = "BY-TST-" + rnd();
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', 'DRAFT', 0, :e) RETURNING id""")
                .param("n", number).param("b", branch).param("w", w).param("c", customer).param("e", by)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price, discount_pct, list_price)
                VALUES (:o, 1, :p, 2, CAST(:pr AS NUMERIC), CAST(:d AS NUMERIC), CAST(:lp AS NUMERIC))""")
                .param("o", o).param("p", p).param("pr", price).param("d", discountPct).param("lp", listPrice)
                .update();
        jdbc.sql("UPDATE sales_order SET status = 'QUEUED', submitted_at = now() WHERE id = :o").param("o", o).update();
        return o;
    }

    private void newFeatures(boolean on) {
        jdbc.sql("UPDATE company_feature SET enabled = :on WHERE key = 'new_features'").param("on", on).update();
    }

    private int count(long branch) {
        return jdbc.sql("SELECT count(*) FROM money_alert WHERE branch_id = :b").param("b", branch).query(Integer.class).single();
    }

    private long alertId(long branch, String kind) {
        return jdbc.sql("SELECT id FROM money_alert WHERE branch_id = :b AND kind = :k").param("b", branch).param("k", kind)
                .query(Long.class).single();
    }

    @Test
    void rulesOnceBranchWallAndAccess() throws Exception {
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
        LocalDate today = LocalDate.now(TASHKENT);
        Instant now = Instant.now();
        long who = employee("OPERATOR", b, "Operator");

        // 1) Toʻlamaslik xavfi: 45 kun oʻtgan 1 000 — holat; 2 kun oʻtgan 700 — hali chegara (30) ichida, summaga kirmaydi
        long cust = customer("Dorixona Shifo " + rnd());
        debt(b, cust, "1000.00", today.minusDays(45), "SV-A-" + rnd());
        debt(b, cust, "700.00", today.minusDays(2), "SV-B-" + rnd());
        // Muddati 10 kun oʻtgan — chegaradan kichik, holat emas
        long fresh = customer("Dorixona Yangi " + rnd());
        debt(b, fresh, "900.00", today.minusDays(10), "SV-C-" + rnd());

        // 2) Topshirilmagan naqd (FIFO): 300 (3 kun oldin) + 200 (2 soat oldin) − 100 topshirildi = 400; eng eski topshirilmagani — 300 yozuvi
        long driver = employee("DRIVER", b, "Haydovchi " + rnd());
        long old = custody(b, "CASH_COLLECTED", "CUSTOMER", cust, "DRIVER", driver, "300.00", now.minus(3, ChronoUnit.DAYS));
        custody(b, "CASH_HANDOVER", "DRIVER", driver, "CASHBOX", 1, "100.00", now.minus(1, ChronoUnit.DAYS));
        custody(b, "CASH_COLLECTED", "CUSTOMER", cust, "DRIVER", driver, "200.00", now.minus(2, ChronoUnit.HOURS));
        // Hammasini topshirgan haydovchi — holat yoʻq
        long clean = employee("DRIVER", b, "Haydovchi toza " + rnd());
        custody(b, "CASH_COLLECTED", "CUSTOMER", cust, "DRIVER", clean, "500.00", now.minus(5, ChronoUnit.DAYS));
        custody(b, "CASH_HANDOVER", "DRIVER", clean, "CASHBOX", 1, "500.00", now.minus(4, ChronoUnit.DAYS));

        // 3) Katta chegirma: 15 % (≥ 10) — holat; 5 % — yoʻq
        long big = order(b, cust, who, "15.00", "1000.00", "850.00");
        order(b, cust, who, "5.00", "1000.00", "950.00");

        // Boshqa filial: oʻz holati (devor tekshiruvi uchun)
        long otherCust = customer("Dorixona Chilonzor " + rnd());
        debt(other, otherCust, "5000.00", today.minusDays(60), "SV-D-" + rnd());

        alerts.scan(now);
        assertThat(count(b)).isEqualTo(3);
        assertThat(count(other)).isEqualTo(1);
        // Bir holat — bir marta: qayta tekshiruv yangi yozuv qoʻshmaydi
        alerts.scan(now.plusSeconds(60));
        alerts.scan(now.plusSeconds(120));
        assertThat(count(b)).isEqualTo(3);
        assertThat(count(other)).isEqualTo(1);

        var debtRow = jdbc.sql("SELECT amount, days, subject_id FROM money_alert WHERE branch_id = :b AND kind = 'DEBT_OVERDUE'").param("b", b)
                .query((rs, i) -> new Object[] {rs.getBigDecimal("amount").toPlainString(), rs.getInt("days"), rs.getLong("subject_id")}).single();
        assertThat(debtRow).containsExactly("1000.00", 45, cust);
        var cashRow = jdbc.sql("SELECT amount, days, subject_id, ref_key FROM money_alert WHERE branch_id = :b AND kind = 'CASH_UNHANDED'")
                .param("b", b)
                .query((rs, i) -> new Object[] {rs.getBigDecimal("amount").toPlainString(), rs.getInt("days"), rs.getLong("subject_id"),
                        rs.getString("ref_key")}).single();
        assertThat(cashRow).containsExactly("400.00", 3, driver, String.valueOf(old));
        var discRow = jdbc.sql("SELECT amount, pct, subject_id FROM money_alert WHERE branch_id = :b AND kind = 'BIG_DISCOUNT'").param("b", b)
                .query((rs, i) -> new Object[] {rs.getBigDecimal("amount").toPlainString(), rs.getBigDecimal("pct").stripTrailingZeros().toPlainString(),
                        rs.getLong("subject_id")}).single();
        assertThat(discRow).containsExactly("300.00", "15", big);

        // Faqat koʻrsatadi: ogohlantirishni oʻzgartirib/oʻchirib boʻlmaydi (trigger)
        long debtId = alertId(b, "DEBT_OVERDUE");
        assertThatThrownBy(() -> jdbc.sql("UPDATE money_alert SET amount = 1 WHERE id = :id").param("id", debtId).update())
                .hasMessageContaining("money_alert");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM money_alert WHERE id = :id").param("id", debtId).update())
                .hasMessageContaining("money_alert");

        // Direktor: tanlangan filial
        Session director = loginAs("DIRECTOR", b);
        mvc.perform(get("/api/money-alerts").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.newTotal").value(3))
                .andExpect(jsonPath("$.newByKind.DEBT_OVERDUE").value(1))
                .andExpect(jsonPath("$.newByKind.PRICE_OFF").value(0))
                .andExpect(jsonPath("$.items[?(@.kind == 'CASH_UNHANDED')].subjectName").value(Matchers.contains(Matchers.startsWith("Haydovchi"))))
                .andExpect(jsonPath("$.items[?(@.kind == 'DEBT_OVERDUE')].amount").value(Matchers.contains("1000.00")));
        mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("kind", "BIG_DISCOUNT").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].pct").value("15"));
        mvc.perform(get("/api/money-alerts").param("status", "X").cookie(director.cookie())).andExpect(status().isBadRequest());

        // «Koʻrildi»: bir marta; yangi roʻyxatdan chiqadi, «ALL» da qoladi; qayta bosish vaqtni oʻzgartirmaydi
        mvc.perform(post("/api/money-alerts/" + debtId + "/seen").with(csrf()).cookie(director.cookie())).andExpect(status().isNoContent());
        Timestamp seen = jdbc.sql("SELECT seen_at FROM money_alert WHERE id = :id").param("id", debtId).query(Timestamp.class).single();
        mvc.perform(post("/api/money-alerts/" + debtId + "/seen").with(csrf()).cookie(director.cookie())).andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT seen_at FROM money_alert WHERE id = :id").param("id", debtId).query(Timestamp.class).single()).isEqualTo(seen);
        mvc.perform(get("/api/money-alerts").param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.newTotal").value(2));
        mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("status", "ALL").cookie(director.cookie()))
                .andExpect(jsonPath("$.items.length()").value(3));

        // Filial devori: alerts.money berilgan filial xodimi faqat oʻz filialini koʻradi; boshqa filial — 404
        Session branchOnly = loginAs(TestRoles.copy(jdbc, "T_OPERATOR_ALERTS", "OPERATOR", "alerts.money"), b);
        mvc.perform(get("/api/money-alerts").param("status", "ALL").cookie(branchOnly.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[?(@.branchId == " + other + ")]").isEmpty());
        mvc.perform(get("/api/money-alerts").param("branchId", "" + other).cookie(branchOnly.cookie())).andExpect(status().isNotFound());
        long otherId = alertId(other, "DEBT_OVERDUE");
        mvc.perform(post("/api/money-alerts/" + otherId + "/seen").with(csrf()).cookie(branchOnly.cookie())).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT seen_at IS NULL FROM money_alert WHERE id = :id").param("id", otherId).query(Boolean.class).single()).isTrue();

        // Ruxsatsiz (Filial rahbari, kassir) — 403
        Session manager = loginAs("BRANCH_MANAGER", b);
        mvc.perform(get("/api/money-alerts").cookie(manager.cookie())).andExpect(status().isForbidden());
        Session cashier = loginAs("CASHIER", b);
        mvc.perform(post("/api/money-alerts/" + otherId + "/seen").with(csrf()).cookie(cashier.cookie())).andExpect(status().isForbidden());

        // «Yangi imkoniyatlar» kaliti oʻchiq — 403 feature.off
        newFeatures(false);
        mvc.perform(get("/api/money-alerts").cookie(director.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("feature.off"));
    }
}
