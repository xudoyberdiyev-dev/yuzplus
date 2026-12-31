package uz.yuzplus.sales;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.shared.money.Money;

/**
 * TK-9: sotuv narxi partiya tannarxidan past — Direktor yoki Bosh admin tasdigʻi («Yangi imkoniyatlar» kaliti ortida). Tannarx
 * (123.45) ruxsatsiz rolga hech bir javobda chiqmaydi; sabab server tomonda majburiy; bonus partiya va oldindan tasdiqlangan narx
 * tekshirilmaydi; ikki marta yuborish — bitta natija.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class BelowCostApprovalIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String COST = "123.45";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Warehouses warehouses;

    @Autowired
    StockLedger ledger;

    @Autowired
    TransactionTemplate tx;

    private record Place(long branchId, long warehouseId, long main) {}

    @BeforeEach
    void featureOn() {
        feature(true);
    }

    @AfterEach
    void featureOff() {
        feature(false);
    }

    private void feature(boolean on) {
        jdbc.sql("INSERT INTO company_feature (key, enabled) VALUES ('new_features', :on) ON CONFLICT (key) DO UPDATE SET enabled = :on")
                .param("on", on)
                .update();
    }

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'TP sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "TP ombor " + code, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        return new Place(b, w.id(), main);
    }

    private long customer(long branchId, String limit) {
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, address) VALUES (:t, :n, true, 'Chilonzor 5') RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Dorixona " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit, payment_days) VALUES (:c, :b, :l, 15)")
                .param("c", id)
                .param("b", branchId)
                .param("l", limit == null ? null : new BigDecimal(limit))
                .update();
        return id;
    }

    private long employee() {
        return jdbc.sql("SELECT min(id) FROM employee").query(Long.class).single();
    }

    /** Mahsulot (QQS stavkasi bilan), narx va bitta partiya (tannarx, bonusmi). */
    private long product(Place p, String name, int vat, String price, boolean priceApproved, String cost, boolean bonus) {
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text, vat_rate)
                SELECT :c, :n, id, lower(:n), :v FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name)
                .param("v", vat)
                .query(Long.class)
                .single();
        setPrice(p, id, price, priceApproved);
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(id, "S-" + id, null, LocalDate.now().plusYears(2), Money.of(cost), bonus, "BQ", null);
            ledger.post(new DocRef("BQ", id, "BQ-TST-" + id), List.of(Move.in(p.main(), b, 50)));
        });
        return id;
    }

    /** Bazaviy narx; {@code approved} — narx yozuvida Direktor tannarx {@link #COST} gacha oldindan tasdiqlagan. */
    private void setPrice(Place p, long product, String price, boolean approved) {
        setPrice(p, priceDoc(p), product, price, approved ? COST : null);
    }

    private long priceDoc(Place p) {
        return jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                VALUES (:n, :b, :d, :e, 'APPROVED') RETURNING id""")
                .param("n", "NO-T-" + UUID.randomUUID().toString().substring(0, 8))
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today().minusDays(1)))
                .param("e", employee())
                .query(Long.class)
                .single();
    }

    private void setPrice(Place p, long doc, long product, String price, String approvedCost) {
        jdbc.sql("""
                INSERT INTO price (product_id, price_type_id, branch_id, effective_from, amount, price_change_id, below_cost_approved_cost)
                SELECT :p, id, :b, :d, :a, :doc, :ac FROM price_type WHERE base""")
                .param("ac", approvedCost == null ? null : new BigDecimal(approvedCost))
                .param("p", product)
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today()))
                .param("a", new BigDecimal(price))
                .param("doc", doc)
                .update();
    }

    /** Qoʻshimcha partiya — muddati yaqinroq (FEFO birinchi oladi). */
    private void batch(Place p, long product, String cost, int expiryMonths) {
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(product, "S2-" + product + "-" + cost, null, LocalDate.now().plusMonths(expiryMonths), Money.of(cost), false,
                    "BQ", null);
            ledger.post(new DocRef("BQ", b, "BQ-TS2-" + b), List.of(Move.in(p.main(), b, 50)));
        });
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "tp" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role""")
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

    private ResultActions send(MockHttpServletRequestBuilder b, Cookie session, String body) throws Exception {
        return mvc.perform(b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private static String order(Place p, long customer, long product, int qty, String discount) {
        return "{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + customer + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\","
                + "\"lines\":[{\"productId\":" + product + ",\"qty\":" + qty + (discount == null ? "" : ",\"discountPct\":" + discount) + "}]}";
    }

    private long draft(Cookie who, String body) throws Exception {
        return draft(who, body, true);
    }

    /** {@code noCost} — javobda tannarx qiymati yoʻq (narx tannarxga teng boʻlgan holatda tekshirilmaydi). */
    private long draft(Cookie who, String body, boolean noCost) throws Exception {
        MvcResult r = send(post("/api/orders"), who, body).andExpect(status().isCreated()).andReturn();
        if (noCost) {
            assertThat(r.getResponse().getContentAsString()).doesNotContain(COST);
        }
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private String body(ResultActions a) throws Exception {
        return a.andReturn().getResponse().getContentAsString();
    }

    @Test
    void belowCostNeedsReasonAndDirectorOrAdminApprovalWithoutLeakingCost() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        // QQS 12%: narx 100,00 (QQS bilan) < partiya tannarxi 123,45 (kirim narxi QQS bilan) — bir xil asosda
        long a = product(p, "TP Past", 12, "100", false, COST, false);
        long doc = draft(operator, order(p, c, a, 2, null));

        // prices.cost ruxsati yoʻq operatorga qoralama/maslahatda tannarxdan past belgisi berilmaydi — faqat yuborishda maʼlum boʻladi
        String detail = body(mvc.perform(get("/api/orders/" + doc).cookie(operator)).andExpect(status().isOk())
                .andExpect(jsonPath("$.issues[*].code", not(hasItem("order.belowCost")))));
        assertThat(detail).doesNotContain(COST);
        String advice = body(mvc.perform(get("/api/orders/" + doc + "/advice").cookie(operator)).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("READY"))
                .andExpect(jsonPath("$.belowCost").value(false)));
        assertThat(advice).doesNotContain(COST);
        // Katalog va mijoz holati ham tannarxsiz
        assertThat(body(mvc.perform(get("/api/orders/catalog?warehouseId=" + p.warehouseId() + "&customerId=" + c).cookie(operator))))
                .doesNotContain(COST);

        // Sababsiz — server rad etadi (frontendni chetlab oʻtish ham ishlamaydi)
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.belowCostReasonRequired"));
        send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"OTHER\",\"belowCostNote\":\"  \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.belowCostNoteRequired"));
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", doc).query(String.class).single()).isEqualTo("DRAFT");

        String submitted = body(send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"NEAR_EXPIRY\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("DIRECTOR")));
        assertThat(submitted).doesNotContain(COST);
        assertThat(jdbc.sql("SELECT below_cost_reason FROM sales_order WHERE id = :id").param("id", doc).query(String.class).single())
                .isEqualTo("NEAR_EXPIRY");
        assertThat(jdbc.sql("""
                SELECT new_value->>'belowCostReason' FROM audit_log WHERE action = 'order.submit' AND entity_id = :id ORDER BY id DESC LIMIT 1""")
                .param("id", String.valueOf(doc)).query(String.class).single()).isEqualTo("NEAR_EXPIRY");

        // Filial rahbari tasdiqlay olmaydi; Tasdiqlar sahifasida ham tannarx yoʻq
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        String queue = body(mvc.perform(get("/api/approvals?branchId=" + p.branchId()).cookie(manager)).andExpect(status().isOk()));
        assertThat(queue).doesNotContain(COST);
        send(post("/api/orders/" + doc + "/approve"), manager, "").andExpect(status().isForbidden());

        // Direktor: Tasdiqlar sahifasi va bosh sahifada yangi tur
        Cookie director = loginAs("DIRECTOR", null);
        mvc.perform(get("/api/approvals?branchId=" + p.branchId()).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[?(@.id == " + doc + ")].belowCost").value(true))
                .andExpect(jsonPath("$.orders[?(@.id == " + doc + ")].belowCostReason").value("NEAR_EXPIRY"))
                .andExpect(jsonPath("$.orders[?(@.id == " + doc + ")].mine").value(true));
        mvc.perform(get("/api/home/director?branchId=" + p.branchId()).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvals[?(@.kind == 'BELOW_COST')].count").value(1))
                .andExpect(jsonPath("$.approvals[?(@.kind == 'ORDER')].count").value(0));

        // Bosh admin (approvals.belowCost) tasdiqlaydi
        Cookie admin = loginAs("ADMIN", null);
        mvc.perform(get("/api/approvals?branchId=" + p.branchId()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[?(@.id == " + doc + ")].mine").value(true));
        send(post("/api/orders/" + doc + "/approve"), admin, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"));
    }

    /** Buyurtma satrida dona kasr son boʻlsa (1.5 / 2.0) — 400, qoralama yaratilmaydi (jimgina kesilmaydi). */
    @Test
    void fractionalOrderQtyIsRejected() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Kasr", 12, "100", false, COST, false);
        for (String qty : List.of("1.5", "2.0")) {
            send(post("/api/orders"), operator, order(p, c, a, 1, null).replace("\"qty\":1", "\"qty\":" + qty))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("error.request.wholeNumber"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order WHERE customer_id = :c").param("c", c).query(Long.class).single()).isZero();
    }

    @Test
    void adminCannotApproveWhenAnotherReasonNeedsDirector() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), "10");
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Limit", 12, "100", false, COST, false);
        long doc = draft(operator, order(p, c, a, 5, null));
        send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"PROMO\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalReasons[*]", hasItem(org.hamcrest.Matchers.containsString("Aksiya"))));
        assertThat(jdbc.sql("SELECT approval_level_other FROM sales_order WHERE id = :id").param("id", doc).query(String.class).single())
                .isEqualTo("DIRECTOR");
        Cookie admin = loginAs("ADMIN", null);
        send(post("/api/orders/" + doc + "/approve"), admin, "").andExpect(status().isForbidden());
        Cookie director = loginAs("DIRECTOR", null);
        send(post("/api/orders/" + doc + "/approve"), director, "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void bonusBatchPreApprovedPriceVatAndFeatureOffAreNotAsked() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        // Bonus partiya (tannarx 0) — tekshirilmaydi
        long bonus = product(p, "TP Bonus", 12, "1", false, "0", true);
        // QQSsiz mahsulot: narx 123,44 < 123,45 — past; 123,45 — teng, past emas
        long vat0low = product(p, "TP QQSsiz past", 0, "123.44", false, COST, false);
        long vat0eq = product(p, "TP QQSsiz teng", 0, "123.45", false, COST, false);
        // Direktor NO hujjatida oldindan tasdiqlagan narx — qayta soʻralmaydi; qoʻshimcha chegirma bilan — soʻraladi
        long pre = product(p, "TP Oldindan", 12, "100", true, COST, false);

        send(post("/api/orders/" + draft(operator, order(p, c, bonus, 3, null)) + "/submit"), operator, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + draft(operator, order(p, c, vat0eq, 3, null), false) + "/submit"), operator, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + draft(operator, order(p, c, vat0low, 3, null)) + "/submit"), operator, "")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("order.belowCostReasonRequired"));
        send(post("/api/orders/" + draft(operator, order(p, c, pre, 3, null)) + "/submit"), operator, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        long disc = draft(operator, order(p, c, pre, 3, "2"));
        send(post("/api/orders/" + disc + "/submit"), operator, "")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("order.belowCostReasonRequired"));
        // QQS 12% bilan teng narx — past emas
        long vat12eq = product(p, "TP QQS teng", 12, "123.45", false, COST, false);
        mvc.perform(get("/api/orders/" + draft(operator, order(p, c, vat12eq, 1, null), false)).cookie(operator))
                .andExpect(jsonPath("$.issues[*].code", not(hasItem("order.belowCost"))));

        // Kalit oʻchiq — hozirgidek (tekshiruv yoʻq)
        feature(false);
        long off = draft(operator, order(p, c, vat0low, 3, null));
        mvc.perform(get("/api/orders/" + off + "/advice").cookie(operator)).andExpect(jsonPath("$.belowCost").value(false));
        send(post("/api/orders/" + off + "/submit"), operator, "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void doubleSubmitInParallelGivesOneResult() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Parallel", 12, "100", false, COST, false);
        long doc = draft(operator, order(p, c, a, 2, null));
        var pool = uz.yuzplus.TestTenants.pool(4);
        var start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"REGULAR\"}").andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        List<Integer> codes = new ArrayList<>();
        for (var f : futures) {
            codes.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(codes.stream().filter(x -> x == 200).count()).isEqualTo(1);
        assertThat(codes).allMatch(x -> x == 200 || x == 409);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'order.submit' AND entity_id = :id").param("id", String.valueOf(doc))
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", doc).query(String.class).single())
                .isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void preApprovalIsPerPriceRowAndBoundedByApprovedCost() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Qator A", 12, "100", false, COST, false);
        long b = product(p, "TP Qator B", 12, "100", false, COST, false);
        // Bitta NO hujjati: faqat A qatori oldindan tasdiqlangan — B (shu hujjatda) tasdiqsiz oʻtmaydi
        long doc = priceDoc(p);
        setPrice(p, doc, a, "100", COST);
        setPrice(p, doc, b, "100", null);
        send(post("/api/orders/" + draft(operator, order(p, c, a, 2, null)) + "/submit"), operator, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + draft(operator, order(p, c, b, 2, null)) + "/submit"), operator, "")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("order.belowCostReasonRequired"));
        // Keyin qimmatroq partiya keldi (FEFO birinchi oladi) — tasdiqdagi chegaradan yuqori, qayta soʻraladi
        batch(p, a, "150", 6);
        send(post("/api/orders/" + draft(operator, order(p, c, a, 2, null)) + "/submit"), operator, "")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("order.belowCostReasonRequired"));
    }

    @Test
    void approveRechecksCostOnNewFefoPlan() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Qayta", 12, "200", false, COST, false);
        jdbc.sql("UPDATE product SET max_qty = 1 WHERE id = :id").param("id", a).update();
        long doc = draft(operator, order(p, c, a, 2, null));
        // Faqat Filial darajasidagi sabab (maksimal miqdor) — tannarxdan past emas
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("BRANCH"));
        // Tasdiqgacha qimmat partiya keldi — FEFO uni tanlaydi, narx 200 < 300
        batch(p, a, "300", 6);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        send(post("/api/orders/" + doc + "/approve"), manager, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.costChanged"));
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", doc).query(String.class).single())
                .isEqualTo("PENDING_APPROVAL");
    }

    private static final int LIMIT = 5;

    private ResultActions submitNew(Cookie who, Place p, long c, long product, String discount, String body) throws Exception {
        long doc = draft(who, order(p, c, product, 1, discount), false);
        return send(post("/api/orders/" + doc + "/submit"), who, body);
    }

    @Test
    void newDraftsWithDifferentDiscountsReachTheLimit() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        // Narx 200, tannarx 123,45: 38% gacha past emas, 40% dan — past
        long a = product(p, "TP Chegirma", 12, "200", false, COST, false);
        // Har safar YANGI qoralama, har xil chegirma — cheklov buyurtma emas, xodim+mahsulot boʻyicha
        for (int i = 1; i <= LIMIT; i++) {
            submitNew(operator, p, c, a, String.valueOf(i), "{\"belowCostReason\":\"PROMO\"}").andExpect(status().isOk());
        }
        // Limitdan keyin yangi qiymat — natija hisoblanmasdan rad: past (45%) va past emas (6%) bir xil javob
        // Bitta qoralama: past (45%) va past emas (6%) — javob aynan bir xil (natija hisoblanmaydi)
        long probe = draft(operator, order(p, c, a, 1, "45"), false);
        String below = body(send(post("/api/orders/" + probe + "/submit"), operator, "")
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("order.belowCostTooMany")));
        send(put("/api/orders/" + probe), operator, order(p, c, a, 1, "6")).andExpect(status().isOk());
        String notBelow = body(send(post("/api/orders/" + probe + "/submit"), operator, "")
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("order.belowCostTooMany")));
        assertThat(below).isEqualTo(notBelow);
        // Sabab oldindan berilsa ham — bir xil
        send(put("/api/orders/" + probe), operator, order(p, c, a, 1, "50")).andExpect(status().isOk());
        assertThat(body(send(post("/api/orders/" + probe + "/submit"), operator, "{\"belowCostReason\":\"PROMO\"}")
                .andExpect(status().isTooManyRequests()))).isEqualTo(below);
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", probe).query(String.class).single()).isEqualTo("DRAFT");
        assertThat(jdbc.sql("SELECT count(*) FROM below_cost_probe WHERE product_id = :p").param("p", a).query(Long.class).single())
                .isEqualTo(LIMIT);
        // Boshqa mahsulot — alohida hisob
        long other = product(p, "TP Boshqa", 12, "200", false, COST, false);
        submitNew(operator, p, c, other, "7", "").andExpect(status().isOk());
    }

    @Test
    void ordinaryAndAlreadyUsedDiscountAreNotBlockedAfterLimit() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Oddiy", 12, "200", false, COST, false);
        for (int i = 1; i <= LIMIT; i++) {
            submitNew(operator, p, c, a, String.valueOf(i), "").andExpect(status().isOk());
        }
        submitNew(operator, p, c, a, "8", "").andExpect(status().isTooManyRequests());
        // Standart chegirma (oddiy ish) va bugun ishlatilgan qiymat — cheklanmaydi
        submitNew(operator, p, c, a, null, "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        submitNew(operator, p, c, a, "0", "").andExpect(status().isOk());
        submitNew(operator, p, c, a, "3", "").andExpect(status().isOk());
        // Tannarxni koʻradigan xodim (Direktor) — cheklanmaydi
        Cookie director = loginAs("DIRECTOR", null);
        submitNew(director, p, c, a, "9", "").andExpect(status().isOk());
    }

    @Test
    void elevenLegitBelowCostOrdersAreNotLimited() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Qonuniy", 12, "100", false, COST, false);
        long b = product(p, "TP Qonuniy2", 12, "200", false, COST, false);
        for (int i = 0; i < 11; i++) {
            long doc = draft(operator, order(p, c, a, 1, null));
            send(post("/api/orders/" + doc + "/submit"), operator, "")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("order.belowCostReasonRequired"));
            send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"PROMO\"}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                    // prices.cost ruxsatisiz xodimga qator raqami/mahsulotsiz umumiy sabab
                    .andExpect(jsonPath("$.approvalReasons[*]", everyItem(not(containsString("TP Qonuniy")))))
                    .andExpect(jsonPath("$.approvalReasons[*]", hasItem("Direktor tasdigʻi kerak (tannarx).")));
            // Bir xil (kelishilgan) chegirma bilan takroriy sotuv ham — 11 marta
            long doc2 = draft(operator, order(p, c, b, 1, "45"));
            send(post("/api/orders/" + doc2 + "/submit"), operator, "{\"belowCostReason\":\"REGULAR\"}").andExpect(status().isOk());
        }
    }

    @Test
    void returningAndResubmittingWithNewDiscountsReachesTheLimit() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "TP Qayta", 12, "200", false, COST, false);
        long doc = draft(operator, order(p, c, a, 1, "45"));
        send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"PROMO\"}").andExpect(status().isOk());
        for (int i = 1; i < LIMIT; i++) {
            send(post("/api/orders/" + doc + "/return"), operator, "").andExpect(status().isOk());
            send(put("/api/orders/" + doc), operator, order(p, c, a, 1, String.valueOf(40 + i))).andExpect(status().isOk());
            send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"PROMO\"}").andExpect(status().isOk());
        }
        // Bir xil qiymatga qaytish — cheklanmaydi; yangisi — rad
        send(post("/api/orders/" + doc + "/return"), operator, "").andExpect(status().isOk());
        send(post("/api/orders/" + doc + "/submit"), operator, "{\"belowCostReason\":\"PROMO\"}").andExpect(status().isOk());
        send(post("/api/orders/" + doc + "/return"), operator, "").andExpect(status().isOk());
        send(put("/api/orders/" + doc), operator, order(p, c, a, 1, "30")).andExpect(status().isOk());
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("order.belowCostTooMany"));
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", doc).query(String.class).single()).isEqualTo("DRAFT");
    }

    /** Arzon partiya (FEFO birinchi) bilan tasdiqsiz oʻtgan buyurtma; qimmat partiya — narxdan yuqori tannarx. */
    private record TwoBatches(long order, long cheap, long expensive) {}

    private TwoBatches queuedOnCheapBatch(Place p, long c, Cookie operator) throws Exception {
        long a = product(p, "TP Partiya", 12, "200", false, "300", false);
        batch(p, a, "150", 6);
        long doc = draft(operator, order(p, c, a, 2, null), false);
        send(post("/api/orders/" + doc + "/submit"), operator, "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        long cheap = jdbc.sql("SELECT id FROM batch WHERE product_id = :p AND cost = 150").param("p", a).query(Long.class).single();
        long expensive = jdbc.sql("SELECT id FROM batch WHERE product_id = :p AND cost = 300").param("p", a).query(Long.class).single();
        return new TwoBatches(doc, cheap, expensive);
    }

    @Test
    void pickerCannotTakeBatchWhoseCostIsAboveFrozenPrice() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        TwoBatches o = queuedOnCheapBatch(p, c, operator);
        send(post("/api/orders/" + o.order() + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
        send(post("/api/orders/" + o.order() + "/pick/start"), picker, "").andExpect(status().isOk());
        long line = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o").param("o", o.order()).query(Long.class).single();
        String err = body(send(post("/api/orders/" + o.order() + "/pick/finish"), picker,
                "{\"lines\":[{\"lineId\":" + line + ",\"batchId\":" + o.expensive() + "}]}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.pickBelowCost")));
        assertThat(err).doesNotContain("300.00", "300,00", "150.00", "150,00");
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", o.order()).query(String.class).single())
                .isEqualTo("PICKING");
        // Zahiradagi (arzon) partiya — oʻtadi
        send(post("/api/orders/" + o.order() + "/pick/finish"), picker, "{\"lines\":[{\"lineId\":" + line + ",\"batchId\":" + o.cheap() + "}]}")
                .andExpect(status().isOk());
    }

    @Test
    void reReservationOnExpensiveBatchIsRejected() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        TwoBatches o = queuedOnCheapBatch(p, c, operator);
        send(post("/api/orders/" + o.order() + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
        send(post("/api/orders/" + o.order() + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o.order() + "/pick/finish"), picker, "{\"lines\":[]}").andExpect(status().isOk());
        String before = jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", o.order()).query(String.class).single();
        // Mijoz talabi oʻzgardi — arzon partiya endi mos emas, qayta zahira qimmat partiyaga tushadi
        jdbc.sql("UPDATE counterparty_branch_terms SET min_shelf_life_days = 365 WHERE counterparty_id = :c").param("c", c).update();
        send(post("/api/orders/" + o.order() + "/return-to-pick"), keeper, "{\"reason\":\"Qayta yigʻish\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.reserveBelowCost"));
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", o.order()).query(String.class).single())
                .isEqualTo(before);
    }
}
