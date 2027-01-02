package uz.yuzplus.purchasing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import uz.yuzplus.inventory.StockReservations;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.UniqueCodes;

/** KR: qoralama → qabul (farq sababi, Qabul zonasi) → o'tkazish (zonalar, Karantin, qarz, to'lov kuni) → bekor qilish qoidalari. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ReceiptIT {

    private static final String PASSWORD = "Sinov-parol-2026";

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
    StockReservations reservations;

    @Autowired
    TransactionTemplate tx;
    @Autowired
    uz.yuzplus.finance.PartyLedger parties;

    @Autowired
    uz.yuzplus.purchasing.receipt.ReceiptReminders reminders;

    private record Place(long branchId, long warehouseId, long receiving, long main, long quarantine, long safe) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'KR sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(400_000_000L, 400_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "KR ombor " + code, null, Set.of(ZoneType.SAFE)));
        return new Place(b, w.id(), zone(w, ZoneType.RECEIVING), zone(w, ZoneType.MAIN), zone(w, ZoneType.QUARANTINE), zone(w, ZoneType.SAFE));
    }

    private static long zone(Warehouses.Warehouse w, ZoneType t) {
        return w.zones().stream().filter(z -> z.type() == t).findFirst().orElseThrow().id();
    }

    private long supplier(long branchId, Integer days) {
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(200_000_000L, 200_000_000L + 99_999_999L)))
                .param("n", "YB " + UniqueCodes.hex(6))
                .query(Long.class)
                .single();
        if (days != null) {
            jdbc.sql("INSERT INTO counterparty_branch_terms (counterparty_id, branch_id, supplier_payment_days) VALUES (:c, :b, :d)")
                    .param("c", id)
                    .param("b", branchId)
                    .param("d", days)
                    .update();
        }
        return id;
    }

    private long product(String name, boolean controlled) {
        return jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text, controlled)
                SELECT :c, :n, id, lower(:n), :ctl FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", UniqueCodes.productCode())
                .param("n", name)
                .param("ctl", controlled)
                .query(Long.class)
                .single();
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "kr" + UniqueCodes.hex(8);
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

    private static List<Integer> lineIds(MvcResult r) throws Exception {
        return JsonPath.read(r.getResponse().getContentAsString(), "$.lines[*].id");
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private static String line(long product, String batch, long zone, int qty, int bonus, String price) {
        return "{\"productId\":" + product + ",\"batchNumber\":\"" + batch + "\",\"expiryDate\":\"2028-06-30\",\"zoneId\":" + zone
                + ",\"qty\":" + qty + ",\"bonusQty\":" + bonus + ",\"price\":" + (price == null ? "null" : "\"" + price + "\"") + "}";
    }

    /** KR1: har kirim — oʻz yuk xati / hisob-faktura raqami (takror faktura taqiqlangan); izoh — yaqindagi oʻxshash partiya uchun. */
    private static String doc(Place p, long supplier, boolean prepaid, String... lines) {
        String u = UniqueCodes.hex(6);
        return "{\"warehouseId\":" + p.warehouseId() + ",\"supplierId\":" + supplier + ",\"receiptDate\":\"" + today()
                + "\",\"invoiceNumber\":\"F-77-" + u + "\",\"facturaNumber\":\"HF-501-" + u + "\",\"duplicateReason\":\"IT sinov\""
                + ",\"paymentType\":\"TRANSFER\",\"prepaid\":" + prepaid
                + ",\"discountKind\":\"PERCENT\",\"discountValue\":\"3\",\"lines\":[" + String.join(",", lines) + "]}";
    }

    /** KR1: hujjat nusxasi — yangi yuk xati / hisob-faktura raqamlari bilan (takror faktura taqiqlangan). */
    private static String fresh(String body) {
        String u = UniqueCodes.hex(6);
        return body.replaceAll("F-77-[0-9a-f]{6}", "F-77-" + u).replaceAll("HF-501-[0-9a-f]{6}", "HF-501-" + u);
    }

    private long stock(long zone, long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE zone_id = :z AND product_id = :p")
                .param("z", zone).param("p", product).query(Long.class).single();
    }

    private String debt(long branch, long supplier) {
        return jdbc.sql("SELECT coalesce(sum(amount), 0)::text FROM party_ledger WHERE branch_id = :b AND counterparty_id = :c AND side = 'SUPPLIER'")
                .param("b", branch).param("c", supplier).query(String.class).single();
    }

    @Test
    void draftAcceptPostWithDiffAndDebt() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long a = product("KR Ibuprofen", false);
        long c = product("KR Morfin", true);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());

        // Nazoratdagi mahsulot Asosiy zonaga — yo'q
        send(post("/api/receipts"), purchaser, doc(p, sup, false, line(c, "M-1", p.main(), 1, 0, "100")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.controlledZone"));

        MvcResult created = send(post("/api/receipts"), purchaser, doc(p, sup, false,
                        line(a, "IB-1", p.main(), 10, 1, "15000.50"), line(c, "M-1", p.safe(), 4, 0, "200000")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(matchesPattern("^KR-[A-Z]{3}-\\d{6}$")))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.facturaNumber").value(matchesPattern("^HF-501-.+$")))
                .andExpect(jsonPath("$.dueDate").value(today().plusDays(30).toString()))
                .andExpect(jsonPath("$.dueManual").value(false))
                .andExpect(jsonPath("$.amount").value("950005.00"))
                .andExpect(jsonPath("$.totalBonusQty").value(1))
                .andReturn();
        long doc = id(created);
        List<Integer> lines = lineIds(created);
        assertThat(stock(p.receiving(), a)).isZero();

        // Ombor mudiri narxni ko'rmaydi va narxli qoralamani tahrirlamaydi
        mvc.perform(get("/api/receipts/" + doc).cookie(keeper))
                .andExpect(jsonPath("$.pricesVisible").value(false))
                .andExpect(jsonPath("$.hasPrices").value(true))
                .andExpect(jsonPath("$.lines[0].price").doesNotExist())
                .andExpect(jsonPath("$.amount").doesNotExist())
                .andExpect(jsonPath("$.supplierBalance").doesNotExist())
                .andExpect(jsonPath("$.openAdvance").doesNotExist());
        send(put("/api/receipts/" + doc), keeper, doc(p, sup, false, line(a, "IB-1", p.main(), 10, 1, null)))
                .andExpect(status().isForbidden());

        // Farq bor — sabab majburiy va soniga mos
        String noReason = "{\"lines\":[{\"lineId\":" + lines.get(0) + ",\"receivedQty\":8,\"damagedQty\":0},{\"lineId\":" + lines.get(1)
                + ",\"receivedQty\":4,\"damagedQty\":0}]}";
        send(post("/api/receipts/" + doc + "/accept"), keeper, noReason)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.diffReasonRequired"));
        send(post("/api/receipts/" + doc + "/accept"), keeper, noReason.replace("\"damagedQty\":0}", "\"damagedQty\":0,\"diffReason\":\"EXCESS\"}"))
                .andExpect(status().isBadRequest());
        // 9 yaroqli + 1 shikastlangan; ikkinchi qator to'liq
        String ok = "{\"lines\":[{\"lineId\":" + lines.get(0) + ",\"receivedQty\":9,\"damagedQty\":1,\"diffReason\":\"DAMAGED\"},{\"lineId\":"
                + lines.get(1) + ",\"receivedQty\":4,\"damagedQty\":0}]}";
        send(post("/api/receipts/" + doc + "/accept"), keeper, ok)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.hasDiff").value(true))
                .andExpect(jsonPath("$.lines[0].bonusBatch").value("IB-1-B"))
                // Prototip `DocumentLinesGrid`: mahsulot belgilari va QQS stavkasi qatorda
                .andExpect(jsonPath("$.lines[0].controlled").isBoolean())
                .andExpect(jsonPath("$.lines[0].marked").isBoolean())
                .andExpect(jsonPath("$.lines[0].vatRate").isString());
        // Bildirishnoma: o'tkazish kutmoqda — kirim muallifiga (Xarid)
        assertThat(jdbc.sql("""
                SELECT count(*) FROM notification n JOIN receipt r ON r.created_by = n.employee_id
                WHERE n.dedup_key = :d AND r.id = :id""").param("d", "receipt.accepted:" + doc).param("id", doc).query(Integer.class).single())
                .isEqualTo(1);
        // Qabul zonasida, sotuvga yopiq; qarz yo'q
        assertThat(stock(p.receiving(), a)).isEqualTo(11);
        assertThat(stock(p.main(), a)).isZero();
        assertThat(debt(p.branchId(), sup)).isEqualTo("0");
        assertThatThrownBy(() -> jdbc.sql("UPDATE receipt_line SET qty = 1 WHERE receipt_id = :d").param("d", doc).update())
                .hasMessageContaining("faqat qoralamada");

        // O'tkazish: qaror majburiy; keyin zonalar va qarz
        send(post("/api/receipts/" + doc + "/post"), manager, "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.resolutionRequired"));
        send(post("/api/receipts/" + doc + "/post"), keeper, "{\"resolution\":\"ACTUAL\"}").andExpect(status().isForbidden());
        send(post("/api/receipts/" + doc + "/post"), manager, "{\"resolution\":\"DOCUMENT\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.resolution").value("DOCUMENT"))
                .andExpect(jsonPath("$.debtAmount").value("950005.00"))
                // HQ2: shikastlangan tovar qarzda qoladi, lekin alohida ko'rsatiladi (1 × 15 000,50)
                .andExpect(jsonPath("$.damagedAmount").value("15000.50"))
                .andExpect(jsonPath("$.supplierBalance").value("950005.00"));
        assertThat(stock(p.receiving(), a)).isZero();
        assertThat(stock(p.main(), a)).isEqualTo(10); // 9 + 1 bonus
        assertThat(stock(p.quarantine(), a)).isEqualTo(1);
        assertThat(stock(p.safe(), c)).isEqualTo(4);
        assertThat(debt(p.branchId(), sup)).isEqualTo("950005.00");

        // Kirim sahifasi: hujjat bo'yicha ochiq qoldiq, «To'langan» belgisi va tarix (audit)
        mvc.perform(get("/api/receipts/" + doc).cookie(manager)).andExpect(jsonPath("$.openAmount").value("950005.00"));
        mvc.perform(get("/api/receipts/" + doc).cookie(keeper)).andExpect(jsonPath("$.openAmount").value(org.hamcrest.Matchers.nullValue()));
        String krNo = jdbc.sql("SELECT number FROM receipt WHERE id = :d").param("d", doc).query(String.class).single();
        mvc.perform(get("/api/receipts").param("q", krNo).cookie(manager))
                .andExpect(jsonPath("$.items[?(@.id == " + doc + ")].paid").value(org.hamcrest.Matchers.contains(false)));
        tx.executeWithoutResult(st -> parties.record(new uz.yuzplus.finance.PartyLedger.DocRef("TY", 1, "TY-TST-000001"), p.branchId(), sup,
                uz.yuzplus.finance.PartyLedger.Side.SUPPLIER, new uz.yuzplus.shared.money.Money(new java.math.BigDecimal("-950005.00")), null, null,
                new uz.yuzplus.finance.PartyLedger.DocRef("KR", doc, "KR")));
        mvc.perform(get("/api/receipts/" + doc).cookie(manager)).andExpect(jsonPath("$.openAmount").value("0.00"));
        mvc.perform(get("/api/receipts").param("q", krNo).cookie(manager))
                .andExpect(jsonPath("$.items[?(@.id == " + doc + ")].paid").value(org.hamcrest.Matchers.contains(true)));
        mvc.perform(get("/api/receipts/" + doc + "/history").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("receipt.create"))
                .andExpect(jsonPath("$[-1].action").value("receipt.post"))
                .andExpect(jsonPath("$[?(@.action == 'receipt.accept')]", hasSize(1)));
        mvc.perform(get("/api/receipts/" + doc + "/history").cookie(loginAs("PICKER", p.branchId()))).andExpect(status().isForbidden());

        // «Mahsulot qo'shish» katalogi: shu YB mahsulotlari, ombordagi qoldiq, oxirgi narx (Ombor mudiriga narxsiz)
        mvc.perform(get("/api/receipts/catalog").param("warehouseId", "" + p.warehouseId()).param("supplierId", "" + sup)
                        .param("supplierOnly", "true").cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/receipts/catalog").param("warehouseId", "" + p.warehouseId()).param("supplierId", "" + sup)
                        .param("supplierOnly", "true").param("q", "ibuprofen").cookie(purchaser))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].productId").value((int) a))
                .andExpect(jsonPath("$.items[0].stock").value(11))
                .andExpect(jsonPath("$.items[0].lastPrice").value("15000.50"))
                .andExpect(jsonPath("$.items[0].lastDate").value(today().toString()));
        mvc.perform(get("/api/receipts/catalog").param("warehouseId", "" + p.warehouseId()).param("supplierId", "" + sup)
                        .param("supplierOnly", "true").param("q", "ibuprofen").cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].stock").value(11))
                .andExpect(jsonPath("$.items[0].lastPrice").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/api/receipts/catalog").param("warehouseId", "" + p.warehouseId()).cookie(loginAs("PICKER", p.branchId())))
                .andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT due_date FROM party_ledger WHERE doc_type = 'KR' AND doc_id = :d").param("d", doc).query(LocalDate.class).single())
                .isEqualTo(today().plusDays(30));
        // Partiya tannarxi — faktura narxi; bonus — 0
        assertThat(jdbc.sql("SELECT string_agg(number || ':' || cost, ',' ORDER BY id) FROM batch WHERE product_id = :p").param("p", a)
                        .query(String.class).single())
                .isEqualTo("IB-1:15000.50,IB-1-B:0.00");
        assertThatThrownBy(() -> jdbc.sql("UPDATE receipt SET debt_amount = 1 WHERE id = :d").param("d", doc).update())
                .hasMessageContaining("faqat bekor qilish");

        // Filial rahbari o'tkazilganni bekor qila olmaydi; partiyadan sotilgan bo'lsa Admin ham
        send(post("/api/receipts/" + doc + "/cancel"), manager, "{\"reason\":\"xato\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("receipt.cancelPostedForbidden"));
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE id = :l").param("l", lines.get(0).longValue()).query(Long.class).single();
        tx.executeWithoutResult(s -> ledger.post(new DocRef("SV", 9, "SV-TST-000009"), List.of(Move.out(p.main(), batch, 1))));
        Cookie admin = loginAs("ADMIN", null);
        send(post("/api/receipts/" + doc + "/cancel"), admin, "{\"reason\":\"xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.batchUsed"));
    }

    @Test
    void batchExpiryModuleOffAllowsReceiptWithoutExpiry() throws Exception {
        // KS4: muddat majburiy; «Partiya va muddat» moduli oʻchiq — muddatsiz partiya (9999-12-31), qoldiq va qarz odatdagidek
        Place p = place();
        long sup = supplier(p.branchId(), null);
        long a = product("KS4 muddatsiz", false);
        Cookie admin = loginAs("ADMIN", null);
        String noExpiry = line(a, "B-0", p.main(), 4, 0, "1000").replace("\"expiryDate\":\"2028-06-30\",", "");
        send(post("/api/receipts"), admin, doc(p, sup, false, noExpiry))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.expiryRequired"));
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'mod_batch_expiry'").update();
        try {
            MvcResult created = send(post("/api/receipts"), admin, doc(p, sup, false, noExpiry)).andExpect(status().isCreated()).andReturn();
            long doc = id(created);
            send(post("/api/receipts/" + doc + "/accept"), admin,
                    "{\"lines\":[{\"lineId\":" + lineIds(created).getFirst() + ",\"receivedQty\":4,\"damagedQty\":0}]}")
                    .andExpect(status().isOk());
            send(post("/api/receipts/" + doc + "/post"), admin, "{}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.debtAmount").value("4000.00"));
            assertThat(stock(p.main(), a)).isEqualTo(4);
            assertThat(jdbc.sql("SELECT expiry_date FROM batch WHERE product_id = :p").param("p", a).query(LocalDate.class).single())
                    .isEqualTo(LocalDate.of(9999, 12, 31));
            // Boshqa testlarning eslatmalariga (muddati oʻtgan qarz, bonus) aralashmasin — kirim bekor qilinadi
            send(post("/api/receipts/" + doc + "/cancel"), admin, "{\"reason\":\"KS4 sinovi tugadi\"}").andExpect(status().isOk());
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'mod_batch_expiry'").update();
        }
    }

    /**
     * Zahiradagi tovarli kirim bekor qilinmaydi — zahira tranzaksiyasi hali tugamagan boʻlsa ham (bekor qilish qulfni kutadi va
     * zahirani koʻradi). Zahira boʻshagach — bekor boʻladi, undan keyin zahira qilib boʻlmaydi.
     */
    @Test
    void cancelRejectedWhileStockReservedEvenInParallel() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), null);
        long a = product("KR zahira", false);
        Cookie admin = loginAs("ADMIN", null);
        MvcResult created = send(post("/api/receipts"), admin, doc(p, sup, false, line(a, "Z-1", p.main(), 5, 0, "1000"))).andReturn();
        long doc = id(created);
        send(post("/api/receipts/" + doc + "/accept"), admin,
                "{\"lines\":[{\"lineId\":" + lineIds(created).getFirst() + ",\"receivedQty\":5,\"damagedQty\":0}]}")
                .andExpect(status().isOk());
        send(post("/api/receipts/" + doc + "/post"), admin, "{}").andExpect(status().isOk());
        List<StockReservations.Request> want = List.of(new StockReservations.Request(1, a, 3, "Zahira sinovi"));
        ExecutorService pool = uz.yuzplus.TestTenants.pool(1);
        try {
            Future<MvcResult> waiting = tx.execute(s -> {
                reservations.reserve("BY", doc, "BY-TST-000777", p.warehouseId(), LocalDate.of(2027, 1, 1), want);
                Future<MvcResult> f = pool.submit(
                        () -> send(post("/api/receipts/" + doc + "/cancel"), admin, "{\"reason\":\"xato\"}").andReturn());
                // Zahira hali yozilmagan (commit yoʻq) — bekor qilish kutadi
                assertThatThrownBy(() -> f.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
                return f;
            });
            MvcResult r = waiting.get(30, TimeUnit.SECONDS);
            assertThat(r.getResponse().getStatus()).isEqualTo(409);
            assertThat((String) JsonPath.read(r.getResponse().getContentAsString(), "$.code")).isEqualTo("receipt.batchReserved");
            assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("BY-TST-000777");
        } finally {
            pool.shutdownNow();
        }
        assertThat(stock(p.main(), a)).isEqualTo(5);

        reservations.release("BY", doc);
        send(post("/api/receipts/" + doc + "/cancel"), admin, "{\"reason\":\"xato\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(stock(p.main(), a)).isZero();
        assertThatThrownBy(() -> reservations.reserve("BY", doc, "BY-TST-000777", p.warehouseId(), LocalDate.of(2027, 1, 1), want))
                .isInstanceOf(uz.yuzplus.shared.error.YuzplusException.class);
    }

    @Test
    void cancelPostedReversesStockAndDebt() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), null);
        long a = product("KR bekor", false);
        Cookie admin = loginAs("ADMIN", null);
        MvcResult created = send(post("/api/receipts"), admin, doc(p, sup, false, line(a, "B-1", p.main(), 5, 2, "1000"))).andReturn();
        long doc = id(created);
        // YB sharti yo'q — to'lov kuni = kirim sanasi
        assertThat(jdbc.sql("SELECT due_date FROM receipt WHERE id = :d").param("d", doc).query(LocalDate.class).single()).isEqualTo(today());
        send(post("/api/receipts/" + doc + "/accept"), admin,
                "{\"lines\":[{\"lineId\":" + lineIds(created).getFirst() + ",\"receivedQty\":5,\"damagedQty\":0}]}")
                .andExpect(status().isOk());
        send(post("/api/receipts/" + doc + "/post"), admin, "{}").andExpect(status().isOk()).andExpect(jsonPath("$.debtAmount").value("5000.00"));
        assertThat(stock(p.main(), a)).isEqualTo(7);

        send(post("/api/receipts/" + doc + "/cancel"), admin, "{\"reason\":\"Ikki marta kiritilgan\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(stock(p.main(), a)).isZero();
        assertThat(debt(p.branchId(), sup)).isEqualTo("0.00");
        assertThat(jdbc.sql("SELECT count(*) FROM party_ledger WHERE doc_type = 'KR' AND doc_id = :d").param("d", doc).query(Long.class).single())
                .isEqualTo(2);
    }

    /**
     * KS5-3: kasr miqdor — bazada butun «kichik birlik»da (1,250 kg = 1250, birlik aniqligi 3). Qator summasi
     * = narx × miqdor / 10^aniqlik, HALF_UP tiyingacha (har qator alohida); butun birlik (dona) — oʻzgarishsiz.
     * Hujjat summasi, roʻyxat (SQL), qabul, shikast, qarz — hammasi bir xil qoida bilan.
     */
    @Test
    void fractionalQtyAmountsUseUnitScale() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), null);
        long kg = jdbc.sql("INSERT INTO unit (name, short_name, scale) VALUES (:n, 'kg', 3) RETURNING id")
                .param("n", "Kilogramm KS5 " + UniqueCodes.hex(6))
                .query(Long.class)
                .single();
        long sugar = jdbc.sql("INSERT INTO product (code, name, unit_id, search_text) VALUES (:c, :n, :u, lower(:n)) RETURNING id")
                .param("c", UniqueCodes.productCode())
                .param("n", "Shakar KS5 " + UniqueCodes.hex(6))
                .param("u", kg)
                .query(Long.class)
                .single();
        long piece = product("KS5 dona", false);
        Cookie admin = loginAs("ADMIN", null);
        // 1,250 kg × 10 000,55 = 12 500,6875 → 12 500,69; 3 dona × 1 000 = 3 000 → jami 15 500,69
        MvcResult created = send(post("/api/receipts"), admin,
                doc(p, sup, false, line(sugar, "KS5-S", p.main(), 1250, 0, "10000.55"), line(piece, "KS5-D", p.main(), 3, 0, "1000")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value("15500.69"))
                .andReturn();
        long doc = id(created);
        String krNo = jdbc.sql("SELECT number FROM receipt WHERE id = :d").param("d", doc).query(String.class).single();
        mvc.perform(get("/api/receipts").param("q", krNo).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].amount").value("15500.69"));
        // Qabul: 1,200 kg yaxshi + 0,013 kg shikast = 1,213 kg → 12 130,67 (12 130,6671…); shikast 130,01 (130,00715)
        List<Integer> ids = lineIds(created);
        send(post("/api/receipts/" + doc + "/accept"), admin, "{\"lines\":[{\"lineId\":" + ids.get(0)
                + ",\"receivedQty\":1200,\"damagedQty\":13,\"diffReason\":\"DAMAGED\"},{\"lineId\":" + ids.get(1) + ",\"receivedQty\":3,\"damagedQty\":0}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.actualAmount").value("15130.67"));
        send(post("/api/receipts/" + doc + "/post"), admin, "{\"resolution\":\"ACTUAL\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.debtAmount").value("15130.67"))
                .andExpect(jsonPath("$.damagedAmount").value("130.01"));
        assertThat(debt(p.branchId(), sup)).isEqualTo("15130.67");
        assertThat(stock(p.main(), sugar)).isEqualTo(1200);
        assertThat(stock(p.quarantine(), sugar)).isEqualTo(13);
        try {
            stockValueUsesUnitScale(admin, p, sugar);
        } finally {
            // Ochiq qarz boshqa testlardagi muddat eslatmalariga aralashmasin (tekshiruv yiqilsa ham)
            send(post("/api/receipts/" + doc + "/cancel"), admin, "{\"reason\":\"KS5 sinov\"}").andExpect(status().isOk());
        }
        assertThat(debt(p.branchId(), sup)).isEqualTo("0.00");
        // SQL funksiyasi Java bilan bir xil: butun birlikda price × qty, kasrda HALF_UP 2 xona
        assertThat(jdbc.sql("SELECT yuzplus_qty_amount(10000.55, 1250, :p)::text").param("p", sugar).query(String.class).single())
                .isEqualTo("12500.69");
        assertThat(jdbc.sql("SELECT yuzplus_qty_amount(0.01, 499, :p)::text").param("p", sugar).query(String.class).single())
                .isEqualTo("0.00");
        assertThat(jdbc.sql("SELECT yuzplus_qty_amount(0.01, 500, :p)::text").param("p", sugar).query(String.class).single())
                .isEqualTo("0.01");
        assertThat(jdbc.sql("SELECT yuzplus_qty_amount(1000.00, 3, :p)::text").param("p", piece).query(String.class).single())
                .isEqualTo("3000.00");
        for (int i = 0; i < 50; i++) {
            long q = ThreadLocalRandom.current().nextLong(1, 5_000_000);
            String price = ThreadLocalRandom.current().nextInt(1, 9_999_999) + "." + String.format("%02d", ThreadLocalRandom.current().nextInt(100));
            String sql = jdbc.sql("SELECT yuzplus_qty_amount(CAST(:pr AS numeric), :q, :p)::text")
                    .param("pr", price).param("q", q).param("p", sugar).query(String.class).single();
            assertThat(sql).isEqualTo(uz.yuzplus.shared.money.Money.of(price).times(q, 3).amount().toPlainString());
        }
    }

    /** KS5-5: qoldiq qiymati (qoldiqlar ekrani) — har qator tannarx × miqdor / 10^aniqlik, HALF_UP. */
    private void stockValueUsesUnitScale(Cookie admin, Place p, long sugar) throws Exception {
        String cost = jdbc.sql("SELECT cost::text FROM batch WHERE product_id = :p").param("p", sugar).query(String.class).single();
        String sugarCode = jdbc.sql("SELECT code FROM product WHERE id = :p").param("p", sugar).query(String.class).single();
        uz.yuzplus.shared.money.Money value = uz.yuzplus.shared.money.Money.of(cost).times(1200, 3)
                .plus(uz.yuzplus.shared.money.Money.of(cost).times(13, 3));
        mvc.perform(get("/api/stock/products").param("q", sugarCode).param("branchId", String.valueOf(p.branchId())).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].total").value(1213))
                .andExpect(jsonPath("$.items[0].costSum").value(value.toString()));
        // Partiya qatorlari (asosiy 1,200 kg + karantin 0,013 kg) — har biri aniqlik bilan
        mvc.perform(get("/api/stock/batches").param("q", sugarCode).param("branchId", String.valueOf(p.branchId())).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.qty == 1200)].costSum").value(contains(uz.yuzplus.shared.money.Money.of(cost).times(1200, 3).toString())))
                .andExpect(jsonPath("$.items[?(@.qty == 13)].costSum").value(contains(uz.yuzplus.shared.money.Money.of(cost).times(13, 3).toString())));
    }

    @Test
    void acceptedCanBeCancelledAndPrepaidHasNoDue() throws Exception {
        Place p = place();
        Place other = place();
        long sup = supplier(p.branchId(), 10);
        long a = product("KR oldindan", false);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        MvcResult created = send(post("/api/receipts"), manager, doc(p, sup, true, line(a, "P-1", p.main(), 3, 0, "500")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dueDate").doesNotExist())
                .andExpect(jsonPath("$.prepaid").value(true))
                .andReturn();
        long doc = id(created);
        send(post("/api/receipts/" + doc + "/accept"), manager,
                "{\"lines\":[{\"lineId\":" + lineIds(created).getFirst() + ",\"receivedQty\":3,\"damagedQty\":0}]}")
                .andExpect(status().isOk());
        assertThat(stock(p.receiving(), a)).isEqualTo(3);
        send(post("/api/receipts/" + doc + "/cancel"), manager, "{\"reason\":\"YB qaytarib oldi\"}").andExpect(status().isOk());
        assertThat(stock(p.receiving(), a)).isZero();

        // Boshqa filial xodimi ko'rmaydi; Buxgalter yarata olmaydi
        Cookie otherKeeper = loginAs("WAREHOUSE_MANAGER", other.branchId());
        mvc.perform(get("/api/receipts/" + doc).cookie(otherKeeper)).andExpect(status().isNotFound());
        Cookie accountant = loginAs("ACCOUNTANT", p.branchId()); // E3: Buxgalter — o'z filiali
        send(post("/api/receipts"), accountant, doc(p, sup, false, line(a, "P-2", p.main(), 1, 0, "1"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/receipts").param("branchId", String.valueOf(p.branchId())).cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].status").value("CANCELLED"));
        // .xlsx eksport (T12-audit №4): ro'yxat filtrlari bilan; boshqa filial xodimi — faqat o'z filiali (bo'sh fayl)
        byte[] xlsx = mvc.perform(get("/api/receipts/export").param("branchId", String.valueOf(p.branchId())).cookie(accountant))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andReturn().getResponse().getContentAsByteArray();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).isEqualTo("Raqam");
            assertThat(sheet.getRow(3).getCell(5).getStringCellValue()).isEqualTo("Bekor qilingan");
        }
        mvc.perform(get("/api/receipts/export").cookie(otherKeeper)).andExpect(status().isOk());
    }

    private String postedReceipt(Cookie who, String body) throws Exception {
        MvcResult created = send(post("/api/receipts"), who, body).andExpect(status().isCreated()).andReturn();
        long doc = id(created);
        StringBuilder accept = new StringBuilder("{\"lines\":[");
        List<Integer> ids = lineIds(created);
        List<Integer> qtys = JsonPath.read(created.getResponse().getContentAsString(), "$.lines[*].qty");
        for (int i = 0; i < ids.size(); i++) {
            accept.append(i == 0 ? "" : ",").append("{\"lineId\":").append(ids.get(i)).append(",\"receivedQty\":").append(qtys.get(i))
                    .append(",\"damagedQty\":0}");
        }
        send(post("/api/receipts/" + doc + "/accept"), who, accept.append("]}").toString()).andExpect(status().isOk());
        return String.valueOf(doc);
    }

    /** Bonus balans yorligʻi (prototip Payables): kirimlar holati, «Bonus berilmadi» — sabab bilan, bir marta, balansga taʼsir yoʻq. */
    @Test
    void bonusReceiptsListAndDecline() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 15);
        long a = product("KR bonus rad", false);
        Cookie admin = loginAs("ADMIN", null);
        String kr1 = postedReceipt(admin, doc(p, sup, false, line(a, "D1", p.main(), 10, 0, "1000")));
        send(post("/api/receipts/" + kr1 + "/post"), admin, "{}").andExpect(status().isOk());
        String kr2 = postedReceipt(admin, doc(p, sup, false, line(a, "D2", p.main(), 5, 0, "1000")));
        send(post("/api/receipts/" + kr2 + "/post"), admin, "{}").andExpect(status().isOk());

        String r1 = "$.rows[?(@.receiptId == " + kr1 + ")]";
        String r2 = "$.rows[?(@.receiptId == " + kr2 + ")]";
        String bal = "$.balances[?(@.supplierId == " + sup + ")]";
        mvc.perform(get("/api/supplier-bonuses/receipts").param("branchId", "" + p.branchId()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").exists())
                .andExpect(jsonPath(r1 + ".state").value(contains("PENDING")))
                .andExpect(jsonPath(r1 + ".receiptSum").value(contains("10000.00")))
                .andExpect(jsonPath(r1 + ".amount").value(contains("300.00")))
                .andExpect(jsonPath(r1 + ".percent").value(contains("3")))
                .andExpect(jsonPath(bal + ".pending").value(contains("450.00")))
                .andExpect(jsonPath(bal + ".pendingCount").value(contains(2)));
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        mvc.perform(get("/api/supplier-bonuses/receipts").cookie(keeper)).andExpect(status().isForbidden());
        send(post("/api/receipts/" + kr1 + "/bonus/decline"), keeper, "{\"reason\":\"YB rad etdi\"}").andExpect(status().isForbidden());
        send(post("/api/receipts/" + kr1 + "/bonus/decline"), admin, "{\"reason\":\"  \"}").andExpect(status().isBadRequest());

        send(post("/api/receipts/" + kr1 + "/bonus/decline"), admin, "{\"reason\":\"YB rad etdi\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bonusDeclineReason").value("YB rad etdi"))
                .andExpect(jsonPath("$.bonusNumber").doesNotExist());
        send(post("/api/receipts/" + kr1 + "/bonus/decline"), admin, "{\"reason\":\"yana\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.bonusDeclined"));
        send(post("/api/receipts/" + kr1 + "/bonus"), admin, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.bonusDeclined"));
        send(post("/api/receipts/" + kr2 + "/bonus"), admin, "").andExpect(status().isOk());
        send(post("/api/receipts/" + kr2 + "/bonus/decline"), admin, "{\"reason\":\"kech\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.bonusConfirmed"));

        mvc.perform(get("/api/supplier-bonuses/receipts").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath(r1 + ".state").value(contains("DECLINED")))
                .andExpect(jsonPath(r1 + ".declineReason").value(contains("YB rad etdi")))
                .andExpect(jsonPath(r2 + ".state").value(contains("CONFIRMED")))
                .andExpect(jsonPath(r2 + ".bnsNumber").value(contains(matchesPattern("^BNS-[A-Z]{2,4}-\\d{6}$"))))
                .andExpect(jsonPath(r2 + ".amount").value(contains("150.00")))
                .andExpect(jsonPath(bal + ".balance").value(contains("150.00")))
                .andExpect(jsonPath(bal + ".pending").value(contains("0.00")))
                .andExpect(jsonPath(bal + ".pendingCount").value(contains(0)));
        // Rad etilgan bonus kutilayotganlarga kirmaydi; balans jurnaliga yozuv yoʻq
        mvc.perform(get("/api/supplier-bonuses/" + sup).param("branchId", "" + p.branchId()).cookie(admin))
                .andExpect(jsonPath("$.pending", hasSize(0)))
                .andExpect(jsonPath("$.moves", hasSize(1)));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'receipt.bonusDecline' AND entity_id = :id").param("id", kr1)
                        .query(Long.class).single())
                .isEqualTo(1L);
    }

    /** Ro'yxat (prototip `Receipts`): yorliqlar soni, YB/ombor/sana/qidiruv filtrlari, bonus ustunlari, kartalar, narx yashirinligi. */
    @Test
    void listHasTabsFiltersBonusColumnsAndCards() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 10);
        long a = product("KR royxat", false);
        Cookie admin = loginAs("ADMIN", null);
        String kr1 = postedReceipt(admin, doc(p, sup, false, line(a, "L1", p.main(), 10, 2, "1000")));
        send(post("/api/receipts/" + kr1 + "/post"), admin, "{}").andExpect(status().isOk());
        String draft = doc(p, sup, false, line(a, "L2", p.main(), 1, 0, "500")).replace("F-77", "YX-ROYXAT-" + sup);
        long kr2 = id(send(post("/api/receipts"), admin, draft).andExpect(status().isCreated()).andReturn());
        String b = "" + p.branchId(), s = "" + sup;

        String one = "$.items[?(@.id == " + kr1 + ")]";
        mvc.perform(get("/api/receipts").param("branchId", b).param("supplierId", s).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.statuses[0].count").value(2))
                .andExpect(jsonPath("$.statuses[?(@.status == 'POSTED')].count").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath("$.statuses[?(@.status == 'DRAFT')].count").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(one + ".bonusAmount").value(org.hamcrest.Matchers.contains("300.00")))
                .andExpect(jsonPath(one + ".bonusQty").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath(one + ".bonusConfirmed").value(org.hamcrest.Matchers.contains(false)))
                .andExpect(jsonPath(one + ".paymentType").value(org.hamcrest.Matchers.contains("TRANSFER")))
                .andExpect(jsonPath("$.suppliers[?(@.id == " + sup + ")].count").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath("$.kpi.drafts").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.kpi.expectedBonusDocs").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.kpi.bonusGoodsMonth").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)));
        // Yorliq: faqat qoralamalar; sonlar holat filtrisiz qoladi
        mvc.perform(get("/api/receipts").param("branchId", b).param("supplierId", s).param("status", "DRAFT").cookie(admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(kr2))
                .andExpect(jsonPath("$.statuses[0].count").value(2));
        // Qidiruv — yuk xati raqami; ombor va sana filtri; saralash summa bo'yicha
        mvc.perform(get("/api/receipts").param("branchId", b).param("q", "yx-royxat-" + sup).cookie(admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(kr2));
        mvc.perform(get("/api/receipts").param("branchId", b).param("supplierId", s).param("warehouseId", "" + p.warehouseId())
                        .param("from", today().toString()).param("to", today().toString()).param("sort", "AMOUNT").param("desc", "true").cookie(admin))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(Long.parseLong(kr1)));
        mvc.perform(get("/api/receipts").param("branchId", b).param("supplierId", s).param("from", today().plusDays(1).toString()).cookie(admin))
                .andExpect(jsonPath("$.total").value(0));
        // Ombor mudiri narxni ko'rmaydi — bonus summasi va kutilayotgan bonus ham yashirin
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        mvc.perform(get("/api/receipts").param("supplierId", s).cookie(keeper))
                .andExpect(status().isOk())
                .andExpect(jsonPath(one + ".bonusAmount").value(org.hamcrest.Matchers.contains((Object) null)))
                .andExpect(jsonPath("$.kpi.expectedBonus").doesNotExist());
        // Tasdiqlangan bonus — kutilayotganlardan chiqadi
        send(post("/api/receipts/" + kr1 + "/bonus"), admin, "").andExpect(status().isOk());
        mvc.perform(get("/api/receipts").param("branchId", b).param("supplierId", s).cookie(admin))
                .andExpect(jsonPath(one + ".bonusConfirmed").value(org.hamcrest.Matchers.contains(true)));
    }

    @Test
    void discountBecomesBonusBalanceAndBonusReceiptHasNoDebt() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 15);
        long a = product("KR bonus", false);
        Cookie admin = loginAs("ADMIN", null);

        // 1) Oddiy kirim, chegirma 3% — qarz kamaymaydi
        String kr1 = postedReceipt(admin, doc(p, sup, false, line(a, "B1", p.main(), 10, 0, "1000")));
        send(post("/api/receipts/" + kr1 + "/post"), admin, "{}").andExpect(jsonPath("$.debtAmount").value("10000.00"));
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        send(post("/api/receipts/" + kr1 + "/bonus"), keeper, "").andExpect(status().isForbidden());
        // Bonus balans sahifasi: tasdiqlanmagan chegirma — «kutilayotgan»
        String row = "$.rows[?(@.supplierId == " + sup + ")]";
        mvc.perform(get("/api/supplier-bonuses").param("branchId", "" + p.branchId()).cookie(keeper)).andExpect(status().isForbidden());
        mvc.perform(get("/api/supplier-bonuses").param("branchId", "" + p.branchId()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath(row + ".balance").value(org.hamcrest.Matchers.contains("0.00")))
                .andExpect(jsonPath(row + ".pending").value(org.hamcrest.Matchers.contains("300.00")))
                .andExpect(jsonPath(row + ".pendingCount").value(org.hamcrest.Matchers.contains(1)));
        send(post("/api/receipts/" + kr1 + "/bonus"), admin, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bonusNumber").value(matchesPattern("^BNS-[A-Z]{3}-\\d{6}$")))
                .andExpect(jsonPath("$.bonusAmount").value("300.00"))
                .andExpect(jsonPath("$.bonusBalance").value("300.00"))
                .andExpect(jsonPath("$.supplierBalance").value("10000.00"));
        send(post("/api/receipts/" + kr1 + "/bonus"), admin, "").andExpect(status().isConflict());

        // 2) Bonus balans hisobidan kirim: qarz yo'q, tannarx 0, «-B»
        String bonusDoc = doc(p, sup, false, line(a, "B2", p.main(), 1, 1, "250"))
                .replace("\"discountKind\":\"PERCENT\",\"discountValue\":\"3\",", "\"fromBonus\":true,");
        send(post("/api/receipts"), admin, bonusDoc.replace("\"fromBonus\":true", "\"fromBonus\":true,\"prepaid\":true").replace("\"prepaid\":false,", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.bonusConflict"));
        String kr2 = postedReceipt(admin, bonusDoc);
        mvc.perform(get("/api/receipts/" + kr2).cookie(admin)).andExpect(jsonPath("$.dueDate").doesNotExist()).andExpect(jsonPath("$.fromBonus").value(true));
        send(post("/api/receipts/" + kr2 + "/post"), admin, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.debtAmount").value("0.00"))
                .andExpect(jsonPath("$.bonusBalance").value("50.00"))
                .andExpect(jsonPath("$.supplierBalance").value("10000.00"));
        assertThat(jdbc.sql("SELECT number || ':' || cost || ':' || bonus FROM batch WHERE product_id = :p AND number LIKE 'B2%'").param("p", a)
                        .query(String.class).list())
                .containsExactly("B2-B:0.00:true");
        assertThat(stock(p.main(), a)).isEqualTo(12);
        mvc.perform(get("/api/supplier-bonuses/" + sup).param("branchId", "" + p.branchId()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value("50.00"))
                .andExpect(jsonPath("$.moves", hasSize(2)))
                .andExpect(jsonPath("$.moves[0].docType").value("BNS"))
                .andExpect(jsonPath("$.moves[0].amount").value("300.00"))
                .andExpect(jsonPath("$.moves[1].amount").value("-250.00"))
                .andExpect(jsonPath("$.moves[1].balance").value("50.00"))
                .andExpect(jsonPath("$.pending", hasSize(0)));
        mvc.perform(get("/api/supplier-bonuses").param("branchId", "" + p.branchId()).param("q", "").cookie(admin))
                .andExpect(jsonPath(row + ".balance").value(org.hamcrest.Matchers.contains("50.00")))
                .andExpect(jsonPath(row + ".pending").value(org.hamcrest.Matchers.contains("0.00")))
                .andExpect(jsonPath(row + ".idleDays").value(org.hamcrest.Matchers.contains(0)));

        // 3) Balans yetmaydi — o'tkazilmaydi
        String kr3 = postedReceipt(admin, fresh(bonusDoc.replace("\"B2\"", "\"B3\"").replace("\"250\"", "\"100\"")));
        send(post("/api/receipts/" + kr3 + "/post"), admin, "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.bonusInsufficient"));

        // 4) Bonusi ishlatilgan kirimni bekor qilib bo'lmaydi; bonus kirimini bekor qilsa — balans qaytadi
        send(post("/api/receipts/" + kr1 + "/cancel"), admin, "{\"reason\":\"xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.bonusUsed"));
        send(post("/api/receipts/" + kr2 + "/cancel"), admin, "{\"reason\":\"xato\"}").andExpect(status().isOk());
        send(post("/api/receipts/" + kr1 + "/cancel"), admin, "{\"reason\":\"xato\"}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0)::text FROM supplier_bonus_ledger WHERE supplier_id = :s").param("s", sup)
                        .query(String.class).single())
                .isEqualTo("0.00");
        assertThat(debt(p.branchId(), sup)).isEqualTo("0.00");
    }

    @Test
    void dueAndBonusRemindersReachOwnerOnce() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 3);
        long a = product("KR eslatma", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie owner = loginAs("PURCHASER", p.branchId());
        long ownerId = jdbc.sql("SELECT max(id) FROM employee WHERE role_id = (SELECT id FROM role WHERE code = 'PURCHASER')").query(Long.class).single();
        String body = doc(p, sup, false, line(a, "E-1", p.main(), 2, 0, "5000"))
                .replace("\"prepaid\":false", "\"prepaid\":false,\"ownerId\":" + ownerId + ",\"discountDate\":\"" + today() + "\"");
        String kr = postedReceipt(admin, body);
        send(post("/api/receipts/" + kr + "/post"), admin, "{}").andExpect(status().isOk());

        // To'lov kuni = bugun + 3 → «3 kundan keyin»; bonus vaqti keldi
        int first = reminders.run(today());
        assertThat(first).isGreaterThanOrEqualTo(2);
        assertThat(reminders.run(today())).isZero();
        MvcResult list = mvc.perform(get("/api/notifications").cookie(owner)).andExpect(status().isOk()).andReturn();
        String json = list.getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(json, "$.unread")).isEqualTo(2);
        List<String> titles = JsonPath.read(json, "$.items[*].title");
        assertThat(titles).anySatisfy(t -> assertThat(t).startsWith("Toʻlov kuni 3 kundan keyin: KR-"));
        assertThat(titles).anySatisfy(t -> assertThat(t).startsWith("Bonusni tasdiqlash vaqti keldi: KR-"));
        // 1–2 kun qolganda — jim; to'lov kuni — yana
        assertThat(reminders.run(today().plusDays(1))).isZero();
        assertThat(reminders.run(today().plusDays(3))).isGreaterThanOrEqualTo(1);
        send(post("/api/notifications/read-all"), owner, "").andExpect(status().isOk());
        mvc.perform(get("/api/notifications").cookie(owner)).andExpect(jsonPath("$.unread").value(0));
        // Boshqa xodim birovning bildirishnomasini o'qiy olmaydi
        long notif = ((Number) JsonPath.read(json, "$.items[0].id")).longValue();
        send(post("/api/notifications/" + notif + "/read"), admin, "").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT employee_id FROM notification WHERE id = :id").param("id", notif).query(Long.class).single()).isEqualTo(ownerId);
    }

    /** S1 8-qism (23.11.2026): YB saldosida qarz qolsa ham, to'langan (FIFO) eski kirim «kechikdi» deb eslatilmaydi. */
    @Test
    void paidReceiptIsNotRemindedWhileOtherDebtRemains() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 3);
        long a = product("KR FIFO eslatma", false);
        Cookie admin = loginAs("ADMIN", null);
        String kr1 = postedReceipt(admin, doc(p, sup, false, line(a, "F-1", p.main(), 2, 0, "5000")));
        send(post("/api/receipts/" + kr1 + "/post"), admin, "{}").andExpect(status().isOk());
        String kr2 = postedReceipt(admin, doc(p, sup, false, line(a, "F-2", p.main(), 3, 0, "5000")));
        send(post("/api/receipts/" + kr2 + "/post"), admin, "{}").andExpect(status().isOk());
        // Taqsimlanmagan to'lov = birinchi kirim qarzi — FIFO bo'yicha uni to'liq yopadi, ikkinchisi ochiq qoladi
        java.math.BigDecimal first = jdbc.sql("SELECT debt_amount FROM receipt WHERE id = :id").param("id", Long.parseLong(kr1))
                .query(java.math.BigDecimal.class).single();
        java.math.BigDecimal second = jdbc.sql("SELECT debt_amount FROM receipt WHERE id = :id").param("id", Long.parseLong(kr2))
                .query(java.math.BigDecimal.class).single();
        tx.executeWithoutResult(st -> parties.record(new uz.yuzplus.finance.PartyLedger.DocRef("YT", 900_001, "YT-TST-900001"), p.branchId(),
                sup, uz.yuzplus.finance.PartyLedger.Side.SUPPLIER, new uz.yuzplus.shared.money.Money(first.negate()), null, "sinov"));
        assertThat(new java.math.BigDecimal(debt(p.branchId(), sup))).isEqualByComparingTo(second);

        reminders.run(today().plusDays(5));
        java.util.function.Function<String, Integer> count = kr -> jdbc.sql(
                "SELECT count(*)::int FROM notification WHERE dedup_key LIKE :k").param("k", "receipt.due:" + kr + ":%").query(Integer.class).single();
        assertThat(count.apply(kr1)).isZero();
        assertThat(count.apply(kr2)).isGreaterThanOrEqualTo(1);
        String body = jdbc.sql("SELECT body FROM notification WHERE dedup_key LIKE :k LIMIT 1").param("k", "receipt.due:" + kr2 + ":%")
                .query(String.class).single();
        assertThat(body).contains(new uz.yuzplus.shared.money.Money(second).format());
    }

    @Test
    void idleBonusBalanceRemindsEveryThirtyDays() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 15);
        long a = product("KR bonus eslatma", false);
        Cookie admin = loginAs("ADMIN", null);
        loginAs("PURCHASER", p.branchId());
        long ownerId = jdbc.sql("SELECT max(id) FROM employee WHERE role_id = (SELECT id FROM role WHERE code = 'PURCHASER')").query(Long.class).single();
        String body = doc(p, sup, false, line(a, "BI-1", p.main(), 10, 0, "1000"))
                .replace("\"prepaid\":false", "\"prepaid\":false,\"ownerId\":" + ownerId);
        String kr = postedReceipt(admin, body);
        send(post("/api/receipts/" + kr + "/post"), admin, "{}").andExpect(status().isOk());
        send(post("/api/receipts/" + kr + "/bonus"), admin, "").andExpect(status().isOk());

        String like = "bonus.idle:" + p.branchId() + ":" + sup + ":%";
        java.util.function.Supplier<Integer> count = () -> jdbc.sql("SELECT count(*)::int FROM notification WHERE dedup_key LIKE :k")
                .param("k", like).query(Integer.class).single();
        java.util.function.Supplier<Integer> ownerCount = () -> jdbc.sql(
                "SELECT count(*)::int FROM notification WHERE dedup_key LIKE :k AND employee_id = :e")
                .param("k", like).param("e", ownerId).query(Integer.class).single();
        reminders.run(today().plusDays(29));
        assertThat(count.get()).isZero();
        reminders.run(today().plusDays(30));
        assertThat(ownerCount.get()).isEqualTo(1);
        int afterFirst = count.get();
        assertThat(afterFirst).isGreaterThanOrEqualTo(2); // Kim nomiga + Direktor/Admin
        String title = jdbc.sql("SELECT title FROM notification WHERE dedup_key LIKE :k AND employee_id = :e")
                .param("k", like).param("e", ownerId).query(String.class).single();
        assertThat(title).startsWith("Bonus balansi 30 kundan beri ishlatilmagan:");
        // Shu davrda qayta yozilmaydi; keyingi 30 kunda — yana
        reminders.run(today().plusDays(31));
        reminders.run(today().plusDays(45));
        assertThat(count.get()).isEqualTo(afterFirst);
        reminders.run(today().plusDays(60));
        assertThat(ownerCount.get()).isEqualTo(2);
    }

    /** O7 (egasi qarori 13.11.2026): standart to'lov kuni = hisob-faktura sanasi + YB sharti; yo'q bo'lsa — kirim sanasi. */
    @Test
    void dueDateCountsFromInvoiceDate() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long a = product("KR Sitramon O7", false);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        String l = line(a, "O7-1", p.main(), 2, 0, "1000");
        LocalDate inv = today().minusDays(10);

        String withInv = doc(p, sup, false, l).replace("\"paymentType\"", "\"invoiceDate\":\"" + inv + "\",\"paymentType\"");
        send(post("/api/receipts"), purchaser, withInv)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.invoiceDate").value(inv.toString()))
                .andExpect(jsonPath("$.dueDate").value(inv.plusDays(30).toString()))
                .andExpect(jsonPath("$.dueManual").value(false));

        // Hisob-faktura sanasi yo'q — eski usul (kirim sanasi + shart)
        send(post("/api/receipts"), purchaser, doc(p, sup, false, l))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dueDate").value(today().plusDays(30).toString()));

        // Qo'lda: kirim sanasidan oldin, lekin hisob-faktura sanasidan keyin — mumkin
        String manual = fresh(withInv).replace("\"paymentType\"", "\"dueDate\":\"" + inv.plusDays(2) + "\",\"paymentType\"");
        send(post("/api/receipts"), purchaser, manual)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.dueDate").value(inv.plusDays(2).toString()))
                .andExpect(jsonPath("$.dueManual").value(true));

        // Hisob-faktura sanasidan oldin — xato
        String early = fresh(withInv).replace("\"paymentType\"", "\"dueDate\":\"" + inv.minusDays(1) + "\",\"paymentType\"");
        send(post("/api/receipts"), purchaser, early)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.dueBeforeDate"));

        // Hisob-faktura sanasi kirim sanasidan keyin — xato
        String later = doc(p, sup, false, l).replace("\"receiptDate\":\"" + today(), "\"receiptDate\":\"" + today().minusDays(3))
                .replace("\"paymentType\"", "\"invoiceDate\":\"" + today().minusDays(1) + "\",\"paymentType\"");
        send(post("/api/receipts"), purchaser, later)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.invoiceAfterReceipt"));
    }

    /** KR1 (egasi 01.12): takror faktura — qattiq taqiq (harf/boʻsh joy farqsiz, bekor qilingani hisobga olinmaydi, parallel ham); oʻxshash partiya — izoh majburiy. */
    @Test
    void duplicateInvoiceIsRejectedAndSimilarBatchNeedsReason() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long other = supplier(p.branchId(), 30);
        long a = product("KR1 Takror", false);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        String inv = "KR1-" + UniqueCodes.hex(6).toUpperCase();
        String base = "{\"warehouseId\":" + p.warehouseId() + ",\"supplierId\":%d,\"receiptDate\":\"" + today()
                + "\",\"facturaNumber\":\"%s\",\"paymentType\":\"TRANSFER\",\"prepaid\":false%s,\"lines\":[%s]}";
        long first = id(send(post("/api/receipts"), purchaser, base.formatted(sup, inv, "", line(a, "T-1", p.main(), 2, 0, "100")))
                .andExpect(status().isCreated()).andReturn());

        // Qattiq taqiq: kichik harf va boʻsh joy bilan ham; havola — mavjud kirim
        String spaced = " " + inv.toLowerCase().replace("-", " - ") + " ";
        send(post("/api/receipts"), purchaser, base.formatted(sup, spaced, "", line(a, "T-9", p.main(), 1, 0, "100")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.duplicateInvoice"))
                .andExpect(jsonPath("$.ref.type").value("receipt"))
                .andExpect(jsonPath("$.ref.id").value(first))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(inv)));
        // Boshqa taʼminotchi — mumkin
        send(post("/api/receipts"), purchaser, base.formatted(other, inv, "", line(a, "T-1", p.main(), 1, 0, "100")))
                .andExpect(status().isCreated());

        // Ogohlantirish: faktura boshqa, lekin shu mahsulot+partiya yaqinda — izohsiz 409, izoh bilan — saqlanadi + audit
        String inv2 = inv + "B";
        send(post("/api/receipts"), purchaser, base.formatted(sup, inv2, "", line(a, " t-1 ", p.main(), 1, 0, "100")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("receipt.possibleDuplicate"));
        long second = id(send(post("/api/receipts"), purchaser,
                        base.formatted(sup, inv2, ",\"duplicateReason\":\"Qoʻshimcha yetkazildi\"", line(a, " t-1 ", p.main(), 1, 0, "100")))
                .andExpect(status().isCreated()).andReturn());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'receipt.duplicateAck' AND entity_id = :id")
                .param("id", String.valueOf(second)).query(Long.class).single()).isEqualTo(1);

        // Bekor qilingan kirim raqami qayta ishlatilishi mumkin
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        send(post("/api/receipts/" + first + "/cancel"), manager, "{\"reason\":\"Xato kiritilgan\"}").andExpect(status().isOk());
        send(post("/api/receipts"), purchaser, base.formatted(sup, inv, ",\"duplicateReason\":\"Qayta\"", line(a, "T-5", p.main(), 1, 0, "100")))
                .andExpect(status().isCreated());

        // Parallel: bir xil yangi faktura bilan 4 ta soʻrov — faqat bittasi oʻtadi
        String inv3 = inv + "P";
        java.util.concurrent.ExecutorService pool = uz.yuzplus.TestTenants.pool(4);
        try {
            List<java.util.concurrent.Future<Integer>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String body = base.formatted(sup, inv3, "", line(a, "PAR-" + i, p.main(), 1, 0, "100"));
                fs.add(pool.submit(() -> send(post("/api/receipts"), purchaser, body).andReturn().getResponse().getStatus()));
            }
            List<Integer> codes = new java.util.ArrayList<>();
            for (var f : fs) {
                codes.add(f.get());
            }
            assertThat(codes).containsOnly(201, 409);
            assertThat(codes.stream().filter(c -> c == 201).count()).isEqualTo(1);
        } finally {
            pool.shutdown();
        }
        // Mavjud takrorlar roʻyxati (faqat koʻrish) — hozir takror yoʻq (biri bekor qilingan)
        mvc.perform(get("/api/receipts/duplicate-invoices").cookie(manager)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.invoice == '" + inv + "')]").isEmpty());
    }

    /** Bir kirimda bir partiya faqat yozilishi bilan farq qilib ikki qatorda (kirill, boʻsh joy, tire, bonus «-B») — rad; raqam tozalanib saqlanadi. */
    @Test
    void sameBatchInDifferentSpellingIsRejectedWithinReceipt() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long a = product("KR kalit", false);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        for (String[] x : new String[][] {{"AB-12", "\\u0430\\u0432\\u201312"}, {"AB-12", "AB - 12"}, {"AB-12", "ab-12\\u200B"}, {"\\u00DF1", "\\u00DF 1"}}) {
            send(post("/api/receipts"), purchaser, doc(p, sup, false, line(a, x[0], p.main(), 1, 0, "100"), line(a, x[1], p.main(), 1, 0, "100")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("receipt.duplicateBatch"));
        }
        // «X» ning bonusi «X-B» partiyasini yaratadi — yonidagi «x-b» qatori bilan bitta nom
        send(post("/api/receipts"), purchaser, doc(p, sup, false, line(a, "S-1", p.main(), 1, 2, "100"), line(a, "s-1-\\u0432", p.main(), 1, 0, "100")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.duplicateBatch"));
        // Koʻrinmas belgilardan iborat yoki boshqaruv / yoʻnalish belgili raqam — tushunarli xato
        for (String bad : List.of("\\u200B", "\\u200B\\u00A0", "AB\\u202E12", "AB\\u001D12", "AB\\u000012")) {
            send(post("/api/receipts"), purchaser, doc(p, sup, false, line(a, bad, p.main(), 1, 0, "100")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("receipt.batchInvalid"));
        }
        long id = id(send(post("/api/receipts"), purchaser, doc(p, sup, false,
                        line(a, " \\u0430\\u0432\\u2013 7\\u200B ", p.main(), 1, 0, "100"), line(a, "\\u2116  5*", p.main(), 1, 0, "100")))
                .andExpect(status().isCreated()).andReturn());
        assertThat(jdbc.sql("SELECT batch_number FROM receipt_line WHERE receipt_id = :r ORDER BY line_no").param("r", id).query(String.class).list())
                .containsExactly("\u0430\u0432- 7", "\u2116 5*");
        // Avvalgi qoida bilan saqlangan qoralama (kalitdosh ikki qator) — qabulda ham oʻtmaydi, qoldiq tegilmaydi
        jdbc.sql("UPDATE receipt_line SET batch_number = 'AB-7' WHERE receipt_id = :r AND line_no = 2").param("r", id).update();
        MvcResult d = mvc.perform(get("/api/receipts/" + id).cookie(purchaser)).andReturn();
        send(post("/api/receipts/" + id + "/accept"), loginAs("WAREHOUSE_MANAGER", p.branchId()), accept(lineIds(d)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("receipt.duplicateBatch"));
        assertThat(jdbc.sql("SELECT count(*) FROM batch WHERE product_id = :p").param("p", a).query(Long.class).single()).isZero();
        assertThat(stock(p.receiving(), a)).isZero();
    }

    /**
     * Omborda bor partiya boshqa yozuvda qayta kirim qilinsa: oʻxshash kirim ogohlantirishi (izoh majburiy), izoh bilan — oʻz tannarxi
     * bilan alohida partiya yozuvi (eskisi oʻzgarmaydi), kaliti bir xil; qoldiq = jurnal, partiya boʻyicha ham.
     */
    @Test
    void existingBatchInDifferentSpellingOpensOwnBatchAndJournalMatches() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long a = product("KR qayta partiya", false);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        for (String[] x : new String[][] {{"AB-9", "5", "100"}, {"\\u0430\\u0432\\u2014 9", "3", "120"}}) {
            String body = doc(p, sup, false, line(a, x[0], p.main(), Integer.parseInt(x[1]), 1, x[2]));
            if (!x[0].equals("AB-9")) {
                send(post("/api/receipts"), purchaser, body.replace(",\"duplicateReason\":\"IT sinov\"", ""))
                        .andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("receipt.possibleDuplicate"));
            }
            MvcResult r = send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andReturn();
            String accept = "{\"lines\":[{\"lineId\":" + lineIds(r).getFirst() + ",\"receivedQty\":" + x[1] + ",\"damagedQty\":0}]}";
            send(post("/api/receipts/" + id(r) + "/accept"), keeper, accept).andExpect(status().isOk());
            send(post("/api/receipts/" + id(r) + "/post"), manager, "{}").andExpect(status().isOk());
        }
        assertThat(jdbc.sql("SELECT number || '|' || number_key || '|' || cost FROM batch WHERE product_id = :p ORDER BY id").param("p", a)
                .query(String.class).list()).containsExactly("AB-9|AB-9|100.00", "AB-9-B|AB-9-B|0.00",
                "\u0430\u0432- 9|AB-9|120.00", "\u0430\u0432- 9-B|AB-9-B|0.00");
        assertThat(stock(p.main(), a)).isEqualTo(10);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM (SELECT zone_id, batch_id, sum(qty) AS q FROM stock_move WHERE product_id = :p GROUP BY zone_id, batch_id) m
                FULL JOIN (SELECT zone_id, batch_id, qty FROM stock_balance WHERE product_id = :p) s USING (zone_id, batch_id)
                WHERE coalesce(m.q, 0) <> coalesce(s.qty, 0)""").param("p", a).query(Long.class).single()).isZero();
    }

    private static String accept(List<Integer> lines) {
        return "{\"lines\":[" + String.join(",", lines.stream().map(l -> "{\"lineId\":" + l + ",\"receivedQty\":1,\"damagedQty\":0}").toList()) + "]}";
    }

    /** Bir kalitli 4 ta parallel soʻrov: hammasi 201 (500 yoʻq), hammasi bitta hujjat id si. */
    private long parallelSame(String url, Cookie who, String body, String idPath) throws Exception {
        java.util.concurrent.ExecutorService pool = uz.yuzplus.TestTenants.pool(4);
        try {
            var go = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<MvcResult>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    return send(post(url), who, body).andReturn();
                }));
            }
            go.countDown();
            Set<Long> ids = new java.util.HashSet<>();
            for (var f : fs) {
                MvcResult r = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(201);
                ids.add(((Number) JsonPath.read(r.getResponse().getContentAsString(), idPath)).longValue());
            }
            assertThat(ids).hasSize(1);
            return ids.iterator().next();
        } finally {
            pool.shutdown();
        }
    }

    /** «Uzilgan soʻrov»: kirim qayta yuborilsa — oʻsha qoralama («oʻxshash kirim» ham, takror ham emas); mazmun boshqa / begona xodim — 409. */
    @Test
    void retriedReceiptWithSameKeyIsCreatedOnce() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long a = product("KR takror kalit", false);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        String key = java.util.UUID.randomUUID().toString();
        // Raqamsiz kirim — KR1 raqam taqiqi ushlamaydi; izoh bilan — oʻxshashlik ogohlantirishi ham
        String body = "{\"warehouseId\":" + p.warehouseId() + ",\"supplierId\":" + sup + ",\"receiptDate\":\"" + today()
                + "\",\"duplicateReason\":\"IT sinov\",\"paymentType\":\"TRANSFER\",\"prepaid\":false,\"discountKind\":\"PERCENT\","
                + "\"discountValue\":\"3\",\"clientRequestId\":\"" + key + "\",\"lines\":[" + line(a, " tk-1 ", p.main(), 5, 1, "100") + "]}";
        long kr = id(send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andReturn());
        send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) kr));
        send(post("/api/receipts"), purchaser, body.replace(",\"duplicateReason\":\"IT sinov\"", "")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) kr));
        for (String changed : List.of(body.replace("\"qty\":5", "\"qty\":6"), body.replace("\"price\":\"100\"", "\"price\":\"101\""),
                body.replace("\"prepaid\":false", "\"prepaid\":false,\"dueDate\":\"" + today().plusDays(3) + "\""),
                body.replace("\"discountKind\":\"PERCENT\",\"discountValue\":\"3\",", ""), body.replace("\"discountValue\":\"3\",", ""),
                body.replace("\"prepaid\":false", "\"prepaid\":false,\"discountDate\":\"" + today().plusDays(5) + "\""),
                body.replace("\"prepaid\":false", "\"prepaid\":false,\"note\":\"Izoh\""),
                body.replace("\"qty\":5", "\"producedOn\":\"2026-01-15\",\"qty\":5"),
                // Boshqa zona — tovar boshqa joyga tushardi: jimgina «oʻsha» qoralama emas
                body.replace("\"zoneId\":" + p.main(), "\"zoneId\":" + p.quarantine()))) {
            assertThat(changed).isNotEqualTo(body);
            send(post("/api/receipts"), purchaser, changed).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("request.changed"))
                    .andExpect(jsonPath("$.ref.id").value((int) kr));
        }
        // Zonasiz — validatsiya (standart zona yoʻq), yangi hujjat ham, 409 ham emas
        send(post("/api/receipts"), purchaser, body.replace("\"zoneId\":" + p.main(), "\"zoneId\":null")).andExpect(status().isBadRequest());
        send(post("/api/receipts"), loginAs("PURCHASER", p.branchId()), body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));
        parallelSame("/api/receipts", purchaser, body.replace(key, java.util.UUID.randomUUID().toString()), "$.id");
        assertThat(jdbc.sql("SELECT count(*) FROM receipt WHERE supplier_id = :s").param("s", sup).query(Long.class).single()).isEqualTo(2);
    }

    private static String keyed(String body, String key) {
        return body.substring(0, body.length() - 1) + ",\"clientRequestId\":\"" + key + "\"}";
    }

    private long moves(long product) {
        return jdbc.sql("SELECT count(*) FROM stock_move WHERE product_id = :p").param("p", product).query(Long.class).single();
    }

    private long total(long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = :p").param("p", product).query(Long.class).single();
    }

    /** Qoldiq = jurnal (zona va partiya boʻyicha), farqli yozuvlar soni. */
    private long journalMismatch(long product) {
        return jdbc.sql("""
                SELECT count(*) FROM (SELECT zone_id, batch_id, sum(qty) AS q FROM stock_move WHERE product_id = :p GROUP BY zone_id, batch_id) m
                FULL JOIN (SELECT zone_id, batch_id, qty FROM stock_balance WHERE product_id = :p) s USING (zone_id, batch_id)
                WHERE coalesce(m.q, 0) <> coalesce(s.qty, 0)""").param("p", product).query(Long.class).single();
    }

    /**
     * Qabul va oʻtkazishdan keyingi takror (javob yoʻqolgan): oʻsha kirim qaytadi — qoldiq, jurnal va qarz ikkinchi marta yozilmaydi;
     * qabulda zona oʻzgargan boʻlsa ham (zona faqat qoralamada solishtiriladi). Mazmun boshqa — 409 {@code request.changed}.
     */
    @Test
    void retriedReceiptAfterAcceptAndPostReturnsSameAndWritesNothing() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        long a = product("KR takror qabuldan keyin", false);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        String body = keyed(doc(p, sup, false, line(a, "TQ-1", p.main(), 5, 1, "100")), java.util.UUID.randomUUID().toString());
        MvcResult created = send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andReturn();
        long kr = id(created);
        // Qabulda zona oʻzgaradi (Asosiy → Seyf)
        send(post("/api/receipts/" + kr + "/accept"), keeper, "{\"lines\":[{\"lineId\":" + lineIds(created).getFirst()
                + ",\"receivedQty\":5,\"damagedQty\":0,\"zoneId\":" + p.safe() + "}]}").andExpect(status().isOk());
        long afterAccept = moves(a);
        assertThat(afterAccept).isPositive();
        send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) kr));
        assertThat(moves(a)).isEqualTo(afterAccept);
        assertThat(jdbc.sql("SELECT status FROM receipt WHERE id = :id").param("id", kr).query(String.class).single()).isEqualTo("ACCEPTED");

        send(post("/api/receipts/" + kr + "/post"), manager, "{}").andExpect(status().isOk());
        long afterPost = moves(a);
        String debt = debt(p.branchId(), sup);
        assertThat(total(a)).isEqualTo(6);
        // Oʻtkazilgandan keyin ham: oʻsha kirim (zona qabuldagisi bilan ham), yangi qoldiq / jurnal / qarz yoʻq
        send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) kr));
        send(post("/api/receipts"), purchaser, body.replace("\"zoneId\":" + p.main(), "\"zoneId\":" + p.safe()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) kr));
        for (String changed : List.of(body.replace("\"qty\":5", "\"qty\":6"), body.replace("\"price\":\"100\"", "\"price\":\"101\""),
                body.replace("\"bonusQty\":1", "\"bonusQty\":2"))) {
            assertThat(changed).isNotEqualTo(body);
            send(post("/api/receipts"), purchaser, changed).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("request.changed"))
                    .andExpect(jsonPath("$.ref.id").value((int) kr));
        }
        assertThat(moves(a)).isEqualTo(afterPost);
        assertThat(total(a)).isEqualTo(6);
        assertThat(debt(p.branchId(), sup)).isEqualTo(debt);
        assertThat(journalMismatch(a)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM receipt WHERE supplier_id = :s").param("s", sup).query(Long.class).single()).isEqualTo(1);
    }

    /**
     * Poyga: Ombor mudiri qabul qilayotganda (zonani oʻzgartirib) Xarid oʻsha kalit bilan qayta-qayta yuboradi. Holat va qatorlar bitta
     * koʻrinishda oʻqilmasa, qabul ikki oʻqish orasida tugaganda «qoralama» holati bilan yangi zona solishtirilib yolgʻon 409 chiqardi.
     * Endi har takror — 201 va oʻsha kirim; qoldiq bir marta, qoldiq = jurnal.
     */
    @Test
    void replayDuringParallelAcceptNeverReturnsFalseConflict() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 30);
        Cookie purchaser = loginAs("PURCHASER", p.branchId());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        ExecutorService pool = uz.yuzplus.TestTenants.pool(3);
        try {
            for (int round = 0; round < 8; round++) {
                long a = product("KR poyga A" + round, false);
                long b = product("KR poyga B" + round, false);
                String body = keyed(doc(p, sup, false, line(a, "PG-A" + round, p.main(), 4, 0, "10"), line(b, "PG-B" + round, p.main(), 4, 0, "20")),
                        java.util.UUID.randomUUID().toString());
                MvcResult created = send(post("/api/receipts"), purchaser, body).andExpect(status().isCreated()).andReturn();
                long kr = id(created);
                String accept = "{\"lines\":[" + String.join(",", lineIds(created).stream()
                        .map(l -> "{\"lineId\":" + l + ",\"receivedQty\":4,\"damagedQty\":0,\"zoneId\":" + p.safe() + "}").toList()) + "]}";
                var done = new java.util.concurrent.atomic.AtomicBoolean();
                var go = new java.util.concurrent.CountDownLatch(1);
                Future<MvcResult> accepted = pool.submit(() -> {
                    go.await();
                    try {
                        return send(post("/api/receipts/" + kr + "/accept"), keeper, accept).andReturn();
                    } finally {
                        done.set(true);
                    }
                });
                List<Future<List<MvcResult>>> replays = new java.util.ArrayList<>();
                for (int t = 0; t < 2; t++) {
                    replays.add(pool.submit(() -> {
                        go.await();
                        List<MvcResult> rs = new java.util.ArrayList<>();
                        boolean last;
                        do {
                            last = done.get();
                            rs.add(send(post("/api/receipts"), purchaser, body).andReturn());
                        } while (!last);
                        return rs;
                    }));
                }
                go.countDown();
                MvcResult acc = accepted.get(60, TimeUnit.SECONDS);
                assertThat(acc.getResponse().getStatus()).as(acc.getResponse().getContentAsString()).isEqualTo(200);
                for (Future<List<MvcResult>> f : replays) {
                    for (MvcResult r : f.get(60, TimeUnit.SECONDS)) {
                        assertThat(r.getResponse().getStatus()).as("round " + round + ": " + r.getResponse().getContentAsString()).isEqualTo(201);
                        assertThat(id(r)).isEqualTo(kr);
                    }
                }
                assertThat(total(a)).isEqualTo(4);
                assertThat(total(b)).isEqualTo(4);
                assertThat(journalMismatch(a)).isZero();
                assertThat(journalMismatch(b)).isZero();
            }
        } finally {
            pool.shutdown();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM receipt WHERE supplier_id = :s").param("s", sup).query(Long.class).single()).isEqualTo(8);
    }

    // ===== 100% oldindan toʻlangan kirim — avansdan (SPEC 5.1) =====

    /** Taqsimlanmagan toʻlov (avans) — jurnalda YT yozuvi. */
    private long advance(Place p, long sup, String amount) {
        long yt = UniqueCodes.nextLong(1_000_000L, 9_000_000_000L);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, doc_type, doc_id, doc_number, note)
                VALUES (:b, :s, 'SUPPLIER', -CAST(:a AS NUMERIC), 'YT', :i, :n, 'Avans')""")
                .param("b", p.branchId()).param("s", sup).param("a", amount).param("i", yt).param("n", "YT-TST-" + yt).update();
        return yt;
    }

    private String open(String type, Object doc) {
        return tx.execute(st -> parties.docOpen(type, Long.parseLong(String.valueOf(doc)))).toString();
    }

    private List<String> offsets(long sup) {
        return jdbc.sql("SELECT status || ':' || amount FROM advance_offset WHERE counterparty_id = :s ORDER BY id").param("s", sup)
                .query(String.class).list();
    }

    /** Jurnal yigʻindisi = ochiq hujjatlar yigʻindisi (qarz − avans). */
    private void assertLedgerMatchesOpenDocs(Place p, long sup) {
        var sum = tx.execute(st -> parties.openDocs(p.branchId(), sup, uz.yuzplus.finance.PartyLedger.Side.SUPPLIER)).stream()
                .map(d -> d.open()).reduce(uz.yuzplus.shared.money.Money.ZERO, uz.yuzplus.shared.money.Money::plus);
        assertThat(new java.math.BigDecimal(debt(p.branchId(), sup))).isEqualByComparingTo(sum.amount());
    }

    @Test
    void prepaidReceiptIsClosedFromAdvanceAndCancelRestoresIt() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 10);
        long a = product("KR avansdan", false);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie admin = loginAs("ADMIN", p.branchId());
        // Eski oddiy qarz: avans undan emas, faqat oldindan toʻlangan kirimdan yopiladi
        String old = postedReceipt(manager, doc(p, sup, false, line(a, "AV-0", p.main(), 1, 0, "700")));
        send(post("/api/receipts/" + old + "/post"), manager, "{}").andExpect(status().isOk());
        long yt = advance(p, sup, "50000.00");

        // 1) Avans yetadi
        String kr1 = postedReceipt(manager, doc(p, sup, true, line(a, "AV-1", p.main(), 1, 0, "30000.30")));
        send(post("/api/receipts/" + kr1 + "/post"), manager, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.debtAmount").value("30000.30"))
                .andExpect(jsonPath("$.openAmount").value("0.00"));
        assertThat(open("YT", yt)).isEqualTo("-19999.70");
        assertThat(open("KR", old)).isEqualTo("700.00");
        assertThat(offsets(sup)).containsExactly("POSTED:30000.30");
        // Takror oʻtkazish — rad, ikkinchi taqsimot yoʻq
        send(post("/api/receipts/" + kr1 + "/post"), manager, "{}").andExpect(status().isConflict());
        assertThat(offsets(sup)).hasSize(1);

        // 2) Avans yetmaydi — farqi qarz
        String kr2 = postedReceipt(manager, doc(p, sup, true, line(a, "AV-2", p.main(), 1, 0, "25000.00")));
        send(post("/api/receipts/" + kr2 + "/post"), manager, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openAmount").value("5000.30"));
        assertThat(open("YT", yt)).isEqualTo("0.00");
        assertThat(offsets(sup)).containsExactly("POSTED:30000.30", "POSTED:19999.70");

        // 3) Avans yoʻq — toʻliq qarz, AH yozilmaydi
        String kr3 = postedReceipt(manager, doc(p, sup, true, line(a, "AV-3", p.main(), 1, 0, "100.00")));
        send(post("/api/receipts/" + kr3 + "/post"), manager, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openAmount").value("100.00"));
        assertThat(offsets(sup)).hasSize(2);
        assertThat(debt(p.branchId(), sup)).isEqualTo("5800.30"); // 700 + 30 000,30 + 25 000 + 100 − 50 000
        assertLedgerMatchesOpenDocs(p, sup);

        // Akt sverka: har kirim bitta qator, AH juftliklari qoldiqni oʻzgartirmaydi, hammasi bugungi davrda
        mvc.perform(get("/api/debts/suppliers/" + sup + "/act").param("branchId", "" + p.branchId())
                        .param("from", today().toString()).param("to", today().toString()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.opening").value("0.00"))
                .andExpect(jsonPath("$.closing").value("5800.30"))
                .andExpect(jsonPath("$.lines[?(@.docType == 'KR')]", hasSize(4)))
                .andExpect(jsonPath("$.lines[?(@.docType == 'AH')]", hasSize(4)));

        // 4) Bekor qilish (eng uzun sabab bilan): faqat shu kirimning AH si bekor, avans oʻz toʻloviga qaytadi
        send(post("/api/receipts/" + kr1 + "/cancel"), admin, "{\"reason\":\"" + "x".repeat(300) + "\"}").andExpect(status().isOk());
        assertThat(open("YT", yt)).isEqualTo("-30000.30");
        assertThat(open("KR", kr1)).isEqualTo("0.00");
        assertThat(open("KR", kr2)).isEqualTo("5000.30");
        assertThat(offsets(sup)).containsExactly("CANCELLED:30000.30", "POSTED:19999.70");

        // 5) AH avval qoʻlda bekor qilingan boʻlsa ham kirim bekor boʻladi, avans ikki marta qaytmaydi
        long ah2 = jdbc.sql("SELECT id FROM advance_offset WHERE counterparty_id = :s AND status = 'POSTED'").param("s", sup).query(Long.class).single();
        send(post("/api/advance-offsets/" + ah2 + "/cancel"), admin, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        send(post("/api/receipts/" + kr2 + "/cancel"), admin, "{\"reason\":\"Xato\"}").andExpect(status().isOk());
        assertThat(open("YT", yt)).isEqualTo("-50000.00");
        assertThat(open("KR", kr2)).isEqualTo("0.00");
        assertThat(debt(p.branchId(), sup)).isEqualTo("-49200.00"); // 700 + 100 − 50 000
        assertLedgerMatchesOpenDocs(p, sup);
    }

    /** Parallel: ikki oldindan toʻlangan kirim (har biri ikki marta yuborilgan) bitta avansni faqat bir marta ishlatadi. */
    @Test
    void parallelPrepaidReceiptsDoNotSpendAdvanceTwice() throws Exception {
        Place p = place();
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        long a = product("KR avans parallel", false);
        ExecutorService pool = uz.yuzplus.TestTenants.pool(4);
        try {
            for (int round = 0; round < 3; round++) {
                long sup = supplier(p.branchId(), 10);
                long yt = advance(p, sup, "50000.00");
                List<String> docs = List.of(
                        postedReceipt(manager, doc(p, sup, true, line(a, "PA-" + round, p.main(), 1, 0, "30000.30"))),
                        postedReceipt(manager, doc(p, sup, true, line(a, "PB-" + round, p.main(), 1, 0, "30000.30"))));
                var go = new java.util.concurrent.CountDownLatch(1);
                List<Future<Integer>> fs = new java.util.ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    String kr = docs.get(i % 2);
                    fs.add(pool.submit(() -> {
                        go.await();
                        return send(post("/api/receipts/" + kr + "/post"), manager, "{}").andReturn().getResponse().getStatus();
                    }));
                }
                go.countDown();
                List<Integer> codes = new java.util.ArrayList<>();
                for (Future<Integer> f : fs) {
                    codes.add(f.get(60, TimeUnit.SECONDS));
                }
                assertThat(codes).containsExactlyInAnyOrder(200, 200, 409, 409);
                assertThat(offsets(sup)).containsExactly("POSTED:30000.30", "POSTED:19999.70");
                assertThat(open("YT", yt)).isEqualTo("0.00");
                assertThat(List.of(open("KR", docs.get(0)), open("KR", docs.get(1)))).containsExactlyInAnyOrder("0.00", "10000.60");
                assertThat(debt(p.branchId(), sup)).isEqualTo("10000.60");
                assertLedgerMatchesOpenDocs(p, sup);
            }
        } finally {
            pool.shutdown();
        }
    }

    /**
     * Eski qarz + avans: saldo (qarz − avans) emas, ochiq avans koʻrsatiladi — oʻtkazishda aynan shu summa yopiladi (frontend «yetmaydi»
     * ogohlantirishi shu maydondan).
     */
    @Test
    void openAdvanceIsShownSeparatelyFromBalanceWhenOldDebtExists() throws Exception {
        Place p = place();
        long sup = supplier(p.branchId(), 10);
        long a = product("KR ochiq avans", false);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        String old = postedReceipt(manager, doc(p, sup, false, line(a, "OA-0", p.main(), 1, 0, "700")));
        send(post("/api/receipts/" + old + "/post"), manager, "{}").andExpect(status().isOk());
        long yt = advance(p, sup, "500.00");
        String kr = postedReceipt(manager, doc(p, sup, true, line(a, "OA-1", p.main(), 1, 0, "1000.00")));
        mvc.perform(get("/api/receipts/" + kr).cookie(manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supplierBalance").value("200.00"))
                .andExpect(jsonPath("$.openAdvance").value("500.00"));
        send(post("/api/receipts/" + kr + "/post"), manager, "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openAmount").value("500.00"))
                .andExpect(jsonPath("$.openAdvance").value("0.00"));
        assertThat(open("YT", yt)).isEqualTo("0.00");
        assertThat(open("KR", old)).isEqualTo("700.00");
        assertThat(debt(p.branchId(), sup)).isEqualTo("1200.00");
        assertLedgerMatchesOpenDocs(p, sup);
    }

    private long kassa(Cookie who, long branch) throws Exception {
        MvcResult r = mvc.perform(get("/api/money-accounts").param("branchId", String.valueOf(branch)).cookie(who))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$[0].id")).longValue();
    }

    /** Haqiqiy YT (kassadan, taqsimlanmagan — avans): kassa avval mijoz toʻlovi (MT) bilan toʻldiriladi. */
    private long postedSupplierPayment(Place p, long sup, Cookie cashier, Cookie director, String amount) throws Exception {
        long k = kassa(cashier, p.branchId());
        long customer = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .param("n", "Dorixona " + UniqueCodes.hex(6))
                .query(Long.class).single();
        long mt = id(send(post("/api/payments/customer"), cashier, "{\"branchId\":" + p.branchId() + ",\"customerId\":" + customer
                + ",\"accountId\":" + k + ",\"amount\":\"" + amount + "\"}").andExpect(status().isCreated()).andReturn());
        send(post("/api/payments/customer/" + mt + "/post"), cashier, "{}").andExpect(status().isOk());
        long yt = id(send(post("/api/payments/supplier"), cashier, "{\"branchId\":" + p.branchId() + ",\"supplierId\":" + sup
                + ",\"accountId\":" + k + ",\"amount\":\"" + amount + "\"}").andExpect(status().isCreated()).andReturn());
        send(post("/api/payments/supplier/" + yt + "/post"), director, "{}").andExpect(jsonPath("$.advance").value(amount));
        return yt;
    }

    /**
     * Parallel: oldindan toʻlangan kirimni oʻtkazish ∥ oʻsha avans toʻlovini (YT) bekor qilish. Qaysi biri oldin boʻlmasin, jurnal izchil:
     * YT bekor boʻlsa — AH yoʻq, kirim toʻliq qarz; AH yozilgan boʻlsa — YT bekor qilinmaydi (avans ishlatilgan). Avans ikki marta
     * yopilmaydi, manfiy ochiq qoldiq (ortiqcha yopilgan kirim) yoʻq. Bekor qilish sababi eng uzun (300) — jurnal izohi ustunga sigʻadi.
     */
    @Test
    void prepaidReceiptPostRacingAdvancePaymentCancelStaysConsistent() throws Exception {
        Place p = place();
        long a = product("KR ∥ YT bekor", false);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie cashier = loginAs("CASHIER", p.branchId());
        Cookie director = loginAs("DIRECTOR", p.branchId());
        String reason = "{\"reason\":\"" + "ʻ".repeat(300) + "\"}";
        ExecutorService pool = uz.yuzplus.TestTenants.pool(2);
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        try {
            for (int round = 0; round < 4; round++) {
                long sup = supplier(p.branchId(), 10);
                long yt = postedSupplierPayment(p, sup, cashier, director, "50000.00");
                String kr = postedReceipt(manager, doc(p, sup, true, line(a, "RY-" + round, p.main(), 1, 0, "30000.30")));
                var go = new java.util.concurrent.CountDownLatch(1);
                Future<Integer> postF = pool.submit(() -> {
                    go.await();
                    return send(post("/api/receipts/" + kr + "/post"), manager, "{}").andReturn().getResponse().getStatus();
                });
                Future<Integer> cancelF = pool.submit(() -> {
                    go.await();
                    return send(post("/api/payments/supplier/" + yt + "/cancel"), manager, reason).andReturn().getResponse().getStatus();
                });
                go.countDown();
                int posted = postF.get(60, TimeUnit.SECONDS);
                int cancelled = cancelF.get(60, TimeUnit.SECONDS);
                assertThat(posted).as("round " + round).isEqualTo(200);
                assertThat(cancelled).as("round " + round).isIn(200, 409);
                seen.add(cancelled);
                if (cancelled == 200) {
                    // YT oldin bekor boʻldi — avans yoʻq, kirim toʻliq qarz
                    assertThat(offsets(sup)).as("round " + round).isEmpty();
                    assertThat(open("KR", kr)).isEqualTo("30000.30");
                    assertThat(debt(p.branchId(), sup)).isEqualTo("30000.30");
                    assertThat(jdbc.sql("SELECT count(*) FROM party_ledger WHERE doc_type = 'YT' AND doc_id = :i AND note LIKE 'Bekor: %'")
                            .param("i", yt).query(Long.class).single()).isPositive();
                } else {
                    // Kirim oldin oʻtdi — avansdan yopildi, YT bekor qilinmadi
                    assertThat(offsets(sup)).as("round " + round).containsExactly("POSTED:30000.30");
                    assertThat(open("KR", kr)).isEqualTo("0.00");
                    assertThat(open("YT", yt)).isEqualTo("-19999.70");
                    assertThat(debt(p.branchId(), sup)).isEqualTo("-19999.70");
                }
                assertThat(jdbc.sql("SELECT count(*) FROM advance_offset WHERE counterparty_id = :s AND status = 'POSTED'").param("s", sup)
                        .query(Long.class).single()).isLessThanOrEqualTo(1L);
                assertLedgerMatchesOpenDocs(p, sup);
                // Hech bir hujjat ortiqcha yopilmagan: kirim ochiq qoldigʻi manfiy emas, avans musbat emas
                assertThat(new java.math.BigDecimal(open("KR", kr))).isGreaterThanOrEqualTo(java.math.BigDecimal.ZERO);
                assertThat(new java.math.BigDecimal(open("YT", yt))).isLessThanOrEqualTo(java.math.BigDecimal.ZERO);
            }
        } finally {
            pool.shutdown();
        }
        assertThat(seen).isNotEmpty();
    }

    /** Kirim bekor qilinishi ∥ uning avto AH sini qoʻlda bekor qilish: avans faqat bir marta qaytadi. */
    @Test
    void parallelReceiptCancelAndAutoOffsetCancelReturnAdvanceOnce() throws Exception {
        Place p = place();
        long a = product("KR bekor ∥ AH bekor", false);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        Cookie admin = loginAs("ADMIN", p.branchId());
        ExecutorService pool = uz.yuzplus.TestTenants.pool(3);
        try {
            for (int round = 0; round < 3; round++) {
                long sup = supplier(p.branchId(), 10);
                long yt = advance(p, sup, "50000.00");
                String kr = postedReceipt(manager, doc(p, sup, true, line(a, "RC-" + round, p.main(), 1, 0, "30000.30")));
                send(post("/api/receipts/" + kr + "/post"), manager, "{}").andExpect(status().isOk());
                long ah = jdbc.sql("SELECT id FROM advance_offset WHERE counterparty_id = :s").param("s", sup).query(Long.class).single();
                var go = new java.util.concurrent.CountDownLatch(1);
                List<Future<Integer>> fs = List.of(
                        pool.submit(() -> {
                            go.await();
                            return send(post("/api/receipts/" + kr + "/cancel"), admin, "{\"reason\":\"Xato\"}").andReturn().getResponse().getStatus();
                        }),
                        pool.submit(() -> {
                            go.await();
                            return send(post("/api/receipts/" + kr + "/cancel"), admin, "{\"reason\":\"Xato\"}").andReturn().getResponse().getStatus();
                        }),
                        pool.submit(() -> {
                            go.await();
                            return send(post("/api/advance-offsets/" + ah + "/cancel"), admin, "{\"reason\":\"" + "x".repeat(300) + "\"}")
                                    .andReturn().getResponse().getStatus();
                        }));
                go.countDown();
                List<Integer> codes = new java.util.ArrayList<>();
                for (Future<Integer> f : fs) {
                    codes.add(f.get(60, TimeUnit.SECONDS));
                }
                // Kirim bir marta bekor boʻladi; AH — yo qoʻlda (200), yo kirim bilan (qoʻlda — 409)
                assertThat(codes.subList(0, 2)).as("round " + round).containsExactlyInAnyOrder(200, 409);
                assertThat(codes.get(2)).as("round " + round).isIn(200, 409);
                assertThat(offsets(sup)).as("round " + round).containsExactly("CANCELLED:30000.30");
                assertThat(open("YT", yt)).isEqualTo("-50000.00");
                assertThat(open("KR", kr)).isEqualTo("0.00");
                assertThat(debt(p.branchId(), sup)).isEqualTo("-50000.00");
                assertLedgerMatchesOpenDocs(p, sup);
            }
        } finally {
            pool.shutdown();
        }
    }
}
