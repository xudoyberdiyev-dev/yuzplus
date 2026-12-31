package uz.yuzplus.catalog.counterparty;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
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

/** «Mijozlar» / «Yetkazib beruvchilar» ro'yxati (prototip Counterparties): tur, filiallar, litsenziya, qarz va muddati o'tgani, limit. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CounterpartyOverviewIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "ov" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .update();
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

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(500_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private static String tin() {
        return String.valueOf(200_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L));
    }

    @Test
    void customerRowCarriesTermsLicenseAndDebt() throws Exception {
        long b1 = branch();
        long b2 = branch();
        String code1 = jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", b1).query(String.class).single();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        String tin = tin();
        long c = jdbc.sql("""
                INSERT INTO counterparty (tin, name, is_customer, is_supplier, kind) VALUES (:t, :n, true, false, 'CLINIC') RETURNING id""")
                .param("t", tin)
                .param("n", "Shifo Klinika " + tin)
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit, payment_days) VALUES (:c, :b, 5000000, 15)")
                .param("c", c)
                .param("b", b1)
                .update();
        jdbc.sql("""
                INSERT INTO counterparty_license (counterparty_id, number, kind, valid_until, controlled_allowed)
                VALUES (:c, 'L-1', 'Farmatsevtika', :d, true)""")
                .param("c", c)
                .param("d", today.plusDays(10))
                .update();
        // Muddati 40 kun oldin o'tgan sotuv qarzi
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', 1250000.50, :d, 'SV', :i, :n)""")
                .param("b", b1)
                .param("c", c)
                .param("d", today.minusDays(40))
                .param("i", 800_000_000L + c)
                .param("n", "SV-OV-" + c)
                .update();

        Cookie director = loginAs("DIRECTOR", null);
        String row = "$.items[?(@.id == " + c + ")]";
        mvc.perform(get("/api/counterparties/overview").param("role", "CUSTOMER").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".kind").value(contains("CLINIC")))
                .andExpect(jsonPath(row + ".branches[0]").value(contains(code1)))
                .andExpect(jsonPath(row + ".inScope").value(contains(true)))
                .andExpect(jsonPath(row + ".controlledAllowed").value(contains(true)))
                .andExpect(jsonPath(row + ".licenseValidUntil").value(contains(today.plusDays(10).toString())))
                .andExpect(jsonPath(row + ".debt").value(contains("1250000.50")))
                .andExpect(jsonPath(row + ".overdue").value(contains("1250000.50")))
                .andExpect(jsonPath(row + ".maxOverdueDays").value(contains(40)))
                .andExpect(jsonPath(row + ".agingBuckets[0]").value(contains("31-60")))
                .andExpect(jsonPath(row + ".creditLimit").value(contains("5000000.00")))
                .andExpect(jsonPath(row + ".status").value(contains("ACTIVE")))
                .andExpect(jsonPath("$.branches[*].code").value(hasItem(code1)));

        // Shu filialdagi boshqa mijoz qarzi kartochkaga aralashmasin (S1: kartochka faqat shu kontragent qarzini hisoblaydi)
        String tin2 = tin();
        long other = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false) RETURNING id")
                .param("t", tin2)
                .param("n", "Boshqa Klinika " + tin2)
                .query(Long.class)
                .single();
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', 700000.00, :d, 'SV', :i, :n)""")
                .param("b", b1)
                .param("c", other)
                .param("d", today.minusDays(5))
                .param("i", 800_000_000L + other)
                .param("n", "SV-OV-" + other)
                .update();

        // Kartochka o'ng paneli: filial bo'yicha qarz, qolgan limit, narx turi
        mvc.perform(get("/api/counterparties/" + c + "/summary").param("role", "CUSTOMER").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branches[0].code").value(code1))
                .andExpect(jsonPath("$.branches[0].hasTerms").value(true))
                .andExpect(jsonPath("$.branches[0].debt").value("1250000.50"))
                .andExpect(jsonPath("$.branches[0].maxOverdueDays").value(40))
                .andExpect(jsonPath("$.branches[0].limitLeft").value("3749999.50"))
                .andExpect(jsonPath("$.branches[0].paymentDays").value(15))
                .andExpect(jsonPath("$.branches[0].nextDue.date").value(today.minusDays(40).toString()))
                .andExpect(jsonPath("$.branches[0].nextDue.amount").value("1250000.50"))
                .andExpect(jsonPath("$.branches[0].nextDue.number").value("SV-OV-" + c))
                .andExpect(jsonPath("$.branches.length()").value(1));

        // Boshqa filial tanlansa: sharti yo'q, qarz 0
        mvc.perform(get("/api/counterparties/overview").param("role", "CUSTOMER").param("branchId", String.valueOf(b2)).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".inScope").value(contains(false)))
                .andExpect(jsonPath(row + ".debt").value(contains("0.00")));

        // Filial rahbari (barcha filiallarni koʻrmaydi, zona cheklovi yoʻq) boshqa filialni soʻrasa ham — faqat oʻz filiali.
        // Zona cheklovi (clients.zoneOnly) — alohida: zoneRestrictedOperator* testlari.
        Cookie operator = loginAs("BRANCH_MANAGER", b2);
        mvc.perform(get("/api/counterparties/overview").param("role", "CUSTOMER").param("branchId", String.valueOf(b1)).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".inScope").value(contains(false)))
                .andExpect(jsonPath(row + ".debt").value(contains("0.00")));

        // Yetkazib beruvchilar ro'yxatida mijoz yo'q
        mvc.perform(get("/api/counterparties/overview").param("role", "SUPPLIER").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row).isEmpty());
    }

    @Test
    void overviewLoadsWhenDebtSumExceedsSingleColumnLimit() throws Exception {
        long b = branch();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        String tin = tin();
        long c = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false) RETURNING id")
                .param("t", tin)
                .param("n", "Katta Qarz " + tin)
                .query(Long.class)
                .single();
        // Har qator NUMERIC(18,2) ga sigʻadi, yigʻindi esa 10^16 dan katta
        for (int k = 0; k < 2; k++) {
            ledger(b, c, "9900000000000000.00", today.minusDays(5), 810_000_000L + c * 10 + k);
        }
        Cookie director = loginAs("DIRECTOR", null);
        String row = "$.items[?(@.id == " + c + ")]";
        try {
            mvc.perform(get("/api/counterparties/overview").param("role", "CUSTOMER").param("branchId", String.valueOf(b)).cookie(director))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath(row + ".debt").value(contains("19800000000000000.00")));
        } finally {
            // jurnal faqat qoʻshiladi — boshqa testlarning yigʻindilariga ta'sir qilmasin deb nolga qaytariladi
            for (int k = 0; k < 2; k++) {
                ledger(b, c, "-9900000000000000.00", today.minusDays(5), 820_000_000L + c * 10 + k);
            }
        }
    }

    private void ledger(long b, long c, String amount, LocalDate due, long docId) {
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, 'SV', :i, :n)""")
                .param("b", b)
                .param("c", c)
                .param("a", amount)
                .param("d", due)
                .param("i", docId)
                .param("n", "SV-BIG-" + docId)
                .update();
    }

    @Test
    void kindIsSavedOnCard() throws Exception {
        Cookie manager = loginAs("BRANCH_MANAGER", null);
        String tin = tin();
        MvcResult r = mvc.perform(post("/api/counterparties").with(csrf()).cookie(manager).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tin\":\"" + tin + "\",\"name\":\"Dorixona " + tin + "\",\"customer\":true,\"supplier\":false,\"kind\":\"PHARMACY\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long id = Long.parseLong(r.getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*", "$1"));
        mvc.perform(get("/api/counterparties/" + id).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("PHARMACY"));
        // Kartochka «Tarix»: yaratish yozuvi, kim bilan
        mvc.perform(get("/api/counterparties/" + id + "/history").param("role", "CUSTOMER").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("counterparty.create"))
                .andExpect(jsonPath("$[0].employee").value("Sinov"));
        mvc.perform(get("/api/counterparties/" + id + "/history").param("role", "SUPPLIER").cookie(loginAs("PICKER", branch())))
                .andExpect(status().isForbidden());
    }

    /** XV-9: kartochka «Tarix» filial doirasida — boshqa filial xodimlarining yozuvlari cheklangan xodimga koʻrinmaydi. */
    @Test
    void historyIsBranchScoped() throws Exception {
        long b1 = branch();
        long b2 = branch();
        String tin = tin();
        long c = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false) RETURNING id")
                .param("t", tin)
                .param("n", "Tarix " + tin)
                .query(Long.class)
                .single();
        for (Object[] row : new Object[][] {{b1, "own-branch"}, {b2, "other-branch"}, {null, "no-branch"}}) {
            jdbc.sql("INSERT INTO audit_log (branch_id, action, entity_type, entity_id, reason) VALUES (:b, 'counterparty.update', 'counterparty', :id, :r)")
                    .param("b", row[0])
                    .param("id", String.valueOf(c))
                    .param("r", row[1])
                    .update();
        }
        mvc.perform(get("/api/counterparties/" + c + "/history").param("role", "CUSTOMER").cookie(loginAs("BRANCH_MANAGER", b1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].reason", org.hamcrest.Matchers.containsInAnyOrder("own-branch", "no-branch")));
        mvc.perform(get("/api/counterparties/" + c + "/history").param("role", "CUSTOMER").cookie(loginAs("DIRECTOR", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].reason", org.hamcrest.Matchers.containsInAnyOrder("own-branch", "other-branch", "no-branch")));
    }

    @Test
    void cardDocumentTabsAreScopedAndPermissioned() throws Exception {
        long b1 = branch();
        long b2 = branch();
        String tin = tin();
        long c = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false) RETURNING id")
                .param("t", tin)
                .param("n", "Hujjat Dorixona " + tin)
                .query(Long.class)
                .single();
        Cookie director = loginAs("DIRECTOR", null);
        long emp = jdbc.sql("SELECT max(id) FROM employee").query(Long.class).single();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        for (long b : new long[] {b1, b2}) {
            long acc = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'TERMINAL', :k, 'Terminal') RETURNING id")
                    .param("b", b)
                    .param("k", "T" + b + "-" + c)
                    .query(Long.class)
                    .single();
            jdbc.sql("""
                    INSERT INTO customer_payment (number, branch_id, customer_id, account_id, payment_date, amount, created_by)
                    VALUES (:n, :b, :c, :a, :d, 150000.25, :e)""")
                    .param("n", "MT-DOC-" + b + "-" + c)
                    .param("b", b)
                    .param("c", c)
                    .param("a", acc)
                    .param("d", b == b1 ? today.minusDays(1) : today)
                    .param("e", emp)
                    .update();
        }
        String url = "/api/counterparties/" + c + "/documents";

        mvc.perform(get(url).param("role", "CUSTOMER").param("section", "PAYMENTS").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].number").value("MT-DOC-" + b2 + "-" + c))
                .andExpect(jsonPath("$.items[0].amount").value("150000.25"))
                .andExpect(jsonPath("$.items[0].status").value("DRAFT"))
                .andExpect(jsonPath("$.items[1].date").value(today.minusDays(1).toString()));
        mvc.perform(get(url).param("role", "CUSTOMER").param("section", "ORDERS").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        // Mijozda «Kirimlar» yorlig'i yo'q
        mvc.perform(get(url).param("role", "CUSTOMER").param("section", "RECEIPTS").cookie(director))
                .andExpect(status().isBadRequest());

        // Filial rahbari — faqat o'z filiali
        Cookie manager = loginAs("BRANCH_MANAGER", b2);
        mvc.perform(get(url).param("role", "CUSTOMER").param("section", "PAYMENTS").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].branchCode").value(
                        jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", b2).query(String.class).single()));

        // Operatorda payments.view yo'q
        Cookie operator = loginAs("OPERATOR", b2);
        mvc.perform(get(url).param("role", "CUSTOMER").param("section", "PAYMENTS").cookie(operator))
                .andExpect(status().isForbidden());
    }

    private long postedReceipt(long b, long w, long z, long s, long product, long emp, LocalDate d, int qty, String price, String discount) {
        long r = jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, due_date, owner_id, created_by,
                                     discount_kind, discount_value)
                VALUES (:n, :b, :w, :s, :d, 'TRANSFER', :d, :e, :e, :k, CAST(:v AS NUMERIC)) RETURNING id""")
                .param("n", "KR-CP-" + UUID.randomUUID().toString().substring(0, 8))
                .param("b", b).param("w", w).param("s", s).param("d", d).param("e", emp)
                .param("k", discount == null ? null : "SUM").param("v", discount)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO receipt_line (receipt_id, line_no, product_id, qty, bonus_qty, expiry_date, zone_id, batch_number, price)
                VALUES (:r, 1, :p, :q, 1, :x, :z, 'B1', CAST(:c AS NUMERIC))""")
                .param("r", r).param("p", product).param("q", qty).param("x", d.plusYears(2)).param("z", z).param("c", price)
                .update();
        jdbc.sql("""
                UPDATE receipt SET status = 'POSTED', accepted_at = now(), posted_at = now(),
                       debt_amount = (SELECT sum(qty * price) FROM receipt_line WHERE receipt_id = :r) WHERE id = :r""")
                .param("r", r).update();
        return r;
    }

    @Test
    void supplierCardBonusAndProductsTabs() throws Exception {
        long b1 = branch();
        long b2 = branch();
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, false, true) RETURNING id")
                .param("t", tin())
                .param("n", "Bonus YB " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
        Cookie director = loginAs("DIRECTOR", null);
        long emp = jdbc.sql("SELECT max(id) FROM employee").query(Long.class).single();
        long product = jdbc.sql("""
                INSERT INTO product (unit_id, code, name) SELECT id, :c, 'Analgin YB' FROM unit ORDER BY id LIMIT 1 RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .query(Long.class).single();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        long[] receipts = new long[3];
        int i = 0;
        for (long b : new long[] {b1, b2}) {
            long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", b).query(Long.class).single();
            long z = jdbc.sql("INSERT INTO zone (warehouse_id, type, name) VALUES (:w, 'MAIN', 'Asosiy zona') RETURNING id").param("w", w)
                    .query(Long.class).single();
            if (b == b1) {
                // 100 kun oldin (90 kunlik davrdan tashqari) va kecha — oxirgi narx kechagisi
                receipts[i++] = postedReceipt(b, w, z, s, product, emp, today.minusDays(100), 10, "1000.00", null);
                receipts[i++] = postedReceipt(b, w, z, s, product, emp, today.minusDays(1), 5, "1200.50", "15000.00");
            } else {
                receipts[i++] = postedReceipt(b, w, z, s, product, emp, today, 4, "1300.00", "20000.00");
            }
        }
        // b2 kirimiga BNS tasdiqlangan — kutilmaydi; b1 kechagi kirim — kutilayotgan bonus
        long bns = jdbc.sql("""
                INSERT INTO supplier_bonus (number, branch_id, supplier_id, receipt_id, amount, created_by)
                VALUES (:n, :b, :s, :r, 20000.00, :e) RETURNING id""")
                .param("n", "BNS-CP-" + s).param("b", b2).param("s", s).param("r", receipts[2]).param("e", emp)
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO supplier_bonus_ledger (branch_id, supplier_id, amount, doc_type, doc_id, doc_number, employee_id, note)
                VALUES (:b, :s, 20000.00, 'BNS', :d, :n, :e, 'KR')""")
                .param("b", b2).param("s", s).param("d", bns).param("n", "BNS-CP-" + s).param("e", emp).update();

        String url = "/api/counterparties/" + s + "/documents";
        mvc.perform(get(url).param("role", "SUPPLIER").param("section", "BONUS").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].status").value("BONUS_CONFIRMED"))
                .andExpect(jsonPath("$.items[0].amount").value("20000.00"))
                .andExpect(jsonPath("$.items[0].linkId").value(receipts[2]))
                .andExpect(jsonPath("$.items[1].status").value("BONUS_EXPECTED"))
                .andExpect(jsonPath("$.items[1].amount").value("15000.00"))
                .andExpect(jsonPath("$.items[1].linkId").value(receipts[1]));
        // Mijozda «Bonus» yo'q
        mvc.perform(get(url).param("role", "CUSTOMER").param("section", "BONUS").cookie(director))
                .andExpect(status().isBadRequest());

        String prods = "/api/counterparties/" + s + "/products";
        mvc.perform(get(prods).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Analgin YB"))
                .andExpect(jsonPath("$.items[0].lastPrice").value("1300.00"))
                .andExpect(jsonPath("$.items[0].lastDate").value(today.toString()))
                .andExpect(jsonPath("$.items[0].qty").value(22))
                .andExpect(jsonPath("$.items[0].receipts").value(3));
        mvc.perform(get(prods).param("days", "90").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].qty").value(11))
                .andExpect(jsonPath("$.items[0].receipts").value(2));

        // Filial rahbari — faqat o'z filiali (b1): oxirgi narx kechagisi
        Cookie manager = loginAs("BRANCH_MANAGER", b1);
        mvc.perform(get(prods).param("days", "30").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].lastPrice").value("1200.50"))
                .andExpect(jsonPath("$.items[0].qty").value(6))
                .andExpect(jsonPath("$.items[0].receipts").value(1));
        mvc.perform(get(url).param("role", "SUPPLIER").param("section", "BONUS").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        // Operator — receipt.view yo'q
        Cookie operator = loginAs("OPERATOR", b1);
        mvc.perform(get(prods).cookie(operator)).andExpect(status().isForbidden());
        mvc.perform(get(prods).param("days", "0").cookie(director)).andExpect(status().isBadRequest());
    }

    /** OK2: {@code clients.zoneOnly} operator mijozlar sharhida faqat oʻz zonasidagi mijozlarni (qarzi bilan) koʻradi. */
    @Test
    void zoneRestrictedOperatorSeesOnlyOwnZoneCustomers() throws Exception {
        long b = branch();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        String sfx = UUID.randomUUID().toString().substring(0, 6);
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona " + sfx).query(Long.class).single();
        long foreign = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona " + sfx).query(Long.class).single();
        long[] ids = new long[3];
        Long[] zones = {own, foreign, null};
        for (int k = 0; k < 3; k++) {
            String t = tin();
            ids[k] = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false) RETURNING id")
                    .param("t", t).param("n", "Zona Klinika " + t).query(Long.class).single();
            jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                    .param("c", ids[k]).param("b", b).param("z", zones[k]).update();
            ledger(b, ids[k], "1000.00", today.minusDays(5), 830_000_000L + ids[k] * 10);
        }
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_OVERVIEW", "OPERATOR", "clients.zoneOnly", "clients.view");
        Cookie op = loginAs(zoneRole, b);
        long opId = jdbc.sql("""
                SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = :r AND e.branch_id = :b ORDER BY e.id DESC LIMIT 1""")
                .param("r", zoneRole).param("b", b).query(Long.class).single();
        long boss = jdbc.sql("SELECT max(id) FROM employee").query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", own).param("e", opId).param("by", boss)
                .update();

        String in = "$.items[?(@.id == " + ids[0] + ")]";
        String out = "$.items[?(@.id == " + ids[1] + ")]";
        String none = "$.items[?(@.id == " + ids[2] + ")]";
        mvc.perform(get("/api/counterparties/overview").param("role", "CUSTOMER").cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath(in + ".debt").value(contains("1000.00")))
                .andExpect(jsonPath(out).isEmpty())
                .andExpect(jsonPath(none).isEmpty());

        // Zona cheklovisiz rol — oʻzgarishsiz: hammasi
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        mvc.perform(get("/api/counterparties/overview").param("role", "CUSTOMER").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath(in + ".debt").value(contains("1000.00")))
                .andExpect(jsonPath(out + ".debt").value(contains("1000.00")))
                .andExpect(jsonPath(none + ".debt").value(contains("1000.00")));
    }

    /** OK2: zonaga cheklangan operator yetkazib beruvchilar roʻyxatida ham begona zona mijoz-kontragentini koʻrmaydi. */
    @Test
    void zoneRestrictedOperatorSupplierListHidesForeignCustomerCounterparties() throws Exception {
        long b = branch();
        String sfx = UUID.randomUUID().toString().substring(0, 6);
        long own = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Oʻz zona S " + sfx).query(Long.class).single();
        long foreign = jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b)
                .param("n", "Begona zona S " + sfx).query(Long.class).single();
        // 0 — mijoz+yetkazib beruvchi, oʻz zona; 1 — mijoz+yetkazib beruvchi, begona zona; 2 — faqat yetkazib beruvchi (zonasiz)
        long[] ids = new long[3];
        Long[] zones = {own, foreign, null};
        boolean[] customer = {true, true, false};
        for (int k = 0; k < 3; k++) {
            String t = tin();
            ids[k] = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, :c, true) RETURNING id")
                    .param("t", t).param("n", "Zona Taminot " + t).param("c", customer[k]).query(Long.class).single();
            jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                    .param("c", ids[k]).param("b", b).param("z", zones[k]).update();
        }
        String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_ZONE_SUPPLIERS", "OPERATOR", "clients.zoneOnly", "clients.view",
                "suppliers.view");
        Cookie op = loginAs(zoneRole, b);
        long opId = jdbc.sql("""
                SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = :r AND e.branch_id = :b ORDER BY e.id DESC LIMIT 1""")
                .param("r", zoneRole).param("b", b).query(Long.class).single();
        long boss = jdbc.sql("SELECT max(id) FROM employee").query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", own).param("e", opId).param("by", boss)
                .update();

        String ownRow = "$.items[?(@.id == " + ids[0] + ")]";
        String foreignRow = "$.items[?(@.id == " + ids[1] + ")]";
        String supplierRow = "$.items[?(@.id == " + ids[2] + ")]";
        mvc.perform(get("/api/counterparties/overview").param("role", "SUPPLIER").cookie(op))
                .andExpect(status().isOk())
                .andExpect(jsonPath(ownRow).isNotEmpty())
                .andExpect(jsonPath(foreignRow).isEmpty())
                .andExpect(jsonPath(supplierRow).isNotEmpty());

        // Zona cheklovisiz rol — yetkazib beruvchilarning hammasi
        Cookie manager = loginAs("BRANCH_MANAGER", b);
        mvc.perform(get("/api/counterparties/overview").param("role", "SUPPLIER").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath(ownRow).isNotEmpty())
                .andExpect(jsonPath(foreignRow).isNotEmpty())
                .andExpect(jsonPath(supplierRow).isNotEmpty());
    }
}
