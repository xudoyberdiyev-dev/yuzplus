package uz.yuzplus.identity.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.List;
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
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.UniqueCodes;

/** Prototip Settings: chegaralar (Direktor), xavfsizlik (Direktor + Admin), QQS tarixi, chop etish, audit. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class SettingsIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    SystemSettings settings;

    private Cookie loginAs(String role) throws Exception {
        return loginAs(role, null);
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "st" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password, branch_id)
                SELECT :login, 'Sinov ' || :role, id, :hash, false, :branch FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .param("branch", branchId)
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

    private String json(String s) {
        return s;
    }

    @Test
    void thresholdsAndSecurityWithAuditAndScope() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        Cookie admin = loginAs("ADMIN");
        Cookie picker = loginAs("PICKER");
        BigDecimal expiry = settings.value(SettingKey.expiryWarnDays);
        BigDecimal pw = settings.value(SettingKey.pwMin);

        mvc.perform(get("/api/settings").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.canSecurity").value(true))
                .andExpect(jsonPath("$.values.length()").value(SettingKey.values().length))
                .andExpect(jsonPath("$.values[?(@.key == 'cashBranchApprove')].value").value("2000000.00"))
                .andExpect(jsonPath("$.vatRate").value("12"))
                .andExpect(jsonPath("$.docs.length()").isNumber());
        mvc.perform(get("/api/settings").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canEdit").value(false))
                .andExpect(jsonPath("$.canSecurity").value(true));
        mvc.perform(get("/api/settings").cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/settings/thresholds").cookie(picker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiryWarnDays").value(expiry.intValue()))
                // HQ3: kirimda qisqa muddat ogohlantirishi — standart 90 kun
                .andExpect(jsonPath("$.receiptMinShelfDays").value(settings.intValue(SettingKey.receiptMinShelfDays)))
                .andExpect(jsonPath("$.priceWarnPct").value("20"))
                .andExpect(jsonPath("$.vatRate").value(settings.vatRate(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tashkent"))).stripTrailingZeros().toPlainString()));

        try {
            // Oraliqdan tashqari — 400; admin Direktor bo'limini o'zgartira olmaydi — 403
            mvc.perform(put("/api/settings").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content(json("{\"values\":{\"expiryWarnDays\":\"0\"}}"))).andExpect(status().isBadRequest());
            mvc.perform(put("/api/settings").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content(json("{\"values\":{\"cashBranchApprove\":\"0\"}}"))).andExpect(status().isBadRequest());
            mvc.perform(put("/api/settings").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content(json("{\"values\":{\"expiryWarnDays\":\"60\"}}"))).andExpect(status().isForbidden());
            // Q12-5: yangi sozlamalar — standart qiymatlar va chegaralar (davr faqat 1/3/6 oy, vaqt 00:00–23:59, BOOL 0/1)
            mvc.perform(get("/api/settings").cookie(director))
                    .andExpect(jsonPath("$.values[?(@.key == 'avgSalesPeriod')].value").value(hasItem("3")))
                    .andExpect(jsonPath("$.values[?(@.key == 'workStart')].value").value(hasItem("480")))
                    .andExpect(jsonPath("$.values[?(@.key == 'workStart')].section").value(hasItem("STAFF")))
                    .andExpect(jsonPath("$.values[?(@.key == 'telegramReportTime')].section").value(hasItem("TG")))
                    .andExpect(jsonPath("$.values[?(@.key == 'markerStrictQueue')].value").value(hasItem("1")))
                    .andExpect(jsonPath("$.values[?(@.key == 'cashCloseTolerance')].value").value(hasItem("0.00")))
                    .andExpect(jsonPath("$.telegramBot").isBoolean());
            for (String bad : List.of("{\"avgSalesPeriod\":\"2\"}", "{\"workStart\":\"1440\"}", "{\"markerStrictQueue\":\"2\"}",
                    "{\"lateGraceMin\":\"121\"}")) {
                mvc.perform(put("/api/settings").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content(json("{\"values\":" + bad + "}"))).andExpect(status().isBadRequest());
            }

            mvc.perform(put("/api/settings").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content(json("{\"values\":{\"expiryWarnDays\":\"60\"}}")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.values[?(@.key == 'expiryWarnDays')].value").value("60"))
                    .andExpect(jsonPath("$.values[?(@.key == 'expiryWarnDays')].updatedBy").value("Sinov DIRECTOR"));
            assertThat(settings.intValue(SettingKey.expiryWarnDays)).isEqualTo(60);
            assertThat(jdbc.sql("""
                    SELECT new_value->>'value' FROM audit_log WHERE action = 'settings.update' AND entity_id = 'expiryWarnDays'
                    ORDER BY id DESC LIMIT 1""").query(String.class).single()).isEqualTo("60");

            mvc.perform(put("/api/settings").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                            .content(json("{\"values\":{\"pwMin\":\"10\"}}")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.values[?(@.key == 'pwMin')].value").value("10"));
            // Parol siyosati darhol amal qiladi: 9 belgi — rad, 10 belgi — qabul
            long target = jdbc.sql("""
                    INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                    SELECT :l, 'Parol Sinov', id, 'x', false FROM role WHERE code = 'OPERATOR' RETURNING id""")
                    .param("l", "pw" + UniqueCodes.hex(8)).query(Long.class).single();
            mvc.perform(post("/api/employees/" + target + "/reset-password").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"temporaryPassword\":\"Qisqa-123\"}")).andExpect(status().isBadRequest());
            mvc.perform(post("/api/employees/" + target + "/reset-password").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"temporaryPassword\":\"Uzunroq-12\"}")).andExpect(status().isOk());
        } finally {
            jdbc.sql("UPDATE app_setting SET value = :v WHERE key = 'expiryWarnDays'").param("v", expiry).update();
            jdbc.sql("UPDATE app_setting SET value = :v WHERE key = 'pwMin'").param("v", pw).update();
        }
    }

    @Test
    void sessionTimeoutFromSettings() throws Exception {
        String login = "ss" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sessiya Sinov', id, :hash, false FROM role WHERE code = 'OPERATOR'""")
                .param("login", login).param("hash", encoder.encode(PASSWORD)).update();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(r.getResponse().getHeaders("Set-Cookie")).anyMatch(h -> h.startsWith("YUZPLUS_SESSION="));
        // Spring Session JDBC: oxirgi yaratilgan sessiya — shu kirish
        assertThat(jdbc.sql("SELECT max_inactive_interval FROM platform.spring_session ORDER BY creation_time DESC LIMIT 1").query(Integer.class).single())
                .isEqualTo(settings.intValue(SettingKey.sessionMin) * 60);
    }

    @Test
    void vatHistoryFutureOnly() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        Cookie admin = loginAs("ADMIN");
        try {
            mvc.perform(post("/api/settings/vat").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"rate\":\"15\",\"validFrom\":\"2020-06-01\"}")).andExpect(status().isBadRequest());
            mvc.perform(post("/api/settings/vat").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"rate\":\"15\",\"validFrom\":\"2098-01-01\"}")).andExpect(status().isForbidden());
            mvc.perform(post("/api/settings/vat").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"rate\":\"15\",\"validFrom\":\"2098-01-01\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.vatRate").value("12"))
                    .andExpect(jsonPath("$.vatHistory[0].rate").value("15"))
                    .andExpect(jsonPath("$.vatHistory[0].status").value("FUTURE"))
                    .andExpect(jsonPath("$.vatHistory[?(@.rate == '12')].status").value("ACTIVE"));
            mvc.perform(post("/api/settings/vat").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"rate\":\"16\",\"validFrom\":\"2098-01-01\"}")).andExpect(status().isConflict());
        } finally {
            jdbc.sql("DELETE FROM vat_rate WHERE valid_from = DATE '2098-01-01'").update();
        }
    }

    @Test
    void printSettingsAndSigners() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        long branch = jdbc.sql("SELECT id FROM branch WHERE active ORDER BY id LIMIT 1").query(Long.class).single();
        long picker = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Yigʻuvchi', id, 'x', false FROM role WHERE code = 'PICKER' RETURNING id""")
                .param("l", "sp" + UniqueCodes.hex(8)).query(Long.class).single();
        long acc = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Bosh hisobchi Sinov', id, 'x', false FROM role WHERE code = 'ACCOUNTANT' RETURNING id""")
                .param("l", "sa" + UniqueCodes.hex(8)).query(Long.class).single();

        mvc.perform(put("/api/settings/print").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"invoiceVariant\":\"NOPRICE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.print.invoiceVariant").value("NOPRICE"))
                .andExpect(jsonPath("$.print.reprintMark").value(true));
        // BG1 F1 (egasi qarori): rolidan qatʼi nazar istalgan faol xodim; bloklangan — rad
        jdbc.sql("UPDATE employee SET status = 'BLOCKED' WHERE id = :id").param("id", picker).update();
        mvc.perform(put("/api/settings/print/signers/" + branch).with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                .content("{\"headId\":null,\"accountantId\":" + picker + "}")).andExpect(status().isBadRequest());
        jdbc.sql("UPDATE employee SET status = 'ACTIVE' WHERE id = :id").param("id", picker).update();
        mvc.perform(put("/api/settings/print/signers/" + branch).with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"headId\":" + picker + ",\"accountantId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.print.signers[?(@.branchId == " + branch + ")].headId").value((int) picker));
        assertThat(jdbc.sql("SELECT director_employee_id FROM branch WHERE id = :b").param("b", branch).query(Long.class).single())
                .isEqualTo(picker);
        mvc.perform(put("/api/settings/print/signers/" + branch).with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"headId\":null,\"accountantId\":" + acc + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.print.signers[?(@.branchId == " + branch + ")].accountantId").value((int) acc));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action IN ('settings.print', 'settings.signers')").query(Long.class).single())
                .isGreaterThanOrEqualTo(2);
        jdbc.sql("UPDATE print_setting SET invoice_variant = 'PRICE'").update();
        jdbc.sql("UPDATE branch SET director_employee_id = NULL, accountant_employee_id = NULL WHERE id = :b").param("b", branch).update();
    }
    /** XV-8: settings.edit berilgan, bitta filial bilan cheklangan rol boshqa filial imzochilarini koʻrmaydi va oʻzgartira olmaydi. */
    @Test
    void signersAreBranchScoped() throws Exception {
        long own = jdbc.sql("SELECT id FROM branch WHERE active ORDER BY id LIMIT 1").query(Long.class).single();
        String code = "X" + UniqueCodes.letters(3); // filial kodi ^[A-Z]{2,4}$, JVM ichida takrorlanmaydi
        long other = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT company_id, :c, 'Filial ' || :c, 'MChJ', :t FROM branch WHERE id = :own RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .param("own", own)
                .query(Long.class)
                .single();
        String role = uz.yuzplus.TestRoles.copy(jdbc, "T_BM_SETTINGS", "BRANCH_MANAGER", "settings.edit");
        jdbc.sql("UPDATE role SET scope = 'own' WHERE code = :c").param("c", role).update();
        Cookie limited = loginAs(role, own);
        mvc.perform(put("/api/settings/print/signers/" + other).with(csrf()).cookie(limited).contentType(MediaType.APPLICATION_JSON)
                .content("{\"headId\":null,\"accountantId\":null}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/settings/print/signers/" + own).with(csrf()).cookie(limited).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"headId\":null,\"accountantId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.print.signers[*].branchId", hasItem((int) own)))
                .andExpect(jsonPath("$.print.signers[*].branchId", not(hasItem((int) other))));
    }

    /** Filial kartasi bilan bir xil qoida: «barcha filiallar» (belgi yoki rol doirasi) xodimi boshqa filialda ham imzolovchi; saqlangani rad etilmaydi. */
    @Test
    void allBranchEmployeesCanSignInAnyBranch() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        long home = jdbc.sql("SELECT id FROM branch WHERE active ORDER BY id LIMIT 1").query(Long.class).single();
        long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT company_id, :c, 'Filial ' || :c, 'MChJ', :t FROM branch WHERE id = :home RETURNING id""")
                .param("c", "Y" + UniqueCodes.letters(3))
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .param("home", home)
                .query(Long.class)
                .single();
        long byRole = signer("DIRECTOR", home, false);
        long byFlag = signer("ACCOUNTANT", home, true);
        long foreign = signer("ACCOUNTANT", home, false);
        String offRole = "T_SG_OFF_" + UniqueCodes.letters(4);
        jdbc.sql("""
                INSERT INTO role (code, name, scope, home_kind, copied_from, active)
                SELECT :c, 'Sinov ' || :c, 'all', home_kind, id, false FROM role WHERE code = 'OPERATOR'""").param("c", offRole).update();
        long inactive = signer(offRole, home, false);
        String row = "$.print.signers[?(@.branchId == " + branch + ")]";

        mvc.perform(get("/api/settings").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".headOptions[*].id", hasItem((int) byRole)))
                .andExpect(jsonPath(row + ".accountantOptions[*].id", hasItem((int) byFlag)))
                .andExpect(jsonPath(row + ".headOptions[*].id", not(hasItem((int) foreign))))
                .andExpect(jsonPath(row + ".headOptions[*].id", not(hasItem((int) inactive))));
        putSigners(director, branch, byRole, byFlag)
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".headId").value((int) byRole))
                .andExpect(jsonPath(row + ".accountantId").value((int) byFlag));
        putSigners(director, branch, byRole, foreign)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("settings.signerInvalid"));
        putSigners(director, branch, byRole, inactive)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("settings.signerInvalid"));
        // saqlangan rahbar keyin bloklandi: uni oʻzgartirmay bosh hisobchini almashtirish mumkin, yangidan tanlash — yoʻq
        jdbc.sql("UPDATE employee SET status = 'BLOCKED' WHERE id = :id").param("id", byRole).update();
        putSigners(director, branch, byRole, null).andExpect(status().isOk());
        putSigners(director, branch, null, byRole).andExpect(status().isBadRequest());
    }

    private long signer(String role, long branch, boolean allBranches) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password, branch_id, all_branches)
                SELECT :l, 'Imzo ' || :r, id, 'x', false, :b, :all FROM role WHERE code = :r RETURNING id""")
                .param("l", "sg" + UniqueCodes.hex(8)).param("r", role).param("b", branch).param("all", allBranches)
                .query(Long.class).single();
    }

    private org.springframework.test.web.servlet.ResultActions putSigners(Cookie as, long branch, Long head, Long accountant) throws Exception {
        return mvc.perform(put("/api/settings/print/signers/" + branch).with(csrf()).cookie(as).contentType(MediaType.APPLICATION_JSON)
                .content("{\"headId\":" + head + ",\"accountantId\":" + accountant + "}"));
    }

    /** Q12-5 «Hozirgi taʼsir»: oxirgi 30 kun hisoblagichlari (kassa chiqimi tasdigʻi, kun yopish farqi, PIN bloklanishi). */
    @Test
    void effectsCountLast30Days() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        Cookie picker = loginAs("PICKER");
        mvc.perform(get("/api/settings/effects").cookie(picker)).andExpect(status().isForbidden());
        String body = mvc.perform(get("/api/settings/effects").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].key", hasItem("cashBranchApprove")))
                .andExpect(jsonPath("$[*].key", hasItem("cashCloseTolerance")))
                .andExpect(jsonPath("$[*].key", hasItem("pinTries")))
                .andReturn().getResponse().getContentAsString();
        long before = pinCount(body);
        long emp = jdbc.sql("SELECT id FROM employee ORDER BY id DESC LIMIT 1").query(Long.class).single();
        jdbc.sql("INSERT INTO audit_log (action, entity_type, entity_id) VALUES ('pin.locked', 'employee', :e)")
                .param("e", String.valueOf(emp)).update();
        jdbc.sql("INSERT INTO audit_log (action, entity_type, entity_id, occurred_at) VALUES ('pin.locked', 'employee', :e, now() - interval '40 days')")
                .param("e", String.valueOf(emp)).update();
        String after = mvc.perform(get("/api/settings/effects").cookie(director)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(pinCount(after)).isEqualTo(before + 1);
    }

    private static long pinCount(String json) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{\"key\":\"pinTries\",\"count\":(\\d+)\\}").matcher(json);
        if (!m.find()) {
            throw new AssertionError("pinTries yoʻq: " + json);
        }
        return Long.parseLong(m.group(1));
    }
}
