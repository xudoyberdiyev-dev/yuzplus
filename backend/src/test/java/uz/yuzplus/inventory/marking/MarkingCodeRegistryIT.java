package uz.yuzplus.inventory.marking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.identity.company.CompanyProvisioner;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * MK1: kirimdagi markirovka kodlari reyestri — skaner va fayl (xatolar roʻyxati, fayl yiqilmaydi), takror, boshqa mahsulot,
 * quti kodi, ruxsat va kalit, filial filtri, parallel ikki marta qoʻshish (bitta yozuv), boshqa kompaniya koʻrmaydi, markirovkada
 * ogohlantirish rejimi (buyurtma toʻxtamaydi; reyestrdagi kod «Mijozga chiqdi», olib tashlansa — omborga qaytadi). Qoldiqqa tegmaydi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class MarkingCodeRegistryIT {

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
    TransactionTemplate tx;

    @Autowired
    CompanyProvisioner provisioner;

    @Autowired
    Tenants tenants;

    @BeforeEach
    void featureOn() {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
    }

    @AfterEach
    void featureOff() {
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
    }

    private record Place(long branchId, long warehouseId, long main, long picking) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'MK sinov ' || :c, 'MChJ', :t FROM company ORDER BY id LIMIT 1 ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(400_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "MK ombor " + code, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        long receiving = w.zones().stream().filter(z -> z.type() == ZoneType.RECEIVING).findFirst().orElseThrow().id();
        return new Place(b, w.id(), main, receiving);
    }

    private long supplier() {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(200_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "YB " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
    }

    /** GTIN nazorat raqami (GS1). */
    private static int check(String body) {
        int sum = 0;
        for (int i = 0; i < body.length(); i++) {
            int d = body.charAt(body.length() - 1 - i) - '0';
            sum += i % 2 == 0 ? d * 3 : d;
        }
        return (10 - sum % 10) % 10;
    }

    /** Toʻgʻri EAN-13 («2» — ichki prefiks, boshqa testlar bilan toʻqnashmaydi). */
    private static String ean() {
        String body = "2" + String.format("%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        return body + check(body);
    }

    private record Product(long id, String gtin) {}

    private Product product(String name) {
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text, marked)
                SELECT :c, :n, id, lower(:n), true FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name)
                .query(Long.class)
                .single();
        String ean = ean();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :bc)").param("p", id).param("bc", ean).update();
        return new Product(id, "0" + ean);
    }

    private static String unit(String gtin, String serial) {
        return "(01)" + gtin + "(21)" + serial;
    }

    private static String serial() {
        return "S" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
    }

    private record Login(Cookie cookie, long employeeId) {}

    private Login loginAs(String role, Long branchId) throws Exception {
        String login = "mk" + UUID.randomUUID().toString().substring(0, 8);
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
                return new Login(new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))), id);
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    /** Kirim qoralamasi: bitta qator (partiya {@code batch}, {@code qty} dona). */
    private long receipt(Place p, Cookie purchaser, Cookie keeper, long product, String batch, int qty) throws Exception {
        long doc = draft(p, purchaser, product, batch, qty);
        String body = mvc.perform(get("/api/receipts/" + doc).cookie(keeper)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Number line = JsonPath.read(body, "$.lines[0].id");
        mvc.perform(post("/api/receipts/" + doc + "/accept").with(csrf()).cookie(keeper).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lines\":[{\"lineId\":" + line + ",\"receivedQty\":" + qty + ",\"damagedQty\":0}]}"))
                .andExpect(status().isOk());
        return doc;
    }

    /** Qabul qilingan kirim: bitta qator, {@code qty} pullik + {@code bonus} aksiya bonusi («-B» partiya). */
    private long bonusReceipt(Place p, Cookie purchaser, Cookie keeper, long product, String batch, int qty, int bonus) throws Exception {
        long doc = draft(p, purchaser, product, batch, qty, bonus);
        String body = mvc.perform(get("/api/receipts/" + doc).cookie(keeper)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Number line = JsonPath.read(body, "$.lines[0].id");
        mvc.perform(post("/api/receipts/" + doc + "/accept").with(csrf()).cookie(keeper).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lines\":[{\"lineId\":" + line + ",\"receivedQty\":" + qty + ",\"damagedQty\":0}]}"))
                .andExpect(status().isOk());
        return doc;
    }

    /** Kirim qatori partiyalari: [asosiy, bonus]. */
    private long[] lineBatches(long receipt) {
        return jdbc.sql("SELECT batch_id, bonus_batch_id FROM receipt_line WHERE receipt_id = :r")
                .param("r", receipt).query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single();
    }

    /** Kirim kodlari partiya boʻyicha (bekor qilinganlarisiz). */
    private long codesInBatch(long receipt, long batch) {
        return jdbc.sql("SELECT count(*) FROM marking_code WHERE receipt_id = :r AND batch_id = :b AND status <> 'VOID'")
                .param("r", receipt).param("b", batch).query(Long.class).single();
    }

    /** Kirim qoralamasi (kod qoʻshilmaydi). */
    private long draft(Place p, Cookie purchaser, long product, String batch, int qty) throws Exception {
        return draft(p, purchaser, product, batch, qty, 0);
    }

    private long draft(Place p, Cookie purchaser, long product, String batch, int qty, int bonus) throws Exception {
        String u = UUID.randomUUID().toString().substring(0, 6);
        String body = "{\"warehouseId\":" + p.warehouseId() + ",\"supplierId\":" + supplier() + ",\"receiptDate\":\"" + today()
                + "\",\"invoiceNumber\":\"F-MK-" + u + "\",\"facturaNumber\":\"HF-MK-" + u + "\",\"duplicateReason\":\"IT sinov\""
                + ",\"paymentType\":\"TRANSFER\",\"prepaid\":false,\"lines\":[{\"productId\":" + product + ",\"batchNumber\":\"" + batch
                + "\",\"expiryDate\":\"2028-06-30\",\"zoneId\":" + p.main() + ",\"qty\":" + qty + ",\"bonusQty\":" + bonus + ",\"price\":\"100\"}]}";
        MvcResult r = mvc.perform(post("/api/receipts").with(csrf()).cookie(purchaser).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private org.springframework.test.web.servlet.ResultActions add(long receipt, Cookie c, String code) throws Exception {
        return mvc.perform(post("/api/marking/receipts/" + receipt + "/codes").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code.replace("\u001D", "\\u001d") + "\"}"));
    }

    private long stockMoves(long product) {
        return jdbc.sql("SELECT count(*) FROM stock_move m JOIN batch b ON b.id = m.batch_id WHERE b.product_id = :p")
                .param("p", product).query(Long.class).single();
    }

    @Test
    void scannerAndFileWithErrorListDuplicatesAndPermissions() throws Exception {
        Place p = place();
        Product a = product("MK Amoksitsillin " + UUID.randomUUID().toString().substring(0, 4));
        Product other = product("MK Boshqa " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "AM-1", 3);

        String c1 = unit(a.gtin(), serial());
        add(doc, keeper.cookie(), c1)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.productId").value((int) a.id()));
        // Takror — kompaniya ichida
        add(doc, keeper.cookie(), c1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.duplicate"));
        // Boshqa mahsulot kodi
        add(doc, keeper.cookie(), unit(other.gtin(), serial()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.productMismatch"));
        // Quti (SSCC) — MK3 da
        add(doc, keeper.cookie(), "00047800116744728760")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("markingCodes.aggregate"));
        // Partiya kodda boʻlsa — kirim partiyasiga mos boʻlishi shart
        add(doc, keeper.cookie(), "(01)" + a.gtin() + "(10)BOSHQA(21)" + serial())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.batchMismatch"));
        // Format xatosi — mavjud parser kaliti
        add(doc, keeper.cookie(), "salom-dunyo")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("marking.format"));

        // Fayl: «kod» ustuni; 1 yangi, 1 takror, 1 boshqa mahsulot, 1 GTIN xato, keyin miqdordan oshgan — fayl yiqilmaydi
        String c2 = unit(a.gtin(), serial());
        String c3 = unit(a.gtin(), serial());
        String c4 = unit(a.gtin(), serial());
        String csv = "kod\n" + c2 + "\n" + c1 + "\n" + unit(other.gtin(), serial()) + "\n(01)12345678901234(21)X1\n" + c3 + "\n" + c4 + "\n";
        var file = new MockMultipartFile("file", "kodlar.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/marking/receipts/" + doc + "/codes/import").file(file).with(csrf()).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(6))
                .andExpect(jsonPath("$.added").value(2))
                .andExpect(jsonPath("$.rejected").value(4))
                .andExpect(jsonPath("$.rows[0].row").value(2))
                .andExpect(jsonPath("$.rows[0].ok").value(true))
                .andExpect(jsonPath("$.rows[1].errorCode").value("markingCodes.duplicate"))
                .andExpect(jsonPath("$.rows[1].error").isString())
                .andExpect(jsonPath("$.rows[2].errorCode").value("markingCodes.productMismatch"))
                .andExpect(jsonPath("$.rows[3].errorCode").value("marking.gtinInvalid"))
                .andExpect(jsonPath("$.rows[4].ok").value(true))
                .andExpect(jsonPath("$.rows[5].errorCode").value("markingCodes.full"));

        mvc.perform(get("/api/marking/receipts/" + doc + "/codes").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.products[0].qty").value(3))
                .andExpect(jsonPath("$.products[0].codes").value(3))
                .andExpect(jsonPath("$.codes[0].status").value("IN_STOCK"));
        // Reyestr qoldiq jurnali emas (faqat kirimni qabul qilish harakati)
        assertThat(stockMoves(a.id())).isEqualTo(1L);
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code_event e JOIN marking_code m ON m.id = e.code_id WHERE m.receipt_id = :r")
                .param("r", doc).query(Long.class).single()).isEqualTo(3L);

        // Ruxsat: operator kod qoʻsha olmaydi; kalit oʻchiq — API yopiq
        Login operator = loginAs("OPERATOR", p.branchId());
        add(doc, operator.cookie(), unit(a.gtin(), serial())).andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(get("/api/marking/receipts/" + doc + "/codes").cookie(keeper.cookie())).andExpect(status().isForbidden());
    }

    @Test
    void branchScopeOnReceiptAndCodeStock() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Filial " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login otherKeeper = loginAs("WAREHOUSE_MANAGER", q.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "FL-1", 5);
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());

        // Boshqa filial omborchisi — kirim topilmaydi, kod qoʻsha olmaydi
        mvc.perform(get("/api/marking/receipts/" + doc + "/codes").cookie(otherKeeper.cookie())).andExpect(status().isNotFound());
        add(doc, otherKeeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isNotFound());

        // Qoldiq ↔ kodlar: oʻz filiali — 2 kod, qoldiq 5 (Qabul zonasida) → kodsiz 3
        mvc.perform(get("/api/marking/code-stock").param("q", "MK Filial").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.productId == " + a.id() + ")].codesInStock").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath("$.items[?(@.productId == " + a.id() + ")].withoutCodes").value(org.hamcrest.Matchers.contains(3)));
        // Boshqa filial — koʻrinmaydi; begona filialni soʻrash — 403
        String body = mvc.perform(get("/api/marking/code-stock").param("q", "MK Filial").cookie(otherKeeper.cookie()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Object>>read(body, "$.items[?(@.productId == " + a.id() + ")]")).isEmpty();
        mvc.perform(get("/api/marking/code-stock").param("branchId", String.valueOf(p.branchId())).cookie(otherKeeper.cookie()))
                .andExpect(status().isForbidden());
    }

    @Test
    void parallelSameCodeIsStoredOnce() throws Exception {
        Place p = place();
        Product a = product("MK Parallel " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login k1 = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login k2 = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc1 = receipt(p, purchaser.cookie(), k1.cookie(), a.id(), "PR-1", 5);
        long doc2 = receipt(p, purchaser.cookie(), k2.cookie(), a.id(), "PR-2", 5);
        for (int round = 0; round < 5; round++) {
            String code = unit(a.gtin(), serial());
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = TestTenants.pool(2);
            try {
                List<Callable<Integer>> tasks = List.of(
                        () -> {
                            go.await();
                            return add(doc1, k1.cookie(), code).andReturn().getResponse().getStatus();
                        },
                        () -> {
                            go.await();
                            return add(doc2, k2.cookie(), code).andReturn().getResponse().getStatus();
                        });
                List<Future<Integer>> fs = new ArrayList<>();
                for (Callable<Integer> t : tasks) {
                    fs.add(pool.submit(t));
                }
                go.countDown();
                List<Integer> statuses = new ArrayList<>();
                for (Future<Integer> f : fs) {
                    statuses.add(f.get());
                }
                assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            } finally {
                pool.shutdownNow();
            }
            String serial = code.substring(code.indexOf("(21)") + 4);
            assertThat(jdbc.sql("SELECT count(*) FROM marking_code WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", serial)
                    .query(Long.class).single()).isEqualTo(1L);
        }
    }

    @Test
    void markingWarnsButNeverStopsAndShipsRegisteredCode() throws Exception {
        Place p = place();
        Product a = product("MK Markirovka " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login marker = loginAs("MARKER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "MR-1", 5);
        String registered = unit(a.gtin(), serial());
        add(doc, keeper.cookie(), registered).andExpect(status().isCreated());

        // «Markirovkada» buyurtma: 3 dona, yigʻilgan partiya
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        long customer = jdbc.sql("INSERT INTO counterparty (name, tin, is_customer) VALUES (:n, :t, true) RETURNING id")
                .param("n", "Dorixona " + UUID.randomUUID())
                .param("t", String.valueOf(310_000_000L + ThreadLocalRandom.current().nextLong(9_999_999L)))
                .query(Long.class).single();
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, created_by)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'DRAFT', :e) RETURNING id""")
                .param("n", "BY-MK-" + UUID.randomUUID().toString().substring(0, 8)).param("b", p.branchId()).param("w", p.warehouseId())
                .param("c", customer).param("e", marker.employeeId()).query(Long.class).single();
        long line = jdbc.sql("INSERT INTO sales_order_line (order_id, line_no, product_id, qty) VALUES (:o, 1, :p, 3) RETURNING id")
                .param("o", order).param("p", a.id()).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_order_pick (order_id, line_id, batch_id, from_zone_id, to_zone_id, qty, fefo, picked_by)
                VALUES (:o, :l, :b, :f, :t, 3, true, :e)""")
                .param("o", order).param("l", line).param("b", batch).param("f", p.main()).param("t", p.picking())
                .param("e", marker.employeeId()).update();
        jdbc.sql("UPDATE sales_order SET status = 'MARKING', marker_id = :e, mark_started_at = now() WHERE id = :o")
                .param("e", marker.employeeId()).param("o", order).update();
        String scan = "/api/marking/orders/" + order + "/scan";

        // Reyestrda yoʻq kod (mahsulot kod bilan kuzatiladi) — qabul qilinadi, faqat ogohlantirish
        mvc.perform(post(scan).with(csrf()).cookie(marker.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + unit(a.gtin(), serial()) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value("marking.notInRegistry"))
                .andExpect(jsonPath("$.accepted.id").isNumber());

        // Reyestrdagi kod — ogohlantirishsiz, holat «Mijozga chiqdi»
        MvcResult r = mvc.perform(post(scan).with(csrf()).cookie(marker.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + registered + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").doesNotExist())
                .andReturn();
        String serial = registered.substring(registered.indexOf("(21)") + 4);
        assertThat(jdbc.sql("SELECT status FROM marking_code WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", serial)
                .query(String.class).single()).isEqualTo("SHIPPED_CUSTOMER");
        assertThat(jdbc.sql("SELECT order_id FROM marking_code WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", serial)
                .query(Long.class).single()).isEqualTo(order);

        // Olib tashlansa — omborga qaytadi (jurnalda 3 yozuv: kirim, chiqdi, qaytdi)
        long markId = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.accepted.id")).longValue();
        mvc.perform(post("/api/marking/orders/" + order + "/codes/" + markId + "/remove").with(csrf()).cookie(marker.cookie())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Notoʻgʻri qadoq\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT status FROM marking_code WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", serial)
                .query(String.class).single()).isEqualTo("IN_STOCK");
        assertThat(jdbc.sql("""
                SELECT string_agg(e.to_status, ',' ORDER BY e.id) FROM marking_code_event e JOIN marking_code m ON m.id = e.code_id
                WHERE m.gtin = :g AND m.serial = :s""").param("g", a.gtin()).param("s", serial).query(String.class).single())
                .isEqualTo("IN_STOCK,SHIPPED_CUSTOMER,IN_STOCK");

        // Kalit oʻchiq — ogohlantirish ham yoʻq (eski koʻrinish oʻzgarmaydi)
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(post(scan).with(csrf()).cookie(marker.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + unit(a.gtin(), serial()) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").doesNotExist());
    }

    @Test
    void otherCompanyDoesNotSeeCodes() throws Exception {
        Place p = place();
        Product a = product("MK Kompaniya " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "KM-1", 2);
        String serial = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), serial)).andExpect(status().isCreated());

        CompanyProvisioner.Created b = provisioner.create("MK izolyatsiya", null, CompanyProvisioner.Industry.PHARMA,
                "MK Direktor " + UUID.randomUUID().toString().substring(0, 6), null);
        Tenant tb = new Tenant(b.companyId(), b.schema());
        try {
            assertThat(TenantContext.callAs(tb, () -> jdbc.sql("SELECT count(*) FROM marking_code").query(Long.class).single())).isZero();
            assertThat(TenantContext.callAs(tb, () -> jdbc.sql("SELECT count(*) FROM marking_code WHERE serial = :s").param("s", serial)
                    .query(Long.class).single())).isZero();
            // Noyoblik — kompaniya ichida (har sxemada oʻz indeksi)
            assertThat(TenantContext.callAs(tb, () -> jdbc.sql("SELECT count(*) FROM pg_indexes WHERE schemaname = current_schema() AND indexname = 'marking_code_uq'")
                    .query(Long.class).single())).isEqualTo(1L);
        } finally {
            TenantContext.runPlatform(() -> {
                jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", b.companyId()).update();
                jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", b.companyId()).update();
                jdbc.sql("DROP SCHEMA " + b.schema() + " CASCADE").update();
            });
            tenants.invalidate();
        }
        // 1-kompaniyada kod joyida
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code WHERE serial = :s").param("s", serial).query(Long.class).single()).isEqualTo(1L);
    }

    private org.springframework.test.web.servlet.ResultActions removeCode(long receipt, Cookie c, long codeId, String reason) throws Exception {
        return mvc.perform(post("/api/marking/receipts/" + receipt + "/codes/" + codeId + "/remove").with(csrf()).cookie(c)
                .contentType(MediaType.APPLICATION_JSON).content(reason == null ? "{}" : "{\"reason\":\"" + reason + "\"}"));
    }

    private String codeStatus(String gtin, String serial) {
        return jdbc.sql("SELECT status FROM marking_code WHERE gtin = :g AND serial = :s ORDER BY id DESC LIMIT 1").param("g", gtin)
                .param("s", serial).query(String.class).single();
    }

    @Test
    void draftRejectedRemoveWithReasonAndCancelVoidsCodes() throws Exception {
        Place p = place();
        Product a = product("MK Bekor " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login manager = loginAs("BRANCH_MANAGER", p.branchId());

        // Qoralama — kod qoʻshilmaydi (qatorlar hali oʻzgaradi)
        long d0 = draft(p, purchaser.cookie(), a.id(), "VD-0", 3);
        add(d0, keeper.cookie(), unit(a.gtin(), serial()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.receiptDraft"));

        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "VD-1", 3);
        String serial = serial();
        String code = unit(a.gtin(), serial);
        MvcResult r = add(doc, keeper.cookie(), code).andExpect(status().isCreated()).andReturn();
        long codeId = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();

        // Sababsiz — yoʻq; sabab bilan — «Bekor qilingan», tarixda qoladi, qayta kiritiladi
        removeCode(doc, keeper.cookie(), codeId, null).andExpect(status().isBadRequest());
        Login operator = loginAs("OPERATOR", p.branchId());
        removeCode(doc, operator.cookie(), codeId, "Xato").andExpect(status().isForbidden());
        removeCode(doc, keeper.cookie(), codeId, "Notoʻgʻri qadoq").andExpect(status().isNoContent());
        assertThat(codeStatus(a.gtin(), serial)).isEqualTo("VOID");
        assertThat(jdbc.sql("SELECT reason FROM marking_code_event WHERE code_id = :c AND to_status = 'VOID'").param("c", codeId)
                .query(String.class).single()).isEqualTo("Notoʻgʻri qadoq");
        removeCode(doc, keeper.cookie(), codeId, "Yana").andExpect(status().isNotFound());
        mvc.perform(get("/api/marking/receipts/" + doc + "/codes").cookie(keeper.cookie()))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.products[0].codes").value(0));
        add(doc, keeper.cookie(), code).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", serial)
                .query(Long.class).single()).isEqualTo(2L);

        // Markirovka majburiy boʻlmagan mahsulot — kod kiritilmaydi
        Product plain = product("MK Oddiy " + UUID.randomUUID().toString().substring(0, 4));
        jdbc.sql("UPDATE product SET marked = false WHERE id = :p").param("p", plain.id()).update();
        long docPlain = receipt(p, purchaser.cookie(), keeper.cookie(), plain.id(), "NM-1", 2);
        add(docPlain, keeper.cookie(), unit(plain.gtin(), serial()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.notMarked"));

        // Kirim bekor qilindi — barcha kodlari «Bekor qilingan»; kod boshqa kirimga qayta kiritiladi
        mvc.perform(post("/api/receipts/" + doc + "/cancel").with(csrf()).cookie(manager.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"IT: notoʻgʻri hujjat\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code WHERE receipt_id = :r AND status <> 'VOID'").param("r", doc)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code_event e JOIN marking_code m ON m.id = e.code_id WHERE m.receipt_id = :r "
                + "AND e.to_status = 'VOID' AND e.doc_type = 'RECEIPT' AND e.reason = 'IT: notoʻgʻri hujjat'").param("r", doc)
                .query(Long.class).single()).isEqualTo(2L);
        add(doc, keeper.cookie(), unit(a.gtin(), serial()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.receiptCancelled"));
        long doc2 = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "VD-2", 3);
        add(doc2, keeper.cookie(), code).andExpect(status().isCreated());
        // Bekor qilingan yozuv oʻzgarmaydi (baza himoyasi)
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE marking_code SET status = 'IN_STOCK' WHERE id = :c")
                .param("c", codeId).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    /** «Markirovkada» buyurtma: bitta qator ({@code qty} dona), yigʻilgan partiya Qabul zonasidan. */
    private long markingOrder(Place p, Product a, long batch, Login marker, int qty) {
        long customer = jdbc.sql("INSERT INTO counterparty (name, tin, is_customer) VALUES (:n, :t, true) RETURNING id")
                .param("n", "Dorixona " + UUID.randomUUID())
                .param("t", String.valueOf(310_000_000L + ThreadLocalRandom.current().nextLong(9_999_999L)))
                .query(Long.class).single();
        long order = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, created_by)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'DRAFT', :e) RETURNING id""")
                .param("n", "BY-MK-" + UUID.randomUUID().toString().substring(0, 8)).param("b", p.branchId()).param("w", p.warehouseId())
                .param("c", customer).param("e", marker.employeeId()).query(Long.class).single();
        long line = jdbc.sql("INSERT INTO sales_order_line (order_id, line_no, product_id, qty) VALUES (:o, 1, :p, :q) RETURNING id")
                .param("o", order).param("p", a.id()).param("q", qty).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO sales_order_pick (order_id, line_id, batch_id, from_zone_id, to_zone_id, qty, fefo, picked_by)
                VALUES (:o, :l, :b, :f, :t, :q, true, :e)""")
                .param("o", order).param("l", line).param("b", batch).param("f", p.main()).param("t", p.picking()).param("q", qty)
                .param("e", marker.employeeId()).update();
        jdbc.sql("UPDATE sales_order SET status = 'MARKING', marker_id = :e, mark_started_at = now() WHERE id = :o")
                .param("e", marker.employeeId()).param("o", order).update();
        return order;
    }

    private org.springframework.test.web.servlet.ResultActions scan(long order, Cookie c, String code) throws Exception {
        return mvc.perform(post("/api/marking/orders/" + order + "/scan").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"));
    }

    @Test
    void orderCancelReturnsCodeAndForeignOrShippedCodeOnlyWarns() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Qaytish " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login marker = loginAs("MARKER", p.branchId());
        Login manager = loginAs("BRANCH_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "OC-1", 5);
        long docQ = receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "OC-Q", 5);
        String s1 = serial();
        String s2 = serial();
        String sq = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        add(docQ, keeperQ.cookie(), unit(a.gtin(), sq)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();

        long o1 = markingOrder(p, a, batch, marker, 2);
        scan(o1, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isOk()).andExpect(jsonPath("$.warning").doesNotExist());
        assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");
        // Boshqa filial kodi — qabul qilinadi, holat oʻzgarmaydi, alohida ogohlantirish
        scan(o1, marker.cookie(), unit(a.gtin(), sq)).andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value("marking.registryMismatch"));
        assertThat(codeStatus(a.gtin(), sq)).isEqualTo("IN_STOCK");

        // Holati «Omborda»/«Zaxirada» emas (masalan, zaxira kodlarga chiqqan) — koʻchirilmaydi
        String s3 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s3)).andExpect(status().isCreated());
        jdbc.sql("UPDATE marking_code SET status = 'SHIPPED_RESERVE' WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", s3)
                .update();
        // Bir markirovkachida bitta faol buyurtma — har buyurtmaga alohida markirovkachi
        Login marker2 = loginAs("MARKER", p.branchId());
        long o2 = markingOrder(p, a, batch, marker2, 1);
        scan(o2, marker2.cookie(), unit(a.gtin(), s3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value("marking.registryMismatch"));
        assertThat(codeStatus(a.gtin(), s3)).isEqualTo("SHIPPED_RESERVE");

        // Buyurtma bekor qilindi — reyestrdagi kod omborga qaytadi
        mvc.perform(post("/api/orders/" + o1 + "/cancel").with(csrf()).cookie(manager.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"IT: mijoz voz kechdi\"}"))
                .andExpect(status().isOk());
        assertThat(codeStatus(a.gtin(), s1)).isEqualTo("IN_STOCK");
        assertThat(jdbc.sql("SELECT order_id FROM marking_code WHERE gtin = :g AND serial = :s AND status <> 'VOID'").param("g", a.gtin())
                .param("s", s1).query(Long.class).optional().orElse(null)).isNull();

        // Kalit oʻchiq — reyestrdagi kod ham koʻchirilmaydi
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        Login marker3 = loginAs("MARKER", p.branchId());
        long o3 = markingOrder(p, a, batch, marker3, 1);
        scan(o3, marker3.cookie(), unit(a.gtin(), s2)).andExpect(status().isOk()).andExpect(jsonPath("$.warning").doesNotExist());
        assertThat(codeStatus(a.gtin(), s2)).isEqualTo("IN_STOCK");
    }

    @Test
    void fileWith5000CodesIsFastAndCountsInFileDuplicates() throws Exception {
        Place p = place();
        Product a = product("MK Katta fayl " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "BIG-1", 4999);
        StringBuilder csv = new StringBuilder("kod\n");
        String first = null;
        for (int i = 0; i < 4999; i++) {
            String c = unit(a.gtin(), "B" + i + serial().substring(1, 9));
            first = first == null ? c : first;
            csv.append(c).append('\n');
        }
        csv.append(first).append('\n');
        var file = new MockMultipartFile("file", "katta.csv", "text/csv", csv.toString().getBytes(StandardCharsets.UTF_8));
        long t0 = System.nanoTime();
        mvc.perform(multipart("/api/marking/receipts/" + doc + "/codes/import").file(file).with(csrf()).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5000))
                .andExpect(jsonPath("$.added").value(4999))
                .andExpect(jsonPath("$.rejected").value(1))
                .andExpect(jsonPath("$.rows[4999].errorCode").value("markingCodes.duplicate"));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(ms).as("5000 kodli fayl importi (ms)").isLessThan(60_000);
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code WHERE receipt_id = :r").param("r", doc).query(Long.class).single())
                .isEqualTo(4999L);
        assertThat(jdbc.sql("SELECT count(*) FROM marking_code_event e JOIN marking_code m ON m.id = e.code_id WHERE m.receipt_id = :r")
                .param("r", doc).query(Long.class).single()).isEqualTo(4999L);
    }

    @Test
    void codeStockSearchEscapesLikeAndDuplicateHidesForeignReceipt() throws Exception {
        Place p = place();
        Place q = place();
        String tag = UUID.randomUUID().toString().substring(0, 4);
        Product a = product("MK 100% " + tag);
        Product b = product("MK 1000 " + tag);
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        long da = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "LK-1", 2);
        long db = receipt(p, purchaser.cookie(), keeper.cookie(), b.id(), "LK-2", 2);
        add(da, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        add(db, keeper.cookie(), unit(b.gtin(), serial())).andExpect(status().isCreated());
        // «%» harfma-harf: faqat «100%» li mahsulot
        String body = mvc.perform(get("/api/marking/code-stock").param("q", "100% " + tag).cookie(keeper.cookie()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Integer>>read(body, "$.items[*].productId")).containsExactly((int) a.id());
        // Oʻz filiali soʻralsa — filtr qoʻllanadi
        mvc.perform(get("/api/marking/code-stock").param("branchId", String.valueOf(p.branchId())).param("q", tag).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));

        // Takror boshqa filial kirimida — raqam koʻrsatilmaydi
        String foreign = unit(a.gtin(), serial());
        add(da, keeper.cookie(), foreign).andExpect(status().isCreated());
        long dq = receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "LK-Q", 2);
        add(dq, keeperQ.cookie(), foreign)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.duplicate"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("—")));
    }

    @Test
    void postedReceiptRemovesOnlyInStockCodeWithReasonAndKeepsStock() throws Exception {
        Place p = place();
        Product a = product("MK Oʻtkazilgan " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login manager = loginAs("BRANCH_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "PS-1", 3);
        mvc.perform(post("/api/receipts/" + doc + "/post").with(csrf()).cookie(manager.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT status FROM receipt WHERE id = :r").param("r", doc).query(String.class).single()).isEqualTo("POSTED");

        // Oʻtkazilgan kirimga ham kod qoʻshiladi; notoʻgʻri kod sabab bilan olib tashlanadi
        String serial = serial();
        MvcResult r = add(doc, keeper.cookie(), unit(a.gtin(), serial)).andExpect(status().isCreated()).andReturn();
        long codeId = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
        long moves = stockMoves(a.id());
        long stock = jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = :p").param("p", a.id()).query(Long.class).single();
        removeCode(doc, keeper.cookie(), codeId, null).andExpect(status().isBadRequest());
        removeCode(doc, keeper.cookie(), codeId, "Boshqa qadoq kodi").andExpect(status().isNoContent());
        assertThat(codeStatus(a.gtin(), serial)).isEqualTo("VOID");
        assertThat(jdbc.sql("SELECT reason FROM marking_code_event WHERE code_id = :c AND to_status = 'VOID'").param("c", codeId)
                .query(String.class).single()).isEqualTo("Boshqa qadoq kodi");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'receipt.markCodeRemove' AND entity_id = :r").param("r", String.valueOf(doc))
                .query(Long.class).single()).isEqualTo(1L);
        // Reyestr qoldiq jurnali emas — qoldiq va harakatlar oʻzgarmaydi
        assertThat(stockMoves(a.id())).isEqualTo(moves);
        assertThat(jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = :p").param("p", a.id()).query(Long.class)
                .single()).isEqualTo(stock);

        // «Omborda» emas (zaxirada / chiqib ketgan) — olib tashlanmaydi
        String s2 = serial();
        MvcResult r2 = add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated()).andReturn();
        long code2 = ((Number) JsonPath.read(r2.getResponse().getContentAsString(), "$.id")).longValue();
        jdbc.sql("UPDATE marking_code SET status = 'RESERVED' WHERE id = :c").param("c", code2).update();
        removeCode(doc, keeper.cookie(), code2, "Xato").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.notRemovable"));
        // Ruxsat: receipt.accept yoʻq — 403
        removeCode(doc, loginAs("OPERATOR", p.branchId()).cookie(), code2, "Xato").andExpect(status().isForbidden());
    }

    @Test
    void codeStockCountsMarkedButUnsoldCodesOnStockSide() throws Exception {
        Place p = place();
        String tag = UUID.randomUUID().toString().substring(0, 4);
        Product a = product("MK Joʻnatish " + tag);
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login marker = loginAs("MARKER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "JN-1", 5);
        String s1 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        long order = markingOrder(p, a, batch, marker, 1);
        scan(order, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isOk());
        assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");

        // Tovar hali qoldiqda (sotuv oʻtkazilmagan): qoldiq 5 = omborda 1 + markirovkada 1 + kodsiz 3 (soxta farq yoʻq)
        String sel = "$.items[?(@.productId == " + a.id() + ")].";
        mvc.perform(get("/api/marking/code-stock").param("q", tag).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath(sel + "stockQty").value(org.hamcrest.Matchers.contains(5)))
                .andExpect(jsonPath(sel + "codesInStock").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(sel + "codesMarked").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(sel + "withoutCodes").value(org.hamcrest.Matchers.contains(3)));
    }

    @Test
    void importChecksReceiptBeforeReadingFile() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Fayl tartibi " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login otherKeeper = loginAs("WAREHOUSE_MANAGER", q.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "FT-1", 2);
        long d0 = draft(p, purchaser.cookie(), a.id(), "FT-0", 2);
        // Buzuq fayl: kirim tekshiruvi fayl tahlilidan oldin — boshqa filial 404, qoralama 409 (fayl xatosi emas)
        var broken = new MockMultipartFile("file", "kodlar.xlsx", "application/octet-stream", new byte[] {1, 2, 3, 4});
        mvc.perform(multipart("/api/marking/receipts/" + doc + "/codes/import").file(broken).with(csrf()).cookie(otherKeeper.cookie()))
                .andExpect(status().isNotFound());
        mvc.perform(multipart("/api/marking/receipts/" + Long.MAX_VALUE + "/codes/import").file(broken).with(csrf()).cookie(keeper.cookie()))
                .andExpect(status().isNotFound());
        mvc.perform(multipart("/api/marking/receipts/" + d0 + "/codes/import").file(broken).with(csrf()).cookie(keeper.cookie()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("markingCodes.receiptDraft"));
    }

    @Test
    void receiptCodesSearchByCodeFilterByStatusAndPages() throws Exception {
        Place p = place();
        Product a = product("MK Sahifa " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SH-1", 5);
        List<String> serials = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String s = serial();
            serials.add(s);
            add(doc, keeper.cookie(), unit(a.gtin(), s)).andExpect(status().isCreated());
        }
        jdbc.sql("UPDATE marking_code SET status = 'RESERVED' WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", serials.get(0))
                .update();
        String url = "/api/marking/receipts/" + doc + "/codes";
        // Sahifalash: total — barcha kodlar, mahsulot boʻyicha jami filtrsiz
        mvc.perform(get(url).param("size", "2").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.codes.length()").value(2))
                .andExpect(jsonPath("$.products[0].codes").value(5));
        mvc.perform(get(url).param("size", "2").param("page", "2").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.codes.length()").value(1));
        // Qidiruv: seriya qismi (katta-kichik harf farqsiz) va skanerlangan toʻliq kod
        mvc.perform(get(url).param("q", serials.get(2).substring(2, 10).toLowerCase()).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.codes[0].serial").value(serials.get(2)))
                .andExpect(jsonPath("$.products[0].codes").value(5));
        mvc.perform(get(url).param("q", unit(a.gtin(), serials.get(3))).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.codes[0].serial").value(serials.get(3)));
        // «%» — harfma-harf (hammasi emas)
        mvc.perform(get(url).param("q", "%").cookie(keeper.cookie())).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        // Holat filtri
        mvc.perform(get(url).param("status", "RESERVED").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.codes[0].serial").value(serials.get(0)));
        mvc.perform(get(url).param("status", "IN_STOCK").param("q", serials.get(0)).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(url).param("status", "NOPE").cookie(keeper.cookie())).andExpect(status().isBadRequest());
    }

    @Test
    void codeStockFindsProductByCodeAndCountsCancelledSaleOnlyAfterReturn() throws Exception {
        Place p = place();
        String tag = UUID.randomUUID().toString().substring(0, 4);
        Product a = product("MK Qaytgan sotuv " + tag);
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login marker = loginAs("MARKER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "QS-1", 5);
        String s1 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        // Kod boʻyicha qidiruv: dori nomida yoʻq matn — seriya
        mvc.perform(get("/api/marking/code-stock").param("q", s1).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].productId").value((int) a.id()));

        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        long order = markingOrder(p, a, batch, marker, 1);
        scan(order, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isOk());
        String sel = "$.items[?(@.productId == " + a.id() + ")].codesMarked";
        mvc.perform(get("/api/marking/code-stock").param("q", tag).cookie(keeper.cookie()))
                .andExpect(jsonPath(sel).value(org.hamcrest.Matchers.contains(1)));
        // Sotuv bekor qilindi («Yetkazilmadi»), tovar hali yoʻlda qaytmoqda — qoldiq tomonda emas
        String u = UUID.randomUUID().toString().substring(0, 8);
        long sale = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  status, created_by, cancelled_by, cancelled_at, cancel_reason)
                SELECT :n, :i, o.id, o.branch_id, o.warehouse_id, o.customer_id, current_date, 0, 0, 0, 'CANCELLED', :e, :e, now(), 'Sinov'
                FROM sales_order o WHERE o.id = :o RETURNING id""")
                .param("n", "SV-MK-" + u).param("i", "HF-MK-" + u).param("o", order).param("e", marker.employeeId())
                .query(Long.class).single();
        long pending = jdbc.sql("""
                INSERT INTO sales_return_pending (order_id, sale_id, batch_id, product_id, warehouse_id, qty)
                VALUES (:o, :s, :b, :p, :w, 1) RETURNING id""")
                .param("o", order).param("s", sale).param("b", batch).param("p", a.id()).param("w", p.warehouseId())
                .query(Long.class).single();
        mvc.perform(get("/api/marking/code-stock").param("q", tag).cookie(keeper.cookie()))
                .andExpect(jsonPath(sel).value(org.hamcrest.Matchers.contains(0)));
        // Omborga qabul qilindi — yana qoldiq tomonda
        jdbc.sql("UPDATE sales_return_pending SET received_qty = 1, received_by = :e, received_at = now() WHERE id = :id")
                .param("e", keeper.employeeId()).param("id", pending).update();
        mvc.perform(get("/api/marking/code-stock").param("q", tag).cookie(keeper.cookie()))
                .andExpect(jsonPath(sel).value(org.hamcrest.Matchers.contains(1)));
        // Oʻtkazilgan sotuv — kod chiqib ketgan (qoldiq tomonda emas)
        String s2 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        Login marker2 = loginAs("MARKER", p.branchId());
        long order2 = markingOrder(p, a, batch, marker2, 1);
        jdbc.sql("UPDATE marking_code SET status = 'SHIPPED_CUSTOMER', order_id = :o WHERE gtin = :g AND serial = :s")
                .param("o", order2).param("g", a.gtin()).param("s", s2).update();
        String u2 = UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  status, created_by)
                SELECT :n, :i, o.id, o.branch_id, o.warehouse_id, o.customer_id, current_date, 0, 0, 0, 'POSTED', :e
                FROM sales_order o WHERE o.id = :o""")
                .param("n", "SV-MK-" + u2).param("i", "HF-MK-" + u2).param("o", order2).param("e", marker.employeeId()).update();
        mvc.perform(get("/api/marking/code-stock").param("q", tag).cookie(keeper.cookie()))
                .andExpect(jsonPath(sel).value(org.hamcrest.Matchers.contains(1)));
    }

    @Test
    void parallelFilesWithSameCodesInOppositeOrderBothFinish() throws Exception {
        Place p = place();
        Product a = product("MK Teskari tartib " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login k1 = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login k2 = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc1 = receipt(p, purchaser.cookie(), k1.cookie(), a.id(), "TT-1", 60);
        long doc2 = receipt(p, purchaser.cookie(), k2.cookie(), a.id(), "TT-2", 60);
        for (int round = 0; round < 3; round++) {
            List<String> list = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                list.add(unit(a.gtin(), serial()));
            }
            List<String> reversed = new ArrayList<>(list.reversed());
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = TestTenants.pool(2);
            try {
                List<Callable<String>> tasks = List.of(
                        () -> {
                            go.await();
                            return importFile(doc1, k1.cookie(), list);
                        },
                        () -> {
                            go.await();
                            return importFile(doc2, k2.cookie(), reversed);
                        });
                List<Future<String>> fs = new ArrayList<>();
                for (Callable<String> t : tasks) {
                    fs.add(pool.submit(t));
                }
                go.countDown();
                int added = 0;
                for (Future<String> f : fs) {
                    String body = f.get();
                    assertThat(body).as("ikkala fayl ham yakunlanadi").startsWith("200 ");
                    added += JsonPath.<Integer>read(body.substring(4), "$.added");
                }
                // Har kod bir marta: ikki fayl birgalikda roppa-rosa 20 ta qoʻshdi
                assertThat(added).isEqualTo(20);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void bonusUnitsCodesGoToBonusBatchAndEachBatchIsCapped() throws Exception {
        Place p = place();
        Product a = product("MK Bonus " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = bonusReceipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "BN-1", 3, 1);
        long[] b = lineBatches(doc);
        assertThat(b[1]).as("aksiya bonusi — alohida partiya").isPositive().isNotEqualTo(b[0]);
        assertThat(jdbc.sql("SELECT number FROM batch WHERE id = :b").param("b", b[1]).query(String.class).single()).isEqualTo("BN-1-B");
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            codes.add(unit(a.gtin(), serial()));
        }
        // Skaner: 3 pullik dona — asosiy partiya, 4-si — bonus partiya; 5-si sigʻmaydi
        for (int i = 0; i < 3; i++) {
            add(doc, keeper.cookie(), codes.get(i)).andExpect(status().isCreated());
        }
        assertThat(codesInBatch(doc, b[0])).isEqualTo(3);
        assertThat(codesInBatch(doc, b[1])).isZero();
        add(doc, keeper.cookie(), codes.get(3)).andExpect(status().isCreated());
        assertThat(codesInBatch(doc, b[1])).isEqualTo(1);
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isConflict());
        // Kodda partiya (AI 10) boʻlsa ham — taʼminotchi partiyasi bitta, bonus dona kodi bonus partiyaga
        long doc2 = bonusReceipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "BN-2", 1, 2);
        long[] b2 = lineBatches(doc2);
        for (int i = 0; i < 3; i++) {
            add(doc2, keeper.cookie(), "(01)" + a.gtin() + "(10)BN-2(21)" + serial()).andExpect(status().isCreated());
        }
        assertThat(codesInBatch(doc2, b2[0])).isEqualTo(1);
        assertThat(codesInBatch(doc2, b2[1])).isEqualTo(2);
        // Roʻyxatda bonus kodining partiyasi «-B»
        mvc.perform(get("/api/marking/receipts/" + doc + "/codes").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.codes[0].batch").value("BN-1-B"))
                .andExpect(jsonPath("$.products[0].qty").value(4))
                .andExpect(jsonPath("$.products[0].codes").value(4));
        // Asosiy partiyadagi kod sabab bilan olib tashlansa — keyingi kod yana asosiy partiyaga (bonus allaqachon toʻla)
        long paidCode = jdbc.sql("SELECT min(id) FROM marking_code WHERE receipt_id = :r AND batch_id = :b")
                .param("r", doc).param("b", b[0]).query(Long.class).single();
        mvc.perform(post("/api/marking/receipts/" + doc + "/codes/" + paidCode + "/remove").with(csrf()).cookie(keeper.cookie())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Notoʻgʻri skanerlandi\"}"))
                .andExpect(status().is2xxSuccessful());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        assertThat(codesInBatch(doc, b[0])).isEqualTo(3);
        assertThat(codesInBatch(doc, b[1])).isEqualTo(1);
    }

    @Test
    void bonusFileImportSplitsByBatch() throws Exception {
        Place p = place();
        Product a = product("MK Bonus fayl " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = bonusReceipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "BF-1", 10, 1);
        long[] b = lineBatches(doc);
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            codes.add(unit(a.gtin(), serial()));
        }
        String body = importFile(doc, keeper.cookie(), codes);
        assertThat(body).startsWith("200 ");
        assertThat(JsonPath.<Integer>read(body.substring(4), "$.added")).isEqualTo(11);
        assertThat(codesInBatch(doc, b[0])).isEqualTo(10);
        assertThat(codesInBatch(doc, b[1])).isEqualTo(1);
    }

    @Test
    void parallelScansOnBonusReceiptNeverOverfillABatch() throws Exception {
        Place p = place();
        Product a = product("MK Bonus parallel " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login k1 = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login k2 = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = bonusReceipt(p, purchaser.cookie(), k1.cookie(), a.id(), "BP-1", 2, 1);
        long[] b = lineBatches(doc);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = TestTenants.pool(6);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Cookie c = i % 2 == 0 ? k1.cookie() : k2.cookie();
                String code = unit(a.gtin(), serial());
                fs.add(pool.submit(() -> {
                    go.await();
                    return add(doc, c, code).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : fs) {
                statuses.add(f.get());
            }
            assertThat(statuses).filteredOn(s -> s == 201).hasSize(3);
            assertThat(statuses).filteredOn(s -> s == 409).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
        assertThat(codesInBatch(doc, b[0])).isEqualTo(2);
        assertThat(codesInBatch(doc, b[1])).isEqualTo(1);
    }

    private String importFile(long receipt, Cookie c, List<String> codes) throws Exception {
        var file = new MockMultipartFile("file", "kodlar.csv", "text/csv", ("kod\n" + String.join("\n", codes) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        var r = mvc.perform(multipart("/api/marking/receipts/" + receipt + "/codes/import").file(file).with(csrf()).cookie(c)).andReturn()
                .getResponse();
        return r.getStatus() + " " + r.getContentAsString();
    }

    @Test
    void orderFileImportShipsRegisteredCodesInAnyOrder() throws Exception {
        Place p = place();
        Product a = product("MK Buyurtma fayli " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login marker = loginAs("MARKER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "BF-1", 3);
        String s1 = serial();
        String s2 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        long order = markingOrder(p, a, batch, marker, 3);
        // Fayl tartibi — kiritilish tartibiga teskari; reyestrda yoʻq kod — faqat ogohlantirish
        String csv = "kod\n" + unit(a.gtin(), s2) + "\n" + unit(a.gtin(), s1) + "\n" + unit(a.gtin(), serial()) + "\n";
        var file = new MockMultipartFile("file", "buyurtma.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/marking/orders/" + order + "/import").file(file).param("apply", "true").with(csrf())
                        .cookie(marker.cookie()))
                .andExpect(status().isOk());
        assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");
        assertThat(codeStatus(a.gtin(), s2)).isEqualTo("SHIPPED_CUSTOMER");
    }

    // ---------------------------------------------------------------- MK2: qatʼiy rejim va kodlar qoldigʻi

    /** Takrorlanmaydigan quti (SSCC) kodi: GS1 nazorat raqami bilan. */
    private static String sscc() {
        String body = "0478001" + String.format("%010d", ThreadLocalRandom.current().nextLong(10_000_000_000L));
        int sum = 0;
        for (int i = 0; i < body.length(); i++) {
            int d = body.charAt(i) - '0';
            sum += ((body.length() - i) % 2 == 1) ? d * 3 : d;
        }
        return "00" + body + ((10 - sum % 10) % 10);
    }

    private void strictCodes(boolean on) {
        jdbc.sql("UPDATE app_setting SET value = :v WHERE key = 'markingStrictCodes'").param("v", on ? 1 : 0).update();
    }

    private long activeMarks(long order) {
        return jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE order_id = :o AND status = 'ACTIVE'").param("o", order)
                .query(Long.class).single();
    }

    /** Dona kodining faol buyurtmalardagi soni (bitta kod ikki buyurtmaga tushmasin). */
    private long activeMarksOf(String gtin, String serial) {
        return jdbc.sql("SELECT count(*) FROM sales_order_mark WHERE gtin = :g AND serial = :s AND status = 'ACTIVE'")
                .param("g", gtin).param("s", serial).query(Long.class).single();
    }

    @Test
    void strictModeRejectsUnregisteredBeyondUncodedStockAndForeignWarnsOnlyWhenOff() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Qatʼiy " + UUID.randomUUID().toString().substring(0, 4));
        Product plain = product("MK Kodsiz " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        // Qoldiq 4: 3 tasi kod bilan, 1 tasi kodsiz (MK1 dan oldingi qoldiq kabi)
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "ST-1", 4);
        long docQ = receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "ST-Q", 1);
        long docPlain = receipt(p, purchaser.cookie(), keeper.cookie(), plain.id(), "ST-P", 2);
        String s1 = serial();
        String s2 = serial();
        String s3 = serial();
        String sq = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s3)).andExpect(status().isCreated());
        add(docQ, keeperQ.cookie(), unit(a.gtin(), sq)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        long plainBatch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", docPlain).query(Long.class).single();
        // Kodsiz qoldiq — 1 (hisobotda ham)
        mvc.perform(get("/api/marking/code-balance").param("branchId", String.valueOf(p.branchId())).param("q", "MK Qatʼiy")
                        .cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.productId == " + a.id() + ")].withoutCodes").value(org.hamcrest.Matchers.contains(1)));

        strictCodes(true);
        try {
            Login marker = loginAs("MARKER", p.branchId());
            long o1 = markingOrder(p, a, batch, marker, 3);
            // Kodsiz dona qolgan — reyestrda yoʻq kod oʻtadi (ogohlantirish bilan), naqd buyurtma kodlari — «Zaxira kodlar»ga
            scan(o1, marker.cookie(), unit(a.gtin(), serial())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.warning").value("marking.notInRegistry"))
                    .andExpect(jsonPath("$.work.lines[0].owner").value("RESERVE"));
            // Hisobotdagi «Kodsiz qoldiq» = qatʼiy hisob: reyestrda yoʻq faol buyurtma kodi ham ayiriladi (0 — keyingisi rad)
            mvc.perform(get("/api/marking/code-balance").param("branchId", String.valueOf(p.branchId())).param("q", "MK Qatʼiy")
                            .cookie(keeper.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[?(@.productId == " + a.id() + ")].withoutCodes").value(org.hamcrest.Matchers.contains(0)))
                    .andExpect(jsonPath("$.totals.withoutCodes").value(0))
                    .andExpect(jsonPath("$.total").value(1));
            // Kodsiz qoldiq tugadi — reyestrda yoʻq kod rad etiladi, kod saqlanmaydi
            scan(o1, marker.cookie(), unit(a.gtin(), serial())).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("marking.strict.notInRegistry"));
            assertThat(activeMarks(o1)).isEqualTo(1L);
            // Boshqa filial kodi — rad
            scan(o1, marker.cookie(), unit(a.gtin(), sq)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("marking.strict.mismatch"));
            assertThat(codeStatus(a.gtin(), sq)).isEqualTo("IN_STOCK");
            // Reyestrdagi kod — oʻtadi; ikki marta skanerlash — rad, holat oʻzgarmaydi
            scan(o1, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isOk()).andExpect(jsonPath("$.warning").doesNotExist());
            assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");
            scan(o1, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isConflict());
            assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");
            assertThat(activeMarksOf(a.gtin(), s1)).isEqualTo(1L);

            Login marker2 = loginAs("MARKER", p.branchId());
            long o2 = markingOrder(p, a, batch, marker2, 1);
            jdbc.sql("UPDATE sales_order SET payment_type = 'TRANSFER' WHERE id = :o").param("o", o2).update();
            // Boshqa buyurtmadagi kod — ikkinchi buyurtmaga tushmaydi
            scan(o2, marker2.cookie(), unit(a.gtin(), s1)).andExpect(status().isConflict());
            assertThat(activeMarksOf(a.gtin(), s1)).isEqualTo(1L);
            // Perechisleniye — «Mijoz nomiga» (qatʼiy rejim kodlar egasini oʻzgartirmaydi)
            scan(o2, marker2.cookie(), unit(a.gtin(), s2)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.work.lines[0].owner").value("CUSTOMER"));

            // Kodi umuman kiritilmagan dori — butun qoldiq kodsiz, qatʼiy rejimda ham oʻtadi (ogohlantirishsiz)
            Login marker3 = loginAs("MARKER", p.branchId());
            long o3 = markingOrder(p, plain, plainBatch, marker3, 1);
            scan(o3, marker3.cookie(), unit(plain.gtin(), serial())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.warning").doesNotExist());
        } finally {
            strictCodes(false);
        }

        // Oʻchiq — MK1 ogohlantirish rejimi: reyestrda yoʻq kod ham, boshqa filial kodi ham qabul qilinadi
        Login marker4 = loginAs("MARKER", p.branchId());
        long o4 = markingOrder(p, a, batch, marker4, 2);
        scan(o4, marker4.cookie(), unit(a.gtin(), serial())).andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value("marking.notInRegistry"));
        scan(o4, marker4.cookie(), unit(a.gtin(), sq)).andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value("marking.registryMismatch"));
    }

    @Test
    void strictModeRejectsReturnedForeignAndReserveCodesAndBoxes() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Qatʼiy qaytgan " + UUID.randomUUID().toString().substring(0, 4));
        jdbc.sql("UPDATE product SET per_pack = 1 WHERE id = :p").param("p", a.id()).update();
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SR-1", 3);
        long docQ = receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "SR-Q", 1);
        String returned = serial();
        String reserve = serial();
        String moved = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), returned)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), reserve)).andExpect(status().isCreated());
        add(docQ, keeperQ.cookie(), unit(a.gtin(), moved)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        // Mijozdan qaytgan va «Zaxira kodlarga» chiqqan (bekor qilinib qaytgan) qadoqlar; `moved` — boshqa filialdan koʻchirilgan qadoq
        jdbc.sql("UPDATE marking_code SET status = 'RETURNED' WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", returned)
                .update();
        jdbc.sql("UPDATE marking_code SET status = 'SHIPPED_RESERVE' WHERE gtin = :g AND serial = :s").param("g", a.gtin())
                .param("s", reserve).update();
        strictCodes(true);
        try {
            Login marker = loginAs("MARKER", p.branchId());
            long o = markingOrder(p, a, batch, marker, 3);
            // Quti kodi — qatʼiy rejimda rad, saqlanmaydi
            scan(o, marker.cookie(), sscc()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("marking.strict.box"));
            assertThat(activeMarks(o)).isZero();
            // Boshqa filial / holatdagi kod — qatʼiy rejimda rad (aylanib oʻtish yoʻli boʻlmasin), saqlanmaydi, holat oʻzgarmaydi
            for (String s : List.of(returned, moved, reserve)) {
                scan(o, marker.cookie(), unit(a.gtin(), s)).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("marking.strict.mismatch"));
            }
            // Fayldan yuklashda ham xuddi shunday
            String csv = "kod\n" + unit(a.gtin(), moved) + "\n";
            var file = new MockMultipartFile("file", "qatiy.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
            mvc.perform(multipart("/api/marking/orders/" + o + "/import").file(file).param("apply", "true").with(csrf())
                            .cookie(marker.cookie()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rejected").value(1))
                    .andExpect(jsonPath("$.rows[0].errorCode").value("marking.strict.mismatch"));
            assertThat(activeMarks(o)).isZero();
            assertThat(codeStatus(a.gtin(), returned)).isEqualTo("RETURNED");
            assertThat(codeStatus(a.gtin(), moved)).isEqualTo("IN_STOCK");
            assertThat(codeStatus(a.gtin(), reserve)).isEqualTo("SHIPPED_RESERVE");
        } finally {
            strictCodes(false);
        }
    }

    @Test
    void strictModeFileImportPreviewAndApply() throws Exception {
        Place p = place();
        Product a = product("MK Qatʼiy fayl " + UUID.randomUUID().toString().substring(0, 4));
        jdbc.sql("UPDATE product SET per_pack = 1 WHERE id = :p").param("p", a.id()).update();
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        // Qoldiq 2: 1 tasi kod bilan, 1 tasi kodsiz
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SF-1", 2);
        String s1 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        String u1 = serial();
        String u2 = serial();
        String csv = "kod\n" + unit(a.gtin(), u1) + "\n" + unit(a.gtin(), s1) + "\n" + unit(a.gtin(), u2) + "\n" + sscc() + "\n";
        strictCodes(true);
        try {
            Login marker = loginAs("MARKER", p.branchId());
            long o = markingOrder(p, a, batch, marker, 4);
            for (boolean apply : new boolean[] {false, true}) {
                var file = new MockMultipartFile("file", "qatiy.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
                mvc.perform(multipart("/api/marking/orders/" + o + "/import").file(file).param("apply", String.valueOf(apply)).with(csrf())
                                .cookie(marker.cookie()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.accepted").value(2))
                        .andExpect(jsonPath("$.rejected").value(2))
                        .andExpect(jsonPath("$.rows[0].warning").value("marking.notInRegistry"))
                        .andExpect(jsonPath("$.rows[1].ok").value(true))
                        .andExpect(jsonPath("$.rows[2].errorCode").value("marking.strict.notInRegistry"))
                        .andExpect(jsonPath("$.rows[3].errorCode").value("marking.strict.box"));
                if (!apply) {
                    // Oldindan koʻrish — hech narsa saqlanmaydi
                    assertThat(activeMarks(o)).isZero();
                    assertThat(codeStatus(a.gtin(), s1)).isEqualTo("IN_STOCK");
                }
            }
            assertThat(activeMarks(o)).isEqualTo(2L);
            assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");
        } finally {
            strictCodes(false);
        }
    }

    @Test
    void strictSettingWithoutNewFeaturesKeepsMk1Behaviour() throws Exception {
        Place p = place();
        Product a = product("MK Qatʼiy kalitsiz " + UUID.randomUUID().toString().substring(0, 4));
        jdbc.sql("UPDATE product SET per_pack = 1 WHERE id = :p").param("p", a.id()).update();
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SK-1", 1);
        String s1 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        Login marker = loginAs("MARKER", p.branchId());
        long o = markingOrder(p, a, batch, marker, 3);
        strictCodes(true);
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        try {
            // Kodsiz qoldiq yoʻq, lekin kalit oʻchiq — reyestrga tegilmaydi, notanish kod ham, quti ham qabul qilinadi
            scan(o, marker.cookie(), unit(a.gtin(), serial())).andExpect(status().isOk()).andExpect(jsonPath("$.warning").doesNotExist());
            scan(o, marker.cookie(), sscc()).andExpect(status().isOk());
            scan(o, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isOk()).andExpect(jsonPath("$.warning").doesNotExist());
            assertThat(codeStatus(a.gtin(), s1)).isEqualTo("IN_STOCK");
            assertThat(activeMarks(o)).isEqualTo(3L);
        } finally {
            strictCodes(false);
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        }
    }

    @Test
    void strictModeFinishRechecksCodesAcceptedWhileOff() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Qatʼiy yakun " + UUID.randomUUID().toString().substring(0, 4));
        jdbc.sql("UPDATE product SET per_pack = 1 WHERE id = :p").param("p", a.id()).update();
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        // Qoldiq 3: 1 tasi kod bilan, 2 tasi kodsiz
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SY-1", 3);
        long docQ = receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "SY-Q", 1);
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        String sq = serial();
        add(docQ, keeperQ.cookie(), unit(a.gtin(), sq)).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        Login marker = loginAs("MARKER", p.branchId());
        long o = markingOrder(p, a, batch, marker, 3);
        // Rejim oʻchiq: 2 ta reyestrda yoʻq kod (kodsiz qoldiq — 2, joriy hisobda 1 tasi ortiqcha) va boshqa filial kodi — ogohlantirish
        scan(o, marker.cookie(), unit(a.gtin(), serial())).andExpect(status().isOk());
        scan(o, marker.cookie(), unit(a.gtin(), serial())).andExpect(status().isOk());
        scan(o, marker.cookie(), unit(a.gtin(), sq)).andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value("marking.registryMismatch"));
        mvc.perform(get("/api/marking/orders/" + o + "/verify-export").cookie(marker.cookie())).andExpect(status().isOk());
        strictCodes(true);
        try {
            // Rejim yoqildi — yakunlashda qayta tekshiruv: boshqa filial kodi + kodsiz qoldiqdan ortiq reyestrsiz kod
            mvc.perform(post("/api/marking/orders/" + o + "/finish").with(csrf()).cookie(marker.cookie())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("marking.strict.finish"));
        } finally {
            strictCodes(false);
        }
        // Rejim oʻchiq — eski xatti-harakat: yakunlanadi
        mvc.perform(post("/api/marking/orders/" + o + "/finish").with(csrf()).cookie(marker.cookie())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"verified\":true}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT status FROM sales_order WHERE id = :o").param("o", o).query(String.class).single())
                .isEqualTo("CHECKING");
    }

    /** Markirovkadagi «kodsiz qoldiq» qulfini boshqa tranzaksiyada ushlab turib, {@code action} shu qulfni kutishini tekshiradi. */
    private void waitsForUncodedLock(long branchId, long productId, Callable<Integer> action, int expected) throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = TestTenants.pool(2);
        try {
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(t -> {
                jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('marking-uncoded:' || :b || ':' || :p)::bigint # yuzplus_lock_salt())")
                        .param("b", branchId).param("p", productId).query((rs, n) -> 1).list();
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            Future<Integer> f = pool.submit(action);
            Thread.sleep(700);
            assertThat(f.isDone()).as("qulf boʻshaguncha kutadi").isFalse();
            release.countDown();
            holder.get();
            assertThat(f.get()).isEqualTo(expected);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void strictModeReceiptCodeAddAndCancelTakeUncodedLock() throws Exception {
        Place p = place();
        Product a = product("MK Qatʼiy kirim qulf " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login manager = loginAs("BRANCH_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SL-1", 2);
        strictCodes(true);
        try {
            waitsForUncodedLock(p.branchId(), a.id(),
                    () -> add(doc, keeper.cookie(), unit(a.gtin(), serial())).andReturn().getResponse().getStatus(), 201);
            waitsForUncodedLock(p.branchId(), a.id(),
                    () -> mvc.perform(post("/api/receipts/" + doc + "/cancel").with(csrf()).cookie(manager.cookie())
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"IT: qulf\"}"))
                            .andReturn().getResponse().getStatus(), 200);
        } finally {
            strictCodes(false);
        }
    }

    @Test
    void strictModeParallelMarkersNeverShareCodeOrLastUncodedUnit() throws Exception {
        Place p = place();
        Product a = product("MK Qatʼiy parallel " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        // Qoldiq 3: 2 tasi kod bilan, 1 tasi kodsiz
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "SP-1", 3);
        String s1 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        Login m1 = loginAs("MARKER", p.branchId());
        Login m2 = loginAs("MARKER", p.branchId());
        long o1 = markingOrder(p, a, batch, m1, 2);
        long o2 = markingOrder(p, a, batch, m2, 2);
        strictCodes(true);
        try {
            // 1) bitta reyestr kodi ikki buyurtmaga parallel; 2) oxirgi kodsiz dona uchun ikki xil reyestrda yoʻq kod
            String[][] rounds = {{unit(a.gtin(), s1), unit(a.gtin(), s1)}, {unit(a.gtin(), serial()), unit(a.gtin(), serial())}};
            for (String[] codes : rounds) {
                CountDownLatch go = new CountDownLatch(1);
                ExecutorService pool = TestTenants.pool(2);
                try {
                    Future<Integer> f1 = pool.submit(() -> {
                        go.await();
                        return scan(o1, m1.cookie(), codes[0]).andReturn().getResponse().getStatus();
                    });
                    Future<Integer> f2 = pool.submit(() -> {
                        go.await();
                        return scan(o2, m2.cookie(), codes[1]).andReturn().getResponse().getStatus();
                    });
                    go.countDown();
                    assertThat(List.of(f1.get(), f2.get())).containsExactlyInAnyOrder(200, 409);
                } finally {
                    pool.shutdownNow();
                }
            }
            assertThat(activeMarksOf(a.gtin(), s1)).isEqualTo(1L);
            assertThat(codeStatus(a.gtin(), s1)).isEqualTo("SHIPPED_CUSTOMER");
            // Har buyurtmada jami 2 faol kod (bittasi reyestrdan, bittasi — yagona kodsiz dona yoki hech narsa)
            assertThat(activeMarks(o1) + activeMarks(o2)).isEqualTo(2L);
        } finally {
            strictCodes(false);
        }
    }

    @Test
    void codeBalanceByBranchAndStatusWithExcelAndBranchScope() throws Exception {
        Place p = place();
        Place q = place();
        String tag = UUID.randomUUID().toString().substring(0, 4);
        Product a = product("=MK Balans " + tag);
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        Login marker = loginAs("MARKER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "BL-1", 5);
        receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "BL-Q", 2);
        String s1 = serial();
        String s2 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        jdbc.sql("UPDATE marking_code SET status = 'RESERVED' WHERE gtin = :g AND serial = :s").param("g", a.gtin()).param("s", s2).update();
        long batch = jdbc.sql("SELECT batch_id FROM receipt_line WHERE receipt_id = :r").param("r", doc).query(Long.class).single();
        long order = markingOrder(p, a, batch, marker, 1);
        scan(order, marker.cookie(), unit(a.gtin(), s1)).andExpect(status().isOk());

        // Filial p: qoldiq 5 = omborda 1 + zaxirada 1 + markirovkada 1 + kodsiz 2; filial q: kodi yoʻq, qoldiq 2 — butunlay kodsiz
        Login director = loginAs("DIRECTOR", null);
        String selP = "$.items[?(@.productId == " + a.id() + " && @.branchId == " + p.branchId() + ")].";
        String selQ = "$.items[?(@.productId == " + a.id() + " && @.branchId == " + q.branchId() + ")].";
        mvc.perform(get("/api/marking/code-balance").param("q", tag).param("size", "200").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath(selP + "stockQty").value(org.hamcrest.Matchers.contains(5)))
                .andExpect(jsonPath(selP + "inStock").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(selP + "reserved").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(selP + "marked").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(selP + "withoutCodes").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath(selP + "excess").value(org.hamcrest.Matchers.contains(0)))
                .andExpect(jsonPath(selQ + "stockQty").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath(selQ + "withoutCodes").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath("$.totals.withoutCodes").value(4));
        // Filial xodimi — faqat oʻz filiali; boshqa filialni soʻrasa — 403
        mvc.perform(get("/api/marking/code-balance").param("q", tag).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].branchId").value((int) p.branchId()));
        mvc.perform(get("/api/marking/code-balance").param("branchId", String.valueOf(q.branchId())).cookie(keeper.cookie()))
                .andExpect(status().isForbidden());

        // Excel: sarlavha, «=» bilan boshlangan nom — quote prefix (formula emas), sonlar — raqamli katak
        byte[] xlsx = mvc.perform(get("/api/marking/code-balance/export").param("q", tag).cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Dori");
            var name = sheet.getRow(1).getCell(0);
            assertThat(name.getCellType()).isEqualTo(org.apache.poi.ss.usermodel.CellType.STRING);
            assertThat(name.getStringCellValue()).isEqualTo("=MK Balans " + tag);
            assertThat(name.getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(sheet.getRow(1).getCell(2).getNumericCellValue()).isEqualTo(5.0);
            assertThat(sheet.getRow(1).getCell(9).getNumericCellValue()).isEqualTo(2.0);
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).startsWith("Jami");
        }

        // Kalit oʻchiq — 404/403 (MK1 kabi kalit ortida)
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        assertThat(mvc.perform(get("/api/marking/code-balance").cookie(keeper.cookie())).andReturn().getResponse().getStatus())
                .isGreaterThanOrEqualTo(400);
    }

    private org.springframework.test.web.servlet.ResultActions countScan(long count, Cookie c, String code) throws Exception {
        return mvc.perform(post("/api/marking/inventory-counts/" + count + "/codes").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"));
    }

    @Test
    void inventoryCountByCodeComparesWithRegistryAndNeverTouchesStock() throws Exception {
        Place p = place();
        Place q = place();
        Product a = product("MK Sanoq " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login purchaserQ = loginAs("PURCHASER", q.branchId());
        Login keeperQ = loginAs("WAREHOUSE_MANAGER", q.branchId());
        Login manager = loginAs("BRANCH_MANAGER", p.branchId());
        Login managerQ = loginAs("BRANCH_MANAGER", q.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "IC-1", 3);
        long docQ = receipt(q, purchaserQ.cookie(), keeperQ.cookie(), a.id(), "IC-Q", 1);
        String s1 = serial();
        String s2 = serial();
        String sq = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        add(docQ, keeperQ.cookie(), unit(a.gtin(), sq)).andExpect(status().isCreated());
        // Shu filialning boshqa ombori
        Warehouses.Warehouse w2 = tx.execute(t -> warehouses.create(p.branchId(), "MK ombor 2 " + UUID.randomUUID().toString().substring(0, 4),
                null, Set.of()));
        Place p2 = new Place(p.branchId(), w2.id(), w2.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id(),
                w2.zones().stream().filter(z -> z.type() == ZoneType.RECEIVING).findFirst().orElseThrow().id());
        long doc2 = receipt(p2, purchaser.cookie(), keeper.cookie(), a.id(), "IC-2", 1);
        String sw = serial();
        add(doc2, keeper.cookie(), unit(a.gtin(), sw)).andExpect(status().isCreated());

        MvcResult created = mvc.perform(post("/api/inventory-counts").with(csrf()).cookie(manager.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + p.warehouseId() + ",\"zoneId\":null,\"blind\":false,\"commission\":\"Komissiya\"}"))
                .andExpect(status().isCreated()).andReturn();
        long count = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.id")).longValue();
        // Qoralamada skanerlanmaydi
        countScan(count, manager.cookie(), unit(a.gtin(), s1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("inventory.wrongStatus"));
        mvc.perform(post("/api/inventory-counts/" + count + "/start").with(csrf()).cookie(manager.cookie())).andExpect(status().isOk());

        countScan(count, manager.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated()).andExpect(jsonPath("$.result").value("MATCH"));
        // Ikki marta — rad
        countScan(count, manager.cookie(), unit(a.gtin(), s1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("inventory.codeTwice"));
        // Boshqa filial kodi — FOREIGN; reyestrda yoʻq — UNKNOWN (dori shtrix-kod boʻyicha topiladi)
        // Boshqa filial kodi — FOREIGN, oʻsha filial reyestridan dori nomi qaytmaydi
        countScan(count, manager.cookie(), unit(a.gtin(), sq)).andExpect(status().isCreated()).andExpect(jsonPath("$.result").value("FOREIGN"))
                .andExpect(jsonPath("$.productName").doesNotExist());
        // Shu filialning boshqa omboridagi kod — MATCH emas, FOREIGN (dori jamlanmada koʻrinadi)
        countScan(count, manager.cookie(), unit(a.gtin(), sw)).andExpect(status().isCreated()).andExpect(jsonPath("$.result").value("FOREIGN"))
                .andExpect(jsonPath("$.productName").value(org.hamcrest.Matchers.startsWith("MK Sanoq")));
        countScan(count, manager.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.result").value("UNKNOWN"))
                .andExpect(jsonPath("$.productName").value(org.hamcrest.Matchers.startsWith("MK Sanoq")));

        // Parallel bitta kod — bir marta yoziladi
        String same = unit(a.gtin(), serial());
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = TestTenants.pool(2);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    return countScan(count, manager.cookie(), same).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            assertThat(List.of(fs.get(0).get(), fs.get(1).get())).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }

        String sel = "$.products[?(@.productId == " + a.id() + ")].";
        mvc.perform(get("/api/marking/inventory-counts/" + count + "/codes").cookie(manager.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath(sel + "expected").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath(sel + "found").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(sel + "missing").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath(sel + "unknown").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath(sel + "foreign").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath("$.scannedTotal").value(5))
                .andExpect(jsonPath("$.missingTotal").value(1))
                .andExpect(jsonPath("$.missing[0].code").value(org.hamcrest.Matchers.containsString(s2)));
        // Boshqa filial — koʻrmaydi
        mvc.perform(get("/api/marking/inventory-counts/" + count + "/codes").cookie(managerQ.cookie())).andExpect(status().isNotFound());
        // Qoldiq, sanoq miqdori va reyestr holati oʻzgarmadi
        assertThat(codeStatus(a.gtin(), s1)).isEqualTo("IN_STOCK");
        assertThat(codeStatus(a.gtin(), sq)).isEqualTo("IN_STOCK");
        assertThat(jdbc.sql("SELECT count(*) FROM inventory_count_line WHERE count_id = :c AND counted_qty IS NOT NULL").param("c", count)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = :p AND branch_id = :b").param("p", a.id())
                .param("b", p.branchId()).query(Long.class).single()).isEqualTo(4L);
    }

    @Test
    void blindCountHidesExpectedAndMissingCodesWithoutOpenCount() throws Exception {
        Place p = place();
        Product a = product("MK Koʻr " + UUID.randomUUID().toString().substring(0, 4));
        Login purchaser = loginAs("PURCHASER", p.branchId());
        Login keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        Login manager = loginAs("BRANCH_MANAGER", p.branchId());
        long doc = receipt(p, purchaser.cookie(), keeper.cookie(), a.id(), "IC-B", 2);
        String s1 = serial();
        String s2 = serial();
        add(doc, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), s2)).andExpect(status().isCreated());
        MvcResult created = mvc.perform(post("/api/inventory-counts").with(csrf()).cookie(manager.cookie()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + p.warehouseId() + ",\"zoneId\":null,\"blind\":true,\"commission\":\"Komissiya\"}"))
                .andExpect(status().isCreated()).andReturn();
        long count = ((Number) JsonPath.read(created.getResponse().getContentAsString(), "$.id")).longValue();
        mvc.perform(post("/api/inventory-counts/" + count + "/start").with(csrf()).cookie(manager.cookie())).andExpect(status().isOk());
        countScan(count, keeper.cookie(), unit(a.gtin(), s1)).andExpect(status().isCreated()).andExpect(jsonPath("$.result").value("MATCH"));

        // Sanovchi (inventory.count, openCount yoʻq) — faqat skanerlangan kodlar va natijasi
        String body = mvc.perform(get("/api/marking/inventory-counts/" + count + "/codes").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scannedTotal").value(1))
                .andExpect(jsonPath("$.scanned[0].result").value("MATCH"))
                .andExpect(jsonPath("$.missing").isEmpty())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContainPattern("\"(expected|found|missing|missingTotal)\":[0-9]").doesNotContain(s2);

        // inventory.openCount bilan — kutilgan va topilmagan bor
        String sel = "$.products[?(@.productId == " + a.id() + ")].";
        mvc.perform(get("/api/marking/inventory-counts/" + count + "/codes").cookie(manager.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath(sel + "expected").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath(sel + "missing").value(org.hamcrest.Matchers.contains(1)))
                .andExpect(jsonPath("$.missingTotal").value(1))
                .andExpect(jsonPath("$.missing[0].code").value(org.hamcrest.Matchers.containsString(s2)));
    }
}
