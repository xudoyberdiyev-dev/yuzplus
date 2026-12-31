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
 * Sinovchi (18-ssenariy, XATO): 31.12 ochiq qolgan kassaga kassir 01.01 dan keyin «Toʻlov sanasi = 31.12» bilan MT kiritadi.
 * Kassa (money_move.move_date) toʻlovni 31.12 ga yozadi, mijoz jurnali (party_ledger.occurred_at) esa o'tkazilgan paytga (now()) —
 * dekabr akt sverkasi toʻlovni koʻrmaydi (mijoz qarzi = hujjatlar − toʻlovlar buziladi), yanvar aktida esa u bor.
 * Kutilgan: toʻlov hujjat sanasi bilan (BQ kabi — {@code PartyLedger.recordOn}) aktning dekabr qismiga tushadi.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class BackdatedPaymentActIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final LocalDate DEC31 = LocalDate.of(2026, 12, 31);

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
                SELECT id, :c, 'MT sana sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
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
        String login = "yp" + UUID.randomUUID().toString().substring(0, 8);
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

    private String json(Cookie who, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b) throws Exception {
        return mvc.perform(b.cookie(who)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String s(String json, String path) {
        return JsonPath.read(json, path).toString();
    }

    @Test
    void paymentDatedDec31PostedLaterBelongsToDecemberAct() throws Exception {
        long b = branch();
        long c = customer();
        Cookie cashier = loginAs("CASHIER", b);
        long k = ((Number) JsonPath.read(json(cashier, get("/api/money-accounts").param("branchId", "" + b)), "$[0].id")).longValue();
        long doc = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:at, :b, :c, 'CUSTOMER', 5000.00, :d, 'SV', :i, :n)""")
                .param("at", OffsetDateTime.parse("2026-12-20T12:00:00+05:00"))
                .param("b", b)
                .param("c", c)
                .param("d", java.sql.Date.valueOf(LocalDate.of(2026, 12, 30)))
                .param("i", doc)
                .param("n", "SV-YIL-" + doc)
                .update();

        // Kassir bugun (01.01 dan keyin) 31.12 dagi naqd pulni kiritadi
        String body = "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":" + k + ",\"paymentDate\":\"" + DEC31
                + "\",\"amount\":\"1 234,56\"}";
        MvcResult created = mvc.perform(post("/api/payments/customer").with(csrf()).cookie(cashier).contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentDate").value(DEC31.toString()))
                .andReturn();
        long p = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.id")).longValue();
        mvc.perform(post("/api/payments/customer/" + p + "/post").with(csrf()).cookie(cashier).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));

        // Kassa — toʻgʻri: toʻlov 31.12 da
        String st = json(cashier, get("/api/money-accounts/" + k + "/statement").param("from", "2026-12-01").param("to", "2026-12-31"));
        assertThat(List.of(s(st, "$.income"), s(st, "$.closing"))).as("kassa dekabr: MT 31.12 da").containsExactly("1234.56", "1234.56");

        // Akt sverka (dekabr): 0 + 5 000,00 − 1 234,56 = 3 765,44 — toʻlov hujjat sanasida
        String dec = json(cashier, get("/api/debts/customers/" + c + "/act").param("branchId", "" + b).param("from", "2026-12-01")
                .param("to", "2026-12-31"));
        assertThat(List.of(s(dec, "$.opening"), s(dec, "$.debitTotal"), s(dec, "$.creditTotal"), s(dec, "$.closing")))
                .as("dekabr akti: 31.12 sanali MT dekabrga tushishi kerak (kassa koʻchirmasi bilan bir xil)")
                .containsExactly("0.00", "5000.00", "1234.56", "3765.44");
        assertThat(JsonPath.<List<String>>read(dec, "$.lines[*].date")).containsExactly("2026-12-20", "2026-12-31");

        // Yanvar (01.01 → bugun): ochilish = dekabr yakuni, harakat yoʻq
        String today = LocalDate.now(ZoneId.of("Asia/Tashkent")).toString();
        String jan = json(cashier, get("/api/debts/customers/" + c + "/act").param("branchId", "" + b).param("from", "2027-01-01").param("to", today));
        assertThat(List.of(s(jan, "$.opening"), s(jan, "$.creditTotal"), s(jan, "$.closing")))
                .as("yanvar akti: ochilish = 31.12 holati, yanvarda toʻlov yoʻq")
                .containsExactly("3765.44", "0.00", "3765.44");
    }
}
