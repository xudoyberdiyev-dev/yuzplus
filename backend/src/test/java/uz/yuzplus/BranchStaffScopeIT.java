package uz.yuzplus;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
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

/**
 * Bir kompaniyada bir nechta firma (har biri filial): rol doirasi «barcha filiallar» xodimi (belgisiz, boshqa filialga bogʻlangan)
 * haydovchi, kassir, markirovkachi, zona operatori va inventarizatsiya komissiyasi tanlovida har filialda chiqadi va tekshiruvdan
 * oʻtadi, filialga xabar oladi; boshqa filialning oddiy xodimi, bloklangan xodim va nofaol rolga bogʻlangan xodim — yoʻq
 * ({@code BranchStaff.ALL}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class BranchStaffScopeIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private long a;
    private long other;
    private Cookie director;

    @BeforeEach
    void setUp() throws Exception {
        a = branch();
        other = branch();
        director = login("DIRECTOR", a);
    }

    @Test
    void cashierOptionsAndAssign() throws Exception {
        String role = roleAll("cash.io");
        long scoped = employee(role, other, "ACTIVE");
        long blocked = employee(role, other, "BLOCKED");
        long plain = employee(roleOwn("cash.io"), other, "ACTIVE");
        mvc.perform(get("/api/money-accounts/cashier-options").param("branchId", String.valueOf(a)).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(hasItem((int) scoped)))
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) blocked))))
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) plain))));
        long cash = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", a).param("c", "K" + UniqueCodes.hex(6)).query(Long.class).single();
        putJson("/api/money-accounts/" + cash + "/cashier", "{\"cashierId\":" + scoped + "}").andExpect(status().isOk());
        putJson("/api/money-accounts/" + cash + "/cashier", "{\"cashierId\":" + plain + "}").andExpect(status().isBadRequest());
    }

    @Test
    void markerOptions() throws Exception {
        String role = roleAll("marking.scan");
        long scoped = employee(role, other, "ACTIVE");
        long blocked = employee(role, other, "BLOCKED");
        long plain = employee(roleOwn("marking.scan"), other, "ACTIVE");
        Cookie keeper = login("WAREHOUSE_MANAGER", a); // navbatsiz berish (orders.outOfQueue) — ombor mudirida
        mvc.perform(get("/api/marking/markers").param("branchId", String.valueOf(a)).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(hasItem((int) scoped)))
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) blocked))))
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) plain))));
    }

    @Test
    void driverOptionsWhenDriverRoleIsAllBranches() throws Exception {
        long scoped = employee("DRIVER", other, "ACTIVE");
        long blocked = employee("DRIVER", other, "BLOCKED");
        // rol doirasi hali «oʻz filiali» — boshqa filial haydovchisi chiqmaydi
        mvc.perform(get("/api/trips/options").param("branchId", String.valueOf(a)).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.drivers[*].id").value(not(hasItem((int) scoped))));
        jdbc.sql("UPDATE role SET scope = 'all' WHERE code = 'DRIVER'").update();
        try {
            mvc.perform(get("/api/trips/options").param("branchId", String.valueOf(a)).cookie(director))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.drivers[*].id").value(hasItem((int) scoped)))
                    .andExpect(jsonPath("$.drivers[*].id").value(not(hasItem((int) blocked))));
        } finally {
            jdbc.sql("UPDATE role SET scope = 'own' WHERE code = 'DRIVER'").update();
        }
    }

    @Test
    void zoneOperatorCheck() throws Exception {
        String role = roleAll("orders.create");
        long scoped = employee(role, other, "ACTIVE");
        long plain = employee(roleOwn("orders.create"), other, "ACTIVE");
        long zone = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", a)
                .param("n", "Zona " + UniqueCodes.hex(6)).query(Long.class).single();
        postJson("/api/sales-zones/" + zone + "/owner", "{\"employeeId\":" + plain + "}").andExpect(status().isBadRequest());
        postJson("/api/sales-zones/" + zone + "/owner", "{\"employeeId\":" + scoped + "}").andExpect(status().isOk());
    }

    @Test
    void inventoryCommissionOptions() throws Exception {
        String role = roleAll();
        long scoped = employee(role, other, "ACTIVE");
        long blocked = employee(role, other, "BLOCKED");
        long plain = employee("OPERATOR", other, "ACTIVE");
        long warehouse = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", a)
                .param("n", "Ombor " + UniqueCodes.hex(6)).query(Long.class).single();
        mvc.perform(get("/api/inventory-counts/scope-options").param("warehouseId", String.valueOf(warehouse)).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staff[*].id").value(hasItem((int) scoped)))
                .andExpect(jsonPath("$.staff[*].id").value(not(hasItem((int) blocked))))
                .andExpect(jsonPath("$.staff[*].id").value(not(hasItem((int) plain))));
    }

    @Test
    void messagesReachAllBranchesStaffOnlyWithActiveRole() throws Exception {
        long scoped = employee(roleAll(), other, "ACTIVE");
        long inactive = employee(role("all", false), other, "ACTIVE");
        long plain = employee("OPERATOR", other, "ACTIVE");
        long local = employee("OPERATOR", a, "ACTIVE");
        // Filialga xabar (BRANCH): «all» xodimi ikkinchi filialda ham oladi; oddiy va nofaol rol xodimi — yoʻq
        MvcResult r = postJson("/api/messages/threads",
                "{\"audience\":\"BRANCH\",\"branchId\":" + a + ",\"message\":{\"kind\":\"MESSAGE\",\"body\":\"Salom\"}}")
                .andExpect(status().isCreated())
                .andReturn();
        long thread = ((Number) com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.threadId")).longValue();
        java.util.List<Long> members = jdbc.sql("SELECT employee_id FROM msg_participant WHERE thread_id = :t").param("t", thread)
                .query(Long.class).list();
        org.assertj.core.api.Assertions.assertThat(members).contains(scoped, local).doesNotContain(inactive, plain);
        // Shaxsiy xabar: filial A operatori «all» xodimiga yoza oladi, nofaol rol va boshqa filial xodimiga — yoʻq
        Cookie operator = login("OPERATOR", a);
        String person = "{\"audience\":\"PERSON\",\"employeeIds\":[%d],\"message\":{\"kind\":\"MESSAGE\",\"body\":\"Salom\"}}";
        mvc.perform(post("/api/messages/threads").with(csrf()).cookie(operator).contentType(MediaType.APPLICATION_JSON)
                        .content(person.formatted(scoped)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/messages/threads").with(csrf()).cookie(operator).contentType(MediaType.APPLICATION_JSON)
                        .content(person.formatted(inactive)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/messages/threads").with(csrf()).cookie(operator).contentType(MediaType.APPLICATION_JSON)
                        .content(person.formatted(plain)))
                .andExpect(status().isForbidden());
    }

    // ===== yordamchilar =====

    private org.springframework.test.web.servlet.ResultActions putJson(String path, String body) throws Exception {
        return mvc.perform(put(path).with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private org.springframework.test.web.servlet.ResultActions postJson(String path, String body) throws Exception {
        return mvc.perform(post(path).with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Rol doirasi «all», berilgan ruxsatlar bilan (Operator nusxasi). */
    private String roleAll(String... perms) {
        return role("all", perms);
    }

    private String roleOwn(String... perms) {
        return role("own", perms);
    }

    private String role(String scope, String... perms) {
        return role(scope, true, perms);
    }

    private String role(String scope, boolean active, String... perms) {
        String code = "T_BS_" + UniqueCodes.letters(6);
        jdbc.sql("""
                INSERT INTO role (code, name, scope, home_kind, copied_from, active)
                SELECT :c, 'Sinov ' || :c, :s, home_kind, id, :a FROM role WHERE code = 'OPERATOR'""")
                .param("c", code).param("s", scope).param("a", active).update();
        for (String p : perms) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) SELECT id, :p FROM role WHERE code = :c ON CONFLICT DO NOTHING")
                    .param("p", p).param("c", code).update();
        }
        return code;
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Firma ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(820_000_000L, 820_000_000L + 89_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long employee(String role, long branchId, String status) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password, status, blocked_reason)
                SELECT :l, 'Sinov ' || :l, id, :b, :h, false, :s, CASE WHEN :s = 'BLOCKED' THEN 'sinov' END FROM role WHERE code = :r
                RETURNING id""")
                .param("l", "bs" + UniqueCodes.hex(8))
                .param("r", role)
                .param("b", branchId)
                .param("h", encoder.encode(PASSWORD))
                .param("s", status)
                .query(Long.class)
                .single();
    }

    private Cookie login(String role, long branchId) throws Exception {
        long id = employee(role, branchId, "ACTIVE");
        String login = jdbc.sql("SELECT login FROM employee WHERE id = :id").param("id", id).query(String.class).single();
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
