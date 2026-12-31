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

    /** Mijoz qarzi (sotuv hujjati) — party_ledger orqali (party_doc_balance trigger bilan); hujjat id. */
    private long debt(long branch, long customer, String amount, LocalDate due, String number) {
        long id = ThreadLocalRandom.current().nextLong(1_000_000, 900_000_000);
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (now() - INTERVAL '60 days', :b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, 'SALE', :id, :n)""")
                .param("b", branch).param("c", customer).param("a", amount).param("d", Date.valueOf(due))
                .param("id", id).param("n", number)
                .update();
        return id;
    }

    /** Mijoz toʻlovi: appliesTo = null — taqsimlanmagan avans; aks holda shu sotuvni yopadi. */
    private void pay(long branch, long customer, String amount, Long appliesTo) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number, applies_doc_type, applies_doc_id)
                VALUES (:b, :c, 'CUSTOMER', -CAST(:a AS NUMERIC), 'MT', :id, :n, :at, :ai)""")
                .param("b", branch).param("c", customer).param("a", amount)
                .param("id", ThreadLocalRandom.current().nextLong(1_000_000, 900_000_000)).param("n", "MT-" + rnd())
                .param("at", appliesTo == null ? null : "SALE").param("ai", appliesTo)
                .update();
    }

    private record Row(long id, String amount, int days, String docNumber, boolean closed) {}

    private java.util.List<Row> rows(long branch, String kind) {
        return jdbc.sql("""
                SELECT id, amount, days, doc_number, closed_at IS NOT NULL AS closed FROM money_alert WHERE branch_id = :b AND kind = :k ORDER BY id""")
                .param("b", branch).param("k", kind)
                .query((rs, i) -> new Row(rs.getLong("id"), rs.getBigDecimal("amount").toPlainString(), rs.getInt("days"), rs.getString("doc_number"),
                        rs.getBoolean("closed")))
                .list();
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
        assertThat(cashRow).containsExactly("400.00", 3, driver, "ep:" + now.toEpochMilli());
        assertThat(old).isPositive();
        var discRow = jdbc.sql("SELECT amount, pct, subject_id FROM money_alert WHERE branch_id = :b AND kind = 'BIG_DISCOUNT'").param("b", b)
                .query((rs, i) -> new Object[] {rs.getBigDecimal("amount").toPlainString(), rs.getBigDecimal("pct").stripTrailingZeros().toPlainString(),
                        rs.getLong("subject_id")}).single();
        assertThat(discRow).containsExactly("300.00", "15", big);

        // Faqat koʻrsatadi: ogohlantirish kalitini oʻzgartirib/oʻchirib boʻlmaydi (trigger); yopilgan holat summasi ham oʻzgarmaydi
        long debtId = alertId(b, "DEBT_OVERDUE");
        assertThatThrownBy(() -> jdbc.sql("UPDATE money_alert SET ref_key = 'x' WHERE id = :id").param("id", debtId).update())
                .hasMessageContaining("money_alert");
        long discId = alertId(b, "BIG_DISCOUNT");
        assertThatThrownBy(() -> jdbc.sql("UPDATE money_alert SET amount = 1 WHERE id = :id").param("id", discId).update())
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

    private void withFeatures(ThrowingRunnable r) throws Exception {
        newFeatures(true);
        try {
            r.run();
        } finally {
            newFeatures(false);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** Taqsimlanmagan avans eng eski qarzlardan FIFO ayiriladi (PartyLedger.creditState bilan bir xil): toʻliq qoplasa — holat yoʻq, qisman — summa kamayadi. */
    @Test
    void advanceOffsetsOverdueDebt() throws Exception {
        withFeatures(() -> {
            long b = branch();
            LocalDate today = LocalDate.now(TASHKENT);
            long covered = customer("Dorixona Avans " + rnd());
            debt(b, covered, "1000.00", today.minusDays(45), "SV-E-" + rnd());
            pay(b, covered, "1000.00", null);
            long partial = customer("Dorixona Qisman " + rnd());
            debt(b, partial, "1000.00", today.minusDays(45), "SV-F-" + rnd());
            debt(b, partial, "500.00", today.minusDays(40), "SV-G-" + rnd());
            pay(b, partial, "1200.00", null);
            alerts.scan(Instant.now());
            var debtRows = jdbc.sql("SELECT subject_id, amount, days FROM money_alert WHERE branch_id = :b AND kind = 'DEBT_OVERDUE'").param("b", b)
                    .query((rs, i) -> new Object[] {rs.getLong("subject_id"), rs.getBigDecimal("amount").toPlainString(), rs.getInt("days")}).list();
            // covered — yoʻq; partial: 1 000 (45 kun) avansdan yopildi, 500 dan 300 qoldi; kun — qolgan eng eski (40)
            assertThat(debtRows).hasSize(1);
            assertThat(debtRows.getFirst()).containsExactly(partial, "300.00", 40);
        });
    }

    /** Holat davri: eng eski hujjat yopilsa ham (langar oʻzgarsa) yangi ogohlantirish yoʻq — summa/kun yangilanadi; toʻliq yopilsa — davr tugaydi. */
    @Test
    void episodeSurvivesAnchorChange() throws Exception {
        withFeatures(() -> {
            long b = branch();
            LocalDate today = LocalDate.now(TASHKENT);
            Instant now = Instant.now();
            long cust = customer("Dorixona Davr " + rnd());
            long first = debt(b, cust, "1000.00", today.minusDays(50), "SV-H-" + rnd());
            long second = debt(b, cust, "400.00", today.minusDays(35), "SV-I-" + rnd());
            alerts.scan(now);
            var r1 = rows(b, "DEBT_OVERDUE");
            assertThat(r1).hasSize(1);
            assertThat(r1.getFirst().amount()).isEqualTo("1400.00");
            assertThat(r1.getFirst().days()).isEqualTo(50);

            pay(b, cust, "1000.00", first);
            alerts.scan(now.plusSeconds(60));
            var r2 = rows(b, "DEBT_OVERDUE");
            assertThat(r2).hasSize(1);
            assertThat(r2.getFirst().id()).isEqualTo(r1.getFirst().id());
            assertThat(r2.getFirst().amount()).isEqualTo("400.00");
            assertThat(r2.getFirst().days()).isEqualTo(35);
            assertThat(r2.getFirst().closed()).isFalse();

            // Qarz oshdi — summa qotib qolmaydi
            long third = debt(b, cust, "600.00", today.minusDays(31), "SV-J-" + rnd());
            alerts.scan(now.plusSeconds(120));
            assertThat(rows(b, "DEBT_OVERDUE")).singleElement().extracting(Row::amount).isEqualTo("1000.00");

            // Hammasi toʻlandi — davr yopiladi; yangi kechikish — yangi davr (toʻlov tarixi: priorCount = 1)
            pay(b, cust, "400.00", second);
            pay(b, cust, "600.00", third);
            alerts.scan(now.plusSeconds(180));
            assertThat(rows(b, "DEBT_OVERDUE")).singleElement().extracting(Row::closed).isEqualTo(true);
            debt(b, cust, "200.00", today.minusDays(33), "SV-K-" + rnd());
            alerts.scan(now.plusSeconds(240));
            var r3 = rows(b, "DEBT_OVERDUE");
            assertThat(r3).hasSize(2);
            assertThat(r3.get(1).closed()).isFalse();
            assertThat(r3.get(1).amount()).isEqualTo("200.00");

            // Naqd: qisman topshirildi — eng eski yozuv oʻzgardi, ogohlantirish qayta chiqmaydi; toʻliq topshirilganda yopiladi
            long driver = employee("DRIVER", b, "Haydovchi davr " + rnd());
            custody(b, "CASH_COLLECTED", "CUSTOMER", cust, "DRIVER", driver, "300.00", now.minus(4, ChronoUnit.DAYS));
            custody(b, "CASH_COLLECTED", "CUSTOMER", cust, "DRIVER", driver, "200.00", now.minus(3, ChronoUnit.DAYS));
            alerts.scan(now);
            var c1 = rows(b, "CASH_UNHANDED");
            assertThat(c1).singleElement().extracting(Row::amount).isEqualTo("500.00");
            custody(b, "CASH_HANDOVER", "DRIVER", driver, "CASHBOX", 1, "300.00", now.minus(1, ChronoUnit.HOURS));
            alerts.scan(now.plusSeconds(60));
            var c2 = rows(b, "CASH_UNHANDED");
            assertThat(c2).hasSize(1);
            assertThat(c2.getFirst().id()).isEqualTo(c1.getFirst().id());
            assertThat(c2.getFirst().amount()).isEqualTo("200.00");
            assertThat(c2.getFirst().days()).isEqualTo(3);
            custody(b, "CASH_HANDOVER", "DRIVER", driver, "CASHBOX", 1, "200.00", now.minus(30, ChronoUnit.MINUTES));
            alerts.scan(now.plusSeconds(120));
            assertThat(rows(b, "CASH_UNHANDED")).singleElement().extracting(Row::closed).isEqualTo(true);
        });
    }

    /** Ikki parallel tekshiruv — takror yozuv yoʻq. */
    @Test
    void parallelScansWriteOnce() throws Exception {
        withFeatures(() -> {
            long b = branch();
            LocalDate today = LocalDate.now(TASHKENT);
            long cust = customer("Dorixona Parallel " + rnd());
            debt(b, cust, "800.00", today.minusDays(40), "SV-L-" + rnd());
            long driver = employee("DRIVER", b, "Haydovchi parallel " + rnd());
            custody(b, "CASH_COLLECTED", "CUSTOMER", cust, "DRIVER", driver, "250.00", Instant.now().minus(2, ChronoUnit.DAYS));
            Instant now = Instant.now();
            try (java.util.concurrent.ExecutorService pool = uz.yuzplus.TestTenants.pool(2)) {
                var start = new java.util.concurrent.CountDownLatch(1);
                var a = pool.submit(() -> {
                    start.await();
                    return alerts.scan(now);
                });
                var c = pool.submit(() -> {
                    start.await();
                    return alerts.scan(now.plusMillis(5));
                });
                start.countDown();
                a.get();
                c.get();
            }
            assertThat(rows(b, "DEBT_OVERDUE")).hasSize(1);
            assertThat(rows(b, "CASH_UNHANDED")).hasSize(1);
        });
    }

    /** «Yangi imkoniyatlar» kaliti oʻchiq kompaniyada tekshiruv hech narsa yozmaydi. */
    @Test
    void scanSkippedWhenFeatureOff() {
        newFeatures(false);
        long b = branch();
        long cust = customer("Dorixona Oʻchiq " + rnd());
        debt(b, cust, "900.00", LocalDate.now(TASHKENT).minusDays(90), "SV-M-" + rnd());
        assertThat(alerts.scan(Instant.now())).isZero();
        assertThat(count(b)).isZero();
    }

    // ===== AI2-2: notoʻgʻri narx (PRICE_OFF) va toʻlov tarixi =====

    private long typeId(String code) {
        return jdbc.sql("SELECT id FROM price_type WHERE code = :c").param("c", code).query(Long.class).single();
    }

    private long product(String name) {
        return jdbc.sql("INSERT INTO product (unit_id, code, name) SELECT id, :c, :n FROM unit ORDER BY id LIMIT 1 RETURNING id")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name)
                .query(Long.class).single();
    }

    /** Amaldagi narx (5 kun oldindan): mahsulot × tur × filial. */
    private void price(long branch, long product, long type, String amount, long by) {
        long pc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by) VALUES (:n, :b, CURRENT_DATE - 5, :e) RETURNING id""")
                .param("n", "NO-" + rnd()).param("b", branch).param("e", by)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO price (product_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                VALUES (:p, :t, :b, CURRENT_DATE - 5, CAST(:a AS NUMERIC), :pc)""")
                .param("p", product).param("t", type).param("b", branch).param("a", amount).param("pc", pc)
                .update();
    }

    private void terms(long customer, long branch, long type) {
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, price_type_id) VALUES (:c, :b, :t)")
                .param("c", customer).param("b", branch).param("t", type)
                .update();
    }

    /** Yuborilgan buyurtma, bitta qator (narx turi va roʻyxat narxi bilan, chegirmasiz); qator id. */
    private long pricedLine(long branch, long customer, long by, long product, long type, String listPrice) {
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch).param("n", "Narx " + rnd())
                .query(Long.class).single();
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', 'DRAFT', 0, :e) RETURNING id""")
                .param("n", "BY-NRX-" + rnd()).param("b", branch).param("w", w).param("c", customer).param("e", by)
                .query(Long.class).single();
        long line = jdbc.sql("""
                INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price, discount_pct, list_price, price_type_id)
                VALUES (:o, 1, :p, 2, CAST(:lp AS NUMERIC), 0, CAST(:lp AS NUMERIC), :t) RETURNING id""")
                .param("o", o).param("p", product).param("lp", listPrice).param("t", type)
                .query(Long.class).single();
        jdbc.sql("UPDATE sales_order SET status = 'QUEUED', submitted_at = now() WHERE id = :o").param("o", o).update();
        return line;
    }

    private record PriceRow(String reason, String amount, String pct) {}

    private PriceRow priceRow(long branch, long line) {
        return jdbc.sql("SELECT reason, amount, pct FROM money_alert WHERE branch_id = :b AND kind = 'PRICE_OFF' AND ref_key = :k")
                .param("b", branch).param("k", "line:" + line)
                .query((rs, i) -> new PriceRow(rs.getString("reason"), rs.getBigDecimal("amount") == null ? null : rs.getBigDecimal("amount").toPlainString(),
                        rs.getBigDecimal("pct") == null ? null : rs.getBigDecimal("pct").stripTrailingZeros().toPlainString()))
                .optional().orElse(null);
    }

    /**
     * Notoʻgʻri narx: (1) narx turi mijozga biriktirilganidan boshqa; (2) narx amaldagidan 5 % dan KOʻP farq qiladi (aynan 5 % — yoʻq);
     * mijoz turida narx boʻlmasa bazaviy tur — toʻgʻri; bir qator — bir marta; filial devori; ruxsatsiz — 403; chegirma/narx holati yopilmaydi.
     */
    @Test
    void priceOffRule() throws Exception {
        withFeatures(() -> {
            long b = branch();
            long other = branch();
            long who = employee("OPERATOR", b, "Operator narx");
            long base = typeId("BASE");
            long sale = typeId("SALE");
            long cust = customer("Dorixona Narx " + rnd());
            terms(cust, b, sale);
            long p = product("Ibuprofen " + rnd());
            price(b, p, base, "1000.00", who);
            price(b, p, sale, "900.00", who);
            // Mijoz turida narxi yoʻq mahsulot — tizim bazaviy narxni oladi (toʻgʻri, holat emas)
            long onlyBase = product("Analgin " + rnd());
            price(b, onlyBase, base, "500.00", who);

            long ok = pricedLine(b, cust, who, p, sale, "900.00");
            long wrongType = pricedLine(b, cust, who, p, base, "1000.00");
            long atLimit = pricedLine(b, cust, who, p, sale, "945.00");
            long over = pricedLine(b, cust, who, p, sale, "946.00");
            long both = pricedLine(b, cust, who, p, base, "800.00");
            long fallback = pricedLine(b, cust, who, onlyBase, base, "500.00");
            // Mijozga tur biriktirilmagan — bazaviy kutiladi: boshqa tur — holat
            long plain = customer("Dorixona Oddiy " + rnd());
            long plainLine = pricedLine(b, plain, who, p, sale, "900.00");

            // Boshqa filial: oʻz holati
            long whoOther = employee("OPERATOR", other, "Operator boshqa");
            long otherCust = customer("Dorixona Sergeli " + rnd());
            terms(otherCust, other, sale);
            long po = product("Sitramon " + rnd());
            price(other, po, base, "300.00", whoOther);
            price(other, po, sale, "280.00", whoOther);
            long otherLine = pricedLine(other, otherCust, whoOther, po, base, "300.00");

            Instant now = Instant.now();
            alerts.scan(now);
            alerts.scan(now.plusSeconds(60));

            assertThat(priceRow(b, ok)).isNull();
            assertThat(priceRow(b, atLimit)).isNull();
            assertThat(priceRow(b, fallback)).isNull();
            // Tur boshqa: summa — kutilgan tur narxidan farq × miqdor (2 × 100)
            assertThat(priceRow(b, wrongType)).isEqualTo(new PriceRow("TYPE", "200.00", null));
            // 946 / 900: 5,11 % > 5 %; summa 2 × 46
            assertThat(priceRow(b, over)).isEqualTo(new PriceRow("PRICE", "92.00", "5.11"));
            // Bazaviy tur (1000) dan 20 % past va tur ham boshqa
            assertThat(priceRow(b, both)).isEqualTo(new PriceRow("TYPE_PRICE", "200.00", "20"));
            assertThat(priceRow(b, plainLine)).isEqualTo(new PriceRow("TYPE", "200.00", null));
            assertThat(priceRow(other, otherLine)).isEqualTo(new PriceRow("TYPE", "40.00", null));
            // Bir qator — bir marta (qayta tekshiruvda ham)
            assertThat(jdbc.sql("SELECT count(*) FROM money_alert WHERE branch_id = :b AND kind = 'PRICE_OFF'").param("b", b)
                    .query(Integer.class).single()).isEqualTo(4);

            // Chegirma va narx holatlari yopilmaydi (V203 qoʻriqchisi)
            long priceId = jdbc.sql("SELECT id FROM money_alert WHERE ref_key = :k").param("k", "line:" + over).query(Long.class).single();
            assertThatThrownBy(() -> jdbc.sql("UPDATE money_alert SET closed_at = now() WHERE id = :id").param("id", priceId).update())
                    .hasMessageContaining("money_alert");
            assertThatThrownBy(() -> jdbc.sql("UPDATE money_alert SET reason = 'TYPE' WHERE id = :id").param("id", priceId).update())
                    .hasMessageContaining("money_alert");

            Session director = loginAs("DIRECTOR", b);
            mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("kind", "PRICE_OFF").cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(4))
                    .andExpect(jsonPath("$.newByKind.PRICE_OFF").value(4))
                    .andExpect(jsonPath("$.items[?(@.reason == 'PRICE')].pct").value(Matchers.contains("5.11")))
                    .andExpect(jsonPath("$.items[?(@.reason == 'PRICE')].productName").value(Matchers.contains(Matchers.startsWith("Ibuprofen"))))
                    .andExpect(jsonPath("$.items[?(@.reason == 'PRICE')].subjectName").value(Matchers.contains(Matchers.startsWith("Dorixona Narx"))));

            // Filial devori: oʻz filiali xodimi boshqa filialning narx holatini koʻrmaydi
            Session branchOnly = loginAs(TestRoles.copy(jdbc, "T_OPERATOR_ALERTS2", "OPERATOR", "alerts.money"), b);
            mvc.perform(get("/api/money-alerts").param("kind", "PRICE_OFF").param("status", "ALL").cookie(branchOnly.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(4))
                    .andExpect(jsonPath("$.items[?(@.branchId == " + other + ")]").isEmpty());
            mvc.perform(get("/api/money-alerts").param("branchId", "" + other).param("kind", "PRICE_OFF").cookie(branchOnly.cookie()))
                    .andExpect(status().isNotFound());

            // Ruxsatsiz — 403
            Session manager = loginAs("BRANCH_MANAGER", b);
            mvc.perform(get("/api/money-alerts").param("kind", "PRICE_OFF").cookie(manager.cookie())).andExpect(status().isForbidden());
        });
    }

    /** Orqa sanali MT: «kech yopilgan» — haqiqiy oʻtkazilgan kun boʻyicha (toʻlov sanasi muddatdan oldin, oʻtkazish — muddatdan keyin). */
    @Test
    void backdatedPaymentLateClosedCountsActualPosting() throws Exception {
        withFeatures(() -> {
            long b = branch();
            LocalDate today = LocalDate.now(TASHKENT);
            long cust = customer("Dorixona Orqa " + rnd());
            debt(b, cust, "1000.00", today.minusDays(45), "SV-OS1-" + rnd());
            long late = debt(b, cust, "300.00", today.minusDays(20), "SV-OS2-" + rnd());
            Session cashier = loginAs("CASHIER", b);
            String accounts = mvc.perform(get("/api/money-accounts").param("branchId", "" + b).cookie(cashier.cookie()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            long k = ((Number) com.jayway.jsonpath.JsonPath.read(accounts, "$[0].id")).longValue();
            String created = mvc.perform(post("/api/payments/customer").with(csrf()).cookie(cashier.cookie()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"branchId\":" + b + ",\"customerId\":" + cust + ",\"accountId\":" + k + ",\"paymentDate\":\""
                                    + today.minusDays(30) + "\",\"amount\":\"300\"}"))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
            long mt = ((Number) com.jayway.jsonpath.JsonPath.read(created, "$.id")).longValue();
            mvc.perform(post("/api/payments/customer/" + mt + "/post").with(csrf()).cookie(cashier.cookie()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"allocations\":[{\"docType\":\"SALE\",\"docId\":" + late + ",\"amount\":\"300\"}]}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("POSTED"));
            alerts.scan(Instant.now());

            Session director = loginAs("DIRECTOR", b);
            mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("kind", "DEBT_OVERDUE").cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].closedTotal").value(1))
                    .andExpect(jsonPath("$.items[0].lateClosed").value(1));
        });
    }

    /** Toʻlov tarixi: oxirgi 180 kunda yopilgan hujjatlardan kechikib yopilganlari; 180 kundan eski va ochiqlari hisobga kirmaydi. */
    @Test
    void paymentHistoryShare() throws Exception {
        withFeatures(() -> {
            long b = branch();
            LocalDate today = LocalDate.now(TASHKENT);
            long cust = customer("Dorixona Tarix " + rnd());
            debt(b, cust, "1000.00", today.minusDays(45), "SV-H1-" + rnd());
            // Kech yopilgan (muddat 50 kun oldin, toʻlov bugun)
            long late = debt(b, cust, "300.00", today.minusDays(50), "SV-H2-" + rnd());
            pay(b, cust, "300.00", late);
            // Oʻz vaqtida yopilgan (muddat 10 kundan keyin)
            long onTime = debt(b, cust, "200.00", today.plusDays(10), "SV-H3-" + rnd());
            pay(b, cust, "200.00", onTime);
            // 180 kundan oldin yopilgan — hisobga kirmaydi
            long old = debt(b, cust, "100.00", today.minusDays(300), "SV-H4-" + rnd());
            jdbc.sql("""
                    INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number, applies_doc_type, applies_doc_id)
                    VALUES (now() - INTERVAL '200 days', :b, :c, 'CUSTOMER', -100, 'MT', :id, :n, 'SALE', :ai)""")
                    .param("b", b).param("c", cust).param("id", ThreadLocalRandom.current().nextLong(1_000_000, 900_000_000))
                    .param("n", "MT-" + rnd()).param("ai", old)
                    .update();
            alerts.scan(Instant.now());

            Session director = loginAs("DIRECTOR", b);
            mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("kind", "DEBT_OVERDUE").cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].closedTotal").value(2))
                    .andExpect(jsonPath("$.items[0].lateClosed").value(1))
                    .andExpect(jsonPath("$.items[0].reason").value(Matchers.nullValue()));
        });
    }

    /** Partiya (1 kun oldindan amaldagi narx) — omborda qoldiq bilan yoki qoldiqsiz; partiya id. */
    private long batch(long branch, long product, long warehouse, int stock, long by, long type, String amount) {
        long bt = jdbc.sql("""
                INSERT INTO batch (product_id, number, expiry_date, cost, source_type) VALUES (:p, :n, CURRENT_DATE + 300, 100, 'RECEIPT') RETURNING id""")
                .param("p", product).param("n", "PT-" + rnd())
                .query(Long.class).single();
        long pc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by) VALUES (:n, :b, CURRENT_DATE - 5, :e) RETURNING id""")
                .param("n", "NO-" + rnd()).param("b", branch).param("e", by)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO batch_price (batch_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                VALUES (:bt, :t, :b, CURRENT_DATE - 5, CAST(:a AS NUMERIC), :pc)""")
                .param("bt", bt).param("t", type).param("b", branch).param("a", amount).param("pc", pc)
                .update();
        if (stock > 0) {
            long z = zone(warehouse);
            jdbc.sql("""
                    INSERT INTO stock_balance (zone_id, batch_id, product_id, warehouse_id, branch_id, qty) VALUES (:z, :bt, :p, :w, :b, :q)""")
                    .param("z", z).param("bt", bt).param("p", product).param("w", warehouse).param("b", branch).param("q", stock)
                    .update();
        }
        return bt;
    }

    private long zone(long warehouse) {
        return jdbc.sql("SELECT id FROM zone WHERE warehouse_id = :w AND type = 'MAIN' ORDER BY id LIMIT 1").param("w", warehouse)
                .query(Long.class).optional()
                .orElseGet(() -> jdbc.sql("INSERT INTO zone (warehouse_id, type, name, sellable) VALUES (:w, 'MAIN', 'Asosiy', true) RETURNING id")
                        .param("w", warehouse).query(Long.class).single());
    }

    private long warehouse(long branch) {
        return jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch).param("n", "Partiya " + rnd())
                .query(Long.class).single();
    }

    /** Yuborilgan buyurtma qatori shu omborda; {@code reserved} — qatorga zahiralangan partiya (null — zahirasiz). */
    private long pricedLineAt(long branch, long warehouse, long customer, long by, long product, long type, String listPrice, Long reserved) {
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', 'DRAFT', 0, :e) RETURNING id""")
                .param("n", "BY-PRT-" + rnd()).param("b", branch).param("w", warehouse).param("c", customer).param("e", by)
                .query(Long.class).single();
        long line = jdbc.sql("""
                INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price, discount_pct, list_price, price_type_id)
                VALUES (:o, 1, :p, 2, CAST(:lp AS NUMERIC), 0, CAST(:lp AS NUMERIC), :t) RETURNING id""")
                .param("o", o).param("p", product).param("lp", listPrice).param("t", type)
                .query(Long.class).single();
        if (reserved != null) {
            jdbc.sql("""
                    INSERT INTO stock_reservation (doc_type, doc_id, doc_line_id, doc_number, zone_id, batch_id, product_id, warehouse_id, qty)
                    SELECT 'BY', :o, :l, number, :z, :bt, :p, :w, 2 FROM sales_order WHERE id = :o""")
                    .param("o", o).param("l", line).param("z", zone(warehouse)).param("bt", reserved).param("p", product).param("w", warehouse)
                    .update();
        }
        jdbc.sql("UPDATE sales_order SET status = 'QUEUED', submitted_at = now() WHERE id = :o").param("o", o).update();
        return line;
    }

    /**
     * Partiya narxi (PriceBook: partiyaning mijoz turidagi narxi → bazaviy narxi → mahsulot narxi): mahsulotda mijoz turida narx bor,
     * partiyada faqat bazaviy — qator BASE bilan qonuniy (holat yoʻq); uchinchi tur — holat. Oraliqqa faqat qatorning (zahira) yoki
     * qoldigʻi bor partiyalari kiradi: eski, qoldiqsiz partiyaning narxi oraliqni kengaytirmaydi.
     */
    @Test
    void priceOffBatchPrices() throws Exception {
        withFeatures(() -> {
            long b = branch();
            long who = employee("OPERATOR", b, "Operator partiya");
            long base = typeId("BASE");
            long sale = typeId("SALE");
            long promo = typeId("PROMO");
            long cust = customer("Dorixona Partiya " + rnd());
            terms(cust, b, sale);
            long w = warehouse(b);
            long p = product("Omeprazol " + rnd());
            price(b, p, base, "1000.00", who);
            price(b, p, sale, "900.00", who);
            long reservedBatch = batch(b, p, w, 10, who, base, "1100.00");
            // Eski partiya: qoldiqsiz, juda yuqori narx — oraliqqa kirmasligi kerak
            batch(b, p, w, 0, who, sale, "2000.00");

            long baseByBatch = pricedLineAt(b, w, cust, who, p, base, "1100.00", reservedBatch);
            long thirdType = pricedLineAt(b, w, cust, who, p, promo, "1100.00", reservedBatch);
            long tooHigh = pricedLineAt(b, w, cust, who, p, sale, "1500.00", reservedBatch);
            // Zahirasiz (tasdiqda) — omborda qoldigʻi bor partiya hisobga olinadi
            long stocked = pricedLineAt(b, w, cust, who, p, base, "1100.00", null);
            alerts.scan(Instant.now());

            assertThat(priceRow(b, baseByBatch)).isNull();
            assertThat(priceRow(b, stocked)).isNull();
            assertThat(priceRow(b, thirdType)).isNotNull().extracting(PriceRow::reason).isEqualTo("TYPE");
            // Oraliq [900; 1100] (mahsulot SALE + zahiradagi partiya BASE); 2000 lik eski partiya kirmaydi: 1500 / 1100 = 36,36 %
            assertThat(priceRow(b, tooHigh)).isEqualTo(new PriceRow("PRICE", "800.00", "36.36"));
        });
    }

    /** Yuborilgandan keyin (oʻsha kuni) kiritilgan narx soxta holat bermaydi: tekshiruv yuborish paytidagi narx bilan. */
    @Test
    void priceOffIgnoresLaterPrice() throws Exception {
        withFeatures(() -> {
            long b = branch();
            long who = employee("OPERATOR", b, "Operator kech");
            long base = typeId("BASE");
            long sale = typeId("SALE");
            long cust = customer("Dorixona Kech " + rnd());
            long p = product("Loratadin " + rnd());
            price(b, p, base, "1000.00", who);
            long line = pricedLine(b, cust, who, p, base, "1000.00");
            // Yuborilgandan keyin: bugungi sana bilan yangi bazaviy narx va mijozga yangi tur
            long pc = jdbc.sql("""
                    INSERT INTO price_change (number, branch_id, effective_from, created_by) VALUES (:n, :b, CURRENT_DATE, :e) RETURNING id""")
                    .param("n", "NO-" + rnd()).param("b", b).param("e", who)
                    .query(Long.class).single();
            jdbc.sql("""
                    INSERT INTO price (product_id, price_type_id, branch_id, effective_from, amount, price_change_id, created_at)
                    VALUES (:p, :t, :b, CURRENT_DATE, 2000, :pc, now() + INTERVAL '1 second'), (:p, :s, :b, CURRENT_DATE, 1800, :pc, now() + INTERVAL '1 second')""")
                    .param("p", p).param("t", base).param("s", sale).param("b", b).param("pc", pc)
                    .update();
            alerts.scan(Instant.now());
            assertThat(priceRow(b, line)).isNull();
        });
    }

    /** Toʻlov tarixi: aynan muddat kuni yopilgan hujjat — kech emas; nishon soʻrovi (countOnly) — faqat sonlar. */
    @Test
    void paymentOnDueDayNotLate() throws Exception {
        withFeatures(() -> {
            long b = branch();
            LocalDate today = LocalDate.now(TASHKENT);
            long cust = customer("Dorixona Muddat " + rnd());
            debt(b, cust, "1000.00", today.minusDays(45), "SV-D1-" + rnd());
            long onDue = debt(b, cust, "300.00", today, "SV-D2-" + rnd());
            pay(b, cust, "300.00", onDue);
            alerts.scan(Instant.now());

            Session director = loginAs("DIRECTOR", b);
            mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("kind", "DEBT_OVERDUE").cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].closedTotal").value(1))
                    .andExpect(jsonPath("$.items[0].lateClosed").value(0));
            mvc.perform(get("/api/money-alerts").param("branchId", "" + b).param("countOnly", "true").cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(0))
                    .andExpect(jsonPath("$.newTotal").value(1))
                    .andExpect(jsonPath("$.newByKind.DEBT_OVERDUE").value(1));
        });
    }
}
