package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;

/**
 * SA4-2: yuborish jurnali va sinov xabari — faqat Egasi (settings.manage); Qoʻllab-quvvatlash, Buxgalter, ERP foydalanuvchisi — 403. Sinov:
 * Telegram (bot — soxta), SMS — «provayder ulanmagan»; jurnal faqat qoʻshiladi. Avtomatik yuborish yoqilgan kontekst: hisob-faktura yaratildi,
 * avto-toʻxtatishdan oldin, kompaniya toʻxtatildi — har yoqilgan kanal uchun yozuv (oʻchiq kanal — yozuvsiz), takroriy hodisa — bitta yozuv.
 */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ml-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026",
        "yuzplus.platform.messages.auto-send=true"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformMessageLogIT {

    private static final String PASSWORD = "Egasi-parol-2026";
    private static final Map<String, Cookie> SESSIONS = new ConcurrentHashMap<>();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Clock clock;

    @Autowired
    BillingDebtors debtors;

    @Autowired
    PlatformMessages messages;

    @Autowired
    ApplicationEventPublisher events;

    @MockitoBean
    PlatformTelegram telegram;

    @Test
    void testMessageOwnerOnlyAndLogged() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        Cookie support = staff("sa-ml-yordam", "SUPPORT");
        Cookie accountant = staff("sa-ml-buxgalter", "ACCOUNTANT");
        erpEmployee("sa-ml-erp");
        Cookie erp = erpLogin("sa-ml-erp");
        String path = "/api/platform/message-templates/INVOICE_ISSUED";

        for (Cookie c : new Cookie[] {support, accountant, erp}) {
            mvc.perform(json(post(path + "/test"), c, "{\"channel\":\"TELEGRAM\"}")).andExpect(status().isForbidden());
            mvc.perform(get(path + "/log").cookie(c)).andExpect(status().isForbidden());
        }
        mvc.perform(get(path + "/log")).andExpect(status().is4xxClientError());

        // bot sozlanmagan — yuborilmaydi, jurnalga «oʻtkazib yuborildi»
        when(telegram.configured()).thenReturn(false);
        mvc.perform(json(post(path + "/test"), owner, "{\"channel\":\"TELEGRAM\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SKIPPED"))
                .andExpect(jsonPath("$.reason").value("NOT_CONFIGURED"));
        // bot tayyor — joriy xodimga (ruscha matn, namuna qiymatlari bilan)
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenReturn(PlatformTelegram.Outcome.SENT);
        mvc.perform(json(post(path + "/test"), owner, "{\"channel\":\"TELEGRAM\",\"locale\":\"ru\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.reason").doesNotExist());
        verify(telegram).send(anyLong(), argThat(t -> t.startsWith("[Тест] ") && t.contains("HF-2026-0412") && !t.contains("{")));
        // SMS — provayder ulanmagan (kanal oʻchiq boʻlsa ham sinov mumkin), Email — sozlanmagan; shablonda yoʻq kanal / notoʻgʻri til — 400
        mvc.perform(json(post(path + "/test"), owner, "{\"channel\":\"SMS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SKIPPED"))
                .andExpect(jsonPath("$.reason").value("NOT_CONNECTED"));
        mvc.perform(json(post(path + "/test"), owner, "{\"channel\":\"EMAIL\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SKIPPED"))
                .andExpect(jsonPath("$.reason").value("NOT_CONFIGURED"));
        mvc.perform(json(post("/api/platform/message-templates/STAFF_INVITE/test"), owner, "{\"channel\":\"TELEGRAM\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post(path + "/test"), owner, "{\"channel\":\"TELEGRAM\",\"locale\":\"en\"}")).andExpect(status().isBadRequest());

        mvc.perform(get(path + "/log").param("status", "SENT").param("channel", "TELEGRAM").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("SENT"))
                .andExpect(jsonPath("$[0].test").value(true))
                .andExpect(jsonPath("$[0].recipientKind").value("ACCOUNT"))
                .andExpect(jsonPath("$[0].recipientLogin").value("sa-ml-egasi"))
                .andExpect(jsonPath("$[0].createdBy").value("sa-ml-egasi"))
                .andExpect(jsonPath("$[?(@.status != 'SENT')]").isEmpty());
        mvc.perform(get(path + "/log").param("channel", "SMS").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reason").value("NOT_CONNECTED"))
                .andExpect(jsonPath("$[?(@.channel != 'SMS')]").isEmpty());
        mvc.perform(get(path + "/log").param("status", "NOPE").cookie(owner)).andExpect(status().isBadRequest());

        // jurnal faqat qoʻshiladi
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.message_log SET status = 'SENT', reason = NULL WHERE template_code = 'INVOICE_ISSUED'")
                .update()).hasMessageContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.message_log WHERE template_code = 'INVOICE_ISSUED'").update())
                .hasMessageContaining("faqat qoʻshiladi");
    }

    @Test
    void billingEventsSendOncePerEnabledChannel() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenReturn(PlatformTelegram.Outcome.SENT);
        // kanallar holati boshqa testlardan mustaqil: Hisob-faktura — SMS oʻchiq; qolganlari yoqilgan
        enable("INVOICE_ISSUED", "EMAIL", true);
        enable("INVOICE_ISSUED", "SMS", false);
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        enable("SUSPEND_WARNING", "SMS", true);
        enable("SUSPEND_WARNING", "TELEGRAM", true);
        enable("COMPANY_SUSPENDED", "TELEGRAM", true);
        LocalDate today = today();

        // hisob-faktura yaratildi → Email (sozlanmagan), Telegram (direktorga); SMS oʻchiq — yozuv yoʻq
        long a = company(owner, "Xabar A");
        MvcResult inv = mvc.perform(json(post("/api/platform/companies/" + a + "/invoices"), owner,
                "{\"periodStart\":\"" + today.withDayOfMonth(1) + "\",\"dueDate\":\"" + today.withDayOfMonth(1).plusDays(10) + "\"}"))
                .andExpect(status().isOk()).andReturn();
        long invoiceId = ((Number) JsonPath.read(inv.getResponse().getContentAsString(), "$.id")).longValue();
        String number = JsonPath.read(inv.getResponse().getContentAsString(), "$.number");
        String key = "INVOICE_ISSUED:" + invoiceId;
        // yuborish fonda — jurnal yozuvi biroz keyin paydo boʻladi
        waitFor(() -> assertThat(rows(key)).containsExactlyInAnyOrder("EMAIL/COMPANY/SKIPPED/NOT_CONFIGURED", "TELEGRAM/EMPLOYEE/SENT/"));
        verify(telegram, atLeastOnce()).send(anyLong(), argThat(t -> t.contains(number) && t.contains("Xabar A") && !t.contains("{")));
        // takroriy hodisa — yangi yozuv yoʻq
        events.publishEvent(new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, a, key, Map.of()));
        messages.deliver(new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, a, key, Map.of()));
        assertThat(rows(key)).hasSize(2);

        // avto-toʻxtatishdan oldin: muddatdan 13 kun oʻtgan → ertaga toʻxtatiladi (ogohlantirish bosqichi); ikki marta — bitta yozuv
        long w = company(owner, "Xabar W");
        LocalDate ws = today.minusDays(23);
        mvc.perform(json(post("/api/platform/companies/" + w + "/invoices"), owner,
                "{\"periodStart\":\"" + ws + "\",\"dueDate\":\"" + ws.plusDays(10) + "\"}")).andExpect(status().isOk());
        assertThat(debtors.warn(today)).isPositive();
        debtors.warn(today);
        String wKey = "SUSPEND_WARNING:" + w + ":" + today.plusDays(1);
        waitFor(() -> assertThat(rows(wKey)).containsExactlyInAnyOrder("SMS/COMPANY/SKIPPED/NOT_CONNECTED", "TELEGRAM/EMPLOYEE/SENT/"));

        // kompaniya toʻxtatildi; Telegram xatosi — FAILED
        when(telegram.send(anyLong(), anyString())).thenReturn(PlatformTelegram.Outcome.FAILED);
        long s = company(owner, "Xabar S");
        LocalDate ss = today.minusDays(60);
        MvcResult sInv = mvc.perform(json(post("/api/platform/companies/" + s + "/invoices"), owner,
                "{\"periodStart\":\"" + ss + "\",\"dueDate\":\"" + ss.plusDays(10) + "\"}")).andExpect(status().isOk()).andReturn();
        long sInvoice = ((Number) JsonPath.read(sInv.getResponse().getContentAsString(), "$.id")).longValue();
        assertThat(debtors.suspendIfDue(s, today)).isTrue();
        waitFor(() -> assertThat(rows("COMPANY_SUSPENDED:" + sInvoice)).contains("TELEGRAM/EMPLOYEE/FAILED/SEND_ERROR"));
        assertThat(debtors.suspendIfDue(s, today)).isFalse();
        long suspended = rows("COMPANY_SUSPENDED:" + sInvoice).size();
        messages.deliver(new PlatformMessages.AutoMessage(MessageTemplate.COMPANY_SUSPENDED, s, "COMPANY_SUSPENDED:" + sInvoice, Map.of()));
        assertThat(rows("COMPANY_SUSPENDED:" + sInvoice)).hasSize((int) suspended);

        // jurnal sahifasi: kompaniya nomi, qabul qiluvchi turi (telefon/chat yoʻq)
        mvc.perform(get("/api/platform/message-templates/INVOICE_ISSUED/log").param("channel", "TELEGRAM").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.companyName == 'Xabar A')].recipientKind").value(org.hamcrest.Matchers.contains("EMPLOYEE")))
                .andExpect(jsonPath("$[0].test").value(false));
    }

    /** Soʻrov Telegram javobini kutmaydi: bot «osilib» tursa ham hisob-faktura darhol yaratiladi, jurnal yozuvi yuborilgach saqlanadi. */
    @Test
    @Timeout(90)
    void autoMessageIsSentInBackground() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenAnswer(inv -> {
            entered.countDown();
            release.await(30, TimeUnit.SECONDS);
            return PlatformTelegram.Outcome.SENT;
        });
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        LocalDate today = today();
        long c = company(owner, "Xabar F");
        try {
            MvcResult inv = mvc.perform(json(post("/api/platform/companies/" + c + "/invoices"), owner,
                    "{\"periodStart\":\"" + today.withDayOfMonth(1) + "\",\"dueDate\":\"" + today.withDayOfMonth(1).plusDays(10) + "\"}"))
                    .andExpect(status().isOk()).andReturn();
            String key = "INVOICE_ISSUED:" + ((Number) JsonPath.read(inv.getResponse().getContentAsString(), "$.id")).longValue();
            // javob qaytdi, bot hali «javob bermagan» — yuborish fon oqimida kutyapti, Telegram yozuvi hali yoʻq
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(rows(key)).noneMatch(r -> r.startsWith("TELEGRAM/"));
            release.countDown();
            waitFor(() -> assertThat(rows(key)).contains("TELEGRAM/EMPLOYEE/SENT/"));
        } finally {
            release.countDown();
        }
    }

    /** Bir hodisani ikki oqim bir vaqtda yetkazsa — Telegram bir marta, jurnalda bitta yozuv (maslahat qulfi + mavjudlik tekshiruvi). */
    @Test
    @Timeout(90)
    void parallelDeliverSendsOnce() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenAnswer(inv -> {
            Thread.sleep(300); // ikkinchi oqim shu vaqtda qulfga yetib keladi
            return PlatformTelegram.Outcome.SENT;
        });
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        long c = sharedCompany(owner);
        String marker = "PAR-" + System.nanoTime();
        String key = "INVOICE_ISSUED:parallel:" + marker;
        PlatformMessages.AutoMessage event = new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, c, key,
                Map.of("hisob_faktura_raqami", marker));
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = two.submit(() -> {
                go.await();
                messages.deliver(event);
                return null;
            });
            Future<?> second = two.submit(() -> {
                go.await();
                messages.deliver(event);
                return null;
            });
            go.countDown();
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        } finally {
            two.shutdownNow();
        }
        verify(telegram, times(1)).send(anyLong(), argThat(t -> t.contains(marker)));
        assertThat(rows(key)).filteredOn(r -> r.startsWith("TELEGRAM/")).containsExactly("TELEGRAM/EMPLOYEE/SENT/");
        assertThat(rows(key)).doesNotHaveDuplicates();
    }

    /** Telegram tugmasi: matn kompaniya tilida, havola oʻzgaruvchidan (sxemasiz boʻlsa https://) — tugmali yuborish. */
    @Test
    @Timeout(90)
    void telegramButtonIsSent() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(PlatformTelegram.Outcome.SENT);
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        jdbc.sql("""
                UPDATE platform.message_template_text SET button_text_latn = 'Toʻlash', button_text_ru = 'Оплатить', button_url = '{tolov_havolasi}'
                WHERE template_code = 'INVOICE_ISSUED' AND channel = 'TELEGRAM'""").update();
        try {
            long c = sharedCompany(owner);
            String key = "INVOICE_ISSUED:button:" + System.nanoTime();
            messages.deliver(new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, c, key, Map.of()));
            verify(telegram).send(anyLong(), anyString(),
                    argThat(b -> b.text().equals("Toʻlash") && b.url().startsWith("https://") && !b.url().contains("{")));
            assertThat(rows(key)).contains("TELEGRAM/EMPLOYEE/SENT/");
        } finally {
            jdbc.sql("""
                    UPDATE platform.message_template_text SET button_text_latn = NULL, button_text_cyrl = NULL, button_text_ru = NULL, button_url = NULL
                    WHERE template_code = 'INVOICE_ISSUED' AND channel = 'TELEGRAM'""").update();
        }
    }

    /** Oʻrniga qoʻyilgan havola yaroqsiz (https emas) — xabar tugmasiz ketadi, jurnalda SENT. */
    @Test
    @Timeout(90)
    void invalidButtonUrlSendsWithoutButton() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenReturn(PlatformTelegram.Outcome.SENT);
        when(telegram.send(anyLong(), anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(PlatformTelegram.Outcome.SENT);
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        jdbc.sql("""
                UPDATE platform.message_template_text SET button_text_latn = 'Toʻlash', button_text_ru = 'Оплатить', button_url = '{tolov_havolasi}'
                WHERE template_code = 'INVOICE_ISSUED' AND channel = 'TELEGRAM'""").update();
        try {
            long c = sharedCompany(owner);
            String marker = "BAD-" + System.nanoTime();
            String key = "INVOICE_ISSUED:badbutton:" + marker;
            messages.deliver(new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, c, key,
                    Map.of("hisob_faktura_raqami", marker, "tolov_havolasi", "javascript:alert(1)")));
            verify(telegram, atLeastOnce()).send(anyLong(), argThat(t -> t.contains(marker)));
            verify(telegram, org.mockito.Mockito.never()).send(anyLong(), argThat(t -> t.contains(marker)), org.mockito.ArgumentMatchers.any());
            assertThat(rows(key)).contains("TELEGRAM/EMPLOYEE/SENT/");
        } finally {
            jdbc.sql("""
                    UPDATE platform.message_template_text SET button_text_latn = NULL, button_text_cyrl = NULL, button_text_ru = NULL, button_url = NULL
                    WHERE template_code = 'INVOICE_ISSUED' AND channel = 'TELEGRAM'""").update();
        }
    }

    /**
     * Yuborish istisno bilan tugasa (yoki xotiradagi navbatga tushmasa / dastur toʻxtasa) — hodisa navbat jadvalida qoladi va
     * {@code retryDue} uni keyinroq yuboradi; yuborilgach qator oʻchadi, takroriy urinish yangi yozuv qoʻshmaydi.
     */
    @Test
    @Timeout(90)
    void failedOrDroppedAutoMessageIsRetried() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        long c = sharedCompany(owner);
        String marker = "RETRY-" + System.nanoTime();
        String key = "INVOICE_ISSUED:retry:" + marker;
        // 1) fon yuborishi istisno bilan tugadi — jurnal yozuvi yoʻq, qator navbatda (urinish 1)
        when(telegram.configured()).thenThrow(new IllegalStateException("sinov"));
        try {
            events.publishEvent(new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, c, key, Map.of("hisob_faktura_raqami", marker)));
            waitFor(() -> assertThat(outboxAttempts(key)).contains(1));
        } finally {
            org.mockito.Mockito.reset(telegram);
        }
        assertThat(rows(key)).isEmpty();
        // 2) muddati keldi — qayta yuboriladi, qator oʻchadi
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenReturn(PlatformTelegram.Outcome.SENT);
        jdbc.sql("UPDATE platform.message_outbox SET next_attempt_at = now() - interval '1 minute' WHERE event_key = :k").param("k", key).update();
        messages.retryDue(); // fon rejasi ham olgan boʻlishi mumkin — natija jurnaldan tekshiriladi
        waitFor(() -> assertThat(telegramRows(key)).containsExactly("TELEGRAM/EMPLOYEE/SENT/"));
        waitFor(() -> assertThat(outboxAttempts(key)).isEmpty());
        verify(telegram, times(1)).send(anyLong(), argThat(t -> t.contains(marker)));

        // 3) xotiradagi navbatdan tushib qolgan hodisa (navbat toʻla / dastur toʻxtadi) — faqat jadvalda; qiymatlari bilan yuboriladi
        String marker2 = "DROP-" + System.nanoTime();
        String key2 = "INVOICE_ISSUED:dropped:" + marker2;
        jdbc.sql("""
                INSERT INTO platform.message_outbox (event_key, template_code, company_id, vals, next_attempt_at)
                VALUES (:k, 'INVOICE_ISSUED', :c, CAST(:v AS jsonb), now() - interval '1 minute')""")
                .param("k", key2).param("c", c).param("v", "{\"hisob_faktura_raqami\":\"" + marker2 + "\"}").update();
        messages.retryDue(); // fon rejasi ham olgan boʻlishi mumkin — natija jurnaldan tekshiriladi
        waitFor(() -> assertThat(telegramRows(key2)).containsExactly("TELEGRAM/EMPLOYEE/SENT/"));
        verify(telegram, times(1)).send(anyLong(), argThat(t -> t.contains(marker2)));
        int logged = rows(key2).size();
        // allaqachon yuborilgan hodisa yana jadvalga tushsa — qayta yuborilmaydi, qator oʻchadi
        jdbc.sql("""
                INSERT INTO platform.message_outbox (event_key, template_code, company_id, next_attempt_at)
                VALUES (:k, 'INVOICE_ISSUED', :c, now() - interval '1 minute')""").param("k", key2).param("c", c).update();
        messages.retryDue(); // fon rejasi ham olgan boʻlishi mumkin — natija jurnaldan tekshiriladi
        waitFor(() -> assertThat(outboxAttempts(key2)).isEmpty());
        verify(telegram, times(1)).send(anyLong(), argThat(t -> t.contains(marker2)));
        assertThat(rows(key2)).hasSize(logged);
    }

    /** Bir nechta direktor: 2-sida istisno — 1-siga yuborilgani jurnalda qoladi (SENT), 2-si FAILED; qayta yetkazish takror yubormaydi. */
    @Test
    @Timeout(90)
    void recipientFailureKeepsOthersLogged() throws Exception {
        Cookie owner = staff("sa-ml-egasi", null);
        enable("INVOICE_ISSUED", "TELEGRAM", true);
        long c = company(owner, "Xabar Ikki");
        uz.yuzplus.shared.tenant.Tenant tenant = new uz.yuzplus.shared.tenant.Tenant(c, uz.yuzplus.shared.tenant.Tenant.schemaFor(c));
        List<Long> directors = uz.yuzplus.shared.tenant.TenantContext.callAs(tenant, () -> {
            jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                    SELECT :l, 'Ikkinchi Direktor', id, 'x', false FROM role WHERE code = 'DIRECTOR'""")
                    .param("l", "dir2-" + c).update();
            return jdbc.sql("""
                    SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = 'DIRECTOR' AND e.status = 'ACTIVE' ORDER BY e.id""")
                    .query(Long.class).list();
        });
        assertThat(directors).hasSizeGreaterThanOrEqualTo(2);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        when(telegram.configured()).thenReturn(true);
        when(telegram.send(anyLong(), anyString())).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("sinov");
            }
            return PlatformTelegram.Outcome.SENT;
        });
        String marker = "TWO-" + System.nanoTime();
        String key = "INVOICE_ISSUED:two:" + marker;
        PlatformMessages.AutoMessage event = new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, c, key,
                Map.of("hisob_faktura_raqami", marker));
        messages.deliver(event);
        List<String> telegramRows = telegramRows(key);
        assertThat(telegramRows).hasSize(directors.size()).contains("TELEGRAM/EMPLOYEE/SENT/", "TELEGRAM/EMPLOYEE/FAILED/SEND_ERROR");
        int sent = calls.get();
        int logged = rows(key).size();
        messages.deliver(event);
        assertThat(calls.get()).isEqualTo(sent);
        assertThat(rows(key)).hasSize(logged);
    }

    /** Faqat Telegram yozuvlari (Email/SMS kanallari holati boshqa testlarga bogʻliq). */
    private List<String> telegramRows(String key) {
        return rows(key).stream().filter(r -> r.startsWith("TELEGRAM/")).toList();
    }

    private List<Integer> outboxAttempts(String key) {
        return jdbc.sql("SELECT attempts FROM platform.message_outbox WHERE event_key = :k").param("k", key).query(Integer.class).list();
    }

    private static void waitFor(org.awaitility.core.ThrowingRunnable check) {
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100)).untilAsserted(check);
    }

    private List<String> rows(String key) {
        return jdbc.sql("""
                        SELECT channel || '/' || recipient_kind || '/' || status || '/' || coalesce(reason, '')
                        FROM platform.message_log WHERE event_key = :k ORDER BY id""")
                .param("k", key).query(String.class).list();
    }

    private void enable(String template, String channel, boolean on) {
        jdbc.sql("UPDATE platform.message_template_text SET enabled = :e WHERE template_code = :t AND channel = :c")
                .param("e", on).param("t", template).param("c", channel).update();
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Tashkent")));
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie who, String body) {
        return b.with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static volatile Long shared;

    /** Yangi kompaniya sxemasi qimmat (migratsiyalar) — tugma va parallel testlari bitta kompaniyadan foydalanadi. */
    private long sharedCompany(Cookie owner) throws Exception {
        if (shared == null) {
            shared = company(owner, "Xabar Umumiy");
        }
        return shared;
    }

    private long company(Cookie owner, String name) throws Exception {
        String tin = String.valueOf(400000000L + (System.nanoTime() % 99999999L));
        MvcResult made = mvc.perform(json(post("/api/platform/companies"), owner,
                        "{\"name\":\"" + name + "\",\"tin\":\"" + tin + "\",\"industry\":\"PHARMA\",\"directorName\":\"Direktor\","
                                + "\"tariff\":\"BUSINESS\",\"trialDays\":14}"))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(made.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private void erpEmployee(String login) {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
    }

    private Cookie erpLogin(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(r);
    }

    /** Platforma xodimi: ERP hisobi (→ platform.account), rol (Egasi — sozlamadan), birinchi kirish (2FA ulash); sessiya qayta ishlatiladi. */
    private Cookie staff(String login, String role) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        erpEmployee(login);
        if (role != null) {
            long accountId = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
            jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                    .param("a", accountId).param("r", role).update();
        }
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
