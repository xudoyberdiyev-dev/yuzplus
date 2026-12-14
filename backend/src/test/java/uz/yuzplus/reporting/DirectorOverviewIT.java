package uz.yuzplus.reporting;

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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.TestRoles;
import uz.yuzplus.TestcontainersConfig;

/**
 * TZ5-3: {@code GET /api/reports/director/overview} — oltita direktor hisobotining alohida endpointlari bilan aynan bir xil; tannarx
 * ruxsati ({@code prices.cost}) yoʻq rolga foyda-zarar va ombor holati yuborilmaydi (null); hisobot ruxsati yoʻq rolga 403.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class DirectorOverviewIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Cookie loginAs(String role) throws Exception {
        String login = "ov" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("YUZPLUS_SESSION cookie yo'q");
    }

    private record Res(int status, JsonNode body) {}

    private Res call(Cookie s, String url) throws Exception {
        MvcResult r = mvc.perform(get(url).cookie(s)).andReturn();
        String text = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), text.isBlank() ? null : JSON.readTree(text));
    }

    /** Qism alohida endpoint 200 boʻlsa — aynan teng; 403 boʻlsa — null. */
    private void part(Cookie s, JsonNode overview, String field, String url) throws Exception {
        Res own = call(s, url);
        JsonNode got = overview.get(field);
        if (own.status() == 200) {
            assertThat(got).as(field).isEqualTo(own.body());
        } else {
            assertThat(own.status()).as(field + " status").isEqualTo(403);
            assertThat(got == null || got.isNull()).as(field + " null").isTrue();
        }
    }

    private void assertMatches(Cookie s) throws Exception {
        Res ov = call(s, "/api/reports/director/overview");
        assertThat(ov.status()).isEqualTo(200);
        JsonNode o = ov.body();
        part(s, o, "planFact", "/api/reports/director/plan-fact?by=BRANCH");
        part(s, o, "profitLoss", "/api/reports/director/profit-loss?months=6");
        part(s, o, "cashFlow", "/api/reports/director/cash-flow?days=30");
        part(s, o, "debtCollection", "/api/reports/director/debt-collection");
        part(s, o, "stockHealth", "/api/reports/director/stock-health");
        part(s, o, "summary", "/api/reports/director/summary");
    }

    @Test
    void directorGetsAllPartsEqualToSeparateEndpoints() throws Exception {
        Cookie s = loginAs("DIRECTOR");
        assertMatches(s);
        JsonNode o = call(s, "/api/reports/director/overview").body();
        assertThat(o.get("profitLoss").isNull()).isFalse();
        assertThat(o.get("stockHealth").isNull()).isFalse();
    }

    @Test
    void withoutCostPermissionCostPartsAreNotSent() throws Exception {
        String role = TestRoles.copy(jdbc, "T_OVERVIEW_NO_COST", "DIRECTOR");
        jdbc.sql("DELETE FROM role_permission WHERE permission_key = 'prices.cost' AND role_id = (SELECT id FROM role WHERE code = :c)")
                .param("c", role)
                .update();
        Cookie s = loginAs(role);
        assertMatches(s);
        JsonNode o = call(s, "/api/reports/director/overview").body();
        assertThat(o.get("profitLoss").isNull()).isTrue();
        assertThat(o.get("stockHealth").isNull()).isTrue();
    }

    @Test
    void withoutReportsPermissionForbidden() throws Exception {
        Cookie s = loginAs("OPERATOR");
        assertThat(call(s, "/api/reports/director/plan-fact").status()).isEqualTo(403);
        assertThat(call(s, "/api/reports/director/overview").status()).isEqualTo(403);
    }
}
