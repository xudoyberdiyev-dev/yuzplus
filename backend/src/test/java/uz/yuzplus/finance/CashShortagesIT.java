package uz.yuzplus.finance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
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
 * KASSA-KAM: kassa kamomadlari hisoboti — oy chegarasi (close_date, Toshkent ish kuni), jami = tasdiqlangan kunlar yigʻindisi
 * tiyinigacha, ortiqcha alohida, «Tasdiq kutilmoqda» jamiga kirmaydi, rad etilgan koʻrinmaydi, kassir — faqat oʻziniki, boshqa filial
 * yoʻq, «Yangi imkoniyatlar» kaliti oʻchiq — 403.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CashShortagesIT {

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
                SELECT id, :c, 'Kamomad sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(610_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "kk" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Kassir ' || :login, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login).param("b", branchId).param("hash", encoder.encode(PASSWORD)).param("role", role)
                .query(Long.class).single();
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

    private long kassa(long branch, long cashier) {
        return jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name, cashier_id) VALUES (:b, 'CASH', :c, :n, :e) RETURNING id")
                .param("b", branch).param("c", "KK" + UUID.randomUUID().toString().substring(0, 8))
                .param("n", "Kassa " + UUID.randomUUID().toString().substring(0, 4)).param("e", cashier)
                .query(Long.class).single();
    }

    /** Kunni yopish yozuvi toʻgʻridan-toʻgʻri (oʻtgan oylar uchun): expected = 1 000 000, counted = expected + diff. */
    private void close(long branch, long account, LocalDate date, String diff, String status, long by) {
        BigDecimal expected = new BigDecimal("1000000.00");
        BigDecimal d = new BigDecimal(diff);
        Long op = null;
        if (d.signum() != 0) {
            long item = jdbc.sql("SELECT id FROM expense_item ORDER BY id LIMIT 1").query(Long.class).single();
            op = jdbc.sql("""
                    INSERT INTO cash_op (number, doc_type, branch_id, account_id, op_date, direction, expense_item_id, amount, source, status,
                                         created_by)
                    VALUES (:n, 'KO', :b, :a, :d, :dir, :i, :amt, 'CLOSE', 'PENDING', :e) RETURNING id""")
                    .param("n", "KK-" + UUID.randomUUID().toString().substring(0, 12)).param("b", branch).param("a", account)
                    .param("d", Date.valueOf(date)).param("dir", d.signum() < 0 ? "OUT" : "IN").param("i", item).param("amt", d.abs())
                    .param("e", by).query(Long.class).single();
        }
        jdbc.sql("""
                INSERT INTO cash_day_close (account_id, close_date, expected, counted, diff, denominations, note, correction_op_id, closed_by,
                                            status, decided_at, rejected_by, reject_reason)
                VALUES (:a, :d, :x, :c, :diff, '{}'::jsonb, :note, :op, :e, :s, CASE WHEN :s = 'PENDING' THEN NULL ELSE now() END,
                        CASE WHEN :s = 'REJECTED' THEN :e END, CASE WHEN :s = 'REJECTED' THEN 'Qayta sanang' END)""")
                .param("a", account).param("d", Date.valueOf(date)).param("x", expected).param("c", expected.add(d)).param("diff", d)
                .param("note", d.signum() == 0 ? null : "Sinov izohi").param("op", op).param("e", by).param("s", status)
                .update();
    }

    private void features(boolean on) {
        jdbc.sql("""
                INSERT INTO company_feature (key, enabled) VALUES ('new_features', :on)
                ON CONFLICT (key) DO UPDATE SET enabled = EXCLUDED.enabled""").param("on", on).update();
    }

    @Test
    void monthlyCashShortages() throws Exception {
        long b = branch();
        long b2 = branch();
        Session director = loginAs("DIRECTOR", b);
        Session c1 = loginAs("CASHIER", b);
        Session c2 = loginAs("CASHIER", b);
        Session manager = loginAs("BRANCH_MANAGER", b);
        Session other = loginAs("CASHIER", b2);
        long k1 = kassa(b, c1.id());
        long k2 = kassa(b, c2.id());
        long k3 = kassa(b2, other.id());
        // Mart 2025: oy chegarasi — 31-mart martda, 1-aprel aprelda; 28-fevral — oldingi oy
        close(b, k1, LocalDate.of(2025, 3, 31), "-100.10", "CLOSED", c1.id());
        close(b, k1, LocalDate.of(2025, 4, 1), "-50.25", "CLOSED", c1.id());
        close(b, k2, LocalDate.of(2025, 3, 15), "-0.01", "CLOSED", c2.id());
        close(b, k2, LocalDate.of(2025, 3, 16), "200.00", "CLOSED", c2.id());
        close(b, k1, LocalDate.of(2025, 3, 20), "-999.99", "PENDING", c1.id());
        close(b, k1, LocalDate.of(2025, 3, 21), "-10.00", "REJECTED", c1.id());
        close(b, k1, LocalDate.of(2025, 3, 10), "0", "CLOSED", c1.id());
        close(b, k1, LocalDate.of(2025, 2, 28), "-30.00", "CLOSED", c1.id());
        close(b2, k3, LocalDate.of(2025, 3, 5), "-77.00", "CLOSED", other.id());

        boolean was = Boolean.TRUE.equals(jdbc.sql("SELECT enabled FROM company_feature WHERE key = 'new_features'").query(Boolean.class)
                .optional().orElse(false));
        try {
            // Kalit oʻchiq — API ishlamaydi (Excel ham)
            features(false);
            mvc.perform(get("/api/shortages/cash").param("month", "2025-03").param("branchId", "" + b).cookie(director.cookie()))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("feature.off"));
            mvc.perform(get("/api/shortages/cash/export").param("month", "2025-03").cookie(director.cookie()))
                    .andExpect(status().isForbidden());
            features(true);

            MvcResult r = mvc.perform(get("/api/shortages/cash").param("month", "2025-03").param("branchId", "" + b).cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.month").value("2025-03"))
                    .andExpect(jsonPath("$.shortage").value("100.11"))
                    .andExpect(jsonPath("$.times").value(2))
                    .andExpect(jsonPath("$.surplus").value("200.00"))
                    .andExpect(jsonPath("$.pending").value(1))
                    .andExpect(jsonPath("$.pendingShortage").value("999.99"))
                    .andExpect(jsonPath("$.previousShortage").value("30.00"))
                    .andExpect(jsonPath("$.previousTimes").value(1))
                    .andExpect(jsonPath("$.ownOnly").value(false))
                    .andExpect(jsonPath("$.days.length()").value(4))
                    .andExpect(jsonPath("$.days[*].date", containsInAnyOrder("2025-03-15", "2025-03-16", "2025-03-20", "2025-03-31")))
                    .andExpect(jsonPath("$.days[?(@.date == '2025-03-16')].surplus").value(hasItem("200.00")))
                    .andExpect(jsonPath("$.days[?(@.date == '2025-03-16')].shortage").value(hasItem("0.00")))
                    .andExpect(jsonPath("$.days[?(@.date == '2025-03-20')].status").value(hasItem("PENDING")))
                    .andExpect(jsonPath("$.days[?(@.date == '2025-03-31')].expected").value(hasItem("1000000.00")))
                    .andExpect(jsonPath("$.days[?(@.date == '2025-03-31')].counted").value(hasItem("999899.90")))
                    .andExpect(jsonPath("$.cashiers[?(@.cashierId == " + c1.id() + ")].shortage").value(hasItem("100.10")))
                    .andExpect(jsonPath("$.cashiers[?(@.cashierId == " + c1.id() + ")].pending").value(hasItem(1)))
                    .andExpect(jsonPath("$.cashiers[?(@.cashierId == " + c2.id() + ")].shortage").value(hasItem("0.01")))
                    .andExpect(jsonPath("$.cashiers[?(@.cashierId == " + c2.id() + ")].surplus").value(hasItem("200.00")))
                    .andReturn();
            // Jami = tasdiqlangan kunlar yigʻindisi (tiyinigacha) = kassirlar yigʻindisi
            String json = r.getResponse().getContentAsString();
            List<String> closed = JsonPath.read(json, "$.days[?(@.status == 'CLOSED')].shortage");
            List<String> byCashier = JsonPath.read(json, "$.cashiers[*].shortage");
            BigDecimal daysSum = closed.stream().map(BigDecimal::new).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal cashierSum = byCashier.stream().map(BigDecimal::new).reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(daysSum).isEqualByComparingTo("100.11");
            assertThat(cashierSum).isEqualByComparingTo("100.11");

            // Aprel: faqat 1-aprel; oldingi oy (mart) — 100.11
            mvc.perform(get("/api/shortages/cash").param("month", "2025-04").param("branchId", "" + b).cookie(director.cookie()))
                    .andExpect(jsonPath("$.shortage").value("50.25"))
                    .andExpect(jsonPath("$.days.length()").value(1))
                    .andExpect(jsonPath("$.previousShortage").value("100.11"));

            // Kassir — faqat oʻzi yopgan kunlar (boshqa kassir va boshqa filial yoʻq)
            mvc.perform(get("/api/shortages/cash").param("month", "2025-03").cookie(c1.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ownOnly").value(true))
                    .andExpect(jsonPath("$.shortage").value("100.10"))
                    .andExpect(jsonPath("$.days[*].cashierId", not(hasItem((int) c2.id()))))
                    .andExpect(jsonPath("$.days[*].date", containsInAnyOrder("2025-03-20", "2025-03-31")))
                    .andExpect(jsonPath("$.cashiers.length()").value(1));
            mvc.perform(get("/api/shortages/cash").param("month", "2025-03").cookie(c2.cookie()))
                    .andExpect(jsonPath("$.shortage").value("0.01"))
                    .andExpect(jsonPath("$.surplus").value("200.00"))
                    .andExpect(jsonPath("$.days[*].accountId", not(hasItem((int) k1))));

            // Filial rahbari — oʻz filiali; boshqa filialni soʻrasa 403; boshqa filial kassasi koʻrinmaydi
            mvc.perform(get("/api/shortages/cash").param("month", "2025-03").cookie(manager.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ownOnly").value(false))
                    .andExpect(jsonPath("$.shortage").value("100.11"))
                    .andExpect(jsonPath("$.days[*].accountId", not(hasItem((int) k3))));
            mvc.perform(get("/api/shortages/cash").param("month", "2025-03").param("branchId", "" + b2).cookie(manager.cookie()))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/shortages/cash").param("month", "2025-03").param("branchId", "" + b2).cookie(other.cookie()))
                    .andExpect(jsonPath("$.shortage").value("77.00"))
                    .andExpect(jsonPath("$.days[*].accountId", not(hasItem((int) k1))));

            // Notoʻgʻri oy — 400; Excel — xlsx
            mvc.perform(get("/api/shortages/cash").param("month", "2025-13").cookie(director.cookie()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("cashShortage.monthInvalid"));
            MvcResult x = mvc.perform(get("/api/shortages/cash/export").param("month", "2025-03").param("branchId", "" + b).cookie(c1.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"kassa-kamomad-2025-03.xlsx\""))
                    .andReturn();
            byte[] file = x.getResponse().getContentAsByteArray();
            assertThat(file).hasSizeGreaterThan(100);
            try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(file))) {
                var sheet = wb.getSheetAt(0);
                // sarlavha + kassirning 2 kuni + jami
                assertThat(sheet.getLastRowNum()).isGreaterThanOrEqualTo(3);
                assertThat(sheet.getRow(3).getCell(6).getNumericCellValue()).isEqualTo(100.10);
                assertThat(wb.getSheetAt(1).getLastRowNum()).isEqualTo(1);
            }
        } finally {
            features(was);
        }
    }

    @Test
    void requiresPermission() throws Exception {
        long b = branch();
        Session operator = loginAs("OPERATOR", b);
        mvc.perform(get("/api/shortages/cash").param("month", "2025-03").cookie(operator.cookie())).andExpect(status().isForbidden());
        mvc.perform(get("/api/shortages/cash/export").param("month", "2025-03").cookie(operator.cookie())).andExpect(status().isForbidden());
    }
}
