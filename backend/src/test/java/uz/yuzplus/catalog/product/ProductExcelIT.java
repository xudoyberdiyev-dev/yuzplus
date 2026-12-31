package uz.yuzplus.catalog.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;

/** Mahsulotlar .xlsx: import (tekshiruv → yozish, hammasi yoki hech narsa) va eksport. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProductExcelIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    ProductExcel excel;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    Products products;

    private Cookie loginAs(String role) throws Exception {
        String login = "xls" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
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

    private static MockMultipartFile xlsx(String[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet();
            for (int i = 0; i < rows.length; i++) {
                Row row = s.createRow(i);
                for (int j = 0; j < rows[i].length; j++) {
                    row.createCell(j).setCellValue(rows[i][j]);
                }
            }
            wb.write(out);
            return new MockMultipartFile("file", "m.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
        }
    }

    @Test
    void importValidatesThenApplies() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String code = String.valueOf(10_000_000 + (int) (Math.random() * 89_999_999));
        String[] header = {"Kod", "Nomi", "Ishlab chiqaruvchi", "Kategoriya", "Birlik", "Shtrix-kod", "QQS", "Markirovkali", "Min"};
        MockMultipartFile bad = xlsx(new String[][] {
            header,
            {code, "Import A " + tag, "Import Zavod " + tag, "Import Kat " + tag, "dona", "478" + code, "12", "ha", ""},
            {"", "", "", "", "dona", "", "", "", ""},
            {"", "Import C " + tag, "", "", "kilogramm", "", "", "", ""},
            {"", "Import D " + tag, "", "", "dona", "", "", "", "-3"},
        });
        mvc.perform(multipart("/api/products/import").file(bad).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.errors", hasSize(3)))
                .andExpect(jsonPath("$.errors[0].row").value(3));
        assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Import % " + tag).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM manufacturer WHERE name = :n").param("n", "Import Zavod " + tag).query(Long.class).single()).isZero();

        MockMultipartFile good = xlsx(new String[][] {
            header,
            {code, "Import A " + tag, "Import Zavod " + tag, "Import Kat " + tag, "dona", "478" + code, "12", "ha", "2"},
            {"", "Import B " + tag, "import zavod " + tag, "", "Dona", "IT-" + tag, "0", "yoʻq", ""},
        });
        mvc.perform(multipart("/api/products/import").file(good).with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.created").value(2))
                .andExpect(jsonPath("$.errors", hasSize(0)));
        assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Import % " + tag).query(Long.class).single()).isZero();

        mvc.perform(multipart("/api/products/import").file(good).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.createdManufacturers", hasSize(1)));
        assertThat(jdbc.sql("SELECT marked FROM product WHERE code = :c").param("c", code).query(Boolean.class).single()).isTrue();

        // Operator import qila olmaydi
        mvc.perform(multipart("/api/products/import").file(good).with(csrf()).cookie(loginAs("OPERATOR"))).andExpect(status().isForbidden());

        // Eksport — o'qiladigan .xlsx, import qilingan mahsulot bor
        byte[] file = mvc.perform(get("/api/products/export").param("q", code).cookie(purchaser))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            Sheet s = wb.getSheetAt(0);
            assertThat(s.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Kod");
            assertThat(s.getRow(1).getCell(0).getStringCellValue()).isEqualTo(code);
            assertThat(s.getLastRowNum()).isEqualTo(1);
        }
    }

    @Test
    void badFileIsRejected() throws Exception {
        Cookie admin = loginAs("ADMIN");
        MockMultipartFile junk = new MockMultipartFile("file", "x.xlsx", "application/octet-stream", "salom".getBytes());
        mvc.perform(multipart("/api/products/import").file(junk).with(csrf()).cookie(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("import.unreadable"));
        MockMultipartFile noHeader = xlsx(new String[][] {{"A", "B"}, {"1", "2"}});
        mvc.perform(multipart("/api/products/import").file(noHeader).with(csrf()).cookie(admin))
                .andExpect(jsonPath("$.code").value("import.badHeader"));
        mvc.perform(get("/api/products/import-template").cookie(admin)).andExpect(status().isOk());
        // Yaroqsiz fayldan keyin bayroq boʻshaydi — keyingi import oʻtadi
        String tag = UUID.randomUUID().toString().substring(0, 6);
        MockMultipartFile next = xlsx(new String[][] {{"Nomi", "Birlik", "Shtrix-kod"}, {"Keyin " + tag, "dona", "KYN-" + tag}});
        mvc.perform(multipart("/api/products/import").file(next).param("apply", "true").with(csrf()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(true));
    }

    @Test
    void barcodeLimitsAreRowErrors() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= ProductImport.MAX_BARCODES_PER_ROW; i++) {
            many.append("LIM").append(tag).append('-').append(i).append(' ');
        }
        String tooLong = "L" + "7".repeat(ProductExcel.MAX_BARCODE_LENGTH);
        String[] header = {"Nomi", "Birlik", "Shtrix-kod"};
        MockMultipartFile file = xlsx(new String[][] {
            header,
            {"Limit A " + tag, "dona", many.toString().strip()},
            {"Limit B " + tag, "dona", tooLong},
            {"Limit C " + tag, "dona", "LIMOK-" + tag},
        });
        // Import yiqilmaydi: ikkala chegara — qator xatosi, toʻgʻri qator tekshiriladi, hech narsa yozilmaydi
        mvc.perform(multipart("/api/products/import").file(file).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.created").value(1))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[0].row").value(2))
                .andExpect(jsonPath("$.errors[0].message").value(containsString(String.valueOf(ProductImport.MAX_BARCODES_PER_ROW))))
                .andExpect(jsonPath("$.errors[1].row").value(3))
                .andExpect(jsonPath("$.errors[1].message").value(containsString(String.valueOf(ProductExcel.MAX_BARCODE_LENGTH))));
        assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Limit % " + tag).query(Long.class).single()).isZero();
        // Aynan chegaradagi qiymatlar — xato emas
        StringBuilder max = new StringBuilder();
        for (int i = 0; i < ProductImport.MAX_BARCODES_PER_ROW; i++) {
            max.append("MAX").append(tag).append('-').append(i).append(',');
        }
        MockMultipartFile edge = xlsx(new String[][] {
            header,
            {"Limit D " + tag, "dona", max.toString()},
            {"Limit E " + tag, "dona", "E" + tag + "8".repeat(ProductExcel.MAX_BARCODE_LENGTH - 1 - tag.length())},
        });
        mvc.perform(multipart("/api/products/import").file(edge).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.errors", hasSize(0)));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM product_barcode b JOIN product p ON p.id = b.product_id WHERE p.name = :n""")
                .param("n", "Limit D " + tag).query(Long.class).single()).isEqualTo(ProductImport.MAX_BARCODES_PER_ROW);
    }

    @Test
    void wholeImportTakesOneNameLock() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        int n = 30;
        String[][] rows = new String[n + 1][];
        rows[0] = new String[] {"Nomi", "Ishlab chiqaruvchi", "Birlik", "Shtrix-kod"};
        for (int i = 1; i <= n; i++) {
            rows[i] = new String[] {"Qulf " + i + " " + tag, "Qulf Zavod " + tag, "dona", "QLF" + tag + "-" + i};
        }
        byte[] bytes = xlsx(rows).getBytes();
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.executeWithoutResult(status -> {
            ProductExcel.ImportResult r = excel.importRows(ProductExcel.parse(new ByteArrayInputStream(bytes)), true);
            assertThat(r.applied()).isTrue();
            assertThat(r.created()).isEqualTo(n);
            assertThat(r.errors()).isEmpty();
            // Qatorga alohida qulf yoʻq: 30 qator — bitta eksklyuziv nomlar maydoni qulfi (oldin har qatorga umumiy + nom qulfi)
            long advisory = jdbc.sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND pid = pg_backend_pid()")
                    .query(Long.class).single();
            assertThat(advisory).isEqualTo(1);
            // Qulf eksklyuziv: boshqa ulanishdagi yakka yaratish (umumiy qulf) uni ola olmaydi
            // (kalit shu ulanishda hisoblanadi — tuz funksiyasi kompaniya sxemasida)
            long key = jdbc.sql("SELECT hashtext('product-name-space')::bigint # yuzplus_lock_salt()").query(Long.class).single();
            Boolean other;
            try {
                other = CompletableFuture.supplyAsync(() -> jdbc.sql("SELECT pg_try_advisory_xact_lock_shared(:k)").param("k", key)
                        .query(Boolean.class).single()).get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            assertThat(other).isFalse();
            status.setRollbackOnly();
        });
        assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Qulf % " + tag).query(Long.class).single()).isZero();

        // Natija oʻzgarmagan: HTTP orqali qoʻllash — hammasi yaratiladi, shtrix-kodlar saqlanadi, nom dublikati hali ham rad etiladi
        Cookie purchaser = loginAs("PURCHASER");
        MockMultipartFile file = xlsx(rows);
        mvc.perform(multipart("/api/products/import").file(file).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.created").value(n))
                .andExpect(jsonPath("$.createdManufacturers", hasSize(1)));
        assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Qulf % " + tag).query(Long.class).single()).isEqualTo(n);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM product_barcode b JOIN product p ON p.id = b.product_id WHERE p.name LIKE :n""")
                .param("n", "Qulf % " + tag).query(Long.class).single()).isEqualTo(n);
        MockMultipartFile again = xlsx(new String[][] {rows[0], {"Qulf 1 " + tag, "Qulf Zavod " + tag, "dona", "QLF2" + tag}});
        mvc.perform(multipart("/api/products/import").file(again).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.applied").value(false))
                // Server xatosi foydalanuvchi tilidagi matn bilan (kalit emas)
                .andExpect(jsonPath("$.errors[0].message").value(containsString("Qulf 1 " + tag)))
                .andExpect(jsonPath("$.errors[0].message").value(org.hamcrest.Matchers.not(containsString("product.duplicateName"))));
    }

    /** Boshqa import qulfni ushlab tursa — qoʻllash ham, koʻrib chiqish ham cheksiz kutmaydi: ≈5 s da 409; u tugagach — oʻtadi. */
    @Test
    void concurrentImportFailsFastWithImportInProgress() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        MockMultipartFile file = xlsx(new String[][] {
            {"Nomi", "Birlik", "Shtrix-kod"}, {"Band A " + tag, "dona", "BNDA-" + tag}, {"Band B " + tag, "dona", "BNDB-" + tag}});
        ExecutorService pool = TestTenants.pool(1);
        try {
            CountDownLatch acquired = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            TransactionTemplate tx = new TransactionTemplate(txManager);
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(st -> {
                products.lockNamesForImport();
                acquired.countDown();
                try {
                    assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();

            for (String apply : new String[] {"true", "false"}) {
                long t0 = System.nanoTime();
                MvcResult r = mvc.perform(multipart("/api/products/import").file(file).param("apply", apply).with(csrf()).cookie(purchaser))
                        .andReturn();
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                assertThat(r.getResponse().getStatus()).as("apply=" + apply).isEqualTo(409);
                assertThat(r.getResponse().getContentAsString()).contains("product.importInProgress");
                assertThat(ms).as("apply=" + apply).isLessThanOrEqualTo(6_000L);
            }
            assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Band % " + tag).query(Long.class).single()).isZero();

            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            mvc.perform(multipart("/api/products/import").file(file).param("apply", "true").with(csrf()).cookie(purchaser))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.applied").value(true))
                    .andExpect(jsonPath("$.created").value(2));
            // Import tranzaksiya sozlamalarini oʻzgartirmaydi
            assertThat(jdbc.sql("SHOW lock_timeout").query(String.class).single()).isEqualTo("0");
        } finally {
            pool.shutdownNow();
        }
    }

    private String productBody(String name) {
        long unit = jdbc.sql("SELECT id FROM unit WHERE short_name = 'dona'").query(Long.class).single();
        return "{\"name\":\"" + name + "\",\"unitId\":" + unit
                + ",\"barcodes\":[\"IT-" + UUID.randomUUID().toString().substring(0, 12) + "\"]"
                + ",\"controlled\":false,\"marked\":true,\"prescription\":false,\"vatRate\":\"12\",\"minQty\":2,\"maxQty\":100}";
    }

    private int createSingle(Cookie s, String name) throws Exception {
        return mvc.perform(post("/api/products").with(csrf()).cookie(s).contentType(MediaType.APPLICATION_JSON).content(productBody(name)))
                .andReturn().getResponse().getStatus();
    }

    /**
     * Koʻrib chiqish ({@code apply=false}) eksklyuziv qulf olmaydi: uning tranzaksiyasi davomida yakka yaratish muvaffaqiyatli.
     * Qoʻllash ({@code apply=true}) tranzaksiyasi davomida yakka yaratish ≤ 5 s da 409. Ikkalasida ham tranzaksiya sozlamalari
     * ({@code lock_timeout}) standart qiymatda qoladi.
     */
    @Test
    void previewDoesNotBlockSingleCreateButApplyDoes() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        byte[] bytes = xlsx(new String[][] {{"Nomi", "Birlik", "Shtrix-kod"}, {"Oldin A " + tag, "dona", "OLDA-" + tag}}).getBytes();
        ExecutorService pool = TestTenants.pool(1);
        try {
            for (boolean apply : new boolean[] {false, true}) {
                CountDownLatch inside = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                TransactionTemplate tx = new TransactionTemplate(txManager);
                Future<String> holder = pool.submit(() -> tx.execute(st -> {
                    ProductExcel.ImportResult r = excel.importRows(ProductExcel.parse(new ByteArrayInputStream(bytes)), apply);
                    assertThat(r.errors()).isEmpty();
                    String lockTimeout = jdbc.sql("SHOW lock_timeout").query(String.class).single();
                    inside.countDown();
                    try {
                        assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    st.setRollbackOnly();
                    return lockTimeout;
                }));
                assertThat(inside.await(30, TimeUnit.SECONDS)).isTrue();
                long t0 = System.nanoTime();
                int code = createSingle(purchaser, "Yakka " + apply + " " + tag);
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                release.countDown();
                assertThat(holder.get(30, TimeUnit.SECONDS)).as("apply=" + apply).isEqualTo("0");
                if (apply) {
                    assertThat(code).isEqualTo(409);
                    assertThat(ms).isLessThanOrEqualTo(6_000L);
                } else {
                    assertThat(code).isEqualTo(201);
                    assertThat(ms).isLessThan(4_000L);
                }
            }
            assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name = :n").param("n", "Yakka false " + tag).query(Long.class).single())
                    .isEqualTo(1);
            assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name = :n").param("n", "Oldin A " + tag).query(Long.class).single()).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    /** Kompaniyada bitta eski import: boshqasi ketayotganda (fayl oʻqilishidan oldin) darhol 409, tugagach — oʻtadi. */
    @Test
    void secondLegacyImportIsRejectedImmediately() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        MockMultipartFile file = xlsx(new String[][] {{"Nomi", "Birlik", "Shtrix-kod"}, {"Navbat " + tag, "dona", "NVB-" + tag}});
        ExecutorService pool = TestTenants.pool(1);
        try {
            CountDownLatch inside = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<Integer> holder = pool.submit(() -> ProductExcel.exclusive(() -> {
                inside.countDown();
                try {
                    assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return 1;
            }));
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
            for (String apply : new String[] {"false", "true"}) {
                long t0 = System.nanoTime();
                MvcResult r = mvc.perform(multipart("/api/products/import").file(file).param("apply", apply).with(csrf()).cookie(purchaser))
                        .andReturn();
                assertThat(r.getResponse().getStatus()).as("apply=" + apply).isEqualTo(409);
                assertThat(r.getResponse().getContentAsString()).contains("product.importInProgress");
                assertThat((System.nanoTime() - t0) / 1_000_000L).isLessThan(2_000L);
            }
            // Import ustasi: yaratish — xuddi shu bayroq (darhol 409); tekshirish (apply=false) bayroqni egallamaydi — oʻtadi
            String body = "{\"rows\":[{\"row\":1,\"values\":{\"name\":\"Usta " + tag + "\"}}]}";
            mvc.perform(post("/api/products/import/check").param("apply", "false").contentType(MediaType.APPLICATION_JSON)
                            .content(body).with(csrf()).cookie(purchaser))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.applied").value(false));
            for (String apply : new String[] {"true"}) {
                long t0 = System.nanoTime();
                MvcResult r = mvc.perform(post("/api/products/import/check").param("apply", apply).contentType(MediaType.APPLICATION_JSON)
                                .content(body).with(csrf()).cookie(purchaser))
                        .andReturn();
                assertThat(r.getResponse().getStatus()).as("check apply=" + apply).isEqualTo(409);
                assertThat(r.getResponse().getContentAsString()).contains("product.importInProgress");
                assertThat((System.nanoTime() - t0) / 1_000_000L).isLessThan(2_000L);
            }
            assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name = :n").param("n", "Usta " + tag).query(Long.class).single()).isZero();
            release.countDown();
            assertThat(holder.get(30, TimeUnit.SECONDS)).isEqualTo(1);
            mvc.perform(multipart("/api/products/import").file(file).param("apply", "true").with(csrf()).cookie(purchaser))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.applied").value(true));
        } finally {
            pool.shutdownNow();
        }
    }

    /** Nofaol ishlab chiqaruvchi / kategoriya nomi — qator xatosi (UNIQUE bilan 500 emas), qolgan qatorlar tekshiriladi. */
    @Test
    void inactiveMakerOrCategoryNameIsRowError() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String maker = "Nofaol Zavod " + tag;
        String cat = "Nofaol Kat " + tag;
        jdbc.sql("INSERT INTO manufacturer (name, active) VALUES (:n, false)").param("n", maker.toUpperCase(Locale.ROOT)).update();
        jdbc.sql("INSERT INTO category (name, active) VALUES (:n, false)").param("n", cat.toUpperCase(Locale.ROOT)).update();
        MockMultipartFile file = xlsx(new String[][] {
            {"Nomi", "Ishlab chiqaruvchi", "Kategoriya", "Birlik", "Shtrix-kod"},
            {"Nofaol A " + tag, maker, "", "dona", "NFA-" + tag},
            {"Nofaol B " + tag, "", cat, "dona", "NFB-" + tag},
            {"Nofaol C " + tag, "Faol Zavod " + tag, "", "dona", "NFC-" + tag},
        });
        mvc.perform(multipart("/api/products/import").file(file).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.created").value(1))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[0].row").value(2))
                .andExpect(jsonPath("$.errors[0].message").value(containsString(maker)))
                .andExpect(jsonPath("$.errors[1].row").value(3))
                .andExpect(jsonPath("$.errors[1].message").value(containsString(cat)));
        assertThat(jdbc.sql("SELECT count(*) FROM product WHERE name LIKE :n").param("n", "Nofaol % " + tag).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM manufacturer WHERE lower(name) = lower(:n) AND NOT active").param("n", maker)
                .query(Long.class).single()).isEqualTo(1);
        // Nofaol nomli qatorlarsiz — qoʻllanadi
        MockMultipartFile ok = xlsx(new String[][] {
            {"Nomi", "Ishlab chiqaruvchi", "Birlik", "Shtrix-kod"}, {"Nofaol C " + tag, "Faol Zavod " + tag, "dona", "NFC-" + tag}});
        mvc.perform(multipart("/api/products/import").file(ok).param("apply", "true").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.created").value(1));
    }
}
