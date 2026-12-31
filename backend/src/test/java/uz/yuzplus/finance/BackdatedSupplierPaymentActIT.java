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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;

/**
 * Orqa sanali YT (va avansga ketgan MT) mijoz/YB jurnaliga hujjat sanasi bilan yoziladi ({@code PartyLedger.recordDated}): o'sha kunning
 * oxiri (Asia/Tashkent), bugungi sana — o'tkazilgan payt. Bir kunning orqa sanali yozuvlari o'tkazilish tartibida; bekor qilish — bugun
 * (kassa stornosi kabi, o'tgan davr akti o'zgarmaydi); yopilgan kunga o'tkazilmaydi (jurnalga ham hech narsa yozilmaydi).
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class BackdatedSupplierPaymentActIT {

    private static final String PASSWORD = "Sinov-parol-2026";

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
                SELECT id, :c, 'YT sana sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long counterparty(String flag, String name) {
        return jdbc.sql("INSERT INTO counterparty (tin, name, " + flag + ") VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(199_999_999L)))
                .param("n", name + " " + UUID.randomUUID().toString().substring(0, 6))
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

    private String json(Cookie who, MockHttpServletRequestBuilder b) throws Exception {
        return mvc.perform(b.cookie(who)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private long create(Cookie who, String path, String body) throws Exception {
        MvcResult r = mvc.perform(post(path).with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private void postDoc(Cookie who, String path) throws Exception {
        mvc.perform(post(path).with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
    }

    private String act(Cookie who, String kind, long id, long b, LocalDate f, LocalDate t) throws Exception {
        return json(who, get("/api/debts/" + kind + "/" + id + "/act").param("branchId", "" + b).param("from", f.toString()).param("to", t.toString()));
    }

    private List<String> times(String docType, long docId) {
        return jdbc.sql("""
                SELECT to_char(occurred_at AT TIME ZONE 'Asia/Tashkent', 'YYYY-MM-DD HH24:MI:SS.US') FROM party_ledger
                WHERE doc_type = :t AND doc_id = :i ORDER BY id""")
                .param("t", docType)
                .param("i", docId)
                .query(String.class)
                .list();
    }

    private static String s(String json, String path) {
        return JsonPath.read(json, path).toString();
    }

    @Test
    void backdatedSupplierPaymentLandsOnItsDateCancelIsTodayClosedDayRefuses() throws Exception {
        LocalDate t = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        LocalDate d10 = t.minusDays(10);
        LocalDate d5 = t.minusDays(5);
        LocalDate d3 = t.minusDays(3);
        long b = branch();
        long c = counterparty("is_customer", "Dorixona");
        long s = counterparty("is_supplier", "YB");
        Cookie cashier = loginAs("CASHIER", b);
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        Cookie director = loginAs("DIRECTOR", b);
        long k = ((Number) JsonPath.read(json(cashier, get("/api/money-accounts").param("branchId", "" + b)), "$[0].id")).longValue();
        long kr = ThreadLocalRandom.current().nextLong(1_000_000L, 9_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES ((CAST(:d AS TIMESTAMP) + INTERVAL '12 hours') AT TIME ZONE 'Asia/Tashkent', :b, :s, 'SUPPLIER', 8000.00, 'KR', :i, :n)""")
                .param("d", java.sql.Date.valueOf(d10))
                .param("b", b)
                .param("s", s)
                .param("i", kr)
                .param("n", "KR-SANA-" + kr)
                .update();

        // MT (ochiq hujjat yo'q — hammasi avans) d5 sanasi bilan: avans yozuvi ham hujjat kunining oxirida
        long mt = create(cashier, "/api/payments/customer", "{\"branchId\":" + b + ",\"customerId\":" + c + ",\"accountId\":" + k
                + ",\"paymentDate\":\"" + d5 + "\",\"amount\":\"20000\"}");
        postDoc(cashier, "/api/payments/customer/" + mt + "/post");
        assertThat(times("MT", mt)).containsExactly(d5 + " 23:59:59.999999");
        String mtAct = act(cashier, "customers", c, b, d5, d5);
        assertThat(List.of(s(mtAct, "$.creditTotal"), s(mtAct, "$.closing"))).containsExactly("20000.00", "-20000.00");

        // YT d3 (ikkita — o'tkazilish tartibida) va bugungi YT
        String yt = "{\"branchId\":" + b + ",\"supplierId\":" + s + ",\"accountId\":" + k + ",\"paymentDate\":\"%s\",\"amount\":\"%s\"}";
        long y1 = create(cashier, "/api/payments/supplier", yt.formatted(d3, "1000"));
        postDoc(director, "/api/payments/supplier/" + y1 + "/post");
        long y2 = create(cashier, "/api/payments/supplier", yt.formatted(t, "500"));
        postDoc(director, "/api/payments/supplier/" + y2 + "/post");
        long y3 = create(cashier, "/api/payments/supplier", yt.formatted(d3, "200"));
        postDoc(director, "/api/payments/supplier/" + y3 + "/post");
        assertThat(times("YT", y1)).containsExactly(d3 + " 23:59:59.999999");
        assertThat(times("YT", y2)).hasSize(1);
        assertThat(times("YT", y2).getFirst()).startsWith(t.toString());

        String upToD3 = act(director, "suppliers", s, b, d10, d3);
        assertThat(List.of(s(upToD3, "$.opening"), s(upToD3, "$.creditTotal"), s(upToD3, "$.closing")))
                .as("YT o'z sanasidagi aktda (kassa koʻchirmasi bilan bir xil)")
                .containsExactly("0.00", "1200.00", "6800.00");
        assertThat(JsonPath.<List<String>>read(upToD3, "$.lines[*].date")).containsExactly(d10.toString(), d3.toString(), d3.toString());
        assertThat(JsonPath.<List<Number>>read(upToD3, "$.lines[*].docId").stream().map(Number::longValue).toList())
                .containsExactly(kr, y1, y3);
        String after = act(director, "suppliers", s, b, d3.plusDays(1), t);
        assertThat(List.of(s(after, "$.opening"), s(after, "$.creditTotal"), s(after, "$.closing"))).containsExactly("6800.00", "500.00", "6300.00");

        // Bekor qilish — bugungi kunda: d3 gacha akt o'zgarmaydi
        mvc.perform(post("/api/payments/supplier/" + y1 + "/cancel").with(csrf()).cookie(manager).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Xato kiritildi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(times("YT", y1)).hasSize(2);
        assertThat(times("YT", y1).getLast()).startsWith(t.toString());
        assertThat(s(act(director, "suppliers", s, b, d10, d3), "$.closing")).isEqualTo("6800.00");
        String today = act(director, "suppliers", s, b, t, t);
        assertThat(List.of(s(today, "$.debitTotal"), s(today, "$.creditTotal"), s(today, "$.closing"))).containsExactly("1000.00", "500.00", "7300.00");

        // Yopilgan kun: kecha yopilgan kassaga undan oldingi sana bilan YT o'tkazilmaydi — jurnalga ham yozilmaydi (bitta tranzaksiya)
        long by = jdbc.sql("SELECT id FROM employee WHERE branch_id = :b ORDER BY id LIMIT 1").param("b", b).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO cash_day_close (account_id, close_date, expected, counted, diff, denominations, closed_by, status, decided_at)
                VALUES (:a, :d, 0, 0, 0, '{}'::jsonb, :e, 'CLOSED', now())""")
                .param("a", k)
                .param("d", java.sql.Date.valueOf(t.minusDays(1)))
                .param("e", by)
                .update();
        long y4 = create(cashier, "/api/payments/supplier", yt.formatted(t.minusDays(2), "100"));
        mvc.perform(post("/api/payments/supplier/" + y4 + "/post").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("money.dayClosed"));
        assertThat(times("YT", y4)).isEmpty();
    }
}
