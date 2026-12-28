package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.flywaydb.core.Flyway;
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
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.TenantRoles;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * Ikkinchi qavat (kompaniya baza roli) yoqilganda kompaniya almashtirish: eski seans bazadan oʻchadi, yangi seans faqat yangi
 * kompaniyaniki, kirish/almashtirishdan keyin shu login seanslari soni aniq. Xususiyatlar {@link CompanySessionsRolesIT} bilan bir xil.
 */
@SpringBootTest(properties = {"yuzplus.tenant.db-roles=true", "yuzplus.tenant.require-isolation=true"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CompanySwitchRolesIT {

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

    @Autowired
    TenantRoles roles;

    @Test
    void switchRemovesOldSessionRow() throws Exception {
        Tenant b = company();
        try {
            String login = "csr" + UUID.randomUUID().toString().substring(0, 8);
            TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                    SELECT :l, 'Sinov', id, :h, false FROM role WHERE code = 'OPERATOR'""")
                    .param("l", login).param("h", encoder.encode(PASSWORD)).update());
            long account = TenantContext.callPlatform(() -> jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login)
                    .query(Long.class).single());
            String hash = TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a")
                    .param("a", account).query(String.class).single());
            long employeeB = TenantContext.callAs(b, () -> jdbc.sql("SELECT nextval(pg_get_serial_sequence('employee', 'id'))")
                    .query(Long.class).single());
            TenantContext.runPlatform(() -> jdbc.sql("INSERT INTO platform.membership (account_id, company_id, employee_id) VALUES (:a, :c, :e)")
                    .param("a", account).param("c", b.companyId()).param("e", employeeB).update());
            TenantContext.runAs(b, () -> jdbc.sql("""
                    INSERT INTO employee (id, login, full_name, role_id, password_hash, must_change_password, account_id)
                    OVERRIDING SYSTEM VALUE SELECT :e, :l, 'B xodim', r.id, :h, false, :a FROM role r WHERE r.code = 'OPERATOR'""")
                    .param("e", employeeB).param("l", login).param("h", hash).param("a", account).update());

            Cookie a1 = login(login);
            assertThat(rows(login)).as(describe(login)).hasSize(1);
            Cookie a2 = login(login);
            assertThat(rows(login)).as(describe(login)).hasSize(2);
            Cookie n3 = login(login);
            MvcResult r = mvc.perform(post("/api/auth/company").with(csrf()).cookie(n3).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"companyId\":" + b.companyId() + "}")).andExpect(status().isOk()).andReturn();
            Cookie bs = cookie(r);
            String ids = " a1=" + id(a1) + " a2=" + id(a2) + " n3=" + id(n3) + " bs=" + id(bs) + " :: ";
            // eski seans (n3) bazada yoʻq; qolgani — a1, a2 va yangi B seansi
            assertThat(rows(login)).as(ids + describe(login)).containsExactlyInAnyOrder(id(a1), id(a2), id(bs));
            mvc.perform(get("/api/auth/me").cookie(a1)).andExpect(status().isOk());
            assertThat(rows(login)).as(ids + describe(login)).containsExactlyInAnyOrder(id(a1), id(a2), id(bs));
            mvc.perform(get("/api/auth/me").cookie(bs)).andExpect(status().isOk());
            assertThat(rows(login)).as(ids + describe(login)).containsExactlyInAnyOrder(id(a1), id(a2), id(bs));
            String inA = mvc.perform(get("/api/profile/sessions").cookie(a1)).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString();
            assertThat(com.jayway.jsonpath.JsonPath.<Integer>read(inA, "$.length()")).as(ids + describe(login) + " :: " + inA).isEqualTo(2);
            mvc.perform(get("/api/auth/me").cookie(n3)).andExpect(status().isUnauthorized());
        } finally {
            drop(b);
        }
    }

    private List<String> rows(String login) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT session_id FROM platform.spring_session WHERE principal_name = :l")
                .param("l", login).query(String.class).list());
    }

    /** Xato boʻlsa — seanslar va ularning atributlari nomi (tashxis uchun). */
    private String describe(String login) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                SELECT string_agg(s.session_id || '[' || COALESCE((SELECT string_agg(a.attribute_name, ',' ORDER BY a.attribute_name)
                       FROM platform.spring_session_attributes a WHERE a.session_primary_id = s.primary_id), '') || ']', ' ; ')
                FROM platform.spring_session s WHERE s.principal_name = :l""").param("l", login).query(String.class).optional()
                .orElse("-"));
    }

    private static String id(Cookie c) {
        return new String(Base64.getDecoder().decode(c.getValue()), StandardCharsets.UTF_8);
    }

    private Cookie login(String login) throws Exception {
        return cookie(mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isOk()).andReturn());
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq: " + r.getResponse().getHeaders("Set-Cookie"));
    }

    private Tenant company() {
        long id = 9_300_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        TenantContext.runPlatform(() -> {
            jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, 'B almash', :s, 'ACTIVE')")
                    .param("i", id).param("s", t.schema()).update();
            jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        });
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        roles.ensure(t);
        TenantContext.runAs(t, () -> jdbc.sql("INSERT INTO company (name) VALUES ('B almash')").update());
        return t;
    }

    private void drop(Tenant t) {
        TenantContext.runPlatform(() -> {
            jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", t.companyId()).update();
            jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", t.companyId()).update();
            jdbc.sql("DROP SCHEMA " + t.schema() + " CASCADE").update();
        });
        roles.drop(t);
        tenants.invalidate();
    }
}
