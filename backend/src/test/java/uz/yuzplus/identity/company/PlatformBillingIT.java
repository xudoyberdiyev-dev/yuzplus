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
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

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

    @Autowired
    Clock clock;

    @Autowired
    PlatformBilling billing;

    @Autowired
    BillingDebtors debtors;

    @Autowired
    BillingAutoInvoices auto;

    @Autowired
    TransactionTemplate tx;

    /** Platforma xodimi bir marta 2FA ulaydi — sessiya testlar orasida qayta ishlatiladi. */
    private static final Map<String, Cookie> SESSIONS = new ConcurrentHashMap<>();

    @Test
    void invoicesPaymentsAdvanceAndParallel() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        long a = company(owner, "Billing A");
        LocalDate today = today();
        LocalDate p1 = today.withDayOfMonth(1);

        // ruxsatlar: Qoʻllab-quvvatlash — summalarni koʻrmaydi; Sotuv — koʻradi, yozmaydi
        mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(sales))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value("0.00")).andExpect(jsonPath("$.invoices").isEmpty());
        mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), sales, invoice(p1))).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), support, payment("100", today, null)))
                .andExpect(status().isForbidden());
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), sales, payment("100", today, null)))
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
        // kesishuvchi davr (boshqa kundan boshlanadi) — ham 409
        mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner, invoice(p1.plusDays(10)))).andExpect(status().isConflict());
        mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner, invoice(p1.minusDays(10)))).andExpect(status().isConflict());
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
        // sababsiz bekor qilib boʻlmaydi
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

    /**
     * SA3-4: kompaniya kartasidagi «Obuna va toʻlovlar» — server kompaniya boʻyicha filtrlaydi: boshqa kompaniyaning hisob-fakturasi va toʻlovi
     * chiqmaydi, boshqa kompaniyaning hisob-fakturasiga toʻlov yozilmaydi; avto-faktura holati — billing.view (Qoʻllab-quvvatlash — 403).
     */
    @Test
    void companyScopedBilling() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        long a = company(owner, "Billing Devor A");
        long b = company(owner, "Billing Devor B");
        LocalDate today = today();
        LocalDate p1 = today.withDayOfMonth(1);
        long invA = id(mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner, invoice(p1))).andExpect(status().isOk()).andReturn());
        long invB = id(mvc.perform(json(post("/api/platform/companies/" + b + "/invoices"), owner, invoice(p1))).andExpect(status().isOk()).andReturn());
        mvc.perform(json(post("/api/platform/companies/" + b + "/payments"), owner, payment("100000", today, invB))).andExpect(status().isOk());

        // A kartasi — faqat A ning hisob-fakturasi, toʻlovi yoʻq (B ning toʻlovi chiqmaydi)
        MvcResult ra = mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(sales)).andExpect(status().isOk()).andReturn();
        String bodyA = ra.getResponse().getContentAsString();
        List<Number> invoiceCompaniesA = JsonPath.read(bodyA, "$.invoices[*].companyId");
        List<Number> invoiceIdsA = JsonPath.read(bodyA, "$.invoices[*].id");
        List<Number> paymentsA = JsonPath.read(bodyA, "$.payments[*].id");
        assertThat(invoiceCompaniesA).extracting(Number::longValue).containsOnly(a);
        assertThat(invoiceIdsA).extracting(Number::longValue).containsExactly(invA);
        assertThat(paymentsA).isEmpty();
        // B kartasi — faqat B
        String bodyB = mvc.perform(get("/api/platform/companies/" + b + "/billing").cookie(owner)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Number> invoiceIdsB = JsonPath.read(bodyB, "$.invoices[*].id");
        List<Number> paymentCompaniesB = JsonPath.read(bodyB, "$.payments[*].companyId");
        assertThat(invoiceIdsB).extracting(Number::longValue).containsExactly(invB);
        assertThat(paymentCompaniesB).extracting(Number::longValue).containsExactly(b);

        // A nomidan B ning hisob-fakturasiga toʻlov — 404, hech narsa yozilmaydi
        mvc.perform(json(post("/api/platform/companies/" + a + "/payments"), owner, payment("50000", today, invB))).andExpect(status().isNotFound());
        summary(owner, a, "1200000.00", "1200000.00", "0.00");
        summary(owner, b, "1100000.00", "1100000.00", "0.00");

        // mavjud boʻlmagan kompaniya — 404; avto-faktura holati: Sotuv — koʻradi, Qoʻllab-quvvatlash — 403
        mvc.perform(get("/api/platform/companies/999999999/billing").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/999999999/billing/auto-invoice").cookie(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/companies/" + a + "/billing/auto-invoice").cookie(sales)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").exists());
        mvc.perform(get("/api/platform/companies/" + a + "/billing/auto-invoice").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/companies/" + a + "/billing").cookie(support)).andExpect(status().isForbidden());
    }

    /**
     * Bekor qilish toʻlangan qismni qaytaradi: avansdan yopilgan va toʻgʻridan-toʻgʻri toʻlangan hisob-faktura — summa avansga qaytadi va
     * boshqa ochiq hisob-fakturaga yoziladi; boshqa kompaniyaning hisob-fakturasiga toʻlov — 404; limitdan oshish qatorlari.
     */
    @Test
    void cancelReturnsPaymentsToAdvance() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        long d = company(owner, "Billing D");
        long e = company(owner, "Billing E");
        LocalDate today = today();
        LocalDate p1 = today.withDayOfMonth(1).plusMonths(6);

        long inv1 = id(mvc.perform(json(post("/api/platform/companies/" + d + "/invoices"), accountant, invoice(p1)))
                .andExpect(status().isOk()).andReturn());
        // boshqa kompaniyaning hisob-fakturasi koʻrsatilsa — 404, hech narsa yozilmaydi
        mvc.perform(json(post("/api/platform/companies/" + e + "/payments"), accountant, payment("100", today, inv1)))
                .andExpect(status().isNotFound());
        summary(owner, e, "0.00", "0.00", "0.00");

        // 2 000 000: 1 200 000 — 1-hisob-fakturaga, 800 000 — avans → 2-hisob-faktura avansdan qisman yopiladi
        mvc.perform(json(post("/api/platform/companies/" + d + "/payments"), accountant, payment("2000000", today, inv1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unallocated").value("800000.00"));
        long inv2 = id(mvc.perform(json(post("/api/platform/companies/" + d + "/invoices"), accountant, invoice(p1.plusMonths(1))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paid").value("800000.00")).andReturn());
        summary(owner, d, "400000.00", "400000.00", "0.00");

        // avansdan yopilgan hisob-faktura bekor qilinadi → 800 000 avansga qaytadi (ochiq hisob-faktura yoʻq)
        mvc.perform(json(post("/api/platform/invoices/" + inv2 + "/cancel"), accountant, "{\"reason\":\"xato davr\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.paid").value("0.00"))
                .andExpect(jsonPath("$.remaining").value("0.00"));
        summary(owner, d, "-800000.00", "0.00", "800000.00");
        assertThat(jdbc.sql("SELECT count(*) FROM platform.billing_allocation WHERE invoice_id = :i AND reverses_id IS NOT NULL")
                .param("i", inv2).query(Long.class).single()).isEqualTo(1);

        // 3-hisob-faktura avansdan qisman yopiladi (400 000 qoladi) → 1-hisob-faktura (toʻgʻridan-toʻgʻri toʻlangan) bekor qilinadi
        long inv3 = id(mvc.perform(json(post("/api/platform/companies/" + d + "/invoices"), accountant, invoice(p1.plusMonths(2))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PARTIAL")).andReturn());
        summary(owner, d, "400000.00", "400000.00", "0.00");
        mvc.perform(json(post("/api/platform/invoices/" + inv1 + "/cancel"), owner, "{\"reason\":\"tarif xato\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        // qaytgan 1 200 000 dan 400 000 — 3-hisob-fakturaga, 800 000 — avans
        summary(owner, d, "-800000.00", "0.00", "800000.00");
        mvc.perform(get("/api/platform/companies/" + d + "/billing").cookie(owner))
                .andExpect(jsonPath("$.invoices[0].id").value(inv3))
                .andExpect(jsonPath("$.invoices[0].status").value("PAID"));
        // davr boʻshadi — shu davrga yangi hisob-faktura avansdan yopiladi
        mvc.perform(json(post("/api/platform/companies/" + d + "/invoices"), accountant, invoice(p1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paid").value("800000.00"));
        summary(owner, d, "400000.00", "400000.00", "0.00");
        assertThat(count(d, "platform.invoiceCancel")).isEqualTo(2);

        // bazadagi himoya (toʻgʻridan-toʻgʻri SQL): qayta qaytarish, bekor qilinmaganni qaytarish, boshqa kompaniya, summadan oshish
        long rev = jdbc.sql("SELECT id FROM platform.billing_allocation WHERE invoice_id = :i AND reverses_id IS NULL ORDER BY id LIMIT 1")
                .param("i", inv2).query(Long.class).single();
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount, reverses_id)
                SELECT payment_id, invoice_id, -amount, id FROM platform.billing_allocation WHERE id = :a""").param("a", rev).update())
                .hasStackTraceContaining("reverses_id");
        long open3 = jdbc.sql("SELECT id FROM platform.billing_allocation WHERE invoice_id = :i ORDER BY id LIMIT 1")
                .param("i", inv3).query(Long.class).single();
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount, reverses_id)
                SELECT payment_id, invoice_id, -amount, id FROM platform.billing_allocation WHERE id = :a""").param("a", open3).update())
                .hasStackTraceContaining("faqat bekor qilingan");
        long ePayment = id(mvc.perform(json(post("/api/platform/companies/" + e + "/payments"), accountant, payment("500", today, null)))
                .andExpect(status().isOk()).andReturn());
        long dOpen = jdbc.sql("""
                SELECT i.id FROM platform.billing_invoice i WHERE i.company_id = :c
                  AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)
                ORDER BY i.id DESC LIMIT 1""").param("c", d).query(Long.class).single();
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount) VALUES (:p, :i, 1)")
                .param("p", ePayment).param("i", dOpen).update()).hasStackTraceContaining("turli kompaniyaniki");
        long dPayment = jdbc.sql("SELECT id FROM platform.billing_payment WHERE company_id = :c ORDER BY id LIMIT 1").param("c", d)
                .query(Long.class).single();
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount) VALUES (:p, :i, 1000000)")
                .param("p", dPayment).param("i", dOpen).update()).hasStackTraceContaining("summasidan oshdi");
        // jurnal: boshqa kompaniya nomiga / boshqa summa bilan — yoʻq; qatorlarsiz hisob-faktura — yoʻq (tranzaksiya oxirida)
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO platform.billing_ledger (company_id, kind, payment_id, amount) VALUES (:c, 'PAYMENT', :p, -500)")
                .param("c", d).param("p", ePayment).update()).hasStackTraceContaining("kompaniya hujjat kompaniyasiga mos emas");
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO platform.billing_ledger (company_id, kind, invoice_id, amount) VALUES (:c, 'INVOICE_CANCEL', :i, -1)")
                .param("c", d).param("i", dOpen).update()).hasStackTraceContaining("bekor qilinmagan");
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO platform.billing_invoice (number, company_id, tariff_id, period_start, period_end, due_date, amount)
                VALUES ('HF-2001-0001', :c, 2, DATE '2001-01-01', DATE '2001-01-31', DATE '2001-01-31', 5)""").param("c", d).update())
                .hasStackTraceContaining("qatorlar yigʻindisiga teng emas");
        summary(owner, d, "400000.00", "400000.00", "0.00");
        summary(owner, e, "-500.00", "0.00", "500.00");
    }

    /** Kompaniyalar eksporti: nomi va toʻlov holati boʻyicha — sarlavhasiz qatorlar soni. */
    private int exportRows(Cookie who, String q, String payment) throws Exception {
        var req = get("/api/platform/companies/export").param("q", q).cookie(who);
        if (payment != null) {
            req = req.param("payment", payment);
        }
        MvcResult res = mvc.perform(req).andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(res.getResponse().getContentAsByteArray()))) {
            return wb.getSheetAt(0).getLastRowNum();
        }
    }

    /** Limitdan oshish: faol filiallar (kompaniya «xona»sidan) va faol aʼzoliklar tarif limitidan koʻp — alohida qatorlar. */
    @Test
    void extraBranchAndUserLines() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        long f = company(owner, "Billing F");
        // arxivdagi sinov tarifi (tariflar roʻyxati testlariga taʼsir qilmaydi)
        jdbc.sql("""
                INSERT INTO platform.tariff (id, code, name, price, max_branches, max_users, max_warehouses, extra_branch_price, extra_user_price,
                                             status, sort_order)
                VALUES (90, 'SINOV_BL', 'Sinov', 100000.00, 1, 1, 1, 250000.00, 150000.00, 'ARCHIVED', 99) ON CONFLICT DO NOTHING""").update();
        jdbc.sql("UPDATE platform.company SET tariff_id = 90 WHERE id = :c").param("c", f).update();
        String schema = jdbc.sql("SELECT schema_name FROM platform.company WHERE id = :c").param("c", f).query(String.class).single();
        for (String code : List.of("BLB", "BLC")) {
            jdbc.sql("INSERT INTO " + schema + ".branch (company_id, code, name, legal_name, tin) SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM "
                    + schema + ".company ORDER BY id LIMIT 1")
                    .param("c", code).param("t", String.valueOf(500_000_000L + (System.nanoTime() % 99_999_999L))).update();
        }
        int emp = 900_001;
        for (String login : List.of("sa-bl-a1", "sa-bl-a2")) {
            long account = jdbc.sql("INSERT INTO platform.account (login, password_hash) VALUES (:l, 'x') RETURNING id").param("l", login)
                    .query(Long.class).single();
            jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, :e) ON CONFLICT DO NOTHING")
                    .param("a", account).param("c", f).param("e", emp++).update();
        }
        long branches = jdbc.sql("SELECT count(*) FROM " + schema + ".branch WHERE active").query(Long.class).single();
        long users = jdbc.sql("SELECT count(*) FROM platform.membership WHERE company_id = :c AND status = 'ACTIVE'").param("c", f)
                .query(Long.class).single();
        assertThat(branches).isGreaterThan(1);
        assertThat(users).isGreaterThan(1);
        BigDecimal total = new BigDecimal("100000.00").add(new BigDecimal("250000.00").multiply(BigDecimal.valueOf(branches - 1)))
                .add(new BigDecimal("150000.00").multiply(BigDecimal.valueOf(users - 1)));
        MvcResult r = mvc.perform(json(post("/api/platform/companies/" + f + "/invoices"), owner, invoice(today().withDayOfMonth(1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(3))
                .andExpect(jsonPath("$.lines[0].kind").value("TARIFF"))
                .andExpect(jsonPath("$.lines[1].kind").value("EXTRA_BRANCH"))
                .andExpect(jsonPath("$.lines[1].qty").value(branches - 1))
                .andExpect(jsonPath("$.lines[1].unitPrice").value("250000.00"))
                .andExpect(jsonPath("$.lines[2].kind").value("EXTRA_USER"))
                .andExpect(jsonPath("$.lines[2].qty").value(users - 1))
                .andExpect(jsonPath("$.lines[2].amount").value(new BigDecimal("150000.00").multiply(BigDecimal.valueOf(users - 1)).toPlainString()))
                .andReturn();
        assertThat(new BigDecimal(JsonPath.<String>read(r.getResponse().getContentAsString(), "$.amount"))).isEqualByComparingTo(total);
    }

    /** Yilning birinchi raqami (hisoblagich qatori yoʻq) uchun parallel poyga — takrorlanmaydi; 999 999 dan keyin — 409. */
    @Test
    void numberingRaceAndLimit() throws Exception {
        int year = jdbc.sql("""
                SELECT min(y) FROM generate_series(2050, 2099) y WHERE NOT EXISTS (SELECT 1 FROM platform.billing_number n WHERE n.year = y)""")
                .query(Integer.class).single();
        List<String> numbers = new ArrayList<>();
        ExecutorService pool = TestTenants.pool(8);
        try {
            List<Future<String>> fs = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                fs.add(pool.submit(() -> TenantContext.callPlatform(() -> billing.nextNumber(year))));
            }
            for (var f : fs) {
                numbers.add(f.get());
            }
        } finally {
            pool.shutdown();
        }
        assertThat(new HashSet<>(numbers)).hasSize(8).contains("HF-" + year + "-0001", "HF-" + year + "-0008");
        jdbc.sql("UPDATE platform.billing_number SET last = 999998 WHERE year = :y").param("y", year).update();
        assertThat(TenantContext.callPlatform(() -> billing.nextNumber(year))).isEqualTo("HF-" + year + "-999999");
        assertThatThrownBy(() -> TenantContext.callPlatform(() -> billing.nextNumber(year)))
                .isInstanceOfSatisfying(YuzplusException.class, ex -> assertThat(ex.getMessage()).contains("billing.numberExhausted"));
    }

    /**
     * SA3-2: 13 kun — faol, 14 kun — toʻxtatilgan (parallel 4 marta ishga tushsa ham bitta yozuv va bitta audit), toʻlangan — toʻxtatilmaydi,
     * qoʻlda qayta yoqilsa — shu hisob-faktura uchun qayta toʻxtatilmaydi; qarzdorlar roʻyxati (bosqich, kechikish, toʻxtatish sanasi) va ruxsatlar.
     */
    @Test
    void debtorsAndAutoSuspend() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        LocalDate today = today();
        LocalDate p1 = today.withDayOfMonth(1);
        LocalDate due = p1.plusMonths(1).minusDays(1);

        long d = company(owner, "Qarzdor D");
        long inv = id(mvc.perform(json(post("/api/platform/companies/" + d + "/invoices"), accountant, invoice(p1)))
                .andExpect(status().isOk()).andReturn());
        assertThat(debtor(due, d)).isNull(); // muddat kuni — hali qarzdor emas
        assertThat(debtor(due.plusDays(1), d).stage()).isEqualTo("PAYMENT_AWAITED");
        BillingDebtors.BillingDebtor warn = debtor(due.plusDays(12), d);
        assertThat(warn.stage()).isEqualTo("WARNING");
        assertThat(warn.daysOverdue()).isEqualTo(12);
        assertThat(warn.suspendOn()).isEqualTo(due.plusDays(14));
        assertThat(warn.debt()).isEqualTo("1200000.00");
        assertThat(warn.overdueDebt()).isEqualTo("1200000.00");
        assertThat(warn.oldestInvoiceId()).isEqualTo(inv);
        assertThat(warn.autoSuspendedAt()).isNull();

        // 13 kun — faol
        assertThat(debtors.suspendIfDue(d, due.plusDays(13))).isFalse();
        assertThat(debtors.candidates(due.plusDays(13))).doesNotContain(d);
        assertThat(companyStatus(d)).isEqualTo("TRIAL");
        // 14 kun — toʻxtatiladi: parallel 4 ta ishga tushish → bittasi toʻxtatadi, bitta yozuv, bitta audit
        assertThat(debtors.candidates(due.plusDays(14))).contains(d);
        ExecutorService pool = TestTenants.pool(4);
        int suspended = 0;
        try {
            List<Future<Boolean>> fs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(pool.submit(() -> debtors.suspendIfDue(d, due.plusDays(14))));
            }
            for (var f : fs) {
                suspended += f.get() ? 1 : 0;
            }
        } finally {
            pool.shutdown();
        }
        assertThat(suspended).isEqualTo(1);
        assertThat(debtors.suspendIfDue(d, due.plusDays(15))).isFalse();
        assertThat(companyStatus(d)).isEqualTo("SUSPENDED");
        assertThat(count(d, "platform.autoSuspend")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.billing_auto_suspend WHERE company_id = :c").param("c", d).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT details->>'invoice' || '|' || (details->>'daysOverdue') || '|' || (details->>'debt') || '|' || coalesce(account_id::text, '-')
                FROM platform.platform_audit WHERE company_id = :c AND action = 'platform.autoSuspend'""").param("c", d).query(String.class).single())
                .endsWith("|14|1200000.00|-");
        BillingDebtors.BillingDebtor stopped = debtor(due.plusDays(14), d);
        assertThat(stopped.stage()).isEqualTo("SUSPENDED");
        assertThat(stopped.autoSuspendedAt()).isNotNull();
        // jurnal: yozuv oʻzgarmaydi
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.billing_auto_suspend SET debt = 1 WHERE company_id = :c").param("c", d).update())
                .hasStackTraceContaining("faqat qoʻshiladi");

        // qoʻlda qayta yoqildi (qarz toʻlanmagan) — shu hisob-faktura uchun qayta toʻxtatilmaydi; roʻyxat vazifa bilan bir xil:
        // yangi sabab yoʻq — toʻxtatish sanasi yoʻq, bosqich «Toʻlov kutilmoqda» (ogohlantirish/SUSPEND_DUE emas)
        mvc.perform(json(post("/api/platform/companies/" + d + "/status"), owner, "{\"status\":\"ACTIVE\",\"reason\":\"vaʼda berdi\"}"))
                .andExpect(status().isOk());
        assertThat(debtors.suspendIfDue(d, due.plusDays(20))).isFalse();
        assertThat(companyStatus(d)).isEqualTo("ACTIVE");
        BillingDebtors.BillingDebtor again = debtor(due.plusDays(20), d);
        assertThat(again.stage()).isEqualTo("PAYMENT_AWAITED");
        assertThat(again.suspendOn()).isNull();
        assertThat(again.daysOverdue()).isEqualTo(20);

        // toʻlangan — toʻxtatilmaydi va qarzdorlarda yoʻq
        long e = company(owner, "Qarzdor E");
        long invE = id(mvc.perform(json(post("/api/platform/companies/" + e + "/invoices"), accountant, invoice(p1))).andReturn());
        mvc.perform(json(post("/api/platform/companies/" + e + "/payments"), accountant, payment("1200000", today, invE)))
                .andExpect(status().isOk());
        assertThat(debtors.suspendIfDue(e, due.plusDays(30))).isFalse();
        assertThat(debtor(due.plusDays(30), e)).isNull();
        assertThat(companyStatus(e)).isEqualTo("TRIAL");

        // API (bugungi sana): 35 kun oldin muddati oʻtgan — roʻyxatda; Sotuv koʻradi, Qoʻllab-quvvatlash — 403
        long f = company(owner, "Qarzdor F");
        LocalDate fStart = today.minusDays(45);
        mvc.perform(json(post("/api/platform/companies/" + f + "/invoices"), accountant,
                "{\"periodStart\":\"" + fStart + "\",\"dueDate\":\"" + fStart.plusDays(10) + "\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/platform/billing/debtors").cookie(support)).andExpect(status().isForbidden());
        MvcResult list = mvc.perform(get("/api/platform/billing/debtors").cookie(sales))
                .andExpect(status().isOk()).andExpect(jsonPath("$.today").value(today.toString())).andReturn();
        List<Map<String, Object>> rows = JsonPath.read(list.getResponse().getContentAsString(), "$.debtors[?(@.companyId == " + f + ")]");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("daysOverdue", 35).containsEntry("stage", "SUSPEND_DUE")
                .containsEntry("suspendOn", fStart.plusDays(24).toString()).containsEntry("debt", "1200000.00");
        // roʻyxatda «Toʻlov kutilmoqda» belgisi: F — 35 kun, toʻlangan E — null
        String companies = mvc.perform(get("/api/platform/companies").cookie(sales)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(JsonPath.<List<Object>>read(companies, "$.companies[?(@.id == " + f + ")].paymentOverdueDays")).containsExactly(35);
        assertThat(JsonPath.<List<Object>>read(companies, "$.companies[?(@.id == " + e + ")].paymentOverdueDays")).containsExactly((Object) null);
        // billing.view yoʻq (Qoʻllab-quvvatlash) — belgi koʻrinmaydi
        String supportList = mvc.perform(get("/api/platform/companies").cookie(support)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(JsonPath.<List<Object>>read(supportList, "$.companies[?(@.id == " + f + ")].paymentOverdueDays"))
                .containsExactly((Object) null);
        // SA-KARKAS: Excel eksport tablar bilan bir xil — payment=OVERDUE («Toʻlov kutilmoqda») / CURRENT («Faol»: kechikmaganlar)
        assertThat(exportRows(owner, "Qarzdor F", "OVERDUE")).isEqualTo(1);
        assertThat(exportRows(owner, "Qarzdor F", "CURRENT")).isZero();
        assertThat(exportRows(owner, "Qarzdor E", "OVERDUE")).isZero();
        assertThat(exportRows(owner, "Qarzdor E", "CURRENT")).isEqualTo(1);
        assertThat(exportRows(owner, "Qarzdor F", null)).isEqualTo(1);
        // rejali vazifa standart oʻchiq (yuzplus.billing.auto-suspend.enabled=false): daily() hech narsa qilmaydi
        debtors.daily();
        assertThat(companyStatus(f)).isEqualTo("TRIAL");
        assertThat(count(f, "platform.autoSuspend")).isZero();
        // kunlik vazifa (bugun): F toʻxtatiladi; ikkinchi ishga tushish — yangi audit yoʻq
        debtors.run(today);
        debtors.run(today);
        assertThat(companyStatus(f)).isEqualTo("SUSPENDED");
        assertThat(count(f, "platform.autoSuspend")).isEqualTo(1);
    }

    /**
     * SA3-2 tekshiruv №3: qoʻlda qayta yoqilgan kompaniya boshqa (ikkinchi) muddati oʻtgan hisob-faktura sababli darhol qayta toʻxtatilmaydi —
     * imtiyoz bugun + 14 kun; qarzdorlarda toʻxtatish sanasi = imtiyoz, ogohlantirish 2 kun oldin; imtiyoz tugagach — toʻxtatiladi.
     */
    @Test
    void reactivationGrace() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        LocalDate today = today();
        long h = company(owner, "Qarzdor H");
        LocalDate a = today.minusDays(75);
        LocalDate b = a.plusMonths(1);
        mvc.perform(json(post("/api/platform/companies/" + h + "/invoices"), accountant,
                "{\"periodStart\":\"" + a + "\",\"dueDate\":\"" + a.plusDays(10) + "\"}")).andExpect(status().isOk());
        mvc.perform(json(post("/api/platform/companies/" + h + "/invoices"), accountant,
                "{\"periodStart\":\"" + b + "\",\"dueDate\":\"" + b.plusDays(10) + "\"}")).andExpect(status().isOk());
        assertThat(b.plusDays(10 + 14)).isBefore(today); // ikkalasi ham 14 kundan oshib ketgan
        assertThat(debtors.suspendIfDue(h, today)).isTrue();
        assertThat(companyStatus(h)).isEqualTo("SUSPENDED");

        mvc.perform(json(post("/api/platform/companies/" + h + "/status"), owner, "{\"status\":\"ACTIVE\",\"reason\":\"toʻlov vaʼdasi\"}"))
                .andExpect(status().isOk());
        LocalDate grace = today.plusDays(BillingDebtors.SUSPEND_GRACE_DAYS);
        assertThat(jdbc.sql("SELECT billing_suspend_not_before FROM platform.company WHERE id = :c").param("c", h).query(LocalDate.class).single())
                .isEqualTo(grace);
        // ikkinchi hisob-faktura (avval sabab boʻlmagan) ham muddati oʻtgan — lekin imtiyoz ichida toʻxtatilmaydi
        assertThat(debtors.candidates(today)).doesNotContain(h);
        assertThat(debtors.suspendIfDue(h, today)).isFalse();
        assertThat(debtors.suspendIfDue(h, grace.minusDays(1))).isFalse();
        assertThat(companyStatus(h)).isEqualTo("ACTIVE");
        BillingDebtors.BillingDebtor d = debtor(today, h);
        assertThat(d.suspendOn()).isEqualTo(grace);
        assertThat(d.stage()).isEqualTo("PAYMENT_AWAITED");
        assertThat(debtor(grace.minusDays(2), h).stage()).isEqualTo("WARNING");
        // takroriy «yoqish» (ACTIVE → ACTIVE) imtiyozni uzaytirmaydi
        mvc.perform(json(post("/api/platform/companies/" + h + "/status"), owner, "{\"status\":\"ACTIVE\"}")).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT billing_suspend_not_before FROM platform.company WHERE id = :c").param("c", h).query(LocalDate.class).single())
                .isEqualTo(grace);
        // imtiyoz tugadi — ikkinchi hisob-faktura sababli toʻxtatiladi
        assertThat(debtors.candidates(grace)).contains(h);
        assertThat(debtors.suspendIfDue(h, grace)).isTrue();
        assertThat(companyStatus(h)).isEqualTo("SUSPENDED");
        assertThat(count(h, "platform.autoSuspend")).isEqualTo(2);
    }

    /** SA3-2 poyga: toʻlov tranzaksiyasi ochiq turganda avto-toʻxtatish kutadi va toʻlovni koʻrib, toʻxtatmaydi. */
    @Test
    void autoSuspendWaitsForPayment() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        LocalDate today = today();
        LocalDate p1 = today.withDayOfMonth(1);
        LocalDate due = p1.plusMonths(1).minusDays(1);
        long g = company(owner, "Qarzdor G");
        mvc.perform(json(post("/api/platform/companies/" + g + "/invoices"), owner, invoice(p1))).andExpect(status().isOk());
        CountDownLatch paid = new CountDownLatch(1);
        ExecutorService pool = TestTenants.pool(2);
        try {
            Future<?> payment = pool.submit(() -> TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
                billing.pay(g, "1200000", PlatformBilling.PaymentMethod.BANK, today, null, null, null, null, null);
                paid.countDown();
                try {
                    Thread.sleep(1500); // tranzaksiya (va kompaniya qulfi) ochiq
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            })));
            assertThat(paid.await(30, TimeUnit.SECONDS)).isTrue();
            long started = System.nanoTime();
            Future<Boolean> suspend = pool.submit(() -> debtors.suspendIfDue(g, due.plusDays(14)));
            assertThat(suspend.get(30, TimeUnit.SECONDS)).isFalse();
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isGreaterThanOrEqualTo(500);
            payment.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdown();
        }
        assertThat(companyStatus(g)).isEqualTo("TRIAL");
        assertThat(count(g, "platform.autoSuspend")).isZero();
    }

    /**
     * SA3-2: toʻlovni qaytarish — avansdan; avans yetmasa taqsimot teskari yozuv bilan qaytariladi va qolgani qayta taqsimlanadi; toʻlovdan
     * ortiq — 409; ikki parallel qaytarish toʻlovdan oshmaydi; doim balans = qarz − avans; ruxsat — faqat billing.manage; yozuv oʻzgarmaydi.
     */
    @Test
    void refunds() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        LocalDate today = today();
        long r = company(owner, "Qaytarish R");
        long inv = id(mvc.perform(json(post("/api/platform/companies/" + r + "/invoices"), accountant, invoice(today.withDayOfMonth(1))))
                .andExpect(status().isOk()).andReturn());
        long pay = id(mvc.perform(json(post("/api/platform/companies/" + r + "/payments"), accountant, payment("1500000", today, inv)))
                .andExpect(status().isOk()).andReturn());
        summary(owner, r, "-300000.00", "0.00", "300000.00");
        String url = "/api/platform/payments/" + pay + "/refund";

        mvc.perform(json(post(url), sales, refund("100", "xato"))).andExpect(status().isForbidden());
        mvc.perform(json(post(url), accountant, refund("100", " "))).andExpect(status().isBadRequest());
        mvc.perform(json(post(url), accountant, refund("0", "xato"))).andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/platform/payments/99999999/refund"), accountant, refund("100", "xato"))).andExpect(status().isNotFound());

        // avansdan: taqsimot oʻzgarmaydi
        mvc.perform(json(post(url), accountant, refund("200000", "ortiqcha oʻtkazma")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.refunded").value("200000.00"))
                .andExpect(jsonPath("$.payment.unallocated").value("100000.00"))
                .andExpect(jsonPath("$.payment.allocated").value("1200000.00"))
                .andExpect(jsonPath("$.payment.refunds[0].reason").value("ortiqcha oʻtkazma"))
                .andExpect(jsonPath("$.payment.refunds[0].createdBy").value("sa-bl-buxgalter"))
                .andExpect(jsonPath("$.reopenedInvoices").isEmpty())
                .andExpect(jsonPath("$.warning").doesNotExist());
        summary(owner, r, "-100000.00", "0.00", "100000.00");

        // avans yetmaydi: taqsimot teskari yozuv bilan qaytadi, qolgan 700 000 qayta yoziladi → hisob-faktura qisman, qarz 500 000;
        // toʻlangan hisob-faktura qayta ochildi — ogohlantirish (soʻrov tilida) va 14 kunlik avto-toʻxtatish imtiyozi
        String number = jdbc.sql("SELECT number FROM platform.billing_invoice WHERE id = :i").param("i", inv).query(String.class).single();
        MvcResult reopened = mvc.perform(json(post(url), owner, refund("600000", "shartnoma qisqardi")).cookie(new Cookie("YUZPLUS_LOCALE", "ru")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.refunded").value("800000.00"))
                .andExpect(jsonPath("$.payment.allocated").value("700000.00"))
                .andExpect(jsonPath("$.payment.unallocated").value("0.00"))
                .andExpect(jsonPath("$.reopenedInvoices[0].id").value(inv))
                .andExpect(jsonPath("$.reopenedInvoices[0].number").value(number))
                .andExpect(jsonPath("$.reopenedInvoices[0].remaining").value("500000.00"))
                .andExpect(jsonPath("$.reopenedInvoices[0].daysOverdue").value(0))
                .andExpect(jsonPath("$.suspendNotBefore").value(today.plusDays(14).toString()))
                .andReturn();
        String warning = JsonPath.read(reopened.getResponse().getContentAsString(), "$.warning");
        assertThat(warning).contains(number).contains("Возврат");
        assertThat(jdbc.sql("SELECT details->>'reopened' FROM platform.platform_audit WHERE company_id = :c AND action = 'platform.paymentRefund' "
                + "AND details->>'reopened' IS NOT NULL").param("c", r).query(String.class).single()).contains(number);
        summary(owner, r, "500000.00", "500000.00", "0.00");
        mvc.perform(get("/api/platform/companies/" + r + "/billing").cookie(owner))
                .andExpect(jsonPath("$.invoices[0].status").value("PARTIAL"))
                .andExpect(jsonPath("$.invoices[0].remaining").value("500000.00"));
        assertThat(jdbc.sql("SELECT count(*) FROM platform.billing_allocation WHERE payment_id = :p AND refund_id IS NOT NULL")
                .param("p", pay).query(Long.class).single()).isEqualTo(1);

        // toʻlovdan ortiq — 409
        mvc.perform(json(post(url), accountant, refund("800000", "xato"))).andExpect(status().isConflict());

        // parallel: 2 × 400 000 (qolgan 700 000) — bittasi oʻtadi, ikkinchisi 409
        ExecutorService pool = TestTenants.pool(2);
        List<Integer> codes = new ArrayList<>();
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                fs.add(pool.submit(() -> mvc.perform(json(post(url), accountant, refund("400000", "parallel")))
                        .andReturn().getResponse().getStatus()));
            }
            for (var f : fs) {
                codes.add(f.get());
            }
        } finally {
            pool.shutdown();
        }
        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        summary(owner, r, "900000.00", "900000.00", "0.00");
        assertThat(count(r, "platform.paymentRefund")).isEqualTo(3);
        assertThat(jdbc.sql("SELECT sum(amount) FROM platform.billing_ledger WHERE company_id = :c AND kind = 'REFUND'").param("c", r)
                .query(BigDecimal.class).single()).isEqualByComparingTo("1200000.00");
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.billing_refund SET amount = 1 WHERE company_id = :c").param("c", r).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
    }

    /**
     * SA3-2 tekshiruv №4 + №3: eski (muddati 30 kun oldin oʻtgan, toʻlangan) hisob-fakturani qaytarish qayta ochsa — javobda roʻyxat
     * (kechikish kuni) va ogohlantirish (oʻzbekcha); ertasi kecha avtomatik toʻxtatilmaydi (imtiyoz bugun + 14), imtiyozdan keyin — ha.
     */
    @Test
    void refundReopensOldInvoiceWithGrace() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        LocalDate today = today();
        long q = company(owner, "Qaytarish Q");
        LocalDate ps = today.minusDays(40);
        long inv = id(mvc.perform(json(post("/api/platform/companies/" + q + "/invoices"), accountant,
                "{\"periodStart\":\"" + ps + "\",\"dueDate\":\"" + ps.plusDays(10) + "\"}")).andExpect(status().isOk()).andReturn());
        long pay = id(mvc.perform(json(post("/api/platform/companies/" + q + "/payments"), accountant, payment("1200000", today, inv)))
                .andExpect(status().isOk()).andReturn());
        assertThat(debtors.candidates(today)).doesNotContain(q);
        mvc.perform(json(post("/api/platform/payments/" + pay + "/refund"), accountant, refund("1200000", "bank qaytardi")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reopenedInvoices[0].id").value(inv))
                .andExpect(jsonPath("$.reopenedInvoices[0].remaining").value("1200000.00"))
                .andExpect(jsonPath("$.reopenedInvoices[0].daysOverdue").value(30))
                .andExpect(jsonPath("$.suspendNotBefore").value(today.plusDays(14).toString()))
                .andExpect(jsonPath("$.warning").value(org.hamcrest.Matchers.containsString("qayta ochdi")));
        summary(owner, q, "1200000.00", "1200000.00", "0.00");
        assertThat(debtors.candidates(today.plusDays(1))).doesNotContain(q);
        assertThat(debtors.suspendIfDue(q, today.plusDays(1))).isFalse();
        assertThat(debtor(today.plusDays(1), q).suspendOn()).isEqualTo(today.plusDays(14));
        assertThat(debtors.suspendIfDue(q, today.plusDays(14))).isTrue();
        assertThat(companyStatus(q)).isEqualTo("SUSPENDED");
    }

    /** SA3-3: umumiy koʻrinish — KPI, davr ichidagi roʻyxatlar, kompaniya nomlari; Sotuv koʻradi, Qoʻllab-quvvatlash — 403; notoʻgʻri davr — 400. */
    @Test
    void overview() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        LocalDate today = today();
        long o = company(owner, "Umumiy O");
        long inv = id(mvc.perform(json(post("/api/platform/companies/" + o + "/invoices"), owner, invoice(today.withDayOfMonth(1))))
                .andExpect(status().isOk()).andReturn());
        mvc.perform(json(post("/api/platform/companies/" + o + "/payments"), owner, payment("1500000", today, inv))).andExpect(status().isOk());
        mvc.perform(get("/api/platform/billing/overview").cookie(support)).andExpect(status().isForbidden());
        MvcResult r = mvc.perform(get("/api/platform/billing/overview").cookie(sales)).andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value(today.withDayOfMonth(1).toString()))
                .andExpect(jsonPath("$.to").value(today.withDayOfMonth(today.lengthOfMonth()).toString()))
                .andReturn();
        String body = r.getResponse().getContentAsString();
        assertThat(JsonPath.<List<Object>>read(body, "$.invoices[?(@.id == " + inv + ")].status")).containsExactly("PAID");
        assertThat(JsonPath.<List<Object>>read(body, "$.payments[?(@.companyId == " + o + ")].unallocated")).containsExactly("300000.00");
        assertThat(JsonPath.<List<Object>>read(body, "$.companies[?(@.id == " + o + ")].name")).containsExactly("Umumiy O");
        assertThat(new BigDecimal(JsonPath.<String>read(body, "$.received"))).isGreaterThanOrEqualTo(new BigDecimal("1500000"));
        assertThat(new BigDecimal(JsonPath.<String>read(body, "$.advance"))).isGreaterThanOrEqualTo(new BigDecimal("300000"));
        mvc.perform(get("/api/platform/billing/overview?from=" + today + "&to=" + today.minusDays(1)).cookie(sales))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/platform/billing/overview?from=" + today.minusYears(2)).cookie(sales)).andExpect(status().isOk())
                .andExpect(jsonPath("$.to").value(today.minusYears(2).plusMonths(1).minusDays(1).toString()));
    }

    /** SA3-3: Excel eksport — ikki varaq (toʻlovlar, hisob-fakturalar), davr boʻyicha; Sotuv yuklaydi, Qoʻllab-quvvatlash — 403; audit. */
    @Test
    void export() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        LocalDate today = today();
        LocalDate start = today.withDayOfMonth(1);
        long e = company(owner, "Eksport E");
        long inv = id(mvc.perform(json(post("/api/platform/companies/" + e + "/invoices"), owner, invoice(start)))
                .andExpect(status().isOk()).andReturn());
        String number = JsonPath.read(mvc.perform(get("/api/platform/companies/" + e + "/billing").cookie(owner)).andReturn().getResponse()
                .getContentAsString(), "$.invoices[0].number");
        mvc.perform(json(post("/api/platform/companies/" + e + "/payments"), owner, payment("700000.50", today, inv))).andExpect(status().isOk());
        String range = "?from=" + start + "&to=" + start.plusMonths(1).minusDays(1);
        mvc.perform(get("/api/platform/billing/export" + range).cookie(support)).andExpect(status().isForbidden());
        long before = jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.billingExport'").query(Long.class).single();
        MvcResult xlsx = mvc.perform(get("/api/platform/billing/export" + range).cookie(sales)).andExpect(status().isOk()).andReturn();
        assertThat(xlsx.getResponse().getHeader("Content-Disposition")).contains(".xlsx");
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx.getResponse().getContentAsByteArray()))) {
            var pays = wb.getSheet("Toʻlovlar");
            assertThat(pays.getRow(0).getCell(2).getStringCellValue()).isEqualTo("Kompaniya");
            org.apache.poi.ss.usermodel.Row p = null;
            for (int i = 1; i <= pays.getLastRowNum(); i++) {
                if ("Eksport E".equals(pays.getRow(i).getCell(2).getStringCellValue())) {
                    p = pays.getRow(i);
                }
            }
            assertThat(p).isNotNull();
            assertThat(BigDecimal.valueOf(p.getCell(3).getNumericCellValue()).setScale(2, java.math.RoundingMode.HALF_UP))
                    .isEqualByComparingTo("700000.50");
            assertThat(p.getCell(7).getStringCellValue()).isEqualTo("Bank oʻtkazmasi");
            assertThat(p.getCell(9).getStringCellValue()).isEqualTo(number);
            var invs = wb.getSheet("Hisob-fakturalar");
            org.apache.poi.ss.usermodel.Row h = null;
            for (int i = 1; i <= invs.getLastRowNum(); i++) {
                if (number.equals(invs.getRow(i).getCell(0).getStringCellValue())) {
                    h = invs.getRow(i);
                }
            }
            assertThat(h).isNotNull();
            assertThat(h.getCell(1).getStringCellValue()).isEqualTo("Eksport E");
            assertThat(h.getCell(9).getStringCellValue()).isEqualTo("Qisman toʻlangan");
        }
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.billingExport'").query(Long.class).single())
                .isEqualTo(before + 1);
        mvc.perform(get("/api/platform/billing/export?from=" + today + "&to=" + today.minusDays(1)).cookie(sales))
                .andExpect(status().isBadRequest());
    }

    private static String refund(String amount, String reason) {
        return "{\"amount\":\"" + amount + "\",\"reason\":\"" + reason + "\"}";
    }

    /**
     * SA3-2: oylik hisob-faktura avtomatik — faqat qoʻlda kamida bitta chiqarilgan kompaniyaga (sinovdagi yangi kompaniyaga — yoʻq), muddatdan
     * 5 kun oldin (6 kun oldin — yoʻq), keyingisi oldingi davr tugaganining ertasidan; parallel 3 marta ishga tushsa ham bitta; kechikib
     * chiqarilsa muddat = bugun + 5 (oʻtgan muddat emas), muddat davrdan chiqib ketsa — chiqarilmaydi; SUSPENDED ga — yoʻq; vazifa standart oʻchiq.
     */
    @Test
    void autoMonthlyInvoice() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        long c = company(owner, "Avto C");
        LocalDate trialEnd = jdbc.sql("SELECT (trial_ends_at AT TIME ZONE 'Asia/Tashkent')::date FROM platform.company WHERE id = :c")
                .param("c", c).query(LocalDate.class).single();
        // qoʻlda hisob-faktura yoʻq — avtomatik chiqarilmaydi (mavjud kompaniyalarga eski davr uchun chiqmasin)
        assertThat(auto.next(c)).isEmpty();
        assertThat(auto.issueIfDue(c, trialEnd)).isEmpty();
        // rejali vazifa standart oʻchiq
        auto.daily();
        assertThat(count(c, "platform.invoiceAuto")).isZero();

        // birinchisi — qoʻlda (sinov tugagan kundan)
        mvc.perform(json(post("/api/platform/companies/" + c + "/invoices"), owner, invoice(trialEnd))).andExpect(status().isOk());
        LocalDate ps = auto.next(c).orElseThrow().periodStart();
        assertThat(ps).isEqualTo(trialEnd.plusMonths(1));
        assertThat(auto.issueIfDue(c, ps.minusDays(6))).isEmpty();

        ExecutorService pool = TestTenants.pool(3);
        List<PlatformBilling.BillingInvoice> made = new ArrayList<>();
        try {
            List<Future<java.util.Optional<PlatformBilling.BillingInvoice>>> fs = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                fs.add(pool.submit(() -> auto.issueIfDue(c, ps.minusDays(5))));
            }
            for (var f : fs) {
                f.get().ifPresent(made::add);
            }
        } finally {
            pool.shutdown();
        }
        assertThat(made).hasSize(1);
        assertThat(made.get(0).periodStart()).isEqualTo(ps);
        assertThat(made.get(0).dueDate()).isEqualTo(ps); // oʻz vaqtida — muddat davr boshi
        assertThat(made.get(0).periodEnd()).isEqualTo(trialEnd.plusMonths(2).minusDays(1));
        assertThat(made.get(0).amount()).isEqualTo("1200000.00");
        assertThat(count(c, "platform.invoiceAuto")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT auto FROM platform.billing_invoice WHERE id = :i").param("i", made.get(0).id()).query(Boolean.class).single())
                .isTrue();
        assertThat(auto.issueIfDue(c, ps.minusDays(5))).isEmpty();

        LocalDate ps2 = trialEnd.plusMonths(2);
        assertThat(auto.next(c).orElseThrow().periodStart()).isEqualTo(ps2);
        assertThat(auto.issueIfDue(c, ps2.plusMonths(1))).isEmpty(); // davr oʻtib ketgan
        LocalDate pe2 = trialEnd.plusMonths(3).minusDays(1);
        assertThat(auto.issueIfDue(c, pe2.minusDays(4))).isEmpty(); // muddat (bugun + 5) davrdan chiqadi — qoʻlda
        // kechikib (server oʻchgan) chiqarildi: muddat oʻtgan sana emas — bugun + 5
        var late = auto.issueIfDue(c, ps2.plusDays(3));
        assertThat(late).isPresent();
        assertThat(late.get().dueDate()).isEqualTo(ps2.plusDays(8));
        assertThat(BillingAutoInvoices.dueDate(ps2, ps2.plusDays(3))).isEqualTo(ps2.plusDays(8));
        assertThat(BillingAutoInvoices.dueDate(ps2, ps2.minusDays(5))).isEqualTo(ps2);
        assertThat(count(c, "platform.invoiceAuto")).isEqualTo(2);
        summary(owner, c, "3600000.00", "3600000.00", "0.00");

        // toʻxtatilgan kompaniyaga chiqmaydi; qayta yoqilgach — davom etadi
        LocalDate ps3 = trialEnd.plusMonths(3);
        mvc.perform(json(post("/api/platform/companies/" + c + "/status"), owner, "{\"status\":\"SUSPENDED\"}")).andExpect(status().isOk());
        assertThat(auto.next(c)).isEmpty();
        assertThat(auto.issueIfDue(c, ps3.minusDays(5))).isEmpty();
        mvc.perform(json(post("/api/platform/companies/" + c + "/status"), owner, "{\"status\":\"ACTIVE\"}")).andExpect(status().isOk());
        assertThat(auto.issueIfDue(c, ps3.minusDays(5))).isPresent();
        assertThat(count(c, "platform.invoiceAuto")).isEqualTo(3);
    }

    /**
     * SA3-2 №1: oy oxiri siljimaydi — langar birinchi qoʻlda hisob-faktura kuni: 31.01.2027 → 28.02–30.03 → 31.03–29.04 → 30.04–30.05 →
     * 31.05–29.06; kabisa 29.02.2028 → 29.03–28.04 → 29.04–28.05. №4: avto-faktura holati (WAITING / DUE / STALLED / NOT_ELIGIBLE).
     */
    @Test
    void autoInvoiceMonthEndAnchor() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        long c = company(owner, "Langar 31");
        mvc.perform(get("/api/platform/companies/" + c + "/billing/auto-invoice").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("NOT_ELIGIBLE")).andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(json(post("/api/platform/companies/" + c + "/invoices"), owner, invoice(LocalDate.of(2027, 1, 31)))).andExpect(status().isOk());
        LocalDate[][] want = {
            {LocalDate.of(2027, 2, 28), LocalDate.of(2027, 3, 30)},
            {LocalDate.of(2027, 3, 31), LocalDate.of(2027, 4, 29)},
            {LocalDate.of(2027, 4, 30), LocalDate.of(2027, 5, 30)},
            {LocalDate.of(2027, 5, 31), LocalDate.of(2027, 6, 29)}};
        for (LocalDate[] w : want) {
            var made = auto.issueIfDue(c, w[0].minusDays(5)).orElseThrow();
            assertThat(made.periodStart()).isEqualTo(w[0]);
            assertThat(made.periodEnd()).isEqualTo(w[1]);
            assertThat(made.dueDate()).isEqualTo(w[0]);
        }
        LocalDate ps = LocalDate.of(2027, 6, 30);
        assertThat(auto.status(c, ps.minusDays(6)).state()).isEqualTo("WAITING");
        BillingAutoInvoices.AutoInvoiceStatus due = auto.status(c, ps.minusDays(5));
        assertThat(due.state()).isEqualTo("DUE");
        assertThat(due.periodEnd()).isEqualTo(LocalDate.of(2027, 7, 30));
        assertThat(due.issueOn()).isEqualTo(ps.minusDays(5));
        assertThat(auto.status(c, LocalDate.of(2027, 7, 27)).state()).isEqualTo("STALLED"); // muddat 01.08 — davrdan tashqarida
        assertThat(auto.issueIfDue(c, LocalDate.of(2027, 7, 27))).isEmpty();

        // STALLED davrni qoʻlda chiqarish: langar 31 da qoʻlda 28.02 → davr oxiri toʻr boʻyicha 30.03, keyingi avto davr 31.03 — boʻshliqsiz
        long m = company(owner, "Langar 31 qoʻlda");
        mvc.perform(json(post("/api/platform/companies/" + m + "/invoices"), owner, invoice(LocalDate.of(2027, 1, 31)))).andExpect(status().isOk());
        mvc.perform(json(post("/api/platform/companies/" + m + "/invoices"), owner,
                        "{\"periodStart\":\"2027-02-28\",\"dueDate\":\"2027-03-10\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.periodEnd").value("2027-03-30"));
        BillingAutoInvoices.Next after = auto.next(m).orElseThrow();
        assertThat(after.periodStart()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(after.periodEnd()).isEqualTo(LocalDate.of(2027, 4, 29));

        long l = company(owner, "Langar 29");
        mvc.perform(json(post("/api/platform/companies/" + l + "/invoices"), owner, invoice(LocalDate.of(2028, 2, 29)))).andExpect(status().isOk());
        LocalDate[][] leap = {
            {LocalDate.of(2028, 3, 29), LocalDate.of(2028, 4, 28)},
            {LocalDate.of(2028, 4, 29), LocalDate.of(2028, 5, 28)},
            {LocalDate.of(2028, 5, 29), LocalDate.of(2028, 6, 28)}};
        for (LocalDate[] w : leap) {
            var made = auto.issueIfDue(l, w[0].minusDays(5)).orElseThrow();
            assertThat(made.periodStart()).isEqualTo(w[0]);
            assertThat(made.periodEnd()).isEqualTo(w[1]);
        }
    }

    /** Kompaniya kartasi: oxirgi amallar faqat audit.view egalariga; billing.view boʻlmasa — «Toʻlov kutilmoqda» kunlari koʻrinmaydi. */
    @Test
    void companyCardHidesBillingWithoutBillingView() throws Exception {
        Cookie owner = staff("sa-bl-egasi", null);
        Cookie accountant = staff("sa-bl-buxgalter", "ACCOUNTANT");
        Cookie sales = staff("sa-bl-sotuv", "SALES");
        Cookie support = staff("sa-bl-yordam", "SUPPORT");
        LocalDate today = today();
        long g = company(owner, "Karta G");
        LocalDate start = today.minusDays(30);
        long inv = id(mvc.perform(json(post("/api/platform/companies/" + g + "/invoices"), accountant,
                "{\"periodStart\":\"" + start + "\",\"dueDate\":\"" + start.plusDays(10) + "\"}")).andExpect(status().isOk()).andReturn());
        mvc.perform(json(post("/api/platform/companies/" + g + "/payments"), accountant, payment("1000", today, inv)))
                .andExpect(status().isOk());

        // Egasi (audit.view + billing.view) — kartada hisob-kitob amallari ham koʻrinadi
        String byOwner = mvc.perform(get("/api/platform/companies/" + g).cookie(owner)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(JsonPath.<List<String>>read(byOwner, "$.recentAudit[*].action"))
                .contains("platform.companyCreate", "platform.invoiceCreate", "platform.paymentManual");

        // Sotuv (billing.view bor, audit.view yoʻq) — kunlar koʻrinadi, platforma auditi kartada berilmaydi
        String bySales = mvc.perform(get("/api/platform/companies/" + g).cookie(sales)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(JsonPath.<List<Object>>read(bySales, "$.recentAudit")).isEmpty();
        assertThat(JsonPath.<Object>read(bySales, "$.company.paymentOverdueDays")).isEqualTo(20);

        // Qoʻllab-quvvatlash va Buxgalter — audit yoʻq, hisob-kitob izi yoʻq
        String byAccountant = mvc.perform(get("/api/platform/companies/" + g).cookie(accountant)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(JsonPath.<List<Object>>read(byAccountant, "$.recentAudit")).isEmpty();
        String bySupport = mvc.perform(get("/api/platform/companies/" + g).cookie(support)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(JsonPath.<List<Object>>read(bySupport, "$.recentAudit")).isEmpty();
        assertThat(JsonPath.<Object>read(bySupport, "$.company.paymentOverdueDays")).isNull();
    }

    private BillingDebtors.BillingDebtor debtor(LocalDate on, long company) {
        return debtors.debtors(on).stream().filter(x -> x.companyId() == company).findFirst().orElse(null);
    }

    private String companyStatus(long company) {
        return jdbc.sql("SELECT status FROM platform.company WHERE id = :c").param("c", company).query(String.class).single();
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Tashkent")));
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
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
        if (role != null) {
            long accountId = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
            jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                    .param("a", accountId).param("r", role).update();
        }
        // ilovani ulashga bir martalik ruxsat (Egasi 2FA’ni qayta oʻrnatgandek)
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", login).update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        String code = TotpCodes.next(secret);
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie session = cookie(ok);
        SESSIONS.put(login, session);
        return session;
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
