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
import java.util.List;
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

/** Mijozlar / YB qarzi: muddat guruhlari, avans FIFO, filial doirasi va ruxsatlar. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class DebtIT {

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
    void customerAgingWithAdvanceAndBranchScope() throws Exception {
        long b = branch();
        long other = branch();
        long c1 = party(false);
        long c2 = party(false);
        LocalDate t = today();
        // c1: 95 kun o'tgan 1 000, 10 kun o'tgan 2 000 (500 to'langan), muddati kelmagan 700; 300 avans
        entry(b, c1, "CUSTOMER", "SV", 9_400_001L, "1000.00", t.minusDays(95), null, null);
        entry(b, c1, "CUSTOMER", "SV", 9_400_002L, "2000.00", t.minusDays(10), null, null);
        entry(b, c1, "CUSTOMER", "MT", 9_400_003L, "-500.00", null, "SV", 9_400_002L);
        entry(b, c1, "CUSTOMER", "SV", 9_400_004L, "700.00", t.plusDays(5), null, null);
        entry(b, c1, "CUSTOMER", "MT", 9_400_005L, "-300.00", null, null, null);
        // c2: faqat avans; boshqa filialdagi qarz bu filial hisobotiga kirmaydi
        entry(b, c2, "CUSTOMER", "MT", 9_400_006L, "-1000.00", null, null, null);
        entry(other, c2, "CUSTOMER", "SV", 9_400_007L, "5000.00", t.minusDays(40), null, null);
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit) VALUES (:c, :b, 10000)").param("c", c1).param("b", b).update();
        // Hudud (kartochkadan) va masʼul operator (filial shartidan) — prototip Receivables filtrlari
        long region = jdbc.sql("INSERT INTO region (name) VALUES (:n) RETURNING id").param("n", "Hudud " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class).single();
        jdbc.sql("UPDATE counterparty SET region_id = :r WHERE id = :c").param("r", region).param("c", c1).update();
        Session op = loginAs("OPERATOR", b);
        jdbc.sql("UPDATE counterparty_branch_terms SET operator_employee_id = :e WHERE counterparty_id = :c AND branch_id = :b")
                .param("e", op.id()).param("c", c1).param("b", b).update();

        // Qolgan limit (buyurtma kredit nazorati qoidasi): joʻnatilmagan ochiq buyurtma kiradi, qoralama kirmaydi
        long wh = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        for (String st : List.of("QUEUED", "DRAFT")) {
            jdbc.sql("""
                    INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total,
                                             created_by)
                    VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', :st, 1000, :e)""")
                    .param("n", "BY-DQ-" + UUID.randomUUID().toString().substring(0, 8)).param("b", b).param("w", wh).param("c", c1)
                    .param("st", st).param("e", op.id()).update();
        }

        Cookie cashier = loginAs("CASHIER", b).cookie();
        Cookie picker = loginAs("PICKER", b).cookie();
        Cookie director = loginAs("DIRECTOR", b).cookie();
        mvc.perform(get("/api/debts/customers").param("branchId", "" + b).cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/debts/customers").param("branchId", "" + other).cookie(cashier)).andExpect(status().isNotFound());
        mvc.perform(get("/api/debts/customers").cookie(cashier)).andExpect(status().isNotFound());

        mvc.perform(get("/api/debts/customers").param("branchId", "" + b).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].counterpartyId").value(c1))
                .andExpect(jsonPath("$.rows[0].buckets.debt").value("2900.00"))
                .andExpect(jsonPath("$.rows[0].buckets.d90plus").value("700.00"))
                .andExpect(jsonPath("$.rows[0].buckets.d1to30").value("1500.00"))
                .andExpect(jsonPath("$.rows[0].buckets.notDue").value("700.00"))
                .andExpect(jsonPath("$.rows[0].buckets.overdue").value("2200.00"))
                .andExpect(jsonPath("$.rows[0].maxOverdueDays").value(95))
                .andExpect(jsonPath("$.rows[0].creditLimit").value("10000.00"))
                // 10 000 − 2 900 qarz − 1 000 ochiq buyurtma
                .andExpect(jsonPath("$.rows[0].limitLeft").value("6100.00"))
                .andExpect(jsonPath("$.rows[1].limitLeft").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.rows[0].region", org.hamcrest.Matchers.startsWith("Hudud ")))
                .andExpect(jsonPath("$.rows[0].operator").value("Sinov OPERATOR"))
                .andExpect(jsonPath("$.rows[1].operator").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.rows[0].paymentDays").hasJsonPath())
                .andExpect(jsonPath("$.rows[1].buckets.debt").value("0.00"))
                .andExpect(jsonPath("$.rows[1].buckets.advance").value("1000.00"))
                .andExpect(jsonPath("$.totals.debt").value("2900.00"))
                .andExpect(jsonPath("$.totals.advance").value("1000.00"))
                .andExpect(jsonPath("$.groupDebt").exists())
                .andExpect(jsonPath("$.groupRows").isArray());

        mvc.perform(get("/api/debts/customers/" + c1 + "/docs").param("branchId", "" + b).cookie(cashier))
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].docNumber").value("SV-TST-9400001"))
                .andExpect(jsonPath("$[0].overdueDays").value(95))
                .andExpect(jsonPath("$[1].open").value("1500.00"))
                .andExpect(jsonPath("$[0].total").exists())
                .andExpect(jsonPath("$[0].returned").exists())
                .andExpect(jsonPath("$[0].paid").exists());

        // Akt sverka: davr boshi 0, qarz oshdi 3 700, kamaydi 800, oxiri 2 900; boshqa filial xodimiga yopiq
        mvc.perform(get("/api/debts/customers/" + c1 + "/act").param("branchId", "" + b).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.opening").value("0.00"))
                .andExpect(jsonPath("$.debitTotal").value("3700.00"))
                .andExpect(jsonPath("$.creditTotal").value("800.00"))
                .andExpect(jsonPath("$.closing").value("2900.00"))
                .andExpect(jsonPath("$.lines.length()").value(5))
                .andExpect(jsonPath("$.lines[4].balance").value("2900.00"));
        mvc.perform(get("/api/debts/customers/" + c1 + "/act").param("branchId", "" + other).cookie(cashier)).andExpect(status().isNotFound());
        // Server PDF: davr oxiri, yakuniy jumla, ikki tomon imzosi
        byte[] actPdf = mvc.perform(get("/api/debts/customers/" + c1 + "/act/pdf").param("branchId", "" + b).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        // O17: egasi shabloni — standart rus tilida, ikki tomonlama ustunlar, qarz so'z bilan, qarzni tan olish xati (mijoz qarzdor)
        try (var pdfDoc = org.apache.pdfbox.Loader.loadPDF(actPdf)) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdfDoc).replace('\u00A0', ' '))
                    .contains("Акт сверки взаимных расчетов", "Сальдо начальное", "Обороты за период", "Сальдо конечное", "3 700,00",
                            "2 900,00", "по данным", "Две тысячи девятьсот сум 00 тийин", "расхождений не выявлено",
                            "Письмо о признании суммы задолженности", "М.П.");
        }
        byte[] uzPdf = mvc.perform(get("/api/debts/customers/" + c1 + "/act/pdf").param("branchId", "" + b).param("lang", "uz-Latn")
                        .param("letter", "false").cookie(cashier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var pdfDoc = org.apache.pdfbox.Loader.loadPDF(uzPdf)) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdfDoc).replace('\u00A0', ' '))
                    .contains("Davr aylanmasi", "3 700,00", "2 900,00", "Ikki ming toʻqqiz yuz soʻm 00 tiyin", "M.Oʻ.")
                    .doesNotContain("Qarzdorlikni tan olish xati");
        }
        byte[] cyrPdf = mvc.perform(get("/api/debts/customers/" + c1 + "/act/pdf").param("branchId", "" + b).param("lang", "uz-Cyrl").cookie(cashier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var pdfDoc = org.apache.pdfbox.Loader.loadPDF(cyrPdf)) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdfDoc)).contains("Давр айланмаси", "Қарздорликни тан олиш хати");
        }
        mvc.perform(get("/api/debts/customers/" + c1 + "/act/pdf").param("branchId", "" + b).param("lang", "en").cookie(cashier))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("recon.langInvalid"));
        byte[] actXlsx = mvc.perform(get("/api/debts/customers/" + c1 + "/act/xlsx").param("branchId", "" + b).cookie(cashier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(actXlsx))) {
            var sh = wb.getSheetAt(0);
            assertThat(sh.getRow(0).getCell(0).getStringCellValue()).startsWith("Акт сверки взаимных расчетов");
            StringBuilder all = new StringBuilder();
            for (var row : sh) {
                for (var cell : row) {
                    all.append(cell.toString()).append('|');
                }
            }
            assertThat(all.toString()).contains("Сальдо конечное", "2\u00A0900,00", "Письмо о признании суммы задолженности");
        }
        mvc.perform(get("/api/debts/customers/" + c1 + "/act/pdf").param("branchId", "" + other).cookie(cashier)).andExpect(status().isNotFound());
        mvc.perform(get("/api/debts/customers/" + c1 + "/act").param("branchId", "" + b).param("from", t.plusDays(1).toString())
                        .param("to", t.toString()).cookie(cashier))
                .andExpect(jsonPath("$.code").value("cash.periodInvalid"));

        // Direktor — barcha filiallar: c2 ning boshqa filialdagi qarzi ham (filiallar alohida hisoblanadi: avans boshqa filial qarzini yopmaydi)
        mvc.perform(get("/api/debts/customers").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.counterpartyId == " + c2 + ")].buckets.debt").value(org.hamcrest.Matchers.contains("5000.00")))
                .andExpect(jsonPath("$.rows[?(@.counterpartyId == " + c2 + ")].buckets.advance").value(org.hamcrest.Matchers.contains("1000.00")));
    }

    @Test
    void supplierDebtNeedsSdebtPermission() throws Exception {
        long b = branch();
        long s = party(true);
        entry(b, s, "SUPPLIER", "KR", 9_500_001L, "8000.00", today().minusDays(61), null, null);
        Cookie purchaser = loginAs("PURCHASER", b).cookie();
        Cookie cashier = loginAs("CASHIER", b).cookie();
        mvc.perform(get("/api/debts/suppliers").param("branchId", "" + b).cookie(cashier)).andExpect(status().isForbidden());
        mvc.perform(get("/api/debts/suppliers").param("branchId", "" + b).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].buckets.d61to90").value("8000.00"))
                .andExpect(jsonPath("$.rows[0].creditLimit").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void totalsAboveColumnLimitStillOpen() throws Exception {
        // bitta yozuv NUMERIC(18,2) ga sigʻadi, lekin yigʻindi 10^16 dan oshadi — roʻyxat, bosh sahifa va akt ochilaveradi
        long b = branch();
        long s1 = party(true);
        long s2 = party(true);
        entry(b, s1, "SUPPLIER", "KR", 9_600_001L, "6000000000000000.00", today().minusDays(5), null, null);
        entry(b, s1, "SUPPLIER", "KR", 9_600_002L, "6000000000000000.00", today().minusDays(5), null, null);
        entry(b, s2, "SUPPLIER", "KR", 9_600_003L, "100.00", today().plusDays(5), null, null);
        Cookie purchaser = loginAs("PURCHASER", b).cookie();
        mvc.perform(get("/api/debts/suppliers").param("branchId", "" + b).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].counterpartyId").value(s1))
                .andExpect(jsonPath("$.rows[0].buckets.debt").value("12000000000000000.00"));
        mvc.perform(get("/api/home/purchaser").param("branchId", "" + b).cookie(purchaser)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/suppliers/" + s1 + "/act").param("branchId", "" + b).cookie(purchaser)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/suppliers/" + s1 + "/act/pdf").param("branchId", "" + b).cookie(purchaser)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/suppliers/" + s1 + "/act/xlsx").param("branchId", "" + b).cookie(purchaser)).andExpect(status().isOk());
    }

    @Test
    void supplierInvoicesByReceipt() throws Exception {
        long b = branch();
        long s = party(true);
        Session purchaser = loginAs("PURCHASER", b);
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
        LocalDate t = today();
        long r = jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, due_date, owner_id, created_by)
                VALUES (:n, :b, :w, :s, :d, 'CASH', :due, :e, :e) RETURNING id""")
                .param("n", "KR-DQ-" + UUID.randomUUID().toString().substring(0, 8))
                .param("b", b).param("w", w).param("s", s).param("d", t.minusDays(20)).param("due", t.minusDays(2)).param("e", purchaser.id())
                .query(Long.class).single();
        entry(b, s, "SUPPLIER", "KR", r, "8000.00", t.minusDays(2), null, null);
        entry(b, s, "SUPPLIER", "YT", 9_600_001L, "-3000.00", null, "KR", r);
        mvc.perform(get("/api/debts/suppliers/invoices").param("branchId", "" + b).cookie(purchaser.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].receiptId").value(r))
                .andExpect(jsonPath("$.rows[0].sum").value("8000.00"))
                .andExpect(jsonPath("$.rows[0].paid").value("3000.00"))
                .andExpect(jsonPath("$.rows[0].left").value("5000.00"))
                .andExpect(jsonPath("$.rows[0].paymentType").value("CASH"))
                .andExpect(jsonPath("$.rows[0].owner").value(org.hamcrest.Matchers.startsWith("Sinov")))
                .andExpect(jsonPath("$.rows[0].days").value(-2));
        Cookie cashier = loginAs("CASHIER", b).cookie();
        mvc.perform(get("/api/debts/suppliers/invoices").param("branchId", "" + b).cookie(cashier)).andExpect(status().isForbidden());
    }

    /** Boshlangʻich qarz (BQ): bitta hujjatda ikki YB — har biri alohida qator; jami = YB qarzi hisoboti. */
    @Test
    void supplierInvoicesIncludeOpeningDebt() throws Exception {
        long b = branch();
        long other = branch();
        long s1 = party(true);
        long s2 = party(true);
        long s3 = party(true);
        LocalDate t = today();
        long bq = 9_700_001L;
        entry(b, s1, "SUPPLIER", "BQ", bq, "4500000.75", t.minusDays(3), null, null);
        entry(b, s1, "SUPPLIER", "YT", 9_700_002L, "-500000.25", null, "BQ", bq);
        entry(b, s2, "SUPPLIER", "BQ", bq, "1000.00", null, null, null);
        // Toʻliq toʻlangan BQ va boshqa filialniki — koʻrinmaydi
        entry(b, s3, "SUPPLIER", "BQ", bq, "700.00", null, null, null);
        entry(b, s3, "SUPPLIER", "YT", 9_700_003L, "-700.00", null, "BQ", bq);
        entry(other, s1, "SUPPLIER", "BQ", 9_700_004L, "55.00", null, null, null);
        Cookie purchaser = loginAs("PURCHASER", b).cookie();
        mvc.perform(get("/api/debts/suppliers/invoices").param("branchId", "" + b).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].supplierId").value(s1))
                .andExpect(jsonPath("$.rows[0].receiptId").value(0))
                .andExpect(jsonPath("$.rows[0].number").value("BQ-TST-" + bq))
                .andExpect(jsonPath("$.rows[0].sum").value("4500000.75"))
                .andExpect(jsonPath("$.rows[0].paid").value("500000.25"))
                .andExpect(jsonPath("$.rows[0].left").value("4000000.50"))
                .andExpect(jsonPath("$.rows[0].days").value(-3))
                .andExpect(jsonPath("$.rows[1].supplierId").value(s2))
                .andExpect(jsonPath("$.rows[1].left").value("1000.00"))
                .andExpect(jsonPath("$.rows[1].days").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/api/debts/suppliers").param("branchId", "" + b).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.debt").value("4001000.50"));
    }

    private void bonus(long branch, long supplier, String type, String amount, java.time.Instant at) {
        jdbc.sql("""
                INSERT INTO supplier_bonus_ledger (occurred_at, branch_id, supplier_id, amount, doc_type, doc_id, doc_number)
                VALUES (:at, :b, :s, CAST(:a AS NUMERIC), :t, :i, :n)""")
                .param("at", java.sql.Timestamp.from(at))
                .param("b", branch)
                .param("s", supplier)
                .param("a", amount)
                .param("t", type)
                .param("i", ThreadLocalRandom.current().nextLong(1_000_000, 9_000_000_000L))
                .param("n", type + "-TST-" + UUID.randomUUID().toString().substring(0, 6))
                .update();
    }

    /** CH1: taʼminotchi aktida chegirma (bonus) hisobi — davr boshi + tasdiqlangan − olingan = davr oxiri, filial alohida. */
    @Test
    void supplierActShowsBonusSection() throws Exception {
        long b = branch();
        long other = branch();
        long s = party(true);
        long otherSupplier = party(true);
        LocalDate from = today().withDayOfMonth(1);
        java.time.Instant before = from.minusDays(3).atStartOfDay(ZoneId.of("Asia/Tashkent")).toInstant();
        java.time.Instant inside = from.atStartOfDay(ZoneId.of("Asia/Tashkent")).plusHours(10).toInstant();
        bonus(b, s, "BNS", "100000.00", before);
        bonus(b, s, "KR", "-20000.00", before);
        bonus(b, s, "BNS", "50000.00", inside);
        bonus(b, s, "KR", "-30000.00", inside.plusSeconds(60));
        bonus(b, s, "QY", "5000.00", inside.plusSeconds(120));
        bonus(other, s, "BNS", "999000.00", inside);
        bonus(b, otherSupplier, "BNS", "777000.00", inside);
        entry(b, s, "SUPPLIER", "KR", 9_600_001L, "8000.00", today().plusDays(10), null, null);
        Cookie purchaser = loginAs("PURCHASER", b).cookie();
        String url = "/api/debts/suppliers/" + s + "/act";
        mvc.perform(get(url).param("branchId", "" + b).param("from", from.toString()).param("to", today().toString()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closing").value("8000.00"))
                .andExpect(jsonPath("$.bonus.opening").value("80000.00"))
                .andExpect(jsonPath("$.bonus.accrued").value("50000.00"))
                .andExpect(jsonPath("$.bonus.used").value("25000.00"))
                .andExpect(jsonPath("$.bonus.closing").value("105000.00"))
                .andExpect(jsonPath("$.bonus.accruals.length()").value(1))
                .andExpect(jsonPath("$.bonus.accruals[0].amount").value("50000.00"))
                .andExpect(jsonPath("$.bonus.uses.length()").value(2))
                .andExpect(jsonPath("$.bonus.uses[0].docType").value("KR"))
                .andExpect(jsonPath("$.bonus.uses[0].amount").value("-30000.00"))
                .andExpect(jsonPath("$.bonus.uses[1].docType").value("QY"));
        // Bonus harakati yoʻq taʼminotchi — boʻlim yoʻq
        long plain = party(true);
        entry(b, plain, "SUPPLIER", "KR", 9_600_002L, "1000.00", today().plusDays(10), null, null);
        mvc.perform(get("/api/debts/suppliers/" + plain + "/act").param("branchId", "" + b).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bonus").value(org.hamcrest.Matchers.nullValue()));
        // Server PDF va Excel boʻlim bilan chiziladi (uch tilda)
        for (String lang : new String[] {"ru", "uz-Latn", "uz-Cyrl"}) {
            mvc.perform(get(url + "/pdf").param("branchId", "" + b).param("from", from.toString()).param("lang", lang).cookie(purchaser))
                    .andExpect(status().isOk());
        }
        byte[] xlsx = mvc.perform(get(url + "/xlsx").param("branchId", "" + b).param("from", from.toString()).param("lang", "uz-Latn")
                        .cookie(purchaser))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            StringBuilder all = new StringBuilder();
            for (var row : wb.getSheetAt(0)) {
                for (var c : row) {
                    all.append(c.toString()).append('|');
                }
            }
            assertThat(all.toString()).contains("Chegirma (bonus) hisobi").contains("Davr oxiridagi bonus balans").contains("105\u00A0000,00");
        }
    }

    /** V2-M2: mijozlar qarzida «Menejer» ustuni (mijozning hozirgi masʼuli) va serverdagi filtr; kalit oʻchiq boʻlsa eʼtiborsiz. */
    @Test
    void customerDebtManagerColumnAndFilter() throws Exception {
        long b = branch();
        long c1 = party(false);
        long c2 = party(false);
        long c3 = party(false);
        Session m1 = loginAs("OPERATOR", b);
        Session m2 = loginAs("OPERATOR", b);
        jdbc.sql("UPDATE employee SET full_name = :n WHERE id = :e").param("n", "Aa Menejer").param("e", m1.id()).update();
        jdbc.sql("UPDATE employee SET full_name = :n WHERE id = :e").param("n", "Bb Menejer").param("e", m2.id()).update();
        jdbc.sql("UPDATE counterparty SET manager_employee_id = :m WHERE id = :c").param("m", m1.id()).param("c", c1).update();
        jdbc.sql("UPDATE counterparty SET manager_employee_id = :m WHERE id = :c").param("m", m2.id()).param("c", c3).update();
        LocalDate t = today();
        long doc = 9_480_000L + ThreadLocalRandom.current().nextLong(9_000L) * 10;
        entry(b, c1, "CUSTOMER", "SV", doc + 1, "3000.00", t.minusDays(40), null, null);
        entry(b, c2, "CUSTOMER", "SV", doc + 2, "2000.00", t.minusDays(20), null, null);
        entry(b, c3, "CUSTOMER", "SV", doc + 3, "1000.00", t.minusDays(5), null, null);
        Cookie cashier = loginAs("CASHIER", b).cookie();

        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            mvc.perform(get("/api/debts/customers").param("branchId", "" + b).cookie(cashier))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rows.length()").value(3))
                    .andExpect(jsonPath("$.rows[0].counterpartyId").value(c1))
                    .andExpect(jsonPath("$.rows[0].managerId").value(m1.id()))
                    .andExpect(jsonPath("$.rows[0].manager").value("Aa Menejer"))
                    .andExpect(jsonPath("$.rows[1].counterpartyId").value(c2))
                    .andExpect(jsonPath("$.rows[1].managerId").doesNotExist())
                    .andExpect(jsonPath("$.totals.debt").value("6000.00"))
                    .andExpect(jsonPath("$.managers.length()").value(2))
                    .andExpect(jsonPath("$.managers[0].id").value(m1.id()))
                    .andExpect(jsonPath("$.managers[1].name").value("Bb Menejer"))
                    .andExpect(jsonPath("$.noManager").value(false));
            // Filtr serverda: qatorlar va jamilar; tanlov roʻyxati filtrsiz qoladi; guruh ichidagi qarz koʻrsatilmaydi
            mvc.perform(get("/api/debts/customers").param("branchId", "" + b).param("managerId", "" + m2.id()).cookie(cashier))
                    .andExpect(jsonPath("$.managerId").value(m2.id()))
                    .andExpect(jsonPath("$.rows.length()").value(1))
                    .andExpect(jsonPath("$.rows[0].counterpartyId").value(c3))
                    .andExpect(jsonPath("$.totals.debt").value("1000.00"))
                    .andExpect(jsonPath("$.managers.length()").value(2))
                    .andExpect(jsonPath("$.groupRows.length()").value(0))
                    .andExpect(jsonPath("$.groupDebt").value("0.00"));
            mvc.perform(get("/api/debts/customers").param("branchId", "" + b).param("noManager", "true").cookie(cashier))
                    .andExpect(jsonPath("$.noManager").value(true))
                    .andExpect(jsonPath("$.rows.length()").value(1))
                    .andExpect(jsonPath("$.rows[0].counterpartyId").value(c2))
                    .andExpect(jsonPath("$.totals.debt").value("2000.00"));
            // Masʼul almashsa — qarz hisobotida mijozning HOZIRGI masʼuli
            jdbc.sql("UPDATE counterparty SET manager_employee_id = :m WHERE id = :c").param("m", m2.id()).param("c", c1).update();
            mvc.perform(get("/api/debts/customers").param("branchId", "" + b).param("managerId", "" + m2.id()).cookie(cashier))
                    .andExpect(jsonPath("$.rows.length()").value(2))
                    .andExpect(jsonPath("$.totals.debt").value("4000.00"));
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }

        // Kalit oʻchiq: filtr eʼtiborsiz, ustun va tanlov roʻyxati yoʻq
        mvc.perform(get("/api/debts/customers").param("branchId", "" + b).param("managerId", "" + m1.id()).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[0].manager").doesNotExist())
                .andExpect(jsonPath("$.managers").doesNotExist())
                .andExpect(jsonPath("$.managerId").doesNotExist())
                .andExpect(jsonPath("$.totals.debt").value("6000.00"));
    }

    /** OK2: {@code clients.zoneOnly} operator — mijozlar qarzi va akt sverka (JSON/PDF/Excel) faqat oʻz zonasidagi mijozlar boʻyicha. */
    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZoneDebtsAndActs() throws Exception {
        long b = branch();
        String sfx = UUID.randomUUID().toString().substring(0, 6);
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona " + sfx).query(Long.class).single();
        long foreign = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona " + sfx).query(Long.class).single();
        long cIn = party(false);
        long cOut = party(false);
        long cNone = party(false);
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", cIn).param("b", b).param("z", own).update();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", cOut).param("b", b).param("z", foreign).update();
        LocalDate t = today();
        long doc = 9_490_000L + ThreadLocalRandom.current().nextLong(9_000L) * 10;
        entry(b, cIn, "CUSTOMER", "SV", doc + 1, "1000.00", t.minusDays(10), null, null);
        entry(b, cOut, "CUSTOMER", "SV", doc + 2, "2000.00", t.minusDays(10), null, null);
        entry(b, cNone, "CUSTOMER", "SV", doc + 3, "3000.00", t.minusDays(10), null, null);

        Session boss = loginAs("BRANCH_MANAGER", b);
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_DEBT", "OPERATOR", "clients.zoneOnly", "cdebt.view");
        Session op = loginAs(zoneRole, b);
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", own).param("e", op.id()).param("by", boss.id())
                .update();
        Cookie s = op.cookie();

        // Roʻyxat: faqat oʻz zonasidagi mijoz, jamilar ham shundan
        mvc.perform(get("/api/debts/customers").param("branchId", "" + b).cookie(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].counterpartyId").value(cIn))
                .andExpect(jsonPath("$.totals.debt").value("1000.00"))
                .andExpect(jsonPath("$.groupRows.length()").value(0));

        // Akt sverka: oʻz zonasi — ochiladi; begona / zonasiz — 404
        mvc.perform(get("/api/debts/customers/" + cIn + "/act").param("branchId", "" + b).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/customers/" + cIn + "/act/pdf").param("branchId", "" + b).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/customers/" + cIn + "/act/xlsx").param("branchId", "" + b).cookie(s)).andExpect(status().isOk());
        for (long c : new long[] {cOut, cNone}) {
            mvc.perform(get("/api/debts/customers/" + c + "/act").param("branchId", "" + b).cookie(s)).andExpect(status().isNotFound());
            mvc.perform(get("/api/debts/customers/" + c + "/act/pdf").param("branchId", "" + b).cookie(s)).andExpect(status().isNotFound());
            mvc.perform(get("/api/debts/customers/" + c + "/act/xlsx").param("branchId", "" + b).cookie(s)).andExpect(status().isNotFound());
            mvc.perform(get("/api/debts/customers/" + c + "/docs").param("branchId", "" + b).cookie(s)).andExpect(status().isNotFound());
        }

        // Zona cheklovi boʻlmagan rol — oʻzgarishsiz: hammasi
        Cookie cashier = loginAs("CASHIER", b).cookie();
        mvc.perform(get("/api/debts/customers").param("branchId", "" + b).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.totals.debt").value("6000.00"));
        mvc.perform(get("/api/debts/customers/" + cOut + "/act").param("branchId", "" + b).cookie(cashier)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/customers/" + cOut + "/act/pdf").param("branchId", "" + b).cookie(cashier)).andExpect(status().isOk());
        mvc.perform(get("/api/debts/customers/" + cNone + "/act/xlsx").param("branchId", "" + b).cookie(cashier)).andExpect(status().isOk());
    }
}
