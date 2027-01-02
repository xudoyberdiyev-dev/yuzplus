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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.UniqueCodes;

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

    @Autowired
    TelegramApprovals approvals;

    @Autowired
    uz.yuzplus.identity.employee.Employees employees;

    @Autowired
    uz.yuzplus.identity.role.Roles roles;

    @MockitoBean
    TelegramBot bot;

    @Autowired
    uz.yuzplus.identity.company.MaintenanceGate maintenance;

    private record Place(long branchId, long warehouseId, long main) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'TG sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code).param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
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
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .param("n", "Shifo Dorixona " + UniqueCodes.hex(6)).query(Long.class).single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit, payment_days) VALUES (:c, :b, 100000, 15)")
                .param("c", id).param("b", branchId).update();
        return id;
    }

    private long product(Place p) {
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", UniqueCodes.productCode())
                .param("n", "TG Sitramon " + UniqueCodes.hex(6)).query(Long.class).single();
        long doc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                VALUES (:n, :b, :d, (SELECT min(id) FROM employee), 'APPROVED') RETURNING id""")
                .param("n", "NO-TG-" + UniqueCodes.hex(8)).param("b", p.branchId())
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
        String login = "tg" + UniqueCodes.hex(8);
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

    /** Joriy yuborishga tegishli tugma maʼlumoti. */
    private String button(String action, long order) {
        return action + ":" + order + ":" + jdbc.sql("SELECT CAST(extract(epoch FROM submitted_at) * 1000000 AS BIGINT) FROM sales_order WHERE id = :id")
                .param("id", order).query(Long.class).optional().orElse(0L);
    }

    private String orderStatus(long order) {
        return jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", order).query(String.class).single();
    }

    /**
     * BranchStaff: boshqa filialga bogʻlangan xodim tasdiq xabarini (buyurtma, kassa kunini yopish) faqat faol rolining doirasi
     * «all» boʻlsa oladi; nofaol «all» rol va oddiy «oʻz filiali» roli — yoʻq.
     */
    @Test
    void approvalMessagesReachAllBranchesStaffOnlyWithActiveRole() {
        when(bot.send(anyLong(), any(), any())).thenReturn(Optional.empty());
        long branch = place().branchId();
        long other = place().branchId();
        long base = UniqueCodes.nextLong(9_500_000_000L, 9_500_000_000L + 1_000_000_000L);
        long active = linkedStaff(approverRole("all", true), other, base);
        long inactive = linkedStaff(approverRole("all", false), other, base + 1);
        long own = linkedStaff(approverRole("own", true), other, base + 2);
        assertThat(List.of(active, inactive, own)).doesNotHaveDuplicates();

        String text = "Tasdiq kerak BS-" + UniqueCodes.hex(6);
        approvals.sendRequest(-1L, branch, 0L, List.of("approvals.director"), text);
        verify(bot).send(eq(base), contains(text), any());
        verify(bot, never()).send(eq(base + 1), contains(text), any());
        verify(bot, never()).send(eq(base + 2), contains(text), any());

        String close = "Kunni yopish BS-" + UniqueCodes.hex(6);
        approvals.sendCashCloseRequest(-1L, branch, close);
        verify(bot).send(eq(base), contains(close), any());
        verify(bot, never()).send(eq(base + 1), contains(close), any());
        verify(bot, never()).send(eq(base + 2), contains(close), any());
    }

    private String approverRole(String scope, boolean active) {
        String code = "TB_" + UniqueCodes.hex(6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope, active) VALUES (:c, :n, false, :s, :a) RETURNING id")
                .param("c", code).param("n", "TB " + code).param("s", scope).param("a", active).query(Long.class).single();
        for (String k : List.of("approvals.director", "cash.closeApprove")) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
        }
        return code;
    }

    private long linkedStaff(String role, long branchId, long chat) {
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Sinov ' || :l, id, :b, 'x', false FROM role WHERE code = :r RETURNING id""")
                .param("l", "tb" + UniqueCodes.hex(8)).param("b", branchId).param("r", role).query(Long.class).single();
        jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id) VALUES (:e, :c)").param("e", id).param("c", chat).update();
        return id;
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
        long dChat = UniqueCodes.nextLong(7_000_000_000L, 7_000_000_000L + 1_000_000_000L);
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
        press(mChat, button("oa", order));
        press(oChat, button("oa", order));
        press(oChat + 9, button("oa", order));
        mvc.perform(post("/api/telegram/webhook").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callback_query\":{\"id\":\"x\",\"from\":{\"id\":" + dChat + "},\"data\":\"oa:" + order + "\"}}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", "boshqa").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callback_query\":{\"id\":\"x\",\"from\":{\"id\":" + dChat + "},\"data\":\"oa:" + order + "\"}}"))
                .andExpect(status().isForbidden());
        assertThat(orderStatus(order)).isEqualTo("PENDING_APPROVAL");
        verify(bot).answer(eq("cb" + mChat), contains("huquqi yoʻq"));

        // Direktor tasdiqlaydi → Navbatga; audit — kanal Telegram; xabar tahrirlanadi
        press(dChat, button("oa", order));
        assertThat(orderStatus(order)).isEqualTo("QUEUED");
        assertThat(jdbc.sql("SELECT decided_by FROM sales_order WHERE id = :id").param("id", order).query(Long.class).single())
                .isEqualTo(director.id());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'order.approve.telegram' AND entity_id = :id")
                .param("id", String.valueOf(order)).query(Long.class).single()).isEqualTo(1);
        verify(bot).edit(eq(dChat), eq(55L), contains("✓ Tasdiqlandi — Sinov DIRECTOR"));
        // Ikkinchi bosish — idempotent
        press(dChat, button("oa", order));
        verify(bot, timeout(1000).times(1)).answer(eq("cb" + dChat), contains("allaqachon"));
        assertThat(orderStatus(order)).isEqualTo("QUEUED");

        // Rad etish — standart sabab
        long order2 = submitted(p, c, a, operator);
        press(dChat, button("or", order2));
        assertThat(orderStatus(order2)).isEqualTo("REJECTED");
        assertThat(jdbc.sql("SELECT decision_reason FROM sales_order WHERE id = :id").param("id", order2).query(String.class).single())
                .isEqualTo(TelegramApprovals.STANDARD_REJECT);
    }

    private static final String EMPLOYEE_WAIT = "SELECT status FROM employee WHERE id = %FOR SHARE";

    /** Tugma bosilgan paytda xodim bloklanayotgan boʻlsa: bloklash tugagach tasdiq rad etiladi, buyurtma va audit oʻzgarmaydi. */
    @Test
    void approvalDuringConcurrentBlockIsRejected() throws Exception {
        Approver a = approver();
        pressDuring(a, EMPLOYEE_WAIT, () -> jdbc.sql("SELECT id FROM employee WHERE id = :e FOR UPDATE").param("e", a.id()).query(Long.class).single(),
                () -> jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'Sinov' WHERE id = :e").param("e", a.id()).update());
        verify(bot).answer(eq("cb" + a.chat()), contains("huquqi yoʻq"));
    }

    @Test
    void approvalDuringConcurrentRoleChangeIsRejected() throws Exception {
        Approver a = approver();
        pressDuring(a, EMPLOYEE_WAIT, () -> jdbc.sql("UPDATE employee SET role_id = (SELECT id FROM role WHERE code = 'OPERATOR') WHERE id = :e")
                .param("e", a.id()).update(), () -> { });
        verify(bot).answer(eq("cb" + a.chat()), contains("huquqi yoʻq"));
    }

    @Test
    void approvalDuringConcurrentBranchChangeIsRejected() throws Exception {
        Approver a = approver();
        long other = place().branchId();
        pressDuring(a, EMPLOYEE_WAIT, () -> jdbc.sql("UPDATE employee SET branch_id = :b WHERE id = :e").param("b", other)
                .param("e", a.id()).update(), () -> { });
        verify(bot).answer(eq("cb" + a.chat()), contains("Topilmadi"));
    }

    @Test
    void approvalDuringConcurrentUnlinkIsRejected() throws Exception {
        Approver a = approver();
        pressDuring(a, EMPLOYEE_WAIT, () -> approvals.unlink(a.id()), () -> { });
        verify(bot).answer(eq("cb" + a.chat()), contains("ulanmagan"));
    }

    /** Rol ruxsatlarini oʻzgartirish rol qatorini yangilaydi — tugma amali uni kutadi va yangi ruxsatlarni koʻradi. */
    @Test
    void approvalDuringConcurrentPermissionRemovalIsRejected() throws Exception {
        Approver a = approver();
        pressDuring(a, "SELECT id FROM role WHERE id = %FOR SHARE", () -> roles.setPermissions(a.role(), Set.of("approvals.view")), () -> { });
        verify(bot).answer(eq("cb" + a.chat()), contains("huquqi yoʻq"));
    }

    @Test
    void unlinkDropsPendingCode() throws Exception {
        when(bot.enabled()).thenReturn(true);
        Session s = loginAs("DIRECTOR", null);
        String code = link(s.cookie());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/me/telegram").with(csrf())
                .cookie(s.cookie())).andExpect(status().isNoContent());
        start(UniqueCodes.nextLong(12_000_000_000L, 12_000_000_000L + 1_000_000_000L), code);
        mvc.perform(get("/api/me/telegram").cookie(s.cookie())).andExpect(jsonPath("$.linked").value(false));
    }

    /** Kod soʻrovi xodim qulfini kutayotganda seanslari tugatilsa — kod berilmaydi. */
    @Test
    void newCodeAfterConcurrentSessionEndIsRejected() throws Exception {
        when(bot.enabled()).thenReturn(true);
        Session s = loginAs("DIRECTOR", null);
        long actor = loginAs("DIRECTOR", null).id();
        during("SELECT status FROM employee WHERE id = %FOR NO KEY UPDATE",
                () -> jdbc.sql("SELECT id FROM employee WHERE id = :e FOR NO KEY UPDATE").param("e", s.id()).query(Long.class).single(),
                () -> employees.endSessions(new uz.yuzplus.shared.security.Actor(actor, null, true), s.id(), null),
                () -> mvc.perform(post("/api/me/telegram/link").with(csrf()).cookie(s.cookie())).andExpect(status().isUnauthorized()));
        assertThat(jdbc.sql("SELECT count(*) FROM telegram_link_code WHERE employee_id = :e").param("e", s.id()).query(Long.class).single())
                .isZero();
    }

    /** Oʻz filialida Direktor darajasidagi tasdiq huquqi bor, Telegram ulangan xodim va uni kutayotgan buyurtma. */
    private record Approver(long id, String role, long chat, long order, String data) {}

    private Approver approver() throws Exception {
        when(bot.enabled()).thenReturn(true);
        when(bot.send(anyLong(), any(), any())).thenReturn(Optional.of(56L));
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId()).cookie();
        String code = "TA_" + UniqueCodes.hex(6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "TA " + code).query(Long.class).single();
        for (String k : List.of("approvals.view", "approvals.director")) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
        }
        Session who = loginAs(code, p.branchId());
        long chat = UniqueCodes.nextLong(9_200_000_000L, 9_200_000_000L + 1_000_000_000L);
        start(chat, link(who.cookie()));
        long order = submitted(p, customer(p.branchId()), product(p), operator);
        return new Approver(who.id(), code, chat, order, button("oa", order));
    }

    private interface Step {
        void run() throws Exception;
    }

    /** {@code change} ochiq turganda tugma bosiladi; {@code finish} dan keyin commit — tasdiq oʻtmagan boʻlishi kerak. */
    private void pressDuring(Approver a, String waiting, Runnable change, Runnable finish) throws Exception {
        during(waiting, change, finish, () -> press(a.chat(), a.data()));
        assertThat(orderStatus(a.order())).isEqualTo("PENDING_APPROVAL");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'order.approve.telegram' AND entity_id = :id")
                .param("id", String.valueOf(a.order())).query(Long.class).single()).isZero();
    }

    private void during(String waiting, Runnable change, Runnable finish, Step concurrent) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicLong pid = new AtomicLong();
            Future<?> changing = pool.submit(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(st -> {
                change.run();
                pid.set(jdbc.sql("SELECT pg_backend_pid()").query(Long.class).single());
                locked.countDown();
                await(release);
                finish.run();
            })));
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> acting = pool.submit(() -> {
                concurrent.run();
                return null;
            });
            awaitLockWait(pid.get(), waiting, acting);
            release.countDown();
            changing.get(30, TimeUnit.SECONDS);
            acting.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
    }

    /** Amal aynan {@code blocker} ushlab turgan qatorni {@code query} bilan kutishga tushguncha kutadi. */
    private void awaitLockWait(long blocker, String query, Future<?> task) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            if (task.isDone()) {
                throw new AssertionError("amal qulfni kutmay tugadi");
            }
            if (jdbc.sql("""
                    SELECT count(*) FROM pg_stat_activity a
                    WHERE a.pid <> pg_backend_pid() AND a.state = 'active' AND a.wait_event_type = 'Lock'
                      AND a.query LIKE :q AND :blocker = ANY (pg_blocking_pids(a.pid))""").param("q", query).param("blocker", (int) blocker)
                    .query(Long.class).single() > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("qulf kutish kuzatilmadi");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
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
        long dChat = UniqueCodes.nextLong(8_000_000_000L, 8_000_000_000L + 1_000_000_000L);
        start(dChat, link(director.cookie()));
        long order = submitted(p, c, a, operator);
        String code = link(director.cookie());
        try {
            jdbc.sql("""
                    INSERT INTO platform.maintenance (starts_at, ends_at, message_latn, created_by)
                    SELECT now() - interval '1 minute', now() + interval '30 minutes', 'Texnik', min(id) FROM platform.account""").update();
            maintenance.invalidate();
            press(dChat, button("oa", order));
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
        press(dChat, button("oa", order));
        assertThat(orderStatus(order)).isEqualTo("QUEUED");
    }

    /** Har yuborish — oʻz tugmasi: qayta yuborilgan buyurtmada faqat oxirgi xabar tugmasi ishlaydi. */
    @Test
    void buttonBelongsToItsSubmission() throws Exception {
        AtomicLong messageIds = new AtomicLong(100);
        when(bot.enabled()).thenReturn(true);
        when(bot.send(anyLong(), any(), any())).thenAnswer(i -> Optional.of(messageIds.incrementAndGet()));
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId()).cookie();
        Session director = loginAs("DIRECTOR", null);
        long c = customer(p.branchId());
        long a = product(p);
        long chat = UniqueCodes.nextLong(9_000_000_000L, 9_000_000_000L + 1_000_000_000L);
        start(chat, link(director.cookie()));

        long order = submitted(p, c, a, operator);
        String first = sentButton(chat, order, 1);
        assertThat(first).isEqualTo(button("oa", order));
        long firstMessage = storedMessage(order, chat, 0);

        mvc.perform(post("/api/orders/" + order + "/return").with(csrf()).cookie(operator)).andExpect(status().isOk());
        verify(bot, timeout(5000)).edit(eq(chat), eq(firstMessage), contains("Qoralamaga qaytarildi"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/orders/" + order).with(csrf()).cookie(operator)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + c
                                + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\",\"lines\":[{\"productId\":" + a + ",\"qty\":300}]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/orders/" + order + "/submit").with(csrf()).cookie(operator))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        String second = sentButton(chat, order, 2);
        assertThat(second).isNotEqualTo(first);
        long secondMessage = storedMessage(order, chat, firstMessage);

        // Avvalgi xabar tugmalari va belgisiz tugma — ikkala amalda ham rad, holat oʻzgarmaydi
        press(chat, first);
        press(chat, first.replace("oa:", "or:"));
        press(chat, "oa:" + order);
        press(chat, "or:" + order);
        verify(bot, times(4)).answer(eq("cb" + chat), contains("Buyurtma oʻzgargan"));
        assertThat(orderStatus(order)).isEqualTo("PENDING_APPROVAL");

        press(chat, second);
        assertThat(orderStatus(order)).isEqualTo("QUEUED");
        verify(bot).edit(eq(chat), eq(secondMessage), contains("✓ Tasdiqlandi"));
    }

    /**
     * TK-9: tannarxdan past sotuv — soʻrov approvals.belowCost egasiga (Bosh admin) ham keladi va uning tugmasi ishlaydi,
     * hatto roli approvals.branch / approvals.director boʻlmasa ham. Oddiy (tannarxdan past boʻlmagan) buyurtmani esa tasdiqlay olmaydi.
     */
    @Test
    void belowCostApproverWithoutBranchRightApprovesFromTelegram() throws Exception {
        when(bot.enabled()).thenReturn(true);
        when(bot.send(anyLong(), any(), any())).thenReturn(Optional.of(77L));
        jdbc.sql("INSERT INTO company_feature (key, enabled) VALUES ('new_features', true) ON CONFLICT (key) DO UPDATE SET enabled = true").update();
        try {
            Place p = place();
            Cookie operator = loginAs("OPERATOR", p.branchId()).cookie();
            String code = "BC_" + UniqueCodes.hex(6).toUpperCase(java.util.Locale.ROOT);
            long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                    .param("c", code).param("n", "BC " + code).query(Long.class).single();
            for (String k : new String[] {"approvals.view", "approvals.belowCost"}) {
                jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
            }
            Session admin = loginAs(code, p.branchId());
            long chat = UniqueCodes.nextLong(11_000_000_000L, 11_000_000_000L + 1_000_000_000L);
            start(chat, link(admin.cookie()));
            long c = customer(p.branchId());

            // Narx 50,00 < partiya tannarxi 100,00 (QQSsiz) → Direktor yoki approvals.belowCost tasdigʻi
            long cheap = jdbc.sql("""
                    INSERT INTO product (code, name, unit_id, search_text, vat_rate)
                    SELECT :c, :n, id, lower(:n), 0 FROM unit WHERE short_name = 'dona' RETURNING id""")
                    .param("c", UniqueCodes.productCode()).param("n", "TG Past " + UniqueCodes.hex(6)).query(Long.class).single();
            long doc = jdbc.sql("""
                    INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                    VALUES (:n, :b, :d, (SELECT min(id) FROM employee), 'APPROVED') RETURNING id""")
                    .param("n", "NO-TGB-" + UniqueCodes.hex(8)).param("b", p.branchId())
                    .param("d", java.sql.Date.valueOf(today().minusDays(1))).query(Long.class).single();
            jdbc.sql("""
                    INSERT INTO price (product_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                    SELECT :p, id, :b, :d, 50, :doc FROM price_type WHERE base""")
                    .param("p", cheap).param("b", p.branchId()).param("d", java.sql.Date.valueOf(today())).param("doc", doc).update();
            tx.executeWithoutResult(s -> {
                long b = ledger.createBatch(cheap, "S-" + cheap, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
                ledger.post(new DocRef("BQ", cheap, "BQ-TGB-" + cheap), List.of(Move.in(p.main(), b, 50)));
            });
            MvcResult r = mvc.perform(post("/api/orders").with(csrf()).cookie(operator).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + c
                                    + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\",\"lines\":[{\"productId\":" + cheap
                                    + ",\"qty\":2}]}"))
                    .andExpect(status().isCreated()).andReturn();
            long order = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
            mvc.perform(post("/api/orders/" + order + "/submit").with(csrf()).cookie(operator).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"belowCostReason\":\"NEAR_EXPIRY\"}"))
                    .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                    .andExpect(jsonPath("$.approvalLevel").value("DIRECTOR"));
            String button = sentButton(chat, order, 1);

            press(chat, button);
            assertThat(orderStatus(order)).isEqualTo("QUEUED");
            assertThat(jdbc.sql("SELECT decided_by FROM sales_order WHERE id = :id").param("id", order).query(Long.class).single())
                    .isEqualTo(admin.id());
            verify(bot).edit(eq(chat), eq(77L), contains("✓ Tasdiqlandi"));

            // Oddiy Direktor darajasidagi buyurtma (qarz limiti) — bu huquq bilan tasdiqlanmaydi
            long plain = submitted(p, c, product(p), operator);
            press(chat, button("oa", plain));
            assertThat(orderStatus(plain)).isEqualTo("PENDING_APPROVAL");
            verify(bot).answer(eq("cb" + chat), contains("huquqi yoʻq"));
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    /** {@code nth}-tasdiq xabaridagi «Tasdiqlash» tugmasi maʼlumoti (haqiqatda yuborilgan klaviaturadan). */
    private String sentButton(long chat, long order, int nth) {
        org.mockito.ArgumentCaptor<Object> markup = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(bot, timeout(5000).times(nth)).send(eq(chat), contains("Tasdiq kerak"), markup.capture());
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("oa:" + order + ":\\d+").matcher(String.valueOf(markup.getValue()));
        assertThat(m.find()).isTrue();
        return m.group();
    }

    /** Fon oqimi yozgan xabar raqami ({@code previous} dan farqli boʻlguncha kutiladi). */
    private long storedMessage(long order, long chat, long previous) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Optional<Long> id = jdbc.sql("SELECT message_id FROM telegram_approval_message WHERE order_id = :o AND chat_id = :c")
                    .param("o", order).param("c", chat).query(Long.class).optional();
            if (id.isPresent() && id.get() != previous) {
                return id.get();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("xabar raqami yozilmadi");
    }
}
