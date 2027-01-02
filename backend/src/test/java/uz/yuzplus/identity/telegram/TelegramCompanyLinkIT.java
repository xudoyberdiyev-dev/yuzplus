package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.identity.employee.Employees;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;
import uz.yuzplus.UniqueCodes;

/** Telegramni ulash 2-kompaniyadan boshlab: kod «c<id>-…» koʻrinishida beriladi va /start orqali shu kompaniyada ulanadi. */
@SpringBootTest(properties = {"yuzplus.telegram.webhook-secret=tg-test-secret", "yuzplus.telegram.bot-username=yuzplus_test_bot"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TelegramCompanyLinkIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String SECRET = "tg-test-secret";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Flyway flyway;

    @Autowired
    Tenants tenants;

    @MockitoBean
    TelegramBot bot;

    @Autowired
    TelegramApprovals approvals;

    @Autowired
    Employees employees;

    @Autowired
    TransactionTemplate tx;

    @Test
    void secondCompanyCodeLinks() throws Exception {
        when(bot.enabled()).thenReturn(true);
        long id = UniqueCodes.nextInt(9_400_000, 9_400_000 + 99_999);
        Tenant b = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'TG B', :s, 'ACTIVE')")
                .param("i", id).param("s", b.schema()).update();
        jdbc.sql("CREATE SCHEMA " + b.schema()).update();
        tenants.invalidate();
        try {
            TenantMigrations.migrateCompany(flyway.getConfiguration(), b);
            String login = "tgb" + UniqueCodes.hex(8);
            TenantContext.runAs(b, () -> {
                jdbc.sql("INSERT INTO company (name) VALUES ('TG B')").update();
                jdbc.sql("""
                        INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                        SELECT :l, 'B Direktor', id, :h, false FROM role WHERE code = 'DIRECTOR'""")
                        .param("l", login).param("h", encoder.encode(PASSWORD)).update();
            });
            MvcResult in = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.company.id").value((int) id))
                    .andReturn();
            Cookie s = cookie(in);
            MvcResult r = mvc.perform(post("/api/me/telegram/link").with(csrf()).cookie(s)).andExpect(status().isOk()).andReturn();
            String code = JsonPath.read(r.getResponse().getContentAsString(), "$.code");
            assertThat(code).startsWith("c" + id + "-");

            long chat = UniqueCodes.nextLong(7_500_000_000L, 7_500_000_000L + 1_000_000_000L);
            // Boshqa yuboruvchidan (shaxsiy chat) — jim eʼtiborsiz, kod amalda qoladi
            mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"update_id\":2,\"message\":{\"message_id\":2,\"chat\":{\"id\":" + (chat + 1) + ",\"type\":\"private\"},\"from\":{\"id\":"
                            + chat + ",\"username\":\"g" + chat + "\"},\"text\":\"/start " + code + "\"}}"))
                    .andExpect(status().isOk());
            verify(bot, org.mockito.Mockito.never()).send(eq(chat + 1), any(), any());
            assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM telegram_link_code").query(Long.class).single())).isOne();

            // Guruh chatidan — kod ochiq joyda koʻrindi: jimgina bekor qilinadi, keyin shaxsiy chatdan ham ulanmaydi
            long group = -1_000_000_000_000L - chat;
            mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"update_id\":1,\"message\":{\"message_id\":1,\"chat\":{\"id\":" + group + ",\"type\":\"group\"},\"from\":{\"id\":"
                            + chat + ",\"username\":\"g" + chat + "\"},\"text\":\"/start " + code + "\"}}"))
                    .andExpect(status().isOk());
            verify(bot, org.mockito.Mockito.never()).send(eq(group), any(), any());
            assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM telegram_link_code").query(Long.class).single())).isZero();
            mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"update_id\":3,\"message\":{\"message_id\":3,\"chat\":{\"id\":" + chat + ",\"type\":\"private\"},\"from\":{\"id\":" + chat
                            + ",\"username\":\"u" + chat + "\"},\"text\":\"/start " + code + "\"}}"))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/me/telegram").cookie(s)).andExpect(jsonPath("$.linked").value(false));
            TenantContext.runAs(b, () -> assertThat(jdbc.sql("SELECT count(*) FROM employee_telegram").query(Long.class).single()).isZero());
            assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM telegram_link_code").query(Long.class).single())).isZero();

            // Kanal posti (channel_post) ham — kod bekor qilinadi, javob yozilmaydi
            String channelCode = JsonPath.read(mvc.perform(post("/api/me/telegram/link").with(csrf()).cookie(s)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(), "$.code");
            long channel = group - 1;
            mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"update_id\":4,\"channel_post\":{\"message_id\":4,\"chat\":{\"id\":" + channel + ",\"type\":\"channel\"},"
                            + "\"text\":\"/start " + channelCode + "\"}}"))
                    .andExpect(status().isOk());
            verify(bot, org.mockito.Mockito.never()).send(eq(channel), any(), any());
            assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM telegram_link_code").query(Long.class).single())).isZero();

            code = JsonPath.read(mvc.perform(post("/api/me/telegram/link").with(csrf()).cookie(s)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(), "$.code");
            mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"update_id\":1,\"message\":{\"message_id\":1,\"chat\":{\"id\":" + chat + ",\"type\":\"private\"},\"from\":{\"id\":" + chat
                            + ",\"username\":\"u" + chat + "\"},\"text\":\"/start " + code + "\"}}"))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/me/telegram").cookie(s))
                    .andExpect(jsonPath("$.linked").value(true))
                    .andExpect(jsonPath("$.username").value("u" + chat));
            assertThat(jdbc.sql("SELECT count(*) FROM employee_telegram WHERE chat_id = :c").param("c", chat).query(Long.class).single())
                    .isZero();
        } finally {
            jdbc.sql("DELETE FROM platform.telegram_route WHERE company_id = :c").param("c", id).update();
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", id).update();
            jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", id).update();
            jdbc.sql("DROP SCHEMA " + b.schema() + " CASCADE").update();
            tenants.invalidate();
        }
    }

    /** Faol boʻlmagan xodim: yangi kod berilmaydi (403); kod berilgandan keyin bloklansa — kod qabul qilinmaydi, bogʻlanish yaratilmaydi. */
    @Test
    void inactiveEmployeeCannotLink() throws Exception {
        when(bot.enabled()).thenReturn(true);
        long emp = employee("tgx");
        try {
            jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'Sinov' WHERE id = :e").param("e", emp).update();
            assertThatThrownBy(() -> approvals.newCode(emp, () -> true)).isInstanceOfSatisfying(YuzplusException.class, e -> {
                assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(e.code()).isEqualTo("auth.blocked");
            });
            assertThat(codes(emp)).isZero();

            // Kod bloklashdan oldin berilgan (bazaga toʻgʻridan-toʻgʻri)
            String code = code(emp);
            long chat = UniqueCodes.nextLong(8_600_000_000L, 8_600_000_000L + 1_000_000_000L);
            mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"update_id\":5,\"message\":{\"message_id\":5,\"chat\":{\"id\":" + chat + ",\"type\":\"private\"},\"from\":{\"id\":"
                                    + chat + ",\"username\":\"x" + chat + "\"},\"text\":\"/start " + code + "\"}}"))
                    .andExpect(status().isOk());
            assertThat(jdbc.sql("SELECT count(*) FROM employee_telegram WHERE employee_id = :e OR chat_id = :c").param("e", emp).param("c", chat)
                    .query(Long.class).single()).isZero();
            assertThat(TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.telegram_route WHERE chat_id = :c")
                    .param("c", chat).query(Long.class).single())).isZero();
            assertThat(codes(emp)).isZero();
            verify(bot).send(eq(chat), org.mockito.ArgumentMatchers.contains("eskirgan"), any());
        } finally {
            drop(emp);
        }
    }

    /** Parallel: bogʻlash ochiq turganda seanslarni tugatish yoki uzish — kutadi, keyin bogʻlanish va kodlar oʻchadi. */
    @Test
    void endSessionsAndUnlinkAfterConcurrentLinkRemoveIt() throws Exception {
        long dir = employee("tgd");
        try {
            removedAfterConcurrentLink(emp -> employees.endSessions(new Actor(dir, null, true), emp, null));
            removedAfterConcurrentLink(emp -> employees.endOwnDevices(emp));
            removedAfterConcurrentLink(emp -> approvals.unlink(emp));
        } finally {
            drop(dir);
        }
    }

    private void removedAfterConcurrentLink(java.util.function.LongConsumer action) throws Exception {
        long emp = employee("tgl");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            String code = code(emp);
            code(emp);
            long chat = UniqueCodes.nextLong(8_700_000_000L, 8_700_000_000L + 1_000_000_000L);
            CountDownLatch linked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<String> link = pool.submit(() -> TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> {
                String answer = approvals.link(chat, "r" + chat, code);
                linked.countDown();
                await(release);
                return answer;
            })));
            assertThat(linked.await(30, TimeUnit.SECONDS)).isTrue();
            AtomicLong pid = new AtomicLong();
            Future<?> ending = pool.submit(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(st -> {
                pid.set(backendPid());
                action.accept(emp);
            })));
            awaitLockWait(pid, ending);
            release.countDown();
            assertThat(link.get(30, TimeUnit.SECONDS)).startsWith("✓");
            ending.get(30, TimeUnit.SECONDS);
            assertThat(links(emp)).isZero();
            assertThat(codes(emp)).isZero();
        } finally {
            release(pool);
            drop(emp);
        }
    }

    /** Parallel: bogʻlash tranzaksiyasi ochiq turganda bloklash — bloklash kutadi va bogʻlanishni oʻchiradi (auditda qayd etiladi). */
    @Test
    void blockAfterConcurrentLinkRemovesIt() throws Exception {
        long dir = employee("tgd");
        long emp = employee("tgl");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            String code = code(emp);
            long chat = UniqueCodes.nextLong(8_700_000_000L, 8_700_000_000L + 1_000_000_000L);
            CountDownLatch linked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<String> link = pool.submit(() -> TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> {
                String answer = approvals.link(chat, "r" + chat, code);
                linked.countDown();
                await(release);
                return answer;
            })));
            assertThat(linked.await(30, TimeUnit.SECONDS)).isTrue();
            AtomicLong blockPid = new AtomicLong();
            Future<?> block = pool.submit(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(st -> {
                blockPid.set(backendPid());
                employees.block(new Actor(dir, null, true), emp, "sinov", null);
            })));
            awaitLockWait(blockPid, block);
            release.countDown();
            assertThat(link.get(30, TimeUnit.SECONDS)).startsWith("✓");
            block.get(30, TimeUnit.SECONDS);

            assertThat(links(emp)).isZero();
            assertThat(codes(emp)).isZero();
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM audit_log WHERE action = 'employee.block' AND entity_id = :e
                      AND new_value ->> 'telegramUnlinked' = 'true'""").param("e", String.valueOf(emp)).query(Long.class).single())
                    .isOne();
        } finally {
            release(pool);
            drop(emp, dir);
        }
    }

    /** Parallel: bloklash tranzaksiyasi ochiq turganda /start va yangi kod — kutadi, keyin rad etiladi; bogʻlanish va kod qolmaydi. */
    @Test
    void linkAndNewCodeDuringConcurrentBlockAreRejected() throws Exception {
        when(bot.enabled()).thenReturn(true);
        long dir = employee("tgd");
        long emp = employee("tgk");
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            String code = code(emp);
            long chat = UniqueCodes.nextLong(8_800_000_000L, 8_800_000_000L + 1_000_000_000L);
            CountDownLatch blocked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> block = pool.submit(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(st -> {
                employees.block(new Actor(dir, null, true), emp, "sinov", null);
                blocked.countDown();
                await(release);
            })));
            assertThat(blocked.await(30, TimeUnit.SECONDS)).isTrue();
            AtomicLong linkPid = new AtomicLong();
            Future<String> link = pool.submit(() -> TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> {
                linkPid.set(backendPid());
                return approvals.link(chat, "r" + chat, code);
            })));
            AtomicLong codePid = new AtomicLong();
            Future<?> newCode = pool.submit(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(st -> {
                codePid.set(backendPid());
                approvals.newCode(emp, () -> true);
            })));
            awaitLockWait(linkPid, link);
            awaitLockWait(codePid, newCode);
            release.countDown();
            block.get(30, TimeUnit.SECONDS);
            assertThat(link.get(30, TimeUnit.SECONDS)).contains("eskirgan");
            assertThatThrownBy(() -> newCode.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(YuzplusException.class)
                    .satisfies(t -> assertThat(((YuzplusException) t.getCause()).code()).isEqualTo("auth.blocked"));

            assertThat(links(emp)).isZero();
            assertThat(codes(emp)).isZero();
        } finally {
            release(pool);
            drop(emp, dir);
        }
    }

    /** Parallel: yangi kod tranzaksiyasi ochiq turganda bloklash — kutadi va kodni oʻchiradi; blokdan chiqarilgach ham eski kod ishlamaydi. */
    @Test
    void blockAfterConcurrentNewCodeRemovesCode() throws Exception {
        when(bot.enabled()).thenReturn(true);
        long dir = employee("tgd");
        long emp = employee("tgn");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch made = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<String> newCode = pool.submit(() -> TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> {
                String c = approvals.newCode(emp, () -> true).code();
                made.countDown();
                await(release);
                return c;
            })));
            assertThat(made.await(30, TimeUnit.SECONDS)).isTrue();
            AtomicLong blockPid = new AtomicLong();
            Future<?> block = pool.submit(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(st -> {
                blockPid.set(backendPid());
                employees.block(new Actor(dir, null, true), emp, "sinov", null);
            })));
            awaitLockWait(blockPid, block);
            release.countDown();
            String code = newCode.get(30, TimeUnit.SECONDS);
            block.get(30, TimeUnit.SECONDS);
            assertThat(codes(emp)).isZero();

            // Blokdan chiqarilgach — eski kod qayta kuchga kirmaydi
            TenantContext.runAs(Tenant.DEFAULT, () -> employees.unblock(new Actor(dir, null, true), emp, null));
            long chat = UniqueCodes.nextLong(8_900_000_000L, 8_900_000_000L + 1_000_000_000L);
            String answer = TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> approvals.link(chat, "r" + chat, code)));
            assertThat(answer).contains("eskirgan");
            assertThat(links(emp)).isZero();
        } finally {
            release(pool);
            drop(emp, dir);
        }
    }

    /** Parallel: bitta xodimga ikki yangi kod — ikkinchisi birinchisini kutadi va almashtiradi; faqat oxirgi kod amal qiladi. */
    @Test
    void concurrentNewCodesLeaveSingleCode() throws Exception {
        when(bot.enabled()).thenReturn(true);
        long emp = employee("tgp");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch made = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<String> first = pool.submit(() -> TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> {
                String c = approvals.newCode(emp, () -> true).code();
                made.countDown();
                await(release);
                return c;
            })));
            assertThat(made.await(30, TimeUnit.SECONDS)).isTrue();
            AtomicLong secondPid = new AtomicLong();
            Future<String> second = pool.submit(() -> TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(st -> {
                secondPid.set(backendPid());
                return approvals.newCode(emp, () -> true).code();
            })));
            awaitLockWait(secondPid, second);
            release.countDown();
            String old = first.get(30, TimeUnit.SECONDS);
            String last = second.get(30, TimeUnit.SECONDS);
            assertThat(last).isNotEqualTo(old);
            assertThat(jdbc.sql("SELECT code FROM telegram_link_code WHERE employee_id = :e").param("e", emp).query(String.class).list())
                    .containsExactly(last);
        } finally {
            release(pool);
            drop(emp);
        }
    }

    /** Blokdan chiqarish: bloklangan paytda qolib ketgan bogʻlanish va kodlar ham oʻchiriladi — qayta bogʻlash kerak. */
    @Test
    void unblockDropsStaleTelegramLink() {
        long dir = employee("tgd");
        long emp = employee("tgu");
        try {
            jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'Sinov' WHERE id = :e").param("e", emp).update();
            long chat = UniqueCodes.nextLong(9_000_000_000L, 9_000_000_000L + 1_000_000_000L);
            jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id, username) VALUES (:e, :c, 'eski')").param("e", emp).param("c", chat)
                    .update();
            code(emp);
            TenantContext.runAs(Tenant.DEFAULT, () -> employees.unblock(new Actor(dir, null, true), emp, null));
            assertThat(links(emp)).isZero();
            assertThat(codes(emp)).isZero();
            // Auditda: oldingi holat — qulf ostida oʻqilgani, Telegram uzilgani belgilanadi
            assertThat(jdbc.sql("""
                    SELECT (old_value ->> 'status') || '/' || (new_value ->> 'status') || '/' || coalesce(new_value ->> 'telegramUnlinked', '-')
                    FROM audit_log WHERE action = 'employee.unblock' AND entity_id = :e ORDER BY id DESC LIMIT 1""")
                    .param("e", String.valueOf(emp)).query(String.class).single()).isEqualTo("BLOCKED/ACTIVE/true");
        } finally {
            drop(emp, dir);
        }
    }

    private long employee(String prefix) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Sinov TG', id, :h, false FROM role WHERE code = 'DIRECTOR' RETURNING id""")
                .param("l", prefix + UniqueCodes.hex(8)).param("h", encoder.encode(PASSWORD)).query(Long.class).single();
    }

    private String code(long emp) {
        String code = UniqueCodes.hex(12) + UniqueCodes.hex(12);
        jdbc.sql("INSERT INTO telegram_link_code (code, employee_id, expires_at) VALUES (:c, :e, now() + interval '15 minutes')")
                .param("c", code).param("e", emp).update();
        return code;
    }

    private long codes(long emp) {
        return jdbc.sql("SELECT count(*) FROM telegram_link_code WHERE employee_id = :e").param("e", emp).query(Long.class).single();
    }

    private long links(long emp) {
        return jdbc.sql("SELECT count(*) FROM employee_telegram WHERE employee_id = :e").param("e", emp).query(Long.class).single();
    }

    private long backendPid() {
        return jdbc.sql("SELECT pg_backend_pid()").query(Long.class).single();
    }

    /** Ikkinchi tranzaksiya qulf kutishga tushguncha (pg_locks) yoki tugaguncha kutadi — tartib tasodifga bogʻliq emas. */
    private void awaitLockWait(AtomicLong pid, Future<?> task) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            if (task.isDone()) {
                return;
            }
            long p = pid.get();
            if (p != 0 && jdbc.sql("SELECT count(*) FROM pg_locks WHERE pid = :p AND NOT granted").param("p", (int) p).query(Long.class)
                    .single() > 0) {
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

    private static void release(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        pool.awaitTermination(30, TimeUnit.SECONDS);
    }

    private void drop(long... ids) {
        for (long e : ids) {
            jdbc.sql("DELETE FROM employee_telegram WHERE employee_id = :e").param("e", e).update();
            jdbc.sql("DELETE FROM telegram_link_code WHERE employee_id = :e").param("e", e).update();
            jdbc.sql("DELETE FROM mobile_device_token WHERE employee_id = :e").param("e", e).update();
            jdbc.sql("DELETE FROM employee WHERE id = :e").param("e", e).update();
        }
    }

    /** Webhook: sir tekshirilmaguncha tana oʻqilmaydi; katta tana — eʼtiborsiz (200); oddiy yangilanish — 200. */
    @Test
    void webhookChecksSecretBeforeReadingAndLimitsBody() throws Exception {
        byte[] big = new byte[2 * 1024 * 1024];
        java.util.Arrays.fill(big, (byte) ' ');
        MvcResult noSecret = mvc.perform(post("/api/telegram/webhook").contentType(MediaType.APPLICATION_JSON).content(big))
                .andExpect(status().isForbidden()).andReturn();
        assertThat(noSecret.getRequest().getInputStream().readAllBytes()).hasSize(big.length);
        MvcResult wrong = mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", "boshqa")
                        .contentType(MediaType.APPLICATION_JSON).content(big))
                .andExpect(status().isForbidden()).andReturn();
        assertThat(wrong.getRequest().getInputStream().readAllBytes()).hasSize(big.length);

        mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET).contentType(MediaType.APPLICATION_JSON)
                        .content(big))
                .andExpect(status().isOk());
        mvc.perform(post("/api/telegram/webhook").header("X-Telegram-Bot-Api-Secret-Token", SECRET).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"update_id\":5}"))
                .andExpect(status().isOk());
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
