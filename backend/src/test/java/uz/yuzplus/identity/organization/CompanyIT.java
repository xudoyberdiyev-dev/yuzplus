package uz.yuzplus.identity.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import uz.yuzplus.TestcontainersConfig;

/** Prototip AdminOrg «Kompaniya»: guruh nomi va tizim holati; tahrirlash — company.edit, audit bilan. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CompanyIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Cookie loginAs(String role) throws Exception {
        String login = "co" + UUID.randomUUID().toString().substring(0, 8);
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
        throw new AssertionError("sessiya yo'q");
    }

    @Test
    void overviewAndRenameWithAudit() throws Exception {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String before = jdbc.sql("SELECT name FROM company").query(String.class).single();
        long branches = jdbc.sql("SELECT count(*) FROM branch WHERE active").query(Long.class).single();
        Cookie director = loginAs("DIRECTOR");
        Cookie picker = loginAs("PICKER");

        mvc.perform(get("/api/company").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(before))
                .andExpect(jsonPath("$.branches").value((int) branches))
                .andExpect(jsonPath("$.employees").isNumber());
        mvc.perform(get("/api/company").cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(put("/api/company").with(csrf()).cookie(picker).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"X\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/company").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"  \"}"))
                .andExpect(status().isBadRequest());

        try {
            mvc.perform(put("/api/company").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"  Shifo Dori Yangi \"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.name").value("Shifo Dori Yangi"));
            assertThat(jdbc.sql("SELECT new_value->>'name' FROM audit_log WHERE action = 'company.update' ORDER BY id DESC LIMIT 1")
                            .query(String.class).single())
                    .isEqualTo("Shifo Dori Yangi");
        } finally {
            jdbc.sql("UPDATE company SET name = :n").param("n", before).update();
        }
    }

    @Test
    void supportContactShownOnLoginPage() throws Exception {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        long roles = jdbc.sql("SELECT count(*) FROM role WHERE active").query(Long.class).single();
        Cookie director = loginAs("DIRECTOR");
        Cookie picker = loginAs("PICKER");
        try {
            mvc.perform(put("/api/company/support").with(csrf()).cookie(picker).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"supportPhone\":\"+998 71 200-00-00\"}"))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/company/support").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"supportPhone\":\"tel: abc\"}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(put("/api/company/support").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"supportPhone\":\" +998 71 200-00-00 \",\"supportHours\":\"du–ju 09:00–18:00\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.supportPhone").value("+998712000000"))
                    .andExpect(jsonPath("$.supportHours").value("du–ju 09:00–18:00"));
            // kirishsiz (sessiya cookie'siz) ommaviy
            mvc.perform(get("/api/auth/login-info"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.supportPhone").value("+998712000000"))
                    .andExpect(jsonPath("$.supportHours").value("du–ju 09:00–18:00"))
                    .andExpect(jsonPath("$.roles").value((int) roles));
            assertThat(jdbc.sql("SELECT new_value->>'supportPhone' FROM audit_log WHERE action = 'company.update' ORDER BY id DESC LIMIT 1")
                            .query(String.class).single())
                    .isEqualTo("+998712000000");
            mvc.perform(put("/api/company/support").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"supportPhone\":\" \",\"supportHours\":null}"))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/auth/login-info")).andExpect(jsonPath("$.supportPhone").isEmpty());
        } finally {
            jdbc.sql("UPDATE company SET support_phone = NULL, support_hours = NULL").update();
        }
    }

    /** SA2-2: tarif limitlari — 1-kompaniya cheklovsiz; ombor limiti yozilsa, filial/foydalanuvchi limiti tarifdan, oshsa ogohlantirish. */
    @Test
    void tariffLimitsWarnWhenExceeded() throws Exception {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        Cookie director = loginAs("DIRECTOR");
        Cookie picker = loginAs("PICKER");
        mvc.perform(get("/api/company/limits").cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/company/limits").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tariff").isEmpty())
                .andExpect(jsonPath("$.branches.max").isEmpty())
                .andExpect(jsonPath("$.exceeded").value(false));
        long tariffId = jdbc.sql("SELECT tariff_id FROM platform.company WHERE id = 1").query(Long.class).single();
        try {
            jdbc.sql("UPDATE company SET max_warehouses = 1000").update();
            jdbc.sql("UPDATE platform.company SET tariff_id = (SELECT id FROM platform.tariff WHERE code = 'START') WHERE id = 1").update();
            int maxUsers = jdbc.sql("SELECT max_users FROM platform.tariff WHERE code = 'START'").query(Integer.class).single();
            int maxBranches = jdbc.sql("SELECT max_branches FROM platform.tariff WHERE code = 'START'").query(Integer.class).single();
            // foydalanuvchi limitidan oshirish (ogohlantirish — yaratish taqiqlanmaydi)
            long users = jdbc.sql("SELECT count(*) FROM employee WHERE status = 'ACTIVE'").query(Long.class).single();
            for (long i = users; i <= maxUsers; i++) {
                loginAs("PICKER");
            }
            users = jdbc.sql("SELECT count(*) FROM employee WHERE status = 'ACTIVE'").query(Long.class).single();
            long branches = jdbc.sql("SELECT count(*) FROM branch WHERE active").query(Long.class).single();
            mvc.perform(get("/api/company/limits").cookie(director))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tariff").value("START"))
                    .andExpect(jsonPath("$.users.used").value((int) users))
                    .andExpect(jsonPath("$.users.max").value(maxUsers))
                    .andExpect(jsonPath("$.users.over").value(true))
                    .andExpect(jsonPath("$.branches.max").value(maxBranches))
                    .andExpect(jsonPath("$.branches.over").value(branches > maxBranches))
                    .andExpect(jsonPath("$.warehouses.max").value(1000))
                    .andExpect(jsonPath("$.exceeded").value(true));
        } finally {
            jdbc.sql("UPDATE company SET max_warehouses = NULL").update();
            jdbc.sql("UPDATE platform.company SET tariff_id = :t WHERE id = 1").param("t", tariffId).update();
        }
    }
}
