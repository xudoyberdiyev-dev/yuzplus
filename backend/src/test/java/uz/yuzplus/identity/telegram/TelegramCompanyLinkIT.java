package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.flywaydb.core.Flyway;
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
import uz.yuzplus.TestcontainersConfig;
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

    /** Faol boʻlmagan xodim: yangi kod berilmaydi; kod berilgandan keyin bloklansa — kod qabul qilinmaydi, bogʻlanish yaratilmaydi. */
    @Test
    void inactiveEmployeeCannotLink() throws Exception {
        when(bot.enabled()).thenReturn(true);
        long emp = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Faol emas', id, :h, false FROM role WHERE code = 'DIRECTOR' RETURNING id""")
                .param("l", "tgx" + UniqueCodes.hex(8)).param("h", encoder.encode(PASSWORD)).query(Long.class).single();
        jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'Sinov' WHERE id = :e").param("e", emp).update();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> approvals.newCode(emp))
                .isInstanceOf(uz.yuzplus.shared.error.YuzplusException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM telegram_link_code WHERE employee_id = :e").param("e", emp).query(Long.class).single())
                .isZero();

        // Poyga: kod bloklashdan oldin berilgan (bazaga toʻgʻridan-toʻgʻri)
        String code = UniqueCodes.hex(12) + UniqueCodes.hex(12);
        jdbc.sql("INSERT INTO telegram_link_code (code, employee_id, expires_at) VALUES (:c, :e, now() + interval '15 minutes')")
                .param("c", code).param("e", emp).update();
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
        verify(bot).send(eq(chat), org.mockito.ArgumentMatchers.contains("eskirgan"), any());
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
