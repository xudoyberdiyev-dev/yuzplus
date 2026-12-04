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
 * DH3 · Pul oqimi prognozi: hozirgi pul, mijoz tushumi (muddat × to'lov intizomi; muddati o'tgani — bir haftada), ta'minotchiga to'lov,
 * birinchi manfiy kun va katta harakatlar; filial doirasi va ruxsat.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CashFlowReportIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/reports/director/cash-flow";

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
                SELECT id, :c, 'Pul sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "cf" + UUID.randomUUID().toString().substring(0, 8);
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

    private void ledger(long branch, long party, String side, String amount, int dueInDays, String docType, long docId, String appliesType,
            Long appliesId) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number, applies_doc_type, applies_doc_id)
                VALUES (:b, :c, :s, CAST(:a AS NUMERIC), :due, :t, :id, :n, :at, :ai)""")
                .param("b", branch).param("c", party).param("s", side).param("a", amount)
                .param("due", appliesType == null ? java.sql.Date.valueOf(today().plusDays(dueInDays)) : null)
                .param("t", docType).param("id", docId).param("n", docType + "-TST-" + docId).param("at", appliesType).param("ai", appliesId)
                .update();
    }

    private static long id() {
        return ThreadLocalRandom.current().nextLong(1_000_000, 9_000_000_000L);
    }

    @Test
    void shortfallAndEvents() throws Exception {
        long b = branch();
        Session director = loginAs("DIRECTOR", b);
        Cookie purchaser = loginAs("PURCHASER", b).cookie();
        jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name, balance) VALUES (:b, 'CASH', :c, 'Kassa', 1000000.00)")
                .param("b", b).param("c", "T-" + UUID.randomUUID().toString().substring(0, 8)).update();
        long a = customer();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, 'Grand Pharm sinov', true) RETURNING id")
                .param("t", String.valueOf(600_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L))).query(Long.class).single();
        // A: 400.000 (10 kun kechikkan) dan 200.000 to'langan; 600.000 — 5 kundan keyin. Intizom 200.000 / 1.000.000 = 0,2
        long sv1 = id();
        ledger(b, a, "CUSTOMER", "400000.00", -10, "SV", sv1, null, null);
        ledger(b, a, "CUSTOMER", "-200000.00", 0, "MT", id(), "SV", sv1);
        ledger(b, a, "CUSTOMER", "600000.00", 5, "SV", id(), null, null);
        // Ta'minotchiga 1.500.000 — 3 kundan keyin
        ledger(b, s, "SUPPLIER", "1500000.00", 3, "KR", id(), null, null);

        mvc.perform(get(URL).cookie(purchaser)).andExpect(status().isForbidden());
        mvc.perform(get(URL).param("branchId", "" + b).cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(30))
                .andExpect(jsonPath("$.cash").value("1000000.00"))
                .andExpect(jsonPath("$.money").value("1000000.00"))
                // 600.000 × 0,2 + 200.000 × 0,2
                .andExpect(jsonPath("$.inflow").value("160000.00"))
                .andExpect(jsonPath("$.outSuppliers").value("1500000.00"))
                .andExpect(jsonPath("$.outOther").value("0.00"))
                .andExpect(jsonPath("$.points.length()").value(31))
                .andExpect(jsonPath("$.endMid").value("-340000.00"))
                .andExpect(jsonPath("$.lowest").value("-500000.00"))
                .andExpect(jsonPath("$.lowestDate").value(today().plusDays(3).toString()))
                .andExpect(jsonPath("$.shortfall.date").value(today().plusDays(3).toString()))
                .andExpect(jsonPath("$.shortfall.amount").value("500000.00"))
                .andExpect(jsonPath("$.shortfall.causeName").value("Grand Pharm sinov"))
                .andExpect(jsonPath("$.shortfall.causeAmount").value("1500000.00"))
                .andExpect(jsonPath("$.shortfall.inflowUntil").value("0.00"))
                .andExpect(jsonPath("$.shortfall.collectAmount").value("200000.00"))
                .andExpect(jsonPath("$.shortfall.recoverDate").value(Matchers.nullValue()))
                .andExpect(jsonPath("$.events.length()").value(3))
                .andExpect(jsonPath("$.events[0].kind").value("PAY_SUPPLIER"))
                .andExpect(jsonPath("$.events[0].amount").value("-1500000.00"))
                .andExpect(jsonPath("$.events[0].certainty").value("EXACT"))
                .andExpect(jsonPath("$.events[0].balanceAfter").value("-500000.00"))
                .andExpect(jsonPath("$.events[1].kind").value("RECEIVE"))
                .andExpect(jsonPath("$.events[1].amount").value("120000.00"))
                .andExpect(jsonPath("$.events[2].overdue").value(true))
                .andExpect(jsonPath("$.events[2].date").value(today().plusDays(7).toString()))
                .andExpect(jsonPath("$.events[2].certainty").value("DOUBTFUL"))
                .andExpect(jsonPath("$.events[2].silentDays").value(0));

        mvc.perform(get(URL).param("branchId", "" + b).param("days", "90").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days").value(90))
                .andExpect(jsonPath("$.points.length()").value(91));
    }

    @Test
    void branchManagerSeesOnlyOwnBranch() throws Exception {
        long b = branch();
        long other = branch();
        Cookie manager = loginAs("BRANCH_MANAGER", b).cookie();
        Boolean allowed = jdbc.sql("""
                SELECT count(*) = 4 FROM role_permission rp JOIN role r ON r.id = rp.role_id WHERE r.code = 'BRANCH_MANAGER'
                  AND rp.permission_key IN ('reports.view', 'cdebt.view', 'sdebt.view', 'cash.view')""").query(Boolean.class).single();
        if (Boolean.TRUE.equals(allowed)) {
            mvc.perform(get(URL).param("branchId", "" + other).cookie(manager)).andExpect(status().isNotFound());
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.branchId").value(b));
        } else {
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isForbidden());
        }
    }
}
