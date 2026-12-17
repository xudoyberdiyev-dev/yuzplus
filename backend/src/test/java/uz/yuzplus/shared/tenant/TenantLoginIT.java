package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uz.yuzplus.TestcontainersConfig;

/**
 * SA0-3: «100+ ID» kirish ikkinchi kompaniyaga — sessiya oʻsha kompaniya «xonasi»da ishlaydi, 1-kompaniya maʼlumoti
 * koʻrinmaydi; login global noyob; kompaniya toʻxtatilsa ochiq sessiya ham, yangi kirish ham ishlamaydi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TenantLoginIT {

    private static final String PASSWORD = "Sinov-parol-2026";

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

    @Test
    void secondCompanyLoginIsIsolatedAndSuspendable() throws Exception {
        Tenant b = new Tenant(9902, "c_9902");
        String login = "kb" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (9902, 'B kompaniya', 'c_9902', 'ACTIVE')").update();
        jdbc.sql("CREATE SCHEMA c_9902").update();
        tenants.invalidate();
        try {
            TenantMigrations.migrateCompany(flyway.getConfiguration(), b);
            long employee = TenantContext.callAs(b, () -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                    SELECT :l, 'B Direktor', id, :h, false FROM role WHERE code = 'DIRECTOR' RETURNING id""")
                    .param("l", login).param("h", encoder.encode(PASSWORD)).query(Long.class).single());
            assertThat(jdbc.sql("""
                    SELECT m.company_id FROM platform.membership m JOIN platform.account a ON a.id = m.account_id
                    WHERE a.login = :l""").param("l", login).query(Long.class).single()).isEqualTo(9902L);

            // login global noyob: 1-kompaniyada shu login bilan xodim yaratib boʻlmaydi
            assertThatThrownBy(() -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash)
                    SELECT :l, 'Takror', id, 'x' FROM role WHERE code = 'PICKER'""").param("l", login).update())
                    .isInstanceOf(DuplicateKeyException.class);

            // 1-kompaniyada kalit yoqilgan, B da — yoʻq: B sessiyasi B «xonasi»ni koʻradi
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
            Cookie session = login(login);
            mvc.perform(get("/api/auth/me").cookie(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(employee))
                    .andExpect(jsonPath("$.fullName").value("B Direktor"))
                    .andExpect(jsonPath("$.features.length()").value(0));
            mvc.perform(get("/api/settings/features").cookie(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].enabled").value(false));
            assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isEqualTo(1L);

            // kompaniya toʻxtatildi — ochiq sessiya ham, yangi kirish ham yoʻq
            jdbc.sql("UPDATE platform.company SET status = 'SUSPENDED' WHERE id = 9902").update();
            tenants.invalidate();
            mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isUnauthorized());
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isUnauthorized());
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = 9902").update();
            jdbc.sql("DELETE FROM platform.account WHERE login = :l").param("l", login).update();
            jdbc.sql("DELETE FROM platform.company WHERE id = 9902").update();
            jdbc.sql("DROP SCHEMA c_9902 CASCADE").update();
            tenants.invalidate();
        }
    }

    private Cookie login(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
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
}
