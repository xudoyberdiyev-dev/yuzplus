package uz.yuzplus.inventory.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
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
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.UniqueCodes;

/** BQ: qoralama qoldiqqa ta'sir qilmaydi → o'tkazish (partiya + jurnal + qoldiq) → o'zgarmaydi → bekor qilish qoidalari; import. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OpeningBalanceIT {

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

    private record Place(long branchId, long warehouseId, long main, long quarantine, long safe) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        String code = UniqueCodes.letters(3);
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'BQ sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "BQ ombor " + code, null, Set.of(ZoneType.SAFE)));
        return new Place(b, w.id(), zone(w, ZoneType.MAIN), zone(w, ZoneType.QUARANTINE), zone(w, ZoneType.SAFE));
    }

    private static long zone(Warehouses.Warehouse w, ZoneType t) {
        return w.zones().stream().filter(z -> z.type() == t).findFirst().orElseThrow().id();
    }

    private record Product(long id, String code) {}

    private Product product(String name, boolean controlled) {
        String code = String.valueOf(UniqueCodes.nextInt(10_000_000, 10_000_000 + 89_999_999));
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text, controlled)
                SELECT :c, :n, id, lower(:n), :ctl FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", code)
                .param("n", name)
                .param("ctl", controlled)
                .query(Long.class)
                .single();
        return new Product(id, code);
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "bq" + UniqueCodes.hex(8);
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

    private ResultActions send(MockHttpServletRequestBuilder b, Cookie session, String body) throws Exception {
        return mvc.perform(b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private static long id(MvcResult r) throws Exception {
        return Long.parseLong(r.getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*", "$1"));
    }

    private static String today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent")).toString();
    }

    private static String line(long product, long zone, String batch, String expiry, String cost, boolean bonus, int qty) {
        return "{\"productId\":" + product + ",\"zoneId\":" + zone + ",\"batchNumber\":\"" + batch + "\",\"producedOn\":null,\"expiryDate\":\""
                + expiry + "\",\"cost\":\"" + cost + "\",\"bonus\":" + bonus + ",\"qty\":" + qty + "}";
    }

    private static String doc(Place p, String... lines) {
        return "{\"branchId\":" + p.branchId() + ",\"warehouseId\":" + p.warehouseId() + ",\"cutoffDate\":\"" + today()
                + "\",\"note\":\"SmartUp dan\",\"lines\":[" + String.join(",", lines) + "]}";
    }

    private long stock(long zone, long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE zone_id = :z AND product_id = :p")
                .param("z", zone)
                .param("p", product)
                .query(Long.class)
                .single();
    }

    @Test
    void draftThenPostCreatesBatchesAndStock() throws Exception {
        Place p = place();
        Product a = product("BQ Paracetamol", false);
        Product c = product("BQ Tramadol", true);
        Cookie admin = loginAs("ADMIN", null);

        MvcResult created = send(post("/api/opening-balances"), admin, doc(p,
                        line(a.id(), p.main(), "PR-1", "2028-05-31", "12500.50", false, 100),
                        line(a.id(), p.quarantine(), "pr-1", "2028-05-31", "12500.50", false, 5),
                        line(a.id(), p.main(), "PR-1", "2028-05-31", "999", true, 10),
                        line(c.id(), p.safe(), "TR-9", "2020-01-31", "40000", false, 3)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(matchesPattern("^BQ-[A-Z]{3}-\\d{6}$")))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.lines", hasSize(4)))
                .andExpect(jsonPath("$.lines[2].cost").value("0.00"))
                .andExpect(jsonPath("$.totalQty").value(118))
                .andExpect(jsonPath("$.totalCost").value("1432552.50"))
                .andExpect(jsonPath("$.expiredLines").value(1))
                .andReturn();
        long doc = id(created);
        // Qoralama qoldiqqa ta'sir qilmaydi (SPEC 6-2)
        assertThat(stock(p.main(), a.id())).isZero();

        send(post("/api/opening-balances/" + doc + "/post"), admin, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.postedBy").value("Sinov"))
                .andExpect(jsonPath("$.lines[0].batchId").isNumber());
        assertThat(stock(p.main(), a.id())).isEqualTo(110);
        assertThat(stock(p.quarantine(), a.id())).isEqualTo(5);
        assertThat(stock(p.safe(), c.id())).isEqualTo(3);
        // Bir partiya ikki zonada — bitta partiya yozuvi; bonus — alohida «-B», tannarx 0
        List<String> batches = jdbc.sql("SELECT number || '|' || cost || '|' || source_type FROM batch WHERE product_id = :p ORDER BY id")
                .param("p", a.id())
                .query(String.class)
                .list();
        assertThat(batches).containsExactly("PR-1|12500.50|BQ", "PR-1-B|0.00|BQ");
        long journal = jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_move WHERE doc_type = 'BQ' AND doc_id = :d AND batch_id IN (SELECT batch_id FROM opening_balance_line WHERE opening_id = :d)").param("d", doc).query(Long.class).single();
        assertThat(journal).isEqualTo(118);

        // O'tkazilgan hujjat o'zgarmaydi — API va baza darajasida
        send(put("/api/opening-balances/" + doc), admin, doc(p, line(a.id(), p.main(), "PR-1", "2028-05-31", "1", false, 1)))
                .andExpect(status().isConflict());
        send(post("/api/opening-balances/" + doc + "/post"), admin, "").andExpect(status().isConflict());
        assertThatThrownBy(() -> jdbc.sql("UPDATE opening_balance_line SET qty = 1 WHERE opening_id = :d").param("d", doc).update())
                .hasMessageContaining("faqat qoralamada");
        assertThatThrownBy(() -> jdbc.sql("UPDATE opening_balance SET cutoff_date = cutoff_date - 1 WHERE id = :d").param("d", doc).update())
                .hasMessageContaining("faqat bekor qilish");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM opening_balance WHERE id = :d").param("d", doc).update())
                .hasMessageContaining("o'chirilmaydi");

        // Qoldig'i bor omborni nofaol qilib bo'lmaydi
        assertThatThrownBy(() -> tx.execute(s -> warehouses.setActive(p.warehouseId(), false, "sinov")))
                .isInstanceOf(YuzplusException.class)
                .hasFieldOrPropertyWithValue("code", "warehouse.hasStock");

        mvc.perform(get("/api/opening-balances").param("branchId", String.valueOf(p.branchId())).cookie(admin))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].lines").value(4))
                .andExpect(jsonPath("$.items[0].totalQty").value(118));
    }

    /** V5-3 (K2): «Yakunlash» — faqat Direktor; qoralama boʻlsa yoʻq; keyin API (409) va bazada (trigger) oʻzgartirish taqiqlanadi. */
    @Test
    void lockFreezesOpeningBalancePerBranch() throws Exception {
        Place p = place();
        Place other = place();
        Product a = product("BQ Sitramon", false);
        Cookie director = loginAs("DIRECTOR", p.branchId());
        Cookie admin = loginAs("ADMIN", null);
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());

        long draft = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "S-1", "2028-05-31", "100", false, 10)))
                .andExpect(status().isCreated()).andReturn());
        mvc.perform(get("/api/opening-lock").param("branchId", "" + p.branchId()).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(false))
                .andExpect(jsonPath("$.drafts").value(1));
        // Faqat Direktor (opening.lock); qoralama bor — yakunlanmaydi
        send(post("/api/opening-lock"), admin, "{\"branchId\":" + p.branchId() + "}").andExpect(status().isForbidden());
        send(post("/api/opening-lock"), manager, "{\"branchId\":" + p.branchId() + "}").andExpect(status().isForbidden());
        send(post("/api/opening-lock"), director, "{\"branchId\":" + p.branchId() + "}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.lockHasDrafts"));
        send(post("/api/opening-balances/" + draft + "/post"), admin, "").andExpect(status().isOk());
        send(post("/api/opening-lock"), director, "{\"branchId\":" + p.branchId() + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(true))
                .andExpect(jsonPath("$.lockedBy").value("Sinov"))
                .andExpect(jsonPath("$.lockedAt").isNotEmpty());
        send(post("/api/opening-lock"), director, "{\"branchId\":" + p.branchId() + "}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.locked"));

        // API: yangi hujjat ham, oʻtkazilganni bekor qilish ham — 409
        send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "S-2", "2028-05-31", "100", false, 1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.locked"));
        send(post("/api/opening-balances/" + draft + "/cancel"), director, "{\"reason\":\"Xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.locked"));
        // Baza: trigger (qatorlar, hujjat, qulfni oʻchirish)
        // Oʻtkazilganni SQL bilan bekor qilish (oddiy qulf ruxsat beradi) — yakunlash triggeri taqiqlaydi
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE opening_balance SET status = 'CANCELLED', cancelled_by = created_by, cancelled_at = now(), cancel_reason = 'x'
                WHERE id = :d""").param("d", draft).update())
                .hasMessageContaining("yakunlangan");
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO opening_balance (number, branch_id, warehouse_id, cutoff_date, created_by)
                SELECT 'BQ-T-' || :n, :b, :w, current_date, id FROM employee LIMIT 1""")
                .param("n", UniqueCodes.hex(6)).param("b", p.branchId()).param("w", p.warehouseId()).update())
                .hasMessageContaining("yakunlangan");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM opening_lock WHERE branch_id = :b").param("b", p.branchId()).update())
                .hasMessageContaining("oʻzgartirilmaydi");
        assertThat(stock(p.main(), a.id())).isEqualTo(10);
        // Boshqa filial — qulflanmagan
        send(post("/api/opening-balances"), admin, doc(other, line(a.id(), other.main(), "S-3", "2028-05-31", "100", false, 1)))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/opening-lock").param("branchId", "" + other.branchId()).cookie(manager))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/opening-lock").param("branchId", "" + other.branchId()).cookie(admin))
                .andExpect(jsonPath("$.locked").value(false));
    }

    @Test
    void batchExpiryModuleOffAllowsOpeningWithoutExpiry() throws Exception {
        // KS4: muddat majburiy; «Partiya va muddat» moduli oʻchiq — muddatsiz partiya (9999-12-31)
        Place p = place();
        Product a = product("BQ muddatsiz", false);
        Cookie admin = loginAs("ADMIN", null);
        String noExpiry = line(a.id(), p.main(), "M-0", "x", "100", false, 3).replace("\"expiryDate\":\"x\",", "");
        send(post("/api/opening-balances"), admin, doc(p, noExpiry))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"));
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'mod_batch_expiry'").update();
        try {
            long doc = id(send(post("/api/opening-balances"), admin, doc(p, noExpiry))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.lines[0].expiryDate").value("9999-12-31"))
                    .andExpect(jsonPath("$.expiredLines").value(0))
                    .andReturn());
            send(post("/api/opening-balances/" + doc + "/post"), admin, "").andExpect(status().isOk());
            assertThat(stock(p.main(), a.id())).isEqualTo(3);
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'mod_batch_expiry'").update();
        }
    }

    @Test
    void rulesAreCheckedPerLine() throws Exception {
        Place p = place();
        Place other = place();
        Product a = product("BQ qoida", false);
        Product c = product("BQ nazorat", true);
        Cookie admin = loginAs("ADMIN", null);

        // Nazoratdagi mahsulot Asosiy zonaga — yo'q (faqat Seyf)
        send(post("/api/opening-balances"), admin, doc(p, line(c.id(), p.main(), "N-1", "2028-01-31", "100", false, 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"));
        // Bir partiya — har xil yaroqlilik
        send(post("/api/opening-balances"), admin, doc(p,
                        line(a.id(), p.main(), "X-1", "2028-01-31", "100", false, 1),
                        line(a.id(), p.quarantine(), "X-1", "2029-01-31", "100", false, 1)))
                .andExpect(status().isBadRequest());
        // Takror qator
        send(post("/api/opening-balances"), admin, doc(p,
                        line(a.id(), p.main(), "X-1", "2028-01-31", "100", false, 1),
                        line(a.id(), p.main(), "x-1", "2028-01-31", "100", false, 2)))
                .andExpect(status().isBadRequest());
        // Boshqa ombor zonasi
        send(post("/api/opening-balances"), admin, doc(p, line(a.id(), other.main(), "X-1", "2028-01-31", "100", false, 1)))
                .andExpect(status().isBadRequest());
        // Kelajak sana
        send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "X-1", "2028-01-31", "100", false, 1))
                        .replace(today(), LocalDate.parse(today()).plusDays(1).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.futureDate"));
        // Bo'sh qoralama saqlanadi, lekin o'tkazilmaydi
        long empty = id(send(post("/api/opening-balances"), admin, doc(p)).andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-balances/" + empty + "/post"), admin, "")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.noLines"));
        // O'tkazilmagan qoralama bor omborni nofaol qilib bo'lmaydi
        assertThatThrownBy(() -> tx.execute(s -> warehouses.setActive(p.warehouseId(), false, "sinov")))
                .hasFieldOrPropertyWithValue("code", "warehouse.hasDrafts");
        send(post("/api/opening-balances/" + empty + "/cancel"), admin, "{\"reason\":\"xato\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        tx.execute(s -> warehouses.setActive(p.warehouseId(), false, "sinov"));
    }

    /** Mavjud qator (id bilan), {@code cost} = null — tannarx yuborilmaydi. */
    private static String existing(Long id, long product, long zone, String batch, String cost, int qty) {
        return "{" + (id == null ? "" : "\"id\":" + id + ",") + "\"productId\":" + product + ",\"zoneId\":" + zone + ",\"batchNumber\":\"" + batch
                + "\",\"producedOn\":null,\"expiryDate\":\"2028-05-31\"," + (cost == null ? "" : "\"cost\":\"" + cost + "\",")
                + "\"bonus\":false,\"qty\":" + qty + "}";
    }

    private List<String> costs(long doc) {
        return jdbc.sql("SELECT batch_number || '|' || qty || '|' || cost FROM opening_balance_line WHERE opening_id = :d ORDER BY line_no")
                .param("d", doc).query(String.class).list();
    }

    private List<Long> lineIds(long doc) {
        return jdbc.sql("SELECT id FROM opening_balance_line WHERE opening_id = :d ORDER BY line_no").param("d", doc).query(Long.class).list();
    }

    /** Tannarx ruxsati (prices.cost) yoʻq Ombor mudiri qoralamani qayta saqlasa — tannarx yoʻqolmaydi va javobda koʻrinmaydi. */
    @Test
    void saveWithoutCostPermissionKeepsCosts() throws Exception {
        Place p = place();
        Product a = product("BQ tannarx A", false);
        Product c = product("BQ tannarx C", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        // Yangi hujjat: tannarxni oʻzi kiritadi (hozirgidek); kiritilmasa — rad etiladi
        send(post("/api/opening-balances"), keeper, doc(p, existing(null, a.id(), p.main(), "T-1", null, 1))).andExpect(status().isBadRequest());
        long doc = id(send(post("/api/opening-balances"), keeper, doc(p,
                        existing(null, a.id(), p.main(), "T-1", "8000.15", 3),
                        existing(null, a.id(), p.main(), "T-2", "9000.25", 4),
                        existing(null, c.id(), p.main(), "T-1", "500", 5)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].cost").value(org.hamcrest.Matchers.nullValue()))
                .andReturn());
        List<Long> ids = lineIds(doc);

        // Tartib almashgan, partiya va miqdor oʻzgargan (id boʻyicha), id siz qator (partiya boʻyicha), yangi qator — oʻz tannarxi bilan
        send(put("/api/opening-balances/" + doc), keeper, doc(p,
                        existing(ids.get(1), a.id(), p.main(), "T-9", null, 40),
                        existing(null, c.id(), p.main(), "t-1", null, 5),
                        existing(ids.get(0), a.id(), p.main(), "T-1", null, 3),
                        existing(null, c.id(), p.main(), "T-5", "77.70", 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCost").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.lines[0].cost").value(org.hamcrest.Matchers.nullValue()));
        assertThat(costs(doc)).containsExactly("T-9|40|9000.25", "t-1|5|500.00", "T-1|3|8000.15", "T-5|1|77.70");

        // Eskirgan id (qatorlar har saqlashda qayta yoziladi) — partiya boʻyicha topiladi
        send(put("/api/opening-balances/" + doc), keeper, doc(p, existing(ids.get(0), a.id(), p.main(), "T-1", null, 2)))
                .andExpect(status().isOk());
        assertThat(costs(doc)).containsExactly("T-1|2|8000.15");

        // Yangilanishdan oldin ochilgan sahifa: id yoʻq, tannarx «0» — saqlangani qoladi
        send(put("/api/opening-balances/" + doc), keeper, doc(p, existing(null, a.id(), p.main(), "T-1", "0", 2)))
                .andExpect(status().isOk());
        assertThat(costs(doc)).containsExactly("T-1|2|8000.15");

        // Mos qator yoʻq (yangi partiya, boshqa mahsulot id si bilan ham) — jim 0 yozilmaydi, qoralama oʻzgarmaydi
        long current = lineIds(doc).getFirst();
        send(put("/api/opening-balances/" + doc), keeper, doc(p, existing(null, a.id(), p.main(), "T-7", null, 2)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"));
        send(put("/api/opening-balances/" + doc), keeper, doc(p, existing(current, c.id(), p.main(), "T-7", null, 2)))
                .andExpect(status().isBadRequest());
        // Tannarxni koʻradigan xodim uchun tannarx majburiy
        send(put("/api/opening-balances/" + doc), admin, doc(p, existing(current, a.id(), p.main(), "T-1", null, 2)))
                .andExpect(status().isBadRequest());
        assertThat(costs(doc)).containsExactly("T-1|2|8000.15");

        send(post("/api/opening-balances/" + doc + "/post"), admin, "").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT cost FROM batch WHERE product_id = :p").param("p", a.id()).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("8000.15");
    }

    @Test
    void permissionsAndBranchScope() throws Exception {
        Place p = place();
        Place other = place();
        Product a = product("BQ ruxsat", false);
        Cookie admin = loginAs("ADMIN", null);
        long doc = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "R-1", "2028-01-31", "100", false, 1)))
                .andExpect(status().isCreated())
                .andReturn());

        // Buxgalter: yaratish bor, lekin tovar qoldig'i (opening.goods) yo'q
        Cookie accountant = loginAs("ACCOUNTANT", p.branchId()); // E3: Buxgalter — o'z filiali
        send(post("/api/opening-balances"), accountant, doc(p)).andExpect(status().isForbidden());
        mvc.perform(get("/api/opening-balances/" + doc).cookie(accountant)).andExpect(status().isOk());
        // Ombor mudiri (egasi 16.12.2026) — tovar BQ ni koʻradi, lekin oʻtkaza olmaydi
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        mvc.perform(get("/api/opening-balances").cookie(keeper)).andExpect(status().isOk());
        send(post("/api/opening-balances/" + doc + "/post"), keeper, "").andExpect(status().isForbidden());
        // Yig'uvchi — BQ ko'rmaydi
        Cookie picker = loginAs("PICKER", p.branchId());
        mvc.perform(get("/api/opening-balances").cookie(picker)).andExpect(status().isForbidden());
        // Boshqa filial rahbari — hujjat «yo'q»
        Cookie otherManager = loginAs("BRANCH_MANAGER", other.branchId());
        mvc.perform(get("/api/opening-balances/" + doc).cookie(otherManager)).andExpect(status().isNotFound());
        Cookie manager = loginAs("BRANCH_MANAGER", p.branchId());
        mvc.perform(get("/api/opening-balances/" + doc).cookie(manager)).andExpect(status().isOk());
        send(post("/api/opening-balances/" + doc + "/post"), manager, "").andExpect(status().isForbidden());
    }

    /**
     * Zahiradagi tovarli boshlangʻich qoldiq bekor qilinmaydi — zahira tranzaksiyasi hali tugamagan boʻlsa ham (bekor qilish qulfni kutadi va
     * zahirani koʻradi). Zahira boʻshagach — bekor boʻladi, undan keyin zahira qilib boʻlmaydi.
     */
    @Test
    void cancelRejectedWhileStockReservedEvenInParallel() throws Exception {
        Place p = place();
        Product a = product("BQ zahira", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie director = loginAs("DIRECTOR", null);
        long doc = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "Z-1", "2028-01-31", "100", false, 5)))
                .andReturn());
        send(post("/api/opening-balances/" + doc + "/post"), admin, "").andExpect(status().isOk());
        List<StockReservations.Request> want = List.of(new StockReservations.Request(1, a.id(), 3, "Zahira sinovi"));
        ExecutorService pool = uz.yuzplus.TestTenants.pool(1);
        try {
            Future<MvcResult> waiting = tx.execute(s -> {
                reservations.reserve("BY", doc, "BY-TST-000777", p.warehouseId(), LocalDate.of(2027, 1, 1), want);
                Future<MvcResult> f = pool.submit(
                        () -> send(post("/api/opening-balances/" + doc + "/cancel"), director, "{\"reason\":\"xato\"}").andReturn());
                // Zahira hali yozilmagan (commit yoʻq) — bekor qilish kutadi
                assertThatThrownBy(() -> f.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
                return f;
            });
            MvcResult r = waiting.get(30, TimeUnit.SECONDS);
            assertThat(r.getResponse().getStatus()).isEqualTo(409);
            assertThat((String) JsonPath.read(r.getResponse().getContentAsString(), "$.code")).isEqualTo("opening.batchReserved");
            assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("BY-TST-000777");
        } finally {
            pool.shutdownNow();
        }
        assertThat(stock(p.main(), a.id())).isEqualTo(5);

        reservations.release("BY", doc);
        send(post("/api/opening-balances/" + doc + "/cancel"), director, "{\"reason\":\"xato\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(stock(p.main(), a.id())).isZero();
        assertThatThrownBy(() -> reservations.reserve("BY", doc, "BY-TST-000777", p.warehouseId(), LocalDate.of(2027, 1, 1), want))
                .isInstanceOf(uz.yuzplus.shared.error.YuzplusException.class);
    }

    @Test
    void cancelPostedOnlyByDirectorAndOnlyIfUnused() throws Exception {
        Place p = place();
        Product a = product("BQ bekor", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie director = loginAs("DIRECTOR", null);
        long doc = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "C-1", "2028-01-31", "100", false, 7)))
                .andReturn());
        send(post("/api/opening-balances/" + doc + "/post"), admin, "").andExpect(status().isOk());

        send(post("/api/opening-balances/" + doc + "/cancel"), admin, "{\"reason\":\"xato\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("opening.cancelPostedForbidden"));
        send(post("/api/opening-balances/" + doc + "/cancel"), director, "{\"reason\":\"  \"}").andExpect(status().isBadRequest());

        // Partiyadan sotilgan bo'lsa — bekor qilinmaydi
        long batch = jdbc.sql("SELECT batch_id FROM opening_balance_line WHERE opening_id = :d").param("d", doc).query(Long.class).single();
        tx.executeWithoutResult(s -> ledger.post(new DocRef("SV", 1, "SV-TST-000001"), List.of(Move.out(p.main(), batch, 1))));
        send(post("/api/opening-balances/" + doc + "/cancel"), director, "{\"reason\":\"xato\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.batchUsed"));

        // Shu omborda shu partiya oʻtkazilgan — ikkinchi hujjat oʻtkazilmaydi (qoldiq ikki baravar boʻlmasin; sinovchi 13-ssenariy)
        long dup = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.quarantine(), "c-1", "2028-01-31", "100", false, 4)))
                .andReturn());
        send(post("/api/opening-balances/" + dup + "/post"), admin, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.batchAlreadyPosted"));
        assertThat(stock(p.quarantine(), a.id())).isZero();

        // Boshqa partiya — shu omborga alohida hujjat bilan qoʻshiladi (first-run kabi)
        long doc2 = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "C-2", "2028-01-31", "100", false, 4)))
                .andReturn());
        send(post("/api/opening-balances/" + doc2 + "/post"), admin, "").andExpect(status().isOk());
        assertThat(stock(p.main(), a.id())).isEqualTo(10);
        send(post("/api/opening-balances/" + doc2 + "/cancel"), director, "{\"reason\":\"Ikki marta kiritilgan\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Ikki marta kiritilgan"));
        assertThat(stock(p.main(), a.id())).isEqualTo(6);
        // Tarix (prototip OpeningDoc «Tarix»): yaratildi → tasdiqlandi → bekor qilindi (sabab bilan)
        mvc.perform(get("/api/opening-balances/" + doc2 + "/history").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].action").value("opening.create"))
                .andExpect(jsonPath("$[1].action").value("opening.post"))
                .andExpect(jsonPath("$[2].action").value("opening.cancel"))
                .andExpect(jsonPath("$[2].reason").value("Ikki marta kiritilgan"));
        // Jurnal: kirim va bekor qilish chiqimi saqlanadi (faqat qo'shiladi)
        assertThat(jdbc.sql("SELECT string_agg(qty::text, ',' ORDER BY id) FROM stock_move WHERE doc_type = 'BQ' AND doc_id = :d AND batch_id IN (SELECT batch_id FROM opening_balance_line WHERE opening_id = :d)")
                        .param("d", doc2).query(String.class).single())
                .isEqualTo("4,-4");
        assertThatThrownBy(() -> jdbc.sql("UPDATE opening_balance SET note = 'x' WHERE id = :d").param("d", doc2).update())
                .hasMessageContaining("bekor qilingan");
    }

    /** Sinovchi 13-ssenariy: bir omborga shu partiyali ikkinchi tovar BQ — 409, qoldiq va partiyalar takrorlanmaydi; bekor qilingandan keyin — ruxsat. */
    @Test
    void secondPostedSameBatchPerWarehouseRejectedUntilCancelled() throws Exception {
        Place p = place();
        Product a = product("BQ takror", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie director = loginAs("DIRECTOR", null);
        String body = doc(p, line(a.id(), p.main(), "T-1", "2028-01-31", "100", false, 12));
        long one = id(send(post("/api/opening-balances"), admin, body).andReturn());
        long two = id(send(post("/api/opening-balances"), admin, body).andReturn());
        String number = jdbc.sql("SELECT number FROM opening_balance WHERE id = :d").param("d", one).query(String.class).single();
        send(post("/api/opening-balances/" + one + "/post"), admin, "").andExpect(status().isOk());
        send(post("/api/opening-balances/" + two + "/post"), admin, "")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening.batchAlreadyPosted"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(number)));
        assertThat(stock(p.main(), a.id())).isEqualTo(12);
        assertThat(jdbc.sql("SELECT count(*) FROM batch WHERE product_id = :p").param("p", a.id()).query(Long.class).single()).isEqualTo(1);
        mvc.perform(get("/api/opening-balances/" + two).cookie(admin)).andExpect(jsonPath("$.status").value("DRAFT"));

        // Birinchisi bekor qilindi — endi ikkinchisi oʻtadi
        send(post("/api/opening-balances/" + one + "/cancel"), director, "{\"reason\":\"Qayta kiritiladi\"}").andExpect(status().isOk());
        assertThat(stock(p.main(), a.id())).isZero();
        send(post("/api/opening-balances/" + two + "/post"), admin, "").andExpect(status().isOk());
        assertThat(stock(p.main(), a.id())).isEqualTo(12);
    }

    /** Shu partiyali ikki qoralama bir omborda parallel oʻtkaziladi — faqat bittasi (advisory lock), qoldiq bir marta. */
    @Test
    void parallelPostsSameWarehouseOnlyOneWins() throws Exception {
        Place p = place();
        Product a = product("BQ parallel", false);
        Cookie admin = loginAs("ADMIN", null);
        long one = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "P-1", "2028-01-31", "100", false, 5))).andReturn());
        long two = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "P-1", "2028-01-31", "100", false, 7))).andReturn());
        var pool = uz.yuzplus.TestTenants.pool(2);
        // Ikkala oʻtkazish bir vaqtda boshlansin — toʻsiq (aks holda biri ikkinchisi tugagach boshlanib, poyga tekshirilmaydi).
        var gate = new java.util.concurrent.CyclicBarrier(2);
        try {
            java.util.concurrent.Callable<Integer> c1 = () -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return send(post("/api/opening-balances/" + one + "/post"), admin, "").andReturn().getResponse().getStatus();
            };
            java.util.concurrent.Callable<Integer> c2 = () -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return send(post("/api/opening-balances/" + two + "/post"), admin, "").andReturn().getResponse().getStatus();
            };
            var f1 = pool.submit(c1);
            var f2 = pool.submit(c2);
            assertThat(List.of(f1.get(), f2.get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdown();
        }
        assertThat(stock(p.main(), a.id())).isIn(5L, 7L);
        assertThat(jdbc.sql("SELECT count(*) FROM opening_balance WHERE warehouse_id = :w AND status = 'POSTED'").param("w", p.warehouseId())
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM batch WHERE product_id = :p").param("p", a.id()).query(Long.class).single()).isEqualTo(1);
    }

    /**
     * Xavfsizlik: koʻzga bir xil koʻrinadigan partiya raqami (uzilmaydigan / nol-kenglikdagi belgi, kirill harflar, en-dash,
     * kichik harf) shu omborda allaqachon oʻtkazilgan «AB-123» ni chetlab oʻtmaydi — har biri 409, partiya bitta.
     */
    @Test
    void lookalikeBatchNumbersCannotBypassDuplicateCheck() throws Exception {
        Place p = place();
        Product a = product("BQ oʻxshash", false);
        Cookie admin = loginAs("ADMIN", null);
        long first = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "AB-123", "2028-01-31", "100", false, 3))).andReturn());
        send(post("/api/opening-balances/" + first + "/post"), admin, "").andExpect(status().isOk());
        // Belgilar JSON escape bilan — manba faylida koʻrinmas belgi boʻlmasin
        for (String batch : List.of("AB-123\\u00A0", "AB\\u200B-123", "\\u0410\\u0412-123", "AB\\u2013123", "ab-123", "\\uFEFFAB-123",
                "AB\\u202F-\\u2007123", "A\\u00ADB-123", "AB\\u2010123", "\\uFF41\\uFF42\\uFF0D123", "AB-\\uFF11\\uFF12\\uFF13",
                "A\\u2060B-123", "AB\\u180E-123", "\\u0410\\u0412 -123", "a b-1 2 3")) {
            long d = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), batch, "2028-01-31", "100", false, 3))).andReturn());
            send(post("/api/opening-balances/" + d + "/post"), admin, "")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("opening.batchAlreadyPosted"));
        }
        // Yunon harflari saqlanmaydi (faqat lotin / kirill) — oʻxshash yunon raqami takrorni chetlab oʻtolmaydi
        send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "\\u0391\\u0392-123", "2028-01-31", "100", false, 3)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"));
        assertThat(stock(p.main(), a.id())).isEqualTo(3);
        assertThat(jdbc.sql("SELECT count(*) FROM batch WHERE product_id = :p").param("p", a.id()).query(Long.class).single()).isEqualTo(1);
        // Saqlashda koʻrinmas belgi va chetdagi boʻsh joy olib tashlanadi, raqamning oʻzi koʻrinadigan holda qoladi
        long d = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "\\u00A0X\\u200B-9\\u202F", "2028-01-31", "100", false, 1)))
                .andReturn());
        assertThat(jdbc.sql("SELECT batch_number FROM opening_balance_line WHERE opening_id = :d").param("d", d).query(String.class).single())
                .isEqualTo("X-9");
        // Oldidagi nollar — boshqa partiya
        long z = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "AB-0123", "2028-01-31", "100", false, 2))).andReturn());
        send(post("/api/opening-balances/" + z + "/post"), admin, "").andExpect(status().isOk());
    }

    /**
     * Xavfsizlik (oq roʻyxat): kanonik shaklda lotin harfi / raqam / . / _ - dan boshqa belgi qolgan partiya raqami (birlashtiruvchi
     * belgi, oʻxshash boʻlmagan kirill, arman harfi, boshqaruv belgisi, emoji tanlovchisi) saqlanmaydi — aks holda u «oʻxshash, lekin
     * boshqa» partiya sifatida takror tekshiruvni chetlab oʻtardi. Saqlangani — kanonik (bosh harf, lotin).
     */
    @Test
    void batchNumberOutsideWhitelistRejected() throws Exception {
        Place p = place();
        Product a = product("BQ oq roʻyxat", false);
        Cookie admin = loginAs("ADMIN", null);
        for (String batch : List.of("A\\u0301B-123", "\\u0531B-123", "AB\\u0007-123", "AB-123\\uFE0F", "-AB-123", "AB-123-",
                "AB\\u2044123", "AB\\u202E123", "AB\\u2066-1", "\\u0391\\u0392-1")) {
            send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), batch, "2028-01-31", "100", false, 1)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("opening.lineInvalid"));
        }
        // 60 belgidan uzun — soʻrov tekshiruvida (@Size) rad
        send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "X".repeat(61), "2028-01-31", "100", false, 1)))
                .andExpect(status().isBadRequest());
        long d = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "\\u0430\\u0432-12/3.x_y", "2028-01-31", "100", false, 1)))
                .andReturn());
        // Saqlangani — yozilganidek (kirill, kichik harf); solishtirish — kalit bilan
        assertThat(jdbc.sql("SELECT batch_number FROM opening_balance_line WHERE opening_id = :d").param("d", d).query(String.class).single())
                .isEqualTo("\u0430\u0432-12/3.x_y");
        // Haqiqiy rus / belarus seriyalari va № ( ) , # : + — qabul qilinadi, jimgina oʻzgarmaydi
        long r = id(send(post("/api/opening-balances"), admin, doc(p,
                        line(a.id(), p.main(), "\\u0411\\u0414\\u041B\\u041F-1 (2)", "2028-01-31", "100", false, 1),
                        line(a.id(), p.main(), "\\u2116 12,3#4:5+6", "2028-01-31", "100", false, 1),
                        line(a.id(), p.main(), "ab  12", "2028-01-31", "100", false, 1)))
                .andExpect(status().isCreated())
                .andReturn());
        assertThat(jdbc.sql("SELECT batch_number FROM opening_balance_line WHERE opening_id = :d ORDER BY line_no").param("d", r).query(String.class)
                .list()).containsExactly("\u0411\u0414\u041B\u041F-1 (2)", "\u2116 12,3#4:5+6", "ab 12");
        send(post("/api/opening-balances/" + r + "/post"), admin, "").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT number FROM batch WHERE product_id = :p ORDER BY id").param("p", a.id()).query(String.class).list())
                .containsExactly("\u0411\u0414\u041B\u041F-1 (2)", "\u2116 12,3#4:5+6", "ab 12");
        // Sabab foydalanuvchi tilida (i18n kalit), oʻzbekcha matn qattiq yozilmagan
        mvc.perform(post("/api/opening-balances").with(csrf()).cookie(admin, new Cookie("YUZPLUS_LOCALE", "ru"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(doc(p, line(a.id(), p.main(), "A\\u0301B", "2028-01-31", "100", false, 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Строка 1")));
    }

    /**
     * TK-4: chaqirib olish (rekolkatsiya) seriyasi BQ partiyasini kalit bilan topadi — xatdagi «АВ 123» (kirill, boʻsh joy) BQ dagi
     * «AB123» ni va aksincha; topilgan partiya sotuvdan bloklanadi (StockAvailability.NOT_RECALLED).
     */
    @Test
    void recallSeriesMatchesOpeningBatchByKey() throws Exception {
        Place p = place();
        Product a = product("BQ rekolkatsiya lotin", false);
        Product c = product("BQ rekolkatsiya kirill", false);
        Cookie admin = loginAs("ADMIN", null);
        long d = id(send(post("/api/opening-balances"), admin, doc(p,
                        line(a.id(), p.main(), "AB123", "2028-01-31", "100", false, 5),
                        line(c.id(), p.main(), "\\u0410\\u0412 77", "2028-01-31", "100", false, 4)))
                .andReturn());
        send(post("/api/opening-balances/" + d + "/post"), admin, "").andExpect(status().isOk());
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            recallByKey(keeper, a.id(), c.id());
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void recallByKey(Cookie admin, long aId, long cId) throws Exception {
        for (Object[] x : new Object[][] {{aId, "\\u0410\\u0412 123"}, {cId, "ab77"}}) {
            long product = (Long) x[0];
            mvc.perform(get("/api/recalls/trace").param("productId", String.valueOf(product)).param("series", unescape((String) x[1])).cookie(admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.batches", hasSize(1)));
            send(post("/api/recalls"), admin, "{\"productId\":" + product + ",\"series\":\"" + x[1] + "\",\"reason\":\"Xat 1\"}")
                    .andExpect(status().is2xxSuccessful());
            long blocked = jdbc.sql("""
                    SELECT count(*) FROM batch_recall_batch rb JOIN batch b ON b.id = rb.batch_id WHERE rb.active AND b.product_id = :p""")
                    .param("p", product).query(Long.class).single();
            assertThat(blocked).isEqualTo(1);
            long sellable = jdbc.sql("SELECT count(*) FROM batch b WHERE b.product_id = :p AND" + uz.yuzplus.inventory.StockAvailability.NOT_RECALLED)
                    .param("p", product).query(Long.class).single();
            assertThat(sellable).isZero();
            // Shu seriya boshqa yozuvda — takror rekolkatsiya emas
            send(post("/api/recalls"), admin, "{\"productId\":" + product + ",\"series\":\"" + x[1] + "\\u00A0\",\"reason\":\"Xat 2\"}")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("recall.alreadyActive"));
        }
    }

    private static String unescape(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\\\u([0-9A-Fa-f]{4})").matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(b, String.valueOf((char) Integer.parseInt(m.group(1), 16)));
        }
        return m.appendTail(b).toString();
    }

    /** Bonus qator imzosiga foydalanuvchi kiritgan tannarx tushmaydi (bonus tannarxi — 0): ikki zonadagi bitta bonus partiya — xato emas. */
    @Test
    void bonusCostDoesNotAffectSignature() throws Exception {
        Place p = place();
        Product a = product("BQ bonus imzo", false);
        Cookie admin = loginAs("ADMIN", null);
        long d = id(send(post("/api/opening-balances"), admin, doc(p,
                        line(a.id(), p.main(), "S-1", "2028-01-31", "100", true, 2),
                        line(a.id(), p.quarantine(), "S-1", "2028-01-31", "555", true, 3)))
                .andExpect(status().isCreated())
                .andReturn());
        send(post("/api/opening-balances/" + d + "/post"), admin, "").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT number || '|' || cost FROM batch WHERE product_id = :p").param("p", a.id()).query(String.class).list())
                .containsExactly("S-1-B|0.00");
    }

    /**
     * Qoldiq jurnali: BQ harakati kesish kuni boshida (Asia/Tashkent), oʻtkazilgan kunda emas — «sanaga qoldiq» (product_daily_sales)
     * BQ ni kesish sanasidan koʻrsatadi.
     */
    @Test
    void stockMovesDatedAtCutoff() throws Exception {
        Place p = place();
        Product a = product("BQ sana", false);
        Cookie admin = loginAs("ADMIN", null);
        LocalDate cutoff = LocalDate.now(ZoneId.of("Asia/Tashkent")).minusDays(10);
        String body = doc(p, line(a.id(), p.main(), "D-1", "2028-01-31", "100", false, 7)).replace("\"cutoffDate\":\"" + today() + "\"",
                "\"cutoffDate\":\"" + cutoff + "\"");
        long d = id(send(post("/api/opening-balances"), admin, body).andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-balances/" + d + "/post"), admin, "").andExpect(status().isOk());
        java.time.Instant at = jdbc.sql("SELECT occurred_at FROM stock_move WHERE doc_type = 'BQ' AND doc_id = :d").param("d", d)
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(at).isEqualTo(cutoff.atStartOfDay(ZoneId.of("Asia/Tashkent")).toInstant());
        Long closing = jdbc.sql("SELECT closing_stock FROM product_daily_sales WHERE product_id = :p AND branch_id = :b AND day = :day")
                .param("p", a.id()).param("b", p.branchId()).param("day", java.sql.Date.valueOf(cutoff)).query(Long.class).single();
        assertThat(closing).isEqualTo(7L);
    }

    /**
     * Oʻtkazilgan BQ ni bekor qilish: teskari harakat ham kesish kuni boshida — kirim va chiqim bir kunda, keyingi kunlarda «sanaga
     * qoldiq» 0 (bekor qilingan kungacha soxta qoldiq qolmaydi), joriy qoldiq 0.
     */
    @Test
    void cancelMovesDatedAtCutoff() throws Exception {
        Place p = place();
        Product a = product("BQ bekor sana", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie director = loginAs("DIRECTOR", null);
        ZoneId tashkent = ZoneId.of("Asia/Tashkent");
        LocalDate cutoff = LocalDate.now(tashkent).minusDays(10);
        String body = doc(p, line(a.id(), p.main(), "R-1", "2028-01-31", "100", false, 7)).replace("\"cutoffDate\":\"" + today() + "\"",
                "\"cutoffDate\":\"" + cutoff + "\"");
        long d = id(send(post("/api/opening-balances"), admin, body).andExpect(status().isCreated()).andReturn());
        send(post("/api/opening-balances/" + d + "/post"), admin, "").andExpect(status().isOk());
        send(post("/api/opening-balances/" + d + "/cancel"), director, "{\"reason\":\"Xato sana\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        java.time.Instant start = cutoff.atStartOfDay(tashkent).toInstant();
        List<String> moves = jdbc.sql("SELECT qty || '@' || extract(epoch FROM occurred_at)::bigint FROM stock_move WHERE doc_type = 'BQ' AND doc_id = :d ORDER BY id")
                .param("d", d).query(String.class).list();
        assertThat(moves).containsExactly("7@" + start.getEpochSecond(), "-7@" + start.getEpochSecond());
        assertThat(stock(p.main(), a.id())).isZero();
        // «Sanaga qoldiq»: kesish kuni ham, bugun ham 0 (bekor qilish oʻtkazilgan kunda yozilsa — kesish kunida 7 qolardi)
        List<Long> closing = jdbc.sql("SELECT closing_stock FROM product_daily_sales WHERE product_id = :p AND branch_id = :b ORDER BY day")
                .param("p", a.id()).param("b", p.branchId()).query(Long.class).list();
        assertThat(closing).isNotEmpty().allMatch(q -> q == 0L);
        assertThat(jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_move WHERE product_id = :p AND (occurred_at AT TIME ZONE 'Asia/Tashkent')::date <= :day")
                        .param("p", a.id()).param("day", java.sql.Date.valueOf(cutoff)).query(Long.class).single())
                .isZero();
    }

    /** Bazada ikkinchi qatlam: ilovani chetlab (toʻgʻridan SQL) shu ombor + mahsulot + partiya kaliti bilan ikkinchi BQ oʻtkazilmaydi. */
    @Test
    void databaseRejectsSecondPostedSameBatch() throws Exception {
        Place p = place();
        Product a = product("BQ baza himoya", false);
        Cookie admin = loginAs("ADMIN", null);
        long one = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "U-1", "2028-01-31", "100", false, 1))).andReturn());
        long two = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "u\\u2011 1", "2028-01-31", "100", false, 1))).andReturn());
        send(post("/api/opening-balances/" + one + "/post"), admin, "").andExpect(status().isOk());
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE opening_balance SET status = 'POSTED', posted_by = created_by, posted_at = now() WHERE id = :d""")
                .param("d", two).update())
                .hasMessageContaining("allaqachon");
    }

    /**
     * Oʻtkazilgandan keyin «Partiya tahriri» bilan raqam oʻzgargan: hujjatdagi eski raqam ham, partiyaning hozirgi raqami ham band —
     * ikkinchi BQ ikkalasi bilan ham 409 (ilova) va bazada rad; boshqa raqam oʻtadi.
     */
    @Test
    void editedBatchNumberKeepsBothOldAndNewNumbersTaken() throws Exception {
        Place p = place();
        Product a = product("BQ tahrirdan keyin", false);
        Cookie admin = loginAs("ADMIN", null);
        Cookie director = loginAs("DIRECTOR", null);
        long one = id(send(post("/api/opening-balances"), admin, doc(p,
                line(a.id(), p.main(), "E-1", "2028-01-31", "100", false, 5),
                line(a.id(), p.main(), "E-1", "2028-01-31", "0", true, 2))).andReturn());
        send(post("/api/opening-balances/" + one + "/post"), admin, "").andExpect(status().isOk());
        for (String[] e : List.of(new String[] {"E-1", "N-7"}, new String[] {"E-1-B", "M-8"})) {
            long batch = jdbc.sql("SELECT id FROM batch WHERE product_id = :p AND number = :n").param("p", a.id()).param("n", e[0])
                    .query(Long.class).single();
            send(put("/api/stock/batch-edit/" + batch), director, "{\"branchId\":" + p.branchId() + ",\"number\":\"" + e[1]
                    + "\",\"producedOn\":null,\"expiryDate\":\"2028-01-31\",\"reason\":\"Qadoqdagi raqam\"}").andExpect(status().isOk());
        }
        for (String l : List.of(line(a.id(), p.main(), "n\\u20117", "2028-01-31", "100", false, 5),
                line(a.id(), p.main(), "E-1", "2028-01-31", "100", false, 5),
                line(a.id(), p.main(), "M-8", "2028-01-31", "0", true, 2),
                line(a.id(), p.main(), "E-1", "2028-01-31", "0", true, 2))) {
            long d = id(send(post("/api/opening-balances"), admin, doc(p, l)).andReturn());
            send(post("/api/opening-balances/" + d + "/post"), admin, "")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("opening.batchAlreadyPosted"));
            assertThatThrownBy(() -> jdbc.sql("""
                    UPDATE opening_balance SET status = 'POSTED', posted_by = created_by, posted_at = now() WHERE id = :d""")
                    .param("d", d).update())
                    .hasMessageContaining("allaqachon");
        }
        assertThat(stock(p.main(), a.id())).isEqualTo(7);
        long other = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "E-2", "2028-01-31", "100", false, 1))).andReturn());
        send(post("/api/opening-balances/" + other + "/post"), admin, "").andExpect(status().isOk());
        assertThat(stock(p.main(), a.id())).isEqualTo(8);
    }

    /**
     * Xavfsizlik (bonus «-B»): bonus partiya omborda «<seriya>-B» nomi bilan yaratiladi. «X» (bonus) va «X-B» (bonus) — bitta partiya;
     * «X-B» bonus emas qatorda — rad (aks holda u bonus partiya nomini egallab, bonus cheklovini aylanib oʻtardi); «X-B-B» — rad.
     */
    @Test
    void bonusSuffixCannotBypassDuplicateCheck() throws Exception {
        Place p = place();
        Product a = product("BQ bonus -B", false);
        Cookie admin = loginAs("ADMIN", null);
        long first = id(send(post("/api/opening-balances"), admin, doc(p,
                line(a.id(), p.main(), "Q-1", "2028-01-31", "100", false, 4),
                line(a.id(), p.main(), "Q-1", "2028-01-31", "0", true, 2))).andReturn());
        send(post("/api/opening-balances/" + first + "/post"), admin, "").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT number || '|' || bonus FROM batch WHERE product_id = :p ORDER BY id").param("p", a.id()).query(String.class)
                .list()).containsExactly("Q-1|false", "Q-1-B|true");
        // Shu bonus partiya «-B» qoʻshimchasi bilan (har xil yozuvda) — 409
        for (String batch : List.of("Q-1-B", "q-1\\u2011b", "Q-1\\u00A0-B")) {
            long d = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), batch, "2028-01-31", "0", true, 2))).andReturn());
            send(post("/api/opening-balances/" + d + "/post"), admin, "")
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("opening.batchAlreadyPosted"));
        }
        // «-B» bonus emas qatorda va ikki marta «-B» — saqlanmaydi
        for (String body : List.of(line(a.id(), p.main(), "Q-1-B", "2028-01-31", "100", false, 1),
                line(a.id(), p.main(), "Q-2-b", "2028-01-31", "100", false, 1),
                line(a.id(), p.main(), "Q-3-B-B", "2028-01-31", "0", true, 1))) {
            send(post("/api/opening-balances"), admin, doc(p, body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("opening.lineInvalid"));
        }
        // Bir hujjatda bonus «Q-4» va bonus «Q-4-B» bir zonada — ikki marta kiritilgan
        send(post("/api/opening-balances"), admin, doc(p,
                line(a.id(), p.main(), "Q-4", "2028-01-31", "0", true, 1),
                line(a.id(), p.main(), "Q-4-B", "2028-01-31", "0", true, 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("ikki marta")));
        assertThat(stock(p.main(), a.id())).isEqualTo(6);
        assertThat(jdbc.sql("SELECT count(*) FROM batch WHERE product_id = :p").param("p", a.id()).query(Long.class).single()).isEqualTo(2);
    }

    /**
     * Oʻtkazishda qayta tekshiruv: saqlangandan keyin (eski qoidalar yoki bazada) oʻzgargan qoralama qatorlari — partiya raqami oq
     * roʻyxatdan tashqarida yoki bir partiyaning ikki qatori turli imzoli (yaroqlilik / tannarx) — oʻtkazilmaydi, qoldiq oʻzgarmaydi.
     */
    @Test
    void postRevalidatesBatchNumberAndSignature() throws Exception {
        Place p = place();
        Product a = product("BQ post imzo", false);
        Cookie admin = loginAs("ADMIN", null);
        long bad = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "V-1", "2028-01-31", "100", false, 1))).andReturn());
        jdbc.sql("UPDATE opening_balance_line SET batch_number = :b WHERE opening_id = :d").param("b", "V\u0301-1").param("d", bad).update();
        send(post("/api/opening-balances/" + bad + "/post"), admin, "")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"));

        long paidB = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "V-2", "2028-01-31", "100", false, 1))).andReturn());
        jdbc.sql("UPDATE opening_balance_line SET batch_number = 'V-2-B' WHERE opening_id = :d").param("d", paidB).update();
        send(post("/api/opening-balances/" + paidB + "/post"), admin, "")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"));

        long sig = id(send(post("/api/opening-balances"), admin, doc(p,
                line(a.id(), p.main(), "V-3", "2028-01-31", "100", false, 2),
                line(a.id(), p.quarantine(), "V-3", "2028-01-31", "100", false, 3))).andReturn());
        jdbc.sql("UPDATE opening_balance_line SET cost = 1, expiry_date = DATE '2029-01-31' WHERE opening_id = :d AND line_no = 2")
                .param("d", sig).update();
        send(post("/api/opening-balances/" + sig + "/post"), admin, "")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("opening.lineInvalid"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("V-3")));
        assertThat(stock(p.main(), a.id())).isZero();
        assertThat(stock(p.quarantine(), a.id())).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM batch WHERE product_id = :p").param("p", a.id()).query(Long.class).single()).isZero();
    }

    private static byte[] xlsx(String[]... rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet();
            for (int i = 0; i < rows.length; i++) {
                Row r = s.createRow(i);
                for (int j = 0; j < rows[i].length; j++) {
                    r.createCell(j).setCellValue(rows[i][j]);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void importReplacesDraftLinesAllOrNothing() throws Exception {
        Place p = place();
        Product a = product("BQ import A", false);
        Product b = product("BQ import B", false);
        Cookie admin = loginAs("ADMIN", null);
        long doc = id(send(post("/api/opening-balances"), admin, doc(p, line(a.id(), p.main(), "OLD", "2028-01-31", "1", false, 1)))
                .andReturn());
        String[] header = {"Mahsulot kodi", "Zona", "Partiya", "Yaroqlilik", "Tannarx", "Soni", "Bonus"};

        byte[] bad = xlsx(header,
                new String[] {a.code(), "", "I-1", "31.05.2028", "12 500,50", "10", ""},
                new String[] {"99999999", "", "I-2", "05.2028", "100", "1", ""},
                new String[] {b.code(), "Karantin", "I-3", "2028-13-01", "100", "1", ""});
        mvc.perform(multipart("/api/opening-balances/" + doc + "/import").file(new MockMultipartFile("file", "bq.xlsx", null, bad))
                        .param("apply", "true").with(csrf()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[0].row").value(3))
                .andExpect(jsonPath("$.errors[1].row").value(4));
        mvc.perform(get("/api/opening-balances/" + doc).cookie(admin)).andExpect(jsonPath("$.lines[0].batchNumber").value("OLD"));

        byte[] good = xlsx(header,
                new String[] {a.code(), "", "I-1", "31.05.2028", "12.500,50", "10", ""},
                new String[] {b.code(), "karantin", "I-3", "05.2028", "", "2", "ha"});
        mvc.perform(multipart("/api/opening-balances/" + doc + "/import").file(new MockMultipartFile("file", "bq.xlsx", null, good))
                        .param("apply", "true").with(csrf()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.errors", hasSize(0)));
        mvc.perform(get("/api/opening-balances/" + doc).cookie(admin))
                .andExpect(jsonPath("$.source").value("IMPORT"))
                .andExpect(jsonPath("$.fileName").value("bq.xlsx"))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andExpect(jsonPath("$.lines[0].cost").value("12500.50"))
                .andExpect(jsonPath("$.lines[0].zoneType").value("MAIN"))
                .andExpect(jsonPath("$.lines[1].zoneType").value("QUARANTINE"))
                .andExpect(jsonPath("$.lines[1].expiryDate").value("2028-05-31"))
                .andExpect(jsonPath("$.lines[1].bonus").value(true));
    }
}
