package uz.yuzplus.finance.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.Callable;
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

/** BQ — mijozlar qarzi, YB qarzi, kassa va bank: qoralama, tekshiruv, o'tkazish (jurnallar), bitta o'tkazilgan, parallel, ruxsatlar. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OpeningFinanceIT {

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

    private long account(long branch, String kind) {
        String code = "BQ" + UUID.randomUUID().toString().substring(0, 8);
        return jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name, account_no) VALUES (:b, :k, :c, :n, :no) RETURNING id")
                .param("b", branch)
                .param("k", kind)
                .param("c", code)
                .param("n", "Hisob " + code)
                .param("no", kind.equals("BANK") ? "2020800" + code.substring(2) : null)
                .query(Long.class)
                .single();
    }

    private org.springframework.test.web.servlet.ResultActions send(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b, Session s, String body) throws Exception {
        return mvc.perform(b.with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long id(MvcResult r) throws Exception {
        return ((Number) com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private static String doc(String kind, long branch, String lines) {
        return "{\"kind\":\"" + kind + "\",\"branchId\":" + branch + ",\"cutoffDate\":\"" + today().minusDays(1) + "\",\"lines\":[" + lines + "]}";
    }

    private java.math.BigDecimal ledger(long party, long branch, String side) {
        return jdbc.sql("SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE counterparty_id = :c AND branch_id = :b AND side = :s AND doc_type = 'BQ'")
                .param("c", party)
                .param("b", branch)
                .param("s", side)
                .query(java.math.BigDecimal.class)
                .single();
    }

    @Test
    void customerDebtDraftValidatePostOncePerBranch() throws Exception {
        long b = branch();
        long c1 = party(false);
        long c2 = party(false);
        long sup = party(true);
        Session dir = loginAs("DIRECTOR", b);

        send(post("/api/opening-finance"), dir, doc("CUSTOMER_DEBT", b, "{\"counterpartyId\":" + sup + ",\"amount\":\"100\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.fin.partyUnknown"));
        send(post("/api/opening-finance"), dir, doc("CUSTOMER_DEBT", b, "{\"counterpartyId\":" + c1 + ",\"amount\":\"0\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.fin.zero"));

        String lines = "{\"counterpartyId\":" + c1 + ",\"amount\":\"1000.50\",\"dueDate\":\"" + today().plusDays(10)
                + "\",\"docRef\":\"SV-ESKI-1\"},{\"counterpartyId\":" + c2 + ",\"amount\":\"-200\"}";
        long id = id(send(post("/api/opening-finance"), dir, doc("CUSTOMER_DEBT", b, lines))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(org.hamcrest.Matchers.startsWith("BQ-")))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.total").value("800.50"))
                .andExpect(jsonPath("$.lines[0].docRef").value("SV-ESKI-1"))
                .andReturn());
        // Qoralama jurnalga ta'sir qilmaydi
        assertThat(ledger(c1, b, "CUSTOMER")).isZero();

        send(post("/api/opening-finance/" + id + "/post"), dir, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        assertThat(ledger(c1, b, "CUSTOMER")).isEqualByComparingTo("1000.50");
        assertThat(ledger(c2, b, "CUSTOMER")).isEqualByComparingTo("-200.00");
        // Filiallar ro'yxati: mijozlar qarzi — faqat qarzdorlar (avans ayirilmaydi), xodimlar soni
        mvc.perform(get("/api/branches/stats").cookie(dir.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.branchId == " + b + ")].customerDebt").value(org.hamcrest.Matchers.hasItem("1000.50")))
                .andExpect(jsonPath("$[?(@.branchId == " + b + ")].employees").value(org.hamcrest.Matchers.hasItem(1)));
        assertThat(jdbc.sql("SELECT due_date FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'").param("c", c1)
                .query(java.sql.Date.class).single().toLocalDate()).isEqualTo(today().plusDays(10));
        // Oʻtkazilgan qarz BQ bekor qilinmaydi (teskari qarz yozuvi yoʻq — jurnal va akt sverka oʻzgarmaydi)
        send(post("/api/opening-finance/" + id + "/cancel"), dir, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.notDraft"));
        assertThat(ledger(c1, b, "CUSTOMER")).isEqualByComparingTo("1000.50");
        assertThat(jdbc.sql("SELECT count(*) FROM party_ledger WHERE doc_type = 'BQ' AND doc_id = :d").param("d", id).query(Long.class).single())
                .isEqualTo(2L);

        // O'tkazilgan hujjat o'zgarmaydi; ikkinchi BQ shu filial va turga o'tkazilmaydi
        send(put("/api/opening-finance/" + id), dir, doc("CUSTOMER_DEBT", b, lines)).andExpect(status().isConflict());
        long second = id(send(post("/api/opening-finance"), dir, doc("CUSTOMER_DEBT", b, "{\"counterpartyId\":" + c1 + ",\"amount\":\"5\"}"))
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + second + "/post"), dir, "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.fin.alreadyPosted"));
        send(post("/api/opening-finance/" + second + "/cancel"), dir, "{\"reason\":\"Takror\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        // YB qarzi — boshqa tur, alohida o'tkaziladi
        long s = id(send(post("/api/opening-finance"), dir, doc("SUPPLIER_DEBT", b, "{\"counterpartyId\":" + sup + ",\"amount\":\"300\"}"))
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + s + "/post"), dir, "{}").andExpect(status().isOk());
        assertThat(ledger(sup, b, "SUPPLIER")).isEqualByComparingTo("300.00");
        mvc.perform(get("/api/opening-finance").param("branchId", String.valueOf(b)).cookie(dir.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
    }

    /**
     * 14-ssenariy xatosi: qarz BQ jurnalga kesish sanasi bilan yoziladi (kassa BQ kabi), o'tkazilgan kun bilan emas. Akt sverka:
     * kesish oyida — BQ aylanmada, yakun = BQ; keyingi davrda — ochilish saldosi = BQ, aylanma bo'sh. Avans (manfiy) ham shunday.
     */
    @Test
    void debtOpeningUsesCutoffDateInReconAct() throws Exception {
        long b = branch();
        long c1 = party(false);
        long c2 = party(false);
        long sup = party(true);
        Session dir = loginAs("DIRECTOR", b);
        LocalDate cutoff = today().withDayOfMonth(1).minusDays(1); // o'tgan oyning oxirgi kuni (masalan 31.12)
        LocalDate monthStart = cutoff.withDayOfMonth(1);
        String head = "\",\"branchId\":" + b + ",\"cutoffDate\":\"" + cutoff + "\",\"lines\":[";
        long cd = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"CUSTOMER_DEBT" + head
                        + "{\"counterpartyId\":" + c1 + ",\"amount\":\"1000.50\",\"dueDate\":\"" + today().plusDays(5) + "\"},"
                        + "{\"counterpartyId\":" + c2 + ",\"amount\":\"-200\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + cd + "/post"), dir, "{}").andExpect(status().isOk());
        long sd = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"SUPPLIER_DEBT" + head
                        + "{\"counterpartyId\":" + sup + ",\"amount\":\"300\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + sd + "/post"), dir, "{}").andExpect(status().isOk());

        // Jurnal sanasi (Toshkent) — kesish sanasi, uchala yozuvda
        assertThat(jdbc.sql("""
                SELECT DISTINCT (occurred_at AT TIME ZONE 'Asia/Tashkent')::date FROM party_ledger
                WHERE branch_id = :b AND doc_type = 'BQ'""").param("b", b).query(java.sql.Date.class).list())
                .extracting(java.sql.Date::toLocalDate).containsExactly(cutoff);

        // Kesish oyi: ochilish 0, BQ aylanmada, yakun = BQ
        act("customers", c1, b, monthStart, cutoff, dir).andExpect(jsonPath("$.opening").value("0.00"))
                .andExpect(jsonPath("$.debitTotal").value("1000.50"))
                .andExpect(jsonPath("$.closing").value("1000.50"))
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].date").value(cutoff.toString()))
                .andExpect(jsonPath("$.lines[0].docType").value("BQ"));
        act("customers", c2, b, monthStart, cutoff, dir).andExpect(jsonPath("$.opening").value("0.00"))
                .andExpect(jsonPath("$.creditTotal").value("200.00"))
                .andExpect(jsonPath("$.closing").value("-200.00"));
        act("suppliers", sup, b, monthStart, cutoff, dir).andExpect(jsonPath("$.opening").value("0.00"))
                .andExpect(jsonPath("$.closing").value("300.00"))
                .andExpect(jsonPath("$.lines.length()").value(1));

        // Keyingi davr (kesishdan keyingi kun — bugun): BQ ochilish saldosida, aylanmada emas
        LocalDate after = cutoff.plusDays(1);
        act("customers", c1, b, after, today(), dir).andExpect(jsonPath("$.opening").value("1000.50"))
                .andExpect(jsonPath("$.debitTotal").value("0.00"))
                .andExpect(jsonPath("$.closing").value("1000.50"))
                .andExpect(jsonPath("$.lines.length()").value(0));
        act("customers", c2, b, after, today(), dir).andExpect(jsonPath("$.opening").value("-200.00"))
                .andExpect(jsonPath("$.creditTotal").value("0.00"))
                .andExpect(jsonPath("$.lines.length()").value(0));
        act("suppliers", sup, b, after, today(), dir).andExpect(jsonPath("$.opening").value("300.00"))
                .andExpect(jsonPath("$.lines.length()").value(0));

        // Kesishdan oldingi davr: BQ hali yo'q
        act("customers", c1, b, monthStart.minusMonths(1), monthStart.minusDays(1), dir).andExpect(jsonPath("$.closing").value("0.00"));
        // Muddat o'zgarmaydi (kesish sanasi faqat yozilgan sanaga ta'sir qiladi)
        assertThat(jdbc.sql("SELECT due_date FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'").param("c", c1)
                .query(java.sql.Date.class).single().toLocalDate()).isEqualTo(today().plusDays(5));
    }

    /** Davr himoyasi (1): kesish sanasigacha (shu kun ham) BQ bo'lmagan qarz yozuvi bor kontragentga qarz BQ o'tkazilmaydi. */
    @Test
    void debtOpeningRejectedWhenDocsBeforeCutoff() throws Exception {
        long b = branch();
        long c1 = party(false);
        long c2 = party(false);
        long sup = party(true);
        Session dir = loginAs("DIRECTOR", b);
        LocalDate cutoff = today().minusDays(10);
        // c1: kesish kunining o'zida sotuv; c2: kesishdan keyin (ruxsat); sup: YB tomonida emas, mijoz tomonida yozuv — e'tiborsiz
        ledgerRow(b, c1, "CUSTOMER", cutoff, "SV");
        ledgerRow(b, c2, "CUSTOMER", cutoff.plusDays(1), "SV");
        ledgerRow(b, sup, "CUSTOMER", cutoff.minusDays(3), "SV");
        String head = "\",\"branchId\":" + b + ",\"cutoffDate\":\"" + cutoff + "\",\"lines\":[";
        long bad = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"CUSTOMER_DEBT" + head
                        + "{\"counterpartyId\":" + c2 + ",\"amount\":\"50\"},{\"counterpartyId\":" + c1 + ",\"amount\":\"100\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + bad + "/post"), dir, "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.fin.docsBeforeCutoff"));
        assertThat(ledger(c1, b, "CUSTOMER")).isZero();
        assertThat(ledger(c2, b, "CUSTOMER")).isZero();
        mvc.perform(get("/api/opening-finance/" + bad).cookie(dir.cookie())).andExpect(jsonPath("$.status").value("DRAFT"));
        send(post("/api/opening-finance/" + bad + "/cancel"), dir, "{\"reason\":\"Sana\"}").andExpect(status().isOk());

        // Faqat c2 (yozuvi kesishdan keyin) — o'tadi; YB BQ: mijoz tomonidagi yozuv YB tomonini to'smaydi
        long ok = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"CUSTOMER_DEBT" + head + "{\"counterpartyId\":" + c2 + ",\"amount\":\"50\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + ok + "/post"), dir, "{}").andExpect(status().isOk());
        assertThat(ledger(c2, b, "CUSTOMER")).isEqualByComparingTo("50.00");
        long s = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"SUPPLIER_DEBT" + head + "{\"counterpartyId\":" + sup + ",\"amount\":\"70\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + s + "/post"), dir, "{}").andExpect(status().isOk());
    }

    /** Davr himoyasi (2): yuborilgan/imzolangan/farqli akt sverka davri kesish sanasini qamrasa — o'tkazilmaydi; MADE — to'smaydi. */
    @Test
    void debtOpeningRejectedWhenReconActClosed() throws Exception {
        long b = branch();
        long c1 = party(false);
        long c2 = party(false);
        long c3 = party(false);
        Session dir = loginAs("DIRECTOR", b);
        LocalDate cutoff = today().minusDays(10);
        recon(b, c1, "SIGNED", cutoff.minusDays(20), cutoff, dir.id());          // period_to = cutoff — to'sadi
        recon(b, c2, "SENT", cutoff.minusDays(20), cutoff.minusDays(1), dir.id()); // kesishdan oldin tugagan — to'smaydi
        recon(b, c3, "MADE", cutoff.minusDays(5), cutoff.plusDays(5), dir.id());   // qoralama akt — to'smaydi
        String head = "\",\"branchId\":" + b + ",\"cutoffDate\":\"" + cutoff + "\",\"lines\":[";
        long bad = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"CUSTOMER_DEBT" + head
                        + "{\"counterpartyId\":" + c1 + ",\"amount\":\"100\"},{\"counterpartyId\":" + c2 + ",\"amount\":\"100\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + bad + "/post"), dir, "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.fin.reconClosed"));
        assertThat(ledger(c1, b, "CUSTOMER")).isZero();
        assertThat(ledger(c2, b, "CUSTOMER")).isZero();
        send(post("/api/opening-finance/" + bad + "/cancel"), dir, "{\"reason\":\"Akt\"}").andExpect(status().isOk());
        long ok = id(send(post("/api/opening-finance"), dir, "{\"kind\":\"CUSTOMER_DEBT" + head
                        + "{\"counterpartyId\":" + c2 + ",\"amount\":\"100\"},{\"counterpartyId\":" + c3 + ",\"amount\":\"-40\"}]}")
                .andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-finance/" + ok + "/post"), dir, "{}").andExpect(status().isOk());
        assertThat(ledger(c3, b, "CUSTOMER")).isEqualByComparingTo("-40.00");
    }

    /** Davr himoyasi (3): sanali jurnal yozuvi kelajak kunga yozilmaydi. */
    @Test
    void recordOnRejectsFutureDate() {
        long b = branch();
        long c = party(false);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> partyLedger.recordOn(today().plusDays(1),
                        new uz.yuzplus.finance.PartyLedger.DocRef("BQ", 1L, "BQ-SINOV"), b, c, uz.yuzplus.finance.PartyLedger.Side.CUSTOMER,
                        new uz.yuzplus.shared.money.Money(new java.math.BigDecimal("5")), null, null))
                .isInstanceOf(uz.yuzplus.shared.error.YuzplusException.class);
        assertThat(ledger(c, b, "CUSTOMER")).isZero();
    }

    @Autowired
    uz.yuzplus.finance.PartyLedger partyLedger;

    private void ledgerRow(long branch, long party, String side, LocalDate day, String docType) {
        jdbc.sql("""
                INSERT INTO party_ledger (occurred_at, branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (CAST(:d AS DATE) + TIME '12:00' AT TIME ZONE 'Asia/Tashkent', :b, :c, :s, 10, :t, :i, :n)""")
                .param("d", java.sql.Date.valueOf(day))
                .param("b", branch)
                .param("c", party)
                .param("s", side)
                .param("t", docType)
                .param("i", ThreadLocalRandom.current().nextLong(1, 1_000_000_000L))
                .param("n", docType + "-SINOV-" + UUID.randomUUID().toString().substring(0, 6))
                .update();
    }

    private void recon(long branch, long party, String status, LocalDate from, LocalDate to, long employee) {
        jdbc.sql("""
                INSERT INTO reconciliation_act (number, side, counterparty_id, branch_id, period_from, period_to, closing, status, created_by)
                VALUES (:n, 'CUSTOMER', :c, :b, :f, :t, 0, :st, :e)""")
                .param("n", "AS-SINOV-" + UUID.randomUUID().toString().substring(0, 8))
                .param("c", party)
                .param("b", branch)
                .param("f", java.sql.Date.valueOf(from))
                .param("t", java.sql.Date.valueOf(to))
                .param("st", status)
                .param("e", employee)
                .update();
    }

    private org.springframework.test.web.servlet.ResultActions act(String side, long party, long branch, LocalDate from, LocalDate to, Session s)
            throws Exception {
        return mvc.perform(get("/api/debts/" + side + "/" + party + "/act").param("branchId", String.valueOf(branch))
                        .param("from", from.toString()).param("to", to.toString()).cookie(s.cookie()))
                .andExpect(status().isOk());
    }

    @Test
    void moneyPostsToCashJournalAndScope() throws Exception {
        long b = branch();
        long other = branch();
        long cash = account(b, "CASH");
        long bank = account(b, "BANK");
        long foreign = account(other, "CASH");
        Session dir = loginAs("DIRECTOR", b);

        send(post("/api/opening-finance"), dir, doc("MONEY", b, "{\"accountId\":" + cash + ",\"amount\":\"-5\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.fin.moneyNegative"));
        send(post("/api/opening-finance"), dir, doc("MONEY", b, "{\"accountId\":" + foreign + ",\"amount\":\"5\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.fin.accountUnknown"));
        send(post("/api/opening-finance"), dir, doc("MONEY", b, "{\"accountId\":" + cash + ",\"amount\":\"5\"},{\"accountId\":" + cash + ",\"amount\":\"6\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.fin.accountDuplicate"));

        Session accountant = loginAs("ACCOUNTANT", b);
        long id = id(send(post("/api/opening-finance"), accountant,
                        doc("MONEY", b, "{\"accountId\":" + cash + ",\"amount\":\"5000.25\"},{\"accountId\":" + bank + ",\"amount\":\"120000\"}"))
                .andExpect(status().isCreated()).andReturn());
        // Buxgalterda o'tkazish ruxsati yo'q; boshqa filial rahbari hujjatni ko'rmaydi
        send(post("/api/opening-finance/" + id + "/post"), accountant, "{}").andExpect(status().isForbidden());
        Session stranger = loginAs("BRANCH_MANAGER", other);
        mvc.perform(get("/api/opening-finance/" + id).cookie(stranger.cookie())).andExpect(status().isNotFound());

        send(post("/api/opening-finance/" + id + "/post"), dir, "{}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT balance FROM money_account WHERE id = :a").param("a", cash).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("5000.25");
        assertThat(jdbc.sql("SELECT balance FROM money_account WHERE id = :a").param("a", bank).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("120000.00");
        assertThat(jdbc.sql("SELECT move_date FROM money_move WHERE account_id = :a AND doc_type = 'BQ'").param("a", cash)
                .query(java.sql.Date.class).single().toLocalDate()).isEqualTo(today().minusDays(1));
    }

    @Test
    void parallelPostsOnlyOneWins() throws Exception {
        long b = branch();
        long cash = account(b, "CASH");
        Session dir = loginAs("DIRECTOR", b);
        long a = id(send(post("/api/opening-finance"), dir, doc("MONEY", b, "{\"accountId\":" + cash + ",\"amount\":\"100\"}")).andReturn());
        long c = id(send(post("/api/opening-finance"), dir, doc("MONEY", b, "{\"accountId\":" + cash + ",\"amount\":\"200\"}")).andReturn());
        var pool = uz.yuzplus.TestTenants.pool(2);
        try {
            Callable<Integer> pa = () -> send(post("/api/opening-finance/" + a + "/post"), dir, "{}").andReturn().getResponse().getStatus();
            Callable<Integer> pc = () -> send(post("/api/opening-finance/" + c + "/post"), dir, "{}").andReturn().getResponse().getStatus();
            var fa = pool.submit(pa);
            var fc = pool.submit(pc);
            assertThat(java.util.List.of(fa.get(), fc.get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdown();
        }
        java.math.BigDecimal bal = jdbc.sql("SELECT balance FROM money_account WHERE id = :a").param("a", cash).query(java.math.BigDecimal.class).single();
        assertThat(bal.compareTo(new java.math.BigDecimal("100")) == 0 || bal.compareTo(new java.math.BigDecimal("200")) == 0).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM opening_finance WHERE branch_id = :b AND status = 'POSTED'").param("b", b).query(Long.class).single())
                .isEqualTo(1);
    }
}
