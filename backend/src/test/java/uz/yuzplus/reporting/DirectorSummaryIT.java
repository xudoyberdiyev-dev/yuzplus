package uz.yuzplus.reporting;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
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

/** DH6 · Direktor analitikasi: shu oyda tushgan pul (MT), o'tgan oyning shu kunigacha, filial doirasi va ruxsat. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class DirectorSummaryIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/reports/director/summary";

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
                SELECT id, :c, 'DH6 sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "ds" + UUID.randomUUID().toString().substring(0, 8);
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

    /** Mijoz to'lovi (MT) berilgan kunda, peshin. */
    private void paid(long branch, long customer, String amount, LocalDate day) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number, occurred_at)
                VALUES (:b, :c, 'CUSTOMER', -CAST(:a AS NUMERIC), 'MT', :id, :n, :at)""")
                .param("b", branch).param("c", customer).param("a", amount)
                .param("id", ThreadLocalRandom.current().nextLong(1_000_000, 9_000_000_000L))
                .param("n", "MT-TST-" + UUID.randomUUID().toString().substring(0, 8))
                .param("at", Timestamp.from(day.atTime(12, 0).atZone(ZoneId.of("Asia/Tashkent")).toInstant()))
                .update();
    }

    @Test
    void collectedThisMonthAndPreviousToSameDay() throws Exception {
        long b = branch();
        long other = branch();
        long c = customer();
        LocalDate today = today();
        LocalDate prev = today.withDayOfMonth(1).minusMonths(1);
        paid(b, c, "1000000", today);
        paid(b, c, "250000", today.withDayOfMonth(1));
        paid(other, c, "777000", today);
        paid(b, c, "400000", prev);
        if (today.getDayOfMonth() < prev.lengthOfMonth()) {
            paid(b, c, "9000000", prev.withDayOfMonth(prev.lengthOfMonth()));
        }
        Cookie director = loginAs("DIRECTOR", b).cookie();
        mvc.perform(get(URL).param("branchId", "" + b).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branchId").value(b))
                .andExpect(jsonPath("$.month").value(today.toString().substring(0, 7)))
                .andExpect(jsonPath("$.collected").value("1250000.00"))
                .andExpect(jsonPath("$.collectedPrev").value("400000.00"));
    }

    @Test
    void branchManagerSeesOnlyOwnBranchAndOperatorIsForbidden() throws Exception {
        long b = branch();
        long other = branch();
        Cookie manager = loginAs("BRANCH_MANAGER", b).cookie();
        Boolean allowed = jdbc.sql("""
                SELECT count(*) = 2 FROM role_permission rp JOIN role r ON r.id = rp.role_id WHERE r.code = 'BRANCH_MANAGER'
                  AND rp.permission_key IN ('reports.view', 'cdebt.view')""").query(Boolean.class).single();
        if (Boolean.TRUE.equals(allowed)) {
            mvc.perform(get(URL).param("branchId", "" + other).cookie(manager)).andExpect(status().isNotFound());
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.branchId").value(b))
                    .andExpect(jsonPath("$.collected").value("0.00"));
        } else {
            mvc.perform(get(URL).cookie(manager)).andExpect(status().isForbidden());
        }
        mvc.perform(get(URL).cookie(loginAs("PICKER", b).cookie())).andExpect(status().isForbidden());
    }
}
