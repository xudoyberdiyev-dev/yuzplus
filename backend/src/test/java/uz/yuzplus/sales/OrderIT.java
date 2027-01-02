package uz.yuzplus.sales;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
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
import uz.yuzplus.UniqueCodes;

/** BY: qoralama → yuborish (qoldiq, narx, min/max, kredit limiti, muddati o'tgan qarz) → tasdiq darajalari → Navbatda; bekor qilish. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OrderIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    private static final byte[] NOT_IMAGE = "<html><script>alert(1)</script>".getBytes(java.nio.charset.StandardCharsets.UTF_8);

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

    @Autowired
    OrderDispatch dispatch;

    @Autowired
    uz.yuzplus.delivery.trip.TripReminders tripReminders;

    private record Place(long branchId, long warehouseId, long main, long quarantine) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'BY sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(300_000_000L, 300_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "BY ombor " + code, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        long quarantine = w.zones().stream().filter(z -> z.type() == ZoneType.QUARANTINE).findFirst().orElseThrow().id();
        return new Place(b, w.id(), main, quarantine);
    }

    private long customer(long branchId, String limit) {
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, address) VALUES (:t, :n, true, 'Chilonzor 5') RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .param("n", "Dorixona " + UniqueCodes.hex(6))
                .query(Long.class)
                .single();
        jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, credit_limit, payment_days) VALUES (:c, :b, :l, 15)")
                .param("c", id)
                .param("b", branchId)
                .param("l", limit == null ? null : new java.math.BigDecimal(limit))
                .update();
        return id;
    }

    private long employee() {
        return jdbc.sql("SELECT min(id) FROM employee").query(Long.class).single();
    }

    /** Mahsulot, bazaviy narx va sotuvga ochiq zonada qoldiq. */
    private long product(Place p, String name, String price, int stock, Integer min, Integer max) {
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text, min_qty, max_qty)
                SELECT :c, :n, id, lower(:n), :min, :max FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", UniqueCodes.productCode())
                .param("n", name)
                .param("min", min)
                .param("max", max)
                .query(Long.class)
                .single();
        setPrice(p, id, price);
        if (stock > 0) {
            tx.executeWithoutResult(s -> {
                long b = ledger.createBatch(id, "S-" + id, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
                ledger.post(new DocRef("BQ", id, "BQ-TST-" + id), List.of(Move.in(p.main(), b, stock)));
            });
        }
        return id;
    }

    private String pdfText(String url, Cookie who) throws Exception {
        byte[] bytes = mvc.perform(get(url).cookie(who))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        try (var doc = org.apache.pdfbox.Loader.loadPDF(bytes)) {
            return new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
        }
    }

    private void setPrice(Place p, long product, String price) {
        setTypePrice(p, product, null, price);
    }

    /** Narx turidagi narx (code == null — bazaviy). */
    private void setTypePrice(Place p, long product, String typeCode, String price) {
        long doc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                VALUES (:n, :b, :d, :e, 'APPROVED') RETURNING id""")
                .param("n", "NO-T-" + UniqueCodes.hex(8))
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today().minusDays(1)))
                .param("e", employee())
                .query(Long.class)
                .single();
        jdbc.sql("""
                INSERT INTO price (product_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                SELECT :p, id, :b, :d, :a, :doc FROM price_type WHERE\s""" + (typeCode == null ? "base" : "code = '" + typeCode + "'"))
                .param("p", product)
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today()))
                .param("a", new java.math.BigDecimal(price))
                .param("doc", doc)
                .update();
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "by" + UniqueCodes.hex(8);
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

    private static long id(MvcResult r) throws Exception {
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private static String order(Place p, long customer, long[][] lines) {
        StringBuilder l = new StringBuilder();
        for (long[] x : lines) {
            l.append(l.isEmpty() ? "" : ",").append("{\"productId\":").append(x[0]).append(",\"qty\":").append(x[1]).append("}");
        }
        return "{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + customer + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\","
                + "\"lines\":[" + l + "]}";
    }

    private long draft(Cookie who, String body) throws Exception {
        return id(send(post("/api/orders"), who, body).andExpect(status().isCreated()).andReturn());
    }

    @Test
    void withinLimitGoesToQueueAndPriceIsFrozen() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), "100000");
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Aspirin", "2500.50", 50, null, null);

        MvcResult created = send(post("/api/orders"), operator, order(p, c, new long[][] {{a, 10}}))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(matchesPattern("^BY-[A-Z]{3}-\\d{6}$")))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.address").value("Chilonzor 5"))
                .andExpect(jsonPath("$.total").value("25005.00"))
                // QQS narx ichida: 25 005 × 12 / 112 = 2 679,11 (HALF_UP)
                .andExpect(jsonPath("$.vatTotal").value("2679.11"))
                .andExpect(jsonPath("$.lines[0].vatAmount").value("2679.11"))
                .andExpect(jsonPath("$.lines[0].available").value(50))
                .andExpect(jsonPath("$.credit.creditLimit").value("100000.00"))
                .andExpect(jsonPath("$.credit.limitLeft").value("100000.00"))
                .andExpect(jsonPath("$.issues.length()").value(0))
                .andReturn();
        long doc = id(created);
        // Mijoz holati — saqlanmagan buyurtma uchun ham (prototip «Buyurtma kiritish» mijoz qatori)
        mvc.perform(get("/api/orders/customer-credit").param("warehouseId", String.valueOf(p.warehouseId())).param("customerId", String.valueOf(c))
                        .cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.creditLimit").value("100000.00"))
                .andExpect(jsonPath("$.limitLeft").value("100000.00"))
                .andExpect(jsonPath("$.debt").value("0.00"))
                .andExpect(jsonPath("$.overdueDays").value(0))
                .andExpect(jsonPath("$.blocked").value(false));
        Cookie foreign = loginAs("OPERATOR", place().branchId());
        mvc.perform(get("/api/orders/customer-credit").param("warehouseId", String.valueOf(p.warehouseId())).param("customerId", String.valueOf(c))
                        .cookie(foreign))
                .andExpect(status().isBadRequest());
        // Oxirgi buyurtmalar — birinchi mahsulot nomlari bilan
        mvc.perform(get("/api/orders/previous").param("customerId", String.valueOf(c)).cookie(operator))
                .andExpect(jsonPath("$[0].products[0]").value("BY Aspirin"));
        // «Mahsulot qo'shish» katalogi: mavjud qoldiq va mijoz narxi; «Faqat bor mahsulotlar»
        long empty = product(p, "BY Aspirin bo'sh", "100", 0, null, null);
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("customerId", String.valueOf(c))
                        .param("q", "аспирин").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].available").value(50))
                .andExpect(jsonPath("$.items[0].price").value("2500.50"));
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin")
                        .param("inStockOnly", "false").cookie(operator))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[*].productId", hasItem((int) empty)));
        // Prototip `ProductPicker` filtrlari: variantlar soni bilan, «Belgilar» — nazoratdagi yo'q
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin")
                        .param("inStockOnly", "false").param("flags", "CONTROLLED").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.facets.flags.controlled").value(0))
                .andExpect(jsonPath("$.facets.manufacturers").isArray());
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin")
                        .param("inStockOnly", "false").param("manufacturerIds", "-1").cookie(operator))
                .andExpect(jsonPath("$.total").value(0));
        // S1: variantlar bitta GROUPING SETS soʻrovida — ishlab chiqaruvchi soni, «hammasi» jami, filtr bilan jami
        long mf = jdbc.sql("INSERT INTO manufacturer (name) VALUES ('BY Bayer ' || gen_random_uuid()) RETURNING id").query(Long.class).single();
        jdbc.sql("UPDATE product SET manufacturer_id = :m WHERE id = :p").param("m", mf).param("p", a).update();
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin")
                        .param("inStockOnly", "false").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.facets.manufacturers.length()").value(1))
                .andExpect(jsonPath("$.facets.manufacturers[0].id").value((int) mf))
                .andExpect(jsonPath("$.facets.manufacturers[0].count").value(1))
                .andExpect(jsonPath("$.facets.flags.controlled").value(0));
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin")
                        .param("inStockOnly", "false").param("manufacturerIds", String.valueOf(mf)).cookie(operator))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].productId").value((int) a))
                .andExpect(jsonPath("$.facets.manufacturers[0].count").value(1));
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "yoʻq-mahsulot-xyz")
                        .cookie(operator))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.facets.manufacturers.length()").value(0))
                .andExpect(jsonPath("$.facets.flags.marked").value(0));
        // U11: tanlangan mahsulotlar boʻyicha (qidiruvsiz) — qoldiq va muddat qatorlar uchun
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("inStockOnly", "false")
                        .param("productIds", String.valueOf(a), String.valueOf(empty)).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[*].productId", hasItem((int) a)));
        // Qoralamada narx o'zgarsa — ogohlantirish
        setPrice(p, a, "2600");
        mvc.perform(get("/api/orders/" + doc).cookie(operator))
                .andExpect(jsonPath("$.priceChanged").value(true))
                .andExpect(jsonPath("$.issues[*].code", hasItem("order.priceChanged")))
                .andExpect(jsonPath("$.total").value("26000.00"))
                .andExpect(jsonPath("$.vatTotal").value("2785.71"));

        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.total").value("26000.00"))
                .andExpect(jsonPath("$.lines[0].reserved[0].qty").value(10))
                .andExpect(jsonPath("$.lines[0].reserved[0].batch").value("S-" + a));
        // U5 «Kechikkanlar»: yetkazish sanasi hali kelmagan navbatdagi buyurtma kirmaydi
        mvc.perform(get("/api/orders").param("q", "by aspirin").param("customerId", String.valueOf(c)).param("overdue", "true").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", not(hasItem((int) doc))));
        // Zahira mavjud qoldiqdan ayriladi
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin").cookie(operator))
                .andExpect(jsonPath("$.items[0].available").value(40));
        // Tasdiqlangan buyurtmada narx muzlatiladi
        setPrice(p, a, "9999");
        mvc.perform(get("/api/orders/" + doc).cookie(operator))
                .andExpect(jsonPath("$.total").value("26000.00"))
                .andExpect(jsonPath("$.lines[0].price").value("2600.00"))
                .andExpect(jsonPath("$.issues.length()").value(0));
        send(put("/api/orders/" + doc), operator, order(p, c, new long[][] {{a, 1}})).andExpect(status().isConflict());
        assertThatThrownBy(() -> jdbc.sql("UPDATE sales_order_line SET qty = 1 WHERE order_id = :d").param("d", doc).update())
                .hasMessageContaining("faqat qoralamada");

        // Navbatda — Operator bekor qila olmaydi, Ombor mudiri — ha
        send(post("/api/orders/" + doc + "/cancel"), operator, "{\"reason\":\"Mijoz voz kechdi\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("order.cancelForbidden"));
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        send(post("/api/orders/" + doc + "/cancel"), keeper, "{\"reason\":\"Mijoz voz kechdi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.lines[0].reserved.length()").value(0));
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("q", "by aspirin").cookie(operator))
                .andExpect(jsonPath("$.items[0].available").value(50));
        // «Tarix» yorligʻi — audit: yaratildi → yuborildi → bekor qilindi (sababi bilan)
        mvc.perform(get("/api/orders/" + doc + "/history").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("order.create"))
                .andExpect(jsonPath("$[?(@.action == 'order.submit')]").isNotEmpty())
                .andExpect(jsonPath("$[-1].action").value("order.cancel"))
                .andExpect(jsonPath("$[-1].reason").value("Mijoz voz kechdi"));
        mvc.perform(get("/api/orders/" + doc + "/history").cookie(foreign)).andExpect(status().isNotFound());
    }

    private static String discounted(Place p, long customer, long product, int qty, String pct) {
        return "{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + customer
                + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\",\"lines\":[{\"productId\":" + product + ",\"qty\":" + qty
                + (pct == null ? "" : ",\"discountPct\":" + pct) + "}]}";
    }

    /** E7/E8: qator chegirmasi %, 5% dan katta — Filial rahbari tasdig'i, narx chegirmali muzlatiladi, standart chegirma, ruxsat. */
    @Test
    void discountUpToFivePercentSelfAboveNeedsBranchApproval() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Chegirma", "1000", 50, null, null);

        long doc = id(send(post("/api/orders"), operator, discounted(p, c, a, 10, "5"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.total").value("9500.00"))
                .andExpect(jsonPath("$.grossTotal").value("10000.00"))
                .andExpect(jsonPath("$.discountTotal").value("500.00"))
                .andExpect(jsonPath("$.lines[0].discountPct").value("5.00"))
                .andExpect(jsonPath("$.lines[0].listPrice").value("1000.00"))
                .andExpect(jsonPath("$.lines[0].currentPrice").value("950.00"))
                .andExpect(jsonPath("$.issues.length()").value(0))
                .andReturn());
        // 7,5% — tasdiqqa ketadi (Filial rahbari)
        send(put("/api/orders/" + doc), operator, discounted(p, c, a, 10, "7.5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value("9250.00"))
                .andExpect(jsonPath("$.issues[*].code", hasItem("order.discountOver")));
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("BRANCH"))
                .andExpect(jsonPath("$.total").value("9250.00"))
                .andExpect(jsonPath("$.lines[0].price").value("925.00"));
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        send(post("/api/orders/" + doc + "/approve"), manager, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"));
        // Muzlatilgan: narx turi o'zgarsa ham chegirmali narx va chegirmasiz summa saqlanadi
        setPrice(p, a, "2000");
        mvc.perform(get("/api/orders/" + doc).cookie(operator))
                .andExpect(jsonPath("$.total").value("9250.00"))
                .andExpect(jsonPath("$.grossTotal").value("10000.00"))
                .andExpect(jsonPath("$.discountTotal").value("750.00"))
                .andExpect(jsonPath("$.lines[0].price").value("925.00"))
                .andExpect(jsonPath("$.lines[0].listPrice").value("1000.00"))
                .andExpect(jsonPath("$.lines[0].discountPct").value("7.50"));

        // E8: mijozning standart chegirmasi qatorga avtomatik qo'yiladi; 2000 × (100 − 3,3) / 100 = 1934,00
        long c2 = customer(p.branchId(), null);
        jdbc.sql("UPDATE counterparty_branch_terms SET discount_pct = 3.3 WHERE counterparty_id = :c").param("c", c2).update();
        send(post("/api/orders"), operator, discounted(p, c2, a, 1, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].discountPct").value("3.30"))
                .andExpect(jsonPath("$.lines[0].currentPrice").value("1934.00"))
                .andExpect(jsonPath("$.total").value("1934.00"));
        // Noto'g'ri qiymat — 400
        send(post("/api/orders"), operator, discounted(p, c, a, 1, "100")).andExpect(status().isBadRequest());

        // orders.discount ruxsatisiz — qo'lda chegirma taqiqlanadi, standart chegirma esa qo'yiladi
        String code = "NODISC" + UniqueCodes.nextInt(1_000_000);
        long role = jdbc.sql("INSERT INTO role (code, name) VALUES (:c, :c) RETURNING id").param("c", code).query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'orders.create'), (:r, 'orders.view')")
                .param("r", role)
                .update();
        Cookie limited = loginAs(code, p.branchId());
        send(post("/api/orders"), limited, discounted(p, c, a, 1, "2"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("order.discountForbidden"));
        send(post("/api/orders"), limited, discounted(p, c2, a, 1, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].discountPct").value("3.30"));
    }

    @Test
    void creditLimitAndOverdueRequireApprovalLevels() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), "100000");
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Limit", "1000", 500, null, null);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie director = loginAs("DIRECTOR", null);

        // V1T-2(c): qoralama maslahati — limit ichida: muammo yoʻq; oshsa: sabab + kim tasdiqlaydi; holat oʻzgarmaydi
        long fine = draft(operator, order(p, c, new long[][] {{a, 50}}));
        mvc.perform(get("/api/orders/" + fine + "/advice").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("READY"))
                .andExpect(jsonPath("$.reasons.length()").value(0));
        // +10% — Filial rahbari
        long small = draft(operator, order(p, c, new long[][] {{a, 110}}));
        mvc.perform(get("/api/orders/" + small + "/advice").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVAL"))
                .andExpect(jsonPath("$.level").value("BRANCH"))
                .andExpect(jsonPath("$.approver").isNotEmpty())
                .andExpect(jsonPath("$.reasons[0]").value(containsString("Limitdan 10\u00A0000,00 soʻm oshadi")));
        mvc.perform(get("/api/orders/" + small + "/advice").cookie(director)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + small).cookie(operator)).andExpect(jsonPath("$.status").value("DRAFT"));
        send(post("/api/orders/" + small + "/submit"), operator, "")
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("BRANCH"))
                .andExpect(jsonPath("$.approvalReasons[0]").value(containsString("Limitdan 10\u00A0000,00 soʻm oshadi — Filial rahbari")));
        mvc.perform(get("/api/orders/" + small + "/advice").cookie(operator)).andExpect(status().isConflict());
        send(post("/api/orders/" + small + "/approve"), operator, "").andExpect(status().isForbidden());
        send(post("/api/orders/" + small + "/approve"), manager, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.decidedBy").value("Sinov BRANCH_MANAGER"));
        // Bildirishnomalar: tasdiq kutmoqda — Filial rahbariga (filialida); tasdiqlandi — muallifga
        assertThat(notified("order.approval", small, "BRANCH_MANAGER")).isPositive();
        assertThat(notified("order.approval", small, "OPERATOR")).isZero();
        assertThat(notified("order.approved", small, "OPERATOR")).isEqualTo(1);
        long big = draft(operator, order(p, c, new long[][] {{a, 150}}));
        send(post("/api/orders/" + big + "/submit"), operator, "").andExpect(jsonPath("$.approvalLevel").value("DIRECTOR"));
        // Ro'yxatda ⚠ belgisi (prototip): limitdan oshgan summa — faqat ochiq buyurtmada
        mvc.perform(get("/api/orders").param("customerId", "" + c).param("statuses", "PENDING_APPROVAL").cookie(manager))
                .andExpect(jsonPath("$.items[0].id").value(big))
                // boshqa ochiq buyurtma (small, navbatda 110 000) ham hisobga olinadi — yuborishdagi sabab bilan bir xil
                .andExpect(jsonPath("$.items[0].credit.overLimit").value("160000.00"))
                .andExpect(jsonPath("$.items[0].credit.blocked").value(false));
        mvc.perform(get("/api/orders").param("customerId", "" + c).param("statuses", "QUEUED").cookie(manager))
                .andExpect(jsonPath("$.items[0].id").value(small))
                .andExpect(jsonPath("$.items[0].credit").doesNotExist());
        // Sidebar nishoni: tasdiq kutayotgan buyurtmalar soni — filial doirasida
        mvc.perform(get("/api/nav/badges").cookie(manager)).andExpect(status().isOk()).andExpect(jsonPath("$.orders.count").value(1))
                .andExpect(jsonPath("$.company").isNotEmpty());
        mvc.perform(get("/api/nav/badges").param("branchId", "" + p.branchId()).cookie(director)).andExpect(jsonPath("$.orders.count").value(1));
        mvc.perform(get("/api/nav/badges").param("branchId", "" + place().branchId()).cookie(manager)).andExpect(jsonPath("$.orders.count").value(1));
        send(post("/api/orders/" + big + "/approve"), manager, "")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("order.directorOnly"));
        send(post("/api/orders/" + big + "/return"), operator, "").andExpect(jsonPath("$.status").value("DRAFT"));
        send(post("/api/orders/" + big + "/submit"), operator, "").andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        send(post("/api/orders/" + big + "/reject"), director, "{\"reason\":\"Avval qarzni yopsin\"}")
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.decisionReason").value("Avval qarzni yopsin"));
        // Direktor darajasi — Filial rahbariga yuborilmaydi; rad etildi — muallifga sabab bilan
        assertThat(notified("order.approval", big, "DIRECTOR")).isPositive();
        assertThat(notified("order.approval", big, "BRANCH_MANAGER")).isZero();
        assertThat(notified("order.rejected", big, "OPERATOR")).isEqualTo(1);

        // Muddati o'tgan qarz 40 kun — limit ichida bo'lsa ham Direktor
        long c2 = customer(p.branchId(), null);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', 5000, :d, 'SV', 1, 'SV-TST-000001')""")
                .param("b", p.branchId())
                .param("c", c2)
                .param("d", java.sql.Date.valueOf(today().minusDays(40)))
                .update();
        long od = draft(operator, order(p, c2, new long[][] {{a, 1}}));
        mvc.perform(get("/api/orders/" + od).cookie(operator))
                .andExpect(jsonPath("$.credit.debt").value("5000.00"))
                .andExpect(jsonPath("$.credit.overdue").value("5000.00"))
                .andExpect(jsonPath("$.credit.overdueDays").value(40));
        send(post("/api/orders/" + od + "/submit"), operator, "")
                .andExpect(jsonPath("$.approvalLevel").value("DIRECTOR"))
                .andExpect(jsonPath("$.approvalReasons[0]").value(containsString("40 kun")));
        send(post("/api/orders/" + od + "/approve"), director, "").andExpect(jsonPath("$.status").value("QUEUED"));
        // Qisman to'lov (FIFO) — muddati o'tgan qism kamayadi
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', -5000, 'MT', 1, 'MT-TST-000001')""")
                .param("b", p.branchId())
                .param("c", c2)
                .update();
        long od2 = draft(operator, order(p, c2, new long[][] {{a, 1}}));
        send(post("/api/orders/" + od2 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
    }

    /** Kredit limiti: hali sotuvga aylanmagan ochiq buyurtmalar ham hisobga olinadi (ketma-ket va parallel yuborish). */
    @Test
    void openOrdersCountTowardCreditLimit() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Ochiq limit", "1000", 1000, null, null);

        long c = customer(p.branchId(), "100000");
        long first = draft(operator, order(p, c, new long[][] {{a, 60}}));
        long second = draft(operator, order(p, c, new long[][] {{a, 60}}));
        send(post("/api/orders/" + first + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        mvc.perform(get("/api/orders/" + second + "/advice").cookie(operator)).andExpect(jsonPath("$.outcome").value("APPROVAL"));
        send(post("/api/orders/" + second + "/submit"), operator, "")
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalReasons[0]").value(containsString("Limitdan 20\u00A0000,00 soʻm oshadi")));
        // «Qolgan limit» ham server qoidasi bilan bir xil: 100 000 − 60 000 (navbatda) − 60 000 (tasdiqlashda)
        mvc.perform(get("/api/orders/customer-credit").param("warehouseId", String.valueOf(p.warehouseId())).param("customerId", String.valueOf(c))
                        .cookie(operator))
                .andExpect(jsonPath("$.limitLeft").value("-20000.00"));
        Cookie director = loginAs("DIRECTOR", null);
        // Kontragent kartochkasi — manfiy boʻlmaydi
        mvc.perform(get("/api/counterparties/" + c + "/summary").param("role", "CUSTOMER").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branches[0].limitLeft").value("0.00"));
        // Bekor qilingan buyurtma hisobga olinmaydi
        send(post("/api/orders/" + second + "/cancel"), operator, "{\"reason\":\"xato\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        long third = draft(operator, order(p, c, new long[][] {{a, 30}}));
        // birinchisi (60, navbatda) + 30 = 90 — limit ichida
        send(post("/api/orders/" + third + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        mvc.perform(get("/api/orders/customer-credit").param("warehouseId", String.valueOf(p.warehouseId())).param("customerId", String.valueOf(c))
                        .cookie(operator))
                .andExpect(jsonPath("$.limitLeft").value("10000.00"));
        mvc.perform(get("/api/counterparties/" + c + "/summary").param("role", "CUSTOMER").cookie(director))
                .andExpect(jsonPath("$.branches[0].limitLeft").value("10000.00"));
        // Qoralama detalida — shu buyurtmaning oʻzi «qolgan limit»dan ayrilmaydi
        long fourth = draft(operator, order(p, c, new long[][] {{a, 5}}));
        mvc.perform(get("/api/orders/" + fourth).cookie(operator)).andExpect(jsonPath("$.credit.limitLeft").value("10000.00"));

        // Parallel: ikkita 60 lik — bittasi navbatga, ikkinchisi tasdiqqa
        long c2 = customer(p.branchId(), "100000");
        long x = draft(operator, order(p, c2, new long[][] {{a, 60}}));
        long y = draft(operator, order(p, c2, new long[][] {{a, 60}}));
        var pool = uz.yuzplus.TestTenants.pool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
        for (long doc : new long[] {x, y}) {
            futures.add(pool.submit(() -> {
                start.await();
                return send(post("/api/orders/" + doc + "/submit"), operator, "").andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        for (var f : futures) {
            assertThat(f.get(60, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
        }
        pool.shutdown();
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id IN (:x, :y) ORDER BY status").param("x", x).param("y", y)
                        .query(String.class).list())
                .containsExactly("PENDING_APPROVAL", "QUEUED");
    }

    /**
     * Tasdiq kutayotgan ikki buyurtma bir-birini oshirmaydi: tasdiqlashda boshqa «Tasdiqlashda»lar hisobga olinmaydi (yuborishda — olinadi),
     * tasdiq mijoz qulfi ostida ketma-ket — parallel tasdiqda ikkinchisi birinchisini (endi navbatda) koʻradi.
     */
    @Test
    void pendingOrdersDoNotInflateEachOtherAndApprovalsAreSerialized() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie director = loginAs("DIRECTOR", null);
        long a = product(p, "BY Kutish limit", "1000", 1000, null, null);

        // x: 110 000 (limitdan 10%) — Filial rahbari; y: 50 000 — x bilan birga 60% — Direktor
        long c = customer(p.branchId(), "100000");
        long x = draft(operator, order(p, c, new long[][] {{a, 110}}));
        send(post("/api/orders/" + x + "/submit"), operator, "").andExpect(jsonPath("$.approvalLevel").value("BRANCH"));
        long y = draft(operator, order(p, c, new long[][] {{a, 50}}));
        send(post("/api/orders/" + y + "/submit"), operator, "")
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("DIRECTOR"));
        // x sababi va roʻyxatda — y (tasdiq kutmoqda) qoʻshilmaydi (issues faqat qoralamada; yuborilganda — approvalReasons)
        mvc.perform(get("/api/orders/" + x).cookie(manager))
                .andExpect(jsonPath("$.approvalReasons[0]").value(containsString("Limitdan 10\u00A0000,00 soʻm oshadi")));
        mvc.perform(get("/api/orders").param("customerId", "" + c).param("statuses", "PENDING_APPROVAL").cookie(manager))
                .andExpect(jsonPath("$.items[?(@.id == " + x + ")].credit.overLimit").value(hasItem("10000.00")));
        // Filial rahbari x ni tasdiqlay oladi (y tufayli Direktorga oshmaydi)
        send(post("/api/orders/" + x + "/approve"), manager, "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
        // y — endi navbatdagi x bilan: Direktor
        send(post("/api/orders/" + y + "/approve"), manager, "").andExpect(status().isForbidden());
        send(post("/api/orders/" + y + "/approve"), director, "").andExpect(jsonPath("$.status").value("QUEUED"));

        // Parallel tasdiq: u (105 000, 5%) va v (10 000; u bilan 15%) — ikkalasi Filial rahbari darajasida kutmoqda.
        // Keyin qarz 10 000 paydo boʻldi: alohida — ichida (≤ 20%), birga — 25% (Direktor). Bittasi oʻtadi, ikkinchisi «daraja oshdi».
        long c2 = customer(p.branchId(), "100000");
        long u = draft(operator, order(p, c2, new long[][] {{a, 105}}));
        send(post("/api/orders/" + u + "/submit"), operator, "").andExpect(jsonPath("$.approvalLevel").value("BRANCH"));
        long v = draft(operator, order(p, c2, new long[][] {{a, 10}}));
        send(post("/api/orders/" + v + "/submit"), operator, "").andExpect(jsonPath("$.approvalLevel").value("BRANCH"));
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', 10000, :d, 'SV', 1, :n)""")
                .param("b", p.branchId())
                .param("c", c2)
                .param("d", java.sql.Date.valueOf(today().plusDays(10)))
                .param("n", "SV-LIM-" + c2)
                .update();
        var pool = uz.yuzplus.TestTenants.pool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
        for (long doc : new long[] {u, v}) {
            futures.add(pool.submit(() -> {
                start.await();
                return send(post("/api/orders/" + doc + "/approve"), manager, "").andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        List<Integer> codes = new java.util.ArrayList<>();
        for (var f : futures) {
            codes.add(f.get(60, java.util.concurrent.TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id IN (:u, :v) ORDER BY status").param("u", u).param("v", v)
                        .query(String.class).list())
                .containsExactly("PENDING_APPROVAL", "QUEUED");
    }

    /** Tasdiqlashda daraja oshgan bo'lsa (masalan, muddati o'tgan qarz paydo bo'ldi) — tasdiqlovchining huquqi qayta tekshiriladi. */
    @Test
    void approvalLevelRaisedSinceSubmitNeedsHigherApprover() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie director = loginAs("DIRECTOR", null);
        long a = product(p, "BY Daraja", "1000", 50, null, 4);
        long doc = draft(operator, order(p, c, new long[][] {{a, 5}}));
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("BRANCH"));
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', 5000, :d, 'SV', 1, 'SV-TST-000002')""")
                .param("b", p.branchId())
                .param("c", c)
                .param("d", java.sql.Date.valueOf(today().minusDays(40)))
                .update();
        send(post("/api/orders/" + doc + "/approve"), manager, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.levelChanged"));
        mvc.perform(get("/api/orders/" + doc).cookie(manager)).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        send(post("/api/orders/" + doc + "/approve"), director, "").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void errorsBlockSubmitAndCancelRules() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Qoldiq", "500", 5, 2, 4);
        long noPrice = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, 'BY narxsiz', id, 'by narxsiz' FROM unit WHERE short_name = 'dona'
                RETURNING id""")
                .param("c", UniqueCodes.productCode())
                .query(Long.class)
                .single();
        Cookie other = loginAs("OPERATOR", p.branchId());

        long doc = draft(operator, order(p, c, new long[][] {{a, 6}, {noPrice, 1}}));
        mvc.perform(get("/api/orders/" + doc).cookie(operator))
                .andExpect(jsonPath("$.issues[*].code", hasItem("order.insufficient")))
                .andExpect(jsonPath("$.issues[*].code", hasItem("order.noPrice")))
                .andExpect(jsonPath("$.issues[*].code", hasItem("order.aboveMax")));
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.hasErrors"));
        // Min — yuborilmaydi; max — tasdiqqa
        send(put("/api/orders/" + doc), operator, order(p, c, new long[][] {{a, 1}})).andExpect(status().isOk());
        send(post("/api/orders/" + doc + "/submit"), operator, "").andExpect(status().isBadRequest());
        send(put("/api/orders/" + doc), operator, order(p, c, new long[][] {{a, 5}})).andExpect(status().isOk());
        send(post("/api/orders/" + doc + "/submit"), operator, "")
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.approvalLevel").value("BRANCH"));

        // Bekor qilish: boshqa operator — yo'q; muallif — ha
        send(post("/api/orders/" + doc + "/cancel"), other, "{\"reason\":\"xato\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("order.notOwner"));
        send(post("/api/orders/" + doc + "/cancel"), operator, "{\"reason\":\" \"}").andExpect(status().isBadRequest());
        send(post("/api/orders/" + doc + "/cancel"), operator, "{\"reason\":\"xato\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThatThrownBy(() -> jdbc.sql("UPDATE sales_order SET note = 'x' WHERE id = :d").param("d", doc).update())
                .hasMessageContaining("yakunlangan");

        // Bloklangan mijoz — qoralama ham yo'q; muddati o'tmagan qoldiq yo'q bo'lsa — mavjud 0
        long blocked = customer(p.branchId(), null);
        jdbc.sql("UPDATE counterparty SET blocked = true, blocked_reason = 'qarz' WHERE id = :c").param("c", blocked).update();
        send(post("/api/orders"), operator, order(p, blocked, new long[][] {{a, 1}}))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.customerBlocked"));

        // Ro'yxat va filial doirasi
        Place otherBranch = place();
        Cookie outsider = loginAs("OPERATOR", otherBranch.branchId());
        mvc.perform(get("/api/orders/" + doc).cookie(outsider)).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders").param("mine", "true").cookie(operator))
                .andExpect(jsonPath("$.items[0].number").exists())
                .andExpect(jsonPath("$.items[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.items[0].holder").value("Yakunlangan"));
        // Holat yorliqlari: «Hammasi» + 13 holat; holat filtri yorliq raqamlariga ta'sir qilmaydi
        mvc.perform(get("/api/orders").param("customerId", String.valueOf(c)).param("status", "QUEUED").cookie(operator))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.statuses.length()").value(14))
                .andExpect(jsonPath("$.statuses[0].count").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.statuses[?(@.status == 'CANCELLED')].count").value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.greaterThan(0))))
                .andExpect(jsonPath("$.statuses[?(@.status == 'QUEUED')].total").value(org.hamcrest.Matchers.contains("0.00")));
        mvc.perform(get("/api/orders/previous").param("customerId", String.valueOf(c)).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.sql("SELECT count(*) FROM stock_move WHERE batch_id IN (SELECT id FROM batch WHERE product_id = :p) AND doc_type <> 'BQ'")
                        .param("p", a).query(Long.class).single())
                .isZero();
    }

    @Autowired
    uz.yuzplus.inventory.StockReservations reservations;

    @Test
    void fefoAndParallelReservationsNeverOverbook() throws Exception {
        Place p = place();
        loginAs("OPERATOR", p.branchId());
        long prod = product(p, "BY FEFO", "100", 0, null, null);
        tx.executeWithoutResult(s -> {
            long late = ledger.createBatch(prod, "LATE", null, LocalDate.now().plusYears(3), Money.of("100"), false, "BQ", null);
            long early = ledger.createBatch(prod, "EARLY", null, LocalDate.now().plusMonths(8), Money.of("100"), false, "BQ", null);
            long expired = ledger.createBatch(prod, "OLD", null, LocalDate.now().minusDays(1), Money.of("100"), false, "BQ", null);
            long quarantined = ledger.createBatch(prod, "Q", null, LocalDate.now().plusMonths(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-FEFO"), List.of(Move.in(p.main(), late, 6), Move.in(p.main(), early, 4),
                    Move.in(p.main(), expired, 50), Move.in(p.quarantine(), quarantined, 50)));
        });
        // FEFO: avval eng yaqin muddat (EARLY 4), keyin LATE; muddati o'tgan va Karantin — yo'q
        var first = tx.execute(s -> reservations.reserve("BY", 900_001, "BY-T-1", p.warehouseId(), today(),
                List.of(new uz.yuzplus.inventory.StockReservations.Request(1, prod, 5, "BY FEFO"))));
        assertThat(first).extracting(a -> a.batchNumber() + ":" + a.qty()).containsExactly("EARLY:4", "LATE:1");

        // Qolgan 5 dona — 6 ta parallel so'rov (har biri 2): aniq 2 tasi muvaffaqiyatli
        var pool = uz.yuzplus.TestTenants.pool(6);
        var start = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            long doc = 900_100 + i;
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    tx.executeWithoutResult(s -> reservations.reserve("BY", doc, "BY-T-" + doc, p.warehouseId(), today(),
                            List.of(new uz.yuzplus.inventory.StockReservations.Request(doc, prod, 2, "BY FEFO"))));
                    ok.incrementAndGet();
                } catch (uz.yuzplus.shared.error.YuzplusException e) {
                    // yetmadi
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT sum(qty) FROM stock_reservation WHERE product_id = :p AND status = 'ACTIVE'").param("p", prod)
                        .query(Long.class).single())
                .isEqualTo(9);
        Integer released = tx.execute(s -> reservations.release("BY", 900_001));
        assertThat(released).isEqualTo(2);
    }

    private long zoneOf(long warehouseId, String type) {
        return jdbc.sql("SELECT id FROM zone WHERE warehouse_id = :w AND type = :t").param("w", warehouseId).param("t", type).query(Long.class).single();
    }

    private long qtyIn(long zone, long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE zone_id = :z AND product_id = :p")
                .param("z", zone).param("p", product).query(Long.class).single();
    }

    @Test
    void timePickFinishMovesToShippingAndCancelReturns() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long prod = product(p, "BY Yig'ish", "1000", 0, null, null);
        long[] batches = new long[2];
        tx.executeWithoutResult(s -> {
            batches[0] = ledger.createBatch(prod, "Y-EARLY", null, LocalDate.now().plusMonths(6), Money.of("100"), false, "BQ", null);
            batches[1] = ledger.createBatch(prod, "Y-LATE", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-Y"), List.of(Move.in(p.main(), batches[0], 10), Move.in(p.main(), batches[1], 10)));
        });
        long shipping = zoneOf(p.warehouseId(), "SHIPPING");
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());

        long o1 = draft(operator, order(p, c, new long[][] {{prod, 4}}));
        send(post("/api/orders/" + o1 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        long o2 = draft(operator, order(p, c, new long[][] {{prod, 3}}));
        send(post("/api/orders/" + o2 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));

        // Vaqt berilmagan — boshlab bo'lmaydi; vaqt — faqat Ombor mudiri
        send(post("/api/orders/" + o1 + "/pick/start"), picker, "").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.noTime"));
        send(post("/api/orders/" + o1 + "/time"), picker, "{\"pickMinutes\":15}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o1 + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(jsonPath("$.pickMinutes").value(15));
        send(post("/api/orders/" + o2 + "/time"), keeper, "{\"pickMinutes\":10}").andExpect(status().isOk());
        mvc.perform(get("/api/orders/pick-queue").cookie(picker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) o1)))
                .andExpect(jsonPath("$[0].deliveryType").isNotEmpty());

        // Bitta faol yig'ish
        send(post("/api/orders/" + o1 + "/pick/start"), picker, "").andExpect(jsonPath("$.status").value("PICKING"));
        send(post("/api/orders/" + o2 + "/pick/start"), picker, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.pickerBusy"));
        Cookie otherPicker = loginAs("PICKER", p.branchId());
        send(post("/api/orders/" + o1 + "/pick/finish"), otherPicker, "{}").andExpect(status().isForbidden());

        // «Ha, shundan oldim» — FEFO zahira (Y-EARLY) Jo'natish zonasiga
        // E1: markirovkasiz buyurtma ham Markirovkachiga o'tadi
        send(post("/api/orders/" + o1 + "/pick/finish"), picker, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("MARKING"))
                .andExpect(jsonPath("$.fefoDeviation").value(false));
        // «Bugun yakunlanganlar» — faqat o'zi yig'ganlari
        mvc.perform(get("/api/orders/pick-done-today").cookie(picker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(o1))
                .andExpect(jsonPath("$[0].status").value("MARKING"))
                .andExpect(jsonPath("$[0].onTime").value(true))
                .andExpect(jsonPath("$[0].issues").value(0));
        mvc.perform(get("/api/orders/pick-done-today").cookie(otherPicker)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/orders/pick-done-today").cookie(keeper)).andExpect(status().isForbidden());
        // TZ5-3: yigʻuvchi paneli bitta soʻrovda — navbat + bugun yakunlanganlar (alohida endpointlar bilan bir xil)
        mvc.perform(get("/api/orders/pick-panel").cookie(picker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.doneToday.length()").value(1))
                .andExpect(jsonPath("$.doneToday[0].id").value(o1))
                .andExpect(jsonPath("$.queue[*].id", hasItem((int) o2)));
        mvc.perform(get("/api/orders/pick-panel").cookie(keeper)).andExpect(status().isForbidden());
        assertThat(qtyIn(shipping, prod)).isEqualTo(4);
        assertThat(qtyIn(p.main(), prod)).isEqualTo(16);
        assertThat(jdbc.sql("SELECT string_agg(status, ',') FROM stock_reservation WHERE doc_type = 'BY' AND doc_id = :o").param("o", o1)
                        .query(String.class).single())
                .isEqualTo("CONSUMED");

        // «Boshqa partiyadan oldim» — Y-LATE; ogohlantirish belgisi
        send(post("/api/orders/" + o2 + "/pick/start"), picker, "").andExpect(status().isOk());
        long line2 = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o").param("o", o2).query(Long.class).single();
        // Partiyalar ro'yxati (stock.view siz): FEFO tartibi, o'z zahirasi bo'sh qoldiqqa qo'shiladi; faqat o'z yig'ishi
        mvc.perform(get("/api/orders/" + o2 + "/pick/lines/" + line2 + "/batches").cookie(picker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].number").value("Y-EARLY"))
                .andExpect(jsonPath("$[0].free").value(6))
                .andExpect(jsonPath("$[0].reserved").value(3))
                .andExpect(jsonPath("$[1].number").value("Y-LATE"))
                .andExpect(jsonPath("$[1].free").value(10))
                .andExpect(jsonPath("$[1].reserved").value(0))
                .andExpect(jsonPath("$[0].cost").doesNotExist());
        mvc.perform(get("/api/orders/" + o2 + "/pick/lines/" + line2 + "/batches").cookie(otherPicker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o2 + "/pick/lines/" + line2 + "/batches").cookie(keeper)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o1 + "/pick/lines/" + line2 + "/batches").cookie(picker)).andExpect(status().isConflict());
        send(post("/api/orders/" + o2 + "/pick/finish"), picker, "{\"lines\":[{\"lineId\":" + line2 + ",\"batchId\":" + batches[1] + "}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fefoDeviation").value(true));
        assertThat(qtyIn(shipping, prod)).isEqualTo(7);
        assertThat(jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE batch_id = :b AND zone_id = :z").param("b", batches[1])
                        .param("z", p.main()).query(Long.class).single())
                .isEqualTo(7);

        // Hisobdan o'tkazish: avval Markirovkachi tasdig'i (E1), keyin barcha qatorlar va joylar soni
        send(post("/api/orders/" + o2 + "/check"), keeper, "{\"checkedLines\":[" + line2 + "],\"places\":2}").andExpect(status().isConflict());
        passMarking(p.branchId(), o2);
        send(post("/api/orders/" + o2 + "/check"), keeper, "{\"checkedLines\":[],\"places\":2}").andExpect(status().isBadRequest());
        send(post("/api/orders/" + o2 + "/check"), picker, "{\"checkedLines\":[" + line2 + "],\"places\":2}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o2 + "/check"), keeper, "{\"checkedLines\":[" + line2 + "],\"places\":2}")
                .andExpect(jsonPath("$.status").value("DOCUMENTING"))
                .andExpect(jsonPath("$.places").value(2));

        // Yig'ishga qaytarish: tovar joyiga, zahira qayta; qayta yig'ilgach bekor qilinsa — sof miqdor qaytadi
        send(post("/api/orders/" + o1 + "/return-to-pick"), keeper, "{\"reason\":\"Partiya aralashgan\"}")
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.lines[0].reserved[0].qty").value(4))
                // Qaytarilgan tovar yig'ilgandan ayiriladi
                .andExpect(jsonPath("$.lines[0].picked").value(0))
                .andExpect(jsonPath("$.pickMinutes").value(15));
        assertThat(qtyIn(shipping, prod)).isEqualTo(3);
        assertThat(qtyIn(p.main(), prod)).isEqualTo(17);
        send(post("/api/orders/" + o1 + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o1 + "/pick/finish"), picker, "{}")
                .andExpect(jsonPath("$.status").value("MARKING"))
                .andExpect(jsonPath("$.lines[0].picked").value(4));
        assertThat(qtyIn(shipping, prod)).isEqualTo(7);
        send(post("/api/orders/" + o1 + "/cancel"), keeper, "{\"reason\":\"Mijoz voz kechdi\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(qtyIn(shipping, prod)).isEqualTo(3);
        assertThat(qtyIn(p.main(), prod)).isEqualTo(17);
    }

    @Test
    void markingModuleOffSkipsMarkingStageAndClosesMarkingApi() throws Exception {
        // KS1-2: «Markirovka» moduli oʻchiq — yigʻishdan keyin darhol «Hisobdan oʻtkazish», markirovka API’si 403 module.off
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Modulsiz", "1000", 5, null, null);
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        long o = draft(operator, order(p, c, new long[][] {{a, 2}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'mod_marking'").update();
        try {
            mvc.perform(get("/api/marking/queue").cookie(marker))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("module.off"));
            mvc.perform(get("/api/reserve-codes").cookie(keeper)).andExpect(status().isForbidden());
            send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("CHECKING"));
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'mod_marking'").update();
        }
        mvc.perform(get("/api/marking/queue").cookie(marker)).andExpect(status().isOk());
    }

    @Test
    void returnToPickSelectedLinesOnly() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Qator A", "1000", 5, null, null);
        long b = product(p, "BY Qator B", "1000", 5, null, null);
        long shipping = zoneOf(p.warehouseId(), "SHIPPING");
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long o = draft(operator, order(p, c, new long[][] {{a, 2}, {b, 3}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        passMarking(p.branchId(), o);
        long lineA = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o AND product_id = :p").param("o", o).param("p", a)
                .query(Long.class).single();
        long lineB = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o AND product_id = :p").param("o", o).param("p", b)
                .query(Long.class).single();

        // Boshqa buyurtma qatori — rad etiladi
        send(post("/api/orders/" + o + "/return-to-pick"), keeper, "{\"reason\":\"B singan\",\"lineIds\":[999999999]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.lineUnknown"));
        // Faqat B qatori: B tovari joyiga, zahira faqat B ga; A Jo'natish zonasida qoladi (SPEC 188)
        send(post("/api/orders/" + o + "/return-to-pick"), keeper, "{\"reason\":\"B singan\",\"lineIds\":[" + lineB + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.repickLineIds.length()").value(1))
                .andExpect(jsonPath("$.repickLineIds[0]").value(lineB));
        assertThat(qtyIn(shipping, a)).isEqualTo(2);
        assertThat(qtyIn(shipping, b)).isZero();
        assertThat(qtyIn(p.main(), b)).isEqualTo(5);
        assertThat(jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_reservation WHERE doc_type = 'BY' AND doc_id = :o AND status = 'ACTIVE' "
                        + "AND doc_line_id = :l").param("o", o).param("l", lineB).query(Long.class).single())
                .isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM stock_reservation WHERE doc_type = 'BY' AND doc_id = :o AND status = 'ACTIVE' AND doc_line_id = :l")
                        .param("o", o).param("l", lineA).query(Long.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT line_id FROM sales_order_pick_return WHERE order_id = :o").param("o", o).query(Long.class).list())
                .containsOnly(lineB);
        // Navbat kartasi: faqat qayta yig'iladigan qator; mijozning amaldagi shartnomasi (SPEC 213)
        jdbc.sql("INSERT INTO counterparty_contract (counterparty_id, branch_id, number, valid_until) VALUES (:c, :b, 'SH-OLD', :old)")
                .param("c", c).param("b", p.branchId()).param("old", java.sql.Date.valueOf(LocalDate.now().minusDays(1))).update();
        jdbc.sql("INSERT INTO counterparty_contract (counterparty_id, branch_id, number, signed_on) VALUES (:c, :b, 'SH-2026/7', :d)")
                .param("c", c).param("b", p.branchId()).param("d", java.sql.Date.valueOf(LocalDate.now().minusMonths(1))).update();
        mvc.perform(get("/api/orders/pick-queue").cookie(picker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + o + ")].lines").value(1))
                .andExpect(jsonPath("$[?(@.id == " + o + ")].totalQty").value(3))
                .andExpect(jsonPath("$[?(@.id == " + o + ")].contract").value("SH-2026/7"));

        // Qayta yig'ish — faqat B; A ikki marta olinmaydi
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        // Qayta tasdiq — faqat B (A tasdig'i saqlanadi, B niki yopilgan)
        assertThat(jdbc.sql("SELECT line_id FROM sales_order_mark_confirm WHERE order_id = :o AND active").param("o", o).query(Long.class).list())
                .containsOnly(lineA);
        passMarking(p.branchId(), o);
        assertThat(qtyIn(shipping, a)).isEqualTo(2);
        assertThat(qtyIn(shipping, b)).isEqualTo(3);
        assertThat(qtyIn(p.main(), a)).isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_pick WHERE order_id = :o AND line_id = :l").param("o", o).param("l", lineA)
                        .query(Long.class).single())
                .isEqualTo(1);
        send(post("/api/orders/" + o + "/check"), keeper, "{\"checkedLines\":[" + lineA + "," + lineB + "],\"places\":1}")
                .andExpect(jsonPath("$.status").value("DOCUMENTING"))
                .andExpect(jsonPath("$.repickLineIds.length()").value(0));
    }

    /**
     * V1T-3: «Markirovka majburiy» belgisi harakatdan keyin — faqat products.flagsOverride (Direktor), sabab majburiy, audit;
     * markirovka…hujjatlashtirishdagi buyurtma boʻlsa — rad; yangi qiymat faqat hali markirovkaga yetmagan buyurtmaga taʼsir qiladi.
     */
    @Test
    void markingFlagOverrideAffectsOnlyOrdersBeforeMarking() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie director = loginAs("DIRECTOR", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        long a = product(p, "BY Belgi A", "1000", 20, null, null);
        long b = product(p, "BY Belgi B", "1000", 20, null, null);
        jdbc.sql("UPDATE product SET marked = true WHERE id = :id").param("id", b).update();

        long o1 = draft(operator, order(p, c, new long[][] {{a, 2}}));
        send(post("/api/orders/" + o1 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        mvc.perform(get("/api/products/" + a + "/flags-check").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMovements").value(true))
                .andExpect(jsonPath("$.stockQty").value(20))
                .andExpect(jsonPath("$.activeOrders").value(0));
        mvc.perform(get("/api/products/" + a + "/flags-check").cookie(keeper)).andExpect(status().isForbidden());
        send(put("/api/products/" + a + "/flags"), keeper, "{\"marked\":true,\"controlled\":false,\"reason\":\"x\"}")
                .andExpect(status().isForbidden());
        send(put("/api/products/" + a + "/flags"), director, "{\"marked\":true,\"controlled\":false,\"reason\":\" \"}")
                .andExpect(status().isBadRequest());
        // Navbatdagi (markirovkaga yetmagan) buyurtma bor — ruxsat etiladi
        send(put("/api/products/" + a + "/flags"), director, "{\"marked\":true,\"controlled\":true,\"reason\":\"Egasi: markirovka majburiy boʻldi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.marked").value(true))
                .andExpect(jsonPath("$.controlled").value(true));
        assertThat(jdbc.sql("""
                        SELECT new_value->>'reason' FROM audit_log WHERE action = 'product.flagsOverride' AND entity_id = :id ORDER BY id DESC LIMIT 1""")
                        .param("id", String.valueOf(a)).query(String.class).single())
                .isEqualTo("Egasi: markirovka majburiy boʻldi");

        // o1 markirovkaga yetdi — qator endi markirovkali (tasdiq bilan oʻtkazib boʻlmaydi, kod skanerlanadi)
        send(post("/api/orders/" + o1 + "/time"), keeper, "{\"pickMinutes\":15,\"markMinutes\":5}").andExpect(status().isOk());
        send(post("/api/orders/" + o1 + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o1 + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        long line1 = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o").param("o", o1).query(Long.class).single();
        send(post("/api/marking/orders/" + o1 + "/start"), marker, "").andExpect(status().isOk());
        send(post("/api/marking/orders/" + o1 + "/confirm"), marker, "{\"lineIds\":[" + line1 + "]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("marking.confirmMarkedLine"));
        // Markirovka bosqichida shu mahsulotli buyurtma bor — belgini qaytarish rad etiladi
        String n1 = jdbc.sql("SELECT number FROM sales_order WHERE id = :id").param("id", o1).query(String.class).single();
        mvc.perform(get("/api/products/" + a + "/flags-check").cookie(director))
                .andExpect(jsonPath("$.activeOrders").value(1))
                .andExpect(jsonPath("$.activeOrderNumbers[0]").value(n1));
        send(put("/api/products/" + a + "/flags"), director, "{\"marked\":false,\"controlled\":true,\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("product.flagsActiveOrders"));

        // B: markirovkali edi → oʻchirildi; keyingi buyurtmada qator tasdiq bilan oʻtadi
        send(put("/api/products/" + b + "/flags"), director, "{\"marked\":false,\"controlled\":false,\"reason\":\"Markirovkadan chiqarildi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.marked").value(false));
        long o2 = draft(operator, order(p, c, new long[][] {{b, 3}}));
        send(post("/api/orders/" + o2 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o2 + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
        send(post("/api/orders/" + o2 + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o2 + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        passMarking(p.branchId(), o2);
        // Birlik va qadoq soni qulfda qoladi (oddiy tahrir harakatdan keyin rad etiladi — mavjud qoida)
        assertThat(jdbc.sql("SELECT marked FROM product WHERE id = :id").param("id", b).query(Boolean.class).single()).isFalse();
    }

    /** V1T-4: ommaviy hisobdan oʻtkazish — har biri alohida, biri yiqilsa qolganlari oʻtadi; ≤ 50; ruxsat orders.check (Ombor mudiri, Direktor). */
    @Test
    void bulkCheckEachSeparately() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Ommaviy A", "1000", 20, null, null);
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie director = loginAs("DIRECTOR", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long[] os = new long[3];
        for (int i = 0; i < 3; i++) {
            os[i] = draft(operator, order(p, c, new long[][] {{a, 1 + i}}));
            send(post("/api/orders/" + os[i] + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        }
        for (int i = 0; i < 2; i++) {
            send(post("/api/orders/" + os[i] + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
            send(post("/api/orders/" + os[i] + "/pick/start"), picker, "").andExpect(status().isOk());
            send(post("/api/orders/" + os[i] + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
            passMarking(p.branchId(), os[i]);
        }
        // Monitor kartasida summa va joylar (tasdiq oynasidagi «jami summa» uchun)
        mvc.perform(get("/api/orders/monitor").param("branchId", "" + p.branchId()).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards[?(@.id == " + os[0] + ")].status").value("CHECKING"))
                .andExpect(jsonPath("$.cards[?(@.id == " + os[0] + ")].total").exists());

        String body = "{\"items\":[{\"id\":" + os[0] + ",\"places\":2},{\"id\":" + os[2] + ",\"places\":1},{\"id\":" + os[1] + ",\"places\":3}]}";
        send(post("/api/orders/check-bulk"), picker, body).andExpect(status().isForbidden());
        send(post("/api/orders/check-bulk"), keeper, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].ok").value(true))
                .andExpect(jsonPath("$[1].ok").value(false))
                .andExpect(jsonPath("$[1].code").value("order.badStatus"))
                .andExpect(jsonPath("$[1].message").isNotEmpty())
                .andExpect(jsonPath("$[2].ok").value(true));
        assertThat(jdbc.sql("SELECT status || ':' || coalesce(places, 0) FROM sales_order WHERE id IN (:ids) ORDER BY id")
                        .param("ids", List.of(os[0], os[1], os[2])).query(String.class).list())
                .containsExactly("DOCUMENTING:2", "DOCUMENTING:3", "QUEUED:0");
        // Direktor: takror — hammasi «oʻtmadi» (holat oʻzgargan), hech narsa buzilmaydi
        send(post("/api/orders/check-bulk"), director, "{\"items\":[{\"id\":" + os[0] + ",\"places\":5}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ok").value(false))
                .andExpect(jsonPath("$[0].number").isNotEmpty());
        assertThat(jdbc.sql("SELECT places FROM sales_order WHERE id = :id").param("id", os[0]).query(Integer.class).single()).isEqualTo(2);
        // Takror id va > 50 — rad
        send(post("/api/orders/check-bulk"), keeper, "{\"items\":[{\"id\":" + os[2] + ",\"places\":1},{\"id\":" + os[2] + ",\"places\":1}]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.bulkDuplicate"));
        StringBuilder many = new StringBuilder("{\"items\":[");
        for (int i = 0; i < 51; i++) {
            many.append(i == 0 ? "" : ",").append("{\"id\":").append(1_000_000 + i).append(",\"places\":1}");
        }
        send(post("/api/orders/check-bulk"), keeper, many.append("]}").toString()).andExpect(status().isBadRequest());
    }

    /** Tasodifiy EAN-13 (to'g'ri nazorat raqami bilan) → GTIN-14. */
    private static String ean13() {
        StringBuilder b = new StringBuilder("478");
        for (int i = 0; i < 9; i++) {
            b.append(ThreadLocalRandom.current().nextInt(10));
        }
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            int d = b.charAt(i) - '0';
            sum += i % 2 == 0 ? d : d * 3;
        }
        return b.append((10 - sum % 10) % 10).toString();
    }

    private static String mark(String ean, String serial, String batch, String kind) {
        return "{\"code\":\"(01)0" + ean + "(21)" + serial + "(17)300531(10)" + batch + "(91)" + kind + "\"}";
    }

    /** Markirovkali buyurtma: yig'ilgan, «Markirovkada». */
    private long markedOrder(Place p, long c, long prod, int qty, Cookie operator, Cookie keeper, Cookie picker) throws Exception {
        long o = draft(operator, order(p, c, new long[][] {{prod, qty}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":10}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.markTimeRequired"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":10,\"markMinutes\":5}").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        return o;
    }

    /**
     * V1Y-3 (K3): rahbar uchun panellar kuzatuvi — faqat koʻrish (panels.monitor). Filial rahbari oʻz filialini koʻradi, boshqa
     * filial rahbari — yoʻq; Direktor tanlangan filial boʻyicha; Markirovkachi / Operator / Yigʻuvchi — 403.
     */
    @Test
    void panelMonitorForManagersOnly() throws Exception {
        Place p = place();
        Place other = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie otherManager = loginAs("BRANCH_MANAGER", other.branchId());
        Cookie director = loginAs("DIRECTOR", null);
        long prod = product(p, "V1Y3 Kuzatuv", "1000", 0, null, null);
        jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", prod).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-V1Y3", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-V1Y3"), List.of(Move.in(p.main(), b, 50)));
        });
        long marking = markedOrder(p, c, prod, 1, operator, keeper, picker);
        long picking = draft(operator, order(p, c, new long[][] {{prod, 1}}));
        send(post("/api/orders/" + picking + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + picking + "/time"), keeper, "{\"pickMinutes\":10,\"markMinutes\":5}").andExpect(status().isOk());
        send(post("/api/orders/" + picking + "/pick/start"), picker, "").andExpect(status().isOk());
        long waiting = draft(operator, order(p, c, new long[][] {{prod, 1}}));
        send(post("/api/orders/" + waiting + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + waiting + "/time"), keeper, "{\"pickMinutes\":10,\"markMinutes\":5}").andExpect(status().isOk());

        // Yigʻish: navbat, jarayondagi va xodim (faol ishi bilan)
        mvc.perform(get("/api/orders/pick-monitor").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waiting[*].id", hasItem((int) waiting)))
                .andExpect(jsonPath("$.inProgress[*].id", hasItem((int) picking)))
                .andExpect(jsonPath("$.inProgress[*].id", not(hasItem((int) waiting))))
                .andExpect(jsonPath("$.staff[*].orderId", hasItem((int) picking)));
        // Markirovka: boshlanmagan — navbatda; boshlangach — jarayonda, xodimda faol ish
        mvc.perform(get("/api/marking/monitor").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waiting[*].id", hasItem((int) marking)))
                .andExpect(jsonPath("$.inProgress.length()").value(0))
                .andExpect(jsonPath("$.staff.length()", org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
        send(post("/api/marking/orders/" + marking + "/start"), marker, "").andExpect(status().isOk());
        mvc.perform(get("/api/marking/monitor").cookie(manager))
                .andExpect(jsonPath("$.waiting.length()").value(0))
                .andExpect(jsonPath("$.inProgress[0].id").value(marking))
                .andExpect(jsonPath("$.staff[0].orderId").value(marking))
                .andExpect(jsonPath("$.staff[0].since").isNotEmpty());
        // Haydovchilar: faqat koʻrish, chegara — mavjud sozlama
        mvc.perform(get("/api/trips/monitor").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.returnWaitHours").value(4))
                .andExpect(jsonPath("$.trips").isArray());

        // Boshqa filial rahbari — bu filial maʼlumoti koʻrinmaydi (branchId bilan ham)
        mvc.perform(get("/api/orders/pick-monitor").cookie(otherManager))
                .andExpect(jsonPath("$.waiting.length()").value(0))
                .andExpect(jsonPath("$.inProgress.length()").value(0))
                .andExpect(jsonPath("$.staff[*].orderId", not(hasItem((int) picking))));
        mvc.perform(get("/api/marking/monitor").param("branchId", String.valueOf(p.branchId())).cookie(otherManager))
                .andExpect(jsonPath("$.inProgress.length()").value(0))
                .andExpect(jsonPath("$.staff[*].orderId", not(hasItem((int) marking))));
        // Direktor — tanlangan filial boʻyicha
        mvc.perform(get("/api/orders/pick-monitor").param("branchId", String.valueOf(p.branchId())).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inProgress[*].id", hasItem((int) picking)));
        mvc.perform(get("/api/orders/pick-monitor").param("branchId", String.valueOf(other.branchId())).cookie(director))
                .andExpect(jsonPath("$.inProgress.length()").value(0));

        // Panel xodimlari va operator — ruxsat yoʻq
        for (Cookie who : List.of(marker, operator, picker)) {
            mvc.perform(get("/api/marking/monitor").cookie(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/orders/pick-monitor").cookie(who)).andExpect(status().isForbidden());
            mvc.perform(get("/api/trips/monitor").cookie(who)).andExpect(status().isForbidden());
        }
    }

    /**
     * Q12-1 (egasi 12.12.2026): markirovkachida qatʼiy navbat (sozlama, standart yoqilgan) — oʻzi tanlab boshlay olmaydi, «Keyingisi»
     * eng eskini beradi; Ombor mudiri navbatsiz beradi (sabab bilan); parallel «Keyingisi» bir buyurtmani ikki marta bermaydi;
     * sozlama oʻchirilsa — avvalgi roʻyxatdan tanlash.
     */
    @Test
    void markerStrictQueueNextAssignAndParallel() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie markerA = loginAs("MARKER", p.branchId());
        Cookie markerB = loginAs("MARKER", p.branchId());
        Cookie markerC = loginAs("MARKER", p.branchId());
        long markerBId = jdbc.sql("""
                SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = 'MARKER' AND e.branch_id = :b ORDER BY e.id OFFSET 1 LIMIT 1""")
                .param("b", p.branchId()).query(Long.class).single();
        long prod = product(p, "Q12 Markirovka", "1000", 0, null, null);
        jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", prod).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-Q12", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-Q12"), List.of(Move.in(p.main(), b, 50)));
        });
        long o1 = markedOrder(p, c, prod, 1, operator, keeper, picker);
        long o2 = markedOrder(p, c, prod, 1, operator, keeper, picker);
        jdbc.sql("UPDATE sales_order SET status_changed_at = now() - interval '1 hour' WHERE id = :o").param("o", o1).update();

        mvc.perform(get("/api/marking/mode").cookie(markerA))
                .andExpect(jsonPath("$.strict").value(true))
                .andExpect(jsonPath("$.waiting").value(2));
        // TZ5-3: markirovkachi paneli bitta soʻrovda — faol ish yoʻq (null), navbat va rejim
        mvc.perform(get("/api/marking/panel").cookie(markerA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mine").doesNotExist())
                .andExpect(jsonPath("$.mode.strict").value(true))
                .andExpect(jsonPath("$.mode.waiting").value(2))
                .andExpect(jsonPath("$.queue[*].id", hasItem((int) o1)));
        mvc.perform(get("/api/marking/panel").cookie(operator)).andExpect(status().isForbidden());
        send(post("/api/marking/orders/" + o2 + "/start"), markerA, "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("queue.notNext"));
        // Navbatsiz berish — faqat orders.outOfQueue (Ombor mudiri), sabab majburiy
        send(post("/api/marking/orders/" + o2 + "/assign"), markerA, "{\"markerId\":" + markerBId + ",\"reason\":\"Tez\"}")
                .andExpect(status().isForbidden());
        send(post("/api/marking/orders/" + o2 + "/assign"), keeper, "{\"markerId\":" + markerBId + ",\"reason\":\" \"}")
                .andExpect(status().isBadRequest());
        send(post("/api/marking/orders/" + o2 + "/assign"), keeper, "{\"markerId\":" + markerBId + ",\"reason\":\"Kasalxona\"}")
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/marking/markers").param("branchId", "" + p.branchId()).cookie(keeper))
                .andExpect(jsonPath("$[?(@.id == " + markerBId + ")].assigned").value(hasItem(1)));
        send(post("/api/marking/orders/" + o2 + "/start"), markerA, "").andExpect(jsonPath("$.code").value("queue.assignedOtherMarker"));
        mvc.perform(get("/api/marking/mode").cookie(markerB)).andExpect(jsonPath("$.assignedToMe").value(1));
        send(post("/api/marking/next"), markerB, "").andExpect(status().isOk()).andExpect(jsonPath("$.id").value(o2));
        mvc.perform(get("/api/marking/panel").cookie(markerB)).andExpect(jsonPath("$.mine.id").value(o2));

        // Parallel «Keyingisi»: o1 va yangi o3 — har biri bitta markirovkachiga
        long o3 = markedOrder(p, c, prod, 1, operator, keeper, picker);
        java.util.concurrent.ExecutorService pool = uz.yuzplus.TestTenants.pool(3);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<MvcResult>> futures = new java.util.ArrayList<>();
        for (Cookie m : new Cookie[] {markerA, markerC, loginAs("MARKER", p.branchId())}) {
            futures.add(pool.submit(() -> {
                go.await();
                return send(post("/api/marking/next"), m, "").andReturn();
            }));
        }
        go.countDown();
        List<Long> taken = new java.util.ArrayList<>();
        int empty = 0;
        for (var f : futures) {
            MvcResult r = f.get(30, java.util.concurrent.TimeUnit.SECONDS);
            if (r.getResponse().getStatus() == 200) {
                taken.add(((Number) com.jayway.jsonpath.JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue());
            } else {
                assertThat(r.getResponse().getStatus()).isEqualTo(409);
                empty++;
            }
        }
        pool.shutdown();
        assertThat(taken).containsExactlyInAnyOrder(o1, o3);
        assertThat(empty).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(DISTINCT marker_id) FROM sales_order WHERE id IN (:a, :b, :c)").param("a", o1).param("b", o2).param("c", o3)
                .query(Integer.class).single()).isEqualTo(3);

        // Sozlama oʻchirilsa — avvalgi roʻyxat: istalgan boshlanmagan buyurtma
        long o4 = markedOrder(p, c, prod, 1, operator, keeper, picker);
        long o5 = markedOrder(p, c, prod, 1, operator, keeper, picker);
        jdbc.sql("UPDATE app_setting SET value = 0 WHERE key = 'markerStrictQueue'").update();
        try {
            mvc.perform(get("/api/marking/mode").cookie(markerB)).andExpect(jsonPath("$.strict").value(false));
            send(post("/api/marking/orders/" + o5 + "/start"), loginAs("MARKER", p.branchId()), "").andExpect(status().isOk());
        } finally {
            jdbc.sql("UPDATE app_setting SET value = 1 WHERE key = 'markerStrictQueue'").update();
        }
        assertThat(o4).isPositive();
    }

    @Test
    void markingScanRulesFinishReleaseAndParallelDuplicate() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        Cookie marker2 = loginAs("MARKER", p.branchId());
        long prod = product(p, "BY Markirovka", "1000", 0, null, null);
        String ean = ean13();
        jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", prod).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", prod).param("b", ean).update();
        long other = product(p, "BY Boshqa", "1000", 0, null, null);
        String otherEan = ean13();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", other).param("b", otherEan).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-7", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-MK"), List.of(Move.in(p.main(), b, 20)));
        });

        long o1 = markedOrder(p, c, prod, 3, operator, keeper, picker);
        mvc.perform(get("/api/marking/queue").cookie(marker)).andExpect(jsonPath("$[*].id", hasItem((int) o1)));
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(ean, "S1", "LOT-7", "D"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("marking.notStarted"));
        send(post("/api/marking/orders/" + o1 + "/start"), picker, "").andExpect(status().isForbidden());
        send(post("/api/marking/orders/" + o1 + "/start"), marker, "")
                .andExpect(jsonPath("$.lines[0].kind").value("UNIT"))
                .andExpect(jsonPath("$.neededQty").value(3))
                .andExpect(jsonPath("$.complete").value(false));
        send(post("/api/marking/orders/" + o1 + "/start"), marker2, "").andExpect(jsonPath("$.code").value("marking.taken"));
        mvc.perform(get("/api/orders/monitor").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards[?(@.id == " + o1 + ")].person", hasItem("Sinov MARKER")))
                .andExpect(jsonPath("$.cards[?(@.id == " + o1 + ")].late", hasItem(false)));
        mvc.perform(get("/api/orders/monitor").cookie(marker)).andExpect(status().isForbidden());

        // «Muammo bor»: faqat shu ishni bajarayotgan xodim; «Boshqa» — izoh bilan; Ombor mudiri hal qiladi
        send(post("/api/orders/" + o1 + "/issues"), marker2, "{\"reason\":\"DAMAGED\"}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o1 + "/issues"), marker, "{\"reason\":\"OTHER\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("order.issueNoteRequired"));
        long issue = id(send(post("/api/orders/" + o1 + "/issues"), marker, "{\"reason\":\"DAMAGED\",\"note\":\"2 ta quti ezilgan\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stage").value("MARKING"))
                .andReturn());
        mvc.perform(get("/api/orders/issues").cookie(keeper)).andExpect(jsonPath("$[*].id", hasItem((int) issue)));
        mvc.perform(get("/api/notifications").cookie(keeper)).andExpect(jsonPath("$.items[*].title", hasItem(containsString("Muammo bor"))));
        // O'quvchi tilida (YUZPLUS_LOCALE): kalit va o'rinbosarlar saqlangan.
        mvc.perform(get("/api/notifications").cookie(keeper).cookie(new Cookie("YUZPLUS_LOCALE", "ru")))
                .andExpect(jsonPath("$.items[*].title", hasItem(containsString("Есть проблема"))));
        send(post("/api/orders/issues/" + issue + "/resolve"), keeper, "{\"resolution\":\"Almashtirildi\"}")
                .andExpect(jsonPath("$.resolvedBy").value("Sinov WAREHOUSE_MANAGER"));
        send(post("/api/orders/issues/" + issue + "/resolve"), keeper, "{\"resolution\":\"Yana\"}").andExpect(status().isConflict());

        // Tekshiruv tartibi: format → mahsulot → partiya → tur
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, "{\"code\":\"" + ean + "\"}").andExpect(jsonPath("$.code").value("marking.format"));
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(otherEan, "S1", "LOT-7", "D"))
                .andExpect(jsonPath("$.code").value("marking.productMismatch"));
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(ean, "S1", "LOT-8", "D"))
                .andExpect(jsonPath("$.code").value("marking.batchMismatch"))
                .andExpect(jsonPath("$.detail", containsString("LOT-7")));
        // O16: quti (SSCC) kodining nazorat raqami noto'g'ri
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, "{\"code\":\"00047800116744728761\"}")
                .andExpect(jsonPath("$.code").value("marking.ssccInvalid"));
        // «Xato urishlar»: rad etilgan 4 skanerlash alohida tranzaksiyada yozilgan (asosiy tranzaksiya qaytsa ham)
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT count(*) FROM mark_scan_error WHERE order_id = :o")
                .param("o", o1).query(Long.class).single()).isEqualTo(4L);
        // Qabul: 3 ta; takror (shu buyurtmada) va qator to'lgan
        for (String s : List.of("S1", "S2", "S3")) {
            send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(ean, s, "lot-7", "D"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accepted.serial").value(s));
        }
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(ean, "S2", "LOT-7", "D"))
                .andExpect(jsonPath("$.code").value("marking.duplicateHere"));
        MvcResult full = send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(ean, "S4", "LOT-7", "D"))
                .andExpect(jsonPath("$.code").value("marking.lineFull")).andReturn();
        assertThat(full.getResponse().getStatus()).isEqualTo(409);

        // Olib tashlash (sabab bilan) → to'liq emas → qayta urish → yakunlash
        long s3 = jdbc.sql("SELECT id FROM sales_order_mark WHERE order_id = :o AND serial = 'S3'").param("o", o1).query(Long.class).single();
        send(post("/api/marking/orders/" + o1 + "/codes/" + s3 + "/remove"), marker, "{\"reason\":\"Qadoq shikastlangan\"}")
                .andExpect(jsonPath("$.unitCodes").value(2));
        // O10a: tekshiruv fayli oldin yuklab olingan bo'lsa ham, yangi kod qabul qilinsa — qayta yuklab olish kerak
        mvc.perform(get("/api/marking/orders/" + o1 + "/verify-export").cookie(marker)).andExpect(status().isOk());
        send(post("/api/marking/orders/" + o1 + "/finish"), marker, "").andExpect(jsonPath("$.code").value("marking.incomplete"));
        send(post("/api/marking/orders/" + o1 + "/scan"), marker, mark(ean, "S3", "LOT-7", "D")).andExpect(status().isOk());
        send(post("/api/marking/orders/" + o1 + "/finish"), marker, "{\"verified\":true}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("marking.notExported"));
        // Boshqa markirovkachi faylni yuklab ololmaydi
        mvc.perform(get("/api/marking/orders/" + o1 + "/verify-export").cookie(marker2))
                .andExpect(status().isForbidden());
        MvcResult xlsx = mvc.perform(get("/api/marking/orders/" + o1 + "/verify-export").cookie(marker)).andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx.getResponse().getContentAsByteArray()))) {
            var sheet = wb.getSheetAt(0);
            // O16 egasi formati: sarlavha, mahsulot nomi qatori, ostida kodlar | GTIN (EAN-13)
            assertThat(sheet.getLastRowNum()).isEqualTo(4);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Markirovka kodi");
            assertThat(sheet.getRow(1).getCell(1)).isNull();
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).startsWith("(01)0" + ean).doesNotContain("\u001D");
            assertThat(sheet.getRow(2).getCell(1).getStringCellValue()).isEqualTo(ean);
        }
        send(post("/api/marking/orders/" + o1 + "/finish"), marker, "")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("marking.notVerified"));
        send(post("/api/marking/orders/" + o1 + "/finish"), marker, "{\"verified\":false}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("marking.notVerified"));
        send(post("/api/marking/orders/" + o1 + "/finish"), marker, "{\"verified\":true}").andExpect(jsonPath("$.status").value("CHECKING"));
        assertThat(jdbc.sql("SELECT mark_verified_by IS NOT NULL AND mark_exported_at IS NOT NULL FROM sales_order WHERE id = :o").param("o", o1)
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE order_id = :o AND status = 'ACTIVE' AND scanned_raw IS NOT NULL")
                .param("o", o1).query(Long.class).single()).isEqualTo(3L);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM sales_order_mark WHERE id = :m").param("m", s3).update()).hasMessageContaining("oʻchirilmaydi");

        // Global takror: boshqa buyurtmada shu kod qabul qilinmaydi
        long o2 = markedOrder(p, c, prod, 2, operator, keeper, picker);
        send(post("/api/marking/orders/" + o2 + "/start"), marker, "").andExpect(status().isOk());
        send(post("/api/marking/orders/" + o2 + "/scan"), marker, mark(ean, "S1", "LOT-7", "D"))
                .andExpect(jsonPath("$.code").value("marking.duplicate"))
                .andExpect(jsonPath("$.detail", containsString(JsonPath.read(
                        mvc.perform(get("/api/orders/" + o1).cookie(keeper)).andReturn().getResponse().getContentAsString(), "$.number").toString())));
        long o3 = markedOrder(p, c, prod, 2, operator, keeper, picker);
        send(post("/api/marking/orders/" + o3 + "/start"), marker, "").andExpect(jsonPath("$.code").value("marking.markerBusy"));
        send(post("/api/marking/orders/" + o3 + "/start"), marker2, "").andExpect(status().isOk());

        // Parallel: ikki markirovkachi bir kodni bir vaqtda — faqat bittasi qabul qiladi
        var pool = uz.yuzplus.TestTenants.pool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (long[] pair : new long[][] {{o2, 1}, {o3, 2}}) {
            Cookie who = pair[1] == 1 ? marker : marker2;
            futures.add(pool.submit(() -> {
                go.await();
                int st = send(post("/api/marking/orders/" + pair[0] + "/scan"), who, mark(ean, "P1", "LOT-7", "D")).andReturn().getResponse().getStatus();
                if (st == 200) {
                    ok.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE serial = 'P1' AND status = 'ACTIVE' AND gtin = :g").param("g", "0" + ean)
                        .query(Long.class).single())
                .isEqualTo(1);

        // Yig'ishga qaytarish (Markirovkada) — kodlar bo'shaydi, shu kodni boshqa buyurtmada urish mumkin
        send(post("/api/orders/" + o2 + "/return-to-pick"), keeper, "{\"reason\":\"Qayta yig'ish\"}").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o1 + "/cancel"), keeper, "{\"reason\":\"Mijoz voz kechdi\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE order_id IN (:a, :b) AND status = 'ACTIVE'").param("a", o1).param("b", o2)
                        .query(Long.class).single())
                .isZero();
        send(post("/api/marking/orders/" + o3 + "/scan"), marker2, mark(ean, "S1", "LOT-7", "D")).andExpect(status().isOk());
        mvc.perform(get("/api/marking/codes").param("q", "s1").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/marking/codes").cookie(picker)).andExpect(status().isForbidden());
        // Kodlar .xlsx — marking.export (Markirovkachi); Ombor mudirida yo'q
        mvc.perform(get("/api/marking/codes/export").param("orderId", "" + o3).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Disposition", containsString("kodlar-")));
        mvc.perform(get("/api/marking/codes/export").cookie(keeper)).andExpect(status().isForbidden());
    }

    /** GS1 nazorat raqami (GTIN/SSCC): o'ngdan nazorat raqamidan oldingisi ×3, keyingisi ×1 … */
    private static String withCheckDigit(String body) {
        int sum = 0;
        for (int i = 0; i < body.length(); i++) {
            int d = body.charAt(i) - '0';
            sum += ((body.length() - i) % 2 == 1) ? d * 3 : d;
        }
        return body + ((10 - sum % 10) % 10);
    }

    private static String sscc(int n) {
        return "00" + withCheckDigit("0478001" + String.format("%010d", n));
    }

    /**
     * O16: haqiqiy kodlar — quti (SSCC) mahsulotning «1 qadoqdagi dona» qadar hisoblanadi, ochiq donalar alohida (partiyasiz,
     * 13 belgili seriya); takror SSCC rad etiladi; quti qatorga sig'masa — rad; Excel egasi formatida (mahsulot sarlavhasi, GTIN).
     */
    @Test
    void markingAggregateBoxesAndUnits() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        long prod = product(p, "BY Agregatsiya dori", "1000", 0, null, null);
        String ean = ean13();
        jdbc.sql("UPDATE product SET marked = true, per_pack = 5 WHERE id = :p").param("p", prod).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", prod).param("b", ean).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-A", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-AG"), List.of(Move.in(p.main(), b, 40)));
        });
        int base = (int) Math.abs(System.nanoTime() % 1_000_000_000L);
        String box1 = sscc(base);
        String box2 = sscc(base + 1);
        String box3 = sscc(base + 2);
        // 2 quti (10 dona) + 3 dona = 13
        long o = markedOrder(p, c, prod, 13, operator, keeper, picker);
        send(post("/api/marking/orders/" + o + "/start"), marker, "").andExpect(jsonPath("$.neededQty").value(13));
        send(post("/api/marking/orders/" + o + "/scan"), marker, "{\"code\":\"" + box1 + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted.kind").value("AGGREGATE"))
                .andExpect(jsonPath("$.accepted.units").value(5))
                .andExpect(jsonPath("$.accepted.gtin").value("0" + ean))
                .andExpect(jsonPath("$.work.scannedQty").value(5))
                .andExpect(jsonPath("$.work.boxCodes").value(1));
        send(post("/api/marking/orders/" + o + "/scan"), marker, "{\"code\":\"" + box1 + "\"}")
                .andExpect(jsonPath("$.code").value("marking.duplicateHere"));
        // Excel oldingi nollarni yo'qotgan ko'rinish ham qabul qilinadi
        send(post("/api/marking/orders/" + o + "/scan"), marker, "{\"code\":\"" + box2.replaceFirst("^0+", "") + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.work.scannedQty").value(10))
                .andExpect(jsonPath("$.work.boxUnits").value(10));
        send(post("/api/marking/orders/" + o + "/scan"), marker, "{\"code\":\"" + box3 + "\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("marking.boxTooBig"));
        for (int i = 1; i <= 3; i++) {
            String serial = String.format("AG%011d", (long) base * 10 + i).substring(0, 13);
            send(post("/api/marking/orders/" + o + "/scan"), marker, "{\"code\":\"010" + ean + "21" + serial + "\"}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.accepted.kind").value("UNIT"))
                    .andExpect(jsonPath("$.accepted.batch").value("LOT-A"));
        }
        send(post("/api/marking/orders/" + o + "/scan"), marker, "{\"code\":\"" + box3 + "\"}")
                .andExpect(jsonPath("$.code").value("marking.lineFull"));
        mvc.perform(get("/api/marking/orders/" + o).cookie(marker))
                .andExpect(jsonPath("$.scannedQty").value(13))
                .andExpect(jsonPath("$.unitCodes").value(3))
                .andExpect(jsonPath("$.complete").value(true));
        MvcResult xlsx = mvc.perform(get("/api/marking/orders/" + o + "/verify-export").cookie(marker)).andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx.getResponse().getContentAsByteArray()))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("BY Agregatsiya dori");
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).startsWith("00");
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).startsWith("00");
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).startsWith("010" + ean + "21");
            assertThat(sheet.getRow(2).getCell(1).getStringCellValue()).isEqualTo(ean);
        }
        send(post("/api/marking/orders/" + o + "/finish"), marker, "{\"verified\":true}").andExpect(jsonPath("$.status").value("CHECKING"));

        // Ikkinchi buyurtma: SSCC boshqa buyurtmada takror — rad; Excel egasi formatida (mahsulot sarlavhasi tashlanadi)
        long o2 = markedOrder(p, c, prod, 6, operator, keeper, picker);
        send(post("/api/marking/orders/" + o2 + "/start"), marker, "").andExpect(status().isOk());
        send(post("/api/marking/orders/" + o2 + "/scan"), marker, "{\"code\":\"" + box1 + "\"}")
                .andExpect(jsonPath("$.code").value("marking.duplicate"));
        byte[] file;
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(); var out = new java.io.ByteArrayOutputStream()) {
            var sh = wb.createSheet("Kodlar");
            String[][] rows = {{"Markirovka kodi", "GTIN (ixtiyoriy)"}, {"BY Agregatsiya dori", ""}, {box3, ean},
                    {"010" + ean + "21" + String.format("AH%011d", (long) base).substring(0, 13), ean}};
            for (int i = 0; i < rows.length; i++) {
                var r = sh.createRow(i);
                r.createCell(0).setCellValue(rows[i][0]);
                r.createCell(1).setCellValue(rows[i][1]);
            }
            wb.write(out);
            file = out.toByteArray();
        }
        var mf = new org.springframework.mock.web.MockMultipartFile("file", "kodlar.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/marking/orders/" + o2 + "/import")
                        .file(mf).param("apply", "true").with(csrf()).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.accepted").value(2))
                .andExpect(jsonPath("$.rows[0].row").value(3))
                .andExpect(jsonPath("$.work.scannedQty").value(6))
                .andExpect(jsonPath("$.work.complete").value(true));
    }

    /**
     * O18: 5 xil faktura — asl qatorlar (partiya, muddat, Худуд), qo'lda tuzatish faqat faylga (buyurtma o'zgarmaydi), saqlanadi va
     * «Asl holatiga» qaytadi; ustunlar shablondagidek; yig'uvchi — faqat narxsiz faktura, tahrir yo'q.
     */
    @Test
    void invoiceFormsEditAndExcel() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Faktura dori", "1000", 0, null, null);
        jdbc.sql("UPDATE product SET marked = true, farm_id = 'F-77' WHERE id = :p").param("p", prod).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", prod).param("b", ean13()).update();
        jdbc.sql("INSERT INTO product_location (product_id, warehouse_id, location) VALUES (:p, :w, 'B-2')").param("p", prod)
                .param("w", p.warehouseId()).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-INV", null, LocalDate.of(2029, 5, 31), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-INV"), List.of(Move.in(p.main(), b, 10)));
        });
        long o = markedOrder(p, c, prod, 4, operator, keeper, picker);
        mvc.perform(get("/api/orders/" + o + "/invoice-forms").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(false))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.rows[0].area").value("B-2"))
                .andExpect(jsonPath("$.rows[0].farmId").value("F-77"))
                .andExpect(jsonPath("$.rows[0].series").value("LOT-INV"))
                .andExpect(jsonPath("$.rows[0].expiry").value("31.05.2029"))
                .andExpect(jsonPath("$.rows[0].qty").value(4));
        String price = jdbc.sql("SELECT price::text FROM sales_order_line WHERE order_id = :o").param("o", o).query(String.class).single();
        // Tuzatish: nom va soni; summa qayta hisoblanadi; buyurtma qatori o'zgarmaydi
        String body = "{\"rows\":[{\"area\":\"B-2\",\"name\":\"Tuzatilgan nom\",\"manufacturer\":null,\"series\":\"LOT-INV\",\"qty\":3,"
                + "\"expiry\":\"31.05.2029\",\"unit\":\"dona\",\"price\":\"" + price + "\"},{\"name\":\"Qoʻshimcha qator\",\"qty\":1,\"price\":\"10\"}]}";
        send(put("/api/orders/" + o + "/invoice-forms"), picker, body).andExpect(status().isForbidden());
        send(put("/api/orders/" + o + "/invoice-forms"), operator, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(true))
                .andExpect(jsonPath("$.editedBy").value("Sinov OPERATOR"))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].name").value("Tuzatilgan nom"))
                .andExpect(jsonPath("$.rows[1].total").value("10.00"))
                .andExpect(jsonPath("$.original[0].name").value("BY Faktura dori"));
        assertThat(jdbc.sql("SELECT qty FROM sales_order_line WHERE order_id = :o").param("o", o).query(Integer.class).single()).isEqualTo(4);
        // Excel — ustunlar shablondagidek, tuzatilgan qatorlar, «Жами»
        MvcResult x = mvc.perform(get("/api/orders/" + o + "/invoice-forms/CLIENT_SEND/xlsx").cookie(operator)).andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(x.getResponse().getContentAsByteArray()))) {
            var sh = wb.getSheetAt(0);
            assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Фактура для Клиентов отправка");
            var head = sh.getRow(5);
            assertThat(head.getCell(1).getStringCellValue()).isEqualTo("Фарм ИД");
            assertThat(head.getCell(9).getStringCellValue()).isEqualTo("ККС билан Жами киймати (Сумма)");
            assertThat(sh.getRow(6).getCell(2).getStringCellValue()).isEqualTo("Tuzatilgan nom");
            assertThat(sh.getRow(8).getCell(0).getStringCellValue()).isEqualTo("Жами");
            assertThat(sh.getRow(8).getCell(5).getNumericCellValue()).isEqualTo(4.0);
        }
        // Yig'uvchi: narxli faktura — yo'q; narxsiz — bor, narx maydonlari bo'sh
        mvc.perform(get("/api/orders/" + o + "/invoice-forms/WAREHOUSE/xlsx").cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o + "/invoice-forms/WAREHOUSE2/xlsx").cookie(picker)).andExpect(status().isOk());
        // Q12-2: Yigʻuvchida buyurtmalar roʻyxati ruxsati yoʻq — faktura oldindan koʻrish ham yopiq (faqat ombor fakturasi fayli)
        mvc.perform(get("/api/orders/" + o + "/invoice-forms").cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o + "/invoice-forms").cookie(loginAs("CASHIER", p.branchId())))
                .andExpect(status().isForbidden());
        // Ommaviy (reys / ro'yxat): har buyurtma alohida varaqda; o'lcham chegarasi; narxli tur — yig'uvchiga yo'q
        // Q12-2: ommaviy fayl — roʻyxat ruxsati bilan (Yigʻuvchiga — yoʻq)
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/xlsx").param("ids", String.valueOf(o)).cookie(picker)).andExpect(status().isForbidden());
        MvcResult bulk = mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE2/xlsx").param("ids", o + "," + o).cookie(operator))
                .andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bulk.getResponse().getContentAsByteArray()))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(1);
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("Фактура для склада №2");
        }
        mvc.perform(get("/api/orders/invoice-forms/WAREHOUSE/xlsx").param("ids", String.valueOf(o)).cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/invoice-forms/CLIENT1/xlsx").param("ids", java.util.stream.LongStream.rangeClosed(1, 51).mapToObj(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","))).cookie(operator)).andExpect(status().isBadRequest());
        // PDF varianti — tuzatilgan qatorlar bilan; ommaviy PDF; yig'uvchiga narxli PDF yo'q
        assertThat(pdfText("/api/orders/" + o + "/invoice-forms/CLIENT1/pdf", operator)).contains("Фактура Для клиента №1", "Tuzatilgan nom",
                "Жами");
        assertThat(pdfText("/api/orders/invoice-forms/WAREHOUSE2/pdf?ids=" + o, operator)).contains("Фактура для склада №2", "Худуд");
        mvc.perform(get("/api/orders/" + o + "/invoice-forms/WAREHOUSE/pdf").cookie(picker)).andExpect(status().isForbidden());
        // Asl holatiga qaytarish
        send(delete("/api/orders/" + o + "/invoice-forms"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(false))
                .andExpect(jsonPath("$.rows[0].name").value("BY Faktura dori"));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_id = :o AND action IN ('order.invoiceEdit', 'order.invoiceRevert')")
                .param("o", String.valueOf(o)).query(Long.class).single()).isEqualTo(2L);
        // O25: yig'ilgan buyurtmada fefo=true e'tiborsiz — haqiqiy partiyalar
        mvc.perform(get("/api/orders/" + o + "/invoice-forms").param("fefo", "true").cookie(operator))
                .andExpect(jsonPath("$.picked").value(true))
                .andExpect(jsonPath("$.fefo").value(false))
                .andExpect(jsonPath("$.rows[0].series").value("LOT-INV"))
                .andExpect(jsonPath("$.rows[0].batchHint").doesNotExist());
    }

    /** Namuna katagidagi pul matni («1 629 000,00») → son. */
    private static java.math.BigDecimal sampleNumber(org.apache.poi.ss.usermodel.Sheet sh, int r, int c) {
        String v = sh.getRow(r).getCell(c).getStringCellValue().replaceAll("[\\s\u00a0]", "").replace(',', '.');
        return new java.math.BigDecimal(v).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static java.math.BigDecimal cellNumber(org.apache.poi.ss.usermodel.Sheet sh, int r, int c) {
        return java.math.BigDecimal.valueOf(sh.getRow(r).getCell(c).getNumericCellValue()).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static org.apache.poi.ss.usermodel.Sheet sheet(MvcResult r) throws Exception {
        return new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(r.getResponse().getContentAsByteArray())).getSheetAt(0);
    }

    /**
     * FT6: mijoz hujjatlari toʻplami egasi namunasi (1478) bilan tiyinigacha mos. Namunadagi 26 qator (nom, soni, baza va sotish narxi)
     * tizimga QQS bilan kiritiladi (narx = sotish × 1,12, kirim narxi = baza × 1,12) — faktura, tijorat taklifi va spetsifikatsiya
     * namunadagi qatorlarda, ИТОГО 67 171 400,00 / 8 060 568,00 / 75 231 968,00, soʻz bilan jami; shartnoma tanlanmaguncha — xato;
     * ruxsatsiz (operator) — 403; QQSsiz mahsulot va bir nechta partiya (vaznli oʻrtacha).
     */
    @Test
    void clientDocsMatchOwnerSample() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        jdbc.sql("""
                UPDATE counterparty SET legal_name = 'Nishon Tuman Tibbiyot Birlashmasi', address = 'Кашкадарьинская Область, Нишанский Район',
                       phone = NULL, bank_account = '23426000700394429001', bank_mfo = '00182',
                       bank_name = 'Markaziy bank Toshkent sh. Bosh Boshkarmasi HKKM', treasury_account = '23402000300100001010',
                       treasury_tin = '201122919' WHERE id = :c""").param("c", c).update();
        jdbc.sql("""
                UPDATE branch SET legal_name = '"Shahrisabz Farm" Mchj', address = 'Beruniy', phone = '+998 (97) 764-59-36', ifut = '46180',
                       director_name = 'MUSURMONOVA M.A.', accountant_name = 'UZOKOV SH.E.' WHERE id = :b""").param("b", p.branchId()).update();
        jdbc.sql("INSERT INTO branch_bank_account (branch_id, bank_name, mfo, account, is_main) VALUES (:b, '\"Hamkorbank\" ATB bosh ofisi', '00083', "
                + "'20208000900355090001', true)").param("b", p.branchId()).update();
        java.math.BigDecimal vat = new java.math.BigDecimal("1.12");
        StringBuilder lines = new StringBuilder();
        org.apache.poi.ss.usermodel.Sheet sample;
        try (var in = getClass().getResourceAsStream("/client-docs/1478-hisob-varaq-faktura.xls")) {
            sample = new org.apache.poi.hssf.usermodel.HSSFWorkbook(in).getSheetAt(0);
        }
        for (int r = 18; r <= 43; r++) {
            String name = sample.getRow(r).getCell(1).getStringCellValue().strip();
            int qty = sampleNumber(sample, r, 4).intValueExact();
            String price = sampleNumber(sample, r, 7).multiply(vat).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
            Money cost = new Money(sampleNumber(sample, r, 5).multiply(vat));
            long prod = product(p, name, price, 0, null, null);
            if (r == 18) {
                jdbc.sql("UPDATE product SET ikpu = '02132011110000002' WHERE id = :p").param("p", prod).update();
            }
            tx.executeWithoutResult(s -> {
                long b = ledger.createBatch(prod, "S-" + prod, null, LocalDate.now().plusYears(2), cost, false, "BQ", null);
                ledger.post(new DocRef("BQ", prod, "BQ-FT6-" + prod), List.of(Move.in(p.main(), b, qty)));
            });
            lines.append(lines.isEmpty() ? "" : ",").append("{\"productId\":").append(prod).append(",\"qty\":").append(qty).append("}");
        }
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie director = loginAs("DIRECTOR", p.branchId());
        long o = draft(operator, "{\"warehouseId\":" + p.warehouseId() + ",\"customerId\":" + c
                + ",\"deliveryType\":\"DELIVERY\",\"paymentType\":\"TRANSFER\",\"lines\":[" + lines + "]}");
        assertThat(jdbc.sql("SELECT total::text FROM sales_order WHERE id = :o").param("o", o).query(String.class).single()).isEqualTo("75231968.00");
        long contract = jdbc.sql("INSERT INTO counterparty_contract (counterparty_id, branch_id, number) VALUES (:c, :b, '1478') RETURNING id")
                .param("c", c).param("b", p.branchId()).query(Long.class).single();
        // Ruxsat: operatorda prices.cost yo'q
        mvc.perform(get("/api/orders/" + o + "/client-docs").cookie(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o + "/client-docs/INVOICE/xlsx").cookie(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o + "/client-docs").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contract").doesNotExist())
                .andExpect(jsonPath("$.suggestedContractId").value(contract))
                .andExpect(jsonPath("$.lines").value(26))
                .andExpect(jsonPath("$.missing.length()").value(0));
        mvc.perform(get("/api/orders/" + o + "/client-docs/INVOICE/xlsx").cookie(director))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("clientDocs.contractRequired"));
        long foreignContract = jdbc.sql("INSERT INTO counterparty_contract (counterparty_id, branch_id, number) VALUES (:c, :b, '9') RETURNING id")
                .param("c", customer(p.branchId(), null)).param("b", p.branchId()).query(Long.class).single();
        send(put("/api/orders/" + o + "/client-docs/contract"), director, "{\"contractId\":" + foreignContract + "}")
                .andExpect(status().isBadRequest());
        send(put("/api/orders/" + o + "/client-docs/contract"), director, "{\"contractId\":" + contract + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contract.number").value("1478"));
        String total = "JAMI: Yetmish besh million ikki yuz oʻttiz bir ming toʻqqiz yuz oltmish sakkiz soʻm";

        // 1. Hisob varaq-faktura — namuna qatorlari bilan katakma-katak
        MvcResult inv = mvc.perform(get("/api/orders/" + o + "/client-docs/INVOICE/xlsx").cookie(director))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Disposition", containsString("1478-hisob-varaq-faktura.xlsx")))
                .andReturn();
        var sh = sheet(inv);
        assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("HISOB VARAQ FAKTURA № 1478");
        assertThat(sh.getRow(2).getCell(0).getStringCellValue()).startsWith("№ 1478 sonli shartnomaga asosan  «___» ______ ");
        assertThat(sh.getRow(6).getCell(2).getStringCellValue()).isEqualTo("\"Shahrisabz Farm\" Mchj");
        assertThat(sh.getRow(11).getCell(2).getStringCellValue()).isEqualTo("46180");
        assertThat(sh.getRow(12).getCell(2).getStringCellValue()).isEqualTo("\"Hamkorbank\" ATB bosh ofisi");
        assertThat(sh.getRow(6).getCell(8).getStringCellValue()).isEqualTo("Nishon Tuman Tibbiyot Birlashmasi");
        assertThat(sh.getRow(12).getCell(8).getStringCellValue()).isEqualTo("23402000300100001010");
        assertThat(sh.getRow(14).getCell(8).getStringCellValue()).isEqualTo("201122919");
        // BG1 F2: rekvizitlar egasi namunasi (rekvizitlar-namuna.png) bilan qatorma-qator
        String[] sellerReq = {"\"Shahrisabz Farm\" Mchj", "Beruniy", "+998 (97) 764-59-36", "20208000900355090001", "00083", "46180",
            "\"Hamkorbank\" ATB bosh ofisi", jdbc.sql("SELECT tin FROM branch WHERE id = :b").param("b", p.branchId()).query(String.class).single()};
        for (int i = 0; i < sellerReq.length; i++) {
            assertThat(sh.getRow(6 + i).getCell(2).getStringCellValue()).as("sotuvchi %d", i).isEqualTo(sellerReq[i]);
        }
        String[] buyerReq = {"Nishon Tuman Tibbiyot Birlashmasi", "Кашкадарьинская Область, Нишанский Район", "", "23426000700394429001", "00182",
            jdbc.sql("SELECT tin FROM counterparty WHERE id = :c").param("c", c).query(String.class).single(), "23402000300100001010", "Markaziy bank Toshkent sh. Bosh Boshkarmasi HKKM", "201122919"};
        for (int i = 0; i < buyerReq.length; i++) {
            assertThat(sh.getRow(6 + i).getCell(8).getStringCellValue()).as("xaridor %d", i).isEqualTo(buyerReq[i]);
        }
        for (int r = 18; r <= 43; r++) {
            assertThat(sh.getRow(r).getCell(0).getNumericCellValue()).isEqualTo(r - 17.0);
            assertThat(sh.getRow(r).getCell(1).getStringCellValue()).isEqualTo(sample.getRow(r).getCell(1).getStringCellValue().strip());
            for (int col : new int[] {4, 5, 6, 7, 8, 10, 11}) {
                assertThat(cellNumber(sh, r, col)).as("qator %d, ustun %d", r, col).isEqualTo(sampleNumber(sample, r, col));
            }
            assertThat(sh.getRow(r).getCell(9).getStringCellValue()).isEqualTo("12%");
        }
        // EQ1: «Soʻmma QQS b-n» dan keyin (M ustuni) jadval tashqarisida hech narsa yoʻq — IKPU olib tashlandi
        for (int r = 0; r <= sh.getLastRowNum(); r++) {
            var row = sh.getRow(r);
            var m = row == null ? null : row.getCell(12);
            assertThat(m == null || m.getCellType() == org.apache.poi.ss.usermodel.CellType.BLANK
                    || (m.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING && m.getStringCellValue().isEmpty())).as("M%d", r + 1).isTrue();
        }
        assertThat(sh.isColumnHidden(12)).isTrue();
        // EQ1: har tomonning hamma rekvizitlari bir xil shrift va oʻlchamda (sotib oluvchi telefoni ham), bir xil kenglikda
        var wbk = sh.getWorkbook();
        for (int[] side : new int[][] {{2, 4, 8}, {8, 11, 9}}) {
            var nameFont = wbk.getFontAt(sh.getRow(6).getCell(side[0]).getCellStyle().getFontIndex());
            for (int i = 0; i < side[2]; i++) {
                int r = 6 + i;
                var f = wbk.getFontAt(sh.getRow(r).getCell(side[0]).getCellStyle().getFontIndex());
                assertThat(f.getFontName()).as("shrift %d:%d", r, side[0]).isEqualTo(nameFont.getFontName());
                assertThat(f.getFontHeightInPoints()).as("oʻlcham %d:%d", r, side[0]).isEqualTo(nameFont.getFontHeightInPoints());
                assertThat(sh.getMergedRegions()).as("birlashgan %d:%d", r, side[0])
                        .anyMatch(m -> m.getFirstRow() == r && m.getLastRow() == r && m.getFirstColumn() == side[0] && m.getLastColumn() == side[1]);
            }
        }
        assertThat(sh.getRow(44).getCell(7).getStringCellValue()).isEqualTo("ИТОГО");
        assertThat(cellNumber(sh, 44, 8)).isEqualByComparingTo("67171400.00");
        assertThat(cellNumber(sh, 44, 10)).isEqualByComparingTo("8060568.00");
        assertThat(cellNumber(sh, 44, 11)).isEqualByComparingTo("75231968.00");
        assertThat(sh.getRow(45).getCell(0).getStringCellValue()).isEqualTo(total);
        assertThat(sh.getRow(50).getCell(1).getStringCellValue()).isEqualTo("Rahbar _________________________________ MUSURMONOVA M.A.");
        assertThat(sh.getRow(52).getCell(1).getStringCellValue()).isEqualTo("Bosh hisobchi ___________________________ UZOKOV SH.E.");
        assertThat(sh.getRow(54).getCell(1).getStringCellValue()).isEqualTo("Ombor mudiri __________________________");
        assertThat(sh.getMergedRegions()).anyMatch(m -> m.getFirstRow() == 43 && m.getFirstColumn() == 1 && m.getLastColumn() == 2);
        assertThat(sh.getMergedRegions()).anyMatch(m -> m.getFirstRow() == 50 && m.getFirstColumn() == 1 && m.getLastColumn() == 4);

        // 2. Tijorat taklifi — narx QQS bilan (2 715 × 1,12 = 3 040,80)
        var offer = sheet(mvc.perform(get("/api/orders/" + o + "/client-docs/OFFER/xlsx").cookie(director)).andExpect(status().isOk()).andReturn());
        assertThat(offer.getRow(4).getCell(1).getStringCellValue()).isEqualTo("\"Shahrisabz Farm\" Mchj");
        assertThat(offer.getRow(5).getCell(1).getStringCellValue()).isEqualTo("Beruniy, H/R 20208000900355090001, STIR " + jdbc.sql(
                "SELECT tin FROM branch WHERE id = :b").param("b", p.branchId()).query(String.class).single() + ", МФО 00083");
        assertThat(offer.getRow(10).getCell(1).getStringCellValue()).isEqualTo("T I J O R A T    T A K L I F I");
        assertThat(offer.getRow(15).getCell(2).getStringCellValue()).isEqualTo(sample.getRow(18).getCell(1).getStringCellValue().strip());
        assertThat(cellNumber(offer, 15, 5)).isEqualByComparingTo("3040.80");
        assertThat(cellNumber(offer, 16, 5)).isEqualByComparingTo("9420.32");
        assertThat(offer.getRow(40).getCell(1).getNumericCellValue()).isEqualTo(26.0);
        assertThat(offer.getRow(42).getCell(2).getStringCellValue()).startsWith("Barcha dori-darmonlar");
        assertThat(offer.getRow(44).getCell(4).getStringCellValue()).isEqualTo("MUSURMONOVA M.A.");

        // 3. Spetsifikatsiya — IKPUsiz, ИТОГО 45-qatorda
        var spec = sheet(mvc.perform(get("/api/orders/" + o + "/client-docs/SPECIFICATION/xlsx").cookie(director)).andExpect(status().isOk())
                .andReturn());
        assertThat(spec.getRow(2).getCell(8).getStringCellValue()).isEqualTo("1478 sonli shartnomaga");
        assertThat(cellNumber(spec, 19, 6)).isEqualByComparingTo("15.00");
        assertThat(cellNumber(spec, 41, 7)).isEqualByComparingTo("564.00");
        assertThat(cellNumber(spec, 41, 6)).isEqualByComparingTo("15.00");
        assertThat(cellNumber(spec, 45, 8)).isEqualByComparingTo("67171400.00");
        assertThat(cellNumber(spec, 45, 10)).isEqualByComparingTo("8060568.00");
        assertThat(cellNumber(spec, 45, 11)).isEqualByComparingTo("75231968.00");
        assertThat(spec.getRow(46).getCell(0).getStringCellValue()).isEqualTo(total);
        assertThat(spec.getRow(48).getCell(2).getStringCellValue()).startsWith("Ushbu spetsifikatsiya");

        // Arxiv — uchala fayl
        for (String k : List.of("INVOICE", "OFFER", "SPECIFICATION")) {
            mvc.perform(get("/api/orders/" + o + "/client-docs/" + k + "/pdf").cookie(director)).andDo(r -> {
                if (r.getResponse().getStatus() >= 500) {
                    throw new AssertionError("500 (" + k + "): " + r.getResolvedException(), r.getResolvedException());
                }
            }).andExpect(status().isOk());
        }
        byte[] zip = mvc.perform(get("/api/orders/" + o + "/client-docs/zip").cookie(director)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray();
        List<String> names = new java.util.ArrayList<>();
        try (var z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
            for (var e = z.getNextEntry(); e != null; e = z.getNextEntry()) {
                names.add(e.getName());
            }
        }
        assertThat(names).containsExactly("1478-hisob-varaq-faktura.xlsx", "1478-tijorat-taklifi.xlsx", "1478-spetsifikatsiya.xlsx",
                "1478-hisob-varaq-faktura.pdf", "1478-tijorat-taklifi.pdf", "1478-spetsifikatsiya.pdf");
        // PDF — Excel bilan bir xil raqamlar (namunadagidek yozuv)
        assertThat(pdfText("/api/orders/" + o + "/client-docs/INVOICE/pdf", director))
                .contains("HISOB VARAQ FAKTURA № 1478", "67 171 400,00", "8 060 568,00", "75 231 968,00", "MUSURMONOVA M.A.", "46180")
                .doesNotContain("IKPU", "02132011110000002"); // EQ1: IKPU ustuni yoʻq
        assertThat(pdfText("/api/orders/" + o + "/client-docs/OFFER/pdf", director)).contains("3 040,80", "9 420,32");
        assertThat(pdfText("/api/orders/" + o + "/client-docs/SPECIFICATION/pdf", director)).contains("1478 sonli shartnomaga", "75 231 968,00");
        // Buyurtma o'zgarmadi
        assertThat(jdbc.sql("SELECT total::text FROM sales_order WHERE id = :o").param("o", o).query(String.class).single()).isEqualTo("75231968.00");

        // QQSsiz mahsulot, ikki partiya (vaznli o'rtacha kirim narxi): 2 × 100 + 1 × 130 → 110,00; ustama 20 % → 132
        long free = product(p, "FT6 QQSsiz", "132", 0, null, null);
        jdbc.sql("UPDATE product SET vat_exempt = true, vat_rate = 0 WHERE id = :p").param("p", free).update();
        tx.executeWithoutResult(s -> {
            long b1 = ledger.createBatch(free, "Q-1", null, LocalDate.now().plusYears(1), Money.of("100"), false, "BQ", null);
            long b2 = ledger.createBatch(free, "Q-2", null, LocalDate.now().plusYears(2), Money.of("130"), false, "BQ", null);
            ledger.post(new DocRef("BQ", free, "BQ-FT6Q-" + free), List.of(Move.in(p.main(), b1, 2), Move.in(p.main(), b2, 5)));
        });
        long o2 = draft(operator, order(p, c, new long[][] {{free, 3}}));
        send(put("/api/orders/" + o2 + "/client-docs/contract"), director, "{\"contractId\":" + contract + "}").andExpect(status().isOk());
        var q = sheet(mvc.perform(get("/api/orders/" + o2 + "/client-docs/INVOICE/xlsx").cookie(director)).andExpect(status().isOk()).andReturn());
        assertThat(cellNumber(q, 18, 5)).isEqualByComparingTo("110.00");
        assertThat(cellNumber(q, 18, 6)).isEqualByComparingTo("20.00");
        assertThat(cellNumber(q, 18, 7)).isEqualByComparingTo("132.00");
        assertThat(q.getRow(18).getCell(9).getStringCellValue()).isEqualTo("QQSsiz");
        assertThat(cellNumber(q, 18, 10)).isEqualByComparingTo("0.00");
        assertThat(cellNumber(q, 19, 11)).isEqualByComparingTo("396.00");
        assertThat(q.getRow(20).getCell(0).getStringCellValue()).isEqualTo("JAMI: Uch yuz toʻqson olti soʻm");
        assertThat(q.getRow(25).getCell(1).getStringCellValue()).endsWith("MUSURMONOVA M.A.");
    }

    /**
     * FT (egasi 24.11): ustunlarni yashirish, qatorni olib tashlash, bo'lim, qo'shilgan ustun — faqat faylga (buyurtma o'zgarmaydi), jami qayta
     * hisoblanadi; shablon mijoz + faktura turi bo'yicha saqlanadi, tuzatilmagan fakturada qo'llanadi, «Shablonni tiklash» va o'chirish.
     */
    @Test
    void invoiceFormsLayoutSectionsTemplate() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "FT Dori", "1000", 0, null, null);
        jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", prod).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", prod).param("b", ean13()).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-FT", null, LocalDate.of(2029, 5, 31), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-FT"), List.of(Move.in(p.main(), b, 10)));
        });
        long o = markedOrder(p, c, prod, 3, operator, keeper, picker);
        String price = jdbc.sql("SELECT price::text FROM sales_order_line WHERE order_id = :o").param("o", o).query(String.class).single();
        String total = new java.math.BigDecimal(price).multiply(java.math.BigDecimal.valueOf(3)).setScale(2).toPlainString();
        String body = "{\"rows\":[{\"name\":\"ДОРИ ВОСИТАЛАРИ\",\"qty\":0,\"kind\":\"SECTION\"},"
                + "{\"name\":\"FT Dori\",\"series\":\"LOT-FT\",\"qty\":3,\"expiry\":\"31.05.2029\",\"price\":\"" + price + "\",\"extra\":{\"x1\":\"Aksiya\",\"x9\":\"yoʻq\"}},"
                + "{\"name\":\"Olib tashlangan qator\",\"qty\":5,\"price\":\"10\",\"removed\":true}],"
                + "\"extraColumns\":[{\"key\":\"x1\",\"title\":\"Изоҳ\"}],\"hidden\":{\"CLIENT1\":[\"series\",\"price\",\"name\"],\"NOPE\":[\"qty\"]}}";
        send(put("/api/orders/" + o + "/invoice-forms"), operator, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(true))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[0].kind").value("SECTION"))
                .andExpect(jsonPath("$.rows[0].name").value("ДОРИ ВОСИТАЛАРИ"))
                .andExpect(jsonPath("$.rows[1].extra.x1").value("Aksiya"))
                .andExpect(jsonPath("$.rows[1].extra.x9").doesNotExist())
                .andExpect(jsonPath("$.rows[2].removed").value(true))
                .andExpect(jsonPath("$.extraColumns[0].title").value("Изоҳ"))
                .andExpect(jsonPath("$.hidden.CLIENT1.length()").value(2))
                .andExpect(jsonPath("$.hidden.CLIENT1[0]").value("series"))
                .andExpect(jsonPath("$.hidden.NOPE").doesNotExist());
        assertThat(jdbc.sql("SELECT qty FROM sales_order_line WHERE order_id = :o").param("o", o).query(Integer.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_line WHERE order_id = :o").param("o", o).query(Long.class).single()).isEqualTo(1L);
        // Excel (CLIENT1): seriya va narx ustuni yo'q, «Изоҳ» oxirida; bo'lim + «Бўлим жами»; olib tashlangan qator chiqmaydi, jami qayta hisob
        MvcResult x = mvc.perform(get("/api/orders/" + o + "/invoice-forms/CLIENT1/xlsx").cookie(operator)).andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(x.getResponse().getContentAsByteArray()))) {
            var sh = wb.getSheetAt(0);
            var head = sh.getRow(5);
            assertThat(head.getLastCellNum()).isEqualTo((short) 8);
            assertThat(head.getCell(1).getStringCellValue()).isEqualTo("Махсулот номи");
            assertThat(head.getCell(3).getStringCellValue()).isEqualTo("Сони");
            assertThat(head.getCell(7).getStringCellValue()).isEqualTo("Изоҳ");
            assertThat(sh.getRow(6).getCell(0).getStringCellValue()).isEqualTo("ДОРИ ВОСИТАЛАРИ");
            assertThat(sh.getRow(7).getCell(1).getStringCellValue()).isEqualTo("FT Dori");
            assertThat(sh.getRow(7).getCell(7).getStringCellValue()).isEqualTo("Aksiya");
            assertThat(sh.getRow(8).getCell(0).getStringCellValue()).isEqualTo("Бўлим жами");
            assertThat(sh.getRow(9).getCell(0).getStringCellValue()).isEqualTo("Жами");
            assertThat(sh.getRow(9).getCell(3).getNumericCellValue()).isEqualTo(3.0);
            assertThat(sh.getRow(9).getCell(6).getNumericCellValue()).isEqualTo(Double.parseDouble(total));
            assertThat(sh.getLastRowNum()).isEqualTo(9);
        }
        // Boshqa tur (CLIENT_SEND) — yashirish faqat CLIENT1 uchun: seriya bor
        MvcResult send2 = mvc.perform(get("/api/orders/" + o + "/invoice-forms/CLIENT_SEND/xlsx").cookie(operator)).andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(send2.getResponse().getContentAsByteArray()))) {
            assertThat(wb.getSheetAt(0).getRow(5).getCell(4).getStringCellValue()).isEqualTo("Серия");
        }
        String pdf = pdfText("/api/orders/" + o + "/invoice-forms/CLIENT1/pdf", operator);
        assertThat(pdf).contains("ДОРИ ВОСИТАЛАРИ", "Aksiya", "Бўлим жами", "Изоҳ").doesNotContain("Olib tashlangan qator", "LOT-FT");
        // FT5: shablon — yig'uvchiga yo'q; saqlash → asl holatiga qaytarilsa ham shablon qo'llanadi
        send(put("/api/orders/" + o + "/invoice-forms/template/CLIENT1"), picker, "").andExpect(status().isForbidden());
        send(put("/api/orders/" + o + "/invoice-forms/template/CLIENT1"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.templates[0]").value("CLIENT1"));
        send(delete("/api/orders/" + o + "/invoice-forms?type=CLIENT1"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(false))
                .andExpect(jsonPath("$.templateApplied").value(true))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].kind").value("SECTION"))
                .andExpect(jsonPath("$.rows[1].name").value("FT Dori"))
                .andExpect(jsonPath("$.extraColumns[0].title").value("Изоҳ"))
                .andExpect(jsonPath("$.hidden.CLIENT1.length()").value(2));
        mvc.perform(get("/api/orders/" + o + "/invoice-forms").cookie(operator))
                .andExpect(jsonPath("$.templateApplied").value(false))
                .andExpect(jsonPath("$.rows[0].kind").doesNotExist());
        // «Shablonni tiklash» — tuzatilgan qatorlarga qo'llanadi, katak tuzatishi saqlanadi
        send(put("/api/orders/" + o + "/invoice-forms?type=CLIENT1"), operator,
                "{\"rows\":[{\"name\":\"FT Dori\",\"qty\":2,\"price\":\"" + price + "\"}]}")
                .andExpect(jsonPath("$.rows.length()").value(1));
        send(post("/api/orders/" + o + "/invoice-forms/template/CLIENT1/apply"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edited").value(true))
                .andExpect(jsonPath("$.rows[0].kind").value("SECTION"))
                .andExpect(jsonPath("$.rows[1].qty").value(2))
                .andExpect(jsonPath("$.hidden.CLIENT1[1]").value("price"));
        // Shablonni o'chirish; endi tiklash — 404
        send(delete("/api/orders/" + o + "/invoice-forms/template/CLIENT1"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.templates.length()").value(0));
        send(post("/api/orders/" + o + "/invoice-forms/template/CLIENT1/apply"), operator, "").andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_id = :o AND action IN ('order.invoiceTemplateSave', 'order.invoiceTemplateDelete')")
                .param("o", String.valueOf(o)).query(Long.class).single()).isEqualTo(2L);
    }

    /** O25: yig'ishdan oldingi faktura — FEFO taklifi (qoralama), zahira (navbatda), bo'linish va yetishmaslik. */
    @Test
    void invoiceFormsFefoBeforePicking() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long prod = product(p, "BY FEFO dori", "1000", 0, null, null);
        tx.executeWithoutResult(s -> {
            long late = ledger.createBatch(prod, "LOT-LATE", null, LocalDate.of(2029, 10, 31), Money.of("100"), false, "BQ", null);
            long early = ledger.createBatch(prod, "LOT-EARLY", null, LocalDate.of(2028, 4, 30), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-FEFO"), List.of(Move.in(p.main(), late, 30), Move.in(p.main(), early, 45)));
        });
        // Qoralama, qoldiqdan ko'p (80 > 75): taklif 45 + 30, yetishmaydi 5; hech narsa zahiralanmaydi
        long d = draft(operator, order(p, c, new long[][] {{prod, 80}}));
        mvc.perform(get("/api/orders/" + d + "/invoice-forms").cookie(operator))
                .andExpect(jsonPath("$.picked").value(false))
                .andExpect(jsonPath("$.fefo").value(false))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].series").doesNotExist());
        mvc.perform(get("/api/orders/" + d + "/invoice-forms").param("fefo", "true").cookie(operator))
                .andExpect(jsonPath("$.fefo").value(true))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[0].series").value("LOT-EARLY"))
                .andExpect(jsonPath("$.rows[0].expiry").value("30.04.2028"))
                .andExpect(jsonPath("$.rows[0].qty").value(45))
                .andExpect(jsonPath("$.rows[0].batchHint").value("PROPOSED"))
                .andExpect(jsonPath("$.rows[1].series").value("LOT-LATE"))
                .andExpect(jsonPath("$.rows[1].qty").value(30))
                .andExpect(jsonPath("$.rows[2].series").doesNotExist())
                .andExpect(jsonPath("$.rows[2].qty").value(5))
                .andExpect(jsonPath("$.rows[2].shortage").value(5));
        assertThat(jdbc.sql("SELECT count(*) FROM stock_reservation WHERE doc_id = :o").param("o", d).query(Long.class).single()).isZero();
        // Navbatda: faol zahiradan — 45 + 15, belgi RESERVED
        long q = draft(operator, order(p, c, new long[][] {{prod, 60}}));
        send(post("/api/orders/" + q + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        mvc.perform(get("/api/orders/" + q + "/invoice-forms").param("fefo", "true").cookie(operator))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].series").value("LOT-EARLY"))
                .andExpect(jsonPath("$.rows[0].qty").value(45))
                .andExpect(jsonPath("$.rows[0].batchHint").value("RESERVED"))
                .andExpect(jsonPath("$.rows[1].series").value("LOT-LATE"))
                .andExpect(jsonPath("$.rows[1].qty").value(15));
        // Endi qoralama taklifi zahiradan qolgan bo'sh qoldiqdan: 15 (LOT-LATE), yetishmaydi 65
        mvc.perform(get("/api/orders/" + d + "/invoice-forms").param("fefo", "true").cookie(operator))
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].series").value("LOT-LATE"))
                .andExpect(jsonPath("$.rows[0].qty").value(15))
                .andExpect(jsonPath("$.rows[1].shortage").value(65));
        // Excel: «(захира)» belgisi, izoh, sariq katak; mijoz fakturasi — o'zgarmaydi
        MvcResult x = mvc.perform(get("/api/orders/" + q + "/invoice-forms/WAREHOUSE/xlsx").param("fefo", "true").cookie(operator))
                .andExpect(status().isOk()).andReturn();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(x.getResponse().getContentAsByteArray()))) {
            var sh = wb.getSheetAt(0);
            assertThat(sh.getRow(4).getCell(0).getStringCellValue()).startsWith("Серия ва муддат — тизим таклифи (FEFO)");
            assertThat(sh.getRow(7).getCell(4).getStringCellValue()).isEqualTo("LOT-EARLY (захира)");
            assertThat(sh.getRow(7).getCell(4).getCellStyle().getFillPattern()).isEqualTo(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            assertThat(sh.getRow(8).getCell(5).getNumericCellValue()).isEqualTo(15.0);
        }
        assertThat(pdfText("/api/orders/" + q + "/invoice-forms/WAREHOUSE2/pdf?fefo=true", operator)).contains("LOT-EARLY (захира)",
                "тизим таклифи");
        assertThat(pdfText("/api/orders/" + d + "/invoice-forms/WAREHOUSE2/pdf?fefo=true", operator)).contains("LOT-LATE (таклиф)",
                "Етишмайди: 65");
        assertThat(pdfText("/api/orders/" + q + "/invoice-forms/CLIENT1/pdf?fefo=true", operator)).doesNotContain("захира");
    }

    /** O5: markirovka tayyor fayldan — oldindan ko'rish hech narsa saqlamaydi, qabul qilishda mos kelganlari yoziladi. */
    @Test
    void markingImportFromFilePreviewThenApply() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        long prod = product(p, "BY Fayl markirovka", "1000", 0, null, null);
        String ean = ean13();
        jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", prod).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", prod).param("b", ean).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "LOT-F", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-MF"), List.of(Move.in(p.main(), b, 20)));
        });
        long o = markedOrder(p, c, prod, 3, operator, keeper, picker);
        send(post("/api/marking/orders/" + o + "/start"), marker, "").andExpect(status().isOk());
        String k = "(01)0" + ean + "(21)%s(17)300531(10)LOT-F(91)D";
        // GS ajratgichli ko'rinish ham: 01…21…<GS>17…10…<GS>91D
        String gs = "010" + ean + "21F2<GS>17300531" + "10LOT-F<GS>91D";
        String csv = "Markirovka kodi;GTIN\n" + k.formatted("F1") + ";0" + ean + "\n" + k.formatted("F1") + ";\n"
                + gs + ";\n" + "(01)0" + ean + "(10)X;\n" + k.formatted("F3") + ";\n" + k.formatted("F4") + ";\n";
        var file = new org.springframework.mock.web.MockMultipartFile("file", "kodlar.csv", "text/csv",
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/marking/orders/" + o + "/import")
                        .file(file).with(csrf()).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.total").value(6))
                .andExpect(jsonPath("$.accepted").value(3))
                .andExpect(jsonPath("$.rows[0].row").value(2))
                .andExpect(jsonPath("$.rows[0].productName").value("BY Fayl markirovka"))
                .andExpect(jsonPath("$.rows[1].errorCode").value("marking.duplicateHere"))
                .andExpect(jsonPath("$.rows[2].ok").value(true))
                .andExpect(jsonPath("$.rows[3].errorCode").value("marking.format"))
                .andExpect(jsonPath("$.rows[5].errorCode").value("marking.lineFull"))
                .andExpect(jsonPath("$.rows[5].error", containsString("toʻliq")))
                .andExpect(jsonPath("$.work").doesNotExist());
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE order_id = :o").param("o", o).query(Long.class).single()).isZero();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/marking/orders/" + o + "/import")
                        .file(file).param("apply", "true").with(csrf()).cookie(marker))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.accepted").value(3))
                .andExpect(jsonPath("$.work.unitCodes").value(3))
                .andExpect(jsonPath("$.work.complete").value(true));
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE order_id = :o AND status = 'ACTIVE'").param("o", o)
                .query(Long.class).single()).isEqualTo(3L);
        // Qayta yuklash — hammasi takror; boshqa markirovkachi yuklay olmaydi
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/marking/orders/" + o + "/import")
                        .file(file).with(csrf()).cookie(loginAs("MARKER", p.branchId())))
                .andExpect(status().isForbidden());
        var empty = new org.springframework.mock.web.MockMultipartFile("file", "bosh.csv", "text/csv", "Markirovka kodi\n".getBytes());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/marking/orders/" + o + "/import")
                        .file(empty).with(csrf()).cookie(marker))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("marking.import.empty"));
        mvc.perform(get("/api/marking/import-template").cookie(marker)).andExpect(status().isOk());
    }

    /** E1: markirovkasiz qatorlarni yangi Markirovkachi tasdiqlaydi va yakunlaydi → «Hisobdan o'tkazilmoqda». */
    private void passMarking(long branchId, long o) throws Exception {
        Cookie m = loginAs("MARKER", branchId);
        // Q12-1: qatʼiy navbatda boshqa (eskiroq) buyurtma navbat boshida boʻlishi mumkin — bu yordamchi «navbatsiz berish»ni taqlid qiladi
        jdbc.sql("""
                UPDATE sales_order SET assigned_marker_id = (SELECT max(e.id) FROM employee e JOIN role r ON r.id = e.role_id
                                                             WHERE r.code = 'MARKER' AND e.branch_id = :b)
                WHERE id = :o""").param("b", branchId).param("o", o).update();
        send(post("/api/marking/orders/" + o + "/start"), m, "").andExpect(status().isOk());
        List<Long> lines = jdbc.sql("""
                SELECT l.id FROM sales_order_line l JOIN product p ON p.id = l.product_id JOIN sales_order so ON so.id = l.order_id
                WHERE l.order_id = :o AND NOT p.marked AND (so.repick_line_ids IS NULL OR l.id = ANY (so.repick_line_ids))""")
                .param("o", o).query(Long.class).list();
        String ids = lines.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        send(post("/api/marking/orders/" + o + "/confirm"), m, "{\"lineIds\":[" + ids + "]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.complete").value(true));
        send(post("/api/marking/orders/" + o + "/finish"), m, "").andExpect(jsonPath("$.status").value("CHECKING"));
    }

    /**
     * O26 (egasi 04.12.2026): kodlar egasi dori qatori bo'yicha — markirovkachi «Markirovkada» tanlaydi, rahbar yetkazilguncha; holat
     * Zaxirasiz / Qisman / To'liq; «Markirovka kodlari» hisobotida egasi qator bo'yicha; buyurtma bo'yicha tanlov qator tanlovlarini bekor
     * qiladi; parallel tanlov — bitta yozuv; audit.
     */
    @Test
    void lineCodesOwnerChosenByMarker() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        long[] prods = new long[2];
        String[] eans = new String[2];
        for (int i = 0; i < 2; i++) {
            long prod = product(p, "BY O26 qator " + i, "1000", 0, null, null);
            String ean = ean13();
            jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", prod).update();
            jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", prod).param("b", ean).update();
            String lot = "LOT-O26-" + i;
            tx.executeWithoutResult(st -> {
                long b = ledger.createBatch(prod, lot, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
                ledger.post(new DocRef("BQ", prod, "BQ-" + lot), List.of(Move.in(p.main(), b, 5)));
            });
            prods[i] = prod;
            eans[i] = ean;
        }
        long o = draft(operator, order(p, c, new long[][] {{prods[0], 1}, {prods[1], 1}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":10,\"markMinutes\":5}").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        long l0 = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o AND product_id = :p").param("o", o).param("p", prods[0])
                .query(Long.class).single();
        long l1 = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o AND product_id = :p").param("o", o).param("p", prods[1])
                .query(Long.class).single();
        // Perechisleniye → boshlang'ich taklif «Mijozga», zaxirasiz
        send(post("/api/marking/orders/" + o + "/start"), marker, "")
                .andExpect(jsonPath("$.codesMode").value("NONE"))
                .andExpect(jsonPath("$.lines[0].owner").value("CUSTOMER"))
                .andExpect(jsonPath("$.lines[0].ownerManual").value(false));
        String serial = "O26" + UniqueCodes.nextInt(100_000, 999_999);
        send(post("/api/marking/orders/" + o + "/scan"), marker, mark(eans[0], serial + "A", "LOT-O26-0", "D")).andExpect(status().isOk());
        send(post("/api/marking/orders/" + o + "/scan"), marker, mark(eans[1], serial + "B", "LOT-O26-1", "D")).andExpect(status().isOk());
        String path = "/api/marking/orders/" + o + "/lines/";
        // Operator — ruxsat yo'q; markirovkachi — qatorni «Zaxiraga» → «Qisman»
        send(post(path + l0 + "/owner"), operator, "{\"owner\":\"RESERVE\"}").andExpect(status().isForbidden());
        send(post(path + l0 + "/owner"), marker, "{\"owner\":\"RESERVE\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.codesMode").value("PARTIAL"))
                .andExpect(jsonPath("$.lines[?(@.lineId == " + l0 + ")].owner").value(hasItem("RESERVE")))
                .andExpect(jsonPath("$.lines[?(@.lineId == " + l0 + ")].ownerManual").value(hasItem(true)))
                .andExpect(jsonPath("$.lines[?(@.lineId == " + l1 + ")].owner").value(hasItem("CUSTOMER")));
        send(post(path + l1 + "/owner"), marker, "{\"owner\":\"RESERVE\"}").andExpect(jsonPath("$.codesMode").value("FULL"));
        mvc.perform(get("/api/orders/" + o).cookie(keeper))
                .andExpect(jsonPath("$.codesMode").value("FULL"))
                .andExpect(jsonPath("$.lineOwners.length()").value(2));
        // Parallel tanlov (ikki so'rov bir vaqtda) — qatorda bitta yozuv, natija ikkisidan biri
        var pool = uz.yuzplus.TestTenants.pool(2);
        try {
            var a = pool.submit(() -> send(post(path + l1 + "/owner"), marker, "{\"owner\":\"CUSTOMER\"}").andReturn());
            var b = pool.submit(() -> send(post(path + l1 + "/owner"), keeper, "{\"owner\":\"RESERVE\"}").andReturn());
            assertThat(a.get().getResponse().getStatus()).isEqualTo(200);
            assertThat(b.get().getResponse().getStatus()).isEqualTo(200);
        } finally {
            pool.shutdown();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_line_owner WHERE line_id = :l").param("l", l1).query(Long.class).single()).isEqualTo(1);
        send(post(path + l1 + "/owner"), marker, "{\"owner\":\"CUSTOMER\"}").andExpect(jsonPath("$.codesMode").value("PARTIAL"));
        // «Markirovka kodlari» hisoboti: egasi qator bo'yicha
        mvc.perform(get("/api/reports/marking-codes").param("q", serial).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.reserveOwned").value(1))
                .andExpect(jsonPath("$.customerOwned").value(1));
        // Audit: har o'zgarish
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'order.lineCodesOwner' AND entity_id = :o").param("o", String.valueOf(o))
                .query(Long.class).single()).isGreaterThanOrEqualTo(3);
        // Markirovka yakunlangach markirovkachi o'zgartira olmaydi, Ombor mudiri — yetkazilguncha mumkin
        mvc.perform(get("/api/marking/orders/" + o + "/verify-export").cookie(marker)).andExpect(status().isOk());
        send(post("/api/marking/orders/" + o + "/finish"), marker, "{\"verified\":true}").andExpect(jsonPath("$.status").value("CHECKING"));
        send(post(path + l1 + "/owner"), marker, "{\"owner\":\"RESERVE\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.codesOwnerMarkingOnly"));
        send(post(path + l1 + "/owner"), keeper, "{\"owner\":\"RESERVE\"}").andExpect(jsonPath("$.codesMode").value("FULL"));
        // Buyurtma bo'yicha tanlov — qator tanlovlari bekor, hammasi «Mijozga»
        send(post("/api/orders/" + o + "/codes-owner"), keeper, "{\"owner\":\"CUSTOMER\"}")
                .andExpect(jsonPath("$.codesMode").value("NONE"))
                .andExpect(jsonPath("$.lineOwners[0].manual").value(false));
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_line_owner WHERE order_id = :o").param("o", o).query(Long.class).single()).isZero();
    }

    /** E1 (07.11.2026): aralash buyurtma — markirovkali qator skanerlanadi, markirovkasizi tasdiqlanadi; hammasi markirovkasiz — tasdiq. */
    @Test
    void everyOrderPassesMarkingUnmarkedLinesConfirmed() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie marker = loginAs("MARKER", p.branchId());
        long plain = product(p, "BY Oddiy", "1000", 10, null, null);
        long markedProd = product(p, "BY Aralash markirovka", "1000", 0, null, null);
        String ean = ean13();
        jdbc.sql("UPDATE product SET marked = true WHERE id = :p").param("p", markedProd).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", markedProd).param("b", ean).update();
        tx.executeWithoutResult(st -> {
            long b = ledger.createBatch(markedProd, "LOT-AR", null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", markedProd, "BQ-AR"), List.of(Move.in(p.main(), b, 5)));
        });

        // Aralash: 1 markirovkali (2 dona) + 1 markirovkasiz
        long o = draft(operator, order(p, c, new long[][] {{markedProd, 2}, {plain, 3}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":10,\"markMinutes\":5}").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        long markedLine = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o AND product_id = :p").param("o", o).param("p", markedProd)
                .query(Long.class).single();
        long plainLine = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o AND product_id = :p").param("o", o).param("p", plain)
                .query(Long.class).single();
        mvc.perform(get("/api/marking/queue").cookie(marker))
                .andExpect(jsonPath("$[?(@.id == " + o + ")].lines").value(hasItem(1)))
                .andExpect(jsonPath("$[?(@.id == " + o + ")].unmarkedLines").value(hasItem(1)));
        send(post("/api/marking/orders/" + o + "/start"), marker, "")
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.unmarkedLines.length()").value(1))
                .andExpect(jsonPath("$.unmarkedLines[0].lineId").value(plainLine))
                .andExpect(jsonPath("$.unmarkedLines[0].confirmed").value(false))
                .andExpect(jsonPath("$.unmarkedOnly").value(false))
                .andExpect(jsonPath("$.complete").value(false));
        // Yig'ishdan to'g'ridan-to'g'ri Tekshiruvga o'tish yo'q
        send(post("/api/orders/" + o + "/check"), keeper, "{\"checkedLines\":[" + markedLine + "," + plainLine + "],\"places\":1}")
                .andExpect(status().isConflict());
        send(post("/api/marking/orders/" + o + "/scan"), marker, mark(ean, "AR1", "LOT-AR", "D")).andExpect(status().isOk());
        send(post("/api/marking/orders/" + o + "/scan"), marker, mark(ean, "AR2", "LOT-AR", "D")).andExpect(status().isOk());
        // Kodlar to'liq, lekin markirovkasiz qator tasdiqlanmagan
        send(post("/api/marking/orders/" + o + "/finish"), marker, "")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("marking.unconfirmed"));
        // Markirovkali qatorni «tasdiqlab» bo'lmaydi; boshqa xodim — yo'q
        send(post("/api/marking/orders/" + o + "/confirm"), marker, "{\"lineIds\":[" + markedLine + "]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("marking.confirmMarkedLine"));
        send(post("/api/marking/orders/" + o + "/confirm"), picker, "{\"lineIds\":[" + plainLine + "]}").andExpect(status().isForbidden());
        send(post("/api/marking/orders/" + o + "/confirm"), loginAs("MARKER", p.branchId()), "{\"lineIds\":[" + plainLine + "]}")
                .andExpect(status().isForbidden());
        send(post("/api/marking/orders/" + o + "/confirm"), marker, "{\"lineIds\":[" + plainLine + "]}")
                .andExpect(jsonPath("$.unmarkedLines[0].confirmed").value(true))
                .andExpect(jsonPath("$.complete").value(true));
        // Takror tasdiq — o'zgarishsiz
        send(post("/api/marking/orders/" + o + "/confirm"), marker, "{\"lineIds\":[" + plainLine + "]}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_mark_confirm WHERE order_id = :o").param("o", o).query(Long.class).single())
                .isEqualTo(1);
        mvc.perform(get("/api/marking/orders/" + o + "/verify-export").cookie(marker)).andExpect(status().isOk());
        send(post("/api/marking/orders/" + o + "/finish"), marker, "{\"verified\":true}").andExpect(jsonPath("$.status").value("CHECKING"));

        // Hammasi markirovkasiz — «Markirovkasiz — tasdiqlash»
        long o2 = draft(operator, order(p, c, new long[][] {{plain, 2}}));
        send(post("/api/orders/" + o2 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o2 + "/time"), keeper, "{\"pickMinutes\":10}").andExpect(status().isOk());
        send(post("/api/orders/" + o2 + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o2 + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        long line2 = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o").param("o", o2).query(Long.class).single();
        send(post("/api/marking/orders/" + o2 + "/start"), marker, "")
                .andExpect(jsonPath("$.lines.length()").value(0))
                .andExpect(jsonPath("$.unmarkedOnly").value(true))
                .andExpect(jsonPath("$.complete").value(false));
        send(post("/api/marking/orders/" + o2 + "/finish"), marker, "").andExpect(jsonPath("$.code").value("marking.unconfirmed"));
        send(post("/api/marking/orders/" + o2 + "/confirm"), marker, "{\"lineIds\":[" + line2 + "]}").andExpect(jsonPath("$.complete").value(true));
        send(post("/api/marking/orders/" + o2 + "/finish"), marker, "").andExpect(jsonPath("$.status").value("CHECKING"));
        // Tasdiq o'chirilmaydi / o'zgartirilmaydi
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM sales_order_mark_confirm WHERE order_id = :o").param("o", o2).update())
                .hasMessageContaining("oʻchirilmaydi");
    }

    /** Buyurtmani «Hujjatlashtirilmoqda»gacha olib boradi (joylar soni bilan). */
    private long documenting(Place p, long c, long prod, int qty, int places, String delivery, Cookie operator, Cookie keeper, Cookie picker)
            throws Exception {
        long o = draft(operator, order(p, c, new long[][] {{prod, qty}}).replace("\"DELIVERY\"", "\"" + delivery + "\""));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":10}").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        passMarking(p.branchId(), o);
        long line = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o").param("o", o).query(Long.class).single();
        send(post("/api/orders/" + o + "/check"), keeper, "{\"checkedLines\":[" + line + "],\"places\":" + places + "}")
                .andExpect(jsonPath("$.status").value("DOCUMENTING"));
        return o;
    }

    private String statusOf(long order) {
        return jdbc.sql("SELECT status FROM sales_order WHERE id = :o").param("o", order).query(String.class).single();
    }

    @Test
    void tripWithoutCapacityWaybillCancelAndPickup() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Reys", "1000", 50, null, null);
        long o1 = documenting(p, c, prod, 2, 2, "DELIVERY", operator, keeper, picker);
        long o2 = documenting(p, c, prod, 3, 2, "DELIVERY", operator, keeper, picker);
        long o3 = documenting(p, c, prod, 1, 1, "PICKUP", operator, keeper, picker);
        String plate = "01" + UniqueCodes.nextInt(100_000, 999_999);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model, has_refrigerator) VALUES (:b, :p, 'Damas', true) RETURNING id")
                .param("b", p.branchId()).param("p", plate).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Haydovchi Sinov', id, :b, 'x', false FROM role WHERE code = 'DRIVER'""")
                .param("l", "drv" + UniqueCodes.hex(8)).param("b", p.branchId()).update();
        long driver = jdbc.sql("SELECT id FROM employee WHERE full_name = 'Haydovchi Sinov' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();

        mvc.perform(get("/api/trips/ready").cookie(keeper))
                .andExpect(jsonPath("$[*].id", hasItem((int) o1)))
                .andExpect(jsonPath("$[?(@.id == " + o1 + ")].lines").value(hasItem(1)))
                .andExpect(jsonPath("$[?(@.id == " + o1 + ")].qty").value(hasItem(2)))
                .andExpect(jsonPath("$[?(@.id == " + o1 + ")].shortQty").value(hasItem(0)))
                .andExpect(jsonPath("$[?(@.id == " + o1 + ")].controlled").value(hasItem(false)))
                .andExpect(jsonPath("$[?(@.id == " + o1 + ")].readyAt").exists());
        mvc.perform(get("/api/trips/options").param("branchId", String.valueOf(p.branchId())).cookie(keeper))
                .andExpect(jsonPath("$.vehicles[0].hasRefrigerator").value(true))
                .andExpect(jsonPath("$.drivers[0].fullName").value("Haydovchi Sinov"));
        String body = "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today() + "\",\"orderIds\":[" + o1 + "," + o2 + "]}";
        send(post("/api/trips"), picker, body).andExpect(status().isForbidden());
        // E5 (07.11): reysni faqat Ombor mudiri tuzadi — Operator va Filial rahbari emas
        send(post("/api/trips"), operator, body).andExpect(status().isForbidden());
        send(post("/api/trips"), loginAs("BRANCH_MANAGER", p.branchId()), body).andExpect(status().isForbidden());
        send(post("/api/trips"), keeper, body.replace("[" + o1 + "," + o2 + "]", "[" + o1 + "," + o3 + "]"))
                .andExpect(jsonPath("$.code").value("trip.pickupInTrip"));
        MvcResult trip = send(post("/api/trips"), keeper, body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number", matchesPattern("RS-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.status").value("PLANNED"))
                .andExpect(jsonPath("$.places").value(4))
                .andExpect(jsonPath("$.stops[0].waybillNumber", matchesPattern("NK-[A-Z]{3}-\\d{6}")))
                .andReturn();
        long t1 = id(trip);
        assertThat(statusOf(o1)).isEqualTo("LOADING");
        mvc.perform(get("/api/trips").param("branchId", String.valueOf(p.branchId())).cookie(keeper))
                .andExpect(jsonPath("$[?(@.id == " + t1 + ")].plateNumber").value(hasItem(plate)))
                .andExpect(jsonPath("$[?(@.id == " + t1 + ")].refrigerator").value(hasItem(true)))
                .andExpect(jsonPath("$[?(@.id == " + t1 + ")].marked").value(hasItem(0)));
        String nk1 = jdbc.sql("SELECT waybill_number FROM sales_order WHERE id = :o").param("o", o1).query(String.class).single();
        // Nakladnoy — server PDF (raqam, mahsulot, miqdor, imzolar)
        assertThat(pdfText("/api/orders/" + o1 + "/waybill/pdf", keeper)).contains("Nakladnoy", nk1, "BY Reys", "Jami", "Qabul qildi")
                .doesNotContain("Takroriy nusxa");
        // Sozlamalar → Chop etish: yuk xati «Narxlarsiz» varianti va takroriy nusxa belgisi
        jdbc.sql("UPDATE print_setting SET invoice_variant = 'NOPRICE' WHERE id = 1").update();
        try {
            assertThat(pdfText("/api/orders/" + o1 + "/waybill/pdf", keeper)).contains(nk1, "Takroriy nusxa · 2").doesNotContain("Narx (QQS bilan)");
            jdbc.sql("UPDATE print_setting SET reprint_mark = false WHERE id = 1").update();
            assertThat(pdfText("/api/orders/" + o1 + "/waybill/pdf", keeper)).contains(nk1).doesNotContain("Takroriy nusxa");
        } finally {
            jdbc.sql("UPDATE print_setting SET invoice_variant = 'PRICE', reprint_mark = true WHERE id = 1").update();
        }
        assertThat(jdbc.sql("SELECT copies FROM print_log WHERE doc_type = 'NK' AND doc_number = :n").param("n", nk1).query(Integer.class).single())
                .isEqualTo(3);
        // Terish varag'i — server PDF (bir necha buyurtma jamlanadi)
        assertThat(pdfText("/api/orders/pick-sheet/pdf?ids=" + o1 + "," + o2, keeper)).contains("Terish varagʻi", "BY Reys", "2 buyurtma");
        mvc.perform(get("/api/orders/pick-sheet/pdf?ids=").cookie(keeper)).andExpect(status().is4xxClientError());
        // Yo'l varaqasi — server PDF
        assertThat(pdfText("/api/trips/" + t1 + "/sheet/pdf", keeper)).contains("Yoʻl varaqasi", nk1, "Haydovchi Sinov", "Shundan naqd");

        // Haydovchi band; bekor qilish → buyurtmalar qaytadi, NK saqlanadi
        long o4 = documenting(p, c, prod, 1, 1, "DELIVERY", operator, keeper, picker);
        mvc.perform(get("/api/orders/" + o4 + "/waybill/pdf").cookie(keeper))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.waybillNotIssued"));
        send(post("/api/trips"), keeper, body.replace("[" + o1 + "," + o2 + "]", "[" + o4 + "]"))
                .andExpect(jsonPath("$.code").value("trip.driverBusy"));
        send(post("/api/trips/" + t1 + "/cancel"), keeper, "{\"reason\":\"Mashina buzildi\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(statusOf(o1)).isEqualTo("DOCUMENTING");
        // V2-M4-7: javobgarlik limiti — haydovchida 500 (jurnal) + 0 tasdiqlanmagan qarz > 400 → reys berilmaydi; 0 — oʻchiq
        jdbc.sql("""
                INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount)
                VALUES (:b, 'OPENING', 'OPENING', :b, 'DRIVER', :d, 500)""").param("b", p.branchId()).param("d", driver).update();
        jdbc.sql("UPDATE app_setting SET value = 400 WHERE key = 'driverLimit'").update();
        try {
            send(post("/api/trips"), keeper, body.replace("[" + o1 + "," + o2 + "]", "[" + o1 + "]"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("trip.driverLimit"));
        } finally {
            jdbc.sql("UPDATE app_setting SET value = 0 WHERE key = 'driverLimit'").update();
        }
        long t2 = id(send(post("/api/trips"), keeper, body.replace("[" + o1 + "," + o2 + "]", "[" + o1 + "]")).andExpect(status().isCreated())
                .andReturn());
        assertThat(jdbc.sql("SELECT waybill_number FROM sales_order WHERE id = :o").param("o", o1).query(String.class).single()).isEqualTo(nk1);

        // Reysdagi yagona buyurtma bekor qilinsa — reys ham bekor
        send(post("/api/orders/" + o1 + "/cancel"), keeper, "{\"reason\":\"Mijoz voz kechdi\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", t2).query(String.class).single()).isEqualTo("CANCELLED");

        // O'zi olib ketadi — reyssiz nakladnoy
        send(post("/api/trips/pickup"), keeper, "{\"orderId\":" + o2 + "}").andExpect(jsonPath("$.code").value("trip.notPickup"));
        send(post("/api/trips/pickup"), keeper, "{\"orderId\":" + o3 + "}").andExpect(jsonPath("$.waybillNumber", matchesPattern("NK-[A-Z]{3}-\\d{6}")));
        assertThat(statusOf(o3)).isEqualTo("LOADING");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM trip WHERE id = :t").param("t", t1).update()).hasMessageContaining("oʻchirilmaydi");
    }

    @Test
    void addAndRemoveOrdersOnPlannedTrip() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Reys tahrir", "1000", 50, null, null);
        long o1 = documenting(p, c, prod, 1, 2, "DELIVERY", operator, keeper, picker);
        long o2 = documenting(p, c, prod, 1, 2, "DELIVERY", operator, keeper, picker);
        long o3 = documenting(p, c, prod, 1, 2, "DELIVERY", operator, keeper, picker);
        long o4 = documenting(p, c, prod, 1, 1, "PICKUP", operator, keeper, picker);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Damas') RETURNING id")
                .param("b", p.branchId()).param("p", "01" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        String login = "drv" + UniqueCodes.hex(8);
        long driver = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Haydovchi Tahrir', id, :b, 'x', false FROM role WHERE code = 'DRIVER' RETURNING id""")
                .param("l", login).param("b", p.branchId()).query(Long.class).single();
        long t = id(send(post("/api/trips"), keeper,
                "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today() + "\",\"orderIds\":[" + o1 + "]}")
                .andExpect(status().isCreated()).andReturn());

        // Qo'shish: ruxsat, «O'zi olib ketadi» emas (E6: sig'im tekshiruvi yo'q)
        send(post("/api/trips/" + t + "/orders"), picker, "{\"orderIds\":[" + o2 + "]}").andExpect(status().isForbidden());
        send(post("/api/trips/" + t + "/orders"), operator, "{\"orderIds\":[" + o2 + "]}").andExpect(status().isForbidden());
        send(post("/api/trips/" + t + "/orders"), keeper, "{\"orderIds\":[" + o4 + "]}").andExpect(jsonPath("$.code").value("trip.pickupInTrip"));
        assertThat(statusOf(o2)).isEqualTo("DOCUMENTING");
        send(post("/api/trips/" + t + "/orders"), keeper, "{\"orderIds\":[" + o2 + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places").value(4))
                .andExpect(jsonPath("$.stops.length()").value(2))
                .andExpect(jsonPath("$.stops[1].seq").value(2))
                .andExpect(jsonPath("$.stops[1].waybillNumber", matchesPattern("NK-[A-Z]{3}-\\d{6}")));
        assertThat(statusOf(o2)).isEqualTo("LOADING");
        // Boshqa reysdagi buyurtma qo'shilmaydi (holati «Yuklanmoqda»)
        send(post("/api/trips/" + t + "/orders"), keeper, "{\"orderIds\":[" + o2 + "]}").andExpect(status().is4xxClientError());

        // Olib tashlash: haydovchi qabul qilgan buyurtma — yo'q; qabul qilinmagan — «Hujjatlashtirilmoqda»ga, NK saqlanadi
        jdbc.sql("UPDATE trip_stop SET loaded_at = now() WHERE trip_id = :t AND order_id = :o").param("t", t).param("o", o1).update();
        send(post("/api/trips/" + t + "/orders/" + o1 + "/remove"), keeper, "{\"reason\":\"Joy yetmadi\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.stopLoaded"));
        String nk2 = jdbc.sql("SELECT waybill_number FROM sales_order WHERE id = :o").param("o", o2).query(String.class).single();
        send(post("/api/trips/" + t + "/orders/" + o2 + "/remove"), keeper, "{\"reason\":\"\"}").andExpect(status().isBadRequest());
        send(post("/api/trips/" + t + "/orders/" + o2 + "/remove"), keeper, "{\"reason\":\"Mijoz ertaga oladi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.places").value(2))
                .andExpect(jsonPath("$.stops.length()").value(1));
        assertThat(statusOf(o2)).isEqualTo("DOCUMENTING");
        assertThat(jdbc.sql("SELECT waybill_number FROM sales_order WHERE id = :o").param("o", o2).query(String.class).single()).isEqualTo(nk2);
        // Oxirgi buyurtma olib tashlanmaydi; qayta qo'shish mumkin (yangi tartib raqami)
        send(post("/api/trips/" + t + "/orders/" + o1 + "/remove"), keeper, "{\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("trip.stopLoaded"));
        jdbc.sql("UPDATE trip_stop SET loaded_at = NULL WHERE trip_id = :t AND order_id = :o").param("t", t).param("o", o1).update();
        send(post("/api/trips/" + t + "/orders/" + o1 + "/remove"), keeper, "{\"reason\":\"x\"}").andExpect(jsonPath("$.code").value("trip.lastOrder"));
        send(post("/api/trips/" + t + "/orders"), keeper, "{\"orderIds\":[" + o2 + "]}")
                .andExpect(jsonPath("$.stops[1].seq").value(3)).andExpect(jsonPath("$.places").value(4));

        // Prototip TripPage: bekatlar tartibi (sudrab) va sarlavha (sana, haydovchi, mashina, ekspeditor)
        long s1 = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND order_id = :o AND active").param("t", t).param("o", o1).query(Long.class).single();
        long s2 = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND order_id = :o AND active").param("t", t).param("o", o2).query(Long.class).single();
        send(post("/api/trips/" + t + "/stops/order"), keeper, "{\"stopIds\":[" + s2 + "]}").andExpect(jsonPath("$.code").value("trip.stopsMismatch"));
        send(post("/api/trips/" + t + "/stops/order"), operator, "{\"stopIds\":[" + s2 + "," + s1 + "]}").andExpect(status().isForbidden());
        send(post("/api/trips/" + t + "/stops/order"), keeper, "{\"stopIds\":[" + s2 + "," + s1 + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].orderId").value(o2))
                .andExpect(jsonPath("$.stops[0].seq").value(1))
                .andExpect(jsonPath("$.stops[1].orderId").value(o1))
                .andExpect(jsonPath("$.stops[1].seq").value(2))
                .andExpect(jsonPath("$.stops[0].lines").value(1));
        String head = "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"%s\",\"expeditor\":\"Ali Valiyev\"}";
        send(put("/api/trips/" + t), keeper, head.formatted(today().minusDays(1))).andExpect(jsonPath("$.code").value("trip.datePast"));
        send(put("/api/trips/" + t), keeper, head.formatted(today().plusDays(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expeditor").value("Ali Valiyev"))
                .andExpect(jsonPath("$.tripDate").value(today().plusDays(1).toString()))
                .andExpect(jsonPath("$.plateNumber").isNotEmpty());
        // V2-M4-7: haydovchini almashtirishda ham javobgarlik limiti; oʻsha haydovchi qolsa — tekshirilmaydi
        loginAs("DRIVER", p.branchId());
        long driver2 = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        for (long d : new long[] {driver, driver2}) {
            jdbc.sql("""
                    INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount)
                    VALUES (:b, 'OPENING', 'OPENING', :b, 'DRIVER', :d, 500)""").param("b", p.branchId()).param("d", d).update();
        }
        jdbc.sql("UPDATE app_setting SET value = 400 WHERE key = 'driverLimit'").update();
        try {
            send(put("/api/trips/" + t), keeper, head.replace("\"driverId\":" + driver, "\"driverId\":" + driver2).formatted(today().plusDays(1)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("trip.driverLimit"));
            send(put("/api/trips/" + t), keeper, head.formatted(today().plusDays(1))).andExpect(status().isOk());
        } finally {
            jdbc.sql("UPDATE app_setting SET value = 0 WHERE key = 'driverLimit'").update();
        }
        send(put("/api/trips/" + t), keeper, head.replace("\"driverId\":" + driver, "\"driverId\":" + driver2).formatted(today().plusDays(1)))
                .andExpect(status().isOk());

        // Bekor qilingan reys o'zgarmaydi
        send(post("/api/trips/" + t + "/cancel"), keeper, "{\"reason\":\"Mashina buzildi\"}").andExpect(jsonPath("$.status").value("CANCELLED"));
        send(post("/api/trips/" + t + "/orders"), keeper, "{\"orderIds\":[" + o3 + "]}").andExpect(jsonPath("$.code").value("trip.notEditable"));
    }

    /** S1: berilgan chegirma (E7) sotuv oʻtkazilganda sale.discount_total ga yoziladi (savdo hisoboti shundan oʻqiydi). */
    @Test
    void salePostingStoresDiscountTotal() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        // E8: mijozning standart chegirmasi 5% (tasdiqsiz) — 1000 → 950, 2 dona: chegirma 100,00
        jdbc.sql("UPDATE counterparty_branch_terms SET discount_pct = 5 WHERE counterparty_id = :c").param("c", c).update();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Chegirma sotuv", "1000", 20, null, null);
        long o1 = documenting(p, c, prod, 2, 2, "DELIVERY", operator, keeper, picker);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "10" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o1 + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":2}").andExpect(status().isOk());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());
        var sale = jdbc.sql("SELECT total::text AS total, discount_total::text AS discount FROM sale WHERE order_id = :o")
                .param("o", o1).query().singleRow();
        assertThat(sale.get("total")).isEqualTo("1900.00");
        assertThat(sale.get("discount")).isEqualTo("100.00");
    }

    /** KS5-3: kasr miqdorli (kg, aniqlik 3) buyurtma → sotuv: summa, chegirma, tannarx va mijoz qarzi = narx × miqdor / 1000, HALF_UP. */
    @Test
    void fractionalQtySaleUsesUnitScale() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        jdbc.sql("UPDATE counterparty_branch_terms SET discount_pct = 5 WHERE counterparty_id = :c").param("c", c).update();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long kg = jdbc.sql("INSERT INTO unit (name, short_name, scale) VALUES (:n, 'kg', 3) RETURNING id")
                .param("n", "Kilogramm KS5 " + UniqueCodes.hex(6)).query(Long.class).single();
        // 5,000 kg qoldiq (tannarx 100,00/kg); birlik qoldiq kiritilishidan oldin kg ga oʻtkaziladi
        long prod = product(p, "KS5 Shakar sotuv", "1000.01", 0, null, null);
        jdbc.sql("UPDATE product SET unit_id = :u WHERE id = :p").param("u", kg).param("p", prod).update();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(prod, "S-" + prod, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", prod, "BQ-TST-" + prod), List.of(Move.in(p.main(), b, 5000)));
        });
        // 1,250 kg: chegirma 5% → 950,0095 → narx 950,01; summa 950,01 × 1,25 = 1 187,5125 → 1 187,51
        long o1 = documenting(p, c, prod, 1250, 1, "DELIVERY", operator, keeper, picker);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "10" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o1 + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":1}").andExpect(status().isOk());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());
        var sale = jdbc.sql("SELECT id, total::text AS total, cost_total::text AS cost, discount_total::text AS discount FROM sale WHERE order_id = :o")
                .param("o", o1).query().singleRow();
        String price = jdbc.sql("SELECT price::text FROM sales_order_line WHERE order_id = :o").param("o", o1).query(String.class).single();
        String expected = Money.of(price).times(1250, 3).amount().toPlainString();
        assertThat(sale.get("total")).isEqualTo(expected);
        // Tannarx: 100,00 × 1,25 = 125,00; chegirma: (narxlar farqi) × 1,25, HALF_UP
        assertThat(sale.get("cost")).isEqualTo("125.00");
        String list = jdbc.sql("SELECT coalesce(list_price, price)::text FROM sales_order_line WHERE order_id = :o").param("o", o1)
                .query(String.class).single();
        assertThat(sale.get("discount")).isEqualTo(Money.of(list).minus(Money.of(price)).times(1250, 3).amount().toPlainString());
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'")
                .param("c", c).query(String.class).single()).isEqualTo(expected);
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM sale_line WHERE sale_id = :s").param("s", sale.get("id")).query(String.class).single())
                .isEqualTo(expected);
        // Buyurtma jamisi ham aniqlik bilan (narx × 1,25)
        assertThat(jdbc.sql("SELECT total::text FROM sales_order WHERE id = :o").param("o", o1).query(String.class).single())
                .isEqualTo(expected);
    }

    @Test
    void driverLoadsStartsTripAndSaleWritesStockDebtAndInvoice() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Sotuv", "1000", 20, null, null);
        long shipping = zoneOf(p.warehouseId(), "SHIPPING");
        long o1 = documenting(p, c, prod, 2, 2, "DELIVERY", operator, keeper, picker);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "10" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o1 + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();

        mvc.perform(get("/api/trips/mine").cookie(driverSession)).andExpect(jsonPath("$.id").value(trip));
        mvc.perform(get("/api/trips/mine").cookie(keeper)).andExpect(status().isForbidden());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(jsonPath("$.code").value("trip.notLoaded"));
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":3}")
                .andExpect(jsonPath("$.code").value("trip.loadReasonRequired"));
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":2}")
                .andExpect(jsonPath("$.stops[0].loadedAt").isNotEmpty());
        assertThat(qtyIn(shipping, prod)).isEqualTo(2);

        // Reysni boshlash: sotuv + HF, qoldiq Jo'natish zonasidan chiqadi, mijoz qarzi oshadi
        send(post("/api/trips/" + trip + "/start"), driverSession, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sales[0]", matchesPattern("SV-[A-Z]{3}-\\d{6}")));
        assertThat(statusOf(o1)).isEqualTo("IN_TRANSIT");
        mvc.perform(get("/api/orders/" + o1).cookie(keeper))
                .andExpect(jsonPath("$.holder").value("Haydovchi · Sinov DRIVER"))
                .andExpect(jsonPath("$.documents.saleStatus").value("POSTED"));
        assertThat(qtyIn(shipping, prod)).isZero();
        assertThat(qtyIn(p.main(), prod)).isEqualTo(18);
        var sale = jdbc.sql("SELECT invoice_number, total::text AS total, vat_total::text AS vat, cost_total::text AS cost FROM sale WHERE order_id = :o")
                .param("o", o1).query().singleRow();
        assertThat((String) sale.get("invoice_number")).matches("HF-[A-Z]{3}-\\d{6}");
        assertThat(sale.get("total")).isEqualTo("2000.00");
        assertThat(sale.get("vat")).isEqualTo("214.29");
        assertThat(sale.get("cost")).isEqualTo("200.00");
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("2000.00");
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", trip).query(String.class).single()).isEqualTo("IN_TRANSIT");
        send(post("/api/orders/" + o1 + "/cancel"), keeper, "{\"reason\":\"Kech\"}").andExpect(status().isConflict());
        assertThatThrownBy(() -> jdbc.sql("UPDATE sale SET total = 1 WHERE order_id = :o").param("o", o1).update()).hasMessageContaining("oʻzgarmaydi");

        // «Muammo bor»: boshqa haydovchi (bu buyurtma uning reysida emas) — holatni ochmaydigan 404; oʻz reysidagi — qabul
        Cookie otherDriver = loginAs("DRIVER", p.branchId());
        send(post("/api/orders/" + o1 + "/issues"), otherDriver, "{\"reason\":\"DAMAGED\"}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("error.notFound"));
        send(post("/api/orders/999999999/issues"), otherDriver, "{\"reason\":\"DAMAGED\"}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("error.notFound"));
        send(post("/api/orders/" + o1 + "/issues"), driverSession, "{\"reason\":\"DAMAGED\"}").andExpect(status().isCreated());

        // Yetkazildi: rasm majburiy, naqd ≤ summa; reys yakuni — naqd bor → «Qaytish kutilmoqda»
        send(post("/api/trips/" + trip + "/stops/" + stop + "/deliver"), driverSession, "{}").andExpect(jsonPath("$.code").value("trip.photoRequired"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.txt", "text/plain", new byte[] {1}))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isBadRequest());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", NOT_IMAGE))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.photoInvalid"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "imzo.png", "image/jpeg", PNG))
                        .param("signature", "true")
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT content_type FROM delivery_photo WHERE stop_id = :s AND kind = 'SIGNATURE'").param("s", stop)
                .query(String.class).single()).isEqualTo("image/png");
        // Bitta manzilga koʻpi bilan 10 ta rasm
        for (int i = 0; i < 8; i++) {
            jdbc.sql("""
                    INSERT INTO delivery_photo (stop_id, content_type, size_bytes, data, kind, created_by)
                    VALUES (:s, 'image/jpeg', 1, '\\x01', 'SIGNATURE', :by)""").param("s", stop).param("by", driver).update();
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.stopPhotoTooMany"));
        send(post("/api/trips/" + trip + "/stops/" + stop + "/deliver"), driverSession, "{\"cash\":\"5000\"}")
                .andExpect(jsonPath("$.code").value("trip.payOver"));
        send(post("/api/trips/" + trip + "/finish"), driverSession, "").andExpect(jsonPath("$.code").value("trip.stopsOpen"));
        send(post("/api/trips/" + trip + "/stops/" + stop + "/deliver"), driverSession, "{\"cash\":\"2000\"}")
                .andExpect(jsonPath("$.stops[0].outcome").value("DELIVERED"))
                .andExpect(jsonPath("$.stops[0].returned").doesNotExist())
                .andExpect(jsonPath("$.stops[0].cashCollected").value("2000.00"))
                .andExpect(jsonPath("$.stops[0].photos").value(1))
                .andExpect(jsonPath("$.stops[0].signed").value(true));
        assertThat(statusOf(o1)).isEqualTo("DELIVERED");
        send(post("/api/trips/" + trip + "/finish"), driverSession, "").andExpect(jsonPath("$.status").value("RETURN_WAIT"));

        // Yetkazilmadi: sotuv bekor, qarz teskari, tovar «Qaytmoqda» → Ombor mudiri sanab Karantinga (kam kelsa — muammo)
        Cookie driver2 = loginAs("DRIVER", p.branchId());
        long driver2Id = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long o3 = documenting(p, c, prod, 2, 1, "DELIVERY", operator, keeper, picker);
        MvcResult t3 = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver2Id + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o3 + "]}").andExpect(status().isCreated()).andReturn();
        long trip3 = id(t3);
        long stop3 = ((Number) JsonPath.read(t3.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip3 + "/stops/" + stop3 + "/load"), driver2, "{\"places\":1}").andExpect(status().isOk());
        send(post("/api/trips/" + trip3 + "/start"), driver2, "").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("4000.00");
        send(post("/api/trips/" + trip3 + "/stops/" + stop3 + "/undeliver"), driver2, "{\"reason\":\"Dorixona yopiq\"}")
                .andExpect(jsonPath("$.stops[0].outcome").value("UNDELIVERED"));
        assertThat(statusOf(o3)).isEqualTo("UNDELIVERED");
        assertThat(jdbc.sql("SELECT status FROM sale WHERE order_id = :o").param("o", o3).query(String.class).single()).isEqualTo("CANCELLED");
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("2000.00");
        send(post("/api/trips/" + trip3 + "/finish"), driver2, "").andExpect(jsonPath("$.status").value("RETURN_WAIT"));

        // «Qaytish kutilmoqda»da qotib qolgan reys (T12-audit №23): 4 soatdan keyin — Ombor mudiriga (tovar), kassirga (pul), haydovchiga
        java.time.Instant now = java.time.Instant.now();
        tripReminders.run(now);
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE dedup_key LIKE :k").param("k", "trip-return-%-" + trip3 + "-%")
                        .query(Long.class).single())
                .isZero();
        java.time.Instant later = now.plus(java.time.Duration.ofHours(5));
        tripReminders.run(later);
        String day = java.time.LocalDate.ofInstant(later, java.time.ZoneId.of("Asia/Tashkent")).toString();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM notification n JOIN employee e ON e.id = n.employee_id JOIN role r ON r.id = e.role_id
                        WHERE n.dedup_key = :k AND r.code = 'WAREHOUSE_MANAGER' AND e.branch_id = :b""")
                        .param("k", "trip-return-goods-" + trip3 + "-" + day)
                        .param("b", p.branchId())
                        .query(Long.class).single())
                .isPositive();
        assertThat(jdbc.sql("SELECT body FROM notification WHERE dedup_key = :k AND employee_id = :d")
                        .param("k", "trip-return-cash-" + trip + "-" + day)
                        .param("d", driver)
                        .query(String.class).single())
                .contains("2\u00A0000,00 soʻm");
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE dedup_key = :k").param("k", "trip-return-cash-" + trip3 + "-" + day)
                        .query(Long.class).single())
                .isZero();
        // Shu kunda qayta tekshiruv — takrorlanmaydi.
        tripReminders.run(later.plusSeconds(60));
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE dedup_key = :k AND employee_id = :d")
                        .param("k", "trip-return-goods-" + trip3 + "-" + day)
                        .param("d", driver2Id)
                        .query(Long.class).single())
                .isEqualTo(1);
        long ret = jdbc.sql("SELECT id FROM sales_return_pending WHERE order_id = :o").param("o", o3).query(Long.class).single();
        mvc.perform(get("/api/orders/returns").cookie(keeper)).andExpect(jsonPath("$[*].id", hasItem((int) ret)));
        // V2-M4-3: qaytgan tovar qabul qilinguncha haydovchi javobgarligida (ombordan olingan 2 ta, sotuv narxida 2 000)
        assertThat(jdbc.sql("""
                SELECT event || ':' || from_type || '>' || to_type || ':' || qty || ':' || value FROM custody_goods_entry WHERE pending_id = :r""")
                .param("r", ret).query(String.class).single())
                .isEqualTo("RETURN_TO_CARRY:WAREHOUSE>DRIVER:2:2000.00");
        mvc.perform(get("/api/custody/goods").param("branchId", String.valueOf(p.branchId())).cookie(driver2)).andExpect(status().isForbidden());
        Cookie goodsViewer = loginAs("BRANCH_MANAGER", p.branchId());
        mvc.perform(get("/api/custody/goods").param("branchId", String.valueOf(p.branchId())).cookie(goodsViewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.pendingId == " + ret + ")].openQty").value(hasItem(2)))
                .andExpect(jsonPath("$[?(@.pendingId == " + ret + ")].driverId").value(hasItem((int) driver2Id)));
        send(post("/api/orders/returns/" + ret + "/accept"), keeper, "{\"receivedQty\":3}").andExpect(status().isBadRequest());
        send(post("/api/orders/returns/" + ret + "/accept"), keeper, "{\"receivedQty\":1}").andExpect(status().isOk());
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(1);
        // 1 tasi keldi — omborga; 1 tasi (1 000) haydovchida qoladi
        assertThat(jdbc.sql("""
                SELECT string_agg(event || ':' || from_type || '>' || to_type || ':' || qty || ':' || value, ',' ORDER BY id) FROM custody_goods_entry
                WHERE pending_id = :r""").param("r", ret).query(String.class).single())
                .isEqualTo("RETURN_TO_CARRY:WAREHOUSE>DRIVER:2:2000.00,RETURN_RECEIVED:DRIVER>WAREHOUSE:1:1000.00");
        mvc.perform(get("/api/custody/goods").param("branchId", String.valueOf(p.branchId())).cookie(goodsViewer))
                .andExpect(jsonPath("$[?(@.pendingId == " + ret + ")].openQty").value(hasItem(1)))
                .andExpect(jsonPath("$[?(@.pendingId == " + ret + ")].received").value(hasItem(1)))
                .andExpect(jsonPath("$[?(@.pendingId == " + ret + ")].openValue").value(hasItem("1000.00")));
        assertThatThrownBy(() -> jdbc.sql("UPDATE custody_goods_entry SET qty = 2 WHERE pending_id = :r").param("r", ret).update())
                .hasMessageContaining("faqat qoʻshiladi");
        assertThat(jdbc.sql("SELECT count(*) FROM sales_order_issue WHERE order_id = :o AND reason = 'SHORTAGE'").param("o", o3).query(Long.class)
                        .single())
                .isEqualTo(1);

        // O'zi olib ketadi: nakladnoy → mijoz olib chiqdi
        long o2 = documenting(p, c, prod, 1, 1, "PICKUP", operator, keeper, picker);
        send(post("/api/trips/pickup/" + o2 + "/handover"), keeper, "").andExpect(status().isConflict());
        send(post("/api/trips/pickup"), keeper, "{\"orderId\":" + o2 + "}").andExpect(status().isOk());
        send(post("/api/trips/pickup/" + o2 + "/handover"), keeper, "").andExpect(jsonPath("$.sale", matchesPattern("SV-[A-Z]{3}-\\d{6}")));
        assertThat(statusOf(o2)).isEqualTo("DELIVERED");
        // «Topshirilgan» (prototip Shipping): o'zi olib ketdi — reyssiz
        mvc.perform(get("/api/trips/handed").cookie(keeper))
                .andExpect(jsonPath("$[?(@.orderId == " + o2 + ")].method").value(hasItem("PICKUP")));
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("3000.00");

        // Haydovchidagi pul → Kassir qabul qiladi: MT o'tkaziladi (eng eski qarzdan), kassaga tushadi, reys «Yakunlangan»
        Cookie cashier = loginAs("CASHIER", p.branchId());
        MvcResult accounts = mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(p.branchId())).cookie(cashier))
                .andExpect(jsonPath("$[0].kind").value("CASH"))
                .andExpect(jsonPath("$[1].kind").value("TERMINAL"))
                .andReturn();
        long kassa = ((Number) JsonPath.read(accounts.getResponse().getContentAsString(), "$[0].id")).longValue();
        long terminal = ((Number) JsonPath.read(accounts.getResponse().getContentAsString(), "$[1].id")).longValue();
        mvc.perform(get("/api/trips/cash").cookie(cashier)).andExpect(jsonPath("$[?(@.stopId == " + stop + ")].amount").value(hasItem("2000.00")));
        mvc.perform(get("/api/trips/cash").cookie(driverSession)).andExpect(status().isForbidden());
        send(post("/api/trips/cash/" + stop + "/accept"), cashier, "{\"accountId\":" + terminal + "}")
                .andExpect(jsonPath("$.code").value("payment.cashAccountRequired"));
        send(post("/api/trips/cash/" + stop + "/accept"), cashier, "{\"accountId\":" + kassa + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payment", matchesPattern("MT-[A-Z]{3}-\\d{6}")));
        send(post("/api/trips/cash/" + stop + "/accept"), cashier, "{\"accountId\":" + kassa + "}")
                .andExpect(jsonPath("$.code").value("trip.cashNotFound"));
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("1000.00");
        assertThat(jdbc.sql("SELECT balance::text FROM money_account WHERE id = :a").param("a", kassa).query(String.class).single())
                .isEqualTo("2000.00");
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", trip).query(String.class).single()).isEqualTo("DONE");
        // Haydovchi paneli «Yakunlangan reyslar» (SPEC 5.4): faqat o'z reyslari; faol reys (trip3 — qaytish kutilmoqda) yo'q
        mvc.perform(get("/api/trips/mine/history").cookie(driverSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(trip))
                .andExpect(jsonPath("$[0].status").value("DONE"))
                .andExpect(jsonPath("$[?(@.id == " + trip3 + ")]").isEmpty());
        mvc.perform(get("/api/trips/mine/history").cookie(driver2)).andExpect(jsonPath("$[?(@.id == " + trip + ")]").isEmpty());
        mvc.perform(get("/api/trips/mine/history").cookie(keeper)).andExpect(status().isForbidden());
    }

    @Test
    void partialDeliveryWritesReturnAtSalePriceReducesDebtAndClosesTripAfterAcceptance() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Qisman", "1000", 20, null, null);
        long o = documenting(p, c, prod, 5, 1, "DELIVERY", operator, keeper, picker);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "20" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":1}").andExpect(status().isOk());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());

        MvcResult lines = mvc.perform(get("/api/trips/" + trip + "/stops/" + stop + "/lines").cookie(driverSession))
                .andExpect(jsonPath("$[0].qty").value(5))
                .andExpect(jsonPath("$[0].price").value("1000.00"))
                .andReturn();
        mvc.perform(get("/api/trips/" + trip + "/stops/" + stop + "/lines").cookie(keeper)).andExpect(status().isForbidden());
        long saleLine = ((Number) JsonPath.read(lines.getResponse().getContentAsString(), "$[0].id")).longValue();
        String path = "/api/trips/" + trip + "/stops/" + stop + "/partial";
        String two = "{\"reason\":\"2 tasini olmadi\",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":2}]";

        // Rasm majburiy; hammasi qaytsa — «Yetkazilmadi»; 0 — xato; ko'p — xato
        send(post(path), driverSession, two + "}").andExpect(jsonPath("$.code").value("trip.photoRequired"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
        send(post(path), driverSession, two.replace("\"qty\":2", "\"qty\":5") + "}").andExpect(jsonPath("$.code").value("partial.allReturned"));
        send(post(path), driverSession, two.replace("\"qty\":2", "\"qty\":0") + "}").andExpect(jsonPath("$.code").value("partial.nothingReturned"));
        send(post(path), driverSession, two.replace("\"qty\":2", "\"qty\":6") + "}").andExpect(jsonPath("$.code").value("partial.qtyInvalid"));
        send(post(path), driverSession, two.replace("" + saleLine, "" + (saleLine + 100_000)) + "}")
                .andExpect(jsonPath("$.code").value("partial.qtyInvalid"));
        // Naqd qolgan summadan (3000) ko'p — butun amal qaytadi (QM yozilmaydi)
        send(post(path), driverSession, two + ",\"cash\":\"3500\"}").andExpect(jsonPath("$.code").value("trip.payOver"));
        assertThat(jdbc.sql("SELECT count(*) FROM sales_return WHERE order_id = :o").param("o", o).query(Long.class).single()).isZero();
        assertThat(statusOf(o)).isEqualTo("IN_TRANSIT");

        send(post(path), driverSession, two + ",\"cash\":\"1000\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].outcome").value("PARTIAL"))
                .andExpect(jsonPath("$.stops[0].returnNumber", matchesPattern("QM-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.stops[0].returnTotal").value("2000.00"))
                .andExpect(jsonPath("$.stops[0].returned.length()").value(1))
                .andExpect(jsonPath("$.stops[0].returned[0].saleLineId").value(saleLine))
                .andExpect(jsonPath("$.stops[0].returned[0].qty").value(2));
        assertThat(statusOf(o)).isEqualTo("DELIVERED");
        mvc.perform(get("/api/orders/" + o).cookie(keeper))
                .andExpect(jsonPath("$.documents.waybillNumber", matchesPattern("NK-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.documents.saleNumber", matchesPattern("SV-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.documents.invoiceNumber", matchesPattern("HF-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.documents.returnNumber", matchesPattern("QM-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.documents.returnTotal").value("2000.00"))
                .andExpect(jsonPath("$.documents.tripNumber", matchesPattern("RS-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.documents.driver").value("Sinov DRIVER"))
                .andExpect(jsonPath("$.holder").value("Yakunlangan"));
        // Hisob-faktura (chop etish, SPEC 300): sotuv qatorlari QQS bilan, tannarxsiz; PDF ham
        var sv = jdbc.sql("SELECT invoice_number, total::text AS total, vat_total::text AS vat, (total - vat_total)::text AS net FROM sale "
                        + "WHERE order_id = :o").param("o", o).query().singleRow();
        mvc.perform(get("/api/orders/" + o + "/invoice").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiceNumber").value(sv.get("invoice_number")))
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.total").value(sv.get("total")))
                .andExpect(jsonPath("$.vatTotal").value(sv.get("vat")))
                .andExpect(jsonPath("$.netTotal").value(sv.get("net")))
                .andExpect(jsonPath("$.lines[0].qty").value(5))
                .andExpect(jsonPath("$.lines[0].vatRate").value("12"))
                .andExpect(jsonPath("$.lines[0].cost").doesNotExist())
                // O11: rasmiy shakl — tomonlar rekvizitlari, birlik, jami soʻz bilan, reys
                .andExpect(jsonPath("$.seller.name").isNotEmpty())
                .andExpect(jsonPath("$.buyer.tin").isNotEmpty())
                .andExpect(jsonPath("$.lines[0].unit").isNotEmpty())
                .andExpect(jsonPath("$.lines[0].markCount").value(0))
                .andExpect(jsonPath("$.markCount").value(0))
                .andExpect(jsonPath("$.missingIkpu").isNumber())
                .andExpect(jsonPath("$.totalInWords", matchesPattern("^[A-Z].* soʻm \\d{2} tiyin$")))
                .andExpect(jsonPath("$.tripNumber", matchesPattern("RS-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.driver").value("Sinov DRIVER"));
        mvc.perform(get("/api/orders/" + o + "/invoice").cookie(driverSession)).andExpect(status().isForbidden());
        assertThat(pdfText("/api/orders/" + o + "/invoice/pdf", keeper)).contains("HISOB-FAKTURA", (String) sv.get("invoice_number"), "QQS", "Jami",
                        "Rahbar", "Bosh buxgalter", "MXIK", "XARIDOR", "summa (QQS bilan)", "tiyin")
                .doesNotContain("Takroriy nusxa");
        assertThat(pdfText("/api/orders/" + o + "/invoice/pdf", keeper)).contains("Takroriy nusxa · 2");
        // Yetkazilgandan keyin (zahira yechilgan) nakladnoy va TTN partiyalari sotuv qatorlaridan
        String soldBatch = jdbc.sql("SELECT b.number FROM sale_line sl JOIN sale s ON s.id = sl.sale_id JOIN batch b ON b.id = sl.batch_id "
                + "WHERE s.order_id = :o ORDER BY sl.id LIMIT 1").param("o", o).query(String.class).single();
        assertThat(pdfText("/api/orders/" + o + "/ttn/pdf", keeper)).contains("TTN", soldBatch);
        assertThat(pdfText("/api/orders/" + o + "/waybill/pdf", keeper)).contains(soldBatch);
        // O11: ommaviy chop etish (reys boʻyicha) va Excel
        assertThat(pdfText("/api/orders/invoices/pdf?ids=" + o + "," + o + ",999999999", keeper)).contains("HISOB-FAKTURA",
                (String) sv.get("invoice_number"));
        mvc.perform(get("/api/orders/invoices/pdf").param("ids", java.util.stream.LongStream.rangeClosed(1, 51).mapToObj(String::valueOf)
                        .collect(java.util.stream.Collectors.joining(","))).cookie(keeper))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.invoiceBulkSize"));
        byte[] xlsx = mvc.perform(get("/api/orders/" + o + "/invoice/xlsx").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition",
                        containsString((String) sv.get("invoice_number"))))
                .andReturn().getResponse().getContentAsByteArray();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).contains("HISOB-FAKTURA");
        }
        var qm = jdbc.sql("SELECT total::text AS total, vat_total::text AS vat, cost_total::text AS cost FROM sales_return WHERE order_id = :o")
                .param("o", o).query().singleRow();
        assertThat(qm.get("total")).isEqualTo("2000.00");
        assertThat(qm.get("vat")).isEqualTo("214.29");
        assertThat(qm.get("cost")).isEqualTo("200.00");
        // Sotuv o'zgarmaydi (5 000), qarz = 5 000 − 2 000
        assertThat(jdbc.sql("SELECT total::text FROM sale WHERE order_id = :o").param("o", o).query(String.class).single()).isEqualTo("5000.00");
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("3000.00");
        send(post(path), driverSession, two + "}").andExpect(jsonPath("$.code").value("trip.stopDone"));
        // Uzilgan soʻrov takrori (409) dan keyin mobil navbat reysni qayta oʻqiydi: qaytgan qatorlar va naqd — solishtirish uchun
        mvc.perform(get("/api/trips/mine").cookie(driverSession))
                .andExpect(jsonPath("$.id").value(trip))
                .andExpect(jsonPath("$.stops[0].outcome").value("PARTIAL"))
                .andExpect(jsonPath("$.stops[0].cashCollected").value("1000.00"))
                .andExpect(jsonPath("$.stops[0].returned[0].saleLineId").value(saleLine))
                .andExpect(jsonPath("$.stops[0].returned[0].qty").value(2));
        assertThatThrownBy(() -> jdbc.sql("UPDATE sales_return SET total = 1 WHERE order_id = :o").param("o", o).update())
                .hasMessageContaining("faqat qo");

        // Reys yakuni — qaytgan tovar kutilmoqda; Ombor mudiri sanab Karantinga qabul qilgach — «Yakunlangan»
        send(post("/api/trips/" + trip + "/finish"), driverSession, "").andExpect(jsonPath("$.status").value("RETURN_WAIT"));
        long ret = jdbc.sql("SELECT id FROM sales_return_pending WHERE order_id = :o AND return_id IS NOT NULL").param("o", o).query(Long.class).single();
        send(post("/api/orders/returns/" + ret + "/accept"), keeper, "{\"receivedQty\":2}").andExpect(status().isOk());
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM stock_move WHERE doc_type = 'QM' AND batch_id IN (SELECT id FROM batch WHERE product_id = :p)")
                        .param("p", prod).query(Long.class).single())
                .isEqualTo(1);
        // Naqd (1 000) hali qabul qilinmagan — reys yopilmaydi
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", trip).query(String.class).single()).isEqualTo("RETURN_WAIT");

        // Kassa (prototip `Cash`): reys bo'yicha qabul — kam sanalsa izoh majburiy, MT sanalgan summaga yoziladi
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long kassa = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", p.branchId()).param("c", "K-" + UniqueCodes.hex(8)).query(Long.class).single();
        String accept = "/api/trips/" + trip + "/cash/accept";
        send(post(accept), cashier, "{\"accountId\":" + kassa + ",\"received\":\"800\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("trip.cashNoteRequired"));
        send(post(accept), cashier, "{\"accountId\":" + kassa + ",\"received\":\"-1\"}")
                .andExpect(jsonPath("$.code").value("trip.cashReceivedInvalid"));
        send(post(accept), cashier, "{\"accountId\":" + kassa + ",\"received\":\"abc\"}")
                .andExpect(jsonPath("$.code").value("trip.cashReceivedInvalid"));
        send(post(accept), driverSession, "{\"accountId\":" + kassa + ",\"received\":\"1000\"}").andExpect(status().isForbidden());
        // KT1: kam bo'lsa farq sababi majburiy — bu yerda (a) «Mijoz to'lamagan»
        send(post(accept), cashier, "{\"accountId\":" + kassa + ",\"received\":\"800,00\",\"note\":\"200 soʻm kam\"}")
                .andExpect(jsonPath("$.code").value("trip.cashReasonRequired"));
        send(post(accept), cashier, "{\"accountId\":" + kassa + ",\"received\":\"800,00\",\"note\":\"200 soʻm kam\",\"unpaid\":[{\"stopId\":"
                + stop + ",\"amount\":\"200\"}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unpaid").value("200.00"))
                .andExpect(jsonPath("$.shortage").value("0.00"))
                .andExpect(jsonPath("$.expected").value("1000.00"))
                .andExpect(jsonPath("$.received").value("800.00"))
                .andExpect(jsonPath("$.diff").value("-200.00"))
                .andExpect(jsonPath("$.payments[0]", matchesPattern("MT-[A-Z]{3}-\\d{6}")));
        send(post(accept), cashier, "{\"accountId\":" + kassa + ",\"received\":\"800\",\"note\":\"x\"}")
                .andExpect(jsonPath("$.code").value("trip.cashNotFound"));
        mvc.perform(get("/api/trips/cash").cookie(cashier)).andExpect(jsonPath("$[?(@.tripId == " + trip + ")]").isEmpty());
        assertThat(jdbc.sql("SELECT sum(amount)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", c)
                        .query(String.class).single())
                .isEqualTo("2200.00");
        assertThat(jdbc.sql("SELECT diff::text || '|' || note FROM trip_cash_accept WHERE trip_id = :t").param("t", trip).query(String.class).single())
                .isEqualTo("-200.00|200 soʻm kam");
        assertThat(jdbc.sql("SELECT cash_collected::text FROM trip_stop WHERE id = :s").param("s", stop).query(String.class).single()).isEqualTo("800.00");
        assertThatThrownBy(() -> jdbc.sql("UPDATE trip_cash_accept SET note = 'y' WHERE trip_id = :t").param("t", trip).update())
                .hasMessageContaining("faqat qo");
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", trip).query(String.class).single()).isEqualTo("DONE");
        // Kassalar ro'yxati: bugungi kirim, mas'ul, qoldiq
        mvc.perform(get("/api/cash/overview").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").isNotEmpty())
                .andExpect(jsonPath("$.cards[?(@.id == " + kassa + ")].todayIn").value(hasItem("800.00")))
                .andExpect(jsonPath("$.cards[?(@.id == " + kassa + ")].todayOut").value(hasItem("0.00")))
                .andExpect(jsonPath("$.cards[?(@.id == " + kassa + ")].balance").value(hasItem("800.00")))
                .andExpect(jsonPath("$.cards[*].branchId", everyItem(is((int) p.branchId()))));
        mvc.perform(get("/api/cash/overview").param("branchId", String.valueOf(p.branchId() + 100_000)).cookie(cashier))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/cash/overview").cookie(driverSession)).andExpect(status().isForbidden());
        // Reysdagi qaytgan miqdor: bir sotuv qatori ikki QM qatoriga boʻlinsa yigʻiladi (2 + 1); reyssiz (mijozdan) QM kirmaydi.
        // (Reys QM ni bekor qilib boʻlmaydi — V74 guard; soʻrovdagi cancelled_at sharti himoya uchun.)
        long qm1 = jdbc.sql("SELECT id FROM sales_return WHERE order_id = :o").param("o", o).query(Long.class).single();
        String extraLine = """
                INSERT INTO sales_return_line (return_id, sale_line_id, product_id, batch_id, qty, price, amount, vat_rate, vat_amount, cost)
                SELECT :r, sale_line_id, product_id, batch_id, 1, price, price, vat_rate, 0, 0 FROM sales_return_line WHERE return_id = :q""";
        jdbc.sql(extraLine).param("r", qm1).param("q", qm1).update();
        long qmNoTrip = jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, trip_id, return_date, total,
                                          vat_total, cost_total, reason, created_by)
                SELECT :n, sale_id, order_id, branch_id, warehouse_id, customer_id, NULL, return_date, total, vat_total, cost_total, reason,
                       created_by FROM sales_return WHERE id = :q RETURNING id""")
                .param("n", "QM-T-" + UniqueCodes.hex(8)).param("q", qm1).query(Long.class).single();
        jdbc.sql(extraLine + " AND id = (SELECT min(id) FROM sales_return_line WHERE return_id = :q)").param("r", qmNoTrip).param("q", qm1).update();
        mvc.perform(get("/api/trips/" + trip).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops.length()").value(1))
                .andExpect(jsonPath("$.stops[0].returned.length()").value(1))
                .andExpect(jsonPath("$.stops[0].returned[0].saleLineId").value(saleLine))
                .andExpect(jsonPath("$.stops[0].returned[0].qty").value(3));
    }

    @Test
    void batchPriceAppliesByFefoPlanWithWeightedAverage() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long a = product(p, "BY Partiya narxi", "2000", 0, null, null);
        long[] b = new long[2];
        tx.executeWithoutResult(s -> {
            b[0] = ledger.createBatch(a, "PN-1", null, LocalDate.now().plusYears(1), Money.of("1000"), false, "BQ", null);
            b[1] = ledger.createBatch(a, "PN-2", null, LocalDate.now().plusYears(2), Money.of("1000"), false, "BQ", null);
            ledger.post(new DocRef("BQ", a, "BQ-TST-" + a), List.of(Move.in(p.main(), b[0], 2), Move.in(p.main(), b[1], 5)));
        });
        long doc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                VALUES (:n, :b, :d, :e, 'APPROVED') RETURNING id""")
                .param("n", "NO-T-" + UniqueCodes.hex(8))
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today()))
                .param("e", employee())
                .query(Long.class)
                .single();
        jdbc.sql("""
                INSERT INTO batch_price (batch_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                SELECT :bt, id, :b, :d, 1500, :doc FROM price_type WHERE base""")
                .param("bt", b[0])
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today()))
                .param("doc", doc)
                .update();
        // 4 dona: FEFO — 2 × 1500 (PN-1, partiya narxi) + 2 × 2000 (PN-2, mahsulot narxi) → 1750
        long order = draft(operator, order(p, c, new long[][] {{a, 4}}));
        mvc.perform(get("/api/orders/" + order).cookie(operator))
                .andExpect(jsonPath("$.total").value("7000.00"))
                .andExpect(jsonPath("$.priceChanged").value(false));
        send(post("/api/orders/" + order + "/submit"), operator, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.lines[0].price").value("1750.00"))
                .andExpect(jsonPath("$.total").value("7000.00"))
                .andExpect(jsonPath("$.lines[0].reserved[0].batch").value("PN-1"));
        // 1 dona — faqat PN-1 qolmadi (zahirada) → PN-2, mahsulot narxi
        long second = draft(operator, order(p, c, new long[][] {{a, 1}}));
        mvc.perform(get("/api/orders/" + second).cookie(operator)).andExpect(jsonPath("$.total").value("2000.00"));
    }

    /** EQ4: narx faqat «Kirim boʻyicha» (partiya narxi) qoʻyilgan mahsulot katalogda «narx yoʻq» chiqmasin — FEFO partiyasi narxi. */
    @Test
    void catalogShowsBatchPriceWhenProductHasOnlyReceiptPrice() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        String name = "EQ4 kirim narxi " + UniqueCodes.hex(6);
        long a = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text)
                SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", UniqueCodes.productCode())
                .param("n", name)
                .query(Long.class)
                .single();
        long[] b = new long[2];
        tx.executeWithoutResult(s -> {
            b[0] = ledger.createBatch(a, "EQ4-1", null, LocalDate.now().plusYears(1), Money.of("1000"), false, "BQ", null);
            b[1] = ledger.createBatch(a, "EQ4-2", null, LocalDate.now().plusYears(2), Money.of("1000"), false, "BQ", null);
            ledger.post(new DocRef("BQ", a, "BQ-TST-" + a), List.of(Move.in(p.main(), b[0], 3), Move.in(p.main(), b[1], 5)));
        });
        long doc = jdbc.sql("""
                INSERT INTO price_change (number, branch_id, effective_from, created_by, status)
                VALUES (:n, :b, :d, :e, 'APPROVED') RETURNING id""")
                .param("n", "NO-T-" + UniqueCodes.hex(8))
                .param("b", p.branchId())
                .param("d", java.sql.Date.valueOf(today()))
                .param("e", employee())
                .query(Long.class)
                .single();
        for (int i = 0; i < 2; i++) {
            jdbc.sql("""
                    INSERT INTO batch_price (batch_id, price_type_id, branch_id, effective_from, amount, price_change_id)
                    SELECT :bt, id, :b, :d, :amt, :doc FROM price_type WHERE base""")
                    .param("bt", b[i])
                    .param("b", p.branchId())
                    .param("d", java.sql.Date.valueOf(today()))
                    .param("amt", i == 0 ? 80500 : 90000)
                    .param("doc", doc)
                    .update();
        }
        // FEFO: birinchi sotiladigan partiya — EQ4-1 (80 500); mahsulot narxi umuman yoʻq
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(p.warehouseId())).param("productIds", String.valueOf(a))
                        .cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].productId").value(a))
                .andExpect(jsonPath("$.items[0].available").value(8))
                .andExpect(jsonPath("$.items[0].price").value("80500.00"));
    }

    /** O10b/c: kodlar egasi (standart to'lov turidan, qo'lda o'zgartirish) → yetkazilganda «Zaxira kodlar» → ishlatildi / hisobdan chiqarish. */
    @Test
    void codesOwnerAndReserveCodesOnDelivery() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie accountant = loginAs("ACCOUNTANT", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Zaxira kod", "1000", 20, null, null);
        long o = documenting(p, c, prod, 2, 1, "DELIVERY", operator, keeper, picker);
        // Perechisleniye → standart «Mijoz nomiga»; Operator o'zgartira olmaydi; Ombor mudiri — «Zaxira kodlarga»
        mvc.perform(get("/api/orders/" + o).cookie(keeper))
                .andExpect(jsonPath("$.codesOwner").value("CUSTOMER"))
                .andExpect(jsonPath("$.codesOwnerManual").value(false));
        send(post("/api/orders/" + o + "/codes-owner"), operator, "{\"owner\":\"RESERVE\"}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o + "/codes-owner"), keeper, "{\"owner\":\"RESERVE\"}")
                .andExpect(jsonPath("$.codesOwner").value("RESERVE"))
                .andExpect(jsonPath("$.codesOwnerManual").value(true));
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "40" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":1}").andExpect(status().isOk());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());
        // Sotilgan kodlar (markirovka zanjiri boshqa testlarda) — to'g'ridan-to'g'ri
        String serial = "Z" + UniqueCodes.nextInt(100_000, 999_999);
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_raw, status, scanned_by,
                                              closed_by, closed_at)
                SELECT :o, sl.order_line_id, sl.batch_id, '04601234567893', :s || g, 'L1', 'D', '(01)04601234567893(21)' || :s || g,
                       '0104601234567893' || '21' || :s || g || chr(29) || '93Ab1c', 'SOLD', so.created_by, so.created_by, now()
                FROM sale_line sl JOIN sale sa ON sa.id = sl.sale_id JOIN sales_order so ON so.id = sa.order_id
                CROSS JOIN generate_series(1, 2) g WHERE sa.order_id = :o""")
                .param("o", o).param("s", serial).update();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
        send(post("/api/trips/" + trip + "/stops/" + stop + "/deliver"), driverSession, "{}").andExpect(status().isOk());
        assertThat(statusOf(o)).isEqualTo("DELIVERED");
        // Yopilgan buyurtmada egasi o'zgarmaydi
        send(post("/api/orders/" + o + "/codes-owner"), keeper, "{\"owner\":\"CUSTOMER\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.codesOwnerClosed"));

        // Zaxiraga ketgan kodlar mijoz kartochkasida («Mijoz nomiga») ko'rinmaydi
        mvc.perform(get("/api/marking/customer-codes").param("customerId", String.valueOf(c)).cookie(operator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/marking/customer-codes").param("customerId", String.valueOf(c)).cookie(picker)).andExpect(status().isForbidden());
        // «Zaxira kodlar»: Buxgalter ko'radi, Operator — yo'q; boshqa filial — ko'rinmaydi
        MvcResult list = mvc.perform(get("/api/reserve-codes").param("q", serial).cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.inReserve").value(2))
                .andExpect(jsonPath("$.items[0].status").value("IN_RESERVE"))
                .andExpect(jsonPath("$.items[0].customer").isNotEmpty())
                .andReturn();
        mvc.perform(get("/api/reserve-codes").cookie(operator)).andExpect(status().isForbidden());
        Place other = place();
        mvc.perform(get("/api/reserve-codes").param("q", serial).cookie(loginAs("WAREHOUSE_MANAGER", other.branchId())))
                .andExpect(jsonPath("$.total").value(0));
        long z1 = ((Number) JsonPath.read(list.getResponse().getContentAsString(), "$.items[0].id")).longValue();
        long z2 = ((Number) JsonPath.read(list.getResponse().getContentAsString(), "$.items[1].id")).longValue();
        send(post("/api/reserve-codes/" + z1 + "/use"), keeper, "{\"note\":\" \"}").andExpect(status().isBadRequest());
        send(post("/api/reserve-codes/" + z1 + "/use"), keeper, "{\"note\":\"Naqd mijoz D-12 ga\"}").andExpect(status().isOk());
        send(post("/api/reserve-codes/" + z1 + "/write-off"), keeper, "{\"note\":\"Takror\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("zcodes.closed"));
        send(post("/api/reserve-codes/" + z2 + "/write-off"), accountant, "{\"note\":\"Saplayn: yaroqsiz\"}").andExpect(status().isOk());
        mvc.perform(get("/api/reserve-codes").param("q", serial).param("status", "USED").cookie(keeper))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].note").value("Naqd mijoz D-12 ga"))
                .andExpect(jsonPath("$.used").value(1))
                .andExpect(jsonPath("$.writtenOff").value(1));
        mvc.perform(get("/api/reserve-codes/export").param("q", serial).cookie(keeper)).andExpect(status().isOk());
        // O10g «Markirovka kodlari» hisoboti: egasi va zaxira holati bilan; egasi filtri; Excel; Operator — ruxsat yo'q
        mvc.perform(get("/api/reports/marking-codes").param("q", serial).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.reserveOwned").value(2))
                .andExpect(jsonPath("$.customerOwned").value(0))
                .andExpect(jsonPath("$.sold").value(2))
                .andExpect(jsonPath("$.items[0].owner").value("RESERVE"))
                .andExpect(jsonPath("$.items[0].status").value("SOLD"))
                .andExpect(jsonPath("$.items[0].reserveStatus").isNotEmpty());
        mvc.perform(get("/api/reports/marking-codes").param("q", serial).param("owner", "CUSTOMER").cookie(accountant))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/reports/marking-codes").param("q", serial).cookie(loginAs("WAREHOUSE_MANAGER", other.branchId())))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/reports/marking-codes/export").param("q", serial).cookie(accountant)).andExpect(status().isOk());
        mvc.perform(get("/api/reports/marking-codes").cookie(operator)).andExpect(status().isForbidden());
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM reserve_code WHERE id = :z").param("z", z1).update()).hasMessageContaining("oʻchirilmaydi");
        assertThatThrownBy(() -> jdbc.sql("UPDATE reserve_code SET status = 'IN_RESERVE' WHERE id = :z").param("z", z1).update())
                .hasMessageContaining("oʻzgarmaydi");
    }

    /** Yetkazilgan, kodlari «Zaxira kodlarga» tushgan buyurtma (T8-3 testlari uchun): {@code codes} ta kod, partiya «L1». */
    private record ReserveOrder(long orderId, long productId, String serial) {}

    private ReserveOrder reserveOrder(Place p, int codes) throws Exception {
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Guruh kod", "1000", 20, null, null);
        long o = documenting(p, c, prod, 2, 1, "DELIVERY", operator, keeper, picker);
        send(post("/api/orders/" + o + "/codes-owner"), keeper, "{\"owner\":\"RESERVE\"}").andExpect(status().isOk());
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "40" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":1}").andExpect(status().isOk());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());
        String serial = "G" + UniqueCodes.nextInt(100_000, 999_999);
        jdbc.sql("""
                INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_raw, status, scanned_by,
                                              closed_by, closed_at)
                SELECT :o, sl.order_line_id, sl.batch_id, '04601234567893', :s || lpad(g::text, 3, '0'), 'L1', 'D',
                       '(01)04601234567893(21)' || :s || lpad(g::text, 3, '0'),
                       '0104601234567893' || '21' || :s || lpad(g::text, 3, '0') || chr(29) || '93Ab1c', 'SOLD', so.created_by, so.created_by, now()
                FROM sale_line sl JOIN sale sa ON sa.id = sl.sale_id JOIN sales_order so ON so.id = sa.order_id
                CROSS JOIN generate_series(1, :n) g WHERE sa.order_id = :o""")
                .param("o", o).param("s", serial).param("n", codes).update();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
        send(post("/api/trips/" + trip + "/stops/" + stop + "/deliver"), driverSession, "{}").andExpect(status().isOk());
        return new ReserveOrder(o, prod, serial);
    }

    /** T8-3: guruhli roʻyxat, guruh kodlari, ommaviy «Ishlatildi»/«Hisobdan chiqarish» (hammasi yoki hech biri), audit, filial. */
    @Test
    void reserveCodesGroupedAndBulkClosed() throws Exception {
        Place p = place();
        ReserveOrder r = reserveOrder(p, 6);
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie operator = loginAs("OPERATOR", p.branchId());
        mvc.perform(get("/api/reserve-codes/groups").param("q", r.serial()).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(r.orderId()))
                .andExpect(jsonPath("$.items[0].productId").value(r.productId()))
                .andExpect(jsonPath("$.items[0].batch").value("L1"))
                .andExpect(jsonPath("$.items[0].total").value(6))
                .andExpect(jsonPath("$.items[0].inReserve").value(6))
                .andExpect(jsonPath("$.inReserve").value(6));
        MvcResult codes = mvc.perform(get("/api/reserve-codes/group-codes").param("orderId", String.valueOf(r.orderId()))
                        .param("productId", String.valueOf(r.productId())).param("batch", "L1").param("status", "IN_RESERVE").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[0].serial").value(r.serial() + "001"))
                .andReturn();
        List<Number> ids = JsonPath.read(codes.getResponse().getContentAsString(), "$[*].id");
        long z1 = ids.get(0).longValue();
        long z2 = ids.get(1).longValue();
        // Boshqa filial: guruh ham, kodlar ham koʻrinmaydi; id bilan — 404; guruh bilan — hech narsa yopilmaydi
        Cookie stranger = loginAs("WAREHOUSE_MANAGER", place().branchId());
        mvc.perform(get("/api/reserve-codes/groups").param("q", r.serial()).cookie(stranger)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/reserve-codes/group-codes").param("orderId", String.valueOf(r.orderId()))
                        .param("productId", String.valueOf(r.productId())).param("batch", "L1").cookie(stranger))
                .andExpect(jsonPath("$.length()").value(0));
        send(post("/api/reserve-codes/bulk/use"), stranger, "{\"ids\":[" + z1 + "],\"note\":\"x\"}").andExpect(status().isNotFound());
        String group = "{\"orderId\":" + r.orderId() + ",\"productId\":" + r.productId() + ",\"batch\":\"L1\"}";
        send(post("/api/reserve-codes/bulk/use"), stranger, "{\"groups\":[" + group + "],\"note\":\"x\"}").andExpect(status().isConflict());
        // Ruxsat va izoh
        send(post("/api/reserve-codes/bulk/use"), operator, "{\"ids\":[" + z1 + "],\"note\":\"x\"}").andExpect(status().isForbidden());
        send(post("/api/reserve-codes/bulk/use"), keeper, "{\"ids\":[" + z1 + "],\"note\":\" \"}").andExpect(status().isBadRequest());
        // Alohida 2 ta kod — «Ishlatildi» (bitta izoh)
        send(post("/api/reserve-codes/bulk/use"), keeper, "{\"ids\":[" + z1 + "," + z2 + "," + z1 + "],\"note\":\"Naqd mijozga\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(2));
        // Yopilgan kod tanlovda bo'lsa — hech biri yopilmaydi (hammasi yoki hech biri)
        long z3 = ids.get(2).longValue();
        send(post("/api/reserve-codes/bulk/write-off"), keeper, "{\"ids\":[" + z3 + "," + z1 + "],\"note\":\"Yaroqsiz\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("zcodes.closed"));
        assertThat(jdbc.sql("SELECT status FROM reserve_code WHERE id = :z").param("z", z3).query(String.class).single()).isEqualTo("IN_RESERVE");
        // Excel — tanlov bo'yicha
        mvc.perform(post("/api/reserve-codes/export-selected").with(csrf()).cookie(keeper).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groups\":[" + group + "]}"))
                .andExpect(status().isOk());
        // Guruh tanlovi — qolgan 4 ta «Zaxirada» dagi kod hisobdan chiqadi; audit har kod uchun
        send(post("/api/reserve-codes/bulk/write-off"), keeper, "{\"groups\":[" + group + "],\"note\":\"Saplayn: yaroqsiz\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(4));
        mvc.perform(get("/api/reserve-codes/groups").param("q", r.serial()).cookie(keeper))
                .andExpect(jsonPath("$.items[0].inReserve").value(0))
                .andExpect(jsonPath("$.items[0].used").value(2))
                .andExpect(jsonPath("$.items[0].writtenOff").value(4));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE entity_type = 'reserve_code' AND entity_id IN (:ids)""")
                .param("ids", ids.stream().map(String::valueOf).toList()).query(Long.class).single()).isEqualTo(6L);
    }

    /** T8-3: bir guruhni ikki kishi bir vaqtda yopsa — bittasi oʻtadi, ikkinchisi 409; kod ikki marta yopilmaydi. */
    @Test
    void reserveBulkCloseIsSafeUnderConcurrency() throws Exception {
        Place p = place();
        ReserveOrder r = reserveOrder(p, 5);
        Cookie a = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie b = loginAs("ACCOUNTANT", p.branchId());
        String body = "{\"groups\":[{\"orderId\":" + r.orderId() + ",\"productId\":" + r.productId() + ",\"batch\":\"L1\"}],\"note\":\"Parallel\"}";
        MvcResult codes = mvc.perform(get("/api/reserve-codes/group-codes").param("orderId", String.valueOf(r.orderId()))
                        .param("productId", String.valueOf(r.productId())).param("batch", "L1").cookie(a))
                .andReturn();
        List<Number> ids = JsonPath.read(codes.getResponse().getContentAsString(), "$[*].id");
        String idsBody = "{\"ids\":" + ids + ",\"note\":\"Parallel\"}";
        var pool = uz.yuzplus.TestTenants.pool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            var f1 = pool.submit(() -> {
                start.await();
                return send(post("/api/reserve-codes/bulk/use"), a, body).andReturn().getResponse().getStatus();
            });
            var f2 = pool.submit(() -> {
                start.await();
                return send(post("/api/reserve-codes/bulk/write-off"), b, idsBody).andReturn().getResponse().getStatus();
            });
            start.countDown();
            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
        List<String> st = jdbc.sql("SELECT DISTINCT status FROM reserve_code WHERE id IN (:ids)")
                .param("ids", ids.stream().map(Number::longValue).toList()).query(String.class).list();
        assertThat(st).hasSize(1).doesNotContain("IN_RESERVE");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_type = 'reserve_code' AND entity_id IN (:ids)")
                .param("ids", ids.stream().map(String::valueOf).toList()).query(Long.class).single()).isEqualTo(5L);
    }

    /**
     * O10d: «Yuklanmoqda» da faktura vazifasi (Perechisleniye yoki kodlar «Mijoz nomiga»); naqd + zaxira — yo'q, egasi «Mijoz nomiga» ga
     * o'zgarsa — ochiladi. Fayl turi/hajmi, «Yuborildi» uchun e-faktura + TTN fayllari va raqam/sana majburiy, yakuniy holat, ruxsatlar, filial.
     */
    @Test
    void invoiceQueueOpensOnLoadingNeedsFilesAndIsFinal() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie accountant = loginAs("ACCOUNTANT", p.branchId());
        loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Faktura navbat", "1000", 20, null, null);
        long transfer = documenting(p, c, prod, 2, 1, "DELIVERY", operator, keeper, picker);
        // Naqd buyurtma — kodlar standart «Zaxira kodlarga»
        long cash = draft(operator, order(p, c, new long[][] {{prod, 1}}).replace("\"TRANSFER\"", "\"CASH\""));
        send(post("/api/orders/" + cash + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + cash + "/time"), keeper, "{\"pickMinutes\":10}").andExpect(status().isOk());
        send(post("/api/orders/" + cash + "/pick/start"), picker, "").andExpect(status().isOk());
        send(post("/api/orders/" + cash + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
        passMarking(p.branchId(), cash);
        long cashLine = jdbc.sql("SELECT id FROM sales_order_line WHERE order_id = :o").param("o", cash).query(Long.class).single();
        send(post("/api/orders/" + cash + "/check"), keeper, "{\"checkedLines\":[" + cashLine + "],\"places\":1}")
                .andExpect(jsonPath("$.status").value("DOCUMENTING"));
        assertThat(jdbc.sql("SELECT count(*) FROM invoice_task WHERE order_id IN (:o)").param("o", List.of(transfer, cash)).query(Long.class).single())
                .isZero();
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "50" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        long trip = id(send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + transfer + "," + cash + "]}").andExpect(status().isCreated()).andReturn());
        assertThat(statusOf(transfer)).isEqualTo("LOADING");
        String number = jdbc.sql("SELECT number FROM sales_order WHERE id = :o").param("o", transfer).query(String.class).single();
        String cashNumber = jdbc.sql("SELECT number FROM sales_order WHERE id = :o").param("o", cash).query(String.class).single();
        MvcResult q = mvc.perform(get("/api/invoice-tasks").param("q", number).cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.pending").value(1))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].orderStatus").value("LOADING"))
                .andExpect(jsonPath("$.items[0].codesOwner").value("CUSTOMER"))
                .andExpect(jsonPath("$.items[0].invoiceNumber").doesNotExist())
                .andExpect(jsonPath("$.items[0].hasEfakturaFile").value(false))
                .andReturn();
        long task = ((Number) JsonPath.read(q.getResponse().getContentAsString(), "$.items[0].id")).longValue();
        mvc.perform(get("/api/invoice-tasks").param("q", cashNumber).cookie(accountant)).andExpect(jsonPath("$.total").value(0));
        // S1: qidiruvsiz (yengil soʻrov) va holat filtri bilan — jami soni yorliqlardan
        mvc.perform(get("/api/invoice-tasks").cookie(accountant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").exists());
        mvc.perform(get("/api/invoice-tasks").param("status", "PENDING").cookie(accountant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.status == 'SENT')]").isEmpty());
        // Naqd buyurtma egasi «Mijoz nomiga» ga o'zgarsa — vazifa ochiladi
        send(post("/api/orders/" + cash + "/codes-owner"), keeper, "{\"owner\":\"CUSTOMER\"}").andExpect(status().isOk());
        mvc.perform(get("/api/invoice-tasks").param("q", cashNumber).cookie(accountant)).andExpect(jsonPath("$.total").value(1));
        // Ruxsatlar va filial
        mvc.perform(get("/api/invoice-tasks").cookie(operator)).andExpect(status().isForbidden());
        Place other = place();
        Cookie otherAccountant = loginAs("ACCOUNTANT", other.branchId());
        mvc.perform(get("/api/invoice-tasks").param("q", number).cookie(otherAccountant)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/invoice-tasks/" + task).cookie(otherAccountant)).andExpect(status().isNotFound());
        // HF hali yo'q (sotuv o'tkazilmagan) — 404; kodlar .xlsx — bor
        mvc.perform(get("/api/invoice-tasks/" + task + "/invoice/pdf").cookie(accountant)).andExpect(status().isNotFound());
        mvc.perform(get("/api/invoice-tasks/" + task + "/codes").cookie(accountant)).andExpect(status().isOk());
        // O10e TTN: buyurtma, faktura vazifasi va reys bo'yicha PDF; boshqa filial — 404
        mvc.perform(get("/api/invoice-tasks/" + task + "/ttn/pdf").cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Type",
                        org.hamcrest.Matchers.containsString("pdf")));
        mvc.perform(get("/api/orders/" + transfer + "/ttn/pdf").cookie(operator)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/ttn/pdf").param("tripId", String.valueOf(trip)).cookie(keeper)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/ttn/pdf").param("tripId", String.valueOf(trip)).cookie(otherAccountant)).andExpect(status().isNotFound());

        byte[] pdf = "%PDF-1.4 sinov".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};
        var upload = (java.util.function.BiFunction<String, org.springframework.mock.web.MockMultipartFile, org.springframework.test.web.servlet.ResultActions>) (
                kind, file) -> {
            try {
                return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/invoice-tasks/" + task + "/files")
                        .file(file).param("kind", kind).with(csrf()).cookie(accountant));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        // Turi notoʻgʻri (matn; kengaytmasi .pdf, mazmuni — yo'q)
        upload.apply("EFAKTURA", new org.springframework.mock.web.MockMultipartFile("file", "f.txt", "text/plain", new byte[] {1, 2}))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invoiceTask.fileType"));
        upload.apply("EFAKTURA", new org.springframework.mock.web.MockMultipartFile("file", "f.pdf", "application/pdf", new byte[] {1, 2, 3, 4}))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invoiceTask.fileType"));
        byte[] big = new byte[10 * 1024 * 1024 + 1];
        big[0] = '%';
        big[1] = 'P';
        big[2] = 'D';
        big[3] = 'F';
        upload.apply("TTN", new org.springframework.mock.web.MockMultipartFile("file", "big.pdf", "application/pdf", big))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invoiceTask.fileSize"));
        String body = "{\"efakturaNumber\":\"EF-777\",\"efakturaDate\":\"" + today() + "\"}";
        send(post("/api/invoice-tasks/" + task + "/sent"), accountant, body)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invoiceTask.efakturaFileRequired"));
        upload.apply("EFAKTURA", new org.springframework.mock.web.MockMultipartFile("file", "e-faktura.pdf", "application/pdf", pdf))
                .andExpect(status().isCreated());
        send(post("/api/invoice-tasks/" + task + "/sent"), accountant, body)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invoiceTask.ttnFileRequired"));
        upload.apply("TTN", new org.springframework.mock.web.MockMultipartFile("file", "ttn.png", "image/png", png)).andExpect(status().isCreated());
        send(post("/api/invoice-tasks/" + task + "/sent"), operator, body).andExpect(status().isForbidden());
        send(post("/api/invoice-tasks/" + task + "/sent"), accountant, "{\"efakturaNumber\":\" \",\"efakturaDate\":\"" + today() + "\"}")
                .andExpect(status().isBadRequest());
        send(post("/api/invoice-tasks/" + task + "/sent"), accountant, "{\"efakturaNumber\":\"EF-777\",\"efakturaDate\":\""
                + LocalDate.now(java.time.ZoneId.of("Asia/Tashkent")).plusDays(2) + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invoiceTask.futureDate"));
        send(post("/api/invoice-tasks/" + task + "/sent"), accountant, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.efakturaNumber").value("EF-777"))
                .andExpect(jsonPath("$.sentBy").isNotEmpty());
        send(post("/api/invoice-tasks/" + task + "/sent"), accountant, body)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("invoiceTask.alreadySent"));
        upload.apply("TTN", new org.springframework.mock.web.MockMultipartFile("file", "ttn2.png", "image/png", png))
                .andExpect(status().isConflict());
        // Buyurtma kartochkasi «Hujjatlar»: Operator (orders.view) ko'radi va yuklab oladi
        MvcResult d = mvc.perform(get("/api/invoice-tasks/by-order/" + transfer).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.task.status").value("SENT"))
                .andExpect(jsonPath("$.files.length()").value(2))
                .andReturn();
        List<Number> efIds = JsonPath.read(d.getResponse().getContentAsString(), "$.files[?(@.kind == 'EFAKTURA')].id");
        long fileId = efIds.getFirst().longValue();
        mvc.perform(get("/api/invoice-tasks/files/" + fileId).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Security-Policy", containsString("sandbox")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(pdf));
        mvc.perform(get("/api/invoice-tasks/files/" + fileId).cookie(otherAccountant)).andExpect(status().isNotFound());
        mvc.perform(get("/api/invoice-tasks").param("q", number).param("status", "SENT").cookie(accountant))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.sent").value(1));
        // O10f «Buxgalter natijasi»: yuborilgan 1 ta, navbatda — naqd buyurtmaning vazifasi
        mvc.perform(get("/api/reports/accountants").cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total.sent").value(1))
                .andExpect(jsonPath("$.total.late").value(0))
                .andExpect(jsonPath("$.rows[0].sent").value(1))
                .andExpect(jsonPath("$.queue").value(1));
        mvc.perform(get("/api/reports/accountants").cookie(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/reports/accountants/export").cookie(accountant)).andExpect(status().isOk());
        assertThatThrownBy(() -> jdbc.sql("UPDATE invoice_task SET status = 'PENDING' WHERE id = :t").param("t", task).update())
                .hasMessageContaining("oʻzgarmaydi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM invoice_task_file WHERE task_id = :t").param("t", task).update()).isNotNull();
    }

    /** Reys orqali to'liq yetkazilgan buyurtma (DELIVERED); qaytadi — buyurtma id. */
    private long delivered(Place p, long c, long prod, int qty, Cookie operator, Cookie keeper, Cookie picker) throws Exception {
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long o = documenting(p, c, prod, qty, 1, "DELIVERY", operator, keeper, picker);
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "30" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        MvcResult t = send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o + "]}").andExpect(status().isCreated()).andReturn();
        long trip = id(t);
        long stop = ((Number) JsonPath.read(t.getResponse().getContentAsString(), "$.stops[0].id")).longValue();
        send(post("/api/trips/" + trip + "/stops/" + stop + "/load"), driverSession, "{\"places\":1}").andExpect(status().isOk());
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
        send(post("/api/trips/" + trip + "/stops/" + stop + "/deliver"), driverSession, "{}").andExpect(status().isOk());
        assertThat(statusOf(o)).isEqualTo("DELIVERED");
        return o;
    }

    @Test
    void pickupHandoverDeliversOnceAndOpensCustomerReturn() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Ozi olib ketadi", "1000", 20, null, null);
        long o = documenting(p, c, prod, 2, 1, "PICKUP", operator, keeper, picker);
        send(post("/api/trips/pickup"), keeper, "{\"orderId\":" + o + "}").andExpect(status().isOk());
        assertThat(statusOf(o)).isEqualTo("LOADING");

        // Ikki marta bosish (parallel): aniq bittasi o'tadi, sotuv va qarz bir marta
        var pool = uz.yuzplus.TestTenants.pool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        var conflict = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                int code = send(post("/api/trips/pickup/" + o + "/handover"), keeper, "").andReturn().getResponse().getStatus();
                if (code == 200) {
                    ok.incrementAndGet();
                } else if (code == 409) {
                    conflict.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(1);
        assertThat(conflict.get()).isEqualTo(1);
        assertThat(statusOf(o)).isEqualTo("DELIVERED");
        assertThat(jdbc.sql("SELECT count(*) FROM sale WHERE order_id = :o AND status = 'POSTED' AND trip_id IS NULL").param("o", o)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(debtOf(c)).isEqualTo("2000.00");
        long sale = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single();
        String saleNo = jdbc.sql("SELECT number FROM sale WHERE id = :s").param("s", sale).query(String.class).single();

        // Mijoz qaytarishi (QM) ro'yxatida chiqadi va qaytarib bo'ladi
        mvc.perform(get("/api/customer-returns/sales").param("customerId", "" + c).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + sale + ")].returnableLines").value(hasItem(1)));
        MvcResult ls = mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator))
                .andExpect(jsonPath("$[0].left").value(2))
                .andReturn();
        long saleLine = ((Number) JsonPath.read(ls.getResponse().getContentAsString(), "$[0].saleLineId")).longValue();
        send(post("/api/customer-returns"), operator,
                "{\"saleId\":" + sale + ",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":1,\"reason\":\"DAMAGED\"}]}")
                .andExpect(status().isCreated());

        // Oldin «Yo'lda» da qolib ketgan pickup (sotuvi bor): qayta bosish yangi sotuvsiz «Yetkazildi» ga o'tkazadi
        long o2 = documenting(p, c, prod, 1, 1, "PICKUP", operator, keeper, picker);
        send(post("/api/trips/pickup"), keeper, "{\"orderId\":" + o2 + "}").andExpect(status().isOk());
        long keeperId = jdbc.sql("SELECT id FROM employee WHERE branch_id = :b AND full_name = 'Sinov WAREHOUSE_MANAGER' ORDER BY id LIMIT 1")
                .param("b", p.branchId()).query(Long.class).single();
        tx.execute(s -> dispatch.ship(new uz.yuzplus.shared.security.Actor(keeperId, p.branchId(), false), o2, null));
        assertThat(statusOf(o2)).isEqualTo("IN_TRANSIT");
        String debt = debtOf(c);
        String sale2 = jdbc.sql("SELECT number FROM sale WHERE order_id = :o").param("o", o2).query(String.class).single();
        Cookie foreign = loginAs("WAREHOUSE_MANAGER", place().branchId());
        send(post("/api/trips/pickup/" + o2 + "/handover"), foreign, "").andExpect(status().isNotFound());
        send(post("/api/trips/pickup/" + o2 + "/handover"), keeper, "").andExpect(jsonPath("$.sale").value(sale2));
        assertThat(statusOf(o2)).isEqualTo("DELIVERED");
        // QM muddati asl topshirish (sotuv) vaqtidan sanaladi, tiklangan paytdan emas; auditda sabab
        assertThat(jdbc.sql("""
                SELECT o.status_changed_at = s.created_at FROM sales_order o JOIN sale s ON s.order_id = o.id WHERE o.id = :o""")
                .param("o", o2).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT reason FROM audit_log WHERE action = 'order.delivered' AND entity_id = :o ORDER BY id DESC LIMIT 1")
                .param("o", "" + o2).query(String.class).single()).contains("tiklandi");
        assertThat(jdbc.sql("SELECT reason FROM audit_log WHERE action = 'order.delivered' AND entity_id = :o ORDER BY id DESC LIMIT 1")
                .param("o", "" + o).query(String.class).optional().orElse(null)).isNull();
        assertThat(debtOf(c)).isEqualTo(debt);
        assertThat(jdbc.sql("SELECT count(*) FROM sale WHERE order_id = :o").param("o", o2).query(Long.class).single()).isEqualTo(1);
        send(post("/api/trips/pickup/" + o2 + "/handover"), keeper, "").andExpect(status().isConflict());
        assertThat(saleNo).isNotEqualTo(sale2);
    }

    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder proofRequest(long order, Cookie session,
            String name, String phone, int photos, boolean signature) {
        var b = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/pickup/" + order + "/handover-proof");
        for (int i = 0; i < photos; i++) {
            b.file(new org.springframework.mock.web.MockMultipartFile("photos", "r" + i + ".png", "image/png", PNG));
        }
        if (signature) {
            b.file(new org.springframework.mock.web.MockMultipartFile("signature", "imzo.png", "image/png", PNG));
        }
        if (name != null) {
            b.param("receiverName", name);
        }
        if (phone != null) {
            b.param("receiverPhone", phone);
        }
        b.with(csrf()).cookie(session);
        return b;
    }

    /** OLIB-RASM: «Yangi imkoniyatlar» yoqilganda topshirish faqat isbot bilan; ikki marta (parallel) bosish — bitta sotuv va isbot. */
    @Test
    void pickupHandoverWithProof() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Olib ketish isboti", "1000", 20, null, null);
        long o = documenting(p, c, prod, 2, 1, "PICKUP", operator, keeper, picker);
        send(post("/api/trips/pickup"), keeper, "{\"orderId\":" + o + "}").andExpect(status().isOk());

        // kalit oʻchiq — isbotli yoʻl ishlamaydi (eski oqim oʻzgarmaydi)
        mvc.perform(proofRequest(o, keeper, "Dilshod Karimov", null, 1, false)).andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            // eski (isbotsiz) topshirish endi rad etiladi
            send(post("/api/trips/pickup/" + o + "/handover"), keeper, "").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("pickup.photoRequired"));
            // rasmsiz / ismsiz / notoʻgʻri fayl / koʻp rasm — 400, sotuv yozilmaydi
            mvc.perform(proofRequest(o, keeper, "Dilshod Karimov", null, 0, false)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("pickup.photoRequired"));
            mvc.perform(proofRequest(o, keeper, "  ", null, 1, false)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("pickup.receiverRequired"));
            mvc.perform(proofRequest(o, keeper, null, null, 1, false)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("pickup.receiverRequired"));
            mvc.perform(proofRequest(o, keeper, "Dilshod", "telefon", 1, false)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("pickup.phoneInvalid"));
            mvc.perform(proofRequest(o, keeper, "Dilshod", null, 4, false)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("pickup.tooManyPhotos"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/pickup/" + o + "/handover-proof")
                            .file(new org.springframework.mock.web.MockMultipartFile("photos", "x.png", "image/png", "<svg/>".getBytes()))
                            .param("receiverName", "Dilshod").with(csrf()).cookie(keeper))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("trip.photoInvalid"));
            assertThat(statusOf(o)).isEqualTo("LOADING");
            assertThat(jdbc.sql("SELECT count(*) FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single()).isZero();
            // boshqa filial — topilmaydi
            Cookie foreign = loginAs("WAREHOUSE_MANAGER", place().branchId());
            mvc.perform(proofRequest(o, foreign, "Dilshod", null, 1, false)).andExpect(status().isNotFound());

            // ikki marta bosish (parallel): ikkalasi ham oʻsha sotuv raqamini oladi, sotuv/isbot/rasm — bir marta
            var pool = uz.yuzplus.TestTenants.pool(2);
            var go = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<String>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    MvcResult r = mvc.perform(proofRequest(o, keeper, " Dilshod Karimov ", "+998 90 123 45 67", 2, true)).andReturn();
                    assertThat(r.getResponse().getStatus()).isEqualTo(200);
                    return JsonPath.read(r.getResponse().getContentAsString(), "$.sale");
                }));
            }
            go.countDown();
            List<String> sales = new java.util.ArrayList<>();
            for (var f : futures) {
                sales.add(f.get(60, java.util.concurrent.TimeUnit.SECONDS));
            }
            pool.shutdown();
            assertThat(sales.get(0)).matches("SV-[A-Z]{3}-\\d{6}").isEqualTo(sales.get(1));
            assertThat(statusOf(o)).isEqualTo("DELIVERED");
            assertThat(jdbc.sql("SELECT count(*) FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single()).isEqualTo(1);
            assertThat(debtOf(c)).isEqualTo("2000.00");
            assertThat(jdbc.sql("SELECT count(*) FROM pickup_handover WHERE order_id = :o").param("o", o).query(Long.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("""
                    SELECT string_agg(ph.kind, ',' ORDER BY ph.kind, ph.id) FROM pickup_handover_photo ph
                    JOIN pickup_handover h ON h.id = ph.handover_id WHERE h.order_id = :o""").param("o", o).query(String.class).single())
                    .isEqualTo("PHOTO,PHOTO,SIGNATURE");

            // «Topshirish isboti» — buyurtma kartasi uchun; boshqa filialga — yoʻq
            MvcResult proof = mvc.perform(get("/api/trips/pickup/" + o + "/proof").cookie(operator))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.proof.sale").value(sales.get(0)))
                    .andExpect(jsonPath("$.proof.receiverName").value("Dilshod Karimov"))
                    .andExpect(jsonPath("$.proof.receiverPhone").value("+998 90 123 45 67"))
                    .andExpect(jsonPath("$.proof.handedBy").value("Sinov WAREHOUSE_MANAGER"))
                    .andExpect(jsonPath("$.proof.photos.length()").value(3))
                    .andReturn();
            long photo = ((Number) JsonPath.read(proof.getResponse().getContentAsString(), "$.proof.photos[0].id")).longValue();
            mvc.perform(get("/api/trips/pickup/" + o + "/proof/photos/" + photo).cookie(operator))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("image/png"))
                    .andExpect(content().bytes(PNG));
            mvc.perform(get("/api/trips/pickup/" + o + "/proof").cookie(foreign)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.proof").doesNotExist());
            mvc.perform(get("/api/trips/pickup/" + o + "/proof/photos/" + photo).cookie(foreign)).andExpect(status().isNotFound());
            mvc.perform(get("/api/trips/pickup/" + (o + 100000) + "/proof/photos/" + photo).cookie(operator)).andExpect(status().isNotFound());
            // shu filialdagi boshqa operator (mijoz uning zonasida emas, buyurtmani u yaratmagan) — isbot va rasm koʻrinmaydi
            // (testlarda tizim OPERATOR idan clients.zoneOnly olib tashlangan — afterMigrate.sql; zona cheklovi nusxa rol bilan)
            String zoneRole = uz.yuzplus.TestRoles.copy(jdbc, "T_OPERATOR_PICKUP_PROOF", "OPERATOR", "clients.zoneOnly", "orders.view",
                    "shipments.ship");
            Cookie otherOperator = loginAs(zoneRole, p.branchId());
            mvc.perform(get("/api/trips/pickup/" + o + "/proof").cookie(otherOperator)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.proof").doesNotExist());
            mvc.perform(get("/api/trips/pickup/" + o + "/proof/photos/" + photo).cookie(otherOperator)).andExpect(status().isNotFound());
            // yozish yoʻli ham zona doirasida: zonadan tashqari xodim — topilmaydi (mavjud sotuv raqami ham oshkor qilinmaydi)
            mvc.perform(proofRequest(o, otherOperator, "Dilshod", null, 1, false)).andExpect(status().isNotFound());

            // isbot va rasm — faqat qoʻshiladi
            assertThatThrownBy(() -> jdbc.sql("UPDATE pickup_handover SET receiver_name = 'Boshqa' WHERE order_id = :o").param("o", o).update())
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(() -> jdbc.sql("DELETE FROM pickup_handover_photo WHERE id = :p").param("p", photo).update())
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private String debtOf(long customer) {
        return jdbc.sql("SELECT coalesce(sum(amount), 0)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'")
                .param("c", customer).query(String.class).single();
    }

    @Test
    void customerReturnQmPendingAcceptToQuarantineReducesDebtRejectAndParallelNeverOverReturns() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Qaytarish QM", "1000", 20, null, null);
        long o = delivered(p, c, prod, 5, operator, keeper, picker);
        long sale = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single();
        assertThat(debtOf(c)).isEqualTo("5000.00");

        // Sotuvlar va qatorlar — faqat qm.create (Operator); Ombor mudirida yo'q
        mvc.perform(get("/api/customer-returns/sales").param("customerId", "" + c).cookie(keeper)).andExpect(status().isForbidden());
        mvc.perform(get("/api/customer-returns/sales").param("customerId", "" + c).cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value((int) sale))
                .andExpect(jsonPath("$[0].returnableLines").value(1));
        MvcResult ls = mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator))
                .andExpect(jsonPath("$[0].sold").value(5))
                .andExpect(jsonPath("$[0].returned").value(0))
                .andExpect(jsonPath("$[0].left").value(5))
                .andExpect(jsonPath("$[0].price").value("1000.00"))
                .andReturn();
        long saleLine = ((Number) JsonPath.read(ls.getResponse().getContentAsString(), "$[0].saleLineId")).longValue();
        String body = "{\"saleId\":" + sale + ",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":%d,\"reason\":\"%s\"}]}";

        // Xatolar: ko'p; «Boshqa» izohsiz; begona qator; begona filial
        send(post("/api/customer-returns"), operator, body.formatted(6, "DAMAGED")).andExpect(jsonPath("$.code").value("qm.qtyExceeds"));
        send(post("/api/customer-returns"), operator, body.formatted(1, "OTHER")).andExpect(jsonPath("$.code").value("qm.noteRequired"));
        send(post("/api/customer-returns"), operator, body.replace("" + saleLine, "" + (saleLine + 100_000)).formatted(1, "DAMAGED"))
                .andExpect(jsonPath("$.code").value("qm.lineInvalid"));
        Cookie foreign = loginAs("OPERATOR", place().branchId());
        send(post("/api/customer-returns"), foreign, body.formatted(1, "DAMAGED")).andExpect(status().isNotFound());

        // Operator yaratadi — «Qabul kutilmoqda», Ombor mudiriga bildirishnoma; qarz va qoldiq o'zgarmaydi
        MvcResult cr = send(post("/api/customer-returns"), operator, body.formatted(3, "DAMAGED"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.number", matchesPattern("QM-[A-Z]{3}-\\d{6}")))
                .andExpect(jsonPath("$.total").value("3000.00"))
                .andExpect(jsonPath("$.lines[0].reason").value("DAMAGED"))
                .andExpect(jsonPath("$.lines[0].cost").doesNotExist())
                .andReturn();
        long qm = id(cr);
        String number = JsonPath.read(cr.getResponse().getContentAsString(), "$.number");
        assertThat(jdbc.sql("SELECT count(*) FROM notification n JOIN employee e ON e.id = n.employee_id WHERE n.link = :l AND e.full_name = 'Sinov WAREHOUSE_MANAGER'")
                .param("l", "/customer-returns?open=" + qm).query(Long.class).single()).isPositive();
        assertThat(debtOf(c)).isEqualTo("5000.00");
        assertThat(qtyIn(p.quarantine(), prod)).isZero();
        mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator))
                .andExpect(jsonPath("$[0].returned").value(3))
                .andExpect(jsonPath("$[0].left").value(2));
        send(post("/api/customer-returns"), operator, body.formatted(3, "DAMAGED")).andExpect(jsonPath("$.code").value("qm.qtyExceeds"));
        send(post("/api/customer-returns/" + qm + "/approve"), operator, "").andExpect(status().isForbidden());

        // Ombor mudiri qabul qiladi — Karantinga 3, qarz 5 000 − 3 000, sof savdo uchun sales_return (QQS/tannarx sotuvdan)
        send(post("/api/customer-returns/" + qm + "/approve"), keeper, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.postedBy").value("Sinov WAREHOUSE_MANAGER"));
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(3);
        assertThat(debtOf(c)).isEqualTo("2000.00");
        var sr = jdbc.sql("SELECT number, total::text AS total, vat_total::text AS vat, cost_total::text AS cost FROM sales_return WHERE sale_id = :s")
                .param("s", sale).query().singleRow();
        assertThat(sr.get("number")).isEqualTo(number);
        assertThat(sr.get("total")).isEqualTo("3000.00");
        assertThat(sr.get("vat")).isEqualTo("321.43");
        assertThat(sr.get("cost")).isEqualTo("300.00");
        assertThat(jdbc.sql("SELECT count(*) FROM stock_move WHERE doc_type = 'QM' AND doc_number = :n").param("n", number).query(Long.class).single())
                .isEqualTo(1);
        send(post("/api/customer-returns/" + qm + "/approve"), keeper, "").andExpect(jsonPath("$.code").value("qm.notPending"));
        // QM dalolatnomasi — server PDF
        assertThat(pdfText("/api/customer-returns/" + qm + "/pdf", keeper))
                .contains("Mijozdan qaytarish dalolatnomasi", number, "Shikastlangan", "Oʻtkazildi", "Qabul qildi");
        assertThatThrownBy(() -> jdbc.sql("UPDATE customer_return SET note = 'x' WHERE id = :id").param("id", qm).update())
                .hasMessageContaining("hal qilingan");

        // Qolgan 2 dona — 4 ta parallel so'rov (har biri 2): aniq bittasi yaratiladi
        var pool = uz.yuzplus.TestTenants.pool(4);
        var start = new java.util.concurrent.CountDownLatch(1);
        var created = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                int code = send(post("/api/customer-returns"), operator, body.formatted(2, "EXPIRING")).andReturn().getResponse().getStatus();
                if (code == 201) {
                    created.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(created.get()).isEqualTo(1);
        long pending = jdbc.sql("SELECT id FROM customer_return WHERE sale_id = :s AND status = 'PENDING'").param("s", sale).query(Long.class).single();

        // Rad etish — sabab majburiy; hech narsa o'zgarmaydi, miqdor bo'shaydi
        send(post("/api/customer-returns/" + pending + "/reject"), keeper, "{\"reason\":\"\"}").andExpect(status().isBadRequest());
        send(post("/api/customer-returns/" + pending + "/reject"), keeper, "{\"reason\":\"Tovar kelmadi\"}")
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectReason").value("Tovar kelmadi"));
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(3);
        assertThat(debtOf(c)).isEqualTo("2000.00");
        mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator)).andExpect(jsonPath("$[0].left").value(2));

        // Ro'yxat: holat filtri, qidiruv; begona filial ko'rmaydi
        mvc.perform(get("/api/customer-returns").param("status", "POSTED").param("q", number).cookie(keeper))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].qty").value(3))
                .andExpect(jsonPath("$.items[0].total").value("3000.00"));
        mvc.perform(get("/api/customer-returns/" + qm).cookie(foreign)).andExpect(status().isNotFound());

        // Ruxsati bor yaratuvchi (Filial rahbari) — darhol qabul qilinadi
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        send(post("/api/customer-returns"), manager, body.formatted(1, "WRONG_ITEM")).andExpect(jsonPath("$.status").value("POSTED"));
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(4);
        assertThat(debtOf(c)).isEqualTo("1000.00");
    }

    @Test
    void customerReturnRetriedWithSameClientRequestIdIsCreatedOnce() throws Exception {
        // 20-ssenariy: javob yoʻqoldi — xodim qayta bosadi (shu kalit); ikki parallel urinish; begona xodim shu kalit bilan
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Qaytarish takror", "1000", 20, null, null);
        long o = delivered(p, c, prod, 7, operator, keeper, picker);
        long sale = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single();
        MvcResult ls = mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator)).andReturn();
        long saleLine = ((Number) JsonPath.read(ls.getResponse().getContentAsString(), "$[0].saleLineId")).longValue();
        String body = "{\"saleId\":" + sale + ",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":2,\"reason\":\"DAMAGED\"}],"
                + "\"clientRequestId\":\"%s\"}";
        String key = java.util.UUID.randomUUID().toString();

        long qm = id(send(post("/api/customer-returns"), operator, body.formatted(key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING")).andReturn());
        send(post("/api/customer-returns"), operator, body.formatted(key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) qm))
                .andExpect(jsonPath("$.status").value("PENDING"));
        // Miqdor tuzatildi (2 → 3) — eski QM jimgina qaytmaydi: 409, yangisi ham yaratilmaydi
        send(post("/api/customer-returns"), operator, body.replace("\"qty\":2", "\"qty\":3").formatted(key)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"))
                .andExpect(jsonPath("$.ref.id").value((int) qm));
        // Sabab yoki izoh oʻzgardi — ham 409
        for (String other : List.of(body.replace("DAMAGED", "WRONG_ITEM"), body.replace("\"lines\"", "\"note\":\"Singan\",\"lines\""))) {
            send(post("/api/customer-returns"), operator, other.formatted(key)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("request.changed"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM customer_return WHERE sale_id = :s").param("s", sale).query(Long.class).single()).isEqualTo(1);
        // Begona xodim shu kalit bilan — hujjat ochilmaydi, yangisi ham yaratilmaydi
        Cookie other = loginAs("OPERATOR", p.branchId());
        send(post("/api/customer-returns"), other, body.formatted(key)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));

        // Qabul — qarz bir marta kamayadi; qabuldan keyingi takror ham oʻsha QM (qarz yana kamaymaydi)
        send(post("/api/customer-returns/" + qm + "/approve"), keeper, "").andExpect(status().isOk());
        assertThat(debtOf(c)).isEqualTo("5000.00");
        send(post("/api/customer-returns"), operator, body.formatted(key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) qm))
                .andExpect(jsonPath("$.status").value("POSTED"));
        assertThat(debtOf(c)).isEqualTo("5000.00");
        assertThat(jdbc.sql("SELECT count(*) FROM stock_move WHERE doc_type = 'QM' AND doc_number = (SELECT number FROM customer_return WHERE id = :q)").param("q", qm).query(Long.class).single())
                .isEqualTo(1);

        // Parallel: bir kalitli 4 soʻrov — bitta QM, hammasi 201 va oʻsha id (500 yoʻq)
        String key2 = java.util.UUID.randomUUID().toString();
        var pool = uz.yuzplus.TestTenants.pool(4);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<MvcResult>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return send(post("/api/customer-returns"), operator, body.formatted(key2)).andReturn();
            }));
        }
        start.countDown();
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (var f : futures) {
            MvcResult r = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(r.getResponse().getStatus()).isEqualTo(201);
            ids.add(id(r));
        }
        pool.shutdown();
        assertThat(ids).hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM customer_return WHERE client_request_id = CAST(:k AS uuid)").param("k", key2)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM customer_return WHERE sale_id = :s AND status <> 'REJECTED'").param("s", sale)
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void customerReturnUsesReturnPriceTypeButNeverAboveSalePrice() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long cheap = product(p, "BY Vozvrat arzon", "1000", 20, null, null);
        long dear = product(p, "BY Vozvrat qimmat", "1000", 20, null, null);
        long o1 = delivered(p, c, cheap, 5, operator, keeper, picker);
        long o2 = delivered(p, c, dear, 5, operator, keeper, picker);
        assertThat(debtOf(c)).isEqualTo("10000.00");
        // «Vozvrat» turi: arzonida 950 (sotuvdan past) → QM shu narxda; qimmatida 1200 (sotuvdan yuqori) → sotuv narxi 1000
        setTypePrice(p, cheap, "RETURN", "950");
        setTypePrice(p, dear, "RETURN", "1200");
        long s1 = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o1).query(Long.class).single();
        long s2 = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o2).query(Long.class).single();
        MvcResult l1 = mvc.perform(get("/api/customer-returns/sales/" + s1 + "/lines").cookie(operator))
                .andExpect(jsonPath("$[0].price").value("950.00"))
                .andReturn();
        mvc.perform(get("/api/customer-returns/sales/" + s2 + "/lines").cookie(operator)).andExpect(jsonPath("$[0].price").value("1000.00"));

        long saleLine = ((Number) JsonPath.read(l1.getResponse().getContentAsString(), "$[0].saleLineId")).longValue();
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        send(post("/api/customer-returns"), manager,
                "{\"saleId\":" + s1 + ",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":2,\"reason\":\"EXPIRING\"}]}")
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.total").value("1900.00"))
                .andExpect(jsonPath("$.lines[0].price").value("950.00"));
        assertThat(debtOf(c)).isEqualTo("8100.00");
        assertThat(qtyIn(p.quarantine(), cheap)).isEqualTo(2);
    }

    @Test
    void postedCustomerReturnCancelRestoresDebtStockAndReturnableButBlockedWhenQuarantineMovedOut() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie director = loginAs("DIRECTOR", null);
        long prod = product(p, "BY QM bekor", "1000", 20, null, null);
        long o = delivered(p, c, prod, 5, operator, keeper, picker);
        long sale = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single();
        long saleLine = jdbc.sql("SELECT id FROM sale_line WHERE sale_id = :s").param("s", sale).query(Long.class).single();
        long batch = jdbc.sql("SELECT batch_id FROM sale_line WHERE id = :l").param("l", saleLine).query(Long.class).single();
        String body = "{\"saleId\":" + sale + ",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":%d,\"reason\":\"DAMAGED\"}]}";

        long qm = id(send(post("/api/customer-returns"), manager, body.formatted(3)).andExpect(jsonPath("$.status").value("POSTED")).andReturn());
        String number = jdbc.sql("SELECT number FROM customer_return WHERE id = :id").param("id", qm).query(String.class).single();
        assertThat(debtOf(c)).isEqualTo("2000.00");
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(3);

        // Ruxsat: faqat qm.cancelPosted (Direktor); sabab majburiy
        send(post("/api/customer-returns/" + qm + "/cancel"), manager, "{\"reason\":\"Xato\"}").andExpect(status().isForbidden());
        send(post("/api/customer-returns/" + qm + "/cancel"), director, "{\"reason\":\" \"}").andExpect(status().isBadRequest());

        send(post("/api/customer-returns/" + qm + "/cancel"), director, "{\"reason\":\"Notoʻgʻri kiritilgan\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Notoʻgʻri kiritilgan"))
                .andExpect(jsonPath("$.cancelledBy").isNotEmpty());
        assertThat(debtOf(c)).isEqualTo("5000.00");
        assertThat(qtyIn(p.quarantine(), prod)).isZero();
        assertThat(jdbc.sql("SELECT cancelled_at IS NOT NULL FROM sales_return WHERE number = :n").param("n", number).query(Boolean.class).single())
                .isTrue();
        mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator))
                .andExpect(jsonPath("$[0].returned").value(0))
                .andExpect(jsonPath("$[0].left").value(5));
        send(post("/api/customer-returns/" + qm + "/cancel"), director, "{\"reason\":\"Yana\"}")
                .andExpect(jsonPath("$.code").value("qm.notPosted"));
        // Bekor qilingan QM va sales_return o'zgarmaydi
        assertThatThrownBy(() -> jdbc.sql("UPDATE sales_return SET total = 1 WHERE number = :n").param("n", number).update())
                .hasStackTraceContaining("faqat qoʻshiladi");

        // Yangi QM 2 dona; Karantindan 1 dona keyingi hujjat bilan chiqarildi → bekor qilib bo'lmaydi
        long qm2 = id(send(post("/api/customer-returns"), manager, body.formatted(2)).andExpect(jsonPath("$.status").value("POSTED")).andReturn());
        tx.executeWithoutResult(s -> ledger.post(new DocRef("HC", qm2, "HC-TST-" + qm2), List.of(Move.out(p.quarantine(), batch, 1))));
        send(post("/api/customer-returns/" + qm2 + "/cancel"), director, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("qm.cancelBlocked"))
                .andExpect(jsonPath("$.detail", containsString("HC-TST-" + qm2)));
        assertThat(debtOf(c)).isEqualTo("3000.00");
        assertThat(qtyIn(p.quarantine(), prod)).isEqualTo(1);
    }

    /** Buyurtma bo'yicha bildirishnoma olgan, berilgan roldagi xodimlar soni. */
    private int notified(String kind, long orderId, String role) {
        return jdbc.sql("""
                SELECT count(*) FROM notification n JOIN employee e ON e.id = n.employee_id JOIN role r ON r.id = e.role_id
                WHERE n.kind = :k AND n.link = :l AND r.code = :r""")
                .param("k", kind)
                .param("l", "/orders?open=" + orderId)
                .param("r", role)
                .query(Integer.class)
                .single();
    }

    /** O8 (egasi 13.11.2026): qaytarish muddati — Operator muddati o'tgan sotuvni qaytara olmaydi, qm.late (Filial rahbari) bilan «Muddatdan keyin». */
    @Test
    void customerReturnAfterDeadlineNeedsLatePermission() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        long prod = product(p, "BY Qaytarish muddati", "1000", 20, null, null);
        long o = delivered(p, c, prod, 4, operator, keeper, picker);
        long sale = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o).query(Long.class).single();

        // Bugun yetkazilgan — muddat ichida
        mvc.perform(get("/api/customer-returns/sales").param("customerId", "" + c).cookie(operator))
                .andExpect(jsonPath("$[0].daysAgo").value(0))
                .andExpect(jsonPath("$[0].late").value(false));

        // Yetkazilgan sana 15 kun oldin (yakunlangan buyurtma triggeri faqat shu sinov uchun chetlab o'tiladi)
        jdbc.sql("DO $$ BEGIN SET LOCAL session_replication_role = replica; "
                + "UPDATE sales_order SET status_changed_at = now() - interval '15 days' WHERE id = " + o + "; END $$").update();
        mvc.perform(get("/api/customer-returns/sales").param("customerId", "" + c).cookie(operator))
                .andExpect(jsonPath("$[0].daysAgo").value(15))
                .andExpect(jsonPath("$[0].late").value(true));
        MvcResult ls = mvc.perform(get("/api/customer-returns/sales/" + sale + "/lines").cookie(operator)).andReturn();
        long saleLine = ((Number) JsonPath.read(ls.getResponse().getContentAsString(), "$[0].saleLineId")).longValue();
        String body = "{\"saleId\":" + sale + ",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":1,\"reason\":\"DAMAGED\"}]}";

        send(post("/api/customer-returns"), operator, body)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("qm.lateReturn"));
        send(post("/api/customer-returns"), manager, body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.late").value(true));
    }

    // ===== KT1: haydovchi naqdini kam/ortiq qabul qilish =====

    private record CashTrip(long trip, long driver, Cookie driverSession, long[] stops, long[] customers) {}

    /** Reys: har mijozga bitta buyurtma (1000 × qty), hammasi yetkazilgan va naqd olingan (cash[i]). */
    private CashTrip cashTrip(Place p, int qty, String... cash) throws Exception {
        return cashTrip(p, qty, new String[0], cash);
    }

    /** {@link #cashTrip(Place, int, String...)}; har bekatda avval {@code badDeliver} tanalari rad etilishi (trip.cashInvalid) tekshiriladi. */
    private CashTrip cashTrip(Place p, int qty, String[] badDeliver, String... cash) throws Exception {
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Kamomad " + UniqueCodes.hex(4), "1000", qty * cash.length + 5, null, null);
        long[] customers = new long[cash.length];
        long[] orders = new long[cash.length];
        for (int i = 0; i < cash.length; i++) {
            customers[i] = customer(p.branchId(), null);
            orders[i] = documenting(p, customers[i], prod, qty, 1, "DELIVERY", operator, keeper, picker);
        }
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "50" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        String ids = java.util.Arrays.stream(orders).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        long trip = id(send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + ids + "]}").andExpect(status().isCreated()).andReturn());
        long[] stops = new long[cash.length];
        for (int i = 0; i < cash.length; i++) {
            stops[i] = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND order_id = :o").param("t", trip).param("o", orders[i])
                    .query(Long.class).single();
            send(post("/api/trips/" + trip + "/stops/" + stops[i] + "/load"), driverSession, "{\"places\":1}").andExpect(status().isOk());
        }
        send(post("/api/trips/" + trip + "/start"), driverSession, "").andExpect(status().isOk());
        for (int i = 0; i < cash.length; i++) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stops[i] + "/photos")
                            .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                            .with(csrf()).cookie(driverSession))
                    .andExpect(status().isCreated());
            for (String bad : badDeliver) {
                send(post("/api/trips/" + trip + "/stops/" + stops[i] + "/deliver"), driverSession, bad)
                        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashInvalid"));
            }
            if (badDeliver.length > 0) {
                assertThat(jdbc.sql("SELECT coalesce(outcome, '-') || '|' || coalesce(cash_collected::text, '-') FROM trip_stop WHERE id = :s").param("s", stops[i])
                        .query(String.class).single()).isIn("-|-", "-|0.00");
            }
            send(post("/api/trips/" + trip + "/stops/" + stops[i] + "/deliver"), driverSession, "{\"cash\":\"" + cash[i] + "\"}")
                    .andExpect(status().isOk());
        }
        send(post("/api/trips/" + trip + "/finish"), driverSession, "").andExpect(jsonPath("$.status").value("RETURN_WAIT"));
        return new CashTrip(trip, driver, driverSession, stops, customers);
    }

    /** Ikki reys bir xil mijozlarni teskari tartibda olib ketadi — parallel boshlash bir-birini kutib qolmaydi. */
    @Test
    void parallelTripStartsWithSharedCustomersDoNotDeadlock() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY Reys parallel", "1000", 50, null, null);
        long ca = customer(p.branchId(), "1000000");
        long cb = customer(p.branchId(), "1000000");
        long[][] plan = {{ca, cb}, {cb, ca}};
        long[] trips = new long[2];
        Cookie[] drivers = new Cookie[2];
        for (int i = 0; i < 2; i++) {
            drivers[i] = loginAs("DRIVER", p.branchId());
            long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                    .query(Long.class).single();
            long o1 = documenting(p, plan[i][0], prod, 1, 1, "DELIVERY", operator, keeper, picker);
            long o2 = documenting(p, plan[i][1], prod, 1, 1, "DELIVERY", operator, keeper, picker);
            long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                    .param("b", p.branchId()).param("p", "50" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
            trips[i] = id(send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                    + "\",\"orderIds\":[" + o1 + "," + o2 + "]}").andExpect(status().isCreated()).andReturn());
            for (long stop : jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t").param("t", trips[i]).query(Long.class).list()) {
                send(post("/api/trips/" + trips[i] + "/stops/" + stop + "/load"), drivers[i], "{\"places\":1}").andExpect(status().isOk());
            }
        }
        var pool = uz.yuzplus.TestTenants.pool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            long trip = trips[i];
            Cookie who = drivers[i];
            futures.add(pool.submit(() -> {
                start.await();
                return send(post("/api/trips/" + trip + "/start"), who, "").andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        for (var f : futures) {
            assertThat(f.get(60, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
        }
        pool.shutdown();
        assertThat(debt(ca)).isEqualTo("2000.00");
        assertThat(debt(cb)).isEqualTo("2000.00");
    }

    private long kassa(long branchId) {
        return jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, 'Kassa') RETURNING id")
                .param("b", branchId).param("c", "K-" + UniqueCodes.hex(8)).query(Long.class).single();
    }

    private String debt(long customer) {
        return jdbc.sql("SELECT coalesce(sum(amount), 0)::text FROM party_ledger WHERE counterparty_id = :c AND side = 'CUSTOMER'").param("c", customer)
                .query(String.class).single();
    }

    private String balanceOf(long account) {
        return jdbc.sql("SELECT balance::text FROM money_account WHERE id = :a").param("a", account).query(String.class).single();
    }

    @Test
    void tripCashAcceptAmountsFollowStrictInputRuleNoRoundingNoExponent() throws Exception {
        // Reys puli qabuli: received, shortage, unpaid[].amount — umumiy kiritma qoidasi (Money.parseInput): ≤ 2 kasr xona, yaxlitlanmaydi,
        // eksponent yoʻq; boʻsh joy, U+00A0 va vergul — toʻgʻri. Avval Money.of «999,995» ni 1 000,00 ga yaxlitlab qabulni oʻtkazib yuborardi.
        Place p = place();
        CashTrip ct = cashTrip(p, 2, "2000", "2000", "2000");
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        String accept = "/api/trips/" + ct.trip() + "/cash/accept";
        String acc = "{\"accountId\":" + k + ",";
        String stop = String.valueOf(ct.stops()[0]);

        // received: 3 kasr xona (yaxlitlansa 6 000,00 ga teng boʻlib oʻtib ketardi), eksponent, manfiy, harf
        for (String bad : new String[] {"5999,995", "6000.001", "6E3", "6.000E3", "-6000", "6 000,00 soʻm", "", "1e400"}) {
            send(post(accept), cashier, acc + "\"received\":\"" + bad + "\"}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashReceivedInvalid"));
        }
        String head = acc + "\"received\":\"4500\",\"note\":\"1500 kam\"";
        // unpaid[].amount: «999,995» → yaxlitlansa 1 000,00 + shortage 500 = 1 500 farq — oʻtib ketardi
        for (String bad : new String[] {"999,995", "1E3", "1.0E3", "-1000", "abc", " "}) {
            send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":" + stop + ",\"amount\":\"" + bad + "\"}],\"shortage\":\"500\"}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashUnpaidInvalid"));
        }
        // shortage: «499,995» → yaxlitlansa 500,00 — oʻtib ketardi
        for (String bad : new String[] {"499,995", "5E2", "5.00E2", "abc"}) {
            send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":" + stop + ",\"amount\":\"1000\"}],\"shortage\":\"" + bad + "\"}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashShortageInvalid"));
        }
        // Manfiy kamomad — taqsimot mos emas (servis qoidasi oʻzgarmadi)
        send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":" + stop + ",\"amount\":\"1000\"}],\"shortage\":\"-500\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashSplitMismatch"));
        assertThat(jdbc.sql("SELECT count(*) FROM trip_cash_accept WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isZero();
        assertThat(balanceOf(k)).isEqualTo("0.00");

        // Toʻgʻri kiritma: boʻsh joy, U+00A0, vergul va nuqta
        send(post(accept), cashier, acc + "\"received\":\" 4\u00A0500,00 \",\"note\":\"1500 kam\",\"unpaid\":[{\"stopId\":" + stop
                + ",\"amount\":\"1 000\"}],\"shortage\":\"500.00\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("6000.00"))
                .andExpect(jsonPath("$.received").value("4500.00"))
                .andExpect(jsonPath("$.unpaid").value("1000.00"))
                .andExpect(jsonPath("$.shortage").value("500.00"));
        assertThat(balanceOf(k)).isEqualTo("4500.00");
        assertThat(debt(ct.customers()[0])).isEqualTo("1000.00");
    }

    @Test
    void tripCashShortageSplitsUnpaidAndDriverShortageThenRepaidAndWrittenOff() throws Exception {
        Place p = place();
        CashTrip ct = cashTrip(p, 2, "2000", "2000", "2000");
        Cookie cashier = loginAs("CASHIER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        long managerId = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov BRANCH_MANAGER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long k = kassa(p.branchId());
        String accept = "/api/trips/" + ct.trip() + "/cash/accept";
        String head = "{\"accountId\":" + k + ",\"received\":\"4500\",\"note\":\"1500 kam\"";

        // Sabab tanlanmagan / yig'indi mos emas / bekat summasidan ko'p / ortiqcha bo'lmasa (b) mumkin emas
        send(post(accept), cashier, head + "}").andExpect(jsonPath("$.code").value("trip.cashReasonRequired"));
        send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":" + ct.stops()[0] + ",\"amount\":\"500\"}],\"shortage\":\"500\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashSplitMismatch"));
        send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":" + ct.stops()[0] + ",\"amount\":\"2500\"}]}")
                .andExpect(jsonPath("$.code").value("trip.cashUnpaidInvalid"));
        send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":999999999,\"amount\":\"1500\"}]}")
                .andExpect(jsonPath("$.code").value("trip.cashUnpaidInvalid"));
        send(post(accept), cashier, "{\"accountId\":" + k + ",\"received\":\"6000\",\"shortage\":\"100\"}")
                .andExpect(jsonPath("$.code").value("trip.cashSplitMismatch"));
        assertThat(jdbc.sql("SELECT count(*) FROM trip_cash_accept WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isZero();

        // Aralash: (a) 1-mijoz 1 000 to'lamagan + (b) haydovchi kamomadi 500
        send(post(accept), cashier, head + ",\"unpaid\":[{\"stopId\":" + ct.stops()[0] + ",\"amount\":\"1000\"}],\"shortage\":\"500,00\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("6000.00"))
                .andExpect(jsonPath("$.received").value("4500.00"))
                .andExpect(jsonPath("$.diff").value("-1500.00"))
                .andExpect(jsonPath("$.unpaid").value("1000.00"))
                .andExpect(jsonPath("$.shortage").value("500.00"))
                .andExpect(jsonPath("$.payments.length()").value(3));
        assertThat(debt(ct.customers()[0])).isEqualTo("1000.00");
        assertThat(debt(ct.customers()[1])).isEqualTo("0.00");
        assertThat(debt(ct.customers()[2])).isEqualTo("0.00");
        assertThat(jdbc.sql("SELECT cash_collected::text FROM trip_stop WHERE id = :s").param("s", ct.stops()[0]).query(String.class).single())
                .isEqualTo("1000.00");
        // Kassada haqiqatda sanalgan summa: MT 5 500 − KO «Haydovchi kamomadi» 500
        assertThat(balanceOf(k)).isEqualTo("4500.00");
        assertThat(jdbc.sql("""
                SELECT c.direction || '|' || c.amount::text || '|' || i.name FROM cash_op c JOIN expense_item i ON i.id = c.expense_item_id
                WHERE c.account_id = :a AND c.source = 'SHORTAGE'""").param("a", k).query(String.class).single())
                .isEqualTo("OUT|500.00|Haydovchi kamomadi");
        assertThat(jdbc.sql("SELECT balance::text FROM employee_shortage_balance WHERE employee_id = :e AND branch_id = :b")
                        .param("e", ct.driver()).param("b", p.branchId()).query(String.class).single())
                .isEqualTo("500.00");
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND kind = 'shortage.recorded'").param("e", managerId)
                        .query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", ct.trip()).query(String.class).single()).isEqualTo("DONE");
        assertThatThrownBy(() -> jdbc.sql("UPDATE employee_shortage SET amount = 1 WHERE employee_id = :e").param("e", ct.driver()).update())
                .hasMessageContaining("faqat qo");

        // Ro'yxat: Kassir ko'radi, haydovchi — yo'q
        mvc.perform(get("/api/shortages").param("branchId", String.valueOf(p.branchId())).param("openOnly", "true").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balances[?(@.employeeId == " + ct.driver() + ")].balance").value(hasItem("500.00")))
                .andExpect(jsonPath("$.entries[?(@.employeeId == " + ct.driver() + ")].kind").value(hasItem("SHORTAGE")));
        mvc.perform(get("/api/shortages").cookie(ct.driverSession())).andExpect(status().isForbidden());

        // Yopish: «Qaytardi» (kassa kirimi) va Direktor «Hisobdan chiqarish»
        String repay = "{\"branchId\":" + p.branchId() + ",\"employeeId\":" + ct.driver() + ",\"accountId\":" + k + ",\"amount\":\"";
        send(post("/api/shortages/repay"), cashier, repay + "600\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("shortage.exceedsBalance"));
        send(post("/api/shortages/repay"), cashier, repay + "300\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.cashOp", matchesPattern("KO-[A-Z]{3}-\\d{6}")));
        assertThat(balanceOf(k)).isEqualTo("4800.00");
        String off = "{\"branchId\":" + p.branchId() + ",\"employeeId\":" + ct.driver() + ",\"amount\":\"200\",\"reason\":\"";
        send(post("/api/shortages/write-off"), cashier, off + "Kechirildi\"}").andExpect(status().isForbidden());
        Cookie director = loginAs("DIRECTOR", p.branchId());
        send(post("/api/shortages/write-off"), director, off + " \"}").andExpect(status().isBadRequest());
        send(post("/api/shortages/write-off"), director, off.replace("200", "201") + "Kechirildi\"}")
                .andExpect(jsonPath("$.code").value("shortage.exceedsBalance"));
        send(post("/api/shortages/write-off"), director, off + "Kechirildi\"}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT balance::text FROM employee_shortage_balance WHERE employee_id = :e AND branch_id = :b")
                        .param("e", ct.driver()).param("b", p.branchId()).query(String.class).single())
                .isEqualTo("0.00");
        assertThat(jdbc.sql("SELECT string_agg(kind || ':' || amount::text, ',' ORDER BY id) FROM employee_shortage WHERE employee_id = :e")
                        .param("e", ct.driver()).query(String.class).single())
                .isEqualTo("SHORTAGE:500.00,REPAID:300.00,WRITTEN_OFF:200.00");
        // V2-M4-2: javobgarlik jurnali — 6 000 olindi; 1 000 «toʻlamagan» mijozga qaytdi; 5 000 kassaga; 500 kamomad haydovchida,
        // 300 qaytardi, 200 hisobdan chiqarildi → haydovchi qoʻlida 0
        assertThat(jdbc.sql("""
                SELECT string_agg(event || ':' || from_type || '>' || to_type || ':' || amount, ',' ORDER BY id) FROM custody_entry
                WHERE branch_id = :b AND ((from_type = 'DRIVER' AND from_id = :e) OR (to_type = 'DRIVER' AND to_id = :e))
                  AND event IN ('CASH_UNPAID', 'DRIVER_SHORTAGE', 'SHORTAGE_REPAID', 'SHORTAGE_WRITTEN_OFF')""")
                .param("b", p.branchId()).param("e", ct.driver()).query(String.class).single())
                .isEqualTo("CASH_UNPAID:DRIVER>CUSTOMER:1000.00,DRIVER_SHORTAGE:CASHBOX>DRIVER:500.00,SHORTAGE_REPAID:DRIVER>CASHBOX:300.00,"
                        + "SHORTAGE_WRITTEN_OFF:DRIVER>LOSS:200.00");
        assertThat(jdbc.sql("""
                SELECT coalesce(sum(CASE WHEN to_type = 'DRIVER' THEN amount ELSE -amount END), 0) FROM custody_entry
                WHERE branch_id = :b AND ((from_type = 'DRIVER' AND from_id = :e) OR (to_type = 'DRIVER' AND to_id = :e))""")
                .param("b", p.branchId()).param("e", ct.driver()).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("0");
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM custody_entry WHERE branch_id = :b AND event = 'CASH_HANDOVER' AND from_id = :e")
                .param("b", p.branchId()).param("e", ct.driver()).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("5000");
        mvc.perform(get("/api/custody/balances").param("branchId", String.valueOf(p.branchId())).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + ct.driver() + ")]").isEmpty());
        // Kamomad KO si qo'lda bekor qilinmaydi
        long ko = jdbc.sql("SELECT id FROM cash_op WHERE account_id = :a AND source = 'SHORTAGE' AND direction = 'OUT'").param("a", k).query(Long.class).single();
        send(post("/api/cash-ops/" + ko + "/cancel"), director, "{\"reason\":\"xato\"}").andExpect(jsonPath("$.code").value("cash.shortageOp"));
    }

    @Test
    void fefoHintShowsNearExpirySeriesFirst() throws Exception {
        // TK-2: buyurtma qatori va katalogda FEFO boʻyicha birinchi seriya; muddati yaqin (≤ expiryWarnDays = 90) — «near»,
        // katalogda «Muddati yaqin» filtri va soni; minimal qoldiq muddati boʻyicha mijozga yaroqsiz seriya chiqmaydi
        Place p = place();
        long c = customer(p.branchId(), null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        long near = product(p, "FEFO Paratsetamol " + UniqueCodes.hex(4), "1000", 0, null, null);
        long far = product(p, "FEFO Ibuprofen " + UniqueCodes.hex(4), "1000", 0, null, null);
        tx.executeWithoutResult(st -> {
            long b1 = ledger.createBatch(near, "PR-2291", null, today().plusDays(40), Money.of("100"), false, "BQ", null);
            long b2 = ledger.createBatch(near, "PR-3000", null, today().plusDays(400), Money.of("100"), false, "BQ", null);
            long b3 = ledger.createBatch(far, "IB-1", null, today().plusDays(300), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", near, "BQ-TST-F" + near), List.of(Move.in(p.main(), b1, 240), Move.in(p.main(), b2, 100),
                    Move.in(p.main(), b3, 50)));
        });
        MvcResult created = send(post("/api/orders"), operator, order(p, c, new long[][] {{near, 5}, {far, 2}}))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].fefo.series").value("PR-2291"))
                .andExpect(jsonPath("$.lines[0].fefo.qty").value(240))
                .andExpect(jsonPath("$.lines[0].fefo.daysLeft").value(40))
                .andExpect(jsonPath("$.lines[0].fefo.near").value(true))
                .andExpect(jsonPath("$.lines[1].fefo.series").value("IB-1"))
                .andExpect(jsonPath("$.lines[1].fefo.near").value(false))
                .andReturn();
        String w = String.valueOf(p.warehouseId());
        mvc.perform(get("/api/orders/catalog").param("warehouseId", w).param("q", "fefo").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facets.flags.nearExpiry").value(1))
                .andExpect(jsonPath("$.items[?(@.productId == " + near + ")].fefo.series").value(hasItem("PR-2291")));
        mvc.perform(get("/api/orders/catalog").param("warehouseId", w).param("q", "fefo").param("flags", "NEAR_EXPIRY").cookie(operator))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].productId").value((int) near));
        // Mijoz kamida 60 kunlik muddat talab qilsa — 40 kunlik seriya unga sotilmaydi: birinchi seriya PR-3000
        jdbc.sql("UPDATE counterparty_branch_terms SET min_shelf_life_days = 60 WHERE counterparty_id = :c").param("c", c).update();
        mvc.perform(get("/api/orders/" + id(created)).cookie(operator))
                .andExpect(jsonPath("$.lines[0].fefo.series").value("PR-3000"))
                .andExpect(jsonPath("$.lines[0].fefo.near").value(false));
        // Zahiralangan qism boʻsh qoldiqqa kirmaydi (boshqa buyurtma 200 tani zahiraladi)
        jdbc.sql("UPDATE counterparty_branch_terms SET min_shelf_life_days = NULL WHERE counterparty_id = :c").param("c", c).update();
        long other = customer(p.branchId(), null);
        long o2 = draft(operator, order(p, other, new long[][] {{near, 200}}));
        send(post("/api/orders/" + o2 + "/submit"), operator, "").andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + id(created)).cookie(operator))
                .andExpect(jsonPath("$.lines[0].fefo.series").value("PR-2291"))
                .andExpect(jsonPath("$.lines[0].fefo.qty").value(40));
    }

    @Test
    void recallTraceShowsStockAndCustomersOfSeries() throws Exception {
        // TK-4/1: seriya izi — qoldiq (zona boʻyicha), mijozlarga ketgani; filial filtri, ruxsat, kalit
        Place p = place();
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            recallTrace(p);
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void recallTrace(Place p) throws Exception {
        CashTrip ct = cashTrip(p, 2, "2000", "2000");
        record Sold(long product, long batch, String number) {}
        Sold sold = jdbc.sql("""
                SELECT l.product_id, l.batch_id, b.number FROM sale_line l JOIN sale s ON s.id = l.sale_id JOIN batch b ON b.id = l.batch_id
                WHERE s.customer_id = :c LIMIT 1""")
                .param("c", ct.customers()[0])
                .query((rs, n) -> new Sold(rs.getLong(1), rs.getLong(2), rs.getString(3))).single();
        int stock = jdbc.sql("SELECT coalesce(sum(qty), 0)::int FROM stock_balance WHERE batch_id = :b").param("b", sold.batch())
                .query(Integer.class).single();
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        String url = "/api/recalls/trace?productId=" + sold.product() + "&series=";
        mvc.perform(get(url + " " + sold.number().toLowerCase(java.util.Locale.ROOT) + " ").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batches[0].series").value(sold.number()))
                .andExpect(jsonPath("$.totals.stock").value(stock))
                .andExpect(jsonPath("$.totals.sold").value(4))
                .andExpect(jsonPath("$.totals.returned").value(0))
                .andExpect(jsonPath("$.totals.atCustomers").value(4))
                .andExpect(jsonPath("$.totals.customers").value(2))
                .andExpect(jsonPath("$.customers[*].customerId", hasItem((int) ct.customers()[1])));
        // boshqa filial xodimi bu filial sotuvlarini koʻrmaydi
        Place other = place();
        mvc.perform(get(url + sold.number()).cookie(loginAs("WAREHOUSE_MANAGER", other.branchId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.sold").value(0))
                .andExpect(jsonPath("$.totals.stock").value(0));
        mvc.perform(get(url + "  ").cookie(keeper)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("recall.seriesRequired"));
        mvc.perform(get(url + sold.number()).cookie(loginAs("OPERATOR", p.branchId()))).andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(get(url + sold.number()).cookie(keeper)).andExpect(status().isForbidden());
    }

    @Test
    void recallCreatesCustomerReturnDraftsPerDeliveredSale() throws Exception {
        // TK-4/3: rekolkatsiyadan har yetkazilgan sotuv uchun QM loyihasi (RECALL, qolgan miqdor); takror — yangi yoʻq; qabul — «Qaytdi»
        Place p = place();
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            recallCustomerReturns(p);
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void recallCustomerReturns(Place p) throws Exception {
        long c1 = customer(p.branchId(), null);
        long c2 = customer(p.branchId(), null);
        long prod = product(p, "RQ Mijozdan qaytarish", "1000", 30, null, null);
        String series = "S-" + prod;
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long o1 = delivered(p, c1, prod, 5, operator, keeper, picker);
        delivered(p, c2, prod, 3, operator, keeper, picker);
        long sale1 = jdbc.sql("SELECT id FROM sale WHERE order_id = :o").param("o", o1).query(Long.class).single();
        long line1 = jdbc.sql("SELECT id FROM sale_line WHERE sale_id = :s").param("s", sale1).query(Long.class).single();
        String qmBody = "{\"saleId\":" + sale1 + ",\"lines\":[{\"saleLineId\":" + line1 + ",\"qty\":1,\"reason\":\"%s\"}]}";
        // RECALL sababi qoʻlda qoʻyilmaydi; oddiy QM (1 dona) — kutilmoqda, rekolkatsiya qolgan 4 tani oladi
        send(post("/api/customer-returns"), operator, qmBody.formatted("RECALL")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("qm.recallReasonManual"));
        send(post("/api/customer-returns"), operator, qmBody.formatted("DAMAGED")).andExpect(jsonPath("$.status").value("PENDING"));

        MvcResult created = send(post("/api/recalls"), keeper, "{\"productId\":" + prod + ",\"series\":\"" + series
                + "\",\"reason\":\"Xat 9\"}").andExpect(status().isOk()).andReturn();
        long recall = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.recall.id")).longValue();
        String rqNumber = JsonPath.read(created.getResponse().getContentAsString(), "$.recall.number");
        String url = "/api/recalls/" + recall + "/customer-returns";
        send(post(url), operator, "").andExpect(status().isForbidden());
        send(post(url), keeper, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created.length()").value(2))
                .andExpect(jsonPath("$.created[*].status", everyItem(is("PENDING"))))
                .andExpect(jsonPath("$.created[*].qty", org.hamcrest.Matchers.containsInAnyOrder(4, 3)))
                .andExpect(jsonPath("$.inTransit").value(0))
                .andExpect(jsonPath("$.all.length()").value(2));
        assertThat(jdbc.sql("""
                SELECT count(*)::int FROM customer_return_line l JOIN customer_return h ON h.id = l.customer_return_id
                WHERE h.recall_id = :r AND l.reason = 'RECALL' AND h.note LIKE :n""")
                .param("r", recall).param("n", rqNumber + ": Xat 9").query(Integer.class).single()).isEqualTo(2);
        // takror bosish — yangi hujjat yoʻq (kutilayotgan QM qolgandan ayriladi)
        send(post(url), keeper, "").andExpect(jsonPath("$.created.length()").value(0)).andExpect(jsonPath("$.all.length()").value(2));
        // izda: kutilmoqda
        String trace = "/api/recalls/trace?productId=" + prod + "&series=" + series;
        mvc.perform(get(trace).cookie(keeper))
                .andExpect(jsonPath("$.customers[?(@.customerId == " + c1 + ")].pending", hasItem(5)))
                .andExpect(jsonPath("$.customers[?(@.customerId == " + c2 + ")].pending", hasItem(3)));

        // ombor qabul qiladi — «Qaytdi» (POSTED), mijozda 0
        long qm2 = jdbc.sql("SELECT id FROM customer_return WHERE recall_id = :r AND customer_id = :c").param("r", recall).param("c", c2)
                .query(Long.class).single();
        send(post("/api/customer-returns/" + qm2 + "/approve"), keeper, "").andExpect(jsonPath("$.status").value("POSTED"));
        mvc.perform(get(url).cookie(keeper))
                .andExpect(jsonPath("$[?(@.id == " + qm2 + ")].status", hasItem("POSTED")));
        mvc.perform(get(trace).cookie(keeper))
                .andExpect(jsonPath("$.customers[?(@.customerId == " + c2 + ")].remaining", hasItem(0)))
                .andExpect(jsonPath("$.customers[?(@.customerId == " + c2 + ")].pending", hasItem(0)));
        // boshqa filial — hujjatlarni koʻrmaydi va yaratmaydi
        Cookie foreign = loginAs("WAREHOUSE_MANAGER", place().branchId());
        mvc.perform(get(url).cookie(foreign)).andExpect(jsonPath("$.length()").value(0));
        send(post(url), foreign, "").andExpect(jsonPath("$.created.length()").value(0));
        // TK-4/4 yopish: kutilayotgan QM → 409; qabul qilingach qoldiq bor → 409; begona filial → 403; hisobdan chiqarilgach → yopiladi
        String close = "/api/recalls/" + recall + "/close";
        send(post(close), keeper, "{}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("recall.pendingReturns"));
        long qm1 = jdbc.sql("SELECT id FROM customer_return WHERE recall_id = :r AND customer_id = :c").param("r", recall).param("c", c1)
                .query(Long.class).single();
        send(post("/api/customer-returns/" + qm1 + "/approve"), keeper, "").andExpect(jsonPath("$.status").value("POSTED"));
        // seriya boʻyicha oddiy (rekolkatsiyasiz) kutilayotgan QM ham yopishni toʻsadi
        mvc.perform(get("/api/recalls/" + recall).cookie(keeper))
                .andExpect(jsonPath("$.report.customerReturned").value(7))
                .andExpect(jsonPath("$.report.pendingReturns").value(1))
                .andExpect(jsonPath("$.report.canClose").value(false));
        send(post(close), keeper, "{}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("recall.pendingReturns"));
        long manual = jdbc.sql("SELECT id FROM customer_return WHERE recall_id IS NULL AND sale_id = :s AND status = 'PENDING'")
                .param("s", sale1).query(Long.class).single();
        send(post("/api/customer-returns/" + manual + "/reject"), keeper, "{\"reason\":\"Rekolkatsiya QM bilan qaytdi\"}")
                .andExpect(status().isOk());
        send(post(close), keeper, "{}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("recall.stockLeft"));
        send(post(close), foreign, "{}").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("recall.closeForeign"));
        record Bal(long zone, long batch, int qty) {}
        List<Bal> left = jdbc.sql("""
                SELECT zone_id, batch_id, qty FROM stock_balance WHERE qty > 0
                  AND batch_id IN (SELECT batch_id FROM batch_recall_batch WHERE recall_id = :r)""")
                .param("r", recall).query((rs, n) -> new Bal(rs.getLong(1), rs.getLong(2), rs.getInt(3))).list();
        tx.executeWithoutResult(st -> ledger.post(new DocRef("HS", recall, "HS-TST-" + recall),
                left.stream().map(b -> Move.out(b.zone(), b.batch(), b.qty())).toList()));
        send(post(close), keeper, "{\"note\":\" Hammasi yoʻq qilindi \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recall.status").value("CLOSED"))
                .andExpect(jsonPath("$.closeNote").value("Hammasi yoʻq qilindi"))
                .andExpect(jsonPath("$.report.stockLeft").value(0))
                .andExpect(jsonPath("$.report.outflows[*].docType", hasItem("HS")));
        assertThat(jdbc.sql("SELECT count(*)::int FROM batch_recall_batch WHERE recall_id = :r AND active").param("r", recall)
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*)::int FROM audit_log WHERE action = 'recall.close' AND entity_id = :r")
                .param("r", String.valueOf(recall)).query(Integer.class).single()).isEqualTo(1);
        send(post(close), keeper, "{}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("recall.closed"));
        send(post(url), keeper, "").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("recall.closed"));
    }

    @Test
    void recallBlocksSeriesReleasesReservationsAndMovesStockToQuarantine() throws Exception {
        // TK-4/2: rekolkatsiya — blok + zahira boʻshatish (buyurtmaga muammo) + Karantinga ZK, bitta tranzaksiyada; parallel zahira
        Place p = place();
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            recallDocument(p);
            recallVersusParallelReservations(place());
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private long addBatch(Place p, long product, String number, int years, int qty) {
        return tx.execute(s -> {
            long b = ledger.createBatch(product, number, null, LocalDate.now().plusYears(years), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", b, "BQ-TST-B" + b), List.of(Move.in(p.main(), b, qty)));
            return b;
        });
    }

    private int zoneQty(long zone, long batch) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0)::int FROM stock_balance WHERE zone_id = :z AND batch_id = :b")
                .param("z", zone).param("b", batch).query(Integer.class).single();
    }

    private void recallDocument(Place p) throws Exception {
        long c = customer(p.branchId(), null);
        long prod = product(p, "RQ Rekolkatsiya", "1000", 30, null, null);
        long bad = jdbc.sql("SELECT id FROM batch WHERE product_id = :p").param("p", prod).query(Long.class).single();
        String series = "S-" + prod;
        long good = addBatch(p, prod, "T-" + prod, 3, 5);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long o = draft(operator, order(p, c, new long[][] {{prod, 4}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        String reserved = "SELECT coalesce(sum(qty), 0)::int FROM stock_reservation WHERE doc_type = 'BY' AND doc_id = :o AND batch_id = :b AND status = 'ACTIVE'";
        assertThat(jdbc.sql(reserved).param("o", o).param("b", bad).query(Integer.class).single()).isEqualTo(4);

        String body = "{\"productId\":" + prod + ",\"series\":\" " + series.toLowerCase(java.util.Locale.ROOT) + " \",\"reason\":\"Ishlab chiqaruvchi xati 7\"}";
        send(post("/api/recalls"), operator, body).andExpect(status().isForbidden());
        send(post("/api/recalls"), keeper, "{\"productId\":" + prod + ",\"series\":\"YOQ-1\",\"reason\":\"x\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("recall.seriesUnknown"));
        MvcResult created = send(post("/api/recalls"), keeper, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recall.number").value(matchesPattern("^RQ-[A-Z]{3}-\\d{6}$")))
                .andExpect(jsonPath("$.recall.series").value(series))
                .andExpect(jsonPath("$.recall.status").value("ACTIVE"))
                .andExpect(jsonPath("$.batches.length()").value(1))
                .andExpect(jsonPath("$.quarantined").value(30))
                .andExpect(jsonPath("$.transfers.length()").value(1))
                .andExpect(jsonPath("$.released[0].docId").value(o))
                .andExpect(jsonPath("$.released[0].qty").value(4))
                .andReturn();
        long recall = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.recall.id")).longValue();
        // qoldiq Karantinda (ZK jurnali), toza seriya joyida; zahira boʻshadi, buyurtmaga muammo yozildi
        assertThat(zoneQty(p.main(), bad)).isZero();
        assertThat(zoneQty(p.quarantine(), bad)).isEqualTo(30);
        assertThat(zoneQty(p.main(), good)).isEqualTo(5);
        assertThat(jdbc.sql("""
                SELECT count(*)::int FROM stock_move m JOIN batch_recall_transfer rt ON rt.zone_transfer_id = m.doc_id
                WHERE m.doc_type = 'ZK' AND rt.recall_id = :r AND m.batch_id = :b""").param("r", recall).param("b", bad)
                .query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql(reserved).param("o", o).param("b", bad).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT reason FROM sales_order_issue WHERE order_id = :o").param("o", o).query(String.class).list())
                .containsExactly("WRONG_BATCH");
        assertThat(jdbc.sql("SELECT count(*)::int FROM audit_log WHERE action = 'recall.create' AND entity_id = :r")
                .param("r", String.valueOf(recall)).query(Integer.class).single()).isEqualTo(1);
        // blok: yangi buyurtma faqat toza seriyadan zahiralanadi; qaytgan (sotuv zonasiga kelgan) qoldiq ham sotuvga berilmaydi
        addStockTo(p, bad, 3);
        // shu seriya rekolkatsiyadan keyin yana kirim qilinsa (yangi partiya) — u ham bloklanadi (blok seriya boʻyicha)
        long again = addBatch(p, prod, series, 1, 6);
        assertThat(again).isNotEqualTo(bad);
        assertThat(tx.execute(s -> reservations.plan(p.warehouseId(), today(), java.util.Map.of(prod, 10))).get(prod))
                .extracting(x -> x.batchId() + ":" + x.qty()).containsExactly(good + ":5");
        long o2 = draft(operator, order(p, c, new long[][] {{prod, 5}}));
        send(post("/api/orders/" + o2 + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        assertThat(jdbc.sql(reserved).param("o", o2).param("b", good).query(Integer.class).single()).isEqualTo(5);
        assertThat(jdbc.sql(reserved).param("o", o2).param("b", bad).query(Integer.class).single()).isZero();
        // takror — 409; roʻyxat, karta, seriya izi
        send(post("/api/recalls"), keeper, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("recall.alreadyActive"));
        mvc.perform(get("/api/recalls").cookie(keeper)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) recall)));
        mvc.perform(get("/api/recalls/" + recall).cookie(keeper)).andExpect(status().isOk())
                .andExpect(jsonPath("$.recall.reason").value("Ishlab chiqaruvchi xati 7"));
        mvc.perform(get("/api/recalls/trace?productId=" + prod + "&series=" + series).cookie(keeper)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeRecall.id").value(recall))
                .andExpect(jsonPath("$.totals.quarantine").value(30));
        // hujjat oʻzgarmaydi (trigger)
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE batch_recall SET reason = 'x' WHERE id = :r")
                .param("r", recall).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    private void addStockTo(Place p, long batch, int qty) {
        tx.executeWithoutResult(s -> ledger.post(new DocRef("BQ", batch + 7, "BQ-TST-A" + batch), List.of(Move.in(p.main(), batch, qty))));
    }

    /** Rekolkatsiya va parallel FEFO zahiralar: qaysi biri oldin boʻlmasin, oxirida qaytarilgan seriyada faol zahira qolmaydi. */
    private void recallVersusParallelReservations(Place p) throws Exception {
        long prod = product(p, "RQ Parallel", "1000", 40, null, null);
        String series = "S-" + prod;
        long bad = jdbc.sql("SELECT id FROM batch WHERE product_id = :p").param("p", prod).query(Long.class).single();
        long good = addBatch(p, prod, "T-" + prod, 3, 40);
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        var pool = uz.yuzplus.TestTenants.pool(7);
        var go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        futures.add(pool.submit(() -> {
            go.await();
            send(post("/api/recalls"), keeper, "{\"productId\":" + prod + ",\"series\":\"" + series + "\",\"reason\":\"Parallel\"}")
                    .andExpect(status().isOk());
            return null;
        }));
        for (int i = 0; i < 6; i++) {
            long doc = 910_000 + i;
            futures.add(pool.submit(() -> {
                go.await();
                tx.executeWithoutResult(s -> reservations.reserve("TT", doc, "TT-" + doc, p.warehouseId(), today(),
                        List.of(new uz.yuzplus.inventory.StockReservations.Request(doc, prod, 5, "RQ Parallel"))));
                return null;
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(jdbc.sql("SELECT count(*)::int FROM stock_reservation WHERE batch_id = :b AND status = 'ACTIVE'").param("b", bad)
                .query(Integer.class).single()).isZero();
        assertThat(zoneQty(p.main(), bad)).isZero();
        assertThat(zoneQty(p.quarantine(), bad)).isEqualTo(40);
        assertThat(jdbc.sql("SELECT count(*)::int FROM stock_balance WHERE product_id = :p AND qty < 0").param("p", prod)
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT coalesce(sum(qty), 0)::int FROM stock_reservation WHERE batch_id = :b AND status = 'ACTIVE'")
                .param("b", good).query(Integer.class).single()).isLessThanOrEqualTo(40);
    }

    @Test
    void tripCashOverageGoesToChosenCustomerAndParallelAcceptIsSingle() throws Exception {
        Place p = place();
        CashTrip ct = cashTrip(p, 1, "1000", "1000");
        // HD1: bir martalik GPS nuqta — faqat o'z reysi, koordinata chegarasi; reys kartasida ko'rinadi
        String points = "/api/trips/" + ct.trip() + "/points";
        send(post(points), ct.driverSession(), "{\"stopId\":" + ct.stops()[0] + ",\"kind\":\"ARRIVED\",\"lat\":41.311081,\"lng\":69.240562,\"accuracy\":12}")
                .andExpect(status().isNoContent());
        send(post(points), ct.driverSession(), "{\"kind\":\"DELIVERED\",\"lat\":91,\"lng\":69.2}").andExpect(status().isBadRequest());
        send(post(points), ct.driverSession(), "{\"stopId\":999999999,\"kind\":\"DELIVERED\",\"lat\":41.3,\"lng\":69.2}").andExpect(status().isNotFound());
        send(post(points), loginAs("DRIVER", p.branchId()), "{\"kind\":\"DELIVERED\",\"lat\":41.3,\"lng\":69.2}").andExpect(status().isForbidden());
        mvc.perform(get("/api/trips/" + ct.trip()).cookie(loginAs("WAREHOUSE_MANAGER", p.branchId())))
                .andExpect(jsonPath("$.points.length()").value(1))
                .andExpect(jsonPath("$.points[0].kind").value("ARRIVED"))
                .andExpect(jsonPath("$.points[0].lat").value("41.311081"))
                .andExpect(jsonPath("$.points[0].stopId").value(ct.stops()[0]));
        // HT-3: mijoz nuqtasi — «Yetib keldim» va aniqligi past nuqta yozmaydi; yetkazilgan nuqta boʻsh boʻlsa yozadi, ustidan yozmaydi
        long customer = jdbc.sql("SELECT o.customer_id FROM trip_stop s JOIN sales_order o ON o.id = s.order_id WHERE s.id = :s")
                .param("s", ct.stops()[0]).query(Long.class).single();
        jdbc.sql("UPDATE counterparty SET geo_lat = NULL, geo_lng = NULL, geo_source = NULL, geo_at = NULL WHERE id = :c").param("c", customer).update();
        String geo = "SELECT coalesce(geo_lat::text || ',' || geo_lng::text || ',' || geo_source, '-') FROM counterparty WHERE id = :c";
        assertThat(jdbc.sql(geo).param("c", customer).query(String.class).single()).isEqualTo("-");
        send(post(points), ct.driverSession(), "{\"stopId\":" + ct.stops()[0] + ",\"kind\":\"DELIVERED\",\"lat\":41.2,\"lng\":69.1,\"accuracy\":500}")
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql(geo).param("c", customer).query(String.class).single()).isEqualTo("-");
        send(post(points), ct.driverSession(), "{\"stopId\":" + ct.stops()[0] + ",\"kind\":\"DELIVERED\",\"lat\":41.311081,\"lng\":69.240562,\"accuracy\":15}")
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql(geo).param("c", customer).query(String.class).single()).isEqualTo("41.311081,69.240562,DRIVER");
        // HV-9: haydovchi reysida bekatning mijoz nuqtasi koʻrinadi (eslatma uchun)
        mvc.perform(get("/api/trips/mine").cookie(ct.driverSession()))
                .andExpect(jsonPath("$.id").value(ct.trip()))
                .andExpect(jsonPath("$.stops[?(@.id == " + ct.stops()[0] + ")].lat").value("41.311081"))
                .andExpect(jsonPath("$.stops[?(@.id == " + ct.stops()[0] + ")].lng").value("69.240562"));
        send(post(points), ct.driverSession(), "{\"stopId\":" + ct.stops()[0] + ",\"kind\":\"PARTIAL\",\"lat\":40.1,\"lng\":68.1,\"accuracy\":5}")
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql(geo).param("c", customer).query(String.class).single()).isEqualTo("41.311081,69.240562,DRIVER");
        // HD1: yangi reys haqida haydovchiga bildirishnoma; push tokeni ro'yxatdan o'tadi
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND kind = 'trip.assigned'").param("e", ct.driver())
                        .query(Long.class).single())
                .isEqualTo(1);
        String token = "ExponentPushToken[t" + UniqueCodes.hex(8) + "]";
        send(post("/api/devices"), ct.driverSession(), "{\"token\":\"" + token + "\",\"platform\":\"ANDROID\"}").andExpect(status().isNoContent());
        send(post("/api/devices"), ct.driverSession(), "{\"token\":\"abc\",\"platform\":\"ANDROID\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT employee_id FROM device_token WHERE token = :t AND active").param("t", token).query(Long.class).single())
                .isEqualTo(ct.driver());
        // XV-10: boshqa xodim faol tokenni oʻziga oʻtkaza olmaydi (javob bir xil, egasi oʻzgarmaydi, audit yoziladi)
        Cookie cashier = loginAs("CASHIER", p.branchId());
        send(post("/api/devices"), cashier, "{\"token\":\"" + token + "\",\"platform\":\"IOS\"}").andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT employee_id FROM device_token WHERE token = :t AND active").param("t", token).query(Long.class).single())
                .isEqualTo(ct.driver());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'device.tokenConflict'").query(Long.class).single()).isPositive();
        send(post("/api/devices/remove"), ct.driverSession(), "{\"token\":\"" + token + "\"}").andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT active FROM device_token WHERE token = :t").param("t", token).query(Boolean.class).single()).isFalse();
        // Chiqqandan keyin (nofaol) — yangi xodimga oʻtadi (umumiy qurilma)
        send(post("/api/devices"), cashier, "{\"token\":\"" + token + "\",\"platform\":\"IOS\"}").andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT employee_id FROM device_token WHERE token = :t AND active").param("t", token).query(Long.class).single())
                .isNotEqualTo(ct.driver());
        jdbc.sql("UPDATE device_token SET active = false WHERE token = :t").param("t", token).update();
        long k = kassa(p.branchId());
        String accept = "/api/trips/" + ct.trip() + "/cash/accept";
        send(post(accept), cashier, "{\"accountId\":" + k + ",\"received\":\"2300\",\"note\":\"ortiqcha\",\"overageStopId\":999999999}")
                .andExpect(jsonPath("$.code").value("trip.cashOverageStopInvalid"));
        // Parallel: ikki kassir bir vaqtda — faqat bittasi qabul qiladi
        Cookie cashier2 = loginAs("CASHIER", p.branchId());
        String body = "{\"accountId\":" + k + ",\"received\":\"2300\",\"note\":\"ortiqcha\",\"overageStopId\":" + ct.stops()[0] + "}";
        var pool = uz.yuzplus.TestTenants.pool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (Cookie who : List.of(cashier, cashier2)) {
            futures.add(pool.submit(() -> {
                go.await();
                int st = send(post(accept), who, body).andReturn().getResponse().getStatus();
                if (st == 200) {
                    ok.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM trip_cash_accept WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isEqualTo(1);
        // Ortiqcha 300 — tanlangan (1-) mijozga avans; 2-mijoz to'liq yopildi; kamomad yo'q
        assertThat(debt(ct.customers()[0])).isEqualTo("-300.00");
        assertThat(debt(ct.customers()[1])).isEqualTo("0.00");
        assertThat(balanceOf(k)).isEqualTo("2300.00");
        assertThat(jdbc.sql("SELECT count(*) FROM employee_shortage WHERE employee_id = :e").param("e", ct.driver()).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT overage_stop_id FROM trip_cash_accept WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single())
                .isEqualTo(ct.stops()[0]);
        // V2-M4-2: ortiqcha 300 jismonan haydovchidan keldi — haydovchi qoldigʻi 2 000 − 2 000 − 300 = −300 (oʻz choʻntagidan bergan)
        assertThat(jdbc.sql("""
                SELECT string_agg(event || ':' || from_type || '>' || to_type || ':' || amount, ',' ORDER BY id) FROM custody_entry
                WHERE trip_id = :t AND event IN ('CASH_HANDOVER', 'CASH_OVERAGE')""").param("t", ct.trip()).query(String.class).single())
                .isEqualTo("CASH_HANDOVER:DRIVER>CASHBOX:1000.00,CASH_OVERAGE:DRIVER>CASHBOX:300.00,CASH_HANDOVER:DRIVER>CASHBOX:1000.00");
        assertThat(jdbc.sql("""
                SELECT coalesce(sum(CASE WHEN to_type = 'DRIVER' THEN amount ELSE -amount END), 0) FROM custody_entry
                WHERE trip_id = :t AND ((from_type = 'DRIVER' AND from_id = :e) OR (to_type = 'DRIVER' AND to_id = :e))""")
                .param("t", ct.trip()).param("e", ct.driver()).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("-300");
    }

    // ===== T8-1: haydovchi ilovasi «Xarajatlar» — reyssiz xarajat =====

    private ResultActions driverPhoto(long expenseId, Cookie session) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/driver/expenses/" + expenseId + "/photos")
                .file(new org.springframework.mock.web.MockMultipartFile("file", "chek.jpg", "image/jpeg", JPEG))
                .with(csrf()).cookie(session));
    }

    @Test
    void tripPointIsAcceptedOnlyOnActiveTrip() throws Exception {
        Place p = place();
        // cashTrip yakunlangan: «Qaytish kutilmoqda» — oxirgi bekatning kechikkan nuqtasi qabul qilinadi
        CashTrip ct = cashTrip(p, 1, "1000", "1000");
        String points = "/api/trips/" + ct.trip() + "/points";
        String body = "{\"stopId\":" + ct.stops()[0] + ",\"kind\":\"DELIVERED\",\"lat\":41.3,\"lng\":69.2,\"accuracy\":10}";
        send(post(points), ct.driverSession(), body).andExpect(status().isNoContent());
        jdbc.sql("UPDATE trip SET status = 'IN_TRANSIT' WHERE id = :t").param("t", ct.trip()).update();
        send(post(points), ct.driverSession(), body).andExpect(status().isNoContent());
        String count = "SELECT count(*)::int FROM trip_point WHERE trip_id = :t";
        assertThat(jdbc.sql(count).param("t", ct.trip()).query(Integer.class).single()).isEqualTo(2);
        // Hali boshlanmagan va yakunlangan reys — 409, nuqta yozilmaydi (DONE oxirida: trigger keyin oʻzgartirmaydi)
        for (String st : java.util.List.of("PLANNED", "DONE")) {
            jdbc.sql("UPDATE trip SET status = :s WHERE id = :t").param("s", st).param("t", ct.trip()).update();
            send(post(points), ct.driverSession(), body)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("trip.notInTransit"));
        }
        assertThat(jdbc.sql(count).param("t", ct.trip()).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void driverExpenseWithoutTripIsApprovedByCashier() throws Exception {
        Place p = place();
        Cookie driver = loginAs("DRIVER", p.branchId());
        long driverId = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        jdbc.sql("UPDATE money_account SET balance = 100000 WHERE id = :a").param("a", k).update();

        // Reyssiz — faqat «oʻz pulidan»; summa musbat; «Boshqa» — izoh
        send(post("/api/driver/expenses"), driver, "{\"kind\":\"MEAL\",\"amount\":\"100\",\"source\":\"ADVANCE\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.expenseNoTripSource"));
        send(post("/api/driver/expenses"), driver, "{\"kind\":\"OTHER\",\"amount\":\"100\",\"source\":\"OWN\"}")
                .andExpect(status().isBadRequest());
        send(post("/api/driver/expenses"), cashier, "{\"kind\":\"MEAL\",\"amount\":\"100\",\"source\":\"OWN\"}")
                .andExpect(status().isForbidden());
        String uuid = UUID.randomUUID().toString();
        String fuel = "{\"kind\":\"FUEL\",\"amount\":\"50 000,00\",\"source\":\"OWN\",\"liters\":5,\"clientUuid\":\"" + uuid + "\"}";
        long e1 = id(send(post("/api/driver/expenses"), driver, fuel).andExpect(status().isCreated()).andReturn());
        assertThat(id(send(post("/api/driver/expenses"), driver, fuel).andExpect(status().isCreated()).andReturn())).isEqualTo(e1);
        long e2 = id(send(post("/api/driver/expenses"), driver, "{\"kind\":\"MEAL\",\"amount\":\"15000\",\"source\":\"OWN\"}")
                .andExpect(status().isCreated()).andReturn());
        assertThat(jdbc.sql("SELECT driver_id FROM trip_expense WHERE id = :e").param("e", e1).query(Long.class).single()).isEqualTo(driverId);

        // Yoqilgʻi rasmsiz tasdiqlanmaydi; bir nechta rasm
        send(post("/api/trip-expenses/" + e1 + "/decide"), cashier, "{\"approve\":true,\"accountId\":" + k + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.expensePhotoRequired"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/driver/expenses/" + e1 + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "chek.jpg", "image/jpeg", NOT_IMAGE))
                        .with(csrf()).cookie(driver))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.photoInvalid"));
        driverPhoto(e1, driver).andExpect(status().isCreated());
        driverPhoto(e1, driver).andExpect(status().isCreated());
        mvc.perform(get("/api/trip-expenses/" + e1 + "/photos").cookie(driver)).andExpect(jsonPath("$.length()").value(2));

        // Boshqa haydovchi: koʻrmaydi, rasm qoʻsha olmaydi
        Cookie other = loginAs("DRIVER", place().branchId());
        mvc.perform(get("/api/driver/expenses").cookie(other)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        driverPhoto(e1, other).andExpect(status().isNotFound());
        mvc.perform(get("/api/trip-expenses/" + e1 + "/photos").cookie(other)).andExpect(status().isNotFound());

        // Oʻz xarajatlari: oy jami, tasdiq kutmoqda
        mvc.perform(get("/api/driver/expenses").cookie(driver))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].tripId").doesNotExist())
                .andExpect(jsonPath("$.total").value("65000.00"))
                .andExpect(jsonPath("$.pending").value("65000.00"))
                .andExpect(jsonPath("$.pendingCount").value(2));

        // Kassa: reyssiz tasdiq roʻyxati — oʻz filiali; boshqa filial kassiri koʻrmaydi
        mvc.perform(get("/api/trip-expenses/no-trip").cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) e1)));
        Cookie strangerCashier = loginAs("CASHIER", place().branchId());
        mvc.perform(get("/api/trip-expenses/no-trip").cookie(strangerCashier)).andExpect(jsonPath("$[*].id", not(hasItem((int) e1))));
        send(post("/api/trip-expenses/" + e1 + "/decide"), strangerCashier, "{\"approve\":false,\"reason\":\"x\"}").andExpect(status().isNotFound());
        send(post("/api/trip-expenses/" + e1 + "/decide"), driver, "{\"approve\":true,\"accountId\":" + k + "}").andExpect(status().isForbidden());

        // Tasdiq: KO chiqim (kassa 100 000 → 50 000); rad — sabab majburiy
        send(post("/api/trip-expenses/" + e1 + "/decide"), cashier, "{\"approve\":true}").andExpect(status().isBadRequest());
        send(post("/api/trip-expenses/" + e1 + "/decide"), cashier, "{\"approve\":true,\"accountId\":" + k + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.cashOp", matchesPattern("KO-[A-Z]{3}-\\d{6}")));
        assertThat(balanceOf(k)).isEqualTo("50000.00");
        send(post("/api/trip-expenses/" + e1 + "/decide"), cashier, "{\"approve\":false,\"reason\":\"Takror\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.expenseClosed"));
        driverPhoto(e1, driver).andExpect(status().isConflict());
        send(post("/api/trip-expenses/" + e2 + "/decide"), cashier, "{\"approve\":false,\"reason\":\" \"}").andExpect(status().isBadRequest());
        send(post("/api/trip-expenses/" + e2 + "/decide"), cashier, "{\"approve\":false,\"reason\":\"Chek yoʻq\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        assertThatThrownBy(() -> jdbc.sql("UPDATE trip_expense SET status = 'PENDING' WHERE id = :e").param("e", e2).update())
                .hasMessageContaining("Reyssiz xarajat hal qilingan");
        mvc.perform(get("/api/driver/expenses").cookie(driver))
                .andExpect(jsonPath("$.total").value("50000.00"))
                .andExpect(jsonPath("$.approved").value("50000.00"))
                .andExpect(jsonPath("$.pendingCount").value(0));
        // «Yoʻl xarajatlari» hisobotida reyssiz ham bor
        mvc.perform(get("/api/trip-expenses").param("branchId", String.valueOf(p.branchId())).cookie(loginAs("DIRECTOR", p.branchId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].id", hasItem((int) e2)));
    }

    // ===== HD2: reys avansi va yo'l xarajatlari =====

    private long expense(CashTrip ct, String json) throws Exception {
        return id(send(post("/api/trips/" + ct.trip() + "/expenses"), ct.driverSession(), json).andExpect(status().isCreated()).andReturn());
    }

    /** «Uzilgan soʻrov»: avans va xarajat qayta yuborilsa — bitta; kassa bir marta kamayadi; summa boshqa yoki begona xodim — 409. */
    @Test
    void retriedAdvanceAndExpenseAreWrittenOnce() throws Exception {
        Place p = place();
        CashTrip ct = cashTrip(p, 2, "2000");
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        jdbc.sql("UPDATE money_account SET balance = 10000 WHERE id = :a").param("a", k).update();
        String url = "/api/trips/" + ct.trip() + "/advances";
        String key = UUID.randomUUID().toString();
        String body = "{\"accountId\":" + k + ",\"amount\":\"6000\",\"clientRequestId\":\"" + key + "\"}";
        // Takrorda kassada 4 000 qolgan — rad etilmaydi, oʻsha avans
        for (int i = 0; i < 2; i++) {
            send(post(url), cashier, body).andExpect(status().isOk())
                    .andExpect(jsonPath("$.advances.length()").value(1))
                    .andExpect(jsonPath("$.advanceOpen").value("6000.00"));
        }
        send(post(url), cashier, body.replace("6000", "600")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("KO-")));
        send(post(url), loginAs("CASHIER", p.branchId()), body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));
        assertThat(balanceOf(k)).isEqualTo("4000.00");

        send(post(url), cashier, body.replace("}", ",\"note\":\"Yoqilgʻi\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        send(post(url), cashier, body.replace("}", ",\"note\":\"  \"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.advances.length()").value(1));

        // Parallel: bir kalitli 4 soʻrov — bitta avans
        String body2 = body.replace(key, UUID.randomUUID().toString()).replace("6000", "1000");
        var pool = uz.yuzplus.TestTenants.pool(4);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return send(post(url), cashier, body2).andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();
        for (var f : futures) {
            assertThat(f.get(60, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(200);
        }
        pool.shutdown();
        assertThat(balanceOf(k)).isEqualTo("3000.00");
        assertThat(jdbc.sql("SELECT count(*) FROM trip_advance WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isEqualTo(2);

        // Xarajat: kalit oʻsha, summa boshqa yoki reyssiz — eski yozuv jimgina qaytmaydi
        String meal = "{\"kind\":\"MEAL\",\"amount\":\"1300\",\"source\":\"OWN\",\"clientUuid\":\"" + UUID.randomUUID() + "\"}";
        long x = expense(ct, meal);
        assertThat(expense(ct, meal)).isEqualTo(x);
        send(post("/api/trips/" + ct.trip() + "/expenses"), ct.driverSession(), meal.replace("1300", "1400")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("1\u00A0300,00")));
        send(post("/api/driver/expenses"), ct.driverSession(), meal).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"));
        send(post("/api/driver/expenses"), loginAs("DRIVER", p.branchId()), meal).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));
        assertThat(jdbc.sql("SELECT count(*) FROM trip_expense WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isEqualTo(1);

        // Yoqilgʻi: litr (yaxlitlanadi), narx, odometr, izoh ham solishtiriladi; joylashuv va vaqt — yoʻq. Reyssizda
        String fuelKey = UUID.randomUUID().toString();
        String fuel = "{\"kind\":\"FUEL\",\"amount\":\"5000\",\"source\":\"OWN\",\"liters\":12.345,\"price\":\"405\",\"odometer\":70100,"
                + "\"note\":\" Zapravka \",\"clientUuid\":\"" + fuelKey + "\"}";
        long f1 = id(send(post("/api/driver/expenses"), ct.driverSession(), fuel).andExpect(status().isCreated()).andReturn());
        for (String same : List.of(fuel, fuel.replace("12.345", "12.35").replace("\"405\"", "\"405.00\"").replace(" Zapravka ", "Zapravka"),
                fuel.replace("}", ",\"lat\":41.3,\"lng\":69.2,\"spentAt\":\"2026-12-01T10:00:00Z\"}"))) {
            assertThat(id(send(post("/api/driver/expenses"), ct.driverSession(), same).andExpect(status().isCreated()).andReturn())).isEqualTo(f1);
        }
        for (String other : List.of(fuel.replace("12.345", "13"), fuel.replace("\"405\"", "\"406\""), fuel.replace("70100", "70101"),
                fuel.replace("Zapravka", "Boshqa"), fuel.replace("\"odometer\":70100,", ""), fuel.replace("\"liters\":12.345,", ""))) {
            send(post("/api/driver/expenses"), ct.driverSession(), other).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("request.changed"));
        }
        // Yoqilgʻi boʻlmagan turda litr saqlanmaydi — takrorda ham xalaqit bermaydi
        String mealLiters = fuel.replace("FUEL", "MEAL").replace(fuelKey, UUID.randomUUID().toString());
        long m1 = id(send(post("/api/driver/expenses"), ct.driverSession(), mealLiters).andExpect(status().isCreated()).andReturn());
        assertThat(id(send(post("/api/driver/expenses"), ct.driverSession(), mealLiters).andExpect(status().isCreated()).andReturn())).isEqualTo(m1);

        // Parallel: bir kalitli 4 xarajat — bitta yozuv, hammasi 201 va oʻsha id
        String meal2 = meal.replaceAll("\"clientUuid\":\"[^\"]+\"", "\"clientUuid\":\"" + UUID.randomUUID() + "\"");
        var expensePool = uz.yuzplus.TestTenants.pool(4);
        var go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Long>> expenses = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) {
            expenses.add(expensePool.submit(() -> {
                go.await();
                return expense(ct, meal2);
            }));
        }
        go.countDown();
        java.util.Set<Long> expenseIds = new java.util.HashSet<>();
        for (var f : expenses) {
            expenseIds.add(f.get(60, java.util.concurrent.TimeUnit.SECONDS));
        }
        expensePool.shutdown();
        assertThat(expenseIds).hasSize(1).doesNotContain(x);
        assertThat(jdbc.sql("SELECT count(*) FROM trip_expense WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isEqualTo(2);
    }

    /** Bekatda naqd/online, avans, xarajat va yoqilgʻi narxi — umumiy kiritma qoidasi (Money.parseInput): yaxlitlash va eksponent yoʻq. */
    @Test
    void tripStopCashAdvanceAndExpenseAmountsFollowStrictInputRule() throws Exception {
        Place p = place();
        // «1999,995» avval 2 000,00 ga yaxlitlanib toʻliq toʻlov boʻlib oʻtardi
        String[] badDeliver = {"{\"cash\":\"1999,995\"}", "{\"cash\":\"2E3\"}", "{\"cash\":\"2.000E3\"}", "{\"cash\":\"-1\"}",
                "{\"cash\":\"abc\"}", "{\"online\":\"1E3\",\"onlineMethod\":\"CLICK\"}", "{\"online\":\"999,999\",\"onlineMethod\":\"CLICK\"}"};
        // Toʻgʻri: U+00A0, boʻsh joy va vergul
        CashTrip ct = cashTrip(p, 2, badDeliver, "2\u00A0000,00", " 2 000 ");
        assertThat(jdbc.sql("SELECT string_agg(cash_collected::text, ',' ORDER BY id) FROM trip_stop WHERE trip_id = :t").param("t", ct.trip())
                .query(String.class).single()).isEqualTo("2000.00,2000.00");

        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        jdbc.sql("UPDATE money_account SET balance = 10000 WHERE id = :a").param("a", k).update();
        String trip = "/api/trips/" + ct.trip();
        for (String bad : new String[] {"3000,001", "3E3", "3.0E3", "abc"}) {
            send(post(trip + "/advances"), cashier, "{\"accountId\":" + k + ",\"amount\":\"" + bad + "\"}")
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.expenseAmountInvalid"));
        }
        for (String body : new String[] {"\"amount\":\"299,995\"", "\"amount\":\"3E2\"", "\"amount\":\"1200\",\"price\":\"95,995\"",
                "\"amount\":\"1200\",\"price\":\"9.6E1\""}) {
            String json = "{\"kind\":\"FUEL\",\"source\":\"OWN\",\"liters\":12.5," + body + "}";
            send(post(trip + "/expenses"), ct.driverSession(), json)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.expenseAmountInvalid"));
            send(post("/api/driver/expenses"), ct.driverSession(), json)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.expenseAmountInvalid"));
        }
        assertThat(balanceOf(k)).isEqualTo("10000.00");
        assertThat(jdbc.sql("SELECT count(*) FROM trip_advance WHERE trip_id = :t").param("t", ct.trip()).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM trip_expense WHERE driver_id = :d").param("d", ct.driver()).query(Long.class).single()).isZero();

        // Toʻgʻri: boʻsh joy, U+00A0, vergul
        send(post(trip + "/advances"), cashier, "{\"accountId\":" + k + ",\"amount\":\"3\u00A0000,50\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.advanceOpen").value("3000.50"));
        assertThat(balanceOf(k)).isEqualTo("6999.50");
        long fuel = expense(ct, "{\"kind\":\"FUEL\",\"amount\":\"1 200,00\",\"source\":\"ADVANCE\",\"liters\":12.5,\"price\":\"96,00\",\"odometer\":120400}");
        assertThat(jdbc.sql("SELECT amount::text || '|' || price::text FROM trip_expense WHERE id = :e").param("e", fuel).query(String.class).single())
                .isEqualTo("1200.00|96.00");
    }

    @Test
    void tripAdvanceAndExpensesSettleAtCashAccept() throws Exception {
        Place p = place();
        CashTrip ct = cashTrip(p, 2, "2000", "2000");
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        jdbc.sql("UPDATE money_account SET balance = 10000 WHERE id = :a").param("a", k).update();
        String trip = "/api/trips/" + ct.trip();

        // Avans: faqat kassir (payments.mt); KO chiqim, xarajat hisobotiga kirmaydi
        send(post(trip + "/advances"), ct.driverSession(), "{\"accountId\":" + k + ",\"amount\":\"3000\"}").andExpect(status().isForbidden());
        send(post(trip + "/advances"), cashier, "{\"accountId\":" + k + ",\"amount\":\"3000\",\"note\":\"Yoqilgʻi uchun\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.advanceOpen").value("3000.00"))
                .andExpect(jsonPath("$.advances[0].cashOp", matchesPattern("KO-[A-Z]{3}-\\d{6}")));
        assertThat(balanceOf(k)).isEqualTo("7000.00");

        // Haydovchi xarajatlari: takroriy clientUuid — o'sha yozuv; «Boshqa» — izoh majburiy; boshqa haydovchi — yo'q
        String uuid = UUID.randomUUID().toString();
        String fuelBody = "{\"kind\":\"FUEL\",\"amount\":\"1200\",\"source\":\"ADVANCE\",\"liters\":12.5,\"price\":\"96\",\"odometer\":120400,"
                + "\"clientUuid\":\"" + uuid + "\"}";
        long fuel = expense(ct, fuelBody);
        assertThat(expense(ct, fuelBody)).isEqualTo(fuel);
        long meal = expense(ct, "{\"kind\":\"MEAL\",\"amount\":\"300\",\"source\":\"OWN\"}");
        send(post(trip + "/expenses"), ct.driverSession(), "{\"kind\":\"OTHER\",\"amount\":\"500\",\"source\":\"COLLECTED\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.expenseNoteRequired"));
        send(post(trip + "/expenses"), ct.driverSession(), "{\"kind\":\"MEAL\",\"amount\":\"0\",\"source\":\"OWN\"}")
                .andExpect(jsonPath("$.code").value("trip.expenseAmountInvalid"));
        long other = expense(ct, "{\"kind\":\"OTHER\",\"amount\":\"500\",\"source\":\"COLLECTED\",\"note\":\"Moyka\"}");
        send(post(trip + "/expenses"), loginAs("DRIVER", p.branchId()), "{\"kind\":\"MEAL\",\"amount\":\"100\",\"source\":\"OWN\"}")
                .andExpect(status().isForbidden());
        mvc.perform(get(trip + "/money").cookie(ct.driverSession()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").value(3))
                .andExpect(jsonPath("$.expensesOpen").value("2000.00"))
                .andExpect(jsonPath("$.advanceOpen").value("3000.00"));
        mvc.perform(get(trip + "/money").cookie(loginAs("DRIVER", p.branchId()))).andExpect(status().isNotFound());
        // Limit (sozlama, 0 — o'chiq): 1 000 dan oshgan xarajat belgilanadi, bloklanmaydi
        jdbc.sql("UPDATE app_setting SET value = 1000 WHERE key = 'tripExpenseLimit'").update();
        mvc.perform(get(trip + "/money").cookie(cashier))
                .andExpect(jsonPath("$.expenses[?(@.id == " + fuel + ")].overLimit").value(hasItem(true)))
                .andExpect(jsonPath("$.expenses[?(@.id == " + meal + ")].overLimit").value(hasItem(false)));
        jdbc.sql("UPDATE app_setting SET value = 0 WHERE key = 'tripExpenseLimit'").update();
        mvc.perform(get("/api/trips/cash/extras").param("branchId", String.valueOf(p.branchId())).cookie(cashier))
                .andExpect(jsonPath("$[?(@.tripId == " + ct.trip() + ")].pending").value(hasItem(3)));

        // Qabul: har xarajatga qaror shart; yoqilg'i — chek rasmisiz emas; rad etishda sabab; bekat bo'yicha eski qabul — yo'q
        String accept = trip + "/cash/accept";
        String head = "{\"accountId\":" + k + ",\"received\":\"5000\",\"note\":\"Rad etilgan 500 topshirilmadi\",\"shortage\":\"500\"";
        String approveFuel = "{\"expenseId\":" + fuel + ",\"approve\":true}";
        String approveMeal = "{\"expenseId\":" + meal + ",\"approve\":true}";
        send(post(accept), cashier, head + "}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.expenseUndecided"));
        send(post(accept), cashier, head + ",\"expenses\":[" + approveFuel + "," + approveMeal + ",{\"expenseId\":" + other + ",\"approve\":false}]}")
                .andExpect(jsonPath("$.code").value("trip.expensePhotoRequired"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(trip + "/expenses/" + fuel + "/photo")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "chek.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(ct.driverSession()))
                .andExpect(status().isCreated());
        send(post(accept), cashier, head + ",\"expenses\":[" + approveFuel + "," + approveMeal + ",{\"expenseId\":" + other + ",\"approve\":false}]}")
                .andExpect(jsonPath("$.code").value("trip.expenseRejectReason"));
        send(post("/api/trips/cash/" + ct.stops()[0] + "/accept"), cashier, "{\"accountId\":" + k + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.cashUseTrip"));
        assertThat(balanceOf(k)).isEqualTo("7000.00");
        // Q12-4 (egasi 12.12.2026): limitdan oshgan xarajatni kassir tasdiqlay olmaydi — faqat Direktor / Bosh administrator
        jdbc.sql("UPDATE app_setting SET value = 1000 WHERE key = 'tripExpenseLimit'").update();
        try {
            send(post(accept), cashier, head + ",\"expenses\":[" + approveFuel + "," + approveMeal + ",{\"expenseId\":" + other
                            + ",\"approve\":false,\"reason\":\"Chek yoʻq\"}]}")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("trip.expenseOverLimit"));
        } finally {
            jdbc.sql("UPDATE app_setting SET value = 0 WHERE key = 'tripExpenseLimit'").update();
        }
        assertThat(balanceOf(k)).isEqualTo("7000.00");

        // Kutilgan = 4 000 naqd + 3 000 avans − 1 500 tasdiqlangan = 5 500; topshirildi 5 000 — rad etilgan 500 haydovchi kamomadi
        send(post(accept), cashier, head + ",\"expenses\":[" + approveFuel + "," + approveMeal + ",{\"expenseId\":" + other
                        + ",\"approve\":false,\"reason\":\"Chek yoʻq\"}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("5500.00"))
                .andExpect(jsonPath("$.diff").value("-500.00"))
                .andExpect(jsonPath("$.shortage").value("500.00"))
                .andExpect(jsonPath("$.advance").value("3000.00"))
                .andExpect(jsonPath("$.expenses").value("1500.00"))
                .andExpect(jsonPath("$.cashOps.length()").value(3))
                .andExpect(jsonPath("$.payments.length()").value(2));
        // Kassa: 7 000 + 4 000 MT + 3 000 avans qaytdi − 1 500 xarajat − 500 kamomad = 12 000 (= 7 000 + sanalgan 5 000)
        assertThat(balanceOf(k)).isEqualTo("12000.00");
        assertThat(jdbc.sql("""
                SELECT string_agg(c.direction || '|' || c.amount::text || '|' || i.name || '|' || c.source, ',' ORDER BY c.id)
                FROM cash_op c JOIN expense_item i ON i.id = c.expense_item_id WHERE c.account_id = :a AND c.source IN ('ADVANCE', 'TRIP_EXPENSE')""")
                        .param("a", k).query(String.class).single())
                .isEqualTo("OUT|3000.00|Haydovchiga avans|ADVANCE,IN|3000.00|Haydovchi avansi qaytdi|ADVANCE,"
                        + "OUT|1200.00|Transport va yoqilgʻi|TRIP_EXPENSE,OUT|300.00|Haydovchi ovqatlanishi|TRIP_EXPENSE");
        assertThat(jdbc.sql("SELECT string_agg(status, ',' ORDER BY id) FROM trip_expense WHERE trip_id = :t").param("t", ct.trip())
                        .query(String.class).single())
                .isEqualTo("APPROVED,APPROVED,REJECTED");
        assertThat(jdbc.sql("SELECT balance::text FROM employee_shortage_balance WHERE employee_id = :e AND branch_id = :b")
                        .param("e", ct.driver()).param("b", p.branchId()).query(String.class).single())
                .isEqualTo("500.00");
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", ct.trip()).query(String.class).single()).isEqualTo("DONE");
        assertThatThrownBy(() -> jdbc.sql("UPDATE trip_expense SET amount = 1 WHERE id = :e").param("e", fuel).update())
                .hasMessageContaining("qoʻshiladi");
        send(post(trip + "/expenses"), ct.driverSession(), "{\"kind\":\"MEAL\",\"amount\":\"100\",\"source\":\"OWN\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.expenseClosed"));
        Cookie director = loginAs("DIRECTOR", p.branchId());
        long advKo = jdbc.sql("SELECT id FROM cash_op WHERE account_id = :a AND source = 'ADVANCE' AND direction = 'OUT'").param("a", k)
                .query(Long.class).single();
        send(post("/api/cash-ops/" + advKo + "/cancel"), director, "{\"reason\":\"xato\"}").andExpect(jsonPath("$.code").value("cash.tripOp"));

        // Chek rasmi va hisobot
        mvc.perform(get("/api/trip-expenses/" + fuel + "/photo").cookie(cashier))
                .andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Security-Policy", containsString("sandbox")));
        mvc.perform(get("/api/trip-expenses").param("branchId", String.valueOf(p.branchId())).param("driverId", String.valueOf(ct.driver()))
                        .cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value("2000.00"))
                .andExpect(jsonPath("$.approved").value("1500.00"))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.byDriver[0].approved").value("1500.00"))
                .andExpect(jsonPath("$.byKind[0].key").value("FUEL"))
                .andExpect(jsonPath("$.byKind[0].liters").value("12.50"));
        mvc.perform(get("/api/trip-expenses").cookie(ct.driverSession())).andExpect(status().isForbidden());
    }

    @Test
    void tripExpensesAboveCashMeanCashierPaysDriverExactly() throws Exception {
        Place p = place();
        CashTrip ct = cashTrip(p, 1, "1000");
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        jdbc.sql("UPDATE money_account SET balance = 1000 WHERE id = :a").param("a", k).update();
        long repair = expense(ct, "{\"kind\":\"REPAIR\",\"amount\":\"1500\",\"source\":\"OWN\",\"note\":\"Shina\"}");
        String accept = "/api/trips/" + ct.trip() + "/cash/accept";
        String decided = ",\"expenses\":[{\"expenseId\":" + repair + ",\"approve\":true}]}";
        // Kutilgan = 1 000 − 1 500 = −500: kassa haydovchiga aynan 500 to'laydi
        send(post(accept), cashier, "{\"accountId\":" + k + ",\"received\":\"-400\",\"note\":\"x\"" + decided)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.cashReceivedInvalid"));
        send(post(accept), cashier, "{\"accountId\":" + k + ",\"received\":\"-500\"" + decided)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("-500.00"))
                .andExpect(jsonPath("$.diff").value("0.00"))
                .andExpect(jsonPath("$.expenses").value("1500.00"));
        assertThat(balanceOf(k)).isEqualTo("500.00");
        assertThat(debt(ct.customers()[0])).isEqualTo("0.00");
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", ct.trip()).query(String.class).single()).isEqualTo("DONE");
    }

    /**
     * Uzun sabab (300 belgi, API chegarasi): «Yetkazilmadi: » / «Qisman yetkazildi: » + sabab markirovka kodining {@code close_reason}
     * (VARCHAR 300) ustuniga sigʻadi — avval 500 berardi. Kodlar sotilgan holatda (markirovka zanjiri boshqa testlarda).
     */
    @Test
    void longReasonForUndeliveredAndPartialMarkedOrdersFitsMarkColumn() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie drv = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long a = product(p, "BY Uzun sabab A", "1000", 20, null, null);
        long b = product(p, "BY Uzun sabab B", "500", 20, null, null);
        long[] orders = new long[2];
        for (int i = 0; i < 2; i++) {
            long o = draft(operator, order(p, customer(p.branchId(), null), new long[][] {{a, 2}, {b, 1}}));
            send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
            send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":10}").andExpect(status().isOk());
            send(post("/api/orders/" + o + "/pick/start"), picker, "").andExpect(status().isOk());
            send(post("/api/orders/" + o + "/pick/finish"), picker, "{}").andExpect(jsonPath("$.status").value("MARKING"));
            passMarking(p.branchId(), o);
            String lines = jdbc.sql("SELECT string_agg(id::text, ',') FROM sales_order_line WHERE order_id = :o").param("o", o)
                    .query(String.class).single();
            send(post("/api/orders/" + o + "/check"), keeper, "{\"checkedLines\":[" + lines + "],\"places\":1}")
                    .andExpect(jsonPath("$.status").value("DOCUMENTING"));
            orders[i] = o;
        }
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "70" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        long trip = id(send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + orders[0] + "," + orders[1] + "]}").andExpect(status().isCreated()).andReturn());
        String t = "/api/trips/" + trip;
        long[] stops = new long[2];
        for (int i = 0; i < 2; i++) {
            stops[i] = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND order_id = :o").param("t", trip).param("o", orders[i])
                    .query(Long.class).single();
            send(post(t + "/stops/" + stops[i] + "/load"), drv, "{\"places\":1}").andExpect(status().isOk());
        }
        send(post(t + "/start"), drv, "").andExpect(status().isOk());
        String serial = "U" + UniqueCodes.nextInt(100_000, 999_999);
        for (long o : orders) {
            jdbc.sql("""
                    INSERT INTO sales_order_mark (order_id, line_id, batch_id, gtin, serial, batch_no, kind, raw, scanned_raw, status, scanned_by,
                                                  closed_by, closed_at)
                    SELECT :o, sl.order_line_id, sl.batch_id, '04601234567893', :s || sl.id, 'L1', 'D', '(01)04601234567893(21)' || :s || sl.id,
                           '0104601234567893' || '21' || :s || sl.id || chr(29) || '93Ab1c', 'SOLD', so.created_by, so.created_by, now()
                    FROM sale_line sl JOIN sale sa ON sa.id = sl.sale_id JOIN sales_order so ON so.id = sa.order_id WHERE sa.order_id = :o""")
                    .param("o", o).param("s", serial).update();
        }
        String why = "ʻ".repeat(300);
        // 1) qisman: B qatori toʻliq qaytdi — uning kodi «Qaytarilgan», sabab «Qisman yetkazildi: » + 300 belgi
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(t + "/stops/" + stops[0] + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(drv))
                .andExpect(status().isCreated());
        long saleLineB = jdbc.sql("SELECT sl.id FROM sale_line sl JOIN sale sa ON sa.id = sl.sale_id WHERE sa.order_id = :o AND sl.product_id = :p")
                .param("o", orders[0]).param("p", b).query(Long.class).single();
        send(post(t + "/stops/" + stops[0] + "/partial"), drv,
                "{\"reason\":\"" + why + "\",\"lines\":[{\"saleLineId\":" + saleLineB + ",\"qty\":1}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].outcome").value("PARTIAL"));
        // 2) yetkazilmadi: hamma kodlar «Qaytarilgan», sabab «Yetkazilmadi: » + 300 belgi
        send(post(t + "/stops/" + stops[1] + "/undeliver"), drv, "{\"reason\":\"" + why + "\"}").andExpect(status().isOk());

        record Mark(long order, String status, String reason) {}
        List<Mark> marks = jdbc.sql("SELECT order_id, status, close_reason FROM sales_order_mark WHERE order_id IN (:a, :b) AND status = 'RETURNED'")
                .param("a", orders[0]).param("b", orders[1])
                .query((rs, n) -> new Mark(rs.getLong(1), rs.getString(2), rs.getString(3))).list();
        assertThat(marks.stream().filter(m -> m.order() == orders[0])).hasSize(1)
                .allSatisfy(m -> assertThat(m.reason()).startsWith("Qisman yetkazildi: ʻ").endsWith("…").hasSize(300));
        assertThat(marks.stream().filter(m -> m.order() == orders[1])).hasSize(2)
                .allSatisfy(m -> assertThat(m.reason()).startsWith("Yetkazilmadi: ʻ").endsWith("…").hasSize(300));
        // Jurnal izohi ham ustunga sigʻdi
        assertThat(jdbc.sql("SELECT max(length(note)) FROM party_ledger WHERE note LIKE '%ʻʻʻ%' AND counterparty_id IN "
                        + "(SELECT customer_id FROM sales_order WHERE id IN (:a, :b))")
                .param("a", orders[0]).param("b", orders[1]).query(Integer.class).single()).isEqualTo(300);
    }

    /**
     * HD4: haydovchi kuni oxirigacha (API darajasida) — yuklash → 3 bekat (toʻliq / qisman / yetkazilmadi) → yoʻl xarajati → yakun →
     * kassir kam qabul: (a) mijoz toʻlamagan + (b) haydovchi kamomadi → kamomadni «Qaytardi» bilan yopish.
     */
    @Test
    void driverFullDayFromLoadToShortageClosed() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie drv = loginAs("DRIVER", p.branchId());
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY Haydovchi kuni", "1000", 20, null, null);
        long[] customers = new long[3];
        long[] orders = new long[3];
        for (int i = 0; i < 3; i++) {
            customers[i] = customer(p.branchId(), null);
            orders[i] = documenting(p, customers[i], prod, 2, 1, "DELIVERY", operator, keeper, picker);
        }
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "60" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        long trip = id(send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + orders[0] + "," + orders[1] + "," + orders[2] + "]}").andExpect(status().isCreated()).andReturn());
        String t = "/api/trips/" + trip;
        long[] stops = new long[3];
        for (int i = 0; i < 3; i++) {
            stops[i] = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND order_id = :o").param("t", trip).param("o", orders[i])
                    .query(Long.class).single();
            send(post(t + "/stops/" + stops[i] + "/load"), drv, "{\"places\":1}").andExpect(status().isOk());
        }
        send(post(t + "/start"), drv, "").andExpect(status().isOk());
        for (int i = 0; i < 2; i++) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(t + "/stops/" + stops[i] + "/photos")
                            .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                            .with(csrf()).cookie(drv))
                    .andExpect(status().isCreated());
        }
        // 1) toʻliq, naqd 2 000; 2) qisman — 1 dona qaytdi, naqd 1 000; 3) yetkazilmadi
        send(post(t + "/stops/" + stops[0] + "/deliver"), drv, "{\"cash\":\"2000\"}").andExpect(status().isOk());
        MvcResult lines = mvc.perform(get(t + "/stops/" + stops[1] + "/lines").cookie(drv)).andReturn();
        long saleLine = ((Number) JsonPath.read(lines.getResponse().getContentAsString(), "$[0].id")).longValue();
        send(post(t + "/stops/" + stops[1] + "/partial"), drv,
                "{\"reason\":\"1 tasini olmadi\",\"lines\":[{\"saleLineId\":" + saleLine + ",\"qty\":1}],\"cash\":\"1000\"}")
                .andExpect(jsonPath("$.stops[1].outcome").value("PARTIAL"));
        send(post(t + "/stops/" + stops[2] + "/undeliver"), drv, "{\"reason\":\"Doʻkon yopiq\"}").andExpect(status().isOk());
        // Yoʻl xarajati — oʻz pulidan ovqatlanish 300
        long meal = expense(new CashTrip(trip, driver, drv, stops, customers), "{\"kind\":\"MEAL\",\"amount\":\"300\",\"source\":\"OWN\"}");
        send(post(t + "/finish"), drv, "").andExpect(jsonPath("$.status").value("RETURN_WAIT"));

        // Kassir: kutilgan 3 000 − 300 = 2 700; sanaldi 2 400 — 1-mijoz 200 toʻlamagan (a), 100 haydovchi kamomadi (b)
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        send(post(t + "/cash/accept"), cashier, "{\"accountId\":" + k + ",\"received\":\"2400\",\"note\":\"300 kam\",\"unpaid\":[{\"stopId\":"
                + stops[0] + ",\"amount\":\"200\"}],\"shortage\":\"100\",\"expenses\":[{\"expenseId\":" + meal + ",\"approve\":true}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("2700.00"))
                .andExpect(jsonPath("$.unpaid").value("200.00"))
                .andExpect(jsonPath("$.shortage").value("100.00"))
                .andExpect(jsonPath("$.expenses").value("300.00"));
        assertThat(debt(customers[0])).isEqualTo("200.00");
        assertThat(debt(customers[1])).isEqualTo("0.00");
        assertThat(debt(customers[2])).isEqualTo("0.00");
        assertThat(balanceOf(k)).isEqualTo("2400.00");
        // Qaytgan tovar hali omborga topshirilmagan — reys «Qaytish kutilmoqda»
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :tr").param("tr", trip).query(String.class).single()).isEqualTo("RETURN_WAIT");
        mvc.perform(get("/api/trips/cash/extras").param("branchId", String.valueOf(p.branchId())).cookie(cashier))
                .andExpect(jsonPath("$[?(@.tripId == " + trip + ")]").isEmpty());

        // Kamomad yopildi — «Qaytardi»
        send(post("/api/shortages/repay"), cashier, "{\"branchId\":" + p.branchId() + ",\"employeeId\":" + driver + ",\"accountId\":" + k
                + ",\"amount\":\"100\"}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT balance::text FROM employee_shortage_balance WHERE employee_id = :e AND branch_id = :b")
                        .param("e", driver).param("b", p.branchId()).query(String.class).single())
                .isEqualTo("0.00");
        assertThat(balanceOf(k)).isEqualTo("2500.00");
    }

    /** HD2 koʻrik: xarajat naqdning katta qismini yesa va mijoz kam toʻlagan boʻlsa — kassa haydovchiga toʻlaydi, (a) taqsimot bilan. */
    @Test
    void negativeReceivedWithUnpaidSplit() throws Exception {
        Place p = place();
        CashTrip ct = cashTrip(p, 1, "1000");
        Cookie cashier = loginAs("CASHIER", p.branchId());
        long k = kassa(p.branchId());
        jdbc.sql("UPDATE money_account SET balance = 1000 WHERE id = :a").param("a", k).update();
        long repair = expense(ct, "{\"kind\":\"REPAIR\",\"amount\":\"900\",\"source\":\"COLLECTED\",\"note\":\"Shina\"}");
        String accept = "/api/trips/" + ct.trip() + "/cash/accept";
        String dec = ",\"expenses\":[{\"expenseId\":" + repair + ",\"approve\":true}]}";
        // Kutilgan 100; mijoz 300 kam toʻlagan — kassa haydovchiga 200 beradi
        send(post(accept), cashier, "{\"accountId\":" + k + ",\"received\":\"-200\",\"note\":\"mijoz kam\",\"unpaid\":[{\"stopId\":" + ct.stops()[0]
                + ",\"amount\":\"300\"}]" + dec)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expected").value("100.00"))
                .andExpect(jsonPath("$.diff").value("-300.00"));
        assertThat(debt(ct.customers()[0])).isEqualTo("300.00");
        assertThat(balanceOf(k)).isEqualTo("800.00");
    }

    // ===== HD (01.12.2026): yuklash ✓, bekatda to'lov, qarzga ruxsat, online nazorat =====

    private void photo(long trip, long stop, Cookie driverSession) throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stop + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "a.jpg", "image/jpeg", JPEG))
                        .with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());
    }

    private long notificationsOf(long employee, String kind) {
        return jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND kind = :k").param("e", employee).param("k", kind)
                .query(Long.class).single();
    }

    @Test
    void driverLoadCheckMixedPaymentsDebtApprovalOnlineConfirmRejectAndLimit() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie driverSession = loginAs("DRIVER", p.branchId());
        Cookie cashier = loginAs("CASHIER", p.branchId());
        Cookie cashier2 = loginAs("CASHIER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        long managerId = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov BRANCH_MANAGER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long driver = jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov DRIVER' AND branch_id = :b").param("b", p.branchId())
                .query(Long.class).single();
        long prod = product(p, "BY HD " + UniqueCodes.hex(4), "1000", 10, null, null);
        long c1 = customer(p.branchId(), null);
        long c2 = customer(p.branchId(), null);
        long c3 = customer(p.branchId(), null);
        long o1 = documenting(p, c1, prod, 1, 1, "DELIVERY", operator, keeper, picker);
        long o2 = documenting(p, c2, prod, 2, 1, "DELIVERY", operator, keeper, picker);
        long o3 = documenting(p, c3, prod, 1, 1, "DELIVERY", operator, keeper, picker);
        // 2-mijoz limiti 500 (buyurtma tasdiqlangandan keyin), 3-buyurtma — naqd
        jdbc.sql("UPDATE counterparty_branch_terms SET credit_limit = 500 WHERE counterparty_id = :c").param("c", c2).update();
        jdbc.sql("UPDATE sales_order SET payment_type = 'CASH' WHERE id = :o").param("o", o3).update();
        long vehicle = jdbc.sql("INSERT INTO vehicle (branch_id, plate_number, model) VALUES (:b, :p, 'Labo') RETURNING id")
                .param("b", p.branchId()).param("p", "50" + UniqueCodes.nextInt(100_000, 999_999)).query(Long.class).single();
        long trip = id(send(post("/api/trips"), keeper, "{\"vehicleId\":" + vehicle + ",\"driverId\":" + driver + ",\"tripDate\":\"" + today()
                + "\",\"orderIds\":[" + o1 + "," + o2 + "," + o3 + "]}").andExpect(status().isCreated()).andReturn());
        long[] stops = new long[3];
        long[] orders = {o1, o2, o3};
        for (int i = 0; i < 3; i++) {
            stops[i] = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND order_id = :o").param("t", trip).param("o", orders[i])
                    .query(Long.class).single();
        }
        String base = "/api/trips/" + trip;

        // HD1: farq — sabab majburiy; sabab bilan qabul qilinadi; «Hammasi toʻgʻri» qolganlarini belgilaydi
        send(post(base + "/stops/" + stops[0] + "/load"), driverSession, "{\"places\":2}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("trip.loadReasonRequired"));
        send(post(base + "/stops/" + stops[0] + "/load"), driverSession, "{\"places\":2,\"reason\":\"Bitta quti ortiqcha\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].loadedPlaces").value(2))
                .andExpect(jsonPath("$.stops[0].loadNote").value("Bitta quti ortiqcha"));
        assertThat(notificationsOf(jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Sinov WAREHOUSE_MANAGER' AND branch_id = :b")
                .param("b", p.branchId()).query(Long.class).single(), "trip.loadMismatch")).isEqualTo(1);
        send(post(base + "/load-all"), driverSession, "").andExpect(status().isOk()).andExpect(jsonPath("$.loaded").value(2));
        send(post(base + "/load-all"), driverSession, "").andExpect(jsonPath("$.loaded").value(0));
        mvc.perform(get(base).cookie(keeper)).andExpect(jsonPath("$.stops[1].loadedAt").isNotEmpty())
                .andExpect(jsonPath("$.stops[1].loadedPlaces").doesNotExist());
        send(post(base + "/start"), driverSession, "").andExpect(status().isOk());
        for (long s : stops) {
            photo(trip, s, driverSession);
        }
        // V2-M4-1: 2-bekatda mijoz imzosi bor — qarz tasdiqlangan boʻladi
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/trips/" + trip + "/stops/" + stops[1] + "/photos")
                        .file(new org.springframework.mock.web.MockMultipartFile("file", "s.png", "image/png", PNG))
                        .param("signature", "true").with(csrf()).cookie(driverSession))
                .andExpect(status().isCreated());

        // HD2: aralash (naqd 600 + online 400 Click) — to'liq; usulsiz online / ortiqcha summa taqiqlanadi
        String d1 = base + "/stops/" + stops[0] + "/deliver";
        send(post(d1), driverSession, "{\"cash\":\"600\",\"online\":\"400\"}").andExpect(jsonPath("$.code").value("trip.onlineMethodRequired"));
        send(post(d1), driverSession, "{\"cash\":\"700\",\"online\":\"400\",\"onlineMethod\":\"CLICK\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("trip.payOver"));
        send(post(d1), driverSession, "{\"cash\":\"600\",\"online\":\"400\",\"onlineMethod\":\"CLICK\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].cashCollected").value("600.00"))
                .andExpect(jsonPath("$.stops[0].online.amount").value("400.00"))
                .andExpect(jsonPath("$.stops[0].online.status").value("PENDING"));
        // Online tasdiqlanmaguncha qarz yopilmaydi (naqd ham Kassir qabul qilguncha)
        assertThat(debt(c1)).isEqualTo("1000.00");

        // HD2/HD3: faqat online 300 (bank) — qolgan 1 700 qarzga; limit 500 oshdi → menejerga bildirishnoma
        send(post(base + "/stops/" + stops[1] + "/deliver"), driverSession, "{\"online\":\"300\",\"onlineMethod\":\"BANK\"}")
                .andExpect(status().isOk());
        assertThat(notificationsOf(managerId, "trip.debtOverLimit")).isEqualTo(1);

        // HD4: naqd buyurtma to'liq qarzga — ruxsatsiz emas; so'rov → rad (sabab) / tasdiq
        String d3 = base + "/stops/" + stops[2] + "/deliver";
        send(post(d3), driverSession, "{}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.debtApprovalRequired"));
        long req = id(send(post(base + "/stops/" + stops[2] + "/debt-request"), driverSession, "{\"note\":\"Ertaga toʻlaydi\"}")
                .andExpect(status().isCreated()).andReturn());
        send(post(base + "/stops/" + stops[2] + "/debt-request"), driverSession, "{}").andExpect(jsonPath("$.code").value("trip.debtRequestExists"));
        assertThat(notificationsOf(managerId, "trip.debtRequest")).isEqualTo(1);
        mvc.perform(get("/api/trips/debt-requests").param("branchId", String.valueOf(p.branchId())).cookie(driverSession))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/trips/debt-requests").param("branchId", String.valueOf(p.branchId())).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + req + ")].orderId").value(hasItem((int) o3)));
        send(post("/api/trips/debt-requests/" + req + "/reject"), manager, "{\"reason\":\" \"}")
                .andExpect(jsonPath("$.code").value("trip.rejectReasonRequired"));
        send(post("/api/trips/debt-requests/" + req + "/approve"), driverSession, "").andExpect(status().isForbidden());
        send(post("/api/trips/debt-requests/" + req + "/approve"), manager, "").andExpect(status().isNoContent());
        send(post("/api/trips/debt-requests/" + req + "/approve"), manager, "").andExpect(jsonPath("$.code").value("trip.debtRequestDecided"));
        assertThat(notificationsOf(driver, "trip.debtApproved")).isEqualTo(1);
        send(post(d3), driverSession, "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[2].outcome").value("DELIVERED"))
                .andExpect(jsonPath("$.stops[2].debtRequest").value("APPROVED"))
                .andExpect(jsonPath("$.stops[2].cashCollected").doesNotExist());
        assertThat(debt(c3)).isEqualTo("1000.00");

        // V2-M4-1: qarz tasdigʻi — toʻliq toʻlangan bekatda yozuv yoʻq; imzoli — CONFIRMED; faqat rasm — UNCONFIRMED
        assertThat(jdbc.sql("SELECT count(*) FROM debt_confirmation WHERE stop_id = :s").param("s", stops[0]).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT status || ':' || evidence || ':' || amount FROM debt_confirmation WHERE stop_id = :s").param("s", stops[1])
                .query(String.class).single()).isEqualTo("CONFIRMED:SIGNATURE:1700.00");
        long dc3 = jdbc.sql("SELECT id FROM debt_confirmation WHERE stop_id = :s AND status = 'UNCONFIRMED' AND evidence = 'PHOTO' AND amount = 1000")
                .param("s", stops[2]).query(Long.class).single();
        mvc.perform(get("/api/debt-confirmations").cookie(driverSession)).andExpect(status().isForbidden());
        mvc.perform(get("/api/debt-confirmations").param("branchId", String.valueOf(p.branchId())).param("status", "UNCONFIRMED").cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + dc3 + ")].orderId").value(hasItem((int) o3)))
                .andExpect(jsonPath("$[?(@.stopId == " + stops[1] + ")]").isEmpty());
        String dcUrl = "/api/debt-confirmations/" + dc3 + "/decide";
        send(post(dcUrl), driverSession, "{\"decision\":\"CONFIRMED\",\"note\":\"x\"}").andExpect(status().isForbidden());
        send(post(dcUrl), manager, "{\"decision\":\"CUSTOMER_CLAIMS_PAID\",\"note\":\" \"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("trip.debtConfirmNoteRequired"));
        send(post(dcUrl), manager, "{\"decision\":\"CUSTOMER_CLAIMS_PAID\",\"note\":\"Dorixona mudiri: naqd haydovchiga berdik\"}")
                .andExpect(status().isNoContent());
        send(post(dcUrl), manager, "{\"decision\":\"CONFIRMED\",\"note\":\"Telefonda tasdiqladi\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("trip.debtConfirmDecided"));
        assertThat(notificationsOf(driver, "trip.debtClaimPaid")).isEqualTo(1);
        // Mijoz qarzi oʻzgarmaydi (javobgarlik qatlami); yozuv oʻchirilmaydi va qaror qayta yozilmaydi
        assertThat(debt(c3)).isEqualTo("1000.00");
        assertThatThrownBy(() -> jdbc.sql("UPDATE debt_confirmation SET status = 'CONFIRMED', evidence = 'MANAGER' WHERE id = :i")
                .param("i", dc3).update()).hasMessageContaining("oʻzgartirilmaydi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM debt_confirmation WHERE id = :i").param("i", dc3).update())
                .hasMessageContaining("oʻchirilmaydi");

        // Naqd bor — kassir qabul qilguncha «Qaytish kutilmoqda»
        send(post(base + "/finish"), driverSession, "").andExpect(jsonPath("$.status").value("RETURN_WAIT"));

        // HD5: tasdiqlanmagan online ro'yxati — Kassir ko'radi, haydovchi yo'q
        mvc.perform(get("/api/trips/online").cookie(driverSession)).andExpect(status().isForbidden());
        long on1 = jdbc.sql("SELECT id FROM trip_online_payment WHERE stop_id = :s").param("s", stops[0]).query(Long.class).single();
        long on2 = jdbc.sql("SELECT id FROM trip_online_payment WHERE stop_id = :s").param("s", stops[1]).query(Long.class).single();
        mvc.perform(get("/api/trips/online").param("branchId", String.valueOf(p.branchId())).cookie(cashier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.id == " + on1 + ")].method").value(hasItem("CLICK")));
        // Kassaga emas — terminal/bank hisobiga
        send(post("/api/trips/online/" + on1 + "/confirm"), cashier, "{\"accountId\":" + kassa(p.branchId()) + "}")
                .andExpect(jsonPath("$.code").value("payment.onlineAccountRequired"));
        long terminal = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'TERMINAL', :c, 'Terminal') RETURNING id")
                .param("b", p.branchId()).param("c", "T-" + UniqueCodes.hex(8)).query(Long.class).single();
        // Parallel: ikki kassir bir vaqtda tasdiqlaydi — faqat bitta MT
        var pool = uz.yuzplus.TestTenants.pool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (Cookie who : List.of(cashier, cashier2)) {
            futures.add(pool.submit(() -> {
                go.await();
                int st = send(post("/api/trips/online/" + on1 + "/confirm"), who, "{\"accountId\":" + terminal + "}").andReturn().getResponse().getStatus();
                if (st == 200) {
                    ok.incrementAndGet();
                }
                return null;
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get(60, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertThat(ok.get()).isEqualTo(1);
        assertThat(balanceOf(terminal)).isEqualTo("400.00");
        assertThat(debt(c1)).isEqualTo("600.00");
        assertThat(jdbc.sql("SELECT status FROM trip_online_payment WHERE id = :i").param("i", on1).query(String.class).single()).isEqualTo("CONFIRMED");

        // Rad: sabab majburiy, summa qarzda qoladi, haydovchiga bildirishnoma; qaror o'zgarmaydi
        send(post("/api/trips/online/" + on2 + "/reject"), cashier, "{}").andExpect(jsonPath("$.code").value("trip.rejectReasonRequired"));
        send(post("/api/trips/online/" + on2 + "/reject"), cashier, "{\"reason\":\"Pul tushmadi\"}").andExpect(status().isNoContent());
        send(post("/api/trips/online/" + on2 + "/confirm"), cashier, "{\"accountId\":" + terminal + "}")
                .andExpect(jsonPath("$.code").value("trip.onlineDecided"));
        assertThat(debt(c2)).isEqualTo("2000.00");
        assertThat(notificationsOf(driver, "trip.onlineRejected")).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("UPDATE trip_online_payment SET status = 'PENDING', decided_at = NULL, reason = NULL WHERE id = :i")
                .param("i", on2).update()).hasMessageContaining("oʻzgartirilmaydi");

        // Naqd 600 — reys bo'yicha qabul; 1-mijoz yopildi, reys yakunlandi
        send(post(base + "/cash/accept"), cashier, "{\"accountId\":" + kassa(p.branchId()) + ",\"received\":\"600\"}").andExpect(status().isOk());
        assertThat(debt(c1)).isEqualTo("0.00");
        assertThat(jdbc.sql("SELECT status FROM trip WHERE id = :t").param("t", trip).query(String.class).single()).isEqualTo("DONE");

        // V2-M4-2: javobgarlik jurnali — har harakat «kimdan → kimga»; qoldiq faqat jurnaldan
        assertThat(jdbc.sql("""
                SELECT string_agg(event || ':' || from_type || '>' || to_type || ':' || amount, ',' ORDER BY id) FROM custody_entry WHERE trip_id = :t""")
                .param("t", trip).query(String.class).single())
                .isEqualTo("ONLINE_PENDING:CUSTOMER>ONLINE:400.00,CASH_COLLECTED:CUSTOMER>DRIVER:600.00,ONLINE_PENDING:CUSTOMER>ONLINE:300.00,"
                        + "DEBT_CLAIMED_PAID:CUSTOMER>DRIVER:1000.00,ONLINE_CONFIRMED:ONLINE>CASHBOX:400.00,ONLINE_REJECTED:ONLINE>CUSTOMER:300.00,"
                        + "CASH_HANDOVER:DRIVER>CASHBOX:600.00");
        assertThat(jdbc.sql("""
                SELECT coalesce(sum(CASE WHEN to_type = 'ONLINE' THEN amount ELSE -amount END), 0) FROM custody_entry
                WHERE trip_id = :t AND (to_type = 'ONLINE' OR from_type = 'ONLINE')""").param("t", trip).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("0");
        mvc.perform(get("/api/custody/balances").cookie(driverSession)).andExpect(status().isForbidden());
        // Haydovchi qoʻlida: naqd 600 topshirildi, «mijoz haydovchiga toʻladim dedi» 1 000 — haydovchi javobgarligida
        mvc.perform(get("/api/custody/balances").param("branchId", String.valueOf(p.branchId())).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + driver + ")].balance").value(hasItem("1000.00")))
                .andExpect(jsonPath("$[?(@.id == " + driver + ")].type").value(hasItem("DRIVER")));
        mvc.perform(get("/api/custody/entries").param("type", "DRIVER").param("holderId", String.valueOf(driver))
                        .param("branchId", String.valueOf(p.branchId())).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].event").value("CASH_HANDOVER"))
                .andExpect(jsonPath("$[0].tripId").value((int) trip));
        assertThatThrownBy(() -> jdbc.sql("UPDATE custody_entry SET amount = 1 WHERE trip_id = :t").param("t", trip).update())
                .hasMessageContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM custody_entry WHERE trip_id = :t").param("t", trip).update())
                .hasMessageContaining("faqat qoʻshiladi");
    }

    // ===== ET (01.12.2026): quti etiketkalari =====

    @Test
    void boxLabelsSplitPrintReprintAndPlacesFix() throws Exception {
        Place p = place();
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        long prod = product(p, "BY ET " + UniqueCodes.hex(4), "1000", 20, null, null);
        long c = customer(p.branchId(), null);
        long o = documenting(p, c, prod, 2, 10, "DELIVERY", operator, keeper, picker);
        String base = "/api/box-labels/" + o;

        // Ruxsat: faqat labels.print (Ombor mudiri); operator — yo'q
        mvc.perform(get("/api/box-labels").cookie(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/box-labels").param("branchId", String.valueOf(p.branchId())).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[?(@.orderId == " + o + ")].places").value(hasItem(10)))
                .andExpect(jsonPath("$.orders[?(@.orderId == " + o + ")].printed").value(hasItem(0)))
                .andExpect(jsonPath("$.orders[?(@.orderId == " + o + ")].address").value(hasItem("Chilonzor 5")));

        // Tarkib: yig'indi jami bilan mos bo'lishi shart
        send(put(base + "/split"), keeper, "{\"original\":4,\"sbor\":5,\"bag\":2}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("labels.splitMismatch"));
        send(put(base + "/split"), keeper, "{\"original\":4,\"sbor\":5,\"bag\":1}").andExpect(status().isOk())
                .andExpect(jsonPath("$.split.sbor").value(5));

        // Hammasi: 10 ta, raqamlash original → sbor → xalta
        send(post(base + "/print"), keeper, "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(10))
                .andExpect(jsonPath("$.boxes.length()").value(10))
                .andExpect(jsonPath("$.boxes[3].kind").value("ORIGINAL"))
                .andExpect(jsonPath("$.boxes[4].kind").value("SBOR"))
                .andExpect(jsonPath("$.boxes[8].kind").value("SBOR"))
                .andExpect(jsonPath("$.boxes[9].kind").value("XALTA"))
                .andExpect(jsonPath("$.printedAt").isNotEmpty());
        // Qayta: faqat tanlanganlar; noto'g'ri raqam — rad
        send(post(base + "/print"), keeper, "{\"boxes\":[11]}").andExpect(jsonPath("$.code").value("labels.boxInvalid"));
        send(post(base + "/print"), keeper, "{\"boxes\":[7,3,7]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.boxes.length()").value(2))
                .andExpect(jsonPath("$.boxes[0].box").value(3));
        assertThat(jdbc.sql("SELECT string_agg(reprint::text || ':' || cardinality(boxes), ',' ORDER BY id) FROM box_label_print WHERE order_id = :o")
                .param("o", o).query(String.class).single()).isEqualTo("false:10,true:2");
        mvc.perform(get("/api/box-labels").param("branchId", String.valueOf(p.branchId())).cookie(keeper))
                .andExpect(jsonPath("$.orders[?(@.orderId == " + o + ")].printed").value(hasItem(10)))
                .andExpect(jsonPath("$.printedToday").value(12))
                .andExpect(jsonPath("$.reprintsToday").value(1));

        // Qutilar sonini tuzatish: tarkib mos kelmasa — o'chiriladi; jurnal o'zgarmaydi
        send(put(base + "/places"), keeper, "{\"places\":12}").andExpect(status().isOk())
                .andExpect(jsonPath("$.places").value(12))
                .andExpect(jsonPath("$.split").doesNotExist());
        assertThat(jdbc.sql("SELECT places FROM sales_order WHERE id = :o").param("o", o).query(Integer.class).single()).isEqualTo(12);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM box_label_print WHERE order_id = :o").param("o", o).update()).isNotNull();
    }

    // ---------- NQ: buyurtma navbati (egasi 04.12.2026) ----------

    @Autowired
    uz.yuzplus.sales.order.OrderQueue orderQueue;

    private long queued(Cookie operator, Cookie keeper, Place p, long c, long prod) throws Exception {
        long o = draft(operator, order(p, c, new long[][] {{prod, 1}}));
        send(post("/api/orders/" + o + "/submit"), operator, "").andExpect(jsonPath("$.status").value("QUEUED"));
        send(post("/api/orders/" + o + "/time"), keeper, "{\"pickMinutes\":15}").andExpect(status().isOk());
        return o;
    }

    private long nextId(Cookie picker) throws Exception {
        return id(send(post("/api/orders/pick/next"), picker, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKING")).andReturn());
    }

    /**
     * NQ1: qatʼiy navbat — yigʻuvchi oʻzi tanlamaydi («Keyingisi»: navbatsiz berilgani → shoshilinch → eng eski), toʻxtatilgani
     * oʻtkaziladi; «Shoshilinch» — Filial rahbari, «Navbatsiz berish» — Ombor mudiri (sabab majburiy, audit); NQ4 sabab ruxsatlari.
     */
    @Test
    void strictQueueUrgentOutOfQueueAndHold() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        long prod = product(p, "NQ Navbat", "1000", 100, null, null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie picker = loginAs("PICKER", p.branchId());
        Cookie picker2 = loginAs("PICKER", p.branchId());
        Cookie picker3 = loginAs("PICKER", p.branchId());
        long o1 = queued(operator, keeper, p, c, prod);
        long o2 = queued(operator, keeper, p, c, prod);
        long o3 = queued(operator, keeper, p, c, prod);

        // Navbat boshida emas — oʻzi tanlab boshlay olmaydi
        send(post("/api/orders/" + o2 + "/pick/start"), picker, "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("queue.notNext"));

        // Shoshilinch: faqat orders.urgent (Filial rahbari / Direktor), sabab majburiy
        send(post("/api/orders/" + o3 + "/urgent"), keeper, "{\"urgent\":true,\"reason\":\"Mijoz kutmoqda\"}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o3 + "/urgent"), manager, "{\"urgent\":true,\"reason\":\"\"}").andExpect(status().isBadRequest());
        send(post("/api/orders/" + o3 + "/urgent"), manager, "{\"urgent\":true,\"reason\":\"Kasalxona buyurtmasi\"}").andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + o3).cookie(manager))
                .andExpect(jsonPath("$.queue.urgent").value(true))
                .andExpect(jsonPath("$.queue.urgentReason").value("Kasalxona buyurtmasi"))
                .andExpect(jsonPath("$.queue.level").value("NORMAL"));
        assertThat(nextId(picker)).isEqualTo(o3);
        // Q12-2: Yigʻuvchida buyurtmalar roʻyxati yoʻq, lekin oʻz panelidagi (ombor bosqichidagi) buyurtma kartasi va ombor fakturasi ochiladi
        mvc.perform(get("/api/orders").cookie(picker)).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders/" + o3).cookie(picker)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(o3));
        mvc.perform(get("/api/orders/" + o3 + "/invoice-forms/WAREHOUSE2/xlsx").cookie(picker)).andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + o3 + "/invoice-forms/CLIENT1/xlsx").cookie(picker)).andExpect(status().isNotFound());

        // Toʻxtatish: Ombor mudiri «Tovar yoʻq»; Operator «Tovar yoʻq» — yoʻq, «Boshqa» — izohsiz yoʻq
        send(post("/api/orders/" + o1 + "/hold"), operator, "{\"reason\":\"NO_STOCK\"}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o1 + "/hold"), operator, "{\"reason\":\"OTHER\"}").andExpect(status().isBadRequest());
        send(post("/api/orders/" + o1 + "/hold"), keeper, "{\"reason\":\"NO_STOCK\"}").andExpect(status().isOk());
        mvc.perform(get("/api/orders/" + o1).cookie(keeper)).andExpect(jsonPath("$.queue.stopReason").value("NO_STOCK"));
        // Navbatsiz berish: faqat orders.outOfQueue; toʻxtatilgan — berilmaydi
        // Yaratilish tartibi: picker, picker2, picker3 — ikkinchisi
        long picker2Id = jdbc.sql("""
                SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = 'PICKER' AND e.branch_id = :b ORDER BY e.id LIMIT 1 OFFSET 1""")
                .param("b", p.branchId()).query(Long.class).single();
        send(post("/api/orders/" + o2 + "/assign-picker"), manager, "{\"pickerId\":" + picker2Id + ",\"reason\":\"Tez\"}").andExpect(status().isForbidden());
        send(post("/api/orders/" + o1 + "/assign-picker"), keeper, "{\"pickerId\":" + picker2Id + ",\"reason\":\"Tez\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("queue.onHold"));
        mvc.perform(get("/api/orders/pickers").param("branchId", String.valueOf(p.branchId())).cookie(keeper))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem((int) picker2Id)));
        send(post("/api/orders/" + o1 + "/release"), keeper, "").andExpect(status().isOk());
        send(post("/api/orders/" + o2 + "/assign-picker"), keeper, "{\"pickerId\":" + picker2Id + ",\"reason\":\"Haydovchi kutmoqda\"}")
                .andExpect(status().isOk());
        // Boshqa yigʻuvchi navbatsiz berilganini ololmaydi; picker2 «Keyingisi» — o2 (o1 eskiroq boʻlsa ham)
        send(post("/api/orders/" + o2 + "/pick/start"), picker3, "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("queue.assignedOther"));
        assertThat(nextId(picker2)).isEqualTo(o2);
        assertThat(nextId(picker3)).isEqualTo(o1);
        Cookie picker4 = loginAs("PICKER", p.branchId());
        send(post("/api/orders/pick/next"), picker4, "").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("queue.empty"));

        assertThat(jdbc.sql("SELECT string_agg(action || ':' || coalesce(reason, ''), ',' ORDER BY id) FROM audit_log WHERE entity_type = 'sales_order' "
                        + "AND entity_id IN (:a, :b) AND action IN ('order.urgent', 'order.outOfQueue')")
                .param("a", String.valueOf(o2)).param("b", String.valueOf(o3)).query(String.class).single())
                .contains("order.urgent:Kasalxona buyurtmasi").contains("order.outOfQueue:Haydovchi kutmoqda");
    }

    /** NQ1: parallel «Keyingisi» — ikki yigʻuvchi bir buyurtmani olmaydi (FOR UPDATE SKIP LOCKED). */
    @Test
    void parallelNextNeverGivesSameOrderTwice() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        long prod = product(p, "NQ Parallel", "1000", 100, null, null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long a = queued(operator, keeper, p, c, prod);
        long b = queued(operator, keeper, p, c, prod);
        Cookie[] pickers = {loginAs("PICKER", p.branchId()), loginAs("PICKER", p.branchId()), loginAs("PICKER", p.branchId())};
        java.util.concurrent.ExecutorService pool = uz.yuzplus.TestTenants.pool(pickers.length);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<MvcResult>> futures = new java.util.ArrayList<>();
        for (Cookie pk : pickers) {
            futures.add(pool.submit(() -> {
                go.await();
                return send(post("/api/orders/pick/next"), pk, "").andReturn();
            }));
        }
        go.countDown();
        List<Long> taken = new java.util.ArrayList<>();
        int empty = 0;
        for (var f : futures) {
            MvcResult r = f.get(30, java.util.concurrent.TimeUnit.SECONDS);
            if (r.getResponse().getStatus() == 200) {
                taken.add(id(r));
            } else {
                assertThat(r.getResponse().getStatus()).isEqualTo(409);
                empty++;
            }
        }
        pool.shutdown();
        assertThat(taken).containsExactlyInAnyOrder(a, b);
        assertThat(empty).isEqualTo(1);
    }

    /**
     * NQ2–NQ4: kutish darajasi (filial chegaralari), samarali toʻxtatish sababi (qarz limiti — avtomatik), qizil chegaradan
     * oshganda bir martalik eskalatsiya (Filial rahbari), «Diqqat talab qiladi» soni va «Turib qolgan buyurtmalar» hisoboti.
     */
    @Test
    void waitingLevelsEscalationAndStuckReport() throws Exception {
        Place p = place();
        long c = customer(p.branchId(), null);
        long limited = customer(p.branchId(), "100");
        long prod = product(p, "NQ Kutish", "1000", 100, null, null);
        Cookie operator = loginAs("OPERATOR", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        long managerId = jdbc.sql("SELECT max(e.id) FROM employee e JOIN role r ON r.id = e.role_id WHERE r.code = 'BRANCH_MANAGER' AND e.branch_id = :b")
                .param("b", p.branchId()).query(Long.class).single();
        long o = queued(operator, keeper, p, c, prod);
        long debt = draft(operator, order(p, limited, new long[][] {{prod, 5}}));
        send(post("/api/orders/" + debt + "/submit"), operator, "").andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        mvc.perform(get("/api/orders/" + debt).cookie(manager)).andExpect(jsonPath("$.queue.stopReason").value("DEBT_LIMIT"));

        jdbc.sql("UPDATE sales_order SET submitted_at = now() - interval '30 hours' WHERE id IN (:a, :b)").param("a", o).param("b", debt).update();
        mvc.perform(get("/api/orders/" + o).cookie(manager)).andExpect(jsonPath("$.queue.level").value("WARN"))
                .andExpect(jsonPath("$.queue.warnHours").value(24)).andExpect(jsonPath("$.queue.alertHours").value(48));
        // Filial chegaralari: faqat orders.queueSla; sariq < qizil
        send(put("/api/orders/queue/sla/" + p.branchId()), keeper, "{\"warnHours\":10,\"alertHours\":20}").andExpect(status().isForbidden());
        send(put("/api/orders/queue/sla/" + p.branchId()), manager, "{\"warnHours\":20,\"alertHours\":10}").andExpect(status().isBadRequest());
        send(put("/api/orders/queue/sla/" + p.branchId()), manager, "{\"warnHours\":10,\"alertHours\":20}")
                .andExpect(jsonPath("$.custom").value(true)).andExpect(jsonPath("$.alertHours").value(20));
        mvc.perform(get("/api/orders").param("branchId", String.valueOf(p.branchId())).cookie(manager))
                .andExpect(jsonPath("$.items[?(@.id == " + o + ")].queue.level", hasItem("ALERT")));
        mvc.perform(get("/api/home/director").param("branchId", String.valueOf(p.branchId())).cookie(manager))
                .andExpect(jsonPath("$.attention.stuckOrders").value(2));

        // Eskalatsiya: bir marta (filial rahbariga bildirishnoma)
        orderQueue.escalate(java.time.Instant.now());
        orderQueue.escalate(java.time.Instant.now());
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND dedup_key = :k")
                .param("e", managerId).param("k", "order-stuck-" + o).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT queue_escalated_at IS NOT NULL FROM sales_order WHERE id = :o").param("o", o).query(Boolean.class).single()).isTrue();

        // Hisobot: sabab × soni × oʻrtacha kun; ruxsatsizga — yoʻq
        mvc.perform(get("/api/reports/stuck-orders").param("branchId", String.valueOf(p.branchId())).cookie(keeper)).andExpect(status().isForbidden());
        mvc.perform(get("/api/reports/stuck-orders").param("branchId", String.valueOf(p.branchId())).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.groups[?(@.reason == 'DEBT_LIMIT')].count", hasItem(1)))
                .andExpect(jsonPath("$.groups.length()").value(2))
                .andExpect(jsonPath("$.groups[*].avgDays", everyItem(is("1.3"))))
                .andExpect(jsonPath("$.orders[0].level").value("ALERT"));
    }
}
