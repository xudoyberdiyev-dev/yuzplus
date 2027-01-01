package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/** YAI: kalitlar, cheklovlar (429), PII yashirilishi (bazada va provayderga), qoʻllanmasiz savol, provayder xatosi (503), egasi roʻyxati. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
@Timeout(value = 3, unit = TimeUnit.MINUTES)
class AssistantIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Assistant assistant;

    @MockitoBean
    AssistantProvider provider;

    private record Session(Cookie cookie, long id) {}

    @BeforeEach
    void stub() {
        when(provider.source()).thenReturn("ai");
        when(provider.ask(any())).thenReturn(new AssistantProvider.Reply(AssistantProvider.Kind.ANSWER, "1. «Yangi buyurtma» ni bosing.", 120, 15));
    }

    @AfterEach
    void off() {
        feature("new_features", false);
        feature("ai_assistant", false);
    }

    private void feature(String key, boolean on) {
        jdbc.sql("INSERT INTO company_feature (key, enabled) VALUES (:k, :v) ON CONFLICT (key) DO UPDATE SET enabled = EXCLUDED.enabled")
                .param("k", key).param("v", on).update();
    }

    private void on() {
        feature("new_features", true);
        feature("ai_assistant", true);
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'AI sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session login(String role) throws Exception {
        String login = "ai" + UniqueCodes.hex(8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :login, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branch())
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Session(new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))), id);
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private static MockHttpServletRequestBuilder ask(String question, String page) {
        String body = "{\"question\":\"" + question.replace("\"", "\\\"") + "\",\"page\":\"" + page + "\"}";
        return post("/api/assistant/ask").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void anonymousIsRejected() throws Exception {
        mvc.perform(ask("Yangi buyurtma qanday?", "/orders")).andExpect(status().isUnauthorized());
        verify(provider, never()).ask(any());
    }

    @Test
    void switchesOffGive403() throws Exception {
        Session s = login("OPERATOR");
        mvc.perform(ask("Yangi buyurtma qanday?", "/orders").cookie(s.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("feature.off"));
        feature("new_features", true);
        mvc.perform(ask("Yangi buyurtma qanday?", "/orders").cookie(s.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("assistant.off"));
        verify(provider, never()).ask(any());
        mvc.perform(get("/api/auth/me").cookie(s.cookie())).andExpect(jsonPath("$.features[?(@ == 'ai_assistant')]").isEmpty());
    }

    @Test
    void answersWithMaskedQuestionAndOwnHelpfulFlag() throws Exception {
        on();
        Session s = login("OPERATOR");
        Session other = login("OPERATOR");
        MvcResult r = mvc.perform(ask("Yangi buyurtma qanday? STIR 301234567, tel +998 90 123 45 67, karta 8600 1234 5678 9012", "/orders/15?token=maxfiy")
                        .cookie(s.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answered").value(true))
                .andExpect(jsonPath("$.source").value("ai"))
                .andExpect(jsonPath("$.answer").value("1. «Yangi buyurtma» ni bosing."))
                .andExpect(jsonPath("$.remainingToday").value(19))
                .andReturn();
        ArgumentCaptor<AssistantProvider.Request> sent = ArgumentCaptor.forClass(AssistantProvider.Request.class);
        verify(provider).ask(sent.capture());
        AssistantProvider.Request req = sent.getValue();
        assertThat(req.question()).contains("[STIR]").contains("[telefon]").contains("[karta]")
                .doesNotContain("301234567").doesNotContain("8600").doesNotContain("123 45 67");
        assertThat(req.pageName()).isEqualTo("—");
        assertThat(req.snippets()).isNotEmpty().allSatisfy(h -> assertThat(h.entry().roles()).contains("OPERATOR"));
        assertThat(req.pages()).noneMatch(p -> p.contains("/cash/close"));
        assertThat(req.toString()).doesNotContain("Sinov ai").doesNotContain("Shifo Dori");

        var row = jdbc.sql("SELECT question, page, source, answered, input_tokens FROM assistant_question WHERE employee_id = :e")
                .param("e", s.id())
                .query((rs, i) -> new Object[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getInt(5)})
                .single();
        assertThat((String) row[0]).contains("[STIR]").doesNotContain("301234567").doesNotContain("8600");
        assertThat(row[1]).isEqualTo("/orders/:id");
        assertThat(row[2]).isEqualTo("ai");
        assertThat(row[3]).isEqualTo(true);
        assertThat(row[4]).isEqualTo(120);

        long id = ((Number) com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
        mvc.perform(post("/api/assistant/" + id + "/helpful").with(csrf()).cookie(other.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"helpful\":true}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/assistant/" + id + "/helpful").with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"helpful\":false}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT helpful FROM assistant_question WHERE id = :id").param("id", id).query(Boolean.class).single()).isFalse();

        // Egasi roʻyxati — faqat Direktor (settings.edit), savol yashirilgan holda
        Session director = login("DIRECTOR");
        mvc.perform(get("/api/assistant/questions").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.question =~ /.*\\[STIR\\].*/)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.question =~ /.*301234567.*/)]").isEmpty());
        mvc.perform(get("/api/assistant/questions").cookie(s.cookie())).andExpect(status().isForbidden());
    }

    @Test
    void russianLocaleUsesRussianManualSnippets() throws Exception {
        on();
        Session s = login("OPERATOR");
        mvc.perform(ask("Как создать новый заказ?", "/orders/new").cookie(s.cookie(), new Cookie("YUZPLUS_LOCALE", "ru")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answered").value(true));
        ArgumentCaptor<AssistantProvider.Request> sent = ArgumentCaptor.forClass(AssistantProvider.Request.class);
        verify(provider).ask(sent.capture());
        AssistantProvider.Request req = sent.getValue();
        assertThat(req.language()).isEqualTo("ru");
        assertThat(req.pageName()).isEqualTo("Форма нового заказа");
        assertThat(req.snippets()).isNotEmpty().allSatisfy(h -> assertThat(h.entry().roles()).contains("OPERATOR"));
        assertThat(req.snippets().getFirst().entry().title()).isEqualTo("Новый заказ: от нуля до очереди");
        assertThat(req.pages()).contains("Заказы — /orders").noneMatch(p -> p.contains("/cash/close"));

        // Lotincha (oʻzbekcha) til — oʻzbekcha parcha
        clearInvocations(provider);
        mvc.perform(ask("Yangi buyurtma qanday yaratiladi?", "/orders/new").cookie(s.cookie())).andExpect(status().isOk());
        verify(provider).ask(sent.capture());
        assertThat(sent.getValue().language()).isEqualTo("uz-Latn");
        assertThat(sent.getValue().snippets()).isNotEmpty()
                .allSatisfy(h -> assertThat(h.entry().title() + h.entry().text()).doesNotContainPattern("[\\p{IsCyrillic}]"));
        assertThat(sent.getValue().snippets().getFirst().entry().title()).startsWith("Yangi buyurtma");
    }

    @Test
    void ownerListCountsUnansweredAndNotHelpful() throws Exception {
        on();
        Session s = login("OPERATOR");
        var rnd = ThreadLocalRandom.current();
        String tag = "" + (char) ('a' + rnd.nextInt(26)) + (char) ('a' + rnd.nextInt(26)) + (char) ('a' + rnd.nextInt(26))
                + (char) ('a' + rnd.nextInt(26)) + (char) ('a' + rnd.nextInt(26));
        String q = "Yangi buyurtma qanday yaratiladi " + tag;
        MvcResult r = mvc.perform(ask(q, "/stock").cookie(s.cookie())).andExpect(status().isOk()).andReturn();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
        mvc.perform(post("/api/assistant/" + id + "/helpful").with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"helpful\":false}"))
                .andExpect(status().isOk());
        when(provider.ask(any())).thenReturn(AssistantProvider.Reply.unknown());
        mvc.perform(ask(q.toUpperCase(java.util.Locale.ROOT), "/orders/new").cookie(s.cookie())).andExpect(status().isOk())
                .andExpect(jsonPath("$.answered").value(false));

        Session director = login("DIRECTOR");
        String body = mvc.perform(get("/api/assistant/questions?days=7").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        java.util.List<java.util.Map<String, Object>> rows = com.jayway.jsonpath.JsonPath.read(body, "$");
        var mine = rows.stream().filter(m -> String.valueOf(m.get("question")).toLowerCase(java.util.Locale.ROOT).endsWith(tag)).toList();
        assertThat(mine).hasSize(1);
        assertThat(((Number) mine.getFirst().get("count")).intValue()).isEqualTo(2);
        assertThat(((Number) mine.getFirst().get("unanswered")).intValue()).isEqualTo(1);
        assertThat(((Number) mine.getFirst().get("notHelpful")).intValue()).isEqualTo(1);
        assertThat(mine.getFirst().get("lastAsked")).isNotNull();
        // Chegaradan tashqari kunlar — xato emas (1…180)
        mvc.perform(get("/api/assistant/questions?days=9999").cookie(director.cookie())).andExpect(status().isOk());
        // Kalit oʻchiq — roʻyxat ham yopiq
        feature("ai_assistant", false);
        mvc.perform(get("/api/assistant/questions").cookie(director.cookie())).andExpect(status().isForbidden());
    }

    @Test
    void questionOutsideManualIsNotSentToAi() throws Exception {
        on();
        Session s = login("PICKER");
        mvc.perform(ask("Kassani qanday yopaman va pulni topshiraman", "/").cookie(s.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answered").value(false))
                .andExpect(jsonPath("$.source").value("none"))
                .andExpect(jsonPath("$.answer").doesNotExist());
        verify(provider, never()).ask(any());
    }

    @Test
    void providerFailureIs503AndLogged() throws Exception {
        on();
        when(provider.ask(any())).thenReturn(AssistantProvider.Reply.error());
        Session s = login("OPERATOR");
        mvc.perform(ask("Yangi buyurtma qanday yaratiladi?", "/orders").cookie(s.cookie()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("assistant.unavailable"));
        assertThat(jdbc.sql("SELECT source FROM assistant_question WHERE employee_id = :e").param("e", s.id()).query(String.class).single())
                .isEqualTo("error");
    }

    @Test
    void perMinuteAndDailyLimitsGive429() throws Exception {
        on();
        Session s = login("OPERATOR");
        for (int i = 0; i < Assistant.PER_MINUTE; i++) {
            mvc.perform(ask("Yangi buyurtma qanday?", "/orders").cookie(s.cookie())).andExpect(status().isOk());
        }
        clearInvocations(provider);
        mvc.perform(ask("Yangi buyurtma qanday?", "/orders").cookie(s.cookie()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("assistant.tooFrequent"));

        Session d = login("OPERATOR");
        for (int i = 0; i < 20; i++) {
            jdbc.sql("""
                    INSERT INTO assistant_question (employee_id, role_code, page, question, source, asked_at)
                    VALUES (:e, 'OPERATOR', '/', 'eski savol', 'manual',
                            greatest(now() - interval '90 seconds', date_trunc('day', now() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent'))""")
                    .param("e", d.id())
                    .update();
        }
        mvc.perform(ask("Yangi buyurtma qanday?", "/orders").cookie(d.cookie()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("assistant.dailyLimit"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Muammo yuborish")));
        verify(provider, never()).ask(any());
    }

    @Test
    void longNumericPageDoesNotOverflowColumn() throws Exception {
        on();
        Session s = login("OPERATOR");
        mvc.perform(ask("Yangi buyurtma qanday yaratiladi?", "/1".repeat(100)).cookie(s.cookie())).andExpect(status().isOk());
        String page = jdbc.sql("SELECT page FROM assistant_question WHERE employee_id = :e").param("e", s.id()).query(String.class).single();
        assertThat(page).hasSizeLessThanOrEqualTo(200).startsWith("/:id/:id");
    }

    @Test
    void expandingUnicodeQuestionFitsColumn() throws Exception {
        on();
        Session s = login("OPERATOR");
        // «﷽» NFKC da 18 belgiga yoyiladi: 500 ta — 9000 belgi
        mvc.perform(ask("buyurtma " + "\uFDFD".repeat(480), "/orders").cookie(s.cookie())).andExpect(status().isOk());
        String q = jdbc.sql("SELECT question FROM assistant_question WHERE employee_id = :e").param("e", s.id()).query(String.class).single();
        assertThat(q).hasSizeLessThanOrEqualTo(Assistant.MAX_STORED_QUESTION);
    }

    @Test
    void globalQuotaCountsOnlyRealAiCalls() throws Exception {
        on();
        int before = assistant.globalUsed();
        Session a = login("OPERATOR");
        when(provider.ask(any())).thenReturn(AssistantProvider.Reply.error());
        mvc.perform(ask("Yangi buyurtma qanday yaratiladi?", "/orders").cookie(a.cookie())).andExpect(status().isServiceUnavailable());
        doThrow(new IllegalStateException("sinov")).when(provider).ask(any());
        mvc.perform(ask("Yangi buyurtma qanday yaratiladi?", "/orders").cookie(a.cookie())).andExpect(status().isServiceUnavailable());
        assertThat(jdbc.sql("SELECT count(*) FROM assistant_question WHERE employee_id = :e AND source = 'error'").param("e", a.id())
                .query(Long.class).single()).isEqualTo(2L);
        Session b = login("PICKER");
        mvc.perform(ask("Kassani qanday yopaman va pulni topshiraman", "/").cookie(b.cookie())).andExpect(status().isOk());
        assertThat(assistant.globalUsed()).isEqualTo(before);

        doReturn(new AssistantProvider.Reply(AssistantProvider.Kind.ANSWER, "1. Bosing.", 10, 2)).when(provider).ask(any());
        Session c = login("OPERATOR");
        mvc.perform(ask("Yangi buyurtma qanday yaratiladi?", "/orders").cookie(c.cookie())).andExpect(status().isOk());
        assertThat(assistant.globalUsed()).isEqualTo(before + 1);
    }

    @Test
    void companyDailyLimitGives429() throws Exception {
        on();
        Session filler = login("OPERATOR");
        Session s = login("OPERATOR");
        try {
            jdbc.sql("""
                    INSERT INTO assistant_question (employee_id, role_code, page, question, source, asked_at)
                    SELECT :e, 'OPERATOR', '/', 'eski savol', 'manual',
                           greatest(now() - interval '90 seconds', date_trunc('day', now() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent')
                    FROM generate_series(1, 300)""")
                    .param("e", filler.id())
                    .update();
            mvc.perform(ask("Yangi buyurtma qanday?", "/orders").cookie(s.cookie()))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("assistant.companyDailyLimit"));
            verify(provider, never()).ask(any());
        } finally {
            jdbc.sql("DELETE FROM assistant_question WHERE employee_id = :e").param("e", filler.id()).update();
        }
    }
}
