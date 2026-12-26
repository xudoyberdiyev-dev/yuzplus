package uz.yuzplus.finance.debt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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

/** Akt sverka hujjati: tuzish, holatlar, filial doirasi va ruxsatlar. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ReconActIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Qarz sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private record Session(Cookie cookie, long id) {}

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "dq" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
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

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private long party(boolean supplier) {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, :c, :s) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Kontragent " + UUID.randomUUID().toString().substring(0, 6))
                .param("c", !supplier)
                .param("s", supplier)
                .query(Long.class)
                .single();
    }

    private void entry(long branch, long party, String side, String type, long docId, String amount, LocalDate due, String appliesType, Long appliesId) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number, applies_doc_type, applies_doc_id)
                VALUES (:b, :c, :s, CAST(:a AS NUMERIC), :d, :t, :i, :n, :at, :ai)""")
                .param("b", branch)
                .param("c", party)
                .param("s", side)
                .param("a", amount)
                .param("d", due == null ? null : java.sql.Date.valueOf(due))
                .param("t", type)
                .param("i", docId)
                .param("n", type + "-TST-" + docId)
                .param("at", appliesType)
                .param("ai", appliesId)
                .update();
    }

    @Test
    void createSendDiffSignAndScope() throws Exception {
        long b = branch();
        long other = branch();
        long c = party(false);
        LocalDate t = today();
        entry(b, c, "CUSTOMER", "SV", 9_500_001L, "1000.00", t.plusDays(5), null, null);
        entry(b, c, "CUSTOMER", "MT", 9_500_002L, "-400.00", null, null, null);

        Cookie acc = loginAs("ACCOUNTANT", b).cookie();
        Cookie cashier = loginAs("CASHIER", b).cookie();
        Cookie stranger = loginAs("ACCOUNTANT", other).cookie();
        String body = "{\"side\":\"CUSTOMER\",\"counterpartyId\":" + c + ",\"branchId\":" + b + ",\"from\":\"" + t.withDayOfMonth(1)
                + "\",\"to\":\"" + t + "\"}";
        mvc.perform(post("/api/reconciliations").with(csrf()).cookie(cashier).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/reconciliations").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.head.number").value(org.hamcrest.Matchers.startsWith("AS-")))
                .andExpect(jsonPath("$.head.status").value("MADE"))
                .andExpect(jsonPath("$.head.closing").value("600.00"))
                .andExpect(jsonPath("$.act.lines.length()").value(2));
        long id = jdbc.sql("SELECT id FROM reconciliation_act WHERE counterparty_id = :c").param("c", c).query(Long.class).single();

        mvc.perform(get("/api/reconciliations").param("branchId", "" + b).cookie(acc))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].counterpartyId").value(c));
        mvc.perform(get("/api/reconciliations/" + id).cookie(stranger)).andExpect(status().isNotFound());
        mvc.perform(get("/api/reconciliations").param("branchId", "" + b).cookie(stranger)).andExpect(status().isNotFound());

        // MADE → SIGNED mumkin emas; avval yuboriladi
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"SIGNED\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"SENT\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.head.status").value("SENT"));
        // Farq — qoldiq va izoh majburiy
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"500.00\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"1E-99999999\",\"note\":\"x\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("recon.theirRequired"));
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"500.00\",\"note\":\"Qaytarish hisobga olinmagan\",\"evidence\":\"VZ-12 xati\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.head.status").value("DIFF"))
                .andExpect(jsonPath("$.head.theirBalance").value("500.00"))
                .andExpect(jsonPath("$.head.diffNote").value("Qaytarish hisobga olinmagan"));
        // V2-M4-6: eʼtiroz → ochiq ish (bizda 600, mijozda 500, farq 100); qayta DIFF — ikkinchi ish ochilmaydi
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"500.00\",\"note\":\"Qaytarish hisobga olinmagan\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).cookie(acc))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].actId").value(id))
                .andExpect(jsonPath("$[0].status").value("OPEN"))
                .andExpect(jsonPath("$[0].ourBalance").value("600.00"))
                .andExpect(jsonPath("$[0].theirBalance").value("500.00"))
                .andExpect(jsonPath("$[0].difference").value("100.00"))
                .andExpect(jsonPath("$[0].claim").value("Qaytarish hisobga olinmagan"))
                .andExpect(jsonPath("$[0].evidence").value("VZ-12 xati"))
                .andExpect(jsonPath("$[0].days").value(0));
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).cookie(stranger)).andExpect(status().isNotFound());
        long caseId = jdbc.sql("SELECT id FROM recon_case WHERE act_id = :a").param("a", id).query(Long.class).single();
        mvc.perform(post("/api/recon-cases/" + caseId + "/resolve").with(csrf()).cookie(cashier).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/recon-cases/" + caseId + "/resolve").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\" \"}")).andExpect(status().isBadRequest());
        // Yozuvni bazada ham oʻzgartirib/oʻchirib boʻlmaydi (yopilmagan ishda boshqa ustun)
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE recon_case SET claim = 'boshqa' WHERE id = :i")
                .param("i", caseId).update()).isInstanceOf(Exception.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM recon_case WHERE id = :i")
                .param("i", caseId).update()).isInstanceOf(Exception.class);
        mvc.perform(post("/api/recon-cases/" + caseId + "/resolve").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\"Vozvrat VZ-12 kiritildi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolvedHow").value("MANUAL"))
                .andExpect(jsonPath("$.resolution").value("Vozvrat VZ-12 kiritildi"));
        // Mijoz yana eʼtiroz bildirdi — yangi ish
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"550.00\",\"note\":\"Qaytarish hisobga olinmagan\"}"))
                .andExpect(status().isOk());
        long caseId2 = jdbc.sql("SELECT id FROM recon_case WHERE act_id = :a AND status = 'OPEN'").param("a", id).query(Long.class).single();
        // O17: egasi shablonida PDF — raqam, hujjat matnlari, «выявлены расхождения», summa so'z bilan
        byte[] pdf = mvc.perform(get("/api/reconciliations/" + id + "/pdf").cookie(acc)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var doc = org.apache.pdfbox.Loader.loadPDF(pdf)) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(doc).replaceAll("\\s+", " "))
                    .contains("Акт сверки взаимных расчетов № AS-", "Продажа №SV-TST-9500001", "Платежное поручение №MT-TST-9500002",
                            "выявлены расхождения: Qaytarish hisobga olinmagan", "Шестьсот сум 00 тийин");
        }
        mvc.perform(get("/api/reconciliations/" + id + "/pdf").cookie(stranger)).andExpect(status().isNotFound());
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"SIGNED\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.head.status").value("SIGNED"));
        // Akt imzolandi → ish avtomatik yopildi; qayta yopib boʻlmaydi
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).param("status", "RESOLVED").cookie(acc))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.id == " + caseId2 + ")].resolvedHow").value(org.hamcrest.Matchers.hasItem("SIGNED")))
                .andExpect(jsonPath("$[?(@.id == " + caseId + ")].resolvedHow").value(org.hamcrest.Matchers.hasItem("MANUAL")));
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).param("status", "OPEN").cookie(acc))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(post("/api/recon-cases/" + caseId2 + "/resolve").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\"Kech\"}")).andExpect(status().isConflict());
        // Imzolangan akt oʻzgarmaydi
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"1.00\",\"note\":\"x\"}")).andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT status FROM reconciliation_act WHERE id = :i").param("i", id).query(String.class).single()).isEqualTo("SIGNED");
    }

    /** V2-M4-6: oylik akt toʻplami — qoldigʻi yoki oy ichida harakati bor mijozlarga; qayta bosish takror tuzmaydi. */
    @Test
    void monthlyBatchCreatesActsOnce() throws Exception {
        long b = branch();
        long withDebt = party(false);
        long settled = party(false);
        long supplier = party(true);
        long quiet = party(false);
        LocalDate t = today();
        entry(b, withDebt, "CUSTOMER", "SV", 9_600_001L, "1000.00", t.plusDays(5), null, null);
        entry(b, settled, "CUSTOMER", "SV", 9_600_002L, "500.00", t, null, null);
        entry(b, settled, "CUSTOMER", "MT", 9_600_003L, "-500.00", null, "SV", 9_600_002L);
        entry(b, supplier, "SUPPLIER", "KR", 9_600_004L, "-700.00", null, null, null);
        Cookie acc = loginAs("ACCOUNTANT", b).cookie();
        Cookie cashier = loginAs("CASHIER", b).cookie();
        String month = t.toString().substring(0, 7);
        String body = "{\"branchId\":" + b + ",\"month\":\"" + month + "\"}";
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(cashier).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"branchId\":" + b + ",\"month\":\"2026-13\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON)
                .content("{\"branchId\":" + b + ",\"month\":\"" + t.plusMonths(1).toString().substring(0, 7) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(2))
                .andExpect(jsonPath("$.skipped").value(0))
                .andExpect(jsonPath("$.numbers[0]").value(org.hamcrest.Matchers.startsWith("AS-")));
        assertThat(jdbc.sql("SELECT closing FROM reconciliation_act WHERE counterparty_id = :c").param("c", withDebt).query(String.class).single())
                .isEqualTo("1000.00");
        assertThat(jdbc.sql("SELECT period_from FROM reconciliation_act WHERE counterparty_id = :c").param("c", settled)
                .query(LocalDate.class).single()).isEqualTo(t.withDayOfMonth(1));
        assertThat(jdbc.sql("SELECT count(*) FROM reconciliation_act WHERE counterparty_id IN (:s, :q)").param("s", supplier).param("q", quiet)
                .query(Long.class).single()).isZero();
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(acc).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(0))
                .andExpect(jsonPath("$.skipped").value(2));
    }

    /** O17: yetkazib beruvchi bilan (biz xaridor) — bizda kirim Кредит, to'lov Дебет; kontragent ustunlari — ko'zgu. */
    @Test
    void supplierActMirrorsColumns() throws Exception {
        long b = branch();
        long sup = party(true);
        LocalDate t = today();
        entry(b, sup, "SUPPLIER", "KR", 9_600_001L, "1000.00", t.plusDays(5), null, null);
        entry(b, sup, "SUPPLIER", "YT", 9_600_002L, "-400.00", null, null, null);
        Cookie acc = loginAs("ACCOUNTANT", b).cookie();
        byte[] x = mvc.perform(get("/api/debts/suppliers/" + sup + "/act/xlsx").param("branchId", "" + b).cookie(acc))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(x))) {
            var sh = wb.getSheetAt(0);
            org.apache.poi.ss.usermodel.Row kr = null;
            org.apache.poi.ss.usermodel.Row yt = null;
            org.apache.poi.ss.usermodel.Row closing = null;
            boolean letter = false;
            for (var row : sh) {
                var c1 = row.getCell(1);
                String v = c1 == null ? "" : c1.toString();
                kr = v.startsWith("Поступление №KR-TST-9600001") ? row : kr;
                yt = v.startsWith("Платежное поручение №YT-TST-9600002") ? row : yt;
                closing = v.equals("Сальдо конечное") ? row : closing;
                letter |= row.getCell(0) != null && row.getCell(0).toString().contains("Письмо о признании");
            }
            assertThat(kr).isNotNull();
            assertThat(kr.getCell(4).getStringCellValue()).isEqualTo("-");
            assertThat(kr.getCell(5).getStringCellValue()).isEqualTo("1\u00A0000,00");
            assertThat(kr.getCell(7).getStringCellValue()).isEqualTo("1\u00A0000,00");
            assertThat(kr.getCell(8).getStringCellValue()).isEqualTo("-");
            assertThat(yt.getCell(4).getStringCellValue()).isEqualTo("400,00");
            assertThat(closing.getCell(5).getStringCellValue()).isEqualTo("600,00");
            assertThat(closing.getCell(7).getStringCellValue()).isEqualTo("600,00");
            // Biz qarzdormiz — qarzni tan olish xati (mijozga) chiqmaydi
            assertThat(letter).isFalse();
        }
    }

    private long zone(long b, String name) {
        return jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", name + " " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
    }

    private void inZone(long c, long b, long z) {
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", c).param("b", b).param("z", z).update();
    }

    private void assignZone(long z, long employee, long by) {
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", z).param("e", employee).param("by", by)
                .update();
    }

    private long act(Cookie who, long c, long b) throws Exception {
        LocalDate t = today();
        MvcResult r = mvc.perform(post("/api/reconciliations").with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"side\":\"CUSTOMER\",\"counterpartyId\":" + c + ",\"branchId\":" + b + ",\"from\":\"" + t.withDayOfMonth(1)
                                + "\",\"to\":\"" + t + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return ((Number) com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.head.id")).longValue();
    }

    private void diff(Cookie who, long id) throws Exception {
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"SENT\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/reconciliations/" + id + "/status").with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"DIFF\",\"theirBalance\":\"1.00\",\"note\":\"Farq\"}")).andExpect(status().isOk());
    }

    /**
     * OK2: {@code clients.zoneOnly} operator — akt sverka (roʻyxat, ochish, PDF/Excel, tuzish, holat, oylik toʻplam) va eʼtirozlar faqat
     * oʻz zonasidagi mijozlar boʻyicha; YB akti — oʻzgarishsiz; zonasi yoʻq operator — hech narsa; Direktor — hammasi.
     */
    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZoneActsAndCases() throws Exception {
        long b = branch();
        long own = zone(b, "Oʻz zona");
        long foreign = zone(b, "Begona zona");
        long cIn = party(false);
        long cOut = party(false);
        long cNone = party(false);
        long sup = party(true);
        inZone(cIn, b, own);
        inZone(cOut, b, foreign);
        LocalDate t = today();
        long doc = 9_700_000L + ThreadLocalRandom.current().nextLong(9_000L) * 10;
        entry(b, cIn, "CUSTOMER", "SV", doc + 1, "1000.00", t, null, null);
        entry(b, cOut, "CUSTOMER", "SV", doc + 2, "2000.00", t, null, null);
        entry(b, cNone, "CUSTOMER", "SV", doc + 3, "3000.00", t, null, null);
        entry(b, sup, "SUPPLIER", "KR", doc + 4, "-700.00", null, null, null);

        Session director = loginAs("DIRECTOR", b);
        Cookie dir = director.cookie();
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_RECON", "OPERATOR", "clients.zoneOnly", "recon.view", "recon.create");
        Session op = loginAs(zoneRole, b);
        Cookie noZone = loginAs(zoneRole, b).cookie();
        assignZone(own, op.id(), director.id());
        Cookie s = op.cookie();

        // Tuzish: oʻz zonasi — mumkin; begona / zonasiz mijozga — 404 (akt tuzilmaydi); YB akti — mumkin
        long aIn = act(s, cIn, b);
        for (long c : new long[] {cOut, cNone}) {
            mvc.perform(post("/api/reconciliations").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"side\":\"CUSTOMER\",\"counterpartyId\":" + c + ",\"branchId\":" + b + ",\"from\":\"" + t.withDayOfMonth(1)
                            + "\",\"to\":\"" + t + "\"}")).andExpect(status().isNotFound());
        }
        assertThat(jdbc.sql("SELECT count(*) FROM reconciliation_act WHERE counterparty_id IN (:a, :b)").param("a", cOut).param("b", cNone)
                .query(Long.class).single()).isZero();
        mvc.perform(post("/api/reconciliations").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"side\":\"SUPPLIER\",\"counterpartyId\":" + sup + ",\"branchId\":" + b + ",\"from\":\"" + t.withDayOfMonth(1)
                        + "\",\"to\":\"" + t + "\"}")).andExpect(status().isCreated());
        long aOut = act(dir, cOut, b);
        diff(s, aIn);
        diff(dir, aOut);

        // Roʻyxat: oʻz zonasi mijozi + YB akti; begona — yoʻq
        mvc.perform(get("/api/reconciliations").param("branchId", "" + b).cookie(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[?(@.counterpartyId == " + cOut + ")]").isEmpty())
                .andExpect(jsonPath("$.rows[?(@.counterpartyId == " + cIn + ")]").isNotEmpty());
        // Ochish / PDF / Excel / holat: begona akti — 404
        mvc.perform(get("/api/reconciliations/" + aIn).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/reconciliations/" + aIn + "/pdf").cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/reconciliations/" + aOut).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/reconciliations/" + aOut + "/pdf").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/reconciliations/" + aOut + "/xlsx").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(post("/api/reconciliations/" + aOut + "/status").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"SIGNED\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT status FROM reconciliation_act WHERE id = :i").param("i", aOut).query(String.class).single()).isEqualTo("DIFF");

        // Eʼtirozlar: faqat oʻz zonasi; begonasini yopib boʻlmaydi
        long kIn = jdbc.sql("SELECT id FROM recon_case WHERE act_id = :a").param("a", aIn).query(Long.class).single();
        long kOut = jdbc.sql("SELECT id FROM recon_case WHERE act_id = :a").param("a", aOut).query(Long.class).single();
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).cookie(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(kIn));
        mvc.perform(post("/api/recon-cases/" + kOut + "/resolve").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\"Hal qilindi\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT status FROM recon_case WHERE id = :i").param("i", kOut).query(String.class).single()).isEqualTo("OPEN");
        mvc.perform(post("/api/recon-cases/" + kIn + "/resolve").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"resolution\":\"Hal qilindi\"}")).andExpect(status().isOk());

        // Zonasi yoʻq operator: mijoz aktlari ham, eʼtirozlar ham yoʻq; faqat YB akti
        mvc.perform(get("/api/reconciliations").param("branchId", "" + b).cookie(noZone))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].side").value("SUPPLIER"));
        mvc.perform(get("/api/reconciliations/" + aIn).cookie(noZone)).andExpect(status().isNotFound());
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).cookie(noZone)).andExpect(jsonPath("$.length()").value(0));

        // Direktor — hammasi
        mvc.perform(get("/api/reconciliations").param("branchId", "" + b).cookie(dir)).andExpect(jsonPath("$.rows.length()").value(3));
        mvc.perform(get("/api/reconciliations/" + aIn).cookie(dir)).andExpect(status().isOk());
        mvc.perform(get("/api/recon-cases").param("branchId", "" + b).cookie(dir)).andExpect(jsonPath("$.length()").value(2));
    }

    /** OK2: oylik toʻplam — zona cheklovli operatorda faqat oʻz zonasidagi mijozlarga akt tuziladi; Direktor — qolganlariga. */
    @Test
    void monthlyBatchRespectsOperatorZone() throws Exception {
        long b = branch();
        long own = zone(b, "Oʻz zona");
        long foreign = zone(b, "Begona zona");
        long cIn = party(false);
        long cOut = party(false);
        long cNone = party(false);
        inZone(cIn, b, own);
        inZone(cOut, b, foreign);
        LocalDate t = today();
        long doc = 9_800_000L + ThreadLocalRandom.current().nextLong(9_000L) * 10;
        entry(b, cIn, "CUSTOMER", "SV", doc + 1, "1000.00", t, null, null);
        entry(b, cOut, "CUSTOMER", "SV", doc + 2, "2000.00", t, null, null);
        entry(b, cNone, "CUSTOMER", "SV", doc + 3, "3000.00", t, null, null);
        Session director = loginAs("DIRECTOR", b);
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_RECON", "OPERATOR", "clients.zoneOnly", "recon.view", "recon.create");
        Session op = loginAs(zoneRole, b);
        Cookie noZone = loginAs(zoneRole, b).cookie();
        assignZone(own, op.id(), director.id());
        String body = "{\"branchId\":" + b + ",\"month\":\"" + t.toString().substring(0, 7) + "\"}";

        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(noZone).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(0))
                .andExpect(jsonPath("$.skipped").value(0));
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(op.cookie()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(1))
                .andExpect(jsonPath("$.skipped").value(0));
        assertThat(jdbc.sql("SELECT count(*) FROM reconciliation_act WHERE counterparty_id = :c").param("c", cIn).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM reconciliation_act WHERE counterparty_id IN (:a, :b)").param("a", cOut).param("b", cNone)
                .query(Long.class).single()).isZero();
        mvc.perform(post("/api/reconciliations/batch").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(2))
                .andExpect(jsonPath("$.skipped").value(1));
    }
}
