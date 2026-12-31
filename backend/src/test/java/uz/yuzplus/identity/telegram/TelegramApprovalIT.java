package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.shared.money.Money;

/**
 * V5-5: Telegram orqali tasdiq — bogʻlash (/start kod), soʻrov faqat tasdiqlash huquqi bor bogʻlangan xodimlarga, tugma: bogʻlama +
 * joriy ruxsat + holat (idempotent), audit (kanal Telegram), natija xabari tahrirlanadi; webhook sir kaliti.
 */
@SpringBootTest(properties = {"yuzplus.test.isolation=branch-admin", "yuzplus.telegram.webhook-secret=tg-test-secret",
        "yuzplus.telegram.bot-username=yuzplus_test_bot"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TelegramApprovalIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String SECRET = "tg-test-secret";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Warehouses warehouses;

    @Autowired
    StockLedger ledger;

    @Autowired
    TransactionTemplate tx;

    @MockitoBean
    TelegramBot bot;

    @Autowired
    uz.yuzplus.identity.company.MaintenanceGate maintenance;

    private record Place(long branchId, long warehouseId, long main) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'TG sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code).param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class).optional().orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "TG ombor " + code, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        return new Place(b, w.id(), main);
    }

    private long customer(long branchId) {
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, address) VALUES (:t, :n, true, 'Chilonzor 5') RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Shifo Dorixona " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit, payment_days) VALUES (:c, :b, 100000, 15)")
                .param("c", id).param("b", branchId).update();
        return id;
    }

    private long product(Place p) {
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", "TG Sitramon " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        long doc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                VALUES (:n, :b, :d, (SELECT min(id) FROM employee), 'APPROVED') RETURNING id""")
                .param("n", "NO-TG-" + UUID.randomUUID().toString().substring(0, 8)).param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today().minusDays(1))).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO price (product_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                SELECT :p, id, :b, :d, 1000, :doc FROM price_type WHERE base""")
                .param("p", id).param("b", p.branchId()).param("d", java.sql.Date.valueOf(today())).param("doc", doc).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(id, "S-" + id, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", id, "BQ-TG-" + id), List.of(Move.in(p.main(), b, 500)));
        });
        return id;
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, Long branchId) throws Exception {
        String login = "tg" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login).param("b", branchId).param("hash", encoder.encode(PASSWORD)).param("role", role)
                .query(Long.class).single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Session(new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))), id);
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private long submitted(Place p, long customer, long product, Cookie operator) throws Exception {
        String body = "{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + customer
                + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\",\"lines\":[{\"productId\":" + product + ",\"qty\":150}]}";
        MvcResult r = mvc.perform(post("/api/orders").with(csrf()).cookie(operator).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn();
        long id = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
        mvc.perform(post("/api/orders/" + id + "/submit").with(csrf()).cookie(operator))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("DIRECTOR"));
        return id;
    }

    private void webhook(String json) throws Exception {
        mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET).contentType(MediaType.APPLICATION_JSON)
                .content(json)).andExpect(status().isOk());
    }

    private void start(long chat, String code) throws Exception {
        webhook("{\"update_id\":1,\"message\":{\"message_id\":1,\"chat\":{\"id\":" + chat + ",\"type\":\"private\"},\"from\":{\"id\":" + chat
                + ",\"username\":\"u" + chat + "\"},\"text\":\"/start " + code + "\"}}");
    }

    private void press(long chat, String data) throws Exception {
        webhook("{\"update_id\":2,\"callback_query\":{\"id\":\"cb" + chat + "\",\"from\":{\"id\":" + chat + "},\"data\":\"" + data + "\"}}");
    }

    private String link(Cookie who) throws Exception {
        MvcResult r = mvc.perform(post("/api/me/telegram/link").with(csrf()).cookie(who))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("https://t.me/yuzplus_test_bot?start=")))
                .andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.code");
    }

    private String orderStatus(long order) {
        return jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", order).query(String.class).single();
    }

    @Test
    void approveFromTelegramChecksBindingPermissionAndState() throws Exception {
        when(bot.enabled()).thenReturn(true);
        when(bot.send(anyLong(), any(), any())).thenReturn(Optional.of(55L));
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId()).cookie();
        Session director = loginAs("DIRECTOR", null);
        Session manager = loginAs("BRANCH_MANAGER", p.branchId());
        Session op2 = loginAs("OPERATOR", p.branchId());
        long c = customer(p.branchId());
        long a = product(p);
        long dChat = 7_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000_000L);
        long mChat = dChat + 1;
        long oChat = dChat + 2;

        // Bogʻlash: profil → bir martalik kod → /start <kod>; eskirgan/notoʻgʻri kod — bogʻlanmaydi
        mvc.perform(get("/api/me/telegram").cookie(director.cookie())).andExpect(jsonPath("$.linked").value(false));
        start(dChat, link(director.cookie()));
        start(mChat, link(manager.cookie()));
        start(oChat, link(op2.cookie()));
        start(oChat + 5, "notogri");
        mvc.perform(get("/api/me/telegram").cookie(director.cookie()))
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.username").value("u" + dChat));
        assertThat(jdbc.sql("SELECT count(*) FROM employee_telegram WHERE chat_id = :c").param("c", oChat + 5).query(Long.class).single())
                .isZero();

        // Direktor darajasidagi buyurtma: xabar faqat Direktorga (Filial rahbari, Operator — yoʻq)
        long order = submitted(p, c, a, operator);
        verify(bot, timeout(5000)).send(eq(dChat), contains("Tasdiq kerak"), any());
        verify(bot, timeout(1000)).send(eq(dChat), contains("Sabab: "), any());
        verify(bot, never()).send(eq(mChat), contains("Tasdiq kerak"), any());
        verify(bot, never()).send(eq(oChat), contains("Tasdiq kerak"), any());

        // Huquqi yoʻq / bogʻlanmagan / sirsiz — tasdiqlanmaydi
        press(mChat, "oa:" + order);
        press(oChat, "oa:" + order);
        press(oChat + 9, "oa:" + order);
        mvc.perform(post("/api/telegram/webhook").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callback_query\":{\"id\":\"x\",\"from\":{\"id\":" + dChat + "},\"data\":\"oa:" + order + "\"}}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", "boshqa").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callback_query\":{\"id\":\"x\",\"from\":{\"id\":" + dChat + "},\"data\":\"oa:" + order + "\"}}"))
                .andExpect(status().isForbidden());
        assertThat(orderStatus(order)).isEqualTo("PENDING_APPROVAL");
        verify(bot).answer(eq("cb" + mChat), contains("huquqi yoʻq"));

        // Direktor tasdiqlaydi → Navbatga; audit — kanal Telegram; xabar tahrirlanadi
        press(dChat, "oa:" + order);
        assertThat(orderStatus(order)).isEqualTo("QUEUED");
        assertThat(jdbc.sql("SELECT decided_by FROM sales_order WHERE id = :id").param("id", order).query(Long.class).single())
                .isEqualTo(director.id());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'order.approve.telegram' AND entity_id = :id")
                .param("id", String.valueOf(order)).query(Long.class).single()).isEqualTo(1);
        verify(bot).edit(eq(dChat), eq(55L), contains("✓ Tasdiqlandi — Sinov DIRECTOR"));
        // Ikkinchi bosish — idempotent
        press(dChat, "oa:" + order);
        verify(bot, timeout(1000).times(1)).answer(eq("cb" + dChat), contains("allaqachon"));
        assertThat(orderStatus(order)).isEqualTo("QUEUED");

        // Rad etish — standart sabab
        long order2 = submitted(p, c, a, operator);
        press(dChat, "or:" + order2);
        assertThat(orderStatus(order2)).isEqualTo("REJECTED");
        assertThat(jdbc.sql("SELECT decision_reason FROM sales_order WHERE id = :id").param("id", order2).query(String.class).single())
                .isEqualTo(TelegramApprovals.STANDARD_REJECT);
    }

    /** SA6-5: texnik ishlar davomida bot tugmalari va /start kompaniya maʼlumotiga yozmaydi (200, sabab aytiladi); oʻchirilgach — ishlaydi. */
    @Test
    void maintenanceBlocksBotActions() throws Exception {
        when(bot.enabled()).thenReturn(true);
        when(bot.send(anyLong(), any(), any())).thenReturn(Optional.of(56L));
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId()).cookie();
        Session director = loginAs("DIRECTOR", null);
        long c = customer(p.branchId());
        long a = product(p);
        long dChat = 8_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000_000L);
        start(dChat, link(director.cookie()));
        long order = submitted(p, c, a, operator);
        String code = link(director.cookie());
        try {
            jdbc.sql("""
                    INSERT INTO platform.maintenance (starts_at, ends_at, message_latn, created_by)
                    SELECT now() - interval '1 minute', now() + interval '30 minutes', 'Texnik', min(id) FROM platform.account""").update();
            maintenance.invalidate();
            press(dChat, "oa:" + order);
            press(dChat, "ka:" + Long.MAX_VALUE);
            start(dChat + 1, code);
            assertThat(orderStatus(order)).isEqualTo("PENDING_APPROVAL");
            assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'order.approve.telegram' AND entity_id = :id")
                    .param("id", String.valueOf(order)).query(Long.class).single()).isZero();
            verify(bot, times(2)).answer(eq("cb" + dChat), contains("texnik ishlar"));
            verify(bot).send(eq(dChat + 1), contains("texnik ishlar"), any());
            assertThat(jdbc.sql("SELECT count(*) FROM employee_telegram WHERE chat_id = :c").param("c", dChat + 1).query(Long.class).single())
                    .isZero();
        } finally {
            jdbc.sql("DELETE FROM platform.maintenance").update();
            maintenance.invalidate();
        }
        press(dChat, "oa:" + order);
        assertThat(orderStatus(order)).isEqualTo("QUEUED");
    }
}
