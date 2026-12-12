package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;

/** Q12-5: Telegram kunlik hisobot — qabul qiluvchilar (faqat Telegram bogʻlaganlar, settings.edit), matn, bot yoʻqligida yubormaslik. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TelegramDailyReportIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    TelegramDailyReport report;

    private record Emp(long id, Cookie cookie) {}

    private Emp loginAs(String role) throws Exception {
        String login = "tr" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Hisobot ' || :role, id, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class).single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Emp(id, new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))));
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    @Test
    void recipientsOnlyLinkedAndTextSummary() throws Exception {
        Emp director = loginAs("DIRECTOR");
        Emp picker = loginAs("PICKER");
        Emp unlinked = loginAs("PICKER");
        jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id) VALUES (:e, :c)").param("e", director.id())
                .param("c", 7_000_000_000L + ThreadLocalRandom.current().nextLong(999_999_999L)).update();
        try {
            mvc.perform(get("/api/settings/telegram-report").cookie(picker.cookie())).andExpect(status().isForbidden());
            mvc.perform(get("/api/settings/telegram-report").cookie(director.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.botEnabled").value(false))
                    .andExpect(jsonPath("$.reportTime").value(org.hamcrest.Matchers.matchesPattern("^[0-2][0-9]:[0-5][0-9]$")))
                    .andExpect(jsonPath("$.candidates[?(@.employeeId == " + director.id() + ")].selected").value(false));

            String ok = "{\"employeeIds\":[" + director.id() + "]}";
            mvc.perform(put("/api/settings/telegram-report").with(csrf()).cookie(picker.cookie()).contentType(MediaType.APPLICATION_JSON)
                    .content(ok)).andExpect(status().isForbidden());
            mvc.perform(put("/api/settings/telegram-report").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"employeeIds\":[" + unlinked.id() + "]}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(put("/api/settings/telegram-report").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON)
                            .content(ok))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.candidates[?(@.employeeId == " + director.id() + ")].selected").value(true));
            assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'settings.telegramReport' AND employee_id = :e")
                    .param("e", director.id()).query(Long.class).single()).isEqualTo(1);

            // bot tokeni yoʻq — hech narsa yuborilmaydi va kun «yuborilgan» deb belgilanmaydi
            assertThat(report.sendIfDue()).isZero();
            String text = report.text(LocalDate.of(2026, 12, 12));
            assertThat(text).contains("kunlik hisobot · 12.12.2026").contains("Sotuv:").contains("Tasdiq kutmoqda:");
        } finally {
            jdbc.sql("DELETE FROM telegram_report_recipient").update();
        }
    }
}
