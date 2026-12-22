package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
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
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;

/**
 * SA3-1: hisob-faktura (HF-YYYY-NNNN, davr takrorlanmaydi), qoʻlda toʻlov (qisman → «Qisman toʻlangan», ortiqcha → avans → keyingi
 * hisob-fakturaga), bekor qilish (sabab, toʻlovli — yoʻq), ruxsatlar (Egasi/Buxgalter — yozadi, Sotuv — koʻradi, Qoʻllab-quvvatlash — yoʻq),
 * parallel toʻlovlar ortiqcha yopmaydi, parallel raqamlash takrorlanmaydi, jurnal oʻzgarmaydi, doim balans = qarz − avans.
 */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-bl-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformBillingIT {

    private static final String PASSWORD = "Egasi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Test
    void invoicesPaymentsAdvanceAndParallel() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        long a = company(owner, "Billing A");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        LocalDate p1 = today.withDayOfMonth(1);

        // ruxsatlar: Qoʻllab-quvvatlash — summalarni koʻrmaydi; Sotuv — koʻradi, yozmaydi
        mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(sales))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value("0.00")).andExpect(jsonPath("$.invoices").isEmpty());
        mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), sales, invoice(p1))).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), support, payment("100", today, null)))
                .andExpect(status().isForbidden());

        // 1-hisob-faktura: Biznes tarifi, limit ichida → 1 200 000,00; raqam HF-YYYY-NNNN; shu davrga ikkinchisi — yoʻq
        MvcResult r1 = mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), accountant, invoice(p1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value("1200000.00"))
                .andExpect(jsonPath("$.status").value("ISSUED"))
                .andExpect(jsonPath("$.tariff").value("BUSINESS"))
                .andExpect(jsonPath("$.lines[0].kind").value("TARIFF"))
                .andReturn();
        long inv1 = id(r1);
        String number1 = JsonPath.read(r1.getResponse().getContentAsString(), "$.number");
        assertThat(number1).matches("HF-" + today.getYear() + "-\\d{4,6}");
        mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner, invoice(p1))).andExpect(status().isConflict());
        mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner,
                "{\"periodStart\":\"" + p1 + "\",\"dueDate\":\"" + p1.plusMonths(2) + "\"}")).andExpect(status().isBadRequest());

        // notoʻgʻri toʻlovlar: 3 xona tiyin, nol, kelajak sanasi, nomaʼlum usul
        for (String bad : List.of(payment("1.005", today, null), payment("0", today, null), payment("100", today.plusDays(1), null),
                "{\"amount\":\"100\",\"method\":\"BITCOIN\",\"paidOn\":\"" + today + "\"}")) {
            mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), accountant, bad)).andExpect(status().isBadRequest());
        }

        // qisman toʻlov → «Qisman toʻlangan», qoldiq 450 000,00
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), accountant, payment("750 000", today, inv1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value("750000.00"))
                .andExpect(jsonPath("$.allocated").value("750000.00"))
                .andExpect(jsonPath("$.unallocated").value("0.00"))
                .andExpect(jsonPath("$.createdBy").value("sa-bl-buxgalter"))
                .andExpect(jsonPath("$.allocations[0].invoiceNumber").value(number1));
        summary(owner, a, "450000.00", "450000.00", "0.00");
        mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(owner))
                .andExpect(jsonPath("$.invoices[0].status").value("PARTIAL"))
                .andExpect(jsonPath("$.invoices[0].remaining").value("450000.00"));
        // toʻlovli hisob-fakturani bekor qilib boʻlmaydi; sababsiz — yoʻq
        mvc.perform(json(post("/api/platform/invoices/" + inv1 + "/cancel"), owner, "{\"reason\":\"xato\"}")).andExpect(status().isConflict());
        mvc.perform(json(post("/api/platform/invoices/" + inv1 + "/cancel"), owner, "{\"reason\":\" \"}")).andExpect(status().isBadRequest());

        // ortiqcha toʻlov → hisob-faktura «Toʻlangan», 550 000,00 — avans
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), owner, payment("1000000.00", today, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allocated").value("450000.00"))
                .andExpect(jsonPath("$.unallocated").value("550000.00"));
        summary(owner, a, "-550000.00", "0.00", "550000.00");
        // toʻliq toʻlangan hisob-fakturaga koʻrsatib toʻlash — yoʻq
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), owner, payment("10", today, inv1))).andExpect(status().isConflict());

        // 2-hisob-faktura: avans darhol ayriladi → qoldiq 650 000,00
        MvcResult r2 = mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner, invoice(p1.plusMonths(1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paid").value("550000.00"))
                .andExpect(jsonPath("$.remaining").value("650000.00"))
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andReturn();
        long inv2 = id(r2);
        summary(owner, a, "650000.00", "650000.00", "0.00");

        // 3-hisob-faktura → bekor qilinadi (alohida yozuv); qayta bekor — yoʻq; bekor qilinganga toʻlov — yoʻq; davr boʻshaydi
        long inv3 = id(mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner, invoice(p1.plusMonths(2))))
                .andExpect(status().isOk()).andReturn());
        summary(owner, a, "1850000.00", "1850000.00", "0.00");
        mvc.perform(json(post("/api/platform/invoices/" + inv3 + "/cancel"), sales, "{\"reason\":\"xato\"}")).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/platform/invoices/" + inv3 + "/cancel"), accountant, "{\"reason\":\"tarif oʻzgaradi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.remaining").value("0.00"))
                .andExpect(jsonPath("$.cancelReason").value("tarif oʻzgaradi"));
        mvc.perform(json(post("/api/platform/invoices/" + inv3 + "/cancel"), accountant, "{\"reason\":\"yana\"}")).andExpect(status().isConflict());
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), owner, payment("10", today, inv3))).andExpect(status().isNotFound());
        summary(owner, a, "650000.00", "650000.00", "0.00");

        // parallel: 4 × 200 000 — 2-hisob-faktura aynan 650 000,00 ga yopiladi, 150 000,00 avans; hech biri yiqilmaydi
        ExecutorService pool = TestTenants.pool(4);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String body = payment("200000", today, null);
                fs.add(pool.submit(() -> mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), accountant, body))
                        .andReturn().getResponse().getStatus()));
            }
            for (var f : fs) {
                assertThat(f.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdown();
        }
        summary(owner, a, "-150000.00", "0.00", "150000.00");
        assertThat(jdbc.sql("SELECT sum(amount) FROM platform.billing_allocation WHERE invoice_id = :i").param("i", inv2)
                .query(BigDecimal.class).single()).isEqualByComparingTo("1200000.00");

        // parallel raqamlash: uch kompaniyaga bir vaqtda — raqamlar takrorlanmaydi
        long b = company(owner, "Billing B");
        long c = company(owner, "Billing C");
        List<String> numbers = new ArrayList<>();
        ExecutorService pool2 = TestTenants.pool(3);
        try {
            List<Future<String>> fs = new ArrayList<>();
            for (long[] job : new long[][] {{a, 3}, {b, 0}, {c, 0}}) {
                String body = invoice(p1.plusMonths(job[1]));
                fs.add(pool2.submit(() -> {
                    MvcResult r = mvc.perform(json(post("/api/platform/companies/" + job[0] + "/invoices"), owner, body)).andReturn();
                    assertThat(r.getResponse().getStatus()).isEqualTo(200);
                    return JsonPath.read(r.getResponse().getContentAsString(), "$.number");
                }));
            }
            for (var f : fs) {
                numbers.add(f.get());
            }
        } finally {
            pool2.shutdown();
        }
        assertThat(new HashSet<>(numbers)).hasSize(3);
        // A: avans 150 000,00 yangi hisob-fakturadan ayrildi
        summary(owner, a, "1050000.00", "1050000.00", "0.00");

        // jurnal oʻzgarmaydi va oʻchirilmaydi
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.billing_invoice SET amount = 1 WHERE id = :i").param("i", inv1).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.billing_ledger WHERE company_id = :c").param("c", a).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.billing_allocation WHERE invoice_id = :i").param("i", inv2).update())
                .hasStackTraceContaining("faqat qoʻshiladi");

        // audit: kim va nima
        assertThat(count(a, "platform.paymentManual")).isEqualTo(6);
        assertThat(count(a, "platform.invoiceCreate")).isEqualTo(4);
        assertThat(count(a, "platform.invoiceCancel")).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.platform_audit au JOIN platform.account acc ON acc.id = au.account_id
                WHERE au.company_id = :c AND au.action = 'platform.paymentManual' AND acc.login = 'sa-bl-buxgalter'""")
                .param("c", a).query(Long.class).single()).isEqualTo(5);
    }

    /** Balans = jurnal yigʻindisi; doim balans = qarz − avans. */
    private void summary(Cookie who, long company, String balance, String debt, String advance) throws Exception {
        MvcResult r = mvc.perform(get("/api/platform/companies/" + company + "/billing").cookie(who))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(balance))
                .andExpect(jsonPath("$.debt").value(debt))
                .andExpect(jsonPath("$.advance").value(advance))
                .andReturn();
        assertThat(new BigDecimal(balance)).isEqualByComparingTo(new BigDecimal(debt).subtract(new BigDecimal(advance)));
        BigDecimal ledger = jdbc.sql("SELECT coalesce(sum(amount), 0) FROM platform.billing_ledger WHERE company_id = :c")
                .param("c", company).query(BigDecimal.class).single();
        assertThat(ledger).isEqualByComparingTo(balance);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
    }

    private long count(long company, String action) {
        return jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE company_id = :c AND action = :a")
                .param("c", company).param("a", action).query(Long.class).single();
    }

    private static String invoice(LocalDate periodStart) {
        return "{\"periodStart\":\"" + periodStart + "\",\"dueDate\":\"" + periodStart.plusMonths(1).minusDays(1) + "\",\"note\":\"sinov\"}";
    }

    private static String payment(String amount, LocalDate paidOn, Long invoiceId) {
        return "{\"amount\":\"" + amount + "\",\"method\":\"BANK\",\"paidOn\":\"" + paidOn + "\",\"reference\":\"PP-" + System.nanoTime()
                + "\"" + (invoiceId == null ? "" : ",\"invoiceId\":" + invoiceId) + "}";
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie who, String body) {
        return b.with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static long id(MvcResult r) throws Exception {
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private long company(Cookie owner, String name) throws Exception {
        String tin = String.valueOf(400000000L + (System.nanoTime() % 99999999L));
        MvcResult made = mvc.perform(json(post("/api/platform/companies"), owner,
                        "{\"name\":\"" + name + "\",\"tin\":\"" + tin + "\",\"industry\":\"PHARMA\",\"directorName\":\"Direktor\","
                                + "\"tariff\":\"BUSINESS\",\"trialDays\":14}"))
                .andExpect(status().isOk()).andReturn();
        return id(made);
    }

    /** Platforma xodimi: ERP hisobi (→ platform.account), rol (Egasi — sozlamadan), birinchi kirish (2FA ulash). */
    private Cookie staff(String login, String role) throws Exception {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
        if (role != null) {
            long accountId = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
            jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                    .param("a", accountId).param("r", role).update();
        }
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        String code = Totp.code(secret, Instant.now().getEpochSecond() / Totp.STEP_SECONDS);
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(ok);
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }
}
