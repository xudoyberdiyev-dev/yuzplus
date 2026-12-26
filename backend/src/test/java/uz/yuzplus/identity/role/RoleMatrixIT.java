package uz.yuzplus.identity.role;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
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

/** Rollar va ruxsatlar matritsasi: ko'rish, rol nusxasi, ruxsatlarni o'zgartirish, Direktor himoyasi, kirishda kuchga kirishi. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class RoleMatrixIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private String employee(String roleCode) {
        String login = "rol" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", roleCode)
                .update();
        return login;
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

    @Test
    void copyEditAndEffect() throws Exception {
        Cookie admin = login(employee("ADMIN"));
        mvc.perform(get("/api/roles/matrix").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", hasSize(183)))
                .andExpect(jsonPath("$.grants.DRIVER", hasSize(2)));

        String name = "Katta operator " + UUID.randomUUID().toString().substring(0, 4);
        MvcResult copy = mvc.perform(post("/api/roles/OPERATOR/copy").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.system").value(false))
                .andReturn();
        String code = copy.getResponse().getContentAsString().replaceAll(".*\"code\":\"([A-Z0-9_]+)\".*", "$1");
        mvc.perform(post("/api/roles/OPERATOR/copy").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isConflict());

        // Nusxaga narx o'rnatish ruxsati qo'shiladi
        mvc.perform(put("/api/roles/" + code + "/permissions").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"orders.create\",\"prices.view\",\"prices.create\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grants." + code, hasSize(3)));
        Cookie custom = login(employee(code));
        mvc.perform(get("/api/auth/me").cookie(custom))
                .andExpect(jsonPath("$.permissions", hasItem("prices.create")))
                .andExpect(jsonPath("$.permissions", not(hasItem("clients.create"))));

        mvc.perform(put("/api/roles/" + code + "/permissions").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"nope.key\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("role.unknownPermission"));
        mvc.perform(put("/api/roles/DIRECTOR/permissions").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.directorProtected"));
        mvc.perform(put("/api/roles/ADMIN/permissions").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"staff.view\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.adminNeedsRoles"));

        Cookie manager = login(employee("BRANCH_MANAGER"));
        mvc.perform(get("/api/roles/matrix").cookie(manager)).andExpect(status().isForbidden());
    }

    @Test
    void q12MoneyApprovalsOnlyDirectorAndAdmin() throws Exception {
        Cookie admin = login(employee("ADMIN"));
        mvc.perform(get("/api/roles/matrix").cookie(admin))
                .andExpect(jsonPath("$.permissions[?(@.key == 'cash.approve')].lock", hasItem("top")))
                .andExpect(jsonPath("$.grants.BRANCH_MANAGER", not(hasItem("cash.approve"))))
                .andExpect(jsonPath("$.grants.BRANCH_MANAGER", hasItem("cash.supervise")));
        // Filial rahbariga (va nusxa rolga) pul tasdigʻi berilmaydi
        mvc.perform(put("/api/roles/BRANCH_MANAGER/permissions").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"cash.view\",\"cash.approve\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.topOnly"));
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(null, "Gʻaznachi " + UUID.randomUUID().toString().substring(0, 4), "own", "operator", true,
                                "\"cash.view\",\"payments.ytApprove\"")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.topOnly"));
        // Bosh administrator nusxasi — pul tasdiqlarisiz
        String name = "Admin nusxa " + UUID.randomUUID().toString().substring(0, 4);
        MvcResult copy = mvc.perform(post("/api/roles/ADMIN/copy").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = copy.getResponse().getContentAsString().replaceAll(".*\"code\":\"([A-Z0-9_]+)\".*", "$1");
        mvc.perform(get("/api/roles/matrix").cookie(admin))
                .andExpect(jsonPath("$.grants." + code, not(hasItem("cash.approve"))))
                .andExpect(jsonPath("$.grants." + code, hasItem("cash.supervise")));
    }

    private String draft(String code, String name, String scope, String home, boolean active, String perms) {
        return "{\"roles\":[{\"code\":" + (code == null ? "null" : "\"" + code + "\"") + ",\"name\":\"" + name
                + "\",\"description\":\"Sinov\",\"scope\":\"" + scope + "\",\"home\":\"" + home + "\",\"active\":" + active
                + ",\"permissions\":[" + perms + "],\"copiedFrom\":\"OPERATOR\"}]}";
    }

    @Test
    void matrixSaveCreatesRoleWithScopeHomeAndDependencies() throws Exception {
        Cookie admin = login(employee("ADMIN"));
        mvc.perform(get("/api/roles/matrix").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions[?(@.key == 'orders.create')].group", hasItem("sales")))
                .andExpect(jsonPath("$.permissions[?(@.key == 'orders.create')].page", hasItem("orders")))
                .andExpect(jsonPath("$.permissions[?(@.key == 'approvals.director')].lock", hasItem("dir")))
                .andExpect(jsonPath("$.roles[?(@.code == 'DIRECTOR')].scope", hasItem("all")))
                .andExpect(jsonPath("$.roles[?(@.code == 'WAREHOUSE_MANAGER')].home", hasItem("keeper")))
                .andExpect(jsonPath("$.defaults.DRIVER", hasSize(2)));

        String name = "Narxchi " + UUID.randomUUID().toString().substring(0, 4);
        // Rol doirasi «Barcha filiallar» — faqat Direktor (E14): Bosh administrator yaratolmaydi
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(null, name, "all", "purchase", true, "\"prices.create\"")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.scopeDirectorOnly"));
        Cookie director = login(employee("DIRECTOR"));
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(null, name, "all", "purchase", true, "\"prices.create\"")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[?(@.name == '" + name + "')].scope", hasItem("all")))
                .andExpect(jsonPath("$.lastChange.at").exists());
        String code = jdbc.sql("SELECT code FROM role WHERE name = :n").param("n", name).query(String.class).single();
        // Amal yoqilsa — sahifani ko'rish ham avtomatik
        mvc.perform(get("/api/roles/matrix").cookie(admin))
                .andExpect(jsonPath("$.grants." + code, hasSize(2)))
                .andExpect(jsonPath("$.grants." + code, hasItem("prices.view")));

        Cookie custom = login(employee(code));
        mvc.perform(get("/api/auth/me").cookie(custom))
                .andExpect(jsonPath("$.role.home").value("purchase"))
                .andExpect(jsonPath("$.allBranches").value(true));

        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, name, "own", "purchase", true, "\"approvals.director\"")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.directorOnly"));
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, name, "own", "purchase", false, "")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.hasEmployees"));
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(null, "Operator", "own", "operator", true, "")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("role.nameTaken"));
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, name, "own", "nowhere", true, "")))
                .andExpect(status().isBadRequest());

        // Avvaldan bor standart to'plam o'zgarmaydi (Haydovchi — Jo'natish sahifasisiz)
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(draft("DRIVER", "Haydovchi", "own", "driver", true, "\"trip.driver\", \"messages.use\"")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grants.DRIVER", hasSize(2)));

        // Doira «o'z filiali» ga qaytsa — keyingi kirishda barcha filiallar yo'q; Bosh administrator oʻzgartirolmaydi
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, name, "own", "operator", true, "\"orders.view\"")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, name, "own", "operator", true, "\"orders.view\"")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(login(employee(code))))
                .andExpect(jsonPath("$.role.home").value("operator"))
                .andExpect(jsonPath("$.allBranches").value(false));
    }

    /** XV-1 (08.12): matritsani oʻzgartirish — roles.edit; oʻzida yoʻq ruxsatni bera olmaydi. XV-4: ochiq sessiya darhol yangilanadi. */
    @Test
    void xv1EditKeyNoEscalationAndXv4LiveSessionRefresh() throws Exception {
        String code = "XV_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system) VALUES (:c, :n, false) RETURNING id")
                .param("c", code).param("n", "XV sinov " + code).query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'roles.view')").param("r", roleId).update();
        Cookie viewer = login(employee(code));

        // Faqat koʻrish: matritsa ochiladi, yozish — 403
        mvc.perform(get("/api/roles/matrix").cookie(viewer)).andExpect(status().isOk());
        mvc.perform(put("/api/roles/OPERATOR/permissions").with(csrf()).cookie(viewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"orders.view\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/roles/OPERATOR/copy").with(csrf()).cookie(viewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"XV nusxa " + code + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(viewer).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(null, "XV yangi " + code, "own", "operator", true, "")))
                .andExpect(status().isForbidden());

        // Direktor rolga roles.edit beradi — xodim qayta kirmasdan (oʻsha sessiya) yangi ruxsat bilan ishlaydi (XV-4)
        Cookie director = login(employee("DIRECTOR"));
        mvc.perform(put("/api/roles/" + code + "/permissions").with(csrf()).cookie(director)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"roles.view\",\"roles.edit\",\"orders.view\"]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", hasItem("roles.edit")));

        // Imtiyozni oshirish yoʻq: oʻzida yoʻq prices.cost ni Operatorga bera olmaydi; tannarxli rol nusxasi ham yoʻq
        String operatorPerms = String.join(",", jdbc.sql("""
                SELECT '"' || rp.permission_key || '"' FROM role_permission rp JOIN role r ON r.id = rp.role_id WHERE r.code = 'OPERATOR'""")
                .query(String.class).list());
        mvc.perform(put("/api/roles/OPERATOR/permissions").with(csrf()).cookie(viewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[" + operatorPerms + ",\"prices.cost\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.grantNotOwned"));
        mvc.perform(post("/api/roles/ACCOUNTANT/copy").with(csrf()).cookie(viewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"XV buxgalter " + code + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.grantNotOwned"));
        // Oʻzida bor ruxsat — mumkin (oʻzgarishsiz toʻplam + orders.view allaqachon bor)
        mvc.perform(put("/api/roles/OPERATOR/permissions").with(csrf()).cookie(viewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[" + operatorPerms + "]}"))
                .andExpect(status().isOk());

        // Ruxsat olib tashlansa — ochiq sessiyada darhol kuchga kiradi
        mvc.perform(put("/api/roles/" + code + "/permissions").with(csrf()).cookie(director)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[\"orders.view\"]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/roles/matrix").cookie(viewer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/auth/me").cookie(viewer))
                .andExpect(jsonPath("$.permissions", not(hasItem("roles.view"))));
    }

    /** XV-1/E14: roles.edit egasi (Direktor emas) rol doirasini oʻzgartirmaydi va oʻzida yoʻq pul kalitini bera olmaydi. */
    @Test
    void xv1ScopeAndMoneyKeysStayWithGrantor() throws Exception {
        String code = "XS_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long roleId = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :n, false, 'own') RETURNING id")
                .param("c", code).param("n", "XS sinov " + code).query(Long.class).single();
        for (String k : new String[] {"roles.view", "roles.edit", "orders.view"}) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :k)").param("r", roleId).param("k", k).update();
        }
        Cookie editor = login(employee(code));
        // Oʻz rolining doirasi — «Barcha filiallar» ga oʻtkazilmaydi
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(editor).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, "XS sinov " + code, "all", "operator", true, "\"roles.view\",\"roles.edit\",\"orders.view\"")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.scopeDirectorOnly"));
        // Mavjud standart rolning doirasi ham
        String operatorPerms = String.join(",", jdbc.sql("""
                SELECT '"' || rp.permission_key || '"' FROM role_permission rp JOIN role r ON r.id = rp.role_id WHERE r.code = 'OPERATOR'""")
                .query(String.class).list());
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(editor).contentType(MediaType.APPLICATION_JSON)
                        .content(draft("OPERATOR", "Operator", "all", "operator", true, operatorPerms)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.scopeDirectorOnly"));
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT scope FROM role WHERE code IN (:c, 'OPERATOR') GROUP BY scope")
                .param("c", code).query(String.class).list()).containsExactly("own");

        // «Pul» guruhidagi amal kaliti (cash.supervise) — beruvchida yoʻq: ikkala yoʻl bilan ham berilmaydi
        org.assertj.core.api.Assertions.assertThat(operatorPerms).doesNotContain("cash.supervise");
        mvc.perform(put("/api/roles/OPERATOR/permissions").with(csrf()).cookie(editor)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"permissions\":[" + operatorPerms + ",\"cash.supervise\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.grantNotOwned"));
        mvc.perform(put("/api/roles/matrix").with(csrf()).cookie(editor).contentType(MediaType.APPLICATION_JSON)
                        .content(draft(code, "XS sinov " + code, "own", "operator", true,
                                "\"roles.view\",\"roles.edit\",\"orders.view\",\"cash.view\",\"cash.supervise\"")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("role.grantNotOwned"));
        mvc.perform(get("/api/roles/matrix").cookie(editor))
                .andExpect(jsonPath("$.grants." + code, not(hasItem("cash.supervise"))))
                .andExpect(jsonPath("$.grants.OPERATOR", not(hasItem("cash.supervise"))));

        // «Barcha filiallar» doirali rol nusxasi Direktor boʻlmagan beruvchida — «Oʻz filiali» bilan
        Cookie admin = login(employee("ADMIN"));
        String name = "XS admin nusxa " + UUID.randomUUID().toString().substring(0, 4);
        mvc.perform(post("/api/roles/ADMIN/copy").with(csrf()).cookie(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.scope").value("own"));
    }

    /** XV-4: sessiyaning mutlaq muddati (sessionMaxHours, standart 12 soat) — faollikdan qatʼi nazar tugaydi. */
    @Test
    void xv4AbsoluteSessionLifetime() throws Exception {
        String login = employee("OPERATOR");
        Cookie c = login(login);
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isOk());
        jdbc.sql("UPDATE platform.spring_session SET creation_time = creation_time - :ms WHERE principal_name = :l")
                .param("ms", 11L * 3_600_000L).param("l", login).update();
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isOk());
        jdbc.sql("UPDATE platform.spring_session SET creation_time = creation_time - :ms WHERE principal_name = :l")
                .param("ms", 2L * 3_600_000L).param("l", login).update();
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isUnauthorized());
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT count(*) FROM platform.spring_session WHERE principal_name = :l")
                .param("l", login).query(Long.class).single()).isZero();
    }

    /** XV-4: joriy kompaniyaga «almashtirish» seans muddatini yangilamaydi. */
    @Test
    void xv4SameCompanySwitchKeepsLifetime() throws Exception {
        String login = employee("OPERATOR");
        Cookie c = login(login);
        jdbc.sql("UPDATE platform.spring_session SET creation_time = creation_time - :ms WHERE principal_name = :l")
                .param("ms", 11L * 3_600_000L).param("l", login).update();
        MvcResult r = mvc.perform(post("/api/auth/company").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companyId\":1}"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie after = c;
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                after = new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        jdbc.sql("UPDATE platform.spring_session SET creation_time = creation_time - :ms WHERE principal_name = :l")
                .param("ms", 2L * 3_600_000L).param("l", login).update();
        mvc.perform(get("/api/auth/me").cookie(after)).andExpect(status().isUnauthorized());
    }
}
