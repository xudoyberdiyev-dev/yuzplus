package uz.yuzplus.catalog.counterparty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/** Kontragent kartasiga yozish: litsenziya — koʻrish doirasi (zona, taʼminotchi tomoni); filial shartlari — xodim filiali. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CounterpartyWriteScopeIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String LICENSE = """
            {"number":"L-ASL","kind":"Farmatsevtika","issuedOn":"2025-01-10","validUntil":"2030-01-10","controlledAllowed":false}""";
    private static final String LICENSE_CHANGED = """
            {"number":"L-YANGI","kind":"Farmatsevtika","issuedOn":"2025-01-10","validUntil":"2030-01-10","controlledAllowed":true}""";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private record Session(Cookie cookie, long id) {}

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Yozish doirasi ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(710_000_000L, 710_000_000L + 89_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long employee(String role, long branchId, boolean allBranches) {
        String login = "ws" + UniqueCodes.hex(8);
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password, all_branches)
                SELECT :login, 'Sinov ' || :login, id, :b, :hash, false, :all FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("all", allBranches)
                .query(Long.class)
                .single();
    }

    private Session loginAs(String role, long branchId) throws Exception {
        long id = employee(role, branchId, false);
        String login = jdbc.sql("SELECT login FROM employee WHERE id = :id").param("id", id).query(String.class).single();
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

    /** Faqat berilgan ruxsatlar bilan rol (OPERATOR doirasi va bosh sahifasi). */
    private String bareRole(String code, String... perms) {
        jdbc.sql("""
                INSERT INTO role (code, name, scope, home_kind, copied_from)
                SELECT :c, 'Sinov ' || :c, scope, home_kind, id FROM role WHERE code = 'OPERATOR'
                ON CONFLICT (code) DO NOTHING""")
                .param("c", code)
                .update();
        for (String p : perms) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) SELECT id, :p FROM role WHERE code = :c ON CONFLICT DO NOTHING")
                    .param("c", code)
                    .param("p", p)
                    .update();
        }
        return code;
    }

    private long counterparty(boolean customer, boolean supplier) {
        String name = "Kontragent ws " + UniqueCodes.hex(6);
        return jdbc.sql("""
                INSERT INTO counterparty (tin, name, is_customer, is_supplier, search_text) VALUES (:t, :n, :c, :s, lower(:n)) RETURNING id""")
                .param("t", String.valueOf(UniqueCodes.nextLong(470_000_000L, 470_000_000L + 89_999_999L)))
                .param("n", name)
                .param("c", customer)
                .param("s", supplier)
                .query(Long.class)
                .single();
    }

    private long newZone(long branch) {
        return jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch)
                .param("n", "Zona " + UniqueCodes.hex(6)).query(Long.class).single();
    }

    private void zone(long counterparty, long branch, long zone) {
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", counterparty).param("b", branch).param("z", zone).update();
    }

    private void own(long zone, long operator, long by) {
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", zone).param("e", operator).param("by", by)
                .update();
    }

    private long license(long counterparty) {
        return jdbc.sql("""
                INSERT INTO counterparty_license (counterparty_id, number, kind, controlled_allowed)
                VALUES (:c, 'L-ASL', 'Farmatsevtika', false) RETURNING id""")
                .param("c", counterparty).query(Long.class).single();
    }

    private int licenses(long counterparty) {
        return jdbc.sql("SELECT count(*) FROM counterparty_license WHERE counterparty_id = :c").param("c", counterparty)
                .query(Integer.class).single();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie c, String body) {
        return b.with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void licenseWriteRespectsZoneScope() throws Exception {
        long b = branch();
        long ownZone = newZone(b);
        long otherZone = newZone(b);
        long cIn = counterparty(true, false);
        zone(cIn, b, ownZone);
        long cOut = counterparty(true, false);
        zone(cOut, b, otherZone);
        long boss = employee("DIRECTOR", b, false);
        Session op = loginAs(bareRole("T_WS_ZONE_LIC", "clients.zoneOnly", "clients.view", "clients.lic"), b);
        own(ownZone, op.id(), boss);

        // Begona zona mijozi: qoʻshish ham, tahrir ham — 404 va bazada oʻzgarish yoʻq
        mvc.perform(json(post("/api/counterparties/" + cOut + "/licenses"), op.cookie(), LICENSE)).andExpect(status().isNotFound());
        assertThat(licenses(cOut)).isZero();
        long foreign = license(cOut);
        mvc.perform(json(put("/api/counterparties/" + cOut + "/licenses/" + foreign), op.cookie(), LICENSE_CHANGED))
                .andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT number FROM counterparty_license WHERE id = :l").param("l", foreign).query(String.class).single())
                .isEqualTo("L-ASL");
        assertThat(jdbc.sql("SELECT controlled_allowed FROM counterparty_license WHERE id = :l").param("l", foreign)
                .query(Boolean.class).single()).isFalse();

        // Oʻz zonasi mijozi — odatdagidek
        mvc.perform(json(post("/api/counterparties/" + cIn + "/licenses"), op.cookie(), LICENSE))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.licenses[0].number").value("L-ASL"));
        long mine = jdbc.sql("SELECT id FROM counterparty_license WHERE counterparty_id = :c").param("c", cIn).query(Long.class).single();
        mvc.perform(json(put("/api/counterparties/" + cIn + "/licenses/" + mine), op.cookie(), LICENSE_CHANGED))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licenses[0].number").value("L-YANGI"));
    }

    @Test
    void licenseWriteOnSupplierCardNeedsSupplierEdit() throws Exception {
        long b = branch();
        long supplier = counterparty(false, true);
        Session viewer = loginAs(bareRole("T_WS_SUP_VIEW_LIC", "clients.view", "clients.lic", "suppliers.view"), b);
        mvc.perform(json(post("/api/counterparties/" + supplier + "/licenses"), viewer.cookie(), LICENSE)).andExpect(status().isForbidden());
        assertThat(licenses(supplier)).isZero();
        long existing = license(supplier);
        mvc.perform(json(put("/api/counterparties/" + supplier + "/licenses/" + existing), viewer.cookie(), LICENSE_CHANGED))
                .andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT number FROM counterparty_license WHERE id = :l").param("l", existing).query(String.class).single())
                .isEqualTo("L-ASL");

        Session editor = loginAs(bareRole("T_WS_SUP_EDIT_LIC", "clients.lic", "suppliers.view", "suppliers.create"), b);
        mvc.perform(json(post("/api/counterparties/" + supplier + "/licenses"), editor.cookie(), LICENSE)).andExpect(status().isCreated());
        assertThat(licenses(supplier)).isEqualTo(2);
    }

    @Test
    void termsEmployeeMustBelongToBranch() throws Exception {
        long a = branch();
        long other = branch();
        long cp = counterparty(true, true);
        Session boss = loginAs("DIRECTOR", a);
        long opOther = employee("OPERATOR", other, false);
        long opOwn = employee("OPERATOR", a, false);
        long opAll = employee("OPERATOR", other, true);

        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(), "{\"operatorId\":" + opOther + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.employeeOtherBranch"));
        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(), "{\"supplyEmployeeId\":" + opOther + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.employeeOtherBranch"));
        assertThat(jdbc.sql("SELECT count(*) FROM counterparty_branch_terms WHERE counterparty_id = :c").param("c", cp)
                .query(Integer.class).single()).isZero();

        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(),
                        "{\"operatorId\":" + opOwn + ",\"supplyEmployeeId\":" + opAll + "}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT operator_employee_id FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cp).param("b", a).query(Long.class).single()).isEqualTo(opOwn);
        assertThat(jdbc.sql("SELECT supply_employee_id FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cp).param("b", a).query(Long.class).single()).isEqualTo(opAll);
    }

    @Test
    void unchangedEmployeeIsNotRecheckedOnSave() throws Exception {
        long a = branch();
        long other = branch();
        long cp = counterparty(true, true);
        Session boss = loginAs("DIRECTOR", a);
        long opOther = employee("OPERATOR", other, false);
        long opOther2 = employee("OPERATOR", other, false);
        // Eski maʼlumot: boshqa filial xodimi avvaldan biriktirilgan
        jdbc.sql("""
                INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, operator_employee_id, supply_employee_id)
                VALUES (:c, :b, :o, :o)""")
                .param("c", cp).param("b", a).param("o", opOther).update();

        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(),
                        "{\"operatorId\":" + opOther + ",\"supplyEmployeeId\":" + opOther + ",\"paymentDays\":20}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT payment_days FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cp).param("b", a).query(Integer.class).single()).isEqualTo(20);

        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(),
                        "{\"operatorId\":" + opOther2 + ",\"supplyEmployeeId\":" + opOther + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.employeeOtherBranch"));
        assertThat(jdbc.sql("SELECT operator_employee_id FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cp).param("b", a).query(Long.class).single()).isEqualTo(opOther);
    }

    @Test
    void employeeLookupFiltersByBranch() throws Exception {
        long a = branch();
        long other = branch();
        Session boss = loginAs("DIRECTOR", a);
        long opOther = employee("OPERATOR", other, false);
        long opOwn = employee("OPERATOR", a, false);
        long opAll = employee("OPERATOR", other, true);
        mvc.perform(get("/api/employee-lookup").param("branchId", String.valueOf(a)).cookie(boss.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(hasItem((int) opOwn)))
                .andExpect(jsonPath("$[*].id").value(hasItem((int) opAll)))
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) opOther))));
    }

    /**
     * Bir kompaniyada bir nechta firma (har biri filial): rol doirasi «barcha filiallar» boʻlgan xodim (belgisiz, boshqa filialga
     * bogʻlangan) har filial tanlovida chiqadi va shartlarda saqlanadi; oddiy boshqa filial va bloklangan xodim — yoʻq.
     */
    @Test
    void scopeAllRoleEmployeeInEveryBranch() throws Exception {
        long a = branch();
        long other = branch();
        long cp = counterparty(true, true);
        String allRole = "T_WS_ALL_" + UniqueCodes.letters(4);
        jdbc.sql("""
                INSERT INTO role (code, name, scope, home_kind, copied_from)
                SELECT :c, 'Sinov ' || :c, 'all', home_kind, id FROM role WHERE code = 'OPERATOR'""").param("c", allRole).update();
        long scoped = employee(allRole, other, false);
        long blocked = employee(allRole, other, false);
        jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = 'sinov' WHERE id = :id").param("id", blocked).update();
        long opOther = employee("OPERATOR", other, false);
        String offRole = "T_WS_OFF_" + UniqueCodes.letters(4);
        jdbc.sql("""
                INSERT INTO role (code, name, scope, home_kind, copied_from, active)
                SELECT :c, 'Sinov ' || :c, 'all', home_kind, id, false FROM role WHERE code = 'OPERATOR'""").param("c", offRole).update();
        long inactive = employee(offRole, other, false);
        Session manager = loginAs("BRANCH_MANAGER", a);

        for (var request : java.util.List.of(get("/api/employee-lookup").param("branchId", String.valueOf(a)), get("/api/employee-lookup"))) {
            mvc.perform(request.cookie(manager.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].id").value(hasItem((int) scoped)))
                    .andExpect(jsonPath("$[*].id").value(not(hasItem((int) blocked))))
                    .andExpect(jsonPath("$[*].id").value(not(hasItem((int) inactive))))
                    .andExpect(jsonPath("$[*].id").value(not(hasItem((int) opOther))));
        }
        // boshqa filialga ruxsat yoʻq — boʻsh roʻyxat (devor oʻzgarmagan)
        mvc.perform(get("/api/employee-lookup").param("branchId", String.valueOf(other)).cookie(manager.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        Session boss = loginAs("DIRECTOR", a);
        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(),
                        "{\"operatorId\":" + scoped + ",\"supplyEmployeeId\":" + scoped + "}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT operator_employee_id FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cp).param("b", a).query(Long.class).single()).isEqualTo(scoped);
        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(), "{\"operatorId\":" + blocked + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.refUnknown"));
        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(), "{\"operatorId\":" + opOther + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.employeeOtherBranch"));
        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(), "{\"supplyEmployeeId\":" + inactive + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.employeeOtherBranch"));
    }

    private String tinOf(long counterparty) {
        return jdbc.sql("SELECT tin FROM counterparty WHERE id = :c").param("c", counterparty).query(String.class).single();
    }

    private String nameOf(long counterparty) {
        return jdbc.sql("SELECT name FROM counterparty WHERE id = :c").param("c", counterparty).query(String.class).single();
    }

    private String importBody(long branch, String tin, String zoneName) {
        return "{\"role\":\"CUSTOMER\",\"branchId\":" + branch + ",\"rows\":[{\"row\":1,\"values\":{\"stir\":\"" + tin
                + "\",\"cname\":\"Import nomi\",\"days\":\"25\",\"zone\":\"" + zoneName + "\"}}]}";
    }

    @Test
    void importRespectsZoneScopeOfExistingCard() throws Exception {
        long b = branch();
        long ownZone = newZone(b);
        long otherZone = newZone(b);
        String ownZoneName = jdbc.sql("SELECT name FROM sales_zone WHERE id = :z").param("z", ownZone).query(String.class).single();
        long cOut = counterparty(true, false);
        zone(cOut, b, otherZone);
        long cIn = counterparty(true, false);
        zone(cIn, b, ownZone);
        long boss = employee("DIRECTOR", b, false);
        Session op = loginAs(bareRole("T_WS_ZONE_IMP", "clients.zoneOnly", "clients.view", "clients.create", "clients.terms"), b);
        own(ownZone, op.id(), boss);

        String hidden = importBody(b, tinOf(cOut), ownZoneName);
        for (boolean apply : new boolean[] {false, true}) {
            mvc.perform(json(post("/api/counterparties/import/check").param("apply", String.valueOf(apply)), op.cookie(), hidden))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rows[0].status").value("ERROR"))
                    .andExpect(jsonPath("$.rows[0].existingId").doesNotExist())
                    .andExpect(jsonPath("$.rows[0].messages[0].key").value("cTinHidden"))
                    .andExpect(jsonPath("$.updated").value(0))
                    .andExpect(content().string(not(containsString(nameOf(cOut)))));
        }
        assertThat(jdbc.sql("SELECT sales_zone_id FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cOut).param("b", b).query(Long.class).single()).isEqualTo(otherZone);
        assertThat(jdbc.sql("SELECT payment_days IS NULL FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", cOut).param("b", b).query(Boolean.class).single()).isTrue();

        // Oʻz zonasidagi mavjud karta — avvalgidek (filialda shart bor — «STIR band», nomi bilan)
        mvc.perform(json(post("/api/counterparties/import/check").param("apply", "false"), op.cookie(), importBody(b, tinOf(cIn), ownZoneName)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].messages[0].key").value("cTinTaken"))
                .andExpect(jsonPath("$.rows[0].messages[0].params.n").value(nameOf(cIn)));
    }

    private static String card(String tin, String name) {
        return "{\"tin\":\"" + tin + "\",\"name\":\"" + name + "\",\"customer\":true,\"supplier\":false}";
    }

    @Test
    void tinConflictMessageRespectsZoneScope() throws Exception {
        long b = branch();
        long ownZone = newZone(b);
        long otherZone = newZone(b);
        long cOut = counterparty(true, false);
        zone(cOut, b, otherZone);
        long cIn = counterparty(true, false);
        zone(cIn, b, ownZone);
        long cIn2 = counterparty(true, false);
        zone(cIn2, b, ownZone);
        long boss = employee("DIRECTOR", b, false);
        Session op = loginAs(bareRole("T_WS_ZONE_TIN", "clients.zoneOnly", "clients.view", "clients.create"), b);
        own(ownZone, op.id(), boss);
        String hiddenName = nameOf(cOut);
        String ownTin = tinOf(cIn);
        String ownName = nameOf(cIn);

        // Koʻrinmaydigan karta STIR’i — yangi karta: 409, nom yoʻq
        mvc.perform(json(post("/api/counterparties"), op.cookie(), card(tinOf(cOut), "Yangi karta")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("counterparty.tinTakenHidden"))
                .andExpect(content().string(not(containsString(hiddenName))));
        assertThat(jdbc.sql("SELECT count(*) FROM counterparty WHERE name = 'Yangi karta'").query(Integer.class).single()).isZero();

        // Oʻz kartasini koʻrinmaydigan karta STIR’iga oʻzgartirish: 409, nom yoʻq, karta oʻzgarmaydi
        mvc.perform(json(put("/api/counterparties/" + cIn), op.cookie(), card(tinOf(cOut), ownName)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("counterparty.tinTakenHidden"))
                .andExpect(content().string(not(containsString(hiddenName))));
        assertThat(tinOf(cIn)).isEqualTo(ownTin);

        // Koʻrinadigan karta STIR’i — avvalgidek, nomi bilan
        mvc.perform(json(post("/api/counterparties"), op.cookie(), card(tinOf(cIn2), "Yangi karta")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("counterparty.tinTaken"))
                .andExpect(content().string(containsString(nameOf(cIn2))));
        mvc.perform(json(put("/api/counterparties/" + cIn), op.cookie(), card(tinOf(cIn2), ownName)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("counterparty.tinTaken"))
                .andExpect(content().string(containsString(nameOf(cIn2))));
        assertThat(tinOf(cIn)).isEqualTo(ownTin);
    }
}
