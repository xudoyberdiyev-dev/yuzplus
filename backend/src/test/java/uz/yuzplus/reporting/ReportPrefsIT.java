package uz.yuzplus.reporting;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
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
import uz.yuzplus.UniqueCodes;

/** V1Y-5 K6: hisobot sevimlilari va saqlangan filtrlar — faqat oʻz foydalanuvchisi, cheklovlar 400. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ReportPrefsIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Sevimli sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Cookie login(String role, long branchId) throws Exception {
        String login = "rp" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sevimli ' || :login, id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("b", branchId)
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
        throw new AssertionError("sessiya yo'q");
    }

    private org.springframework.test.web.servlet.ResultActions fav(Cookie c, String key, boolean on) throws Exception {
        return mvc.perform(put("/api/reports/prefs/favorites").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reportKey\":\"" + key + "\",\"favorite\":" + on + "}"));
    }

    private org.springframework.test.web.servlet.ResultActions filter(Cookie c, String body) throws Exception {
        return mvc.perform(post("/api/reports/prefs/filters").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void favoritesAndFiltersAreOwnOnly() throws Exception {
        long b = branch();
        Cookie director = login("DIRECTOR", b);
        Cookie operator = login("OPERATOR", b);

        // Sevimlilar: qoʻshish (takror — bitta), tartib saqlanadi, olib tashlash
        fav(director, "sales", true).andExpect(status().isOk()).andExpect(jsonPath("$", contains("sales")));
        fav(director, "returns", true).andExpect(status().isOk());
        fav(director, "sales", true).andExpect(status().isOk()).andExpect(jsonPath("$", contains("sales", "returns")));
        fav(director, "returns", false).andExpect(status().isOk()).andExpect(jsonPath("$", contains("sales")));

        // Filtr: saqlash, bir xil nom (katta-kichik harfsiz) — yangilanadi
        MvcResult saved = filter(director, """
                {"reportKey":"sales","name":"  Haftalik   toʻlov ","params":{"period":"week","groupBy":"PAYMENT_TYPE"}}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Haftalik toʻlov"))
                .andExpect(jsonPath("$.params.groupBy").value("PAYMENT_TYPE"))
                .andReturn();
        long id = ((Number) JsonPath.read(saved.getResponse().getContentAsString(), "$.id")).longValue();
        filter(director, """
                {"reportKey":"sales","name":"HAFTALIK TOʻLOV","params":{"period":"month"}}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.params.period").value("month"));
        filter(director, """
                {"reportKey":"director/profit-loss","name":"Yil","params":{}}""").andExpect(status().isCreated());

        mvc.perform(get("/api/reports/prefs").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorites", contains("sales")))
                .andExpect(jsonPath("$.filters", hasSize(2)));

        // Boshqa foydalanuvchi koʻrmaydi va oʻchira olmaydi
        mvc.perform(get("/api/reports/prefs").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.favorites", hasSize(0)))
                .andExpect(jsonPath("$.filters", hasSize(0)));
        mvc.perform(delete("/api/reports/prefs/filters/" + id).with(csrf()).cookie(operator)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/reports/prefs/filters/" + id).with(csrf()).cookie(director)).andExpect(status().isNoContent());
        mvc.perform(get("/api/reports/prefs").cookie(director)).andExpect(jsonPath("$.filters", hasSize(1)));

        // Kirmagan — 401
        mvc.perform(get("/api/reports/prefs")).andExpect(status().isUnauthorized());
    }

    @Test
    void limitsReturn400() throws Exception {
        long b = branch();
        Cookie c = login("OPERATOR", b);
        // Kalit formati
        fav(c, "../etc", true).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reportPrefs.badKey"));
        fav(c, "Sales", true).andExpect(status().isBadRequest());
        filter(c, """
                {"reportKey":"sales/a/b","name":"x","params":{}}""").andExpect(status().isBadRequest());
        // Nom
        filter(c, """
                {"reportKey":"sales","name":"   ","params":{}}""")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reportPrefs.nameEmpty"));
        filter(c, "{\"reportKey\":\"sales\",\"name\":\"" + "a".repeat(61) + "\",\"params\":{}}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reportPrefs.nameTooLong"));
        // Parametr kaliti va hajmi (4 KB)
        filter(c, """
                {"reportKey":"sales","name":"x","params":{"<script>":"1"}}""")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reportPrefs.badParams"));
        filter(c, "{\"reportKey\":\"sales\",\"name\":\"katta\",\"params\":{\"q\":\"" + "z".repeat(5000) + "\"}}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reportPrefs.tooLarge"));
        // Hisobotga 20 ta: 21-chi — 400; mavjud nomni yangilash — mumkin; boshqa hisobotda — mumkin
        for (int i = 1; i <= 20; i++) {
            filter(c, "{\"reportKey\":\"returns\",\"name\":\"F" + i + "\",\"params\":{\"period\":\"week\"}}").andExpect(status().isCreated());
        }
        filter(c, """
                {"reportKey":"returns","name":"F21","params":{}}""")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("reportPrefs.filtersLimit"));
        filter(c, """
                {"reportKey":"returns","name":"f7","params":{"period":"month"}}""").andExpect(status().isCreated());
        filter(c, """
                {"reportKey":"expenses","name":"F21","params":{}}""").andExpect(status().isCreated());
    }
}
