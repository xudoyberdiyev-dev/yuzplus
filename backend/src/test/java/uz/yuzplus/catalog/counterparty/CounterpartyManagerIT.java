package uz.yuzplus.catalog.counterparty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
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
 * V2-M2 «Masʼul menejer»: bitta mijozga va ommaviy biriktirish, filial doirasi, faol xodim tekshiruvi, audit, ruxsat va kalit,
 * buyurtmadagi yaratilgan paytdagi masʼul (keyin almashsa eski buyurtma oʻzgarmaydi), «Masʼuli yoʻq» filtri.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CounterpartyManagerIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Masʼul sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long employee(String role, long branch, String status) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password, status, blocked_reason)
                SELECT :login, 'Xodim ' || :login, id, :b, 'x', false, :s, CASE WHEN :s = 'BLOCKED' THEN 'sinov' END
                FROM role WHERE code = :role RETURNING id""")
                .param("login", "mg" + UniqueCodes.hex(8))
                .param("b", branch)
                .param("s", status)
                .param("role", role)
                .query(Long.class)
                .single();
    }

    private Cookie loginAs(String role, long branchId) throws Exception {
        String login = "mm" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :b, :hash, false FROM role WHERE code = :role""")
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

    private long customer(long branch, String tag, Long zone) {
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(400_000_000L, 400_000_000L + 99_999_999L)))
                .param("n", "Dorixona " + tag + " " + UniqueCodes.hex(4))
                .query(Long.class)
                .single();
        jdbc.sql("UPDATE counterparty SET search_text = lower(name) WHERE id = :id").param("id", id).update();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", id).param("b", branch).param("z", zone).update();
        return id;
    }

    private long order(long branch, long warehouse, long customer, long by) {
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, created_by)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', :e) RETURNING id""")
                .param("n", "BY-MG-" + UniqueCodes.hex(8))
                .param("b", branch).param("w", warehouse).param("c", customer).param("e", by)
                .query(Long.class)
                .single();
    }

    private Long manager(long counterparty) {
        return jdbc.sql("SELECT coalesce(manager_employee_id, 0) FROM counterparty WHERE id = :id").param("id", counterparty)
                .query(Long.class).optional().filter(v -> v != 0).orElse(null);
    }

    private Long orderManager(long order) {
        return jdbc.sql("SELECT coalesce(manager_employee_id, 0) FROM sales_order WHERE id = :id").param("id", order)
                .query(Long.class).optional().filter(v -> v != 0).orElse(null);
    }

    private ResultActions setOne(Cookie s, long id, Long employee) throws Exception {
        return mvc.perform(put("/api/counterparties/" + id + "/manager").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeId\":" + employee + "}"));
    }

    private ResultActions assign(Cookie s, String body) throws Exception {
        return mvc.perform(post("/api/counterparties/managers/assign").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void managerAssignment() throws Exception {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            scenario();
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    /**
     * Bir nechta firma (filial): rol doirasi «barcha filiallar» xodimi boshqa filialga bogʻlangan boʻlsa ham masʼul qilib
     * saqlanadi (bitta va ommaviy); oddiy boshqa filial va bloklangan xodim — rad.
     */
    @Test
    void scopeAllEmployeeAssignableInEveryBranch() throws Exception {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            long a = branch();
            long b = branch();
            String tag = "ma" + UniqueCodes.hex(6);
            long c1 = customer(a, tag, null);
            long c2 = customer(a, tag, null);
            String allRole = "T_MG_ALL_" + UniqueCodes.letters(4);
            jdbc.sql("""
                    INSERT INTO role (code, name, scope, home_kind, copied_from)
                    SELECT :c, 'Sinov ' || :c, 'all', home_kind, id FROM role WHERE code = 'OPERATOR'""").param("c", allRole).update();
            long scoped = employee(allRole, b, "ACTIVE");
            long scopedBlocked = employee(allRole, b, "BLOCKED");
            String inactiveRole = "T_MG_OFF_" + UniqueCodes.letters(4);
            jdbc.sql("""
                    INSERT INTO role (code, name, scope, home_kind, copied_from, active)
                    SELECT :c, 'Sinov ' || :c, 'all', home_kind, id, false FROM role WHERE code = 'OPERATOR'""").param("c", inactiveRole).update();
            long scopedInactive = employee(inactiveRole, b, "ACTIVE");
            long director = employee("DIRECTOR", b, "ACTIVE");
            long eB = employee("OPERATOR", b, "ACTIVE");
            Cookie boss = loginAs("BRANCH_MANAGER", a);

            setOne(boss, c1, scoped).andExpect(status().isOk()).andExpect(jsonPath("$.manager.id").value(scoped));
            assertThat(manager(c1)).isEqualTo(scoped);
            setOne(boss, c1, director).andExpect(status().isOk());
            assertThat(manager(c1)).isEqualTo(director);
            setOne(boss, c1, eB).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("counterparty.managerInvalid"));
            setOne(boss, c1, scopedBlocked).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("counterparty.managerInvalid"));
            // nofaol rol (doirasi «all» boʻlsa ham) — boshqa filialda masʼul boʻlmaydi
            setOne(boss, c1, scopedInactive).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("counterparty.managerInvalid"));
            assertThat(manager(c1)).isEqualTo(director);

            assign(boss, "{\"scope\":\"SELECTED\",\"ids\":[" + c2 + "],\"employeeId\":" + scoped + "}").andExpect(status().isOk());
            assertThat(manager(c2)).isEqualTo(scoped);
            assign(boss, "{\"scope\":\"SELECTED\",\"ids\":[" + c2 + "],\"employeeId\":" + eB + "}").andExpect(status().isBadRequest());
            assign(boss, "{\"scope\":\"SELECTED\",\"ids\":[" + c2 + "],\"employeeId\":" + scopedInactive + "}")
                    .andExpect(status().isBadRequest());
            assertThat(manager(c2)).isEqualTo(scoped);
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void scenario() throws Exception {
        long a = branch();
        long b = branch();
        long warehouse = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", a)
                .query(Long.class).single();
        long zone = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", a)
                .param("n", "Zona " + UniqueCodes.hex(6)).query(Long.class).single();
        String tag = "mg" + UniqueCodes.hex(6);
        long c1 = customer(a, tag, zone);
        long c2 = customer(a, tag, null);
        long c3 = customer(b, tag, null);
        long eA = employee("OPERATOR", a, "ACTIVE");
        long eA2 = employee("WAREHOUSE_MANAGER", a, "ACTIVE");
        long eB = employee("OPERATOR", b, "ACTIVE");
        long eBlocked = employee("OPERATOR", a, "BLOCKED");
        Cookie boss = loginAs("BRANCH_MANAGER", a);

        // Bitta mijoz: faol, oʻz filiali xodimi (operator ham) — qabul; boshqa filial / bloklangan / yoʻq xodim — rad
        setOne(boss, c1, eA).andExpect(status().isOk()).andExpect(jsonPath("$.manager.id").value(eA));
        setOne(boss, c1, eB).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("counterparty.managerInvalid"));
        setOne(boss, c1, eBlocked).andExpect(status().isBadRequest());
        setOne(boss, c1, 999_999_999L).andExpect(status().isBadRequest());
        assertThat(manager(c1)).isEqualTo(eA);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'counterparty.manager' AND entity_id = :id")
                .param("id", String.valueOf(c1)).query(Long.class).single()).isEqualTo(1);

        // Buyurtma — yaratilgan paytdagi masʼul; keyin almashsa eski buyurtma oʻzgarmaydi; masʼulsiz mijozga buyurtma toʻxtamaydi
        long o1 = order(a, warehouse, c1, eA);
        assertThat(orderManager(o1)).isEqualTo(eA);
        setOne(boss, c1, eA2).andExpect(status().isOk());
        jdbc.sql("UPDATE sales_order SET note = 'tahrir', manager_employee_id = :m WHERE id = :id").param("m", eA2).param("id", o1).update();
        assertThat(orderManager(o1)).isEqualTo(eA);
        assertThat(orderManager(order(a, warehouse, c1, eA))).isEqualTo(eA2);
        assertThat(orderManager(order(a, warehouse, c2, eA))).isNull();
        // Yaratishda berilgan begona qiymat eʼtiborsiz — har doim mijozdan
        long o2 = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, created_by,
                                         manager_employee_id)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'TRANSFER', :e, :m) RETURNING id""")
                .param("n", "BY-MG-" + UniqueCodes.hex(8))
                .param("b", a).param("w", warehouse).param("c", c2).param("e", eA).param("m", eB)
                .query(Long.class)
                .single();
        assertThat(orderManager(o2)).isNull();
        // Qoralamada mijoz almashsa — yangi mijozning masʼuli
        jdbc.sql("UPDATE sales_order SET customer_id = :c WHERE id = :id").param("c", c1).param("id", o2).update();
        assertThat(orderManager(o2)).isEqualTo(eA2);
        jdbc.sql("UPDATE sales_order SET customer_id = :c WHERE id = :id").param("c", c2).param("id", o2).update();
        assertThat(orderManager(o2)).isNull();

        // Oldindan koʻrish (dryRun): xuddi shu doira soni, hech narsa oʻzgarmaydi va auditga yozilmaydi
        long auditBefore = jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'counterparty.manager'").query(Long.class).single();
        assign(boss, "{\"scope\":\"BRANCH\",\"branchId\":" + a + ",\"employeeId\":" + eA + ",\"dryRun\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changed").value(2));
        assign(boss, "{\"scope\":\"ALL\",\"employeeId\":" + eA + ",\"dryRun\":true}").andExpect(jsonPath("$.changed").value(2));
        assign(boss, "{\"scope\":\"BRANCH\",\"branchId\":" + b + ",\"employeeId\":" + eA + ",\"dryRun\":true}")
                .andExpect(status().isForbidden());
        assertThat(manager(c1)).isEqualTo(eA2);
        assertThat(manager(c2)).isNull();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'counterparty.manager'").query(Long.class).single())
                .isEqualTo(auditBefore);

        // Ommaviy: filial A — faqat A mijozlari; begona filial — 403; tanlangan begona mijoz — oʻzgarmaydi
        assign(boss, "{\"scope\":\"BRANCH\",\"branchId\":" + a + ",\"employeeId\":" + eA + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.changed").value(2));
        assign(boss, "{\"scope\":\"BRANCH\",\"branchId\":" + b + ",\"employeeId\":" + eA + "}").andExpect(status().isForbidden());
        assign(boss, "{\"scope\":\"SELECTED\",\"ids\":[" + c3 + "],\"employeeId\":" + eA + "}").andExpect(jsonPath("$.changed").value(0));
        assign(boss, "{\"scope\":\"ALL\",\"employeeId\":" + eA + "}").andExpect(jsonPath("$.changed").value(0));
        assertThat(manager(c3)).isNull();
        // Kartadan ham: faqat boshqa filialda sharti bor mijoz — 404, masʼul va audit oʻzgarmaydi
        setOne(boss, c3, eA).andExpect(status().isNotFound());
        setOne(boss, c3, null).andExpect(status().isNotFound());
        assertThat(manager(c3)).isNull();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'counterparty.manager' AND entity_id = :id")
                .param("id", String.valueOf(c3)).query(Long.class).single()).isZero();
        assign(boss, "{\"scope\":\"ALL\",\"employeeId\":" + eB + "}").andExpect(status().isBadRequest());
        assign(boss, "{\"scope\":\"ZONE\"}").andExpect(status().isBadRequest());

        // Oʻtkazish (eA → eA2), zona boʻyicha, «faqat masʼulsiz», olib tashlash
        assign(boss, "{\"scope\":\"FROM_EMPLOYEE\",\"fromEmployeeId\":" + eA + ",\"employeeId\":" + eA2 + "}")
                .andExpect(jsonPath("$.changed").value(2));
        assertThat(manager(c1)).isEqualTo(eA2);
        assertThat(manager(c2)).isEqualTo(eA2);
        assign(boss, "{\"scope\":\"ZONE\",\"zoneId\":" + zone + ",\"employeeId\":" + eA + "}").andExpect(jsonPath("$.changed").value(1));
        assertThat(manager(c1)).isEqualTo(eA);
        assign(boss, "{\"scope\":\"SELECTED\",\"ids\":[" + c2 + "],\"employeeId\":null}").andExpect(jsonPath("$.changed").value(1));
        assertThat(manager(c2)).isNull();
        assign(boss, "{\"scope\":\"BRANCH\",\"branchId\":" + a + ",\"employeeId\":" + eA2 + ",\"onlyUnassigned\":true}")
                .andExpect(jsonPath("$.changed").value(1));
        assertThat(manager(c1)).isEqualTo(eA);
        assertThat(manager(c2)).isEqualTo(eA2);

        // Roʻyxat filtrlari: masʼul boʻyicha va «Masʼuli yoʻq»
        Cookie director = loginAs("DIRECTOR", a);
        mvc.perform(get("/api/counterparties").cookie(director).param("q", tag).param("role", "CUSTOMER").param("noManager", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem((int) c3)))
                .andExpect(jsonPath("$.items[*].id", not(hasItem((int) c1))));
        mvc.perform(get("/api/counterparties").cookie(director).param("q", tag).param("role", "CUSTOMER")
                        .param("managerId", String.valueOf(eA)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].manager.id").value(eA));

        // Barcha filiallarni koʻradigan xodim boshqa filial xodimini ham biriktira oladi
        setOne(director, c3, eB).andExpect(status().isOk()).andExpect(jsonPath("$.manager.id").value(eB));

        // Zonaga cheklangan operator (clients.zoneOnly + clients.create): faqat bugun oʻziga biriktirilgan zona mijozlari
        long eA3 = employee("OPERATOR", a, "ACTIVE");
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_MANAGER", "OPERATOR", "clients.zoneOnly", "clients.create");
        Cookie operator = loginAs(zoneRole, a);
        long operatorId = jdbc.sql("SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = :r ORDER BY e.id DESC LIMIT 1")
                .param("r", zoneRole).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", zone).param("e", operatorId).param("by", eA)
                .update();
        assign(operator, "{\"scope\":\"ALL\",\"employeeId\":" + eA3 + ",\"dryRun\":true}").andExpect(jsonPath("$.changed").value(1));
        assign(operator, "{\"scope\":\"SELECTED\",\"ids\":[" + c2 + "],\"employeeId\":" + eA3 + "}")
                .andExpect(jsonPath("$.changed").value(0));
        assign(operator, "{\"scope\":\"FROM_EMPLOYEE\",\"fromEmployeeId\":" + eA2 + ",\"employeeId\":" + eA3 + "}")
                .andExpect(jsonPath("$.changed").value(0));
        assign(operator, "{\"scope\":\"ALL\",\"employeeId\":" + eA3 + "}").andExpect(jsonPath("$.changed").value(1));
        setOne(operator, c2, eA3).andExpect(status().isNotFound());
        assertThat(manager(c1)).isEqualTo(eA3);
        assertThat(manager(c2)).isEqualTo(eA2);
        assertThat(manager(c3)).isEqualTo(eB);

        // Ruxsatsiz — 403; kalit oʻchiq — 403, hech narsa oʻzgarmaydi
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", a);
        setOne(keeper, c1, eA2).andExpect(status().isForbidden());
        assign(keeper, "{\"scope\":\"ALL\",\"employeeId\":" + eA2 + "}").andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        setOne(boss, c1, eA2).andExpect(status().isForbidden());
        assign(boss, "{\"scope\":\"ALL\",\"employeeId\":" + eA2 + "}").andExpect(status().isForbidden());
        assertThat(manager(c1)).isEqualTo(eA3);
        // Kalit oʻchiq — roʻyxat va kartada masʼul maydoni yoʻq (filtr ham ishlamaydi)
        mvc.perform(get("/api/counterparties").cookie(director).param("q", tag).param("role", "CUSTOMER")
                        .param("managerId", String.valueOf(eA3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[*].manager", everyItem(nullValue())));
        mvc.perform(get("/api/counterparties/" + c1).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manager").value(nullValue()));
    }
}
