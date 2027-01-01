package uz.yuzplus.inventory;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.concurrent.ThreadLocalRandom;
import org.assertj.core.api.Assertions;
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
import org.springframework.test.web.servlet.ResultActions;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/**
 * TK-5 Harorat jurnali: nuqta (meʼyor, nom takrorlanmaydi), oʻlchov (vergulli qiymat, oraliq), meʼyordan tashqarida sabab va chora
 * majburiy + direktorga xabar, oraliq oʻzgarsa eski oʻlchov oʻz meʼyori bilan, jurnal va Excel, faqat qoʻshiladi, nofaol nuqta,
 * begona filial, ruxsat va kalit.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TemperatureIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/temperature";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private record Session(Cookie cookie, long id) {}

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Harorat sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long warehouse(long branch) {
        return jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", branch).query(Long.class)
                .single();
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "tc" + UniqueCodes.hex(8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branchId)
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
        throw new AssertionError("sessiya yo'q");
    }

    private ResultActions send(Session s, String method, String url, String body) throws Exception {
        var req = switch (method) {
            case "PUT" -> put(url);
            default -> post(url);
        };
        return mvc.perform(req.with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long createPoint(Session s, long warehouse, String name, String min, String max) throws Exception {
        String json = send(s, "POST", URL + "/points",
                "{\"warehouseId\":" + warehouse + ",\"name\":\"" + name + "\",\"minC\":\"" + min + "\",\"maxC\":\"" + max + "\"}")
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(json, "$.id")).longValue();
    }

    private ResultActions reading(Session s, long point, String body) throws Exception {
        return send(s, "POST", URL + "/points/" + point + "/readings", body);
    }

    @Test
    void temperatureLog() throws Exception {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            scenario();
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void scenario() throws Exception {
        long b = branch();
        long w = warehouse(b);
        long other = branch();
        long w2 = warehouse(other);
        Session keeper = loginAs("WAREHOUSE_MANAGER", b);
        Session director = loginAs("DIRECTOR", b);
        boolean morning = LocalTime.now(ZoneId.of("Asia/Tashkent")).getHour() < 12;

        // Ombor tanlanmasa — xodim filiali ombori; nuqtalar yoʻq
        mvc.perform(get(URL + "/points").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouseId").value(w))
                .andExpect(jsonPath("$.slot").value(morning ? "MORNING" : "AFTERNOON"))
                .andExpect(jsonPath("$.points").isEmpty());

        // Nuqta: meʼyor bitta kasr xona bilan; nom omborda takrorlanmaydi (katta-kichik harf farqsiz)
        long fridge = createPoint(keeper, w, "Sovutkich №1", "+2", "8");
        mvc.perform(get(URL + "/points?warehouseId=" + w).cookie(keeper.cookie()))
                .andExpect(jsonPath("$.points[0].name").value("Sovutkich №1"))
                .andExpect(jsonPath("$.points[0].minC").value("2.0"))
                .andExpect(jsonPath("$.points[0].maxC").value("8.0"))
                .andExpect(jsonPath("$.points[0].active").value(true))
                .andExpect(jsonPath("$.points[0].due").value(true))
                .andExpect(jsonPath("$.due").value(1));
        send(keeper, "POST", URL + "/points", "{\"warehouseId\":" + w + ",\"name\":\" sovutkich №1 \",\"minC\":\"2\",\"maxC\":\"8\"}")
                .andExpect(status().isConflict());
        send(keeper, "POST", URL + "/points", "{\"warehouseId\":" + w + ",\"name\":\"Xona\",\"minC\":\"25\",\"maxC\":\"15\"}")
                .andExpect(status().isBadRequest());
        send(keeper, "POST", URL + "/points", "{\"warehouseId\":" + w + ",\"name\":\"Xona\",\"minC\":\"iliq\",\"maxC\":\"25\"}")
                .andExpect(status().isBadRequest());

        // Bir xil nom bilan parallel — bittasi yoziladi, qolganlari 409 temp.nameTaken (500 emas)
        long wp = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Parallel') RETURNING id").param("b", b)
                .query(Long.class).single();
        java.util.concurrent.ExecutorService pool = uz.yuzplus.TestTenants.pool(5);
        try {
            String same = "{\"warehouseId\":" + wp + ",\"name\":\"Parallel nuqta\",\"minC\":\"2\",\"maxC\":\"8\"}";
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            java.util.List<java.util.concurrent.Future<String>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < 5; i++) {
                fs.add(pool.submit(() -> {
                    start.await();
                    var res = send(keeper, "POST", URL + "/points", same).andReturn().getResponse();
                    return res.getStatus() == 200 ? "200" : res.getStatus() + ":" + JsonPath.read(res.getContentAsString(), "$.code");
                }));
            }
            start.countDown();
            java.util.List<String> codes = new java.util.ArrayList<>();
            for (var f : fs) {
                codes.add(f.get());
            }
            Assertions.assertThat(codes).containsOnly("200", "409:temp.nameTaken");
            Assertions.assertThat(codes.stream().filter("200"::equals).count()).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM temp_point WHERE warehouse_id = :w AND name = 'Parallel nuqta'")
                .param("w", wp).query(Long.class).single()).isEqualTo(1);

        // Meʼyorda — vergul bilan ham; sabab kerak emas (yuborilsa ham saqlanmaydi)
        reading(keeper, fridge, "{\"valueC\":\"4,5\",\"reason\":\"keraksiz\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valueC").value("4.5"))
                .andExpect(jsonPath("$.outOfRange").value(false))
                .andExpect(jsonPath("$.reason").doesNotExist())
                .andExpect(jsonPath("$.by").value("Sinov WAREHOUSE_MANAGER"));
        reading(keeper, fridge, "{\"valueC\":\"70\"}").andExpect(status().isBadRequest());
        reading(keeper, fridge, "{\"valueC\":\"4.55\"}").andExpect(status().isBadRequest());

        // Meʼyordan tashqarida — sabab va chora majburiy; direktorga xabar
        reading(keeper, fridge, "{\"valueC\":\"9.1\"}").andExpect(status().isBadRequest());
        reading(keeper, fridge, "{\"valueC\":\"9.1\",\"reason\":\"Eshik ochiq qolgan\",\"action\":\" \"}")
                .andExpect(status().isBadRequest());
        reading(keeper, fridge, "{\"valueC\":\"9.1\",\"reason\":\"Eshik ochiq qolgan\",\"action\":\"Yopildi, 30 daqiqadan keyin qayta oʻlchanadi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outOfRange").value(true))
                .andExpect(jsonPath("$.reason").value("Eshik ochiq qolgan"));
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND kind = 'temp.alert'")
                .param("e", director.id()).query(Long.class).single()).isEqualTo(1);
        mvc.perform(get(URL + "/points").cookie(keeper.cookie()))
                .andExpect(jsonPath("$.points[0].today.length()").value(2))
                .andExpect(jsonPath("$.points[0].morning").value(morning))
                .andExpect(jsonPath("$.points[0].afternoon").value(!morning))
                .andExpect(jsonPath("$.points[0].due").value(false))
                .andExpect(jsonPath("$.due").value(0));

        // Meʼyor oʻzgarsa — eski oʻlchovlar oʻz meʼyori bilan qoladi
        send(keeper, "PUT", URL + "/points/" + fridge, "{\"warehouseId\":" + w + ",\"name\":\"Muzlatkich\",\"minC\":\"-25\",\"maxC\":\"−15\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Muzlatkich"))
                .andExpect(jsonPath("$.minC").value("-25.0"))
                .andExpect(jsonPath("$.maxC").value("-15.0"));
        send(keeper, "PUT", URL + "/points/" + fridge, "{\"warehouseId\":" + w2 + ",\"name\":\"Muzlatkich\",\"minC\":\"-25\",\"maxC\":\"-15\"}")
                .andExpect(status().isBadRequest());
        mvc.perform(get(URL + "/readings?warehouseId=" + w).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.outOfRange").value(1))
                .andExpect(jsonPath("$.rows[0].valueC").value("9.1"))
                .andExpect(jsonPath("$.rows[0].point").value("Muzlatkich"))
                .andExpect(jsonPath("$.rows[0].minC").value("2.0"))
                .andExpect(jsonPath("$.rows[0].action").value("Yopildi, 30 daqiqadan keyin qayta oʻlchanadi"))
                .andExpect(jsonPath("$.rows[1].valueC").value("4.5"));
        mvc.perform(get(URL + "/readings?warehouseId=" + w + "&from=2026-01-01&to=2025-12-01").cookie(keeper.cookie()))
                .andExpect(status().isBadRequest());
        mvc.perform(get(URL + "/readings/export?warehouseId=" + w).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM temp_reading WHERE point_id = :p").param("p", fridge).update())
                .hasMessageContaining("faqat qoʻshiladi");
        Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE temp_reading SET value_c = 5 WHERE point_id = :p").param("p", fridge).update())
                .hasMessageContaining("faqat qoʻshiladi");

        // Nofaol nuqtaga oʻlchov yozilmaydi
        send(keeper, "PUT", URL + "/points/" + fridge,
                "{\"warehouseId\":" + w + ",\"name\":\"Muzlatkich\",\"minC\":\"-25\",\"maxC\":\"-15\",\"active\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.due").value(false));
        reading(keeper, fridge, "{\"valueC\":\"-18\"}").andExpect(status().isConflict());

        // Begona filial: ombor va nuqta — 404; direktor (hamma filial) — mumkin
        long foreign = createPoint(director, w2, "Sovutkich №1", "2", "8");
        mvc.perform(get(URL + "/points?warehouseId=" + w2).cookie(keeper.cookie())).andExpect(status().isNotFound());
        mvc.perform(get(URL + "/readings?warehouseId=" + w2).cookie(keeper.cookie())).andExpect(status().isNotFound());
        reading(keeper, foreign, "{\"valueC\":\"5\"}").andExpect(status().isNotFound());
        send(keeper, "POST", URL + "/points", "{\"warehouseId\":" + w2 + ",\"name\":\"X\",\"minC\":\"2\",\"maxC\":\"8\"}")
                .andExpect(status().isNotFound());
        reading(director, foreign, "{\"valueC\":\"5\"}").andExpect(status().isOk());

        // Ruxsat yoʻq — 403; kalit oʻchiq — 403
        Session operator = loginAs("OPERATOR", b);
        mvc.perform(get(URL + "/points").cookie(operator.cookie())).andExpect(status().isForbidden());
        reading(operator, fridge, "{\"valueC\":\"5\"}").andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(get(URL + "/points").cookie(keeper.cookie())).andExpect(status().isForbidden());
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM temp_reading WHERE point_id = :p").param("p", fridge).query(Long.class)
                .single()).isEqualTo(2);
    }
}
