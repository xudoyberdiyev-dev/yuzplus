package uz.yuzplus.catalog.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.shared.money.Money;

/**
 * V5-1 (DP2): birlashtirish — barcha FK (sxemadan) koʻchadi, qoldiq = jurnal saqlanadi, kunlik yigʻma qoʻshiladi, tasdiqlangan hujjat
 * qulfi buzilmaydi, arxiv kartaga yangi harakat yozilmaydi, ziddiyat, ruxsat, parallel ombor harakati bilan.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProductMergeIT {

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
    TransactionTemplate tx;

    @Autowired
    ProductMerge merge;

    private record Place(long branchId, long warehouseId, long main) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'DP2 sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code).param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class).optional().orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "DP2 ombor " + code, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        return new Place(b, w.id(), main);
    }

    private static String uid() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private long product(String name) {
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999))).param("n", name + " " + uid())
                .query(Long.class).single();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", id)
                .param("b", "48" + (1_000_000_000L + ThreadLocalRandom.current().nextLong(8_000_000_000L))).update();
        return id;
    }

    private long[] stock(Place p, long product, int qty) {
        long[] batch = new long[1];
        tx.executeWithoutResult(s -> {
            batch[0] = ledger.createBatch(product, "S-" + uid(), null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", product, "BQ-DP-" + uid()), List.of(Move.in(p.main(), batch[0], qty)));
        });
        return batch;
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "dp" + uid();
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login).param("b", branchId).param("hash", encoder.encode(PASSWORD)).param("role", role).update();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private long employee() {
        return jdbc.sql("SELECT min(id) FROM employee").query(Long.class).single();
    }

    private long postedReceipt(Place p, long product) {
        long s = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, false, true) RETURNING id")
                .param("t", String.valueOf(600_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L))).param("n", "YB " + uid())
                .query(Long.class).single();
        long rc = jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, due_date, created_by)
                VALUES (:n, :b, :w, :s, current_date, 'TRANSFER', current_date, :e) RETURNING id""")
                .param("n", "KR-DP-" + uid()).param("b", p.branchId()).param("w", p.warehouseId()).param("s", s).param("e", employee())
                .query(Long.class).single();
        jdbc.sql("""
                INSERT INTO receipt_line (receipt_id, line_no, product_id, qty, bonus_qty, expiry_date, zone_id, batch_number, price)
                VALUES (:r, 1, :p, 10, 0, :x, :z, 'B1', 1500)""")
                .param("r", rc).param("p", product).param("x", Date.valueOf(LocalDate.now().plusYears(2))).param("z", p.main()).update();
        jdbc.sql("UPDATE receipt SET status = 'POSTED', accepted_at = now(), posted_at = now(), debt_amount = 15000 WHERE id = :r")
                .param("r", rc).update();
        return rc;
    }

    private long count(String table, String column, long product) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE " + column + " = :p").param("p", product).query(Long.class).single();
    }

    private long balance(long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = :p").param("p", product).query(Long.class).single();
    }

    private long journal(long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_move WHERE product_id = :p").param("p", product).query(Long.class).single();
    }

    @Test
    void mergeMovesEveryReferenceAndKeepsLocks() throws Exception {
        Place p = place();
        long main = product("DP2 Sitramon tab. №10");
        long dup = product("DP2 Sitramon tabletka №10");
        stock(p, main, 800);
        stock(p, dup, 440);
        long receipt = postedReceipt(p, dup);
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Tashkent")).minusDays(3);
        jdbc.sql("""
                INSERT INTO product_daily_sales (product_id, branch_id, day, sold, returned, closing_stock) VALUES
                    (:m, :b, :d, 5, 1, 800), (:x, :b, :d, 3, 0, 440), (:x, :b, :d2, 2, 0, NULL)""")
                .param("m", main).param("x", dup).param("b", p.branchId()).param("d", Date.valueOf(day)).param("d2", Date.valueOf(day.minusDays(1)))
                .update();
        jdbc.sql("INSERT INTO product_location (product_id, warehouse_id, location) VALUES (:m, :w, 'A-1'), (:x, :w, 'B-2')")
                .param("m", main).param("x", dup).param("w", p.warehouseId()).update();
        Cookie admin = loginAs("ADMIN", null);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());

        mvc.perform(get("/api/products/merge/preview").param("mainId", "" + main).param("mergedIds", "" + dup).cookie(manager))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/products/merge/preview").param("mainId", "" + main).param("mergedIds", "" + dup).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stock").value(1240))
                .andExpect(jsonPath("$.receiptLines").value(1))
                .andExpect(jsonPath("$.merged[0].stock").value(440))
                .andExpect(jsonPath("$.conflicts.length()").value(0));
        mvc.perform(post("/api/products/merge").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mainId\":" + main + ",\"mergedIds\":[" + main + "]}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/products/merge").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mainId\":" + main + ",\"mergedIds\":[" + dup + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mainId").value(main));

        // Sxemadagi BARCHA FK — eski id ga hech narsa qolmadi
        var refs = merge.references();
        assertThat(refs).hasSizeGreaterThanOrEqualTo(27);
        for (var fk : refs) {
            assertThat(count(fk.table(), fk.column(), dup)).as(fk.table() + "." + fk.column()).isZero();
        }
        // Qoldiq va jurnal yigʻindisi saqlandi
        assertThat(balance(main)).isEqualTo(1240);
        assertThat(journal(main)).isEqualTo(1240);
        // Kunlik yigʻma qoʻshildi; joylashuv — asosiy kartaniki qoldi; shtrix-kodlar asosiy kartada
        assertThat(jdbc.sql("SELECT sold || '/' || returned || '/' || closing_stock FROM product_daily_sales WHERE product_id = :m AND day = :d")
                .param("m", main).param("d", Date.valueOf(day)).query(String.class).single()).isEqualTo("8/1/1240");
        assertThat(jdbc.sql("SELECT sold FROM product_daily_sales WHERE product_id = :m AND day = :d").param("m", main)
                .param("d", Date.valueOf(day.minusDays(1))).query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT location FROM product_location WHERE product_id = :m").param("m", main).query(String.class).list())
                .containsExactly("A-1");
        assertThat(count("product_barcode", "product_id", main)).isEqualTo(2);
        // Arxiv karta
        assertThat(jdbc.sql("SELECT (NOT active AND merged_into = :m)::text FROM product WHERE id = :x").param("m", main).param("x", dup)
                .query(String.class).single()).isEqualTo("true");
        // Tasdiqlangan hujjat qulfi buzilmagan: hujjat bor, oʻzgartirib boʻlmaydi
        assertThat(jdbc.sql("SELECT status FROM receipt WHERE id = :r").param("r", receipt).query(String.class).single()).isEqualTo("POSTED");
        assertThat(count("receipt_line", "product_id", main)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("UPDATE receipt_line SET qty = 1 WHERE receipt_id = :r").param("r", receipt).update())
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE stock_move SET qty = qty WHERE product_id = :m").param("m", main).update())
                .isNotNull();
        // Arxiv kartaga yangi harakat yozilmaydi
        assertThatThrownBy(() -> stock(p, dup, 1)).hasMessageContaining("birlashtirilgan");
        // Qayta birlashtirish — 409; audit
        mvc.perform(post("/api/products/merge").with(csrf()).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mainId\":" + main + ",\"mergedIds\":[" + dup + "]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("product.alreadyMerged"));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'product.merge' AND entity_id = :m").param("m", String.valueOf(main))
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void sameDocumentConflictBlocksMerge() throws Exception {
        Place p = place();
        long a = product("DP2 Analgin");
        long b = product("DP2 Analgin 50%");
        long c = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L))).param("n", "Dorixona " + uid())
                .query(Long.class).single();
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total,
                                         created_by)
                VALUES (:n, :b, :w, :c, current_date, 'DELIVERY', 'CASH', 'DRAFT', 0, :e) RETURNING id""")
                .param("n", "BY-DP-" + uid()).param("b", p.branchId()).param("w", p.warehouseId()).param("c", c).param("e", employee())
                .query(Long.class).single();
        jdbc.sql("INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price) VALUES (:o, 1, :a, 1, 10), (:o, 2, :b, 1, 10)")
                .param("o", o).param("a", a).param("b", b).update();
        Cookie director = loginAs("DIRECTOR", null);
        mvc.perform(get("/api/products/merge/preview").param("mainId", "" + a).param("mergedIds", "" + b).cookie(director))
                .andExpect(jsonPath("$.conflicts.length()").value(1))
                .andExpect(jsonPath("$.conflicts[0].table").value("sales_order"));
        mvc.perform(post("/api/products/merge").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mainId\":" + a + ",\"mergedIds\":[" + b + "]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("product.mergeConflict"));
        assertThat(count("sales_order_line", "product_id", b)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT merged_into IS NULL FROM product WHERE id = :b").param("b", b).query(Boolean.class).single()).isTrue();
    }

    /** Parallel ombor harakatlari (chiqim) birlashtirish bilan bir vaqtda: qoldiq = jurnal, eski id ga harakat qolmaydi. */
    @Test
    void concurrentStockMovesDuringMerge() throws Exception {
        Place p = place();
        long main = product("DP2 Paratsetamol");
        long dup = product("DP2 Paratsetamol 500");
        stock(p, main, 100);
        long dupBatch = stock(p, dup, 500)[0];
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger ok = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> mover = pool.submit(() -> {
                while (!stop.get()) {
                    try {
                        tx.executeWithoutResult(s -> ledger.post(new DocRef("TST", dup, "TST-DP-" + uid()), List.of(Move.out(p.main(), dupBatch, 1))));
                        ok.incrementAndGet();
                    } catch (RuntimeException e) {
                        // birlashtirilgandan keyin — rad etiladi (kutilgan)
                    }
                }
            });
            Thread.sleep(150);
            merge.merge(main, List.of(dup));
            Thread.sleep(150);
            stop.set(true);
            mover.get();
        } finally {
            pool.shutdownNow();
        }
        assertThat(ok.get()).isPositive();
        for (var fk : merge.references()) {
            assertThat(count(fk.table(), fk.column(), dup)).as(fk.table()).isZero();
        }
        assertThat(balance(main)).isEqualTo(journal(main));
        assertThat(balance(main)).isEqualTo(600L - ok.get());
        assertThat(jdbc.sql("SELECT count(*) FROM stock_balance WHERE qty < 0").query(Long.class).single()).isZero();
    }
}
