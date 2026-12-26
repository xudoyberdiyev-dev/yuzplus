package uz.yuzplus.finance;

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
 * OK2 operator zonasi ({@code clients.zoneOnly}): «Toʻlovlar» sharhi (MT + YT) va global qidiruvdagi MT — faqat oʻz zonasidagi
 * mijozlar; YT qismi va cheklanmagan rollar (Direktor) oʻzgarmaydi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OperatorZonePaymentsIT {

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
                SELECT id, :c, 'Zona toʻlov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(700_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "zp" + UUID.randomUUID().toString().substring(0, 8);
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

    private long counterparty(boolean customer) {
        String name = (customer ? "Dorixona zp " : "Taʼminotchi zp ") + UUID.randomUUID().toString().substring(0, 6);
        return jdbc.sql("""
                INSERT INTO counterparty (tin, name, is_customer, is_supplier, search_text) VALUES (:t, :n, :c, :s, lower(:n)) RETURNING id""")
                .param("t", String.valueOf(450_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", name)
                .param("c", customer)
                .param("s", !customer)
                .query(Long.class)
                .single();
    }

    private long customer(long branch, long zone) {
        long id = counterparty(true);
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", id).param("b", branch).param("z", zone).update();
        return id;
    }

    private String mt(long branch, long customer, long account, long by) {
        String n = "MT-ZP-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO customer_payment (number, branch_id, customer_id, account_id, payment_date, amount, created_by)
                VALUES (:n, :b, :c, :a, CURRENT_DATE, 1000.00, :e)""")
                .param("n", n).param("b", branch).param("c", customer).param("a", account).param("e", by)
                .update();
        return n;
    }

    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZonePayments() throws Exception {
        long b = branch();
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        long other = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        long cIn = customer(b, own);
        long cOut = customer(b, other);
        long supplier = counterparty(false);
        long account = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", b).param("c", "ZP" + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();

        Session boss = loginAs("DIRECTOR", b);
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_PAY", "OPERATOR", "clients.zoneOnly", "payments.view",
                "clients.view");
        Session op = loginAs(zoneRole, b);
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", own).param("e", op.id()).param("by", boss.id())
                .update();
        String nIn = mt(b, cIn, account, boss.id());
        String nOut = mt(b, cOut, account, boss.id());
        String yt = "YT-ZP-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO supplier_payment (number, branch_id, supplier_id, account_id, payment_date, amount, status, created_by)
                VALUES (:n, :b, :s, :a, CURRENT_DATE, 700, 'PENDING', :e)""")
                .param("n", yt).param("b", b).param("s", supplier).param("a", account).param("e", boss.id())
                .update();
        Cookie s = op.cookie();

        // «Toʻlovlar» sharhi: begona zona MT yoʻq, oʻziniki bor, YT oʻzgarmaydi; Direktor — hammasi
        mvc.perform(get("/api/payments/overview").cookie(s).param("branchId", String.valueOf(b)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].number", not(hasItem(nOut))))
                .andExpect(jsonPath("$.rows[*].number", hasItem(nIn)))
                .andExpect(jsonPath("$.rows[*].number", hasItem(yt)));
        mvc.perform(get("/api/payments/overview").cookie(boss.cookie()).param("branchId", String.valueOf(b)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].number", hasItem(nOut)))
                .andExpect(jsonPath("$.rows[*].number", hasItem(nIn)))
                .andExpect(jsonPath("$.rows[*].number", hasItem(yt)));

        // Global qidiruv: begona zona MT raqami chiqmaydi; oʻziniki — chiqadi; Direktor — begonasini ham koʻradi
        mvc.perform(get("/api/search").cookie(s).param("q", nOut))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_PAYMENT')].title", not(hasItem(nOut))));
        mvc.perform(get("/api/search").cookie(s).param("q", nIn))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_PAYMENT')].title", hasItem(nIn)));
        mvc.perform(get("/api/search").cookie(boss.cookie()).param("q", nOut))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.kind == 'CUSTOMER_PAYMENT')].title", hasItem(nOut)));
    }
}
