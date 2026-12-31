package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;

/** Ogʻir soʻrovlar chegarasi haqiqiy zanjirda: 429 javobi — ProblemDetail va {@code Retry-After} (soniya) sarlavhasi. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class HeavyRequestRetryAfterIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    /** Mavjud boʻlmagan buyurtma: fayl yasalmaydi, lekin ogʻir handler chegarasi hisoblanadi. */
    private static final String HEAVY_URL = "/api/orders/999999999/invoice/pdf";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Cookie login() throws Exception {
        String login = "ra" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :hash, false FROM role WHERE code = 'DIRECTOR'""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    @Test
    void tooManyRequestsCarriesRetryAfter() throws Exception {
        Cookie session = login();
        MockHttpServletResponse limited = null;
        // Ikki daqiqalik hisob: sinov daqiqa chegarasiga toʻgʻri kelsa ham chegaraga albatta yetadi
        for (int i = 0; i <= HeavyRequestLimit.PER_MINUTE * 2 && limited == null; i++) {
            MockHttpServletResponse r = mvc.perform(get(HEAVY_URL).cookie(session)).andReturn().getResponse();
            if (r.getStatus() == 429) {
                limited = r;
            } else {
                assertThat(r.getStatus()).isIn(403, 404);
                assertThat(r.getHeader("Retry-After")).isNull();
            }
        }
        assertThat(limited).as("chegara ishladi").isNotNull();
        assertThat(limited.getContentType()).startsWith("application/problem+json");
        assertThat(limited.getContentAsString()).contains("error.tooManyRequests");
        assertThat(Integer.parseInt(limited.getHeader("Retry-After"))).isBetween(1, 60);
    }

    private static final String BROWSER = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    @Test
    void browserWindowGetsReadablePage() throws Exception {
        Cookie session = login();
        MockHttpServletResponse limited = null;
        for (int i = 0; i <= HeavyRequestLimit.PER_MINUTE * 2 && limited == null; i++) {
            MockHttpServletResponse r = mvc.perform(get(HEAVY_URL).cookie(session).header("Accept", BROWSER).header("Sec-Fetch-Mode", "navigate"))
                    .andReturn()
                    .getResponse();
            assertPage(r);
            if (r.getStatus() == 429) {
                limited = r;
            }
        }
        assertThat(limited).as("chegara ishladi").isNotNull();
        assertThat(limited.getContentAsString()).contains(limited.getHeader("Retry-After") + " soniyadan keyin qayta urining");
    }

    @Test
    void securityErrorPageUsesCookieLanguageAndApiKeepsJson() throws Exception {
        MockHttpServletResponse html = mvc.perform(get(HEAVY_URL)
                        .cookie(new Cookie("YUZPLUS_LOCALE", "ru"))
                        .header("Accept-Language", "uz")
                        .header("Accept", BROWSER))
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse();
        assertPage(html);
        assertThat(html.getContentAsString()).contains("Войдите заново");
        MockHttpServletResponse json = mvc.perform(get(HEAVY_URL).header("Accept", "*/*"))
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse();
        assertThat(json.getContentType()).startsWith("application/problem+json");
        assertThat(json.getContentAsString()).contains("auth.unauthorized");
    }

    private static void assertPage(MockHttpServletResponse r) throws Exception {
        assertThat(r.getContentType()).startsWith("text/html");
        assertThat(r.getHeaders("Cache-Control")).containsExactly("no-store");
        assertThat(r.getContentAsString()).startsWith("<!DOCTYPE html>").doesNotContain("\"code\"");
    }
}
