package uz.yuzplus.sales;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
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
import org.assertj.core.api.Assertions;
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
import uz.yuzplus.TestcontainersConfig;

/**
 * TK-1 «Odatda oladi, lekin bu hafta olmadi»: odatiy oraliqdan oʻtganlar (bekor qilingan buyurtma, bloklangan mijoz, 3 kundan kam —
 * kirmaydi), saralash (oylik savdo), filial doirasi, operator zonasi, «Qoʻngʻiroq qildim» belgisi, ruxsat va kalit.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class LapsedCustomersIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/lapsed-customers";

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
                SELECT id, :c, 'Qoʻngʻiroq sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long warehouse(long branch) {
        return jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", branch).query(Long.class)
                .single();
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "lc" + UUID.randomUUID().toString().substring(0, 8);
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

    private long customer(long branch, Long zone, boolean blocked) {
        long id = jdbc.sql("""
                INSERT INTO counterparty (tin, name, is_customer, phone, blocked, blocked_reason)
                VALUES (:t, :n, true, '+998901234567', :bl, CASE WHEN :bl THEN 'qarz' END) RETURNING id""")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Dorixona " + UUID.randomUUID().toString().substring(0, 6))
                .param("bl", blocked)
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", id).param("b", branch).param("z", zone).update();
        return id;
    }

    /** {@code n} ta buyurtma har {@code every} kunda, oxirgisi {@code lastAgo} kun oldin. */
    private void orders(long branch, long warehouse, long customer, long by, int every, int n, int lastAgo, String total, String status) {
        for (int i = 0; i < n; i++) {
            jdbc.sql("""
                    INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status,
                                             total, created_by, cancel_reason)
                    VALUES (:n, :b, :w, :c, :d, 'DELIVERY', 'TRANSFER', :s, CAST(:a AS NUMERIC), :e,
                            CASE WHEN :s = 'CANCELLED' THEN 'sinov' END)""")
                    .param("n", "BY-TST-" + UUID.randomUUID().toString().substring(0, 8)).param("b", branch).param("w", warehouse)
                    .param("c", customer).param("d", java.sql.Date.valueOf(today().minusDays(lastAgo + (long) i * every)))
                    .param("s", status).param("a", total).param("e", by)
                    .update();
        }
    }

    private ResultActions call(Session s, long customer, String body) throws Exception {
        return mvc.perform(post(URL + "/" + customer + "/calls").with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void lapsedCustomersCallList() throws Exception {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            scenario();
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void scenario() throws Exception {
        long b = branch();
        long w = warehouse(b);
        long other = branch();
        long w2 = warehouse(other);
        Session manager = loginAs("BRANCH_MANAGER", b);
        long by = manager.id();
        long zone = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, 'Chilonzor') RETURNING id").param("b", b)
                .query(Long.class).single();

        long big = customer(b, zone, false);          // har 7 kunda 1 mln, 12 kun oldin — kechikkan, oylik savdo katta
        orders(b, w, big, by, 7, 6, 12, "1000000.00", "DELIVERED");
        long small = customer(b, null, false);        // har 5 kunda 200 ming, 9 kun oldin — kechikkan
        orders(b, w, small, by, 5, 5, 9, "200000.00", "DELIVERED");
        long fresh = customer(b, zone, false);        // har 7 kunda, 3 kun oldin — vaqti kelmagan
        orders(b, w, fresh, by, 7, 6, 3, "500000.00", "DELIVERED");
        long two = customer(b, zone, false);          // faqat 2 kun — odat yoʻq
        orders(b, w, two, by, 7, 2, 30, "500000.00", "DELIVERED");
        long blocked = customer(b, zone, true);       // bloklangan — roʻyxatda emas
        orders(b, w, blocked, by, 7, 6, 12, "500000.00", "DELIVERED");
        long cancelled = customer(b, zone, false);    // bekor qilingan buyurtmalar hisobga olinmaydi
        orders(b, w, cancelled, by, 7, 6, 12, "500000.00", "CANCELLED");
        long foreign = customer(other, null, false);  // boshqa filial
        orders(other, w2, foreign, by, 7, 6, 12, "500000.00", "DELIVERED");

        mvc.perform(get(URL).cookie(manager.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(b))
                .andExpect(jsonPath("$.rows[*].customerId", contains((int) big, (int) small)))
                .andExpect(jsonPath("$.due").value(2))
                .andExpect(jsonPath("$.calledToday").value(0))
                .andExpect(jsonPath("$.rows[0].intervalDays").value(7))
                .andExpect(jsonPath("$.rows[0].daysSince").value(12))
                .andExpect(jsonPath("$.rows[0].overdueDays").value(5))
                .andExpect(jsonPath("$.rows[0].orders").value(6))
                .andExpect(jsonPath("$.rows[0].avgOrder").value("1000000.00"))
                .andExpect(jsonPath("$.rows[0].zone").value("Chilonzor"))
                .andExpect(jsonPath("$.rows[0].phone").value("+998901234567"))
                .andExpect(jsonPath("$.rows[0].due").value(true))
                .andExpect(jsonPath("$.rows[1].intervalDays").value(5))
                .andExpect(jsonPath("$.rows[1].zone").doesNotExist());

        // boshqa filialni soʻrash — taqiq; direktor — hamma filial
        mvc.perform(get(URL + "?branchId=" + other).cookie(manager.cookie())).andExpect(status().isForbidden());
        Session director = loginAs("DIRECTOR", b);
        mvc.perform(get(URL + "?branchId=" + other).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].customerId", contains((int) foreign)));

        // Operator (clients.zoneOnly): faqat bugun oʻziga biriktirilgan zona mijozlari
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_LAPSED", "OPERATOR", "clients.zoneOnly");
        Session operator = loginAs(zoneRole, b);
        mvc.perform(get(URL).cookie(operator.cookie())).andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty());
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, :d, :by)""")
                .param("z", zone).param("e", operator.id()).param("d", java.sql.Date.valueOf(today().minusDays(1))).param("by", by)
                .update();
        mvc.perform(get(URL).cookie(operator.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].customerId", contains((int) big)));
        // zonasidan tashqari mijozga belgi qoʻyolmaydi
        call(operator, small, "{\"outcome\":\"REACHED\"}").andExpect(status().isNotFound());

        // Javob bermadi — bugun roʻyxat oxirida («due» = false), ertaga yana
        call(operator, big, "{\"outcome\":\"NO_ANSWER\",\"note\":\"  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NO_ANSWER"))
                .andExpect(jsonPath("$.note").doesNotExist())
                .andExpect(jsonPath("$.by").value("Sinov " + zoneRole));
        mvc.perform(get(URL).cookie(manager.cookie()))
                .andExpect(jsonPath("$.rows[*].customerId", contains((int) small, (int) big)))
                .andExpect(jsonPath("$.due").value(1))
                .andExpect(jsonPath("$.calledToday").value(1))
                .andExpect(jsonPath("$.rows[1].due").value(false))
                .andExpect(jsonPath("$.rows[1].lastCall.outcome").value("NO_ANSWER"));
        // Gaplashdi — izoh bilan; tarix saqlanadi, oxirgisi koʻrinadi
        call(manager, big, "{\"outcome\":\"REACHED\",\"note\":\"Dushanba buyurtma beradi\"}").andExpect(status().isOk());
        mvc.perform(get(URL).cookie(manager.cookie()))
                .andExpect(jsonPath("$.rows[1].lastCall.outcome").value("REACHED"))
                .andExpect(jsonPath("$.rows[1].lastCall.note").value("Dushanba buyurtma beradi"));
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM customer_call WHERE counterparty_id = :c").param("c", big).query(Long.class)
                .single()).isEqualTo(2);
        Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM customer_call WHERE counterparty_id = :c").param("c", big).update())
                .hasMessageContaining("faqat qoʻshiladi");
        // Belgidan keyin buyurtma berdi — roʻyxatdan chiqadi
        orders(b, w, big, by, 1, 1, 0, "900000.00", "QUEUED");
        mvc.perform(get(URL).cookie(manager.cookie()))
                .andExpect(jsonPath("$.rows[*].customerId", not(hasItem((int) big))));

        // Tekshiruvlar: natija majburiy, izoh ≤ 300, boshqa filial, notoʻgʻri mijoz
        call(manager, small, "{}").andExpect(status().isBadRequest());
        call(manager, small, "{\"outcome\":\"REACHED\",\"note\":\"" + "x".repeat(301) + "\"}").andExpect(status().isBadRequest());
        call(manager, foreign, "{\"outcome\":\"REACHED\",\"branchId\":" + other + "}").andExpect(status().isForbidden());
        call(manager, 999_999_999L, "{\"outcome\":\"REACHED\"}").andExpect(status().isNotFound());

        // Ruxsat yoʻq — 403; kalit oʻchiq — 403
        Session keeper = loginAs("WAREHOUSE_MANAGER", b);
        mvc.perform(get(URL).cookie(keeper.cookie())).andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(get(URL).cookie(manager.cookie())).andExpect(status().isForbidden());
        call(manager, small, "{\"outcome\":\"REACHED\"}").andExpect(status().isForbidden());
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM customer_call WHERE counterparty_id = :c").param("c", small).query(Long.class)
                .single()).isZero();
    }
}
