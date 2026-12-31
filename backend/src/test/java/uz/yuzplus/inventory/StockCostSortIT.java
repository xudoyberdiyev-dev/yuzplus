package uz.yuzplus.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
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
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.shared.money.Money;

/** Qoldiqlar: tannarx boʻyicha tartib faqat {@code prices.cost} ruxsati bilan; ruxsatsizga — standart tartib (mahsulot va partiya). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class StockCostSortIT {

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
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Tartib sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(600_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private void stocked(long zone, String name, String cost) {
        long p = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit ORDER BY id LIMIT 1 RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name)
                .query(Long.class)
                .single();
        long b = tx.execute(s -> ledger.createBatch(p, "TS-" + UUID.randomUUID().toString().substring(0, 6), LocalDate.of(2026, 1, 1),
                LocalDate.of(2028, 6, 1), Money.of(cost), false, "BQ", null));
        tx.executeWithoutResult(s -> ledger.post(new DocRef("BQ", 1, "BQ-TST-000001"), List.of(Move.in(zone, b, 7))));
    }

    private Cookie loginWith(long branchId, String... permissions) throws Exception {
        String code = "TS_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        long role = jdbc.sql("INSERT INTO role (code, name, system) VALUES (:c, :c, false) RETURNING id").param("c", code)
                .query(Long.class).single();
        for (String p : permissions) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, :p)").param("r", role).param("p", p).update();
        }
        String login = "ts" + UUID.randomUUID().toString().substring(0, 8);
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

    private List<String> names(Cookie who, String url, String field, long branch, String q, String sort) throws Exception {
        var req = get(url).param("branchId", String.valueOf(branch)).param("q", q).cookie(who);
        if (sort != null) {
            req.param("sort", sort).param("desc", "true");
        }
        String json = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.items[*]." + field);
    }

    @Test
    void costSortOnlyWithCostPermission() throws Exception {
        long br = branch();
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(br, "TS ombor " + UUID.randomUUID().toString().substring(0, 4), null, Set.of()));
        long zone = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        String tag = "qatorlar" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        // Nom tartibi: alfa, beta, gamma; tannarx jami (kamayish): beta, gamma, alfa
        stocked(zone, tag + " alfa", "1.00");
        stocked(zone, tag + " beta", "1000.00");
        stocked(zone, tag + " gamma", "10.00");
        Cookie plain = loginWith(br, "stock.view");
        Cookie costly = loginWith(br, "stock.view", "prices.cost");

        for (String[] ep : new String[][] {{"/api/stock/products", "name"}, {"/api/stock/batches", "productName"}}) {
            List<String> standard = names(plain, ep[0], ep[1], br, tag, null);
            assertThat(standard).containsExactly(tag + " alfa", tag + " beta", tag + " gamma");
            // Ruxsat bilan — tannarx boʻyicha
            assertThat(names(costly, ep[0], ep[1], br, tag, "COST_SUM")).containsExactly(tag + " beta", tag + " gamma", tag + " alfa");
            // Ruxsatsiz — standart tartib bilan bir xil
            assertThat(names(plain, ep[0], ep[1], br, tag, "COST_SUM")).isEqualTo(standard);
        }
    }
}
