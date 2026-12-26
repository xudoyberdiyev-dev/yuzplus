package uz.yuzplus.finance;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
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

/**
 * OK2 operator zonasi ({@code clients.zoneOnly}) — qolgan joylar: global qidiruvdagi kontragentlar (shart faqat zoneOnly ga
 * bogʻliq), kontragent kartasi (sof taʼminotchi — zonaga bogʻliq emas, faqat suppliers.view bilan), karta «Toʻlovlar» yorligʻi
 * (mijoz konteksti qatʼiy), «Taqsimlanmagan pullar», «Yuk xatlari boʻyicha qarz», tasdiq navbati va kredit tafsiloti (MT lar).
 * Cheklanmagan rol (Direktor) — oʻzgarishsiz.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OperatorZoneRestIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private record Session(Cookie cookie, long id) {}

    private record World(long branch, long ownZone, long cIn, long cOut, long mixedOut, long supplier, Session boss) {}

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Zona qoldiq ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(700_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "zr" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :login, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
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

    /** Faqat berilgan ruxsatlar bilan rol (OPERATOR doirasi va bosh sahifasi; uning ruxsatlari nusxalanmaydi). */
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

    private String tin() {
        return String.valueOf(460_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L));
    }

    private long counterparty(boolean customer, boolean supplier) {
        String name = "Kontragent zr " + UUID.randomUUID().toString().substring(0, 6);
        return jdbc.sql("""
                INSERT INTO counterparty (tin, name, is_customer, is_supplier, search_text) VALUES (:t, :n, :c, :s, lower(:n)) RETURNING id""")
                .param("t", tin())
                .param("n", name)
                .param("c", customer)
                .param("s", supplier)
                .query(Long.class)
                .single();
    }

    private void zone(long counterparty, long branch, long zone) {
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, sales_zone_id) VALUES (:c, :b, :z)")
                .param("c", counterparty).param("b", branch).param("z", zone).update();
    }

    private long newZone(long branch, String name) {
        return jdbc.sql("INSERT INTO sales_zone (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", branch)
                .param("n", name + " " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
    }

    private void own(long zone, Session op, Session boss) {
        jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, created_by)
                VALUES (:z, 'OWNER', :e, CURRENT_DATE - 1, :by)""")
                .param("z", zone).param("e", op.id()).param("by", boss.id())
                .update();
    }

    private String nameOf(long id) {
        return jdbc.sql("SELECT name FROM counterparty WHERE id = :id").param("id", id).query(String.class).single();
    }

    /** Excel faylidagi barcha matnli kataklar. */
    private static java.util.List<String> cells(byte[] xlsx) throws Exception {
        java.util.List<String> out = new java.util.ArrayList<>();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            for (var row : wb.getSheetAt(0)) {
                for (var cell : row) {
                    if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING) {
                        out.add(cell.getStringCellValue());
                    }
                }
            }
        }
        return out;
    }

    private String tinOf(long id) {
        return jdbc.sql("SELECT tin FROM counterparty WHERE id = :id").param("id", id).query(String.class).single();
    }

    private World world() throws Exception {
        long b = branch();
        long ownZone = newZone(b, "Oʻz zona");
        long otherZone = newZone(b, "Begona zona");
        long cIn = counterparty(true, false);
        zone(cIn, b, ownZone);
        long cOut = counterparty(true, false);
        zone(cOut, b, otherZone);
        long mixedOut = counterparty(true, true);
        zone(mixedOut, b, otherZone);
        long supplier = counterparty(false, true);
        return new World(b, ownZone, cIn, cOut, mixedOut, supplier, loginAs("DIRECTOR", b));
    }

    private void ledger(long branch, long counterparty, String type, String amount) {
        long docId = 900_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), CURRENT_DATE - 5, :t, :i, :n)""")
                .param("b", branch).param("c", counterparty).param("a", amount).param("t", type).param("i", docId)
                .param("n", type + "-ZR-" + docId)
                .update();
    }

    @Test
    void globalSearchCounterpartiesFollowZoneOnlyEvenWithoutClientsView() throws Exception {
        World w = world();
        // Faqat suppliers.view + zoneOnly: mijoz-taʼminotchi begona zonadan chiqmaydi, sof taʼminotchi — chiqadi
        Session op = loginAs(bareRole("T_ZR_SUPPLIERS_ONLY", "clients.zoneOnly", "suppliers.view"), w.branch());
        own(w.ownZone(), op, w.boss());
        mvc.perform(get("/api/search").cookie(op.cookie()).param("q", tinOf(w.mixedOut())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.id == " + w.mixedOut() + ")]").isEmpty());
        mvc.perform(get("/api/search").cookie(op.cookie()).param("q", tinOf(w.supplier())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.id == " + w.supplier() + " && @.kind == 'SUPPLIER')]").isNotEmpty());
        mvc.perform(get("/api/search").cookie(w.boss().cookie()).param("q", tinOf(w.mixedOut())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hits[?(@.id == " + w.mixedOut() + ")]").isNotEmpty());
    }

    @Test
    void counterpartyCardPureSupplierIsNotZoneRestrictedButNeedsSuppliersView() throws Exception {
        World w = world();
        // OPERATOR nusxasi (clients.view) + suppliers.view + zoneOnly
        Session op = loginAs(uz.yuzplus.TestRoles.copy(jdbc, "T_ZR_OPERATOR", "OPERATOR", "clients.zoneOnly", "suppliers.view",
                "payments.view"), w.branch());
        own(w.ownZone(), op, w.boss());
        Cookie s = op.cookie();
        mvc.perform(get("/api/counterparties/" + w.supplier()).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.cIn()).cookie(s)).andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.cOut()).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + w.mixedOut()).cookie(s)).andExpect(status().isNotFound());
        // Taʼminotchilar roʻyxati: sof taʼminotchi bor, begona zona mijoz-taʼminotchisi yoʻq
        mvc.perform(get("/api/counterparties").cookie(s).param("role", "SUPPLIER").param("q", tinOf(w.supplier())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == " + w.supplier() + ")]").isNotEmpty());
        mvc.perform(get("/api/counterparties").cookie(s).param("role", "SUPPLIER").param("q", tinOf(w.mixedOut())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == " + w.mixedOut() + ")]").isEmpty());

        // suppliers.view yoʻq — sof taʼminotchi kartasi ham yoʻq
        Session clientsOnly = loginAs(bareRole("T_ZR_CLIENTS_ONLY", "clients.zoneOnly", "clients.view"), w.branch());
        // Alohida zona (zona egasi bitta — oldingi operatorning zonasi oʻzgarmasin)
        long zone2 = newZone(w.branch(), "Ikkinchi zona");
        long c2 = counterparty(true, false);
        zone(c2, w.branch(), zone2);
        own(zone2, clientsOnly, w.boss());
        mvc.perform(get("/api/counterparties/" + w.supplier()).cookie(clientsOnly.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + c2).cookie(clientsOnly.cookie())).andExpect(status().isOk());

        // Direktor — hammasi
        mvc.perform(get("/api/counterparties/" + w.cOut()).cookie(w.boss().cookie())).andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.supplier()).cookie(w.boss().cookie())).andExpect(status().isOk());

        // Karta «Toʻlovlar» yorligʻi mijoz kontekstida — qatʼiy: sobiq mijoz (endi sof taʼminotchi) MT lari koʻrinmaydi
        long account = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", w.branch()).param("c", "ZR" + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO customer_payment (number, branch_id, customer_id, account_id, payment_date, amount, created_by)
                VALUES (:n, :b, :c, :a, CURRENT_DATE, 1000.00, :e)""")
                .param("n", "MT-ZR-" + UUID.randomUUID().toString().substring(0, 8)).param("b", w.branch()).param("c", w.supplier())
                .param("a", account).param("e", w.boss().id())
                .update();
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/documents").cookie(s).param("role", "CUSTOMER").param("section", "PAYMENTS"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/documents").cookie(s).param("role", "SUPPLIER").param("section", "PAYMENTS"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/documents").cookie(w.boss().cookie()).param("role", "CUSTOMER")
                        .param("section", "PAYMENTS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));
        // Oʻng panel (qarz, oxirgi toʻlov) va tarix ham mijoz kontekstida qatʼiy
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/summary").cookie(s).param("role", "CUSTOMER"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/summary").cookie(s).param("role", "SUPPLIER"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/history").cookie(s).param("role", "CUSTOMER"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/history").cookie(s).param("role", "SUPPLIER"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.cIn() + "/summary").cookie(s).param("role", "CUSTOMER"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/counterparties/" + w.supplier() + "/summary").cookie(w.boss().cookie()).param("role", "CUSTOMER"))
                .andExpect(status().isOk());

        // Zonasiz mijoz — operatorga koʻrinmaydi, Direktorga — koʻrinadi
        long noZone = counterparty(true, false);
        mvc.perform(get("/api/counterparties/" + noZone).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/counterparties/" + noZone).cookie(w.boss().cookie())).andExpect(status().isOk());

        // Excel eksport — roʻyxatdagidek: begona zona mijozi yoʻq, oʻziniki bor
        String inName = nameOf(w.cIn());
        String outName = nameOf(w.cOut());
        byte[] mine = mvc.perform(get("/api/counterparties/export").cookie(s).param("role", "CUSTOMER")
                        .param("ids", String.valueOf(w.cIn()), String.valueOf(w.cOut())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        org.assertj.core.api.Assertions.assertThat(cells(mine)).contains(inName).doesNotContain(outName);
        byte[] all = mvc.perform(get("/api/counterparties/export").cookie(w.boss().cookie()).param("role", "CUSTOMER")
                        .param("ids", String.valueOf(w.cIn()), String.valueOf(w.cOut())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        org.assertj.core.api.Assertions.assertThat(cells(all)).contains(inName, outName);
    }

    @Test
    void custodyPanelsShowOnlyOwnZoneCustomers() throws Exception {
        World w = world();
        Session op = loginAs(uz.yuzplus.TestRoles.copy(jdbc, "T_ZR_CUSTODY", "OPERATOR", "clients.zoneOnly", "shortage.view"), w.branch());
        own(w.ownZone(), op, w.boss());
        // Taqsimlanmagan pul (MT, qarzga yopilmagan) va ochiq sotuv qarzi — ikkala mijozda
        ledger(w.branch(), w.cIn(), "MT", "-500.00");
        ledger(w.branch(), w.cOut(), "MT", "-700.00");
        ledger(w.branch(), w.cIn(), "SV", "1500.00");
        ledger(w.branch(), w.cOut(), "SV", "1700.00");
        String b = String.valueOf(w.branch());

        mvc.perform(get("/api/custody/unallocated").cookie(op.cookie()).param("branchId", b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cIn() + ")]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cOut() + ")]").isEmpty());
        mvc.perform(get("/api/custody/unallocated").cookie(w.boss().cookie()).param("branchId", b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cIn() + ")]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cOut() + ")]").isNotEmpty());

        mvc.perform(get("/api/custody/waybills").cookie(op.cookie()).param("branchId", b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cIn() + ")]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cOut() + ")]").isEmpty());
        mvc.perform(get("/api/custody/waybills").cookie(w.boss().cookie()).param("branchId", b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.customerId == " + w.cOut() + ")]").isNotEmpty());

        // Kassir va Buxgalter (zoneOnly yoʻq) — oʻzgarishsiz, begona zona mijozi ham koʻrinadi
        for (String role : new String[] {"CASHIER", "ACCOUNTANT"}) {
            Session other = loginAs(role, w.branch());
            mvc.perform(get("/api/custody/unallocated").cookie(other.cookie()).param("branchId", b))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.customerId == " + w.cOut() + ")]").isNotEmpty());
            mvc.perform(get("/api/payments/customer").cookie(other.cookie()).param("branchId", b))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void approvalsQueueAndCreditPaymentsFollowOrderZone() throws Exception {
        World w = world();
        Session op = loginAs(uz.yuzplus.TestRoles.copy(jdbc, "T_ZR_APPROVALS", "OPERATOR", "clients.zoneOnly", "approvals.view"), w.branch());
        own(w.ownZone(), op, w.boss());
        long wh = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, 'Asosiy') RETURNING id").param("b", w.branch())
                .query(Long.class).single();
        long oIn = pendingOrder(w.branch(), wh, w.cIn(), w.boss().id());
        long oOut = pendingOrder(w.branch(), wh, w.cOut(), w.boss().id());
        // Operatorning oʻzi yaratgan buyurtma — mijozi begona zonada boʻlsa ham koʻrinadi (roʻyxatdagidek)
        long oMine = pendingOrder(w.branch(), wh, w.cOut(), op.id());
        String b = String.valueOf(w.branch());
        // Begona zona mijozining oʻtkazilgan toʻlovi va qarzi
        long acct = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", w.branch()).param("c", "ZA" + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO customer_payment (number, branch_id, customer_id, account_id, payment_date, amount, status, created_by, posted_by, posted_at)
                VALUES (:n, :b, :c, :a, CURRENT_DATE, 300.00, 'POSTED', :e, :e, now())""")
                .param("n", "MT-ZA-" + UUID.randomUUID().toString().substring(0, 8)).param("b", w.branch()).param("c", w.cOut())
                .param("a", acct).param("e", w.boss().id())
                .update();
        ledger(w.branch(), w.cOut(), "SV", "900.00");

        mvc.perform(get("/api/approvals").cookie(op.cookie()).param("branchId", b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[?(@.id == " + oIn + ")]").isNotEmpty())
                .andExpect(jsonPath("$.orders[?(@.id == " + oMine + ")]").isNotEmpty())
                .andExpect(jsonPath("$.orders[?(@.id == " + oOut + ")]").isEmpty());
        mvc.perform(get("/api/approvals/orders/" + oIn + "/credit").cookie(op.cookie())).andExpect(status().isOk());
        // Oʻzi yaratgan buyurtma koʻrinadi, lekin begona zona mijozining qarz yoshi va toʻlovlari qaytarilmaydi
        mvc.perform(get("/api/approvals/orders/" + oMine + "/credit").cookie(op.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payments.length()").value(0))
                .andExpect(jsonPath("$.months.length()").value(0))
                .andExpect(jsonPath("$.d0to30").value("0.00"));
        mvc.perform(get("/api/approvals/orders/" + oOut + "/credit").cookie(op.cookie())).andExpect(status().isNotFound());

        mvc.perform(get("/api/approvals").cookie(w.boss().cookie()).param("branchId", b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[?(@.id == " + oOut + ")]").isNotEmpty());
        mvc.perform(get("/api/approvals/orders/" + oOut + "/credit").cookie(w.boss().cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payments.length()").value(1))
                .andExpect(jsonPath("$.d0to30").value("900.00"));
    }

    private long pendingOrder(long branch, long warehouse, long customer, long by) {
        return jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status,
                    approval_level, approval_reasons, total, created_by, submitted_at)
                VALUES (:n, :b, :w, :c, CURRENT_DATE, 'DELIVERY', 'CASH', 'PENDING_APPROVAL', 'BRANCH', 'Limitdan oshadi', 100.00, :e, now())
                RETURNING id""")
                .param("n", "BY-ZR-" + UUID.randomUUID().toString().substring(0, 8))
                .param("b", branch).param("w", warehouse).param("c", customer).param("e", by)
                .query(Long.class)
                .single();
    }
}
