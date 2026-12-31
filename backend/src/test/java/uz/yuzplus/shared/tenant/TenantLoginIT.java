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
        String hash = encoder.encode(PASSWORD);
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (9902, 'B kompaniya', 'c_9902', 'ACTIVE')").update();
        jdbc.sql("CREATE SCHEMA c_9902").update();
        tenants.invalidate();
        try {
            TenantMigrations.migrateCompany(flyway.getConfiguration(), b);
            // 1-kompaniyada xodim → «100+ ID» hisobi (V159 trigger)
            jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                    SELECT :l, 'A Direktor', id, :h, false FROM role WHERE code = 'DIRECTOR'""")
                    .param("l", login).param("h", hash).update();
            long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();

            // shu login bilan B da yangi xodim (trigger) — rad etiladi: login global noyob
            assertThatThrownBy(() -> TenantContext.runAs(b, () -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash)
                    SELECT :l, 'Takror', id, 'x' FROM role WHERE code = 'PICKER'""").param("l", login).update()))
                    .isInstanceOf(DuplicateKeyException.class);

            // xuddi shu odam B ga aʼzo (SA0-5 «mavjud hisobni qoʻshish» kabi): hisob aniq beriladi + aʼzolik
            // aʼzolik avval (hisob faqat shu kompaniyadagi shu xodimga tegishli aʼzolik bilan beriladi — V195)
            long employeeB = TenantContext.callAs(b, () -> jdbc.sql("SELECT nextval(pg_get_serial_sequence('employee', 'id'))")
                    .query(Long.class).single());
            jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, 9902, :e)")
                    .param("a", account).param("e", employeeB).update();
            TenantContext.runAs(b, () -> jdbc.sql("""
                    INSERT INTO employee (id, login, full_name, role_id, password_hash, must_change_password, account_id)
                    OVERRIDING SYSTEM VALUE SELECT :e, :l, 'B Direktor', id, :h, false, :a FROM role WHERE code = 'DIRECTOR'""")
                    .param("e", employeeB).param("l", login).param("h", hash).param("a", account).update());

            // 1-kompaniyada kalit yoqilgan, B da — yoʻq
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
            Cookie a = login(login);
            mvc.perform(get("/api/auth/me").cookie(a))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.fullName").value("A Direktor"))
                    .andExpect(jsonPath("$.companies").value(2))
                    .andExpect(jsonPath("$.company.id").value(1))
                    .andExpect(jsonPath("$.features[0]").value("new_features"));
            mvc.perform(get("/api/auth/companies").cookie(a))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2))
                    .andExpect(jsonPath("$[?(@.id == 9902)].name").value("B kompaniya"))
                    .andExpect(jsonPath("$[?(@.id == 1)].current").value(true));
            mvc.perform(post("/api/auth/company").with(csrf()).cookie(a).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"companyId\":424242}")).andExpect(status().isForbidden());

            // almashtirish: yangi sessiya B da, eskisi bekor
            MvcResult switched = mvc.perform(post("/api/auth/company").with(csrf()).cookie(a).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"companyId\":9902}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value((int) employeeB))
                    .andExpect(jsonPath("$.fullName").value("B Direktor"))
                    .andExpect(jsonPath("$.company.name").value("B kompaniya"))
                    .andExpect(jsonPath("$.features.length()").value(0))
                    .andReturn();
            Cookie bs = sessionCookie(switched);
            mvc.perform(get("/api/auth/me").cookie(a)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/settings/features").cookie(bs))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].enabled").value(false));
            assertThat(TenantContext.callAs(b, () -> jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single())).isEqualTo(1L);

            // keyingi kirish — oxirgi foydalanilgan kompaniyaga (B)
            mvc.perform(get("/api/auth/me").cookie(login(login))).andExpect(jsonPath("$.company.id").value(9902));

            // bitta «100+ ID» paroli: 1-kompaniyada almashtirilgan parol B dagi xodim yozuviga ham koʻchadi (P5)
            String newPassword = "Yangi-parol-2026";
            jdbc.sql("UPDATE employee SET password_hash = :h WHERE login = :l").param("h", encoder.encode(newPassword)).param("l", login).update();
            mvc.perform(get("/api/auth/me").cookie(login(login, newPassword))).andExpect(jsonPath("$.company.id").value(9902));
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isUnauthorized());

            // B da bloklandi — faqat B: kirish 1-kompaniyaga tushadi
            TenantContext.runAs(b, () -> jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'sinov' WHERE id = :e")
                    .param("e", employeeB).update());
            mvc.perform(get("/api/auth/me").cookie(login(login, newPassword)))
                    .andExpect(jsonPath("$.company.id").value(1))
                    .andExpect(jsonPath("$.companies").value(1));
            TenantContext.runAs(b, () -> jdbc.sql("UPDATE employee SET status = 'ACTIVE', blocked_reason = NULL WHERE id = :e")
                    .param("e", employeeB).update());

            // XV-4: almashtirishda mutlaq muddat dastlabki kirishdan hisoblanadi (yangi seansga yosh oʻtadi)
            Cookie first = login(login, newPassword);
            jdbc.sql("UPDATE platform.spring_session SET creation_time = creation_time - :ms WHERE principal_name = :l")
                    .param("ms", 11L * 3_600_000L).param("l", login).update();
            Cookie switchedB = sessionCookie(mvc.perform(post("/api/auth/company").with(csrf()).cookie(first)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"companyId\":9902}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.company.id").value(9902))
                    .andReturn());
            mvc.perform(get("/api/auth/me").cookie(switchedB)).andExpect(status().isOk());
            jdbc.sql("UPDATE platform.spring_session SET creation_time = creation_time - :ms WHERE principal_name = :l")
                    .param("ms", 2L * 3_600_000L).param("l", login).update();
            mvc.perform(get("/api/auth/me").cookie(switchedB)).andExpect(status().isUnauthorized());

            // B toʻxtatildi — ochiq B sessiyasi ishlamaydi; kirish 1-kompaniyaga tushadi
            jdbc.sql("UPDATE platform.company SET status = 'SUSPENDED' WHERE id = 9902").update();
            tenants.invalidate();
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/me").cookie(login(login, newPassword)))
                    .andExpect(jsonPath("$.company.id").value(1))
                    .andExpect(jsonPath("$.companies").value(1));
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = 9902").update();
            jdbc.sql("DELETE FROM platform.company WHERE id = 9902").update();
            jdbc.sql("DROP SCHEMA c_9902 CASCADE").update();
            tenants.invalidate();
        }
    }

    private Cookie login(String login) throws Exception {
        return login(login, PASSWORD);
    }

    private Cookie login(String login, String password) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private static Cookie sessionCookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("yangi sessiya yoʻq");
    }
}
