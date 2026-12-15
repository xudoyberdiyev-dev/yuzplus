package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.ZoneId;
import java.time.ZonedDateTime;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;

/**
 * CHT (egasi 11.12.2026): hujjat izohlari (ruxsat va filial), @belgilash bildirishnomasi, javob, qidiruv (faqat a'zo/ko'ra
 * oladigan), hujjat kartochkasi, Telegram eslatma navbati (idempotent, jim soat), haydovchi cheklovi, ovozli xabar hajmi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ChatIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    ChatReminders reminders;

    private record Session(Cookie cookie, long id, long branchId) {}

    private static String uid() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Chat sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session login(String role, long branchId) throws Exception {
        String login = "cht" + uid();
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :login, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login).param("b", branchId).param("hash", encoder.encode(PASSWORD)).param("role", role)
                .query(Long.class).single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Session(new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))), id, branchId);
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private record Order(long id, String number) {}

    private Order order(long branchId, long createdBy) {
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branchId).param("n", "Ombor " + uid())
                .query(Long.class).single();
        long c = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L))).param("n", "Shifo " + uid())
                .query(Long.class).single();
        String number = "BY-CHT-" + (100000 + ThreadLocalRandom.current().nextInt(899999));
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total,
                                         created_by)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'DRAFT', 18400000, :e) RETURNING id""")
                .param("n", number).param("b", branchId).param("w", w).param("c", c).param("e", createdBy)
                .query(Long.class).single();
        return new Order(o, number);
    }

    private MvcResult postJson(Session s, String url, String body, int expected) throws Exception {
        return mvc.perform(post(url).with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON).content(body.replace("'", "\"")))
                .andExpect(status().is(expected))
                .andReturn();
    }

    private static long num(MvcResult r, String path) throws Exception {
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), path)).longValue();
    }

    private long notifications(long employee, String dedup) {
        return jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND dedup_key = :d").param("e", employee).param("d", dedup)
                .query(Long.class).single();
    }

    @Test
    void docCommentsFollowDocumentAccessAndNotifyOwnersAndMentions() throws Exception {
        long a = branch();
        long b = branch();
        Session operator = login("OPERATOR", a);
        Session keeper = login("WAREHOUSE_MANAGER", a);
        Session manager = login("BRANCH_MANAGER", a);
        Session accountant = login("ACCOUNTANT", a);
        Session other = login("WAREHOUSE_MANAGER", b);
        Order o = order(a, operator.id());
        String url = "/api/messages/docs/ORDER/" + o.id() + "/comments";

        mvc.perform(get(url).cookie(keeper.cookie())).andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0)).andExpect(jsonPath("$.doc.number").value(o.number()));
        long msg = num(postJson(keeper, url, "{'kind':'MESSAGE','body':'Paratsetamol yetmayapti','mentionIds':[" + manager.id() + "]}", 201),
                "$.messageId");
        // Hujjat egasi (yaratuvchi) — «yangi izoh», belgilangan — «sizni belgiladi» (alohida), Telegram navbati.
        assertThat(notifications(operator.id(), "comment-" + msg)).isEqualTo(1);
        assertThat(notifications(manager.id(), "mention-" + msg)).isEqualTo(1);
        assertThat(notifications(manager.id(), "comment-" + msg)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM msg_reminder WHERE kind = 'MENTION' AND message_id = :m AND employee_id = :e")
                .param("m", msg).param("e", manager.id()).query(Long.class).single()).isEqualTo(1);

        mvc.perform(get(url).cookie(operator.cookie())).andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.messages[0].mentions[0].id").value(manager.id()));
        mvc.perform(get("/api/messages/docs/ORDER/" + o.id() + "/count").cookie(manager.cookie())).andExpect(jsonPath("$.count").value(1));
        // Ruxsatsiz (orders.view yo'q) va boshqa filial — 404; yozish ham.
        mvc.perform(get(url).cookie(accountant.cookie())).andExpect(status().isNotFound());
        mvc.perform(get(url).cookie(other.cookie())).andExpect(status().isNotFound());
        postJson(other, url, "{'kind':'MESSAGE','body':'x'}", 404);
        // Suhbat orqali ham (thread id bilan) — 404.
        long thread = jdbc.sql("SELECT id FROM msg_thread WHERE doc_type = 'ORDER' AND doc_id = :o").param("o", o.id()).query(Long.class).single();
        mvc.perform(get("/api/messages/threads/" + thread).cookie(other.cookie())).andExpect(status().isNotFound());
        // Boshqa filial xodimini belgilash — taqiqlangan; topshiriq — izohda yo'q.
        postJson(keeper, url, "{'kind':'MESSAGE','body':'y','mentionIds':[" + other.id() + "]}", 403);
        postJson(keeper, url, "{'kind':'TASK','taskTitle':'t'}", 400);
        // Belgilangan suhbatlar ro'yxatida ko'rinadi (qatnashchi bo'ldi).
        mvc.perform(get("/api/messages/threads").cookie(manager.cookie()))
                .andExpect(jsonPath("$.items[?(@.id == " + thread + ")].doc.number").value(o.number()));
        // Hujjat kartochkasi: ko'ra oladigan — bor, boshqa filial — yo'q.
        mvc.perform(get("/api/messages/doc-cards").param("numbers", o.number(), "KR-XX-000001", "salom").cookie(keeper.cookie()))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].amount").value("18400000.00"))
                .andExpect(jsonPath("$[0].status").value("DRAFT"));
        mvc.perform(get("/api/messages/doc-cards").param("numbers", o.number()).cookie(other.cookie())).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void replySearchAndMentionsInThreads() throws Exception {
        long a = branch();
        Session x = login("WAREHOUSE_MANAGER", a);
        Session y = login("OPERATOR", a);
        Session z = login("OPERATOR", a);
        String word = "sitramon" + uid();
        MvcResult r = postJson(x, "/api/messages/threads",
                "{'audience':'PERSON','employeeIds':[" + y.id() + "],'message':{'kind':'MESSAGE','body':'" + word + " qoldigʻi kam'}}", 201);
        long thread = num(r, "$.threadId");
        long first = num(r, "$.messageId");
        long reply = num(postJson(y, "/api/messages/threads/" + thread + "/messages",
                "{'kind':'MESSAGE','body':'Ha, kirim keladi','replyToId':" + first + ",'mentionIds':[" + x.id() + "]}", 201), "$.messageId");
        mvc.perform(get("/api/messages/threads/" + thread).cookie(x.cookie()))
                .andExpect(jsonPath("$.messages[?(@.id == " + reply + ")].replyTo.id").value((int) first))
                .andExpect(jsonPath("$.messages[?(@.id == " + reply + ")].replyTo.text").value(word + " qoldigʻi kam"));
        // Qatnashchi bo'lmagan xodimni belgilash — 400; boshqa suhbat xabariga javob — 400.
        postJson(x, "/api/messages/threads/" + thread + "/messages", "{'kind':'MESSAGE','body':'a','mentionIds':[" + z.id() + "]}", 400);
        long otherThread = num(postJson(z, "/api/messages/threads",
                "{'audience':'PERSON','employeeIds':[" + x.id() + "],'message':{'kind':'MESSAGE','body':'boshqa'}}", 201), "$.threadId");
        long otherMsg = jdbc.sql("SELECT max(id) FROM msg_message WHERE thread_id = :t").param("t", otherThread).query(Long.class).single();
        postJson(y, "/api/messages/threads/" + thread + "/messages", "{'kind':'MESSAGE','body':'b','replyToId':" + otherMsg + "}", 400);
        // O'chirilgan xabarga javob — «o'chirilgan».
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/messages/" + first).with(csrf())
                .cookie(x.cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/messages/threads/" + thread).cookie(y.cookie()))
                .andExpect(jsonPath("$.messages[?(@.id == " + reply + ")].replyTo.deleted").value(true));
        // Qidiruv: faqat a'zo suhbatlar.
        mvc.perform(get("/api/messages/search").param("q", "kirim keladi").cookie(x.cookie()))
                .andExpect(jsonPath("$.hits[0].messageId").value((int) reply)).andExpect(jsonPath("$.threads[0].id").value((int) thread));
        mvc.perform(get("/api/messages/search").param("q", "kirim keladi").cookie(z.cookie())).andExpect(jsonPath("$.hits.length()").value(0));
        mvc.perform(get("/api/messages/search").param("q", "k").cookie(x.cookie())).andExpect(jsonPath("$.hits.length()").value(0));
        assertThat(notifications(x.id(), "mention-" + reply)).isEqualTo(1);
    }

    @Test
    void telegramRemindersAreQueuedOncePerUnreadStreakAndQuietHoursRespected() throws Exception {
        long a = branch();
        Session x = login("WAREHOUSE_MANAGER", a);
        Session y = login("OPERATOR", a);
        jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id) VALUES (:e, :c)").param("e", y.id())
                .param("c", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)).update();
        MvcResult r = postJson(x, "/api/messages/threads",
                "{'audience':'PERSON','employeeIds':[" + y.id() + "],'message':{'kind':'MESSAGE','body':'birinchi'}}", 201);
        long thread = num(r, "$.threadId");
        String count = "SELECT count(*) FROM msg_reminder r JOIN msg_message m ON m.id = r.message_id WHERE r.kind = 'UNREAD' AND m.thread_id = :t";
        reminders.enqueue();
        assertThat(jdbc.sql(count).param("t", thread).query(Long.class).single()).isZero(); // hali 30 daqiqa o'tmagan
        jdbc.sql("UPDATE msg_message SET created_at = now() - interval '31 minutes' WHERE thread_id = :t").param("t", thread).update();
        reminders.enqueue();
        reminders.enqueue();
        assertThat(jdbc.sql(count).param("t", thread).query(Long.class).single()).isEqualTo(1);
        postJson(x, "/api/messages/threads/" + thread + "/messages", "{'kind':'MESSAGE','body':'ikkinchi'}", 201);
        jdbc.sql("UPDATE msg_message SET created_at = now() - interval '31 minutes' WHERE thread_id = :t").param("t", thread).update();
        reminders.enqueue();
        assertThat(jdbc.sql(count).param("t", thread).query(Long.class).single()).isEqualTo(1); // o'sha o'qilmagan to'plam — bir marta
        reminders.deliver(); // bot sozlanmagan — yuborilmaydi, lekin navbatdan chiqadi (qayta urinmaydi)
        assertThat(jdbc.sql("SELECT count(*) FROM msg_reminder r JOIN msg_message m ON m.id = r.message_id WHERE m.thread_id = :t AND r.sent_at IS NULL")
                .param("t", thread).query(Long.class).single()).isZero();
        ZoneId tz = ZoneId.of("Asia/Tashkent");
        assertThat(ChatReminders.quiet(ZonedDateTime.of(2026, 12, 12, 22, 0, 0, 0, tz))).isTrue();
        assertThat(ChatReminders.quiet(ZonedDateTime.of(2026, 12, 12, 7, 59, 0, 0, tz))).isTrue();
        assertThat(ChatReminders.quiet(ZonedDateTime.of(2026, 12, 12, 8, 0, 0, 0, tz))).isFalse();
        assertThat(ChatReminders.quiet(ZonedDateTime.of(2026, 12, 12, 21, 59, 0, 0, tz))).isFalse();
    }

    @Test
    void driverWritesOnlyToAllowedRolesAndVoiceIsLimited() throws Exception {
        long a = branch();
        Session driver = login("DRIVER", a);
        Session keeper = login("WAREHOUSE_MANAGER", a);
        Session accountant = login("ACCOUNTANT", a);
        MvcResult r = mvc.perform(get("/api/messages/recipients").cookie(driver.cookie())).andExpect(status().isOk()).andReturn();
        List<String> roles = JsonPath.read(r.getResponse().getContentAsString(), "$.people[*].roleCode");
        assertThat(roles).isNotEmpty().allMatch(c -> List.of("WAREHOUSE_MANAGER", "OPERATOR", "BRANCH_MANAGER").contains(c));
        postJson(driver, "/api/messages/threads",
                "{'audience':'PERSON','employeeIds':[" + accountant.id() + "],'message':{'kind':'MESSAGE','body':'salom'}}", 403);
        postJson(driver, "/api/messages/threads",
                "{'audience':'PERSON','employeeIds':[" + keeper.id() + "],'message':{'kind':'MESSAGE','body':'yoʻldaman'}}", 201);
        byte[] big = new byte[5 * 1024 * 1024 + 1];
        mvc.perform(multipart("/api/messages/files").file(new MockMultipartFile("file", "ovoz.m4a", "audio/mp4", big)).with(csrf())
                .cookie(driver.cookie())).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/messages/files").file(new MockMultipartFile("file", "ovoz.m4a", "audio/mp4", new byte[2048])).with(csrf())
                .cookie(driver.cookie())).andExpect(status().isCreated()).andExpect(jsonPath("$.audio").value(true));
    }

    /** XV-14: biriktirilmagan fayllar kvotasi va xavfsiz tur (boshqaruv belgili tur — application/octet-stream). */
    @Test
    void pendingFilesQuotaAndSafeContentType() throws Exception {
        Session me = login("OPERATOR", branch());
        mvc.perform(multipart("/api/messages/files").file(new MockMultipartFile("file", "a.txt", "text/html<script>", new byte[16]))
                        .with(csrf()).cookie(me.cookie()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.contentType").value("application/octet-stream"));
        for (int i = 1; i < Messages.MAX_PENDING_FILES; i++) {
            mvc.perform(multipart("/api/messages/files").file(new MockMultipartFile("file", "f" + i + ".txt", "text/plain", new byte[16]))
                    .with(csrf()).cookie(me.cookie())).andExpect(status().isCreated());
        }
        mvc.perform(multipart("/api/messages/files").file(new MockMultipartFile("file", "ortiqcha.txt", "text/plain", new byte[16]))
                        .with(csrf()).cookie(me.cookie()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("messages.fileQuota"));
    }
}
