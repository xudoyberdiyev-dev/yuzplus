package uz.yuzplus.finance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
 * Sinovchi (18-ssenariy, yil chegarasi): akt sverka va kassa koʻchirmasi kunni Toshkent vaqti boʻyicha ajratadi — 31.12 23:59:59
 * (UTC 18:59:59) dekabrga, 01.01 00:00:00 (UTC 19:00:00 — hali 31.12!) yanvarga tushadi; davr boshi saldosi = oldingi davr oxiri;
 * kechikish kunlari yil oʻtishida uziladi emas. Yozuvlar jurnalga aniq vaqt bilan (SQL) qoʻyiladi — e2e da soatni surib boʻlmaydi.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class YearBoundaryIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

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
                SELECT id, :c, 'Yil sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long customer() {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Dorixona " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
    }

    private Cookie loginAs(String role, long branchId) throws Exception {
        String login = "yc" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private long kassa(Cookie who, long branch) throws Exception {
        MvcResult r = mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(branch)).cookie(who))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$[0].id")).longValue();
    }

    /** Mijoz jurnaliga yozuv aniq vaqt bilan (Toshkent mintaqasi bilan yoziladi — «+05:00»). */
    private void ledger(long branch, long customer, String at, String amount, String docType, long docId, LocalDate due) {
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:at, :b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, :t, :i, :n)""")
                .param("at", OffsetDateTime.parse(at))
                .param("b", branch)
                .param("c", customer)
                .param("a", amount)
                .param("d", due == null ? null : java.sql.Date.valueOf(due))
                .param("t", docType)
                .param("i", docId)
                .param("n", docType + "-YIL-" + docId)
                .update();
    }

    private void move(long account, LocalDate date, String amount, long docId) {
        jdbc.sql("""
                INSERT INTO money_move (account_id, move_date, amount, doc_type, doc_id, doc_number)
                VALUES (:a, :d, CAST(:m AS NUMERIC), 'KI', :i, :n)""")
                .param("a", account)
                .param("d", java.sql.Date.valueOf(date))
                .param("m", amount)
                .param("i", docId)
                .param("n", "KI-YIL-" + docId)
                .update();
    }

    private String act(Cookie who, long branch, long customer, String from, String to) throws Exception {
        return mvc.perform(get("/api/debts/customers/" + customer + "/act").param("branchId", "" + branch).param("from", from).param("to", to)
                        .cookie(who))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private static String s(String json, String path) {
        return JsonPath.read(json, path).toString();
    }

    @Test
    void actSplitsDaysByTashkentMidnightAcrossYear() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        long n = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000L);
        ledger(b, c, "2026-11-30T23:59:59+05:00", "100.00", "SV", n, null); // noyabr → dekabr boshi saldosi
        ledger(b, c, "2026-12-01T00:00:00+05:00", "1000.01", "SV", n + 1, null); // UTC: 30.11 19:00 — lekin dekabr
        ledger(b, c, "2026-12-31T23:59:59+05:00", "2000.02", "SV", n + 2, LocalDate.of(2026, 12, 25)); // UTC 18:59:59 — dekabr
        ledger(b, c, "2027-01-01T00:00:00+05:00", "-500.05", "MT", n + 3, null); // UTC: 31.12 19:00 — lekin yanvar
        ledger(b, c, "2027-01-31T23:59:59+05:00", "300.03", "SV", n + 4, null);
        ledger(b, c, "2027-02-01T00:00:00+05:00", "7.77", "SV", n + 5, null); // yanvar aktiga kirmaydi

        String dec = act(cashier, b, c, "2026-12-01", "2026-12-31");
        assertThat(List.of(s(dec, "$.opening"), s(dec, "$.debitTotal"), s(dec, "$.creditTotal"), s(dec, "$.closing")))
                .as("dekabr: 100,00 + 3 000,03 − 0 = 3 100,03")
                .containsExactly("100.00", "3000.03", "0.00", "3100.03");
        assertThat(JsonPath.<List<String>>read(dec, "$.lines[*].date")).as("dekabr qatorlari — 01.12 va 31.12 (Toshkent kuni)")
                .containsExactly("2026-12-01", "2026-12-31");
        assertThat(JsonPath.<List<String>>read(dec, "$.lines[*].balance")).containsExactly("1100.01", "3100.03");

        String jan = act(cashier, b, c, "2027-01-01", "2027-01-31");
        assertThat(List.of(s(jan, "$.opening"), s(jan, "$.debitTotal"), s(jan, "$.creditTotal"), s(jan, "$.closing")))
                .as("yanvar: ochilish = dekabr yakuni 3 100,03 + 300,03 − 500,05 = 2 900,01")
                .containsExactly("3100.03", "300.03", "500.05", "2900.01");
        assertThat(JsonPath.<List<String>>read(jan, "$.lines[*].date")).containsExactly("2027-01-01", "2027-01-31");

        String both = act(cashier, b, c, "2026-12-01", "2027-01-31");
        assertThat(List.of(s(both, "$.opening"), s(both, "$.debitTotal"), s(both, "$.creditTotal"), s(both, "$.closing")))
                .as("01.12–31.01: dekabr + yanvar")
                .containsExactly("100.00", "3300.06", "500.05", "2900.01");
        assertThat(JsonPath.<List<Object>>read(both, "$.lines")).hasSize(4);

        // Bir kunlik davrlar: 31.12 — faqat 23:59:59 yozuvi; 01.01 — faqat 00:00:00 yozuvi
        String d31 = act(cashier, b, c, "2026-12-31", "2026-12-31");
        assertThat(List.of(s(d31, "$.opening"), s(d31, "$.closing"))).containsExactly("1100.01", "3100.03");
        String d01 = act(cashier, b, c, "2027-01-01", "2027-01-01");
        assertThat(List.of(s(d01, "$.opening"), s(d01, "$.creditTotal"), s(d01, "$.closing"))).containsExactly("3100.03", "500.05", "2599.98");

        // Kechikish: muddat 25.12.2026 — yil oʻtganda ham kunlar uzluksiz (bugun − 25.12)
        long late = ChronoUnit.DAYS.between(LocalDate.of(2026, 12, 25), LocalDate.now(TASHKENT));
        mvc.perform(get("/api/payments/customer/open-docs").param("branchId", "" + b).param("customerId", "" + c).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docs[?(@.docNumber == 'SV-YIL-" + (n + 2) + "')].overdueDays").value(org.hamcrest.Matchers.hasItem((int) late)));
    }

    @Test
    void cashStatementAndClosePreviewSplitAtYearEnd() throws Exception {
        long b = branch();
        Cookie cashier = loginAs("CASHIER", b);
        long k = kassa(cashier, b);
        long n = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000L);
        move(k, LocalDate.of(2026, 11, 30), "10.00", n);
        move(k, LocalDate.of(2026, 12, 1), "0.01", n + 1);
        move(k, LocalDate.of(2026, 12, 31), "1000.00", n + 2);
        move(k, LocalDate.of(2026, 12, 31), "-99.99", n + 3);
        move(k, LocalDate.of(2027, 1, 1), "250.50", n + 4);
        move(k, LocalDate.of(2027, 1, 31), "-0.51", n + 5);
        move(k, LocalDate.of(2027, 2, 1), "5.00", n + 6);

        record St(String opening, String income, String expense, String closing) {}
        java.util.function.BiFunction<String, String, St> st = (f, t) -> {
            try {
                String j = mvc.perform(get("/api/money-accounts/" + k + "/statement").param("from", f).param("to", t).cookie(cashier))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                return new St(s(j, "$.opening"), s(j, "$.income"), s(j, "$.expense"), s(j, "$.closing"));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        assertThat(st.apply("2026-12-01", "2026-12-31")).as("dekabr").isEqualTo(new St("10.00", "1000.01", "99.99", "910.02"));
        assertThat(st.apply("2027-01-01", "2027-01-31")).as("yanvar: ochilish = dekabr yakuni").isEqualTo(new St("910.02", "250.50", "0.51", "1160.01"));
        assertThat(st.apply("2026-12-01", "2027-01-31")).as("01.12–31.01").isEqualTo(new St("10.00", "1250.51", "100.50", "1160.01"));
        assertThat(st.apply("2026-12-31", "2027-01-01")).as("31.12–01.01").isEqualTo(new St("10.01", "1250.50", "99.99", "1160.52"));

        // 31.12 ochiq qolgan kun — 01.01 dan keyin yopishda kutilgan qoldiq faqat 31.12 gacha (yanvar harakatlari kirmaydi)
        mvc.perform(get("/api/cash-close/preview").param("accountId", "" + k).param("date", "2026-12-31").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closeDate").value("2026-12-31"))
                .andExpect(jsonPath("$.expected").value("910.02"))
                .andExpect(jsonPath("$.income").value("1000.00"))
                .andExpect(jsonPath("$.expense").value("99.99"));
        mvc.perform(get("/api/cash-close/preview").param("accountId", "" + k).param("date", "2027-01-01").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("1160.52"))
                .andExpect(jsonPath("$.income").value("250.50"));
    }
}
