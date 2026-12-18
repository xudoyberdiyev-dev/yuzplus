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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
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
}
