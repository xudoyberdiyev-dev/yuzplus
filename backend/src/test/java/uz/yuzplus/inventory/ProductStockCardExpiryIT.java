package uz.yuzplus.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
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
import uz.yuzplus.inventory.Warehouses.Zone;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.UniqueCodes;

/**
 * Mahsulot kartochkasi «mavjud»: muddati o'tgan partiya (Toshkent kuni bo'yicha {@code expiry_date < bugun}) sanalmaydi — qatorda 0,
 * filial jamida ham yo'q; bugun tugaydigan partiya hali mavjud. Natija {@code /api/stock/products} (StockOverview) bilan bir xil.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProductStockCardExpiryIT {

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

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Tartib sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long batch(long product, LocalDate expiry) {
        return tx.execute(s -> ledger.createBatch(product, "PK-" + UniqueCodes.hex(6), LocalDate.of(2026, 1, 1), expiry, Money.of("5.00"),
                false, "BQ", null));
    }

    private void in(long zone, long batch, int qty) {
        tx.executeWithoutResult(s -> ledger.post(new DocRef("BQ", 1, "BQ-TST-000001"), List.of(Move.in(zone, batch, qty))));
    }

    private void reserve(long zone, long batch, long product, long warehouse, int qty) {
        jdbc.sql("""
                INSERT INTO stock_reservation (doc_type, doc_id, doc_line_id, doc_number, zone_id, batch_id, product_id, warehouse_id, qty)
                VALUES ('BY', 1, 1, 'BY-TST-000001', :z, :b, :p, :w, :q)""")
                .param("z", zone).param("b", batch).param("p", product).param("w", warehouse).param("q", qty).update();
    }

    private Cookie loginWith(long branchId, String... permissions) throws Exception {
        String code = "TS_" + UniqueCodes.hex(8).toUpperCase();
        long role = jdbc.sql("INSERT INTO role (code, name, system) VALUES (:c, :c, false) RETURNING id").param("c", code)
                .query(Long.class).single();
        for (String p : permissions) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :p)").param("r", role).param("p", p).update();
        }
        String login = "ts" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                VALUES (:login, 'Sinov', :r, :b, :hash, false)""")
                .param("login", login).param("r", role).param("b", branchId).param("hash", encoder.encode(PASSWORD))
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

    private String card(Cookie who, long product, long branch) throws Exception {
        return mvc.perform(get("/api/stock/product-card/" + product).param("branchId", String.valueOf(branch)).cookie(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private int overviewAvailable(Cookie who, long branch, String q) throws Exception {
        String json = mvc.perform(get("/api/stock/products").param("branchId", String.valueOf(branch)).param("q", q).cookie(who))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Integer> a = JsonPath.read(json, "$.items[*].available");
        assertThat(a).hasSize(1);
        return a.get(0);
    }

    private static int lineAvailable(String json, long batch, String zoneType) {
        List<Integer> a = JsonPath.read(json, "$.lines[?(@.batchId == " + batch + " && @.zoneType == '" + zoneType + "')].available");
        assertThat(a).hasSize(1);
        return a.get(0);
    }

    @Test
    void expiredBatchIsNotAvailableAndTodayIsBoundary() throws Exception {
        long br = branch();
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(br, "PK ombor " + UniqueCodes.hex(4), null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().map(Zone::id).orElseThrow();
        long quarantine = w.zones().stream().filter(z -> z.type() == ZoneType.QUARANTINE).findFirst().map(Zone::id).orElseThrow();
        String name = "kartamavjud" + UniqueCodes.nextInt(100_000, 999_999);
        long p = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit ORDER BY id LIMIT 1 RETURNING id""")
                .param("c", UniqueCodes.productCode()).param("n", name).query(Long.class).single();
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tashkent"));
        long b10 = batch(p, LocalDate.of(2028, 6, 1));
        long b6 = batch(p, LocalDate.of(2028, 9, 1));
        long b3 = batch(p, LocalDate.of(2028, 3, 1));
        long bExp = batch(p, today.minusDays(10));
        in(main, b10, 10);
        in(main, b6, 6);
        in(quarantine, b3, 3);
        in(main, bExp, 4);
        Cookie who = loginWith(br, "stock.view");

        // 10 + 6 (Asosiy) = 16; Karantin (3) va muddati o'tgan (4) — mavjud emas
        String json = card(who, p, br);
        assertThat((Integer) JsonPath.read(json, "$.total")).isEqualTo(23);
        assertThat((Integer) JsonPath.read(json, "$.available")).isEqualTo(16);
        assertThat(lineAvailable(json, bExp, "MAIN")).isZero();
        assertThat(lineAvailable(json, b3, "QUARANTINE")).isZero();
        assertThat(lineAvailable(json, b10, "MAIN")).isEqualTo(10);
        assertThat(overviewAvailable(who, br, name)).isEqualTo(16);

        // Zahiradan keyin: 16 - 11 = 5
        reserve(main, b10, p, w.id(), 5);
        reserve(main, b6, p, w.id(), 6);
        json = card(who, p, br);
        assertThat((Integer) JsonPath.read(json, "$.reserved")).isEqualTo(11);
        assertThat((Integer) JsonPath.read(json, "$.available")).isEqualTo(5);
        assertThat(overviewAvailable(who, br, name)).isEqualTo(5);

        // Chegara: bugun tugaydigan partiya hali mavjud (StockOverview bilan bir xil), kecha tugagani — yo'q
        long bToday = batch(p, today);
        long bYesterday = batch(p, today.minusDays(1));
        in(main, bToday, 2);
        in(main, bYesterday, 7);
        json = card(who, p, br);
        assertThat(lineAvailable(json, bToday, "MAIN")).isEqualTo(2);
        assertThat(lineAvailable(json, bYesterday, "MAIN")).isZero();
        assertThat((Integer) JsonPath.read(json, "$.available")).isEqualTo(7);
        assertThat(overviewAvailable(who, br, name)).isEqualTo(7);
    }
}
