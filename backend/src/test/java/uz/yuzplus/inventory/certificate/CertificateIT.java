package uz.yuzplus.inventory.certificate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.shared.money.Money;

/**
 * SERT: roʻyxat (tablar, filtrlar, qidiruv, tartib), yuklash va almashtirish tarixi, bonus partiya, ruxsat va filial, kalit/modul,
 * fayl himoyasi, parallel almashtirish, bazadagi himoya. Kompaniya devori — TenantIsolationIT.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CertificateIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/certificates";
    private static final byte[] PDF = "%PDF-1.7 sinov".getBytes(StandardCharsets.US_ASCII);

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

    private record Place(long branch, long warehouse, long zone) {}

    private record Doc(long supplier, long line, String number) {}

    @BeforeEach
    void on() {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key IN ('new_features', 'mod_pharma')").update();
    }

    @AfterEach
    void off() {
        jdbc.sql("UPDATE company_feature SET enabled = (key = 'mod_pharma') WHERE key IN ('new_features', 'mod_pharma')").update();
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent"));
    }

    private static String rnd(String prefix) {
        return prefix + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var r = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + r.nextInt(26)) + (char) ('A' + r.nextInt(26)) + (char) ('A' + r.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Sert sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code).param("t", String.valueOf(300_000_000L + r.nextLong(99_999_999L)))
                .query(Long.class).optional().orElseGet(this::branch);
    }

    private Place place(long branch) {
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(branch, rnd("Sert ombor "), null, Set.of()));
        long zone = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        return new Place(branch, w.id(), zone);
    }

    private long product(String name) {
        return jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit ORDER BY id LIMIT 1 RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999))).param("n", name)
                .query(Long.class).single();
    }

    private Doc receipt(Place at, long product, String series, LocalDate day) {
        long employee = employee("WAREHOUSE_MANAGER", at.branch(), rnd("sr").toLowerCase(java.util.Locale.ROOT));
        long supplier = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(400_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L))).param("n", rnd("Yetkazuvchi "))
                .query(Long.class).single();
        String number = rnd("KR-SRT-");
        long receipt = jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, due_date, created_by)
                VALUES (:n, :b, :w, :s, :d, 'TRANSFER', :d, :e) RETURNING id""")
                .param("n", number).param("b", at.branch()).param("w", at.warehouse()).param("s", supplier).param("d", day)
                .param("e", employee).query(Long.class).single();
        long line = jdbc.sql("""
                INSERT INTO receipt_line (receipt_id, line_no, product_id, qty, expiry_date, zone_id, batch_number, price)
                VALUES (:r, 1, :p, 10, :x, :z, :n, 1) RETURNING id""")
                .param("r", receipt).param("p", product).param("x", today().plusYears(2)).param("z", at.zone()).param("n", series)
                .query(Long.class).single();
        return new Doc(supplier, line, number);
    }

    private long batch(Place at, long product, String series, boolean bonus, String source, Long sourceId, int qty) {
        return tx.execute(s -> {
            long b = ledger.createBatch(product, series, null, today().plusYears(2), Money.of("1000.00"), bonus, source, sourceId);
            ledger.post(new DocRef("BQ", 1, "BQ-SRT-000001"), List.of(Move.in(at.zone(), b, qty)));
            return b;
        });
    }

    private long employee(String role, long branch, String login) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :l, 'Sinov ' || :r, id, :b, :h, false FROM role WHERE code = :r RETURNING id""")
                .param("l", login).param("r", role).param("b", branch).param("h", encoder.encode(PASSWORD)).query(Long.class).single();
    }

    private Cookie loginAs(String role, long branch) throws Exception {
        String login = rnd("sr").toLowerCase(java.util.Locale.ROOT);
        employee(role, branch, login);
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isOk()).andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }

    private ResultActions send(Cookie s, long product, String number, LocalDate issued, LocalDate until, MockMultipartFile file, long... batches)
            throws Exception {
        var r = multipart(URL);
        if (file != null) {
            r.file(file);
        }
        r.param("productId", String.valueOf(product)).param("number", number).param("issuer", "Sertifikatlash markazi")
                .param("issuedOn", issued.toString()).param("validUntil", until.toString());
        for (long b : batches) {
            r.param("batchId", String.valueOf(b));
        }
        return mvc.perform(r.with(csrf()).cookie(s));
    }

    private static MockMultipartFile pdf(String name) {
        return new MockMultipartFile("file", name, "application/pdf", PDF);
    }

    private long upload(Cookie s, long product, String number, LocalDate until, long... batches) throws Exception {
        String json = send(s, product, number, LocalDate.of(2025, 1, 10), until, pdf("sert.pdf"), batches)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(json, "$.id")).longValue();
    }

    private ResultActions list(Cookie s, String... params) throws Exception {
        var r = get(URL).cookie(s);
        for (int i = 0; i < params.length; i += 2) {
            r.param(params[i], params[i + 1]);
        }
        return mvc.perform(r).andExpect(status().isOk());
    }

    private ResultActions card(Cookie s, long batch) throws Exception {
        return mvc.perform(get(URL + "/batches/" + batch).cookie(s));
    }

    @Test
    void listTabsFiltersSearchAndOrder() throws Exception {
        Place w1 = place(branch());
        Place w2 = place(w1.branch());
        long p = product(rnd("Sert Analgin "));
        Doc d = receipt(w1, p, "PR-1", today().minusDays(3));
        long none = batch(w1, p, "PR-1", false, "KR", d.line(), 5);
        long ok = batch(w1, p, "PR-2", false, "BQ", null, 6);
        long near = batch(w2, p, "PR-3", false, "BQ", null, 7);
        long expired = batch(w2, p, "PR-4", false, "BQ", null, 8);
        long sold = batch(w1, p, "PR-5", false, "BQ", null, 9);
        tx.executeWithoutResult(s -> ledger.post(new DocRef("HO", 1, "HO-SRT-000001"), List.of(Move.out(w1.zone(), sold, 9))));
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w1.branch());
        String okNumber = rnd("UZ-24-");
        upload(wm, p, okNumber, today().plusDays(31), ok);
        upload(wm, p, rnd("UZ-23-"), today().plusDays(30), near);
        upload(wm, p, rnd("UZ-22-"), today().minusDays(1), expired);

        // Standart: omborda bor; tartib — yoʻq, oʻtgan, yaqin, bor
        list(wm).andExpect(jsonPath("$.items[*].batchId", contains((int) none, (int) expired, (int) near, (int) ok)))
                .andExpect(jsonPath("$.total").value(4)).andExpect(jsonPath("$.counts.all").value(4))
                .andExpect(jsonPath("$.counts.none").value(1)).andExpect(jsonPath("$.counts.expired").value(1))
                .andExpect(jsonPath("$.counts.expiring").value(1)).andExpect(jsonPath("$.counts.ok").value(1))
                .andExpect(jsonPath("$.items[0].status").value("NONE")).andExpect(jsonPath("$.items[0].certificate").doesNotExist())
                .andExpect(jsonPath("$.items[0].docNumber").value(d.number())).andExpect(jsonPath("$.items[0].docType").value("KR"))
                .andExpect(jsonPath("$.items[0].docDate").value(today().minusDays(3).toString())).andExpect(jsonPath("$.items[0].qty").value(5))
                .andExpect(jsonPath("$.items[2].certificate.daysLeft").value(30))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("cost"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("price"))));
        list(wm, "tab", "EXPIRING").andExpect(jsonPath("$.items[*].batchId", contains((int) near))).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.counts.all").value(4));
        list(wm, "tab", "EXPIRED").andExpect(jsonPath("$.items[*].batchId", contains((int) expired)));
        list(wm, "tab", "OK").andExpect(jsonPath("$.items[*].batchId", contains((int) ok)));
        list(wm, "tab", "NONE").andExpect(jsonPath("$.items[*].batchId", contains((int) none)));
        list(wm, "tab", "EXPIRING", "nearDays", "31").andExpect(jsonPath("$.total").value(2));
        list(wm, "inStock", "false").andExpect(jsonPath("$.counts.all").value(5)).andExpect(jsonPath("$.counts.none").value(2));
        list(wm, "warehouseId", String.valueOf(w2.warehouse())).andExpect(jsonPath("$.items[*].batchId", contains((int) expired, (int) near)));
        list(wm, "supplierId", String.valueOf(d.supplier())).andExpect(jsonPath("$.items[*].batchId", contains((int) none)));
        list(wm, "supplierId", "0").andExpect(jsonPath("$.total").value(3));
        list(wm, "q", okNumber.toLowerCase(java.util.Locale.ROOT)).andExpect(jsonPath("$.items[*].batchId", contains((int) ok)));
        list(wm, "q", "PR-3").andExpect(jsonPath("$.items[*].batchId", contains((int) near)));
        list(wm, "q", "sert analgin").andExpect(jsonPath("$.total").value(4));
        list(wm, "q", "%").andExpect(jsonPath("$.total").value(0));
        list(wm, "size", "1", "page", "1").andExpect(jsonPath("$.items[*].batchId", contains((int) expired))).andExpect(jsonPath("$.total").value(4));

        mvc.perform(get(URL + "/options").cookie(wm)).andExpect(status().isOk()).andExpect(jsonPath("$.warehouses", hasSize(2)))
                .andExpect(jsonPath("$.suppliers[*].id", contains((int) d.supplier())));
        mvc.perform(get(URL + "/products").param("q", "sert analgin").cookie(wm)).andExpect(jsonPath("$[*].id", contains((int) p)));
        mvc.perform(get(URL + "/products/" + p + "/batches").cookie(wm)).andExpect(jsonPath("$", hasSize(5)))
                .andExpect(jsonPath("$[4].batchId").value((int) sold)).andExpect(jsonPath("$[4].qty").value(0));
    }

    /** BQ hujjati (oʻtkazish yoki bekor qilish holatida) — partiya manbasi. */
    private long opening(Place at, boolean cancelled) {
        long by = employee("DIRECTOR", at.branch(), rnd("sr").toLowerCase(java.util.Locale.ROOT));
        return jdbc.sql("""
                INSERT INTO opening_balance (number, branch_id, warehouse_id, cutoff_date, status, created_by, posted_by, posted_at,
                                             cancelled_by, cancelled_at, cancel_reason)
                VALUES (:n, :b, :w, :d, :s, :e, :e, now(), :x, CASE WHEN :c THEN now() END, CASE WHEN :c THEN 'Xato kiritilgan' END) RETURNING id""")
                .param("n", rnd("BQ-SRT-")).param("b", at.branch()).param("w", at.warehouse()).param("d", today().minusDays(5))
                .param("s", cancelled ? "CANCELLED" : "POSTED").param("e", by).param("x", cancelled ? by : null).param("c", cancelled)
                .query(Long.class).single();
    }

    /**
     * Bekor qilingan BQ (va kirim) partiyasi roʻyxatda yoʻq: bekor qilishda qoldiq qaytadi, partiya va nol qoldiq qatori qoladi —
     * BQ qayta oʻtkazilganda bir partiya takror chiqardi. Tablar soni, dori va partiya tanlovi, kartochka va yuklash ham shunday.
     */
    @Test
    void cancelledSourceBatchesAreHidden() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Bekor "));
        long cancelledDoc = opening(w, true);
        long old = tx.execute(s -> {
            long b = ledger.createBatch(p, "QT-1", null, today().plusYears(2), Money.of("1000.00"), false, "BQ", cancelledDoc);
            ledger.post(new DocRef("BQ", cancelledDoc, "BQ-SRT-X"), List.of(Move.in(w.zone(), b, 10)));
            ledger.post(new DocRef("BQ", cancelledDoc, "BQ-SRT-X"), List.of(Move.out(w.zone(), b, 10)));
            return b;
        });
        long current = batch(w, p, "QT-1", false, "BQ", opening(w, false), 10);
        Doc d = receipt(w, p, "QT-2", today());
        long receiptBatch = batch(w, p, "QT-2", false, "KR", d.line(), 5);
        long by = employee("DIRECTOR", w.branch(), rnd("sr").toLowerCase(java.util.Locale.ROOT));
        jdbc.sql("UPDATE receipt SET status = 'CANCELLED', cancelled_by = :e, cancelled_at = now(), cancel_reason = 'Xato' "
                + "WHERE id = (SELECT receipt_id FROM receipt_line WHERE id = :l)").param("e", by).param("l", d.line()).update();
        // Bekor qilinganigacha biriktirilgan sertifikat bonusga (asl partiya — bekor qilingan) oʻtmasin
        long certificate = jdbc.sql("""
                INSERT INTO product_certificate (number, issuer, issued_on, valid_until, file_name, content_type, size_bytes, sha256, data, created_by)
                VALUES (:n, 'Markaz', :f, :t, 'eski.pdf', 'application/pdf', 3, :sha, :d, :e) RETURNING id""")
                .param("n", rnd("ESKI-")).param("f", today().minusDays(10)).param("t", today().plusYears(1))
                .param("sha", "0".repeat(64)).param("d", new byte[] {1, 2, 3}).param("e", by).query(Long.class).single();
        jdbc.sql("INSERT INTO batch_certificate (batch_id, certificate_id, created_by) VALUES (:b, :c, :e)")
                .param("b", old).param("c", certificate).param("e", by).update();
        long bonus = batch(w, p, "QT-1-B", true, "BQ", null, 2);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());

        list(wm, "inStock", "false").andExpect(jsonPath("$.items[*].batchId", contains((int) current, (int) bonus)))
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.counts.all").value(2))
                .andExpect(jsonPath("$.counts.none").value(2)).andExpect(jsonPath("$.counts.ok").value(0));
        list(wm, "q", "QT-1").andExpect(jsonPath("$.items[*].batchId", contains((int) current, (int) bonus)))
                .andExpect(jsonPath("$.counts.all").value(2));
        list(wm, "tab", "OK", "inStock", "false").andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(URL + "/options").cookie(wm)).andExpect(jsonPath("$.suppliers", hasSize(0)));
        mvc.perform(get(URL + "/products/" + p + "/batches").cookie(wm)).andExpect(jsonPath("$[*].batchId", contains((int) current, (int) bonus)));
        card(wm, old).andExpect(status().isNotFound());
        card(wm, receiptBatch).andExpect(status().isNotFound());
        card(wm, bonus).andExpect(status().isOk()).andExpect(jsonPath("$.row.status").value("NONE"));
        send(wm, p, rnd("YG-"), LocalDate.of(2025, 1, 10), today().plusYears(1), pdf("sert.pdf"), old).andExpect(status().isNotFound());

        // Bonus uchun yuklangan sertifikat — amaldagi asl partiyaga yoziladi
        long c = upload(wm, p, rnd("YG-"), today().plusYears(1), bonus);
        card(wm, current).andExpect(jsonPath("$.row.certificate.id").value((int) c));
        card(wm, bonus).andExpect(jsonPath("$.row.certificate.id").value((int) c));
        list(wm, "inStock", "false").andExpect(jsonPath("$.counts.ok").value(2)).andExpect(jsonPath("$.total").value(2));
    }

    @Test
    void bonusTakesOriginalSeriesCertificate() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Bonus "));
        Doc d = receipt(w, p, "SF-1", today());
        long main = batch(w, p, "SF-1", false, "KR", d.line(), 10);
        long bonus = batch(w, p, "SF-1", true, "KR", d.line(), 2);
        long openingBonus = batch(w, p, "sf-1", true, "BQ", null, 3);
        long alone = batch(w, p, "SF-9", true, "BQ", null, 4);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());

        String n1 = rnd("B1-");
        long c1 = upload(wm, p, n1, today().plusYears(1), main);
        for (long b : new long[] {main, bonus, openingBonus}) {
            card(wm, b).andExpect(status().isOk()).andExpect(jsonPath("$.row.certificate.id").value((int) c1))
                    .andExpect(jsonPath("$.row.status").value("OK"));
        }
        card(wm, alone).andExpect(jsonPath("$.row.status").value("NONE"));

        // Bonus tanlab yuklansa ham — asl partiyaga yoziladi, ikkalasi yangisini koʻradi
        long c2 = upload(wm, p, rnd("B2-"), today().plusYears(2), bonus);
        card(wm, main).andExpect(jsonPath("$.row.certificate.id").value((int) c2)).andExpect(jsonPath("$.history", hasSize(1)));
        card(wm, bonus).andExpect(jsonPath("$.row.certificate.id").value((int) c2))
                .andExpect(jsonPath("$.history[*].certificate.number", contains(n1)));
        assertThat(jdbc.sql("SELECT count(*) FROM batch_certificate WHERE batch_id = :b").param("b", bonus).query(Long.class).single()).isZero();

        // Asl partiyasi yoʻq bonus — oʻziniki
        long c3 = upload(wm, p, rnd("B3-"), today().plusYears(1), alone);
        card(wm, alone).andExpect(jsonPath("$.row.certificate.id").value((int) c3));
        card(wm, main).andExpect(jsonPath("$.row.certificate.id").value((int) c2));
    }

    /** Bonus oldin kirib oʻz sertifikatini olgan, asl partiya keyin kirgan: yangisi yuklanganda bonusniki ham tarixga oʻtadi. */
    @Test
    void bonusOwnCertificateGoesToHistoryWhenOriginalArrivesLater() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Keyin "));
        long bonus = batch(w, p, "LT-1-B", true, "BQ", null, 3);
        long otherBonus = batch(w, p, "LT-2-B", true, "BQ", null, 3);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());
        String own = rnd("L1-");
        long c1 = upload(wm, p, own, today().plusYears(1), bonus, otherBonus);

        long main = batch(w, p, "LT-1", false, "BQ", null, 10);
        card(wm, bonus).andExpect(jsonPath("$.row.certificate.id").value((int) c1));
        long c2 = upload(wm, p, rnd("L2-"), today().plusYears(2), main);
        card(wm, bonus).andExpect(jsonPath("$.row.certificate.id").value((int) c2))
                .andExpect(jsonPath("$.history[*].certificate.number", contains(own)));
        assertThat(jdbc.sql("SELECT count(*) FROM batch_certificate WHERE batch_id = :b AND replaced_at IS NULL").param("b", bonus)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT old_value::text FROM audit_log WHERE action = 'certificate.upload' AND entity_id = :id")
                .param("id", String.valueOf(c2)).query(String.class).single()).contains(own);
        // Boshqa seriyaning bonusi tegilmaydi
        card(wm, otherBonus).andExpect(jsonPath("$.row.certificate.id").value((int) c1)).andExpect(jsonPath("$.batches", contains("LT-2-B")));
    }

    @Test
    void historyIsLimitedAndControlCharactersInSearchAreSafe() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Chegara "));
        long b = batch(w, p, "LM-1", false, "BQ", null, 5);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());
        for (int i = 0; i <= Certificates.MAX_HISTORY; i++) {
            upload(wm, p, "LM-N" + i, today().plusYears(1), b);
        }
        send(wm, p, "LM-ortiq", LocalDate.of(2025, 1, 10), today().plusYears(1), pdf("a.pdf"), b).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("certificate.historyLimit"));
        card(wm, b).andExpect(jsonPath("$.row.certificate.number").value("LM-N" + Certificates.MAX_HISTORY))
                .andExpect(jsonPath("$.history", hasSize(Certificates.MAX_HISTORY)));

        list(wm, "q", "LM-1\u0000").andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(URL + "/products").param("q", "\u0000").cookie(wm)).andExpect(status().isOk());
    }

    @Test
    void replacementKeepsHistoryAndAudit() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Tarix "));
        long a = batch(w, p, "IB-1", false, "BQ", null, 10);
        long b = batch(w, p, "IB-2", false, "BQ", null, 10);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());
        String oldNumber = rnd("T1-");
        long c1 = upload(wm, p, oldNumber, today().plusDays(5), a, b);
        card(wm, a).andExpect(jsonPath("$.batches", contains("IB-1", "IB-2"))).andExpect(jsonPath("$.history", hasSize(0)));
        // Ikki marta bosish — ikkinchi yozuv yaratilmaydi
        send(wm, p, oldNumber, LocalDate.of(2025, 1, 10), today().plusDays(5), pdf("sert.pdf"), a, b).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("certificate.alreadyAttached"));

        long c2 = upload(wm, p, rnd("T2-"), today().plusYears(1), a);
        card(wm, a).andExpect(jsonPath("$.row.certificate.id").value((int) c2)).andExpect(jsonPath("$.batches", contains("IB-1")))
                .andExpect(jsonPath("$.history", hasSize(1))).andExpect(jsonPath("$.history[0].certificate.id").value((int) c1))
                .andExpect(jsonPath("$.history[0].replacedBy").value("Sinov WAREHOUSE_MANAGER"));
        card(wm, b).andExpect(jsonPath("$.row.certificate.id").value((int) c1)).andExpect(jsonPath("$.batches", contains("IB-2")));
        // Eski fayl ham ochiladi
        mvc.perform(get(URL + "/" + c1 + "/file").cookie(wm)).andExpect(status().isOk()).andExpect(content().bytes(PDF));
        String audit = jdbc.sql("SELECT old_value::text FROM audit_log WHERE action = 'certificate.upload' AND entity_id = :id")
                .param("id", String.valueOf(c2)).query(String.class).single();
        assertThat(audit).contains(oldNumber);

        // Bazada: tarix va fayl oʻzgarmaydi
        assertThatThrownBy(() -> jdbc.sql("UPDATE batch_certificate SET replaced_at = NULL, replaced_by = NULL WHERE batch_id = :b")
                .param("b", a).update()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM batch_certificate WHERE batch_id = :b").param("b", a).update())
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE product_certificate SET number = 'X' WHERE id = :c").param("c", c1).update())
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void permissionsAndBranchScope() throws Exception {
        Place w1 = place(branch());
        Place w2 = place(branch());
        long p = product(rnd("Sert Filial "));
        long shared = batch(w1, p, "OM-1", false, "BQ", null, 5);
        tx.executeWithoutResult(s -> ledger.post(new DocRef("BQ", 1, "BQ-SRT-000002"), List.of(Move.in(w2.zone(), shared, 40))));
        long only1 = batch(w1, p, "OM-2", false, "BQ", null, 6);
        Cookie wm1 = loginAs("WAREHOUSE_MANAGER", w1.branch());
        Cookie wm2 = loginAs("WAREHOUSE_MANAGER", w2.branch());
        long c = upload(wm1, p, rnd("F1-"), today().plusYears(1), shared);

        // Sertifikat ikkinchi filialga ham koʻrinadi, soni esa — oʻziniki; begona partiya koʻrinmaydi
        list(wm2, "inStock", "false").andExpect(jsonPath("$.items[*].batchId", contains((int) shared))).andExpect(jsonPath("$.items[0].qty").value(40))
                .andExpect(jsonPath("$.items[0].certificate.id").value((int) c));
        list(wm1, "tab", "OK").andExpect(jsonPath("$.items[0].qty").value(5));
        list(wm2, "branchId", String.valueOf(w1.branch())).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(URL + "/" + c + "/file").cookie(wm2)).andExpect(status().isOk());
        card(wm2, only1).andExpect(status().isNotFound());
        send(wm2, p, "X", LocalDate.of(2025, 1, 1), today(), pdf("a.pdf"), only1).andExpect(status().isNotFound());
        mvc.perform(get(URL + "/products/" + p + "/batches").cookie(wm2)).andExpect(jsonPath("$", hasSize(1)));

        // Direktor — hamma filial jami
        Cookie director = loginAs("DIRECTOR", w1.branch());
        card(director, shared).andExpect(jsonPath("$.row.qty").value(45));
        upload(director, p, rnd("F2-"), today().plusYears(1), only1);
        upload(loginAs("ADMIN", w1.branch()), p, rnd("F3-"), today().plusYears(1), only1);

        // Koʻrish bor, yuklash yoʻq
        Cookie manager = loginAs("BRANCH_MANAGER", w1.branch());
        list(manager);
        send(manager, p, "X", LocalDate.of(2025, 1, 1), today(), pdf("a.pdf"), only1).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/products").cookie(manager)).andExpect(status().isForbidden());
        // stock.view yoʻq rol — hech narsa
        String noStock = jdbc.sql("""
                SELECT r.code FROM role r WHERE r.system AND NOT EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = r.id
                  AND rp.permission_key = 'stock.view') ORDER BY r.id LIMIT 1""").query(String.class).single();
        Cookie blind = loginAs(noStock, w1.branch());
        mvc.perform(get(URL).cookie(blind)).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/" + c + "/file").cookie(blind)).andExpect(status().isForbidden());
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
    }

    @Test
    void closedWithoutFeatureOrPharmaModule() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Kalit "));
        long b = batch(w, p, "KL-1", false, "BQ", null, 5);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());
        long c = upload(wm, p, rnd("K1-"), today().plusYears(1), b);
        for (String[] k : new String[][] {{"new_features", "feature.off"}, {"mod_pharma", "module.off"}}) {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = :k").param("k", k[0]).update();
            for (String url : new String[] {"", "/options", "/products", "/products/" + p + "/batches", "/batches/" + b, "/" + c + "/file"}) {
                mvc.perform(get(URL + url).cookie(wm)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(k[1]));
            }
            send(wm, p, "X", LocalDate.of(2025, 1, 1), today(), pdf("a.pdf"), b).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(k[1]));
            jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = :k").param("k", k[0]).update();
        }
        card(wm, b).andExpect(status().isOk()).andExpect(jsonPath("$.row.certificate.id").value((int) c));
    }

    @Test
    void fileAndFieldChecks() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Fayl "));
        long other = product(rnd("Sert Boshqa "));
        long b = batch(w, p, "FL-1", false, "BQ", null, 5);
        long foreign = batch(w, other, "FL-2", false, "BQ", null, 5);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());
        LocalDate from = LocalDate.of(2025, 1, 1);
        LocalDate to = today().plusYears(1);

        // Soxta kengaytma va Content-Type, boʻsh, katta fayl
        code(send(wm, p, "N1", from, to, new MockMultipartFile("file", "sert.pdf", "application/pdf",
                "<html><script>1</script>".getBytes(StandardCharsets.UTF_8)), b), "certificate.fileType");
        code(send(wm, p, "N1", from, to, new MockMultipartFile("file", "a.webp", "image/webp",
                "RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII)), b), "certificate.fileType");
        code(send(wm, p, "N1", from, to, null, b), "certificate.fileRequired");
        code(send(wm, p, "N1", from, to, new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[0]), b), "certificate.fileRequired");
        byte[] big = Arrays.copyOf(PDF, 10 * 1024 * 1024 + 1);
        code(send(wm, p, "N1", from, to, new MockMultipartFile("file", "a.pdf", "application/pdf", big), b), "certificate.fileTooLarge");

        code(send(wm, p, " ", from, to, pdf("a.pdf"), b), "certificate.numberRequired");
        code(send(wm, p, "9".repeat(65), from, to, pdf("a.pdf"), b), "certificate.numberTooLong");
        code(send(wm, p, "N1", today().plusDays(1), to, pdf("a.pdf"), b), "certificate.issuedInFuture");
        code(send(wm, p, "N1", from, from.minusDays(1), pdf("a.pdf"), b), "certificate.validBeforeIssued");
        code(send(wm, p, "N1", from, LocalDate.of(2101, 1, 1), pdf("a.pdf"), b), "certificate.validTooFar");
        code(send(wm, p, "N1", from, to, pdf("a.pdf")), "certificate.batchesRequired");
        code(send(wm, p, "N1", from, to, pdf("a.pdf"), b, foreign), "certificate.batchProductMismatch");
        assertThat(jdbc.sql("SELECT count(*) FROM batch_certificate WHERE batch_id IN (:b, :f)").param("b", b).param("f", foreign)
                .query(Long.class).single()).isZero();

        // Aynan 10 MB va PNG «.exe» nomi bilan — turi mazmunidan, xavfsiz sarlavhalar
        byte[] png = Arrays.copyOf(new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}, 10 * 1024 * 1024);
        String json = send(wm, p, rnd("N2-"), from, to, new MockMultipartFile("file", "..\\sert.exe", "text/html", png), b)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        int id = JsonPath.read(json, "$.id");
        mvc.perform(get(URL + "/" + id + "/file").cookie(wm)).andExpect(status().isOk()).andExpect(content().contentType("image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", containsString("sandbox")))
                .andExpect(header().string("Content-Disposition", containsString("inline")))
                .andExpect(header().string("Content-Disposition", containsString("sert.png")));
        mvc.perform(get(URL + "/" + id + "/file").param("download", "true").cookie(wm))
                .andExpect(header().string("Content-Disposition", containsString("attachment")));
        mvc.perform(get(URL + "/999999999/file").cookie(wm)).andExpect(status().isNotFound());
    }

    private static void code(ResultActions r, String code) throws Exception {
        r.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(code));
    }

    @Test
    void parallelReplacementLeavesOneCurrent() throws Exception {
        Place w = place(branch());
        long p = product(rnd("Sert Parallel "));
        long a = batch(w, p, "PL-1", false, "BQ", null, 5);
        long b = batch(w, p, "PL-2", false, "BQ", null, 5);
        Cookie wm = loginAs("WAREHOUSE_MANAGER", w.branch());
        int n = 6;
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = TestTenants.pool(n);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String number = rnd("P" + i + "-");
                // Partiyalar teskari tartibda ham — deadlock boʻlmasin
                long[] order = i % 2 == 0 ? new long[] {a, b} : new long[] {b, a};
                results.add(pool.submit(() -> {
                    go.await();
                    return send(wm, p, number, LocalDate.of(2025, 1, 1), today().plusYears(1), pdf("p.pdf"), order).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            for (Future<Integer> f : results) {
                assertThat(f.get()).isEqualTo(201);
            }
        } finally {
            pool.shutdownNow();
        }
        for (long x : new long[] {a, b}) {
            assertThat(jdbc.sql("SELECT count(*) FROM batch_certificate WHERE batch_id = :b AND replaced_at IS NULL").param("b", x)
                    .query(Long.class).single()).isEqualTo(1);
            card(wm, x).andExpect(jsonPath("$.history", hasSize(n - 1)));
        }
    }
}
