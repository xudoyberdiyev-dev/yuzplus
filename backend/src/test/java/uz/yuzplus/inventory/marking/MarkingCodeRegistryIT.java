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
    private long receipt(Place p, Cookie purchaser, long product, String batch, int qty) throws Exception {
        String u = UUID.randomUUID().toString().substring(0, 6);
        String body = "{\"warehouseId\":" + p.warehouseId() + ",\"supplierId\":" + supplier() + ",\"receiptDate\":\"" + today()
                + "\",\"invoiceNumber\":\"F-MK-" + u + "\",\"facturaNumber\":\"HF-MK-" + u + "\",\"duplicateReason\":\"IT sinov\""
                + ",\"paymentType\":\"TRANSFER\",\"prepaid\":false,\"lines\":[{\"productId\":" + product + ",\"batchNumber\":\"" + batch
                + "\",\"expiryDate\":\"2028-06-30\",\"zoneId\":" + p.main() + ",\"qty\":" + qty + ",\"bonusQty\":0,\"price\":\"100\"}]}";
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
        long doc = receipt(p, purchaser.cookie(), a.id(), "AM-1", 3);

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
        // Reyestr qoldiq jurnali emas
        assertThat(stockMoves(a.id())).isZero();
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
        long doc = receipt(p, purchaser.cookie(), a.id(), "FL-1", 5);
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());
        add(doc, keeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isCreated());

        // Boshqa filial omborchisi — kirim topilmaydi, kod qoʻsha olmaydi
        mvc.perform(get("/api/marking/receipts/" + doc + "/codes").cookie(otherKeeper.cookie())).andExpect(status().isNotFound());
        add(doc, otherKeeper.cookie(), unit(a.gtin(), serial())).andExpect(status().isNotFound());

        // Qoldiq ↔ kodlar: oʻz filiali — 2 kod, qoldiq 0 (qoralama) → kodsiz −2
        mvc.perform(get("/api/marking/code-stock").param("q", "MK Filial").cookie(keeper.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.productId == " + a.id() + ")].codesInStock").value(org.hamcrest.Matchers.contains(2)))
                .andExpect(jsonPath("$.items[?(@.productId == " + a.id() + ")].withoutCodes").value(org.hamcrest.Matchers.contains(-2)));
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
        long doc1 = receipt(p, purchaser.cookie(), a.id(), "PR-1", 5);
        long doc2 = receipt(p, purchaser.cookie(), a.id(), "PR-2", 5);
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
        long doc = receipt(p, purchaser.cookie(), a.id(), "MR-1", 5);
        String registered = unit(a.gtin(), serial());
        add(doc, keeper.cookie(), registered).andExpect(status().isCreated());

        // «Markirovkada» buyurtma: 3 dona, yigʻilgan partiya
        long batch = jdbc.sql("INSERT INTO batch (product_id, number, expiry_date, cost, source_type) VALUES (:p, 'MR-1', '2028-06-30', 0, 'TEST') RETURNING id")
                .param("p", a.id()).query(Long.class).single();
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
        long doc = receipt(p, purchaser.cookie(), a.id(), "KM-1", 2);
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
}
