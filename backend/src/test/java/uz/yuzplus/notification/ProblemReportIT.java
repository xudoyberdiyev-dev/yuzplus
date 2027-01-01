package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.error.SystemErrors.TelegramDelivery;
import uz.yuzplus.UniqueCodes;

/** TK-14: muammo yuborish — ruxsat, fayl turi/hajmi, daqiqalik va kunlik cheklov, Telegram (soxta) izohi va audit. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
@Timeout(value = 3, unit = TimeUnit.MINUTES)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProblemReportIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @MockitoBean
    ProblemTelegram telegram;

    private record Session(Cookie cookie, long id) {}

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Muammo sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session login(String role) throws Exception {
        String login = "fb" + UniqueCodes.hex(8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov <b>' || :login, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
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

    private static MockMultipartHttpServletRequestBuilder send(byte[] file, String contentType) {
        MockMultipartHttpServletRequestBuilder b = multipart("/api/feedback/problem");
        b.file(new MockMultipartFile("file", "ekran.png", contentType, file));
        return b;
    }

    private long audits(long employeeId) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE employee_id = :e AND action = 'feedback.problem'")
                .param("e", employeeId)
                .query(Long.class)
                .single();
    }

    @Test
    void anonymousIsRejected() throws Exception {
        mvc.perform(send(PNG, "image/png").with(csrf())).andExpect(status().isUnauthorized());
        verify(telegram, never()).send(any(), anyString(), anyString());
    }

    @Test
    void sendsPhotoWithServerSideIdentityAndAudits() throws Exception {
        when(telegram.send(any(), anyString(), anyString())).thenReturn(TelegramDelivery.SENT);
        Session s = login("OPERATOR");
        mvc.perform(send(PNG, "image/png").param("page", "/orders/15?token=maxfiy#x").param("comment", "Saqlash tugmasi\u0007 ishlamayapti")
                        .param("screen", "1920×1080").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delivered").value(true));
        ArgumentCaptor<String> caption = ArgumentCaptor.forClass(String.class);
        verify(telegram).send(eq(PNG), eq("image/png"), caption.capture());
        assertThat(caption.getValue())
                .contains("Sinov <b>fb")
                .contains("Shifo Dori")
                .contains("Sahifa: /orders/15\n")
                .contains("Ekran: 1920×1080")
                .contains("Izoh:\n│ Saqlash tugmasi ishlamayapti")
                .doesNotContain("maxfiy")
                .hasSizeLessThanOrEqualTo(1024);
        assertThat(audits(s.id())).isEqualTo(1);
        String saved = jdbc.sql("SELECT new_value ->> 'page' FROM audit_log WHERE employee_id = :e AND action = 'feedback.problem'")
                .param("e", s.id())
                .query(String.class)
                .single();
        assertThat(saved).isEqualTo("/orders/15");

        // daqiqasiga 1 ta
        clearInvocations(telegram);
        mvc.perform(send(JPEG, "image/jpeg").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("feedback.tooFrequent"));
        verify(telegram, never()).send(any(), anyString(), anyString());
    }

    @Test
    void rejectsWrongTypeSizeAndLongComment() throws Exception {
        Session s = login("WAREHOUSE_MANAGER");
        mvc.perform(send("<html><script>".getBytes(), "image/png").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("feedback.fileType"));
        byte[] big = new byte[2 * 1024 * 1024 + 1];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        mvc.perform(send(big, "image/png").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("feedback.fileSize"));
        mvc.perform(send(PNG, "image/png").param("comment", "a".repeat(2001)).with(csrf()).cookie(s.cookie()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("feedback.commentLength"));
        mvc.perform(send(PNG, "image/png").param("page", "/" + "p".repeat(1000)).with(csrf()).cookie(s.cookie()))
                .andExpect(status().isBadRequest());
        mvc.perform(send(PNG, "image/png").param("comment", "a".repeat(501)).with(csrf()).cookie(s.cookie()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("feedback.commentLength"));
        verify(telegram, never()).send(any(), anyString(), anyString());
        assertThat(audits(s.id())).isZero();
    }

    @Test
    void notConfiguredIsAcceptedButNotDelivered() throws Exception {
        when(telegram.send(any(), anyString(), anyString())).thenReturn(TelegramDelivery.NOT_CONFIGURED);
        Session s = login("OPERATOR");
        mvc.perform(send(JPEG, "image/jpeg").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delivered").value(false));
        assertThat(audits(s.id())).isEqualTo(1);
    }

    @Test
    void dailyLimitPerEmployee() throws Exception {
        Session s = login("OPERATOR");
        for (int i = 0; i < ProblemReports.PER_DAY; i++) {
            jdbc.sql("INSERT INTO audit_log (employee_id, action, entity_type, occurred_at) VALUES (:e, 'feedback.problem', 'feedback', greatest(now() - interval '90 seconds', date_trunc('day', now() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent'))")
                    .param("e", s.id())
                    .update();
        }
        mvc.perform(send(PNG, "image/png").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("feedback.dailyLimit"));
        verify(telegram, never()).send(any(), anyString(), anyString());
    }

    @Test
    void parallelSubmitsFromOneEmployeePassOnlyOnce() throws Exception {
        when(telegram.send(any(), anyString(), anyString())).thenReturn(TelegramDelivery.SENT);
        Session s = login("OPERATOR");
        int n = 6;
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                results.add(pool.submit(() -> {
                    go.await();
                    return mvc.perform(send(PNG, "image/png").with(csrf()).cookie(s.cookie())).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : results) {
                codes.add(f.get());
            }
            assertThat(codes).containsOnly(200, 429);
            assertThat(codes.stream().filter(c -> c == 200).count()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(audits(s.id())).isEqualTo(1);
    }

    /** Oxirida: kompaniyaning bugungi hisobini toʻldiradi (audit jurnalidan oʻchirib boʻlmaydi). */
    @Test
    @Order(Integer.MAX_VALUE)
    void companyDailyLimit() throws Exception {
        Session s = login("OPERATOR");
        for (int i = 0; i < ProblemReports.PER_COMPANY_DAY; i++) {
            jdbc.sql("INSERT INTO audit_log (employee_id, action, entity_type, occurred_at) VALUES (NULL, 'feedback.problem', 'feedback', greatest(now() - interval '90 seconds', date_trunc('day', now() AT TIME ZONE 'Asia/Tashkent') AT TIME ZONE 'Asia/Tashkent'))").update();
        }
        mvc.perform(send(PNG, "image/png").with(csrf()).cookie(s.cookie()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("feedback.companyDailyLimit"));
        verify(telegram, never()).send(any(), anyString(), anyString());
    }
}
