package uz.yuzplus.catalog.counterparty;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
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
                .andExpect(jsonPath("$.code").value("counterparty.refUnknown"));
        mvc.perform(json(put("/api/counterparties/" + cp + "/terms/" + a), boss.cookie(), "{\"supplyEmployeeId\":" + opOther + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("counterparty.refUnknown"));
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
}
