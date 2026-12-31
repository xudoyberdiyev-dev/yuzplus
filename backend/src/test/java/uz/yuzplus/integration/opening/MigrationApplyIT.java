package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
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
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.Warehouses;

/**
 * KOʻCH-3: {@code POST /api/migration/runs/{id}/apply} — toʻliq koʻchirish (mahsulot + mijoz + taʼminotchi + tovar + qarz + kassa) bitta
 * tranzaksiyada; takror qoʻllash — dublikat yoʻq, qoralama almashtiriladi; xato boʻlsa hech narsa yozilmaydi (mahsulot ham); ikki
 * parallel qoʻllash — bittasi muvaffaqiyatli, ikkinchisi aniq xato; fayl almashtirilsa — xato.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class MigrationApplyIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String IKPU = "12345678901234567";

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
    uz.yuzplus.catalog.CatalogImport catalog;

    @BeforeEach
    void on() {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
    }

    @AfterEach
    void off() {
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
    }

    private record Place(long branchId, String code, long warehouseId, String warehouse, String cash) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'KOʻCH sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(600_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        String name = "KOʻCH ombor " + code;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, name, null, Set.of()));
        String cash = "Kassa K" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, :n)")
                .param("b", b)
                .param("c", "K" + UUID.randomUUID().toString().substring(0, 8))
                .param("n", cash)
                .update();
        return new Place(b, code, w.id(), name, cash);
    }

    private Cookie loginAs(String role) throws Exception {
        String login = "kq" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, NULL, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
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

    private static String tin() {
        return String.valueOf(300_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L));
    }

    private static void sheet(XSSFWorkbook wb, String name, List<String> header, List<List<String>> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Sheet s = wb.createSheet(name);
        List<List<String>> all = new ArrayList<>();
        all.add(header);
        all.addAll(rows);
        for (int i = 0; i < all.size(); i++) {
            Row r = s.createRow(i);
            for (int c = 0; c < all.get(i).size(); c++) {
                r.createCell(c).setCellValue(all.get(i).get(c));
            }
        }
    }

    /** Bitta fayl: mahsulot (shtrix-kod bilan), mijoz, taʼminotchi, shu mahsulotning tovar qoldigʻi, mijoz qarzi, kassa. */
    private static byte[] file(Place p, String tag, String barcode, String customer, String supplier, String goodsBranch) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Mahsulotlar", List.of("Mahsulot nomi", "Klassifikator", "Ishlab chiqaruvchi", "Toifa", "MXIK", "Farm ID", "Shtrix kod"),
                    List.of(List.of("KOʻCH dori " + tag, "Paracetamol", "KOʻCH zavod " + tag, "KOʻCH toifa " + tag, IKPU, "F" + tag, barcode)));
            sheet(wb, "Mijozlar", List.of("STIR", "Mijoz nomi"), customer == null ? List.of() : List.of(List.of(customer, "KOʻCH mijoz " + tag)));
            sheet(wb, "Taʼminotchilar", List.of("STIR", "Nomi"), supplier == null ? List.of() : List.of(List.of(supplier, "KOʻCH YB " + tag)));
            sheet(wb, "Tovar", List.of("Filial", "Ombor", "Shtrix kod", "Partiya", "Yaroqlilik", "Tannarx", "Soni"),
                    goodsBranch == null ? List.of() : List.of(List.of(goodsBranch, p.warehouse(), barcode, "P-" + tag, "30.09.2028", "1200", "10")));
            sheet(wb, "Mijozlar qarzi", List.of("Filial", "STIR", "Mijoz", "Summa"),
                    customer == null || goodsBranch == null ? List.of() : List.of(List.of(p.code(), customer, "", "150000")));
            sheet(wb, "Kassa va bank", List.of("Filial", "Hisob", "Summa"),
                    goodsBranch == null ? List.of() : List.of(List.of(p.code(), p.cash(), "1000000")));
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static final String PLAN = """
            {"sheets":[
              {"file":0,"sheet":"Mahsulotlar","kind":"PRODUCTS","headerRow":1,
               "mapping":{"name":0,"classifier":1,"maker":2,"cat":3,"ikpu":4,"farmId":5,"barcode":6}},
              {"file":0,"sheet":"Mijozlar","kind":"CUSTOMERS","headerRow":1,"mapping":{"stir":0,"cname":1}},
              {"file":0,"sheet":"Taʼminotchilar","kind":"SUPPLIERS","headerRow":1,"mapping":{"stir":0,"cname":1}}
            ]}""";

    private static final String PRODUCTS_ONLY = """
            {"sheets":[{"file":0,"sheet":"Mahsulotlar","kind":"PRODUCTS","headerRow":1,
               "mapping":{"name":0,"classifier":1,"maker":2,"cat":3,"ikpu":4,"farmId":5,"barcode":6}}]}""";

    private static MockMultipartFile xlsx(byte[] bytes) {
        return new MockMultipartFile("files", "smartup.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);
    }

    private long start(Cookie session, byte[] file) throws Exception {
        MvcResult r = mvc.perform(multipart("/api/migration/runs").file(xlsx(file)).param("source", "SMARTUP")
                        .param("date", LocalDate.now(ZoneId.of("Asia/Tashkent")).toString()).with(csrf()).cookie(session))
                .andExpect(status().isCreated())
                .andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    /** Ustun moslash bilan tekshirish: shu fayldagi yangi mahsulot va kontragentlar qoldiq/qarz tekshiruvida «topildi». */
    private ResultActions startWithPlan(Cookie session, byte[] file, String plan) throws Exception {
        MockMultipartFile planPart = new MockMultipartFile("plan", "plan.json", "application/json", plan.getBytes(StandardCharsets.UTF_8));
        return mvc.perform(multipart("/api/migration/runs").file(xlsx(file)).file(planPart).param("source", "SMARTUP")
                .param("date", LocalDate.now(ZoneId.of("Asia/Tashkent")).toString()).with(csrf()).cookie(session));
    }

    private ResultActions apply(Cookie session, long run, byte[] file, String plan, String mode) throws Exception {
        MockMultipartFile planPart = new MockMultipartFile("plan", "plan.json", "application/json", plan.getBytes(StandardCharsets.UTF_8));
        return mvc.perform(multipart("/api/migration/runs/" + run + "/apply").file(xlsx(file)).file(planPart).param("mode", mode)
                        .with(csrf()).cookie(session))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private long count(String sql, Object param) {
        return jdbc.sql(sql).param("x", param).query(Long.class).single();
    }

    @Test
    void fullMigrationInOneTransactionAndRepeatDoesNotDuplicate() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String barcode = "KOCH-" + tag;
        String customer = tin();
        String supplier = tin();
        byte[] file = file(p, tag, barcode, customer, supplier, p.code());

        // Mosliksiz — tovar va qarz qatorlari «katalogda yoʻq» (mahsulot va mijoz hali yaratilmagan)
        start(director, file);
        startWithPlan(director, file, PLAN)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.opening[0].errors").isEmpty())
                .andExpect(jsonPath("$.canApply").value(true));

        MvcResult checked = startWithPlan(director, file, PLAN).andExpect(status().isCreated()).andReturn();
        long run = ((Number) JsonPath.read(checked.getResponse().getContentAsString(), "$.id")).longValue();
        // Qoʻllashdan oldin solishtirish yoʻq
        mvc.perform(get("/api/migration/runs/" + run + "/reconcile").cookie(director)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("migration.notApplied"));
        apply(director, run, file, PLAN, "DRAFT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.catalog[0].kind").value("PRODUCTS"))
                .andExpect(jsonPath("$.catalog[0].created").value(1))
                .andExpect(jsonPath("$.catalog[1].kind").value("CUSTOMERS"))
                .andExpect(jsonPath("$.catalog[1].created").value(1))
                .andExpect(jsonPath("$.catalog[2].kind").value("SUPPLIERS"))
                .andExpect(jsonPath("$.catalog[2].created").value(1))
                .andExpect(jsonPath("$.documents.length()").value(3));

        assertThat(count("SELECT count(*) FROM product_barcode WHERE barcode = :x", barcode)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM counterparty WHERE tin = :x AND is_customer", customer)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM counterparty WHERE tin = :x AND is_supplier", supplier)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x", p.warehouseId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM migration_run_doc WHERE run_id = :x", run)).isEqualTo(3);
        assertThat(jdbc.sql("SELECT status FROM migration_run WHERE id = :x").param("x", run).query(String.class).single()).isEqualTo("APPLIED");
        assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'migration.apply' AND entity_id = :x", String.valueOf(run))).isEqualTo(1);
        // Yakuniy solishtirish: manba = dastur (tovar 10 dona × 1 200,00; mijoz qarzi 150 000,00; kassa 1 000 000,00)
        mvc.perform(get("/api/migration/runs/" + run + "/reconcile").cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.match").value(true))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[0].section").value("GOODS"))
                .andExpect(jsonPath("$.rows[0].programQty").value(10))
                .andExpect(jsonPath("$.rows[0].programAmount").value("12000.00"))
                .andExpect(jsonPath("$.rows[0].document").isString());

        // Shu run qayta qoʻllanmaydi
        apply(director, run, file, PLAN, "DRAFT").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("migration.alreadyApplied"));

        // Yangi run, shu fayl: mahsulot va kontragentlar takror yaratilmaydi (mavjudga tegilmaydi), qoralama almashtiriladi, keyin oʻtkaziladi
        long again = start(director, file);
        apply(director, again, file, PLAN, "POST")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.catalog[0].created").value(0))
                .andExpect(jsonPath("$.catalog[0].skipped").value(1))
                .andExpect(jsonPath("$.catalog[1].created").value(0))
                .andExpect(jsonPath("$.catalog[2].created").value(0))
                .andExpect(jsonPath("$.issues[0].kind").value("PRODUCTS"))
                .andExpect(jsonPath("$.issues[0].row").value(2));
        assertThat(count("SELECT count(*) FROM product_barcode WHERE barcode = :x", barcode)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM counterparty WHERE tin = :x", customer)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x", p.warehouseId())).isEqualTo(1);

        // Uchinchi marta — BQ allaqachon oʻtkazilgan: xato, hech narsa yozilmaydi, run CHECKED qoladi
        long third = start(director, file);
        apply(director, third, file, PLAN, "DRAFT").andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT status FROM migration_run WHERE id = :x").param("x", third).query(String.class).single()).isEqualTo("CHECKED");
    }

    @Test
    void errorInOpeningSheetsRollsBackProductsToo() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String barcode = "KOCH-" + tag;
        // Tovar qatorida filial yoʻq — BQ1 xatosi
        byte[] file = file(p, tag, barcode, null, null, "YOQ" + tag);
        long run = start(director, file);
        apply(director, run, file, PRODUCTS_ONLY, "DRAFT").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("openingImport.hasErrors"));
        assertThat(count("SELECT count(*) FROM product_barcode WHERE barcode = :x", barcode)).isZero();
        assertThat(count("SELECT count(*) FROM product WHERE name = :x", "KOʻCH dori " + tag)).isZero();
        assertThat(jdbc.sql("SELECT status FROM migration_run WHERE id = :x").param("x", run).query(String.class).single()).isEqualTo("CHECKED");

        // Fayl almashtirilsa — tekshirilmagan fayl qoʻllanmaydi
        byte[] other = file(p, tag + "x", barcode + "x", null, null, null);
        apply(director, run, other, PRODUCTS_ONLY, "DRAFT").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("migration.filesChanged"));
    }

    @Test
    void twoParallelAppliesOneWinsOtherGetsClearError() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        byte[] file = file(p, tag, "KOCH-" + tag, null, null, null);
        long run = start(director, file);
        Callable<Integer> task = () -> apply(director, run, file, PRODUCTS_ONLY, "DRAFT").andReturn().getResponse().getStatus();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = pool.submit(task);
            Future<Integer> b = pool.submit(task);
            assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdown();
        }
        assertThat(count("SELECT count(*) FROM product WHERE name = :x", "KOʻCH dori " + tag)).isEqualTo(1);
    }

    /** Run qatori boshqa tranzaksiyada qulflangan boʻlsa — qoʻllash kutmaydi: darhol 409; qulf boʻshagach — oʻtadi. */
    @Test
    void applyDoesNotWaitForLockedRun() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        byte[] file = file(p, tag, "KOCHL-" + tag, null, null, null);
        long run = start(director, file);
        ExecutorService pool = uz.yuzplus.TestTenants.pool(1);
        try {
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(st -> {
                jdbc.sql("SELECT id FROM migration_run WHERE id = :id FOR UPDATE").param("id", run).query(Long.class).single();
                locked.countDown();
                try {
                    assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            long t0 = System.nanoTime();
            apply(director, run, file, PRODUCTS_ONLY, "DRAFT").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("migration.applyInProgress"));
            assertThat((System.nanoTime() - t0) / 1_000_000L).isLessThan(3_000L);
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            apply(director, run, file, PRODUCTS_ONLY, "DRAFT").andExpect(status().isOk());
            apply(director, run, file, PRODUCTS_ONLY, "DRAFT").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("migration.alreadyApplied"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sectionRightsAndAccess() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        byte[] file = file(p, tag, "KOCH-" + tag, null, null, null);
        long run = start(director, file);
        // Boshqa rol (migration.run yoʻq) — yopiq
        Cookie accountant = loginAs("ACCOUNTANT");
        apply(accountant, run, file, PRODUCTS_ONLY, "DRAFT").andExpect(status().isForbidden());
        // Notoʻgʻri varaq turi — tushunarli xato
        apply(director, run, file, PRODUCTS_ONLY.replace("\"PRODUCTS\"", "\"GOODS\""), "DRAFT").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("migration.badSheet"));
        apply(director, run, file, PRODUCTS_ONLY.replace("Mahsulotlar", "Yoʻq varaq"), "DRAFT").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("migration.badSheet"));
        apply(director, 999_999_999L, file, PRODUCTS_ONLY, "DRAFT").andExpect(status().isNotFound());
    }

    private XSSFWorkbook xlsxBody(MvcResult r) throws Exception {
        assertThat(r.getResponse().getContentType()).startsWith("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        return new XSSFWorkbook(new java.io.ByteArrayInputStream(r.getResponse().getContentAsByteArray()));
    }

    @Test
    void missingProductsAndErrorsFiles() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String barcode = "KOCH-" + tag;
        byte[] file = file(p, tag, barcode, null, null, p.code());
        MvcResult started = mvc.perform(multipart("/api/migration/runs").file(xlsx(file)).param("source", "TEMPLATE")
                        .param("date", LocalDate.now(ZoneId.of("Asia/Tashkent")).toString()).with(csrf()).cookie(director))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.missingProducts").value(1))
                .andReturn();
        long run = ((Number) JsonPath.read(started.getResponse().getContentAsString(), "$.id")).longValue();
        startWithPlan(director, file, PRODUCTS_ONLY).andExpect(status().isCreated()).andExpect(jsonPath("$.missingProducts").value(0));

        // Katalogda yoʻq mahsulot — mahsulot shabloni ustunlarida, shtrix-kod va nom toʻldirilgan
        MvcResult missing = mvc.perform(multipart("/api/migration/runs/" + run + "/missing-products").file(xlsx(file)).with(csrf())
                        .cookie(director))
                .andExpect(status().isOk())
                .andReturn();
        try (XSSFWorkbook wb = xlsxBody(missing)) {
            Sheet s = wb.getSheet("Mahsulotlar");
            assertThat(s.getLastRowNum()).isEqualTo(1);
            assertThat(s.getRow(1).getCell(5).getStringCellValue()).isEqualTo(barcode);
        }
        // Mahsulot varagʻi moslangan boʻlsa — yetishmayotgani yoʻq
        MockMultipartFile planPart = new MockMultipartFile("plan", "plan.json", "application/json", PRODUCTS_ONLY.getBytes(StandardCharsets.UTF_8));
        MvcResult none = mvc.perform(multipart("/api/migration/runs/" + run + "/missing-products").file(xlsx(file)).file(planPart).with(csrf())
                        .cookie(director))
                .andExpect(status().isOk())
                .andReturn();
        try (XSSFWorkbook wb = xlsxBody(none)) {
            assertThat(wb.getSheet("Mahsulotlar").getLastRowNum()).isZero();
        }

        // Xatolar fayli: asl qator + «Xato» ustuni
        MockMultipartFile errors = new MockMultipartFile("errors", "errors.json", "application/json",
                "{\"errors\":[{\"file\":0,\"sheet\":\"Tovar\",\"row\":2,\"message\":\"Mahsulot topilmadi\"}]}".getBytes(StandardCharsets.UTF_8));
        MvcResult err = mvc.perform(multipart("/api/migration/runs/" + run + "/errors").file(xlsx(file)).file(errors).with(csrf()).cookie(director))
                .andExpect(status().isOk())
                .andReturn();
        try (XSSFWorkbook wb = xlsxBody(err)) {
            Sheet s = wb.getSheet("Tovar");
            assertThat(s.getRow(1).getCell(2).getStringCellValue()).isEqualTo(barcode);
            assertThat(s.getRow(1).getCell(7).getStringCellValue()).isEqualTo("Mahsulot topilmadi");
        }
        // Boshqa fayl — tekshirilmagan fayl uchun fayl berilmaydi
        mvc.perform(multipart("/api/migration/runs/" + run + "/errors").file(xlsx(file(p, tag + "y", barcode, null, null, null))).file(errors)
                        .with(csrf()).cookie(director))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("migration.filesChanged"));
    }

    // ===== 10b: sinovchi topgan xatolar =====

    private static final List<String> GOODS = List.of("Filial", "Ombor", "Mahsulot kodi", "Shtrix kod", "Partiya", "Yaroqlilik", "Tannarx", "Soni", "Bonus");

    private static final String CODES_PLAN = """
            {"sheets":[{"file":0,"sheet":"Mahsulotlar","kind":"PRODUCTS","headerRow":1,
               "mapping":{"code":0,"name":1,"classifier":2,"maker":3,"cat":4,"ikpu":5,"farmId":6,"barcode":7}}]}""";

    private static final String NO_PLAN = "{\"sheets\":[]}";

    private static byte[] book(List<List<String>> products, List<List<String>> goods, boolean emptyGoods) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Mahsulotlar", List.of("Kod", "Mahsulot nomi", "Klassifikator", "Ishlab chiqaruvchi", "Toifa", "MXIK", "Farm ID", "Shtrix kod"),
                    products);
            sheet(wb, "Tovar", GOODS, goods);
            if (emptyGoods) {
                Row r = wb.createSheet("Tovar").createRow(0);
                for (int i = 0; i < GOODS.size(); i++) {
                    r.createCell(i).setCellValue(GOODS.get(i));
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static List<String> card(String code, String tag, String barcode) {
        return List.of(code, "KOʻCH dori " + tag, "Paracetamol", "KOʻCH zavod " + tag, "KOʻCH toifa " + tag, IKPU, "F" + tag, barcode);
    }

    private static List<String> stock(Place p, String code, String barcode, String batch, String cost, String qty, String bonus) {
        return List.of(p.code(), p.warehouse(), code, barcode, batch, "30.09.2028", cost, qty, bonus);
    }

    private static String tag() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    private long id(ResultActions r) throws Exception {
        return ((Number) JsonPath.read(r.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    private ResultActions reconcile(Cookie s, long run) throws Exception {
        return mvc.perform(get("/api/migration/runs/" + run + "/reconcile").cookie(s)).andExpect(status().isOk());
    }

    @Test
    void oldSmartUpCodeLinksGoodsToCreatedProductAlsoOnRepeat() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        String old = "7" + ThreadLocalRandom.current().nextInt(100, 999);
        byte[] file = book(List.of(card(old, tag, "KOCH-" + tag)), List.of(stock(p, old, "", "SU-1", "1000", "10", "")), false);
        // Ikkinchi marta — mahsulot allaqachon bor (oʻtkazib yuboriladi), eski kod shtrix-kod orqali oʻsha mahsulotga bogʻlanadi
        for (int i = 0; i < 2; i++) {
            long run = id(startWithPlan(director, file, CODES_PLAN).andExpect(jsonPath("$.canApply").value(true)));
            apply(director, run, file, CODES_PLAN, "DRAFT").andExpect(status().isOk()).andExpect(jsonPath("$.catalog[0].created").value(1 - i));
            reconcile(director, run).andExpect(jsonPath("$.match").value(true));
            assertThat(jdbc.sql("""
                    SELECT p.name FROM opening_balance_line l JOIN opening_balance o ON o.id = l.opening_id JOIN product p ON p.id = l.product_id
                    WHERE o.warehouse_id = :w""").param("w", p.warehouseId()).query(String.class).list()).containsExactly("KOʻCH dori " + tag);
        }
    }

    @Test
    void sameOldCodeOnTwoProductsIsRowErrorNotGuess() throws Exception {
        Place p = place();
        String a = tag();
        String b = tag();
        byte[] file = book(List.of(card("1045x", a, "KOCH-" + a), card("1045x", b, "KOCH-" + b)),
                List.of(stock(p, "1045x", "", "SU-1", "1000", "10", "")), false);
        startWithPlan(loginAs("DIRECTOR"), file, CODES_PLAN).andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.opening[0].errors[0].row").value(2));
    }

    @Test
    void fileCodeOfNewProductEqualToForeignCatalogCodeIsAmbiguous() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String taken = seedProduct(director, tag());
        // Fayldagi kod bazada BOSHQA mahsulotniki: yangi karta boshqa kod oladi; qoldiqdagi shu kod — ikki mahsulotga mos (taxmin yoʻq)
        String second = tag();
        blocked(director, p, book(List.of(card(taken, second, "KOCH-" + second)), List.of(stock(p, taken, "", "SU-1", "1000", "10", "")), false),
                CODES_PLAN, "bir necha mahsulotga");
        // Shtrix-kod yozilgan boʻlsa — u hal qiladi: qoldiq yangi kartaga
        byte[] file = book(List.of(card(taken, second, "KOCH-" + second)), List.of(stock(p, taken, "KOCH-" + second, "SU-1", "1000", "10", "")),
                false);
        apply(director, id(startWithPlan(director, file, CODES_PLAN).andExpect(jsonPath("$.canApply").value(true))), file, CODES_PLAN, "DRAFT")
                .andExpect(status().isOk());
        assertThat(jdbc.sql("""
                SELECT p.name FROM opening_balance_line l JOIN opening_balance o ON o.id = l.opening_id JOIN product p ON p.id = l.product_id
                WHERE o.warehouse_id = :w""").param("w", p.warehouseId()).query(String.class).list()).containsExactly("KOʻCH dori " + second);
    }

    @Test
    void onlyProductsWithEmptyGoodsSheet() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        byte[] file = book(List.of(card("", tag, "KOCH-" + tag)), List.of(), true);
        long run = id(startWithPlan(director, file, CODES_PLAN).andExpect(jsonPath("$.canApply").value(true)));
        apply(director, run, file, CODES_PLAN, "DRAFT").andExpect(status().isOk()).andExpect(jsonPath("$.catalog[0].created").value(1))
                .andExpect(jsonPath("$.documents.length()").value(0));
        // Hech qayerda maʼlumot yoʻq — aniq xato
        startWithPlan(director, book(List.of(), List.of(), true), NO_PLAN).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("openingImport.noSheets"));
    }

    /**
     * Koʻp faylli koʻchirish: hujjatlar fayllar yuklanish tartibidan qatʼi nazar bitta umumiy tartibda yaratiladi va oʻtkaziladi —
     * tovar (filial, ombor tartibida) → pul → qarz. Kassa fayli birinchi yuklansa ham, natija va hujjatlar bir xil.
     */
    @Test
    void manyFilesAreAppliedInOneCommonOrder() throws Exception {
        Place p1 = place();
        Place p2 = place();
        Place lo = p1.branchId() < p2.branchId() ? p1 : p2;
        Place hi = lo == p1 ? p2 : p1;
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        byte[] seed = book(List.of(card("", tag, "KOCH-" + tag)), List.of(), false);
        apply(director, id(startWithPlan(director, seed, CODES_PLAN)), seed, CODES_PLAN, "DRAFT").andExpect(status().isOk());
        byte[] cash;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Kassa va bank", List.of("Filial", "Hisob", "Summa"), List.of(List.of(lo.code(), lo.cash(), "250000")));
            wb.write(out);
            cash = out.toByteArray();
        }
        byte[] goods = book(List.of(), List.of(stock(hi, "", "KOCH-" + tag, "O-1", "1000", "3", ""),
                stock(lo, "", "KOCH-" + tag, "O-1", "1000", "4", "")), false);
        List<String> expected = List.of("GOODS:" + lo.warehouse(), "GOODS:" + hi.warehouse(), "MONEY:null");

        List<List<Integer>> ids = new ArrayList<>();
        for (List<byte[]> files : List.of(List.of(cash, goods), List.of(goods, cash))) {
            var start = multipart("/api/migration/runs");
            files.forEach(b -> start.file(xlsx(b)));
            MvcResult r = mvc.perform(start.param("source", "SMARTUP").param("date", LocalDate.now(ZoneId.of("Asia/Tashkent")).toString())
                    .with(csrf()).cookie(director)).andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(true)).andReturn();
            long run = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
            var applyReq = multipart("/api/migration/runs/" + run + "/apply");
            files.forEach(b -> applyReq.file(xlsx(b)));
            String body = mvc.perform(applyReq.file(new MockMultipartFile("plan", "plan.json", "application/json", NO_PLAN.getBytes(StandardCharsets.UTF_8)))
                            .param("mode", ids.isEmpty() ? "DRAFT" : "POST").with(csrf()).cookie(director))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            List<String> sections = JsonPath.read(body, "$.documents[*].section");
            List<Object> places = JsonPath.read(body, "$.documents[*].warehouse");
            List<String> order = new ArrayList<>();
            for (int i = 0; i < sections.size(); i++) {
                order.add(sections.get(i) + ":" + places.get(i));
            }
            assertThat(order).as("fayllar: " + (files.getFirst() == cash ? "kassa, tovar" : "tovar, kassa")).isEqualTo(expected);
            ids.add(JsonPath.read(body, "$.documents[*].id"));
        }
        // Ikkinchi ishga tushirish — oʻsha qoralamalar (almashtirildi), oʻsha tartib, oʻtkazildi
        assertThat(ids.get(1)).isEqualTo(ids.get(0));
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x AND status = 'POSTED'", lo.warehouseId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x AND status = 'POSTED'", hi.warehouseId())).isEqualTo(1);
        assertThat(count("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE warehouse_id = :x", lo.warehouseId())).isEqualTo(4);
        assertThat(count("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE warehouse_id = :x", hi.warehouseId())).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM opening_finance WHERE branch_id = :x AND kind = 'MONEY' AND status = 'POSTED'", lo.branchId()))
                .isEqualTo(1);
    }

    @Test
    void sameWarehouseInTwoFilesIsBlockedAndNothingIsLost() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        byte[] seed = book(List.of(card("", tag, "KOCH-" + tag)), List.of(), false);
        apply(director, id(startWithPlan(director, seed, CODES_PLAN)), seed, CODES_PLAN, "DRAFT").andExpect(status().isOk());
        byte[] one = book(List.of(), List.of(stock(p, "", "KOCH-" + tag, "F-1", "1000", "10", "")), false);
        byte[] two = book(List.of(), List.of(stock(p, "", "KOCH-" + tag, "F-2", "2000", "20", "")), false);
        MvcResult r = mvc.perform(multipart("/api/migration/runs").file(xlsx(one)).file(xlsx(two)).param("source", "SMARTUP")
                        .param("date", LocalDate.now(ZoneId.of("Asia/Tashkent")).toString()).with(csrf()).cookie(director))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.opening[0].errors").isEmpty()).andExpect(jsonPath("$.opening[1].errors.length()").value(1)).andReturn();
        long run = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
        // Ekranni chetlab oʻtib yuborilsa ham — hammasi qaytariladi
        MockMultipartFile plan = new MockMultipartFile("plan", "plan.json", "application/json", NO_PLAN.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/migration/runs/" + run + "/apply").file(xlsx(one)).file(xlsx(two)).file(plan).param("mode", "DRAFT")
                        .with(csrf()).cookie(director))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("migration.sameGroup"));
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x", p.warehouseId())).isZero();
    }

    @Test
    void bonusCostIsZeroAndCancelledDocumentDoesNotMatch() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        byte[] file = book(List.of(card("", tag, "KOCH-" + tag)), List.of(stock(p, "", "KOCH-" + tag, "BN-1", "1\u00a0000,50", "10", ""),
                stock(p, "", "KOCH-" + tag, "BN-1", "1\u00a0000,50", "2", "ha")), false);
        long run = id(startWithPlan(director, file, CODES_PLAN).andExpect(jsonPath("$.opening[0].sections[0].amount").value("10005.00")));
        MvcResult applied = apply(director, run, file, CODES_PLAN, "POST").andExpect(status().isOk()).andReturn();
        reconcile(director, run).andExpect(jsonPath("$.match").value(true)).andExpect(jsonPath("$.rows[0].programAmount").value("10005.00"));
        int doc = JsonPath.read(applied.getResponse().getContentAsString(), "$.documents[0].id");
        mvc.perform(post("/api/opening-balances/" + doc + "/cancel").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"sinov\"}")).andExpect(status().is2xxSuccessful());
        reconcile(director, run).andExpect(jsonPath("$.match").value(false)).andExpect(jsonPath("$.rows[0].programQty").value(0))
                .andExpect(jsonPath("$.rows[0].sourceQty").value(12));
    }

    @Test
    void debtWithUnknownTinIsNotLinkedByName() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String name = "KOʻCH bir xil nom " + tag();
        jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true)").param("t", tin()).param("n", name).update();
        byte[] file;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Mijozlar qarzi", List.of("Filial", "STIR", "Mijoz", "Summa"), List.of(List.of(p.code(), "999000111", name, "5000"),
                    List.of(p.code(), "12345", name, "5000"), List.of(p.code(), "", name, "5000")));
            wb.write(out);
            file = out.toByteArray();
        }
        startWithPlan(director, file, NO_PLAN).andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.opening[0].errors.length()").value(2)).andExpect(jsonPath("$.opening[0].errors[0].row").value(2))
                .andExpect(jsonPath("$.opening[0].errors[1].row").value(3)).andExpect(jsonPath("$.opening[0].sections[0].rows").value(1));
    }

    @Test
    void moreRowsThanOneDocumentHoldsIsClearError() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        byte[] seed = book(List.of(card("", tag, "KOCH-" + tag)), List.of(), false);
        apply(director, id(startWithPlan(director, seed, CODES_PLAN)), seed, CODES_PLAN, "DRAFT").andExpect(status().isOk());
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i <= 20_000; i++) {
            rows.add(stock(p, "", "KOCH-" + tag, "K-" + i, "1000", "1", ""));
        }
        startWithPlan(director, book(List.of(), rows, false), NO_PLAN).andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.opening[0].errors.length()").value(1))
                .andExpect(jsonPath("$.opening[0].errors[0].message").value(org.hamcrest.Matchers.containsString("20001")));
    }

    @Test
    void catalogSheetIsNotReportedAsUnknown() throws Exception {
        Place p = place();
        String tag = tag();
        byte[] file = book(List.of(card("", tag, "KOCH-" + tag)), List.of(stock(p, "", "KOCH-" + tag, "O-1", "1000", "1", "")), false);
        startWithPlan(loginAs("DIRECTOR"), file, CODES_PLAN).andExpect(status().isCreated()).andExpect(jsonPath("$.opening[0].warnings").isEmpty());
    }

    // ===== Oʻtkazib yuborilgan mahsulot qoldigʻi begona mahsulotga tushmaydi =====

    private static List<String> stockNamed(Place p, String code, String barcode, String name, String batch) {
        return List.of(p.code(), p.warehouse(), code, barcode, name, batch, "30.09.2028", "1000", "10");
    }

    private static byte[] named(List<List<String>> products, List<List<String>> goods) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Mahsulotlar", List.of("Kod", "Mahsulot nomi", "Klassifikator", "Ishlab chiqaruvchi", "Toifa", "MXIK", "Farm ID", "Shtrix kod"),
                    products);
            sheet(wb, "Tovar", List.of("Filial", "Ombor", "Mahsulot kodi", "Shtrix kod", "Mahsulot nomi", "Partiya", "Yaroqlilik", "Tannarx", "Soni"),
                    goods);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static List<String> badIkpu(String code, String tag, String barcode) {
        return List.of(code, "KOʻCH dori " + tag, "Paracetamol", "KOʻCH zavod " + tag, "KOʻCH toifa " + tag, "123", "F" + tag, barcode);
    }

    /** Tekshirishda xato, chetlab oʻtib qoʻllansa ham — 400 va hech narsa yozilmaydi. */
    private void blocked(Cookie s, Place p, byte[] file, String plan, String message) throws Exception {
        long run = id(startWithPlan(s, file, plan).andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.opening[0].errors.length()").value(1)).andExpect(jsonPath("$.opening[0].errors[0].row").value(2))
                .andExpect(jsonPath("$.opening[0].errors[0].message").value(org.hamcrest.Matchers.containsString(message))));
        apply(s, run, file, plan, "DRAFT").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("openingImport.hasErrors"));
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x", p.warehouseId())).isZero();
    }

    private String seedProduct(Cookie s, String tag) throws Exception {
        byte[] seed = book(List.of(card("", tag, "KOCH-" + tag)), List.of(), false);
        apply(s, id(startWithPlan(s, seed, CODES_PLAN)), seed, CODES_PLAN, "DRAFT").andExpect(status().isOk());
        return jdbc.sql("SELECT code FROM product WHERE name = :n").param("n", "KOʻCH dori " + tag).query(String.class).single();
    }

    @Test
    void unknownCodeOrBarcodeDoesNotFallBackToName() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        seedProduct(director, tag);
        String name = "KOʻCH dori " + tag;
        blocked(director, p, named(List.of(), List.of(stockNamed(p, "999" + tag, "", name, "N-1"))), NO_PLAN, "topilmadi");
        blocked(director, p, named(List.of(), List.of(stockNamed(p, "", "YOQ-" + tag, name, "N-1"))), NO_PLAN, "topilmadi");
        // Kod ham, shtrix-kod ham yoʻq — nomi boʻyicha avvalgidek
        startWithPlan(director, named(List.of(), List.of(stockNamed(p, "", "", name, "N-1"))), NO_PLAN)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(true));
    }

    @Test
    void skippedProductStockIsErrorWithReasonAlreadyAtCheck() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        for (List<String> goods : List.of(stock(p, "77" + tag, "", "N-1", "1000", "10", ""), stock(p, "", "KOCH-" + tag, "N-1", "1000", "10", ""))) {
            blocked(director, p, book(List.of(badIkpu("77" + tag, tag, "KOCH-" + tag)), List.of(goods), false), CODES_PLAN, "IKPU 17");
        }
        // Boshqa ishlab chiqaruvchining shu nomli mahsuloti bazada bor — nom boʻyicha ham unga tushmaydi
        seedProduct(director, tag);
        List<String> twin = new ArrayList<>(badIkpu("", tag, "KOCHX-" + tag));
        twin.set(3, "Boshqa zavod " + tag);
        MvcResult r = startWithPlan(director, named(List.of(twin), List.of(stockNamed(p, "", "", "KOʻCH dori " + tag, "N-1"))), CODES_PLAN)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(false)).andReturn();
        assertThat(r.getResponse().getContentAsString()).contains("KOʻCH dori " + tag);
    }

    @Test
    void sameOldCodeWithOneSkippedRowIsNotLinkedToTheOther() throws Exception {
        Place p = place();
        String a = tag();
        String b = tag();
        blocked(loginAs("DIRECTOR"), p, book(List.of(card("88" + a, a, "KOCH-" + a), badIkpu("88" + a, b, "KOCH-" + b)),
                List.of(stock(p, "88" + a, "", "N-1", "1000", "10", "")), false), CODES_PLAN, "bir necha mahsulotga");
    }

    @Test
    void skippedRowCodeEqualToForeignCatalogCodeIsError() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String foreign = seedProduct(director, tag());
        String tag = tag();
        blocked(director, p, book(List.of(badIkpu(foreign, tag, "KOCH-" + tag)), List.of(stock(p, foreign, "", "N-1", "1000", "10", "")), false),
                CODES_PLAN, "koʻchirilmaydi");
    }

    @Test
    void codeAndBarcodeOfDifferentProductsIsError() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String a = tag();
        String b = tag();
        String code = seedProduct(director, a);
        seedProduct(director, b);
        blocked(director, p, book(List.of(), List.of(stock(p, code, "KOCH-" + b, "N-1", "1000", "10", "")), false), NO_PLAN, "ikki xil mahsulotniki");
        // Hali yaratilmagan ikki mahsulot orasida ham
        String c = tag();
        String d = tag();
        blocked(director, p, book(List.of(card("55" + c, c, "KOCH-" + c), card("66" + d, d, "KOCH-" + d)),
                List.of(stock(p, "55" + c, "KOCH-" + d, "N-1", "1000", "10", "")), false), CODES_PLAN, "ikki xil mahsulotniki");
    }

    // ===== Shu koʻchirishda yaratiladigan mahsulot: tekshirish = qoʻllash =====

    private static final String CONTROLLED_PLAN = """
            {"sheets":[{"file":0,"sheet":"Mahsulotlar","kind":"PRODUCTS","headerRow":1,
               "mapping":{"code":0,"name":1,"classifier":2,"maker":3,"cat":4,"ikpu":5,"farmId":6,"barcode":7,"controlled":8}}]}""";

    /** Tekshirishda qator xatosi (Excel qatori bilan); chetlab oʻtib qoʻllansa — oʻsha qator va sabab, hech narsa yozilmaydi. */
    private void sameAtApply(Cookie s, Place p, byte[] file, String plan, int row, String message, String product) throws Exception {
        long run = id(startWithPlan(s, file, plan).andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.opening[0].errors.length()").value(1))
                .andExpect(jsonPath("$.opening[0].errors[0].row").value(row))
                .andExpect(jsonPath("$.opening[0].errors[0].message").value(org.hamcrest.Matchers.containsString(message))));
        apply(s, run, file, plan, "DRAFT").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("openingImport.hasErrors"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(row + "-qator")))
                .andExpect(jsonPath("$.issues.length()").value(1))
                .andExpect(jsonPath("$.issues[0].row").value(row))
                .andExpect(jsonPath("$.issues[0].message").value(org.hamcrest.Matchers.containsString(message)));
        assertThat(count("SELECT count(*) FROM opening_balance WHERE warehouse_id = :x", p.warehouseId())).isZero();
        assertThat(count("SELECT count(*) FROM product WHERE name = :x", product)).isZero();
    }

    @Test
    void newProductSameBatchTwiceIsRowErrorAtCheckLikeApply() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        String code = "33" + tag;
        sameAtApply(director, p, book(List.of(card(code, tag, "KOCH-" + tag)),
                List.of(stock(p, code, "", "N-1", "1000", "10", ""), stock(p, "", "KOCH-" + tag, "N-1", "1000", "5", "")), false),
                CODES_PLAN, 3, "ikki marta", "KOʻCH dori " + tag);
    }

    @Test
    void newControlledProductOutsideSafeIsRowErrorAtCheckLikeApply() throws Exception {
        Place p = place();
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        List<String> controlled = new ArrayList<>(card("", tag, "KOCH-" + tag));
        controlled.add("ha");
        sameAtApply(director, p, book(List.of(controlled), List.of(stock(p, "", "KOCH-" + tag, "N-1", "1000", "10", "")), false),
                CONTROLLED_PLAN, 2, "Seyf", "KOʻCH dori " + tag);
    }

    // ===== Nom dublikati — bazadagi qoida (product_norm_name) bilan: tekshirish = qoʻllash =====

    private static List<String> cardNamed(String makerTag, String name, String barcode) {
        return List.of("", name, "Paracetamol", "KOʻCH zavod " + makerTag, "KOʻCH toifa " + makerTag, IKPU, "F" + barcode, barcode);
    }

    @Test
    void sameNormalisedNameTwiceInFileIsRowErrorAtCheckLikeApply() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        String existing = tag();
        seedProduct(director, existing); // ishlab chiqaruvchi bazada bor
        for (String maker : List.of(existing, tag())) { // … va shu faylda yangi
            for (String[] pair : new String[][] {{"KOʻCH tabl " + maker + " 500 mg", "KOʻCH tabl " + maker + " 500mg"},
                {"Paracetamol KOʻCH " + maker, "Pаrаcеtаmоl KOʻCH " + maker}}) { // ikkinchisida kirill «а», «е», «о»
                Place p = place();
                String b1 = "KN1-" + tag();
                String b2 = "KN2-" + tag();
                byte[] file = book(List.of(cardNamed(maker, pair[0], b1), cardNamed(maker, pair[1], b2)),
                        List.of(stock(p, "", b2, "N-1", "1000", "10", "")), false);
                sameAtApply(director, p, file, CODES_PLAN, 2, "Faylda takrorlangan", pair[1]);
                assertThat(count("SELECT count(*) FROM product WHERE name = :x", pair[0])).as(pair[0]).isZero();
            }
        }
    }

    private static final List<String> TRICKY_NAMES = List.of("Paracetamol 500 mg", "PARACETAMOL 500-MG", "Pаrаcеtаmоl", "Аспирин 500 мг",
            "Цитрамон №10", "Citramon No. 10", "Citramon n10", "Oʻzbek dori", "O'zbek dori", "Oʼzbek dori", "O`zbek dori", "O‘zbek dori",
            "O’zbek dori", "Нурофен таб.", "Ёд раствор 5 мл", "Ketonal 100mg/2ml №10", "Ибупрофен-Н 200 мг", "Annex 5", "Snow 5",
            "Vitamin B₁₂", "ÄÖÜ test", "Мезим форте 10000");

    /** Java normName = bazadagi product_norm_name (dublikat qoidasi va UNIQUE indeks) — tutuq belgilari ham bazadagidek. */
    @Test
    void javaNameNormalisationMatchesDatabaseFunction() {
        for (String n : TRICKY_NAMES) {
            String db = jdbc.sql("SELECT product_norm_name(:n)").param("n", n).query(String.class).single();
            assertThat(OpeningImportSheets.normName(n)).as(n).isEqualTo(db);
        }
    }

    /** Katalog importi tekshiruvi Products.validate / baza chegaralaridan yumshoq emas (tekshiruv yashil — qoʻllash xato boʻlmasin). */
    @Test
    void productCheckIsAsStrictAsCreate() {
        String tag = tag();
        String[][] cases = {{"vat", "150", "pVatBad"}, {"vat", "100.01", "pVatBad"}, {"pack", "100001", "pIntBad"}, {"min", "1000001", "pIntBad"},
            {"maker", "M".repeat(201), "pTooLong"}, {"cat", "C".repeat(201), "pTooLong"}};
        List<uz.yuzplus.catalog.CatalogImport.Row> input = new ArrayList<>();
        for (int i = 0; i < cases.length; i++) {
            Map<String, String> v = new java.util.HashMap<>(Map.of("name", "KOʻCH qatʼiy " + tag + " " + i, "classifier", "Paracetamol",
                    "maker", "KOʻCH zavod " + tag, "cat", "KOʻCH toifa " + tag, "ikpu", IKPU, "farmId", "F" + i, "barcode", "KQ" + tag + "-" + i));
            v.put(cases[i][0], cases[i][1]);
            input.add(new uz.yuzplus.catalog.CatalogImport.Row(i + 1, v));
        }
        Map<String, String> okVat = new java.util.HashMap<>(input.getFirst().values());
        okVat.putAll(Map.of("name", "KOʻCH qatʼiy " + tag + " ok", "barcode", "KQ" + tag + "-ok", "vat", "100", "pack", "100000"));
        input.add(new uz.yuzplus.catalog.CatalogImport.Row(cases.length + 1, okVat));
        uz.yuzplus.catalog.CatalogImport.Outcome o = catalog.checkProducts(input);
        for (int i = 0; i < cases.length; i++) {
            int row = i + 1;
            assertThat(o.issues().stream().filter(is -> is.row() == row && "ERROR".equals(is.tone())).map(is -> is.key()).toList())
                    .as(cases[i][0] + "=" + cases[i][1]).contains(cases[i][2]);
        }
        assertThat(o.issues().stream().filter(is -> is.row() == cases.length + 1 && "ERROR".equals(is.tone())).toList()).isEmpty();
    }

    /**
     * Koʻchirish tranzaksiyasi katalog qadamidan keyin ombor / qoldiq / qarz yozadi ({@code FOR UPDATE} bilan kutishi mumkin):
     * katalog importi tranzaksiya sozlamalarini ({@code lock_timeout}, {@code statement_timeout}) oʻzgartirmasligi kerak.
     */
    @Test
    void catalogStepLeavesTransactionTimeoutsAtDefault() {
        String tag = tag();
        String statementBefore = jdbc.sql("SHOW statement_timeout").query(String.class).single();
        tx.executeWithoutResult(st -> {
            Map<String, String> v = Map.of("name", "KOʻCH vaqt " + tag, "classifier", "Paracetamol", "maker", "KOʻCH zavod " + tag,
                    "cat", "KOʻCH toifa " + tag, "ikpu", IKPU, "farmId", "FV" + tag, "barcode", "KV" + tag);
            uz.yuzplus.catalog.CatalogImport.Outcome o = catalog.products(List.of(new uz.yuzplus.catalog.CatalogImport.Row(1, v)));
            assertThat(o.created()).isEqualTo(1);
            assertThat(jdbc.sql("SHOW lock_timeout").query(String.class).single()).isEqualTo("0");
            assertThat(jdbc.sql("SHOW statement_timeout").query(String.class).single()).isEqualTo(statementBefore);
            st.setRollbackOnly();
        });
    }

    /**
     * 10 000 yangi mahsulot bitta koʻchirishda (bitta tranzaksiya) qoʻllanadi: har qatorga advisory qulf olinmaydi (aks holda standart
     * {@code max_locks_per_transaction} bilan «out of shared memory»); saqlangan norm_name — Java normName bilan bir xil.
     */
    @Test
    void tenThousandNewProductsApplyInOneMigration() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        int n = BULK_APPLY_ROWS;
        List<List<String>> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String name = (i < TRICKY_NAMES.size() ? TRICKY_NAMES.get(i) : "KOʻCH ommaviy") + " " + tag + "-" + i;
            rows.add(List.of("", name, "Paracetamol", "KOʻCH zavod " + tag, "KOʻCH toifa " + tag, IKPU, "F" + i, "KA" + tag + "-" + i));
        }
        byte[] file = book(rows, List.of(), true);
        long run = id(startWithPlan(director, file, CODES_PLAN).andExpect(jsonPath("$.canApply").value(true)));
        long t0 = System.nanoTime();
        apply(director, run, file, CODES_PLAN, "DRAFT").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.catalog[0].created").value(n));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("KOʻCH " + n + " mahsulot qoʻllash: " + ms + " ms");
        assertThat(ms).as(n + " mahsulot qoʻllash, ms=" + ms).isLessThan(BULK_APPLY_BOUND_MS);
        List<String[]> stored = jdbc.sql("""
                SELECT p.name, p.norm_name FROM product p JOIN manufacturer m ON m.id = p.manufacturer_id WHERE m.name = :m""")
                .param("m", "KOʻCH zavod " + tag)
                .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
                .list();
        assertThat(stored).hasSize(n);
        for (String[] r : stored) {
            assertThat(OpeningImportSheets.normName(r[0])).as(r[0]).isEqualTo(r[1]);
        }
    }

    private static final int BULK_APPLY_ROWS = 10_000;

    /** Oʻlchangan vaqt CI logida («KOʻCH 10000 mahsulot qoʻllash»); chegara — katta zaxira bilan. */
    private static final long BULK_APPLY_BOUND_MS = 300_000;

    /** 20 000 qatorli mahsulot fayli: tekshirish har qatorga bir necha soʻrov qilmaydi — oqilona vaqtda tugaydi. */
    @Test
    void twentyThousandProductRowsCheckInSaneTime() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        String tag = tag();
        String seededCode = seedProduct(director, tag); // ishlab chiqaruvchi bazada bor — nom + ishlab chiqaruvchi dublikati ham tekshiriladi
        int n = CatalogImportRows.MAX;
        List<List<String>> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            rows.add(new ArrayList<>(List.of(String.format("3%07d", i), "KOʻCH yuk " + tag + " " + i, "Paracetamol", "KOʻCH zavod " + tag,
                    "KOʻCH toifa " + tag, IKPU, "F" + i, "KB" + tag + "-" + i)));
        }
        // Soʻrovlar 5 000 talik boʻlaklarda — dublikatlar 5 000-qatordan keyin ham topilsin (bazada va faylda)
        rows.get(6_000).set(7, "KOCH-" + tag); // bazadagi shtrix-kod
        rows.get(9_000).set(1, "KOʻCH dori " + tag); // bazadagi nom + ishlab chiqaruvchi
        rows.get(12_000).set(0, seededCode); // bazadagi kod
        rows.get(15_000).set(7, "KB" + tag + "-7000"); // fayldagi shtrix-kod
        rows.get(18_000).set(1, "KOʻCH yuk " + tag + " 8 000"); // fayldagi nom («8000» bilan bir xil)
        rows.get(19_000).set(0, String.format("3%07d", 3_000)); // fayldagi kod
        byte[] file = book(rows, List.of(), false);
        long t0 = System.nanoTime();
        startWithPlan(director, file, CODES_PLAN).andExpect(status().isCreated());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("KOʻCH 20k mahsulot tekshiruvi: " + ms + " ms");
        assertThat(ms).as("20 000 qator tekshiruvi, ms=" + ms).isLessThan(CatalogImportRows.BOUND_MS);

        List<uz.yuzplus.catalog.CatalogImport.Row> input = new ArrayList<>(n);
        List<String> keys = List.of("code", "name", "classifier", "maker", "cat", "ikpu", "farmId", "barcode");
        for (int i = 0; i < n; i++) {
            Map<String, String> v = new java.util.HashMap<>();
            for (int k = 0; k < keys.size(); k++) {
                v.put(keys.get(k), rows.get(i).get(k));
            }
            input.add(new uz.yuzplus.catalog.CatalogImport.Row(i + 1, v));
        }
        uz.yuzplus.catalog.CatalogImport.Outcome o = catalog.checkProducts(input);
        Map<Integer, List<String>> byRow = new java.util.HashMap<>();
        o.issues().stream().filter(is -> !"pNameSimilar".equals(is.key()))
                .forEach(is -> byRow.computeIfAbsent(is.row(), r -> new ArrayList<>()).add(is.key()));
        // Xato qatorlar — aynan shular (boshqa sinovlarning kodlari bilan tasodifiy «band kod» — faqat ogohlantirish)
        assertThat(o.issues().stream().filter(is -> "ERROR".equals(is.tone())).map(is -> is.row()).distinct().sorted().toList())
                .containsExactly(6_001, 9_001, 15_001, 18_001);
        assertThat(byRow.get(6_001)).containsExactly("pBcDup");
        assertThat(byRow.get(9_001)).containsExactly("pNameDup");
        assertThat(byRow.get(12_001)).containsExactly("pCodeAuto");
        assertThat(byRow.get(15_001)).containsExactly("pBcDupFile");
        assertThat(byRow.get(18_001)).containsExactly("pNameDupFile");
        assertThat(byRow.get(19_001)).containsExactly("pCodeAuto");
        assertThat(o.error()).isEqualTo(4);
    }

    /** 20 000 qatorli sinov chegaralari. */
    private static final class CatalogImportRows {
        static final int MAX = uz.yuzplus.catalog.CatalogImport.MAX_PRODUCTS;
        /** CI da oʻlchangan: ~3,2 s (27.12.2026); chegara — 10 barobar zaxira bilan. */
        static final long BOUND_MS = 30_000;
    }

    // ===== Nofaol ishlab chiqaruvchi / kategoriya nomi — qator xatosi (UNIQUE bilan butun qoʻllash yiqilmaydi) =====

    @Test
    void inactiveMakerOrCategoryNameIsRowErrorAtCheckLikeApply() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        for (String table : List.of("manufacturer", "category")) {
            Place p = place();
            String tag = tag();
            String name = (table.equals("manufacturer") ? "KOʻCH zavod " : "KOʻCH toifa ") + tag;
            // Katta harf bilan — nom UNIQUE (lower) boʻyicha, import kaliti ham shunday
            jdbc.sql("INSERT INTO " + table + " (name, active) VALUES (:n, false)").param("n", name.toUpperCase(java.util.Locale.ROOT)).update();
            String key = table.equals("manufacturer") ? "pMakerInactive" : "pCatInactive";
            // Qoldiq qatori shu mahsulotga — tekshirishda aniq qator xatosi (sababi bilan), qoʻllashda ham
            blocked(director, p, book(List.of(card("", tag, "KOCH-" + tag)), List.of(stock(p, "", "KOCH-" + tag, "N-1", "1000", "10", "")), false),
                    CODES_PLAN, "nofaol");
            // Faqat katalog: qator oʻtkazib yuboriladi (izoh — shu kalit), qolgan qatorlar yaratiladi, nofaol yozuv oʻzgarmaydi
            String other = tag();
            byte[] file = book(List.of(card("", tag, "KOCH-" + tag), card("", other, "KOCH-" + other)), List.of(), true);
            long run = id(startWithPlan(director, file, CODES_PLAN));
            apply(director, run, file, CODES_PLAN, "DRAFT")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.catalog[0].created").value(1))
                    .andExpect(jsonPath("$.catalog[0].skipped").value(1))
                    .andExpect(jsonPath("$.issues[*].key").value(org.hamcrest.Matchers.hasItem(key)))
                    .andExpect(jsonPath("$.issues[*].row").value(org.hamcrest.Matchers.hasItem(2)));
            assertThat(count("SELECT count(*) FROM product WHERE name = :x", "KOʻCH dori " + tag)).isZero();
            assertThat(count("SELECT count(*) FROM product WHERE name = :x", "KOʻCH dori " + other)).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM " + table + " WHERE lower(name) = lower(:x)", name)).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM " + table + " WHERE lower(name) = lower(:x) AND active", name)).isZero();
        }
    }
}
