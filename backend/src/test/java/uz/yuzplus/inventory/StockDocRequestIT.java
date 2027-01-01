package uz.yuzplus.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.shared.money.Money;

/**
 * Takroriy yuborishdan himoya — ombor hujjatlari (HC, ZK, OK, FS): bir kalit bilan ketma-ket va parallel soʻrov — bitta hujjat, qoldiq
 * va jurnal bir marta; mazmun (miqdor, izoh, zona) boshqa — 409; begona xodim — 409; kalitsiz — avvalgidek.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class StockDocRequestIT {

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

    private record Place(long branchId, long main, long safe, long secondWarehouse) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Takror ombor ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(600_000_000L, 600_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "TK ombor " + code, null, Set.of(ZoneType.SAFE)));
        Warehouses.Warehouse w2 = tx.execute(s -> warehouses.create(b, "TK ombor 2 " + code, null, Set.of()));
        return new Place(b, zone(w, ZoneType.MAIN), zone(w, ZoneType.SAFE), w2.id());
    }

    private static long zone(Warehouses.Warehouse w, ZoneType t) {
        return w.zones().stream().filter(z -> z.type() == t).findFirst().orElseThrow().id();
    }

    private long stocked(long zone, int qty) {
        long p = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text)
                SELECT :c, 'Takror dori', id, 'takror dori' FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", UniqueCodes.productCode())
                .query(Long.class)
                .single();
        long b = tx.execute(s -> ledger.createBatch(p, "TK-" + UniqueCodes.hex(6), null, LocalDate.of(2029, 1, 1), Money.of("1000.00"), false,
                "BQ", null));
        tx.executeWithoutResult(s -> ledger.post(new DocRef("BQ", 1, "BQ-TKT-000001"), List.of(Move.in(zone, b, qty))));
        return b;
    }

    private Cookie loginAs(String role, long branchId) throws Exception {
        String login = "ts" + UniqueCodes.hex(8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :b, :hash, false FROM role WHERE code = :role""")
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

    private ResultActions send(String url, Cookie session, String body) throws Exception {
        return mvc.perform(post(url).with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private static long id(MvcResult r) throws Exception {
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    /** {@code head} — hujjat turiga xos maydonlar (zonalar, sabab). */
    private static String doc(String head, String note, long batch, int qty, String key) {
        return "{" + head + ",\"note\":\"" + note + "\",\"lines\":[{\"batchId\":" + batch + ",\"qty\":" + qty + "}]"
                + (key == null ? "" : ",\"clientRequestId\":\"" + key + "\"") + "}";
    }

    private long count(String table, String key) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE client_request_id = CAST(:k AS uuid)").param("k", key).query(Long.class).single();
    }

    private long moves(String type, long id) {
        return jdbc.sql("SELECT count(*) FROM stock_move WHERE doc_type = :t AND doc_id = :i").param("t", type).param("i", id)
                .query(Long.class).single();
    }

    private void changed(String url, Cookie who, String body, long id) throws Exception {
        send(url, who, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.changed"))
                .andExpect(jsonPath("$.ref.id").value((int) id));
    }

    /** Bir kalitli 4 ta parallel soʻrov: hammasi 201 va bitta id. */
    private long parallel(String url, Cookie who, String body) throws Exception {
        ExecutorService pool = uz.yuzplus.TestTenants.pool(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MvcResult>> results = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return send(url, who, body).andReturn();
            }));
        }
        go.countDown();
        Set<Long> ids = new HashSet<>();
        for (Future<MvcResult> f : results) {
            MvcResult r = f.get(60, TimeUnit.SECONDS);
            assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(201);
            ids.add(id(r));
        }
        pool.shutdown();
        assertThat(ids).hasSize(1);
        return ids.iterator().next();
    }

    @Test
    void writeOffRetriedAfterLostResponseLeavesStockOnce() throws Exception {
        Place p = place();
        long b = stocked(p.main(), 10);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        String url = "/api/write-offs";
        String head = "\"zoneId\":" + p.main() + ",\"reason\":\"DAMAGED\",\"actNo\":\"A-1\",\"commission\":\"\"";
        String key = key();

        // Qoldiq 10, chiqarish 7: takror qoldiqqa (3) yetmasa ham rad etilmaydi — oʻsha hujjat qaytadi
        long id = id(send(url, manager, doc(head, "", b, 7, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("POSTED")).andReturn());
        send(url, manager, doc(head, "", b, 7, key)).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) id));
        assertThat(ledger.balance(p.main(), b)).isEqualTo(3);
        assertThat(moves("HC", id)).isEqualTo(1);
        assertThat(count("write_off", key)).isEqualTo(1);

        changed(url, manager, doc(head, "", b, 2, key), id);
        changed(url, manager, doc(head, "Singan", b, 7, key), id);
        changed(url, manager, doc(head.replace("DAMAGED", "EXPIRED"), "", b, 7, key), id);
        changed(url, manager, doc(head.replace("A-1", "A-2"), "", b, 7, key), id);
        changed(url, manager, doc(head.replace("A-1", ""), "", b, 7, key), id);
        changed(url, manager, doc(head.replace("\"commission\":\"\"", "\"commission\":\"Karimov\""), "", b, 7, key), id);
        send(url, loginAs("BRANCH_MANAGER", p.branchId()), doc(head, "", b, 7, key)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));
        // Boshqa filial xodimi — filial tekshiruvi kalitdan oldin
        send(url, loginAs("BRANCH_MANAGER", place().branchId()), doc(head, "", b, 7, key)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("stock.zoneUnknown"));
        assertThat(ledger.balance(p.main(), b)).isEqualTo(3);

        String key2 = key();
        long par = parallel(url, manager, doc(head, "", b, 1, key2));
        assertThat(moves("HC", par)).isEqualTo(1);
        assertThat(ledger.balance(p.main(), b)).isEqualTo(2);

        // Kalitsiz (eski mijoz) — har soʻrov yangi hujjat
        long first = id(send(url, manager, doc(head, "", b, 1, null)).andExpect(status().isCreated()).andReturn());
        assertThat(id(send(url, manager, doc(head, "", b, 1, null)).andExpect(status().isCreated()).andReturn())).isNotEqualTo(first);
        assertThat(ledger.balance(p.main(), b)).isZero();
    }

    @Test
    void zoneTransferRetriedAfterLostResponseMovesStockOnce() throws Exception {
        Place p = place();
        long b = stocked(p.main(), 10);
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        String url = "/api/zone-transfers";
        String head = "\"fromZoneId\":" + p.main() + ",\"toZoneId\":" + p.safe();
        String key = key();

        long id = id(send(url, keeper, doc(head, "", b, 6, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("POSTED")).andReturn());
        send(url, keeper, doc(head, "", b, 6, key)).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) id));
        assertThat(ledger.balance(p.main(), b)).isEqualTo(4);
        assertThat(ledger.balance(p.safe(), b)).isEqualTo(6);
        assertThat(moves("ZK", id)).isEqualTo(2);
        changed(url, keeper, doc(head, "", b, 1, key), id);
        send(url, loginAs("WAREHOUSE_MANAGER", p.branchId()), doc(head, "", b, 6, key)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));

        long par = parallel(url, keeper, doc(head, "", b, 1, key()));
        assertThat(moves("ZK", par)).isEqualTo(2);
        assertThat(ledger.balance(p.main(), b)).isEqualTo(3);

        // Qoralama: takror — oʻsha; qoralama kaliti bilan darhol koʻchirish «koʻchirildi» deb qaytmaydi
        String draftKey = key();
        long draft = id(send(url + "/drafts", keeper, doc(head, "", b, 2, draftKey)).andExpect(status().isCreated()).andReturn());
        send(url + "/drafts", keeper, doc(head, "", b, 2, draftKey)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) draft));
        changed(url + "/drafts", keeper, doc(head, "Izoh", b, 2, draftKey), draft);
        changed(url, keeper, doc(head, "", b, 2, draftKey), draft);
        assertThat(count("zone_transfer", draftKey)).isEqualTo(1);
        parallel(url + "/drafts", keeper, doc(head, "", b, 2, key()));
        editedElsewhere(url, "/drafts", "/submit", "zone_transfer", "zone_transfer_line WHERE transfer_id", head, b, keeper,
                loginAs("WAREHOUSE_MANAGER", p.branchId()));
        // Faqat oʻz versiyasi bilan koʻchirilgan qoralama (2 dona) chiqdi
        assertThat(ledger.balance(p.main(), b)).isEqualTo(1);
    }

    @Test
    void warehouseTransferDraftRetriedIsCreatedAndSentOnce() throws Exception {
        Place p = place();
        long b = stocked(p.main(), 10);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        draftOnce("/api/warehouse-transfers", "warehouse_transfer", "OK", p, p.secondWarehouse(), b, manager);
    }

    @Test
    void branchSaleDraftRetriedIsCreatedAndSentOnce() throws Exception {
        Place p = place();
        long b = stocked(p.main(), 10);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        draftOnce("/api/branch-sales", "branch_sale", "FS", p, place().secondWarehouse(), b, manager);
    }

    private void draftOnce(String url, String table, String type, Place p, long target, long b, Cookie manager) throws Exception {
        String head = "\"fromZoneId\":" + p.main() + ",\"toWarehouseId\":" + target;
        String key = key();
        long id = id(send(url, manager, doc(head, "", b, 6, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT")).andReturn());
        send(url, manager, doc(head, "", b, 6, key)).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value((int) id));
        assertThat(count(table, key)).isEqualTo(1);
        changed(url, manager, doc(head, "", b, 5, key), id);
        changed(url, manager, doc(head, "Izoh", b, 6, key), id);
        send(url, loginAs("BRANCH_MANAGER", p.branchId()), doc(head, "", b, 6, key)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("request.keyReused"));

        send(url + "/" + id + "/send", manager, "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_TRANSIT"));
        // Joʻnatilgandan keyin ham takror yaratish — oʻsha hujjat (qoldiq 4 < 6, rad etilmaydi), yangisi emas
        send(url, manager, doc(head, "", b, 6, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value((int) id))
                .andExpect(jsonPath("$.status").value("IN_TRANSIT"));
        assertThat(ledger.balance(p.main(), b)).isEqualTo(4);
        assertThat(moves(type, id)).isEqualTo(1);

        String key2 = key();
        parallel(url, manager, doc(head, "", b, 1, key2));
        assertThat(count(table, key2)).isEqualTo(1);
        editedElsewhere(url, "", "/send", table, table + "_line WHERE " + ("branch_sale".equals(table) ? "sale_id" : "transfer_id"), head, b, manager,
                loginAs("BRANCH_MANAGER", p.branchId()));
        // Joʻnatilgan hujjat — tahrir 409, frontend uchun ref bilan
        edit(url, id, manager, doc(head, "", b, 1, null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("transfer.ok.badStatus"))
                .andExpect(jsonPath("$.ref.id").value((int) id));
    }

    private ResultActions edit(String url, long id, Cookie who, String body) throws Exception {
        return mvc.perform(put(url + "/" + id).with(csrf()).cookie(who).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String versioned(String body, long version) {
        return body.substring(0, body.length() - 1) + ",\"expectedVersion\":" + version + "}";
    }

    /** Yaratish (javobi yoʻqolgan) → boshqa xodim tahriri → eski kalitli POST va eski versiyali PUT — 409, hamkasb qatorlari joyida. */
    private void editedElsewhere(String url, String create, String post, String table, String lines, String head, long b, Cookie who,
            Cookie colleague)
            throws Exception {
        String key = key();
        long id = id(send(url + create, who, doc(head, "", b, 1, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(0)).andReturn());
        // Oʻz versiyasi bilan — saqlanadi, javobda yangisi; versiyasiz (eski mijoz) — avvalgidek
        edit(url, id, who, versioned(doc(head, "", b, 2, null), 0)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        // PUT javobi yoʻqolgan: oʻsha mazmun eski versiya bilan — 200, oʻzgarishsiz; keyingi tahrir javobdagi versiya bilan oʻtadi
        edit(url, id, who, versioned(doc(head, "", b, 2, null), 0)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        // Mazmun boshqa (miqdor, izoh) — eski versiya bilan 409
        for (String other : List.of(doc(head, "", b, 1, null), doc(head, "Izoh", b, 2, null))) {
            edit(url, id, who, versioned(other, 0)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("draft.changedElsewhere"));
        }
        edit(url, id, colleague, doc(head, "Hamkasb", b, 3, null)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));

        changed(url + create, who, doc(head, "", b, 1, key), id);
        edit(url, id, who, versioned(doc(head, "", b, 1, key), 1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("draft.changedElsewhere"))
                .andExpect(jsonPath("$.ref.id").value((int) id));
        assertThat(jdbc.sql("SELECT sum(qty) FROM " + lines + " = :id").param("id", id).query(Long.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("SELECT note FROM " + table + " WHERE id = :id").param("id", id).query(String.class).single()).isEqualTo("Hamkasb");
        // Hujjatni qayta ochgan xodim ketma-ket tahrirlaydi
        edit(url, id, who, versioned(doc(head, "", b, 1, null), 2)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3));
        edit(url, id, who, versioned(doc(head, "", b, 2, null), 3)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(4));
        // Joʻnatish/koʻchirish ham koʻrilgan versiya bilan: hamkasb orada oʻzgartirgan (eski versiya) — 409, qoralama joyida
        send(url + "/" + id + post + "?expectedVersion=3", who, "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("draft.changedBeforeSend"))
                .andExpect(jsonPath("$.ref.id").value((int) id));
        assertThat(jdbc.sql("SELECT status FROM " + table + " WHERE id = :id").param("id", id).query(String.class).single()).isEqualTo("DRAFT");
        send(url + "/" + id + post + "?expectedVersion=4", who, "{}").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT status FROM " + table + " WHERE id = :id").param("id", id).query(String.class).single())
                .isNotEqualTo("DRAFT");
    }
}
