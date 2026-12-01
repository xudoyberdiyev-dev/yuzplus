package uz.yuzplus.identity.employee;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

/**
 * Xodimni bloklash (sessiyasi tugaydi), blokdan chiqarish, vaqtinchalik parol, audit jurnali.
 * {@code @Transactional} emas: Spring Session o'z (REQUIRES_NEW) tranzaksiyasida ishlaydi — test tranzaksiyasi
 * sessiya qatorini qulflab qo'ysa, keyingi so'rov o'zini kutib qoladi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class EmployeeAdminIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private long employee(String login, String role) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :login, id, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
    }

    private Cookie login(String login) throws Exception {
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
        throw new AssertionError("sessiya yo'q");
    }

    private static String uniq(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 6);
    }

    @Test
    void blockEndsSessionsAndIsAudited() throws Exception {
        String adminLogin = uniq("adm");
        long adminId = employee(adminLogin, "ADMIN");
        String opLogin = uniq("op");
        long opId = employee(opLogin, "OPERATOR");
        Cookie admin = login(adminLogin);
        Cookie operator = login(opLogin);

        mvc.perform(get("/api/employees").cookie(admin)).andExpect(status().isOk());
        mvc.perform(get("/api/branches").cookie(operator)).andExpect(status().isOk());

        mvc.perform(post("/api/employees/" + opId + "/block")
                        .with(csrf())
                        .cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Ishdan ketdi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));

        mvc.perform(get("/api/auth/me").cookie(operator)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + opLogin + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("auth.blocked"));

        mvc.perform(post("/api/employees/" + adminId + "/block")
                        .with(csrf())
                        .cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("employee.cannotBlockSelf"));

        mvc.perform(post("/api/employees/" + opId + "/unblock").with(csrf()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mvc.perform(post("/api/employees/" + opId + "/reset-password")
                        .with(csrf())
                        .cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temporaryPassword\":\"Vaqtincha-777\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        mvc.perform(get("/api/audit").param("entityType", "employee").param("size", "100").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total", greaterThanOrEqualTo(3)))
                .andExpect(jsonPath("$.items[?(@.action == 'employee.block' && @.reason == 'Ishdan ketdi')]").exists());

        // Audit jurnali (prototip AuditLog): harakat turi, obyekt nomi, yorliqlar soni, filtrlar, chiplar, eksport
        mvc.perform(get("/api/audit").param("category", "BLOCK").param("entityType", "employee").param("size", "100").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].category").value("BLOCK"))
                .andExpect(jsonPath("$.items[0].objectLabel").isNotEmpty())
                .andExpect(jsonPath("$.views[?(@.view == 'ALL')].count").value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.greaterThanOrEqualTo(1))));
        mvc.perform(get("/api/audit").param("view", "FAIL").param("q", "Ishdan ketdi").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/audit").param("q", "Ishdan ketdi").param("from", java.time.LocalDate.now().minusDays(1).toString()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total", greaterThanOrEqualTo(1)));
        mvc.perform(get("/api/audit").param("q", "Ishdan ketdi").param("to", "2000-01-01").cookie(admin))
                .andExpect(jsonPath("$.total").value(0));
        // S1: «Nazoratdagi» koʻrinishi — id indeks bilan taqqoslanadi; raqam boʻlmagan entity_id xato bermaydi
        long ctrlProduct = jdbc.sql("""
                INSERT INTO product (unit_id, code, name, controlled) SELECT id, :c, 'Nazorat S1', true FROM unit ORDER BY id LIMIT 1 RETURNING id""")
                .param("c", String.valueOf(10_000_000 + java.util.concurrent.ThreadLocalRandom.current().nextInt(89_999_999)))
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO audit_log (action, entity_type, entity_id, branch_id)
                SELECT x.a, x.t, x.i, (SELECT branch_id FROM employee WHERE id = :e)
                FROM (VALUES ('product.update', 'product', :id), ('setting.update', 'app_setting', 'abc')) AS x(a, t, i)""")
                .param("id", String.valueOf(ctrlProduct)).param("e", adminId).update();
        mvc.perform(get("/api/audit").param("view", "CTRL").param("entityType", "product").param("size", "100").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.entityId == '" + ctrlProduct + "')]").exists());
        mvc.perform(get("/api/audit").param("entityType", "app_setting").param("size", "100").cookie(admin))
                .andExpect(status().isOk());
        mvc.perform(get("/api/audit/facets").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[?(@.value == 'BLOCK')]").exists())
                .andExpect(jsonPath("$.entityTypes[?(@.value == 'employee')]").exists());
        mvc.perform(get("/api/audit/export").param("category", "BLOCK").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].category").value("BLOCK"));
    }

    @Test
    void operatorCannotManageEmployees() throws Exception {
        String opLogin = uniq("op");
        employee(opLogin, "OPERATOR");
        Cookie operator = login(opLogin);
        mvc.perform(get("/api/employees").cookie(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/audit").cookie(operator)).andExpect(status().isForbidden());
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder allBranches(long id, Cookie c, boolean on) {
        return post("/api/employees/" + id + "/all-branches").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":" + on + "}");
    }

    /** E3 (07.11.2026): Buxgalter standart holatda faqat o'z filiali; barcha filiallar — faqat Direktor bergan belgi bilan. */
    @Test
    void accountantSeesOwnBranchUnlessDirectorGrants() throws Exception {
        String accLogin = uniq("acc");
        long accId = employee(accLogin, "ACCOUNTANT");
        String dirLogin = uniq("dir");
        employee(dirLogin, "DIRECTOR");
        String admLogin = uniq("adm");
        employee(admLogin, "ADMIN");
        String opLogin = uniq("op");
        long opId = employee(opLogin, "OPERATOR");

        Cookie acc = login(accLogin);
        mvc.perform(get("/api/auth/me").cookie(acc)).andExpect(jsonPath("$.allBranches").value(false));

        // Faqat Direktor beradi (Bosh administrator ham emas)
        Cookie admin = login(admLogin);
        mvc.perform(allBranches(accId, admin, true)).andExpect(status().isForbidden());
        Cookie director = login(dirLogin);
        // BG1 X1 (egasi qarori 26.11.2026): istalgan rolga — masalan, operator
        mvc.perform(allBranches(opId, director, true)).andExpect(status().isOk()).andExpect(jsonPath("$.allBranches").value(true));
        Cookie op = login(opLogin);
        mvc.perform(get("/api/auth/me").cookie(op)).andExpect(jsonPath("$.allBranches").value(true));
        // har filial roʻyxatida koʻrinadi (tanlash roʻyxatlari)
        long anyBranch = jdbc.sql("SELECT id FROM branch WHERE active ORDER BY id DESC LIMIT 1").query(Long.class).single();
        mvc.perform(get("/api/employees").param("branchId", String.valueOf(anyBranch)).cookie(director))
                .andExpect(jsonPath("$[?(@.id == " + opId + ")]").exists());
        mvc.perform(allBranches(opId, director, false)).andExpect(jsonPath("$.allBranches").value(false));
        mvc.perform(allBranches(accId, director, true)).andExpect(status().isOk()).andExpect(jsonPath("$.allBranches").value(true));
        // Eski sessiya tugaydi; qayta kirganda — barcha filiallar
        mvc.perform(get("/api/auth/me").cookie(acc)).andExpect(status().isUnauthorized());
        acc = login(accLogin);
        mvc.perform(get("/api/auth/me").cookie(acc)).andExpect(jsonPath("$.allBranches").value(true));
        // Audit
        mvc.perform(get("/api/audit").param("entityType", "employee").param("size", "100").cookie(director))
                .andExpect(jsonPath("$.items[?(@.action == 'employee.allBranches')]").exists());
        // Olib qo'yish
        mvc.perform(allBranches(accId, director, false)).andExpect(jsonPath("$.allBranches").value(false));
        acc = login(accLogin);
        mvc.perform(get("/api/auth/me").cookie(acc)).andExpect(jsonPath("$.allBranches").value(false));
        // BG1 X1: V48 baza cheklovi olib tashlangan (V121) — belgi istalgan rolda saqlanadi
        jdbc.sql("UPDATE employee SET all_branches = true WHERE id = :id").param("id", opId).update();
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT all_branches FROM employee WHERE id = :id").param("id", opId)
                .query(Boolean.class).single()).isTrue();
        jdbc.sql("UPDATE employee SET all_branches = false WHERE id = :id").param("id", opId).update();
    }

    /** XB2–XB5 (egasi 01.12): qoʻshilish tartibi, rol qisqa maʼlumoti filial rahbariga, login band xabari, filial oʻrinlari. */
    @Test
    void staffPageOrderRoleSummaryLoginBusyAndBranchSeats() throws Exception {
        long branch = jdbc.sql("SELECT id FROM branch WHERE active ORDER BY id LIMIT 1").query(Long.class).single();
        String code = jdbc.sql("SELECT lower(code) FROM branch WHERE id = :b").param("b", branch).query(String.class).single();
        String bmLogin = uniq("bm");
        long bm = employee(bmLogin, "BRANCH_MANAGER");
        String first = uniq("xbfirst");
        long a = employee(first, "WAREHOUSE_MANAGER");
        String second = uniq("xbsecond");
        long b = employee(second, "OPERATOR");
        jdbc.sql("UPDATE employee SET branch_id = :b WHERE id IN (:ids)").param("b", branch).param("ids", java.util.List.of(bm, a, b)).update();
        Cookie manager = login(bmLogin);

        // XB2: roʻyxat — qoʻshilish tartibida (id ASC)
        String body = mvc.perform(get("/api/employees").cookie(manager)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body.indexOf("\"login\":\"" + first + "\"")).isLessThan(body.indexOf("\"login\":\"" + second + "\""));

        // XB3: filial rahbari (roles.view yoʻq) — matritsa 403, qisqa maʼlumot bor (qamrov bayroqlari bilan)
        mvc.perform(get("/api/roles/matrix").cookie(manager)).andExpect(status().isForbidden());
        mvc.perform(get("/api/roles/summary").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'WAREHOUSE_MANAGER')].staffFlags[*]").value(org.hamcrest.Matchers.hasItem("special.whs")))
                .andExpect(jsonPath("$[?(@.code == 'BRANCH_MANAGER')].staffFlags[*]").value(org.hamcrest.Matchers.hasItem("approvals.branch")))
                .andExpect(jsonPath("$[?(@.code == 'CASHIER')].staffFlags[*]").value(org.hamcrest.Matchers.hasItem("special.till")))
                .andExpect(jsonPath("$[?(@.code == 'OPERATOR')].home").value(org.hamcrest.Matchers.hasItem("operator")));

        // XB4: band login — filial nomi, ism (shu filial doirasida) va boʻsh variantlar (raqam, filial kodi)
        String dirLogin = uniq("dir");
        employee(dirLogin, "DIRECTOR");
        Cookie director = login(dirLogin);
        mvc.perform(get("/api/employees/login-check").param("login", first).param("branchId", String.valueOf(branch)).cookie(director))
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.takenBranch").isNotEmpty())
                .andExpect(jsonPath("$.takenBy").value("Sinov " + first))
                .andExpect(jsonPath("$.alternatives[0]").value(first + "2"))
                .andExpect(jsonPath("$.alternatives[1]").value(first + "." + code));
        mvc.perform(get("/api/employees/login-check").param("login", uniq("free")).cookie(director))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.alternatives").isEmpty());

        // XB5: filial oʻrinlari; bloklangan xodim oʻrin egallamaydi
        long before = Long.parseLong(com.jayway.jsonpath.JsonPath.read(mvc.perform(get("/api/employees/seats").param("branchId", String.valueOf(branch))
                .cookie(director)).andReturn().getResponse().getContentAsString(), "$.branchUsed").toString());
        jdbc.sql("UPDATE employee SET status = 'BLOCKED' WHERE id = :id").param("id", b).update();
        mvc.perform(get("/api/employees/seats").param("branchId", String.valueOf(branch)).cookie(director))
                .andExpect(jsonPath("$.branchUsed").value((int) (before - 1)))
                .andExpect(jsonPath("$.limit").value(40));
        mvc.perform(get("/api/employees/seats").cookie(director)).andExpect(jsonPath("$.branchUsed").doesNotExist());
    }
}
