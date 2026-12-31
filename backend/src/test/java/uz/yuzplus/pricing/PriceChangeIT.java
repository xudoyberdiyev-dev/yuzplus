package uz.yuzplus.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.yuzplus.TestcontainersConfig;

/** NO: qoralama → o'tkazish → narx kuchga kiradi; tarix, 20% ogohlantirish, yakunlangan hujjat o'zgarmaydi, ustama. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PriceChangeIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    uz.yuzplus.inventory.Warehouses warehouses;

    @Autowired
    uz.yuzplus.inventory.StockLedger ledger;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate tx;

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "nar" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :b, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("b", branchId)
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

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(600_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long product(String name) {
        String code = String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999));
        return jdbc.sql("INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id")
                .param("c", code)
                .param("n", name)
                .query(Long.class)
                .single();
    }

    private long type(String code) {
        return jdbc.sql("SELECT id FROM price_type WHERE code = :c").param("c", code).query(Long.class).single();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie session, String body) {
        return b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static long id(MvcResult r) throws Exception {
        return Long.parseLong(r.getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*", "$1"));
    }

    private static String today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent")).toString();
    }

    @Test
    void draftSubmitAppliesPricesWithHistory() throws Exception {
        long branch = branch();
        long p = product("Nimesil NO sinov");
        long base = type("BASE");
        long promo = type("PROMO");
        Cookie purchaser = loginAs("PURCHASER", branch);

        String body = "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base
                + ",\"newPrice\":\"10000\"},{\"productId\":" + p + ",\"priceTypeId\":" + promo + ",\"newPrice\":\"9500.50\"}]}";
        MvcResult created = mvc.perform(json(post("/api/price-changes"), purchaser, body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.number").value(matchesPattern("^NO-[A-Z]{3}-\\d{6}$")))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andReturn();
        long doc = id(created);

        // Qoralama narxga ta'sir qilmaydi
        mvc.perform(get("/api/prices").param("branchId", String.valueOf(branch)).param("q", "nimesil no sinov").cookie(purchaser))
                .andExpect(jsonPath("$.items[0].code").exists())
                .andExpect(jsonPath("$.items[0].prices['" + base + "']").doesNotExist());

        mvc.perform(post("/api/price-changes/" + doc + "/submit").with(csrf()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(get("/api/prices").param("branchId", String.valueOf(branch)).param("q", "nimesil no sinov").cookie(purchaser))
                .andExpect(jsonPath("$.items[0].prices['" + base + "']").value("10000.00"))
                .andExpect(jsonPath("$.items[0].prices['" + promo + "']").value("9500.50"));

        // Yakunlangan NO o'zgarmaydi — API ham, baza ham
        mvc.perform(json(put("/api/price-changes/" + doc), purchaser, body)).andExpect(status().isConflict());
        assertThatThrownBy(() -> jdbc.sql("UPDATE price_change SET note = 'x' WHERE id = :id").param("id", doc).update())
                .hasMessageContaining("yakunlangan");
        assertThatThrownBy(() -> jdbc.sql("UPDATE price SET amount = 1 WHERE price_change_id = :id").param("id", doc).update())
                .hasMessageContaining("faqat qo'shiladigan");

        // Ikkinchi NO: +30% — ogohlantirish, eski narx yoziladi
        long doc2 = id(mvc.perform(json(post("/api/price-changes"), purchaser,
                        "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base
                                + ",\"newPrice\":\"13000\"}]}"))
                .andExpect(jsonPath("$.lines[0].oldPrice").value("10000.00"))
                .andExpect(jsonPath("$.lines[0].changePercent").value("30.00"))
                .andExpect(jsonPath("$.lines[0].bigChange").value(true))
                .andExpect(jsonPath("$.bigChanges").value(1))
                .andReturn());
        mvc.perform(post("/api/price-changes/" + doc2 + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(get("/api/prices").param("branchId", String.valueOf(branch)).param("q", "nimesil no sinov").cookie(purchaser))
                .andExpect(jsonPath("$.items[0].prices['" + base + "']").value("13000.00"));
        // Tarix: oldingi kun bo'yicha so'rov — narx hali yo'q
        mvc.perform(get("/api/prices").param("branchId", String.valueOf(branch)).param("q", "nimesil no sinov")
                        .param("at", LocalDate.parse(today()).minusDays(1).toString()).cookie(purchaser))
                .andExpect(jsonPath("$.items[0].code").exists())
                .andExpect(jsonPath("$.items[0].prices['" + base + "']").doesNotExist());

        // Ommaviy ustama: bazaviy narxdan +15% → Promo (E4: yaxlitlashsiz, tiyinigacha)
        mvc.perform(json(post("/api/price-changes/markup"), purchaser,
                        "{\"branchId\":" + branch + ",\"productIds\":[" + p + "],\"priceTypeId\":" + promo
                                + ",\"base\":\"BASE_PRICE\",\"percent\":15}"))
                .andExpect(jsonPath("$[0].basePrice").value("13000.00"))
                .andExpect(jsonPath("$[0].oldPrice").value("9500.50"))
                .andExpect(jsonPath("$[0].newPrice").value("14950.00"));
    }

    @Test
    void changesListFiltersAndCounts() throws Exception {
        long branch = branch();
        long p1 = product("Ketonal royxat sinov");
        long p2 = product("Analgin royxat sinov");
        long base = type("BASE");
        long promo = type("PROMO");
        Cookie purchaser = loginAs("PURCHASER", branch);
        long doc1 = id(mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today()
                        + "\",\"note\":\"Kuzgi aksiya\",\"lines\":[{\"productId\":" + p1 + ",\"priceTypeId\":" + base + ",\"newPrice\":\"5000\"}]}"))
                .andExpect(status().isCreated())
                .andReturn());
        mvc.perform(post("/api/price-changes/" + doc1 + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today()
                        + "\",\"lines\":[{\"productId\":" + p2 + ",\"priceTypeId\":" + promo + ",\"newPrice\":\"3000\"}]}"))
                .andExpect(status().isCreated());
        String b = String.valueOf(branch);
        String baseName = jdbc.sql("SELECT name FROM price_type WHERE id = :id").param("id", base).query(String.class).single();

        mvc.perform(get("/api/price-changes").param("branchId", b).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.totalAll").value(2))
                .andExpect(jsonPath("$.statusCounts[?(@.status == 'APPROVED')].count").value(contains(1)))
                .andExpect(jsonPath("$.statusCounts[?(@.status == 'DRAFT')].count").value(contains(1)))
                .andExpect(jsonPath("$.priceTypes", hasSize(2)))
                .andExpect(jsonPath("$.branches", hasSize(1)));
        mvc.perform(get("/api/price-changes").param("branchId", b).param("status", "APPROVED").cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.statusCounts[?(@.status == 'DRAFT')].count").value(contains(1)))
                .andExpect(jsonPath("$.items[0].note").value("Kuzgi aksiya"))
                .andExpect(jsonPath("$.items[0].branchName").value(matchesPattern("^Filial [A-Z]{3}$")))
                .andExpect(jsonPath("$.items[0].priceTypes", contains(baseName)));
        // Qidiruv: mahsulot nomi (kirillda ham), izoh, raqam
        mvc.perform(get("/api/price-changes").param("branchId", b).param("q", "кетонал").cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(doc1));
        mvc.perform(get("/api/price-changes").param("branchId", b).param("q", "aksiya").cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/price-changes").param("branchId", b).param("priceTypeIds", String.valueOf(promo)).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("DRAFT"));
        mvc.perform(get("/api/price-changes").param("branchId", b).param("from", LocalDate.parse(today()).plusDays(1).toString()).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.totalAll").value(2));
    }

    @Test
    void priceGridShowsCurrentAndNextPrice() throws Exception {
        long branch = branch();
        long p = product("Grid narx sinov");
        long base = type("BASE");
        Cookie purchaser = loginAs("PURCHASER", branch);
        String tomorrow = LocalDate.parse(today()).plusDays(3).toString();
        for (String[] x : new String[][] {{today(), "7000"}, {tomorrow, "7700"}}) {
            long doc = id(mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + x[0]
                            + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base + ",\"newPrice\":\"" + x[1] + "\"}]}"))
                    .andExpect(status().isCreated())
                    .andReturn());
            mvc.perform(post("/api/price-changes/" + doc + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));
        }
        String row = "$.items[?(@.productId == " + p + ")]";
        mvc.perform(get("/api/prices/grid").param("branchId", String.valueOf(branch)).param("priceTypeId", String.valueOf(base)).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batchLinked").value(false))
                .andExpect(jsonPath(row + ".currentPrice").value(contains("7000.00")))
                .andExpect(jsonPath(row + ".basePrice").value(contains("7000.00")))
                .andExpect(jsonPath(row + ".nextPrice").value(contains("7700.00")))
                .andExpect(jsonPath(row + ".nextFrom").value(contains(tomorrow)))
                .andExpect(jsonPath(row + ".vatRate").value(contains("12")));
        Cookie operator = loginAs("OPERATOR", branch);
        mvc.perform(get("/api/prices/grid").param("branchId", String.valueOf(branch)).param("priceTypeId", String.valueOf(base)).cookie(operator))
                .andExpect(status().isForbidden());
    }

    @Test
    void approvedFutureChangeCanBeCancelledButEffectiveCannot() throws Exception {
        long branch = branch();
        long p = product("Kelajak NO bekor sinov");
        long base = type("BASE");
        Cookie purchaser = loginAs("PURCHASER", branch);
        String later = LocalDate.parse(today()).plusDays(5).toString();
        long[] docs = new long[2];
        String[][] rows = {{today(), "5000"}, {later, "5500"}};
        for (int i = 0; i < 2; i++) {
            docs[i] = id(mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + rows[i][0]
                            + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base + ",\"newPrice\":\"" + rows[i][1] + "\"}]}"))
                    .andExpect(status().isCreated())
                    .andReturn());
            mvc.perform(post("/api/price-changes/" + docs[i] + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));
        }
        String row = "$.items[?(@.productId == " + p + ")]";
        mvc.perform(get("/api/prices/grid").param("branchId", String.valueOf(branch)).param("priceTypeId", String.valueOf(base)).cookie(purchaser))
                .andExpect(jsonPath(row + ".nextPrice").value(contains("5500.00")));

        // Kuchga kirgan — bekor qilinmaydi (API ham, baza ham)
        mvc.perform(json(post("/api/price-changes/" + docs[0] + "/cancel"), purchaser, "{\"reason\":\"Xato\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("priceChange.alreadyEffective"));
        assertThatThrownBy(() -> jdbc.sql("UPDATE price_change SET status = 'CANCELLED' WHERE id = :id").param("id", docs[0]).update())
                .hasMessageContaining("yakunlangan");

        // Kelajak — operator bekor qila olmaydi, xarid bekor qiladi; narx qatorlari olib tashlanadi
        Cookie operator = loginAs("OPERATOR", branch);
        mvc.perform(json(post("/api/price-changes/" + docs[1] + "/cancel"), operator, "{\"reason\":\"Xato\"}")).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/price-changes/" + docs[1] + "/cancel"), purchaser, "{\"reason\":\"Taʼminotchi narxni qaytardi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.decisionReason").value("Taʼminotchi narxni qaytardi"));
        assertThat(jdbc.sql("SELECT count(*) FROM price WHERE price_change_id = :id").param("id", docs[1]).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM price WHERE price_change_id = :id").param("id", docs[0]).query(Integer.class).single()).isOne();
        mvc.perform(get("/api/prices/grid").param("branchId", String.valueOf(branch)).param("priceTypeId", String.valueOf(base)).cookie(purchaser))
                .andExpect(jsonPath(row + ".currentPrice").value(contains("5000.00")))
                .andExpect(jsonPath(row + ".nextPrice").value(not(contains("5500.00"))));

        // Kuchdagi narx qatori bazada ham o'chirilmaydi; bekor qilingan NO qayta o'zgarmaydi
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM price WHERE price_change_id = :id").param("id", docs[0]).update())
                .hasMessageContaining("faqat qo'shiladigan");
        mvc.perform(json(post("/api/price-changes/" + docs[1] + "/cancel"), purchaser, "{\"reason\":\"Yana\"}")).andExpect(status().isConflict());
    }

    @Test
    void priceSetExcelExportAndImport() throws Exception {
        long branch = branch();
        long p1 = product("Excel narx sinov A");
        long p2 = product("Excel narx sinov B");
        String c1 = jdbc.sql("SELECT code FROM product WHERE id = :id").param("id", p1).query(String.class).single();
        String c2 = jdbc.sql("SELECT code FROM product WHERE id = :id").param("id", p2).query(String.class).single();
        Cookie purchaser = loginAs("PURCHASER", branch);

        MvcResult res = mvc.perform(json(post("/api/prices/grid/export"), purchaser, "{\"rows\":[{\"code\":\"" + c1
                        + "\",\"name\":\"Excel narx sinov A\",\"currentPrice\":\"1250000\",\"newPrice\":\"1300000.50\"},{\"code\":\"" + c2
                        + "\",\"name\":\"Excel narx sinov B\",\"currentPrice\":null,\"newPrice\":\"\"}]}"))
                .andExpect(status().isOk())
                .andReturn();
        byte[] exported = res.getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(exported))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(0).getCell(3).getStringCellValue()).isEqualTo("Yangi narx (QQS bilan)");
            assertThat(sh.getRow(1).getCell(2).getStringCellValue()).isEqualTo("1\u00A0250\u00A0000,00");
            assertThat(sh.getRow(1).getCell(3).getStringCellValue()).isEqualTo("1\u00A0300\u00A0000,50");
            assertThat(sh.getRow(2).getCell(3).getStringCellValue()).isEmpty();
        }
        // Eksport qilingan fayl qayta yuklanadi
        mvc.perform(multipart("/api/prices/grid/import").file(new MockMultipartFile("file", "narxlar.xlsx", null, exported)).with(csrf()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows").value(2))
                .andExpect(jsonPath("$.lines", hasSize(1)))
                .andExpect(jsonPath("$.lines[0].productId").value(p1))
                .andExpect(jsonPath("$.lines[0].price").value("1300000.50"))
                .andExpect(jsonPath("$.issues", hasSize(0)));

        // Rus sarlavhalari 2-qatorda; noma'lum kod, noto'g'ri narx, takror
        byte[] file;
        try (XSSFWorkbook wb = new XSSFWorkbook(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Лист1");
            sh.createRow(0).createCell(0).setCellValue("Прайс");
            String[][] data = {{"Код", "Наименование", "Новая цена"}, {c2, "B", "15 500,5"}, {"NOPE-1", "X", "100"}, {c1, "A", "-5"}, {c2, "B", "16000"}};
            for (int i = 0; i < data.length; i++) {
                Row r = sh.createRow(i + 1);
                for (int j = 0; j < data[i].length; j++) {
                    r.createCell(j).setCellValue(data[i][j]);
                }
            }
            sh.createRow(6).createCell(0).setCellValue(c1);
            sh.getRow(6).createCell(2).setCellValue(7777);
            wb.write(out);
            file = out.toByteArray();
        }
        mvc.perform(multipart("/api/prices/grid/import").file(new MockMultipartFile("file", "x.xlsx", null, file)).with(csrf()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows").value(5))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andExpect(jsonPath("$.lines[0].price").value("15500.50"))
                .andExpect(jsonPath("$.lines[1].productId").value(p1))
                .andExpect(jsonPath("$.lines[1].price").value("7777.00"))
                .andExpect(jsonPath("$.issues[*].reason").value(contains("CODE_UNKNOWN", "PRICE_BAD", "DUPLICATE")))
                .andExpect(jsonPath("$.issues[0].row").value(4));

        mvc.perform(multipart("/api/prices/grid/import").file(new MockMultipartFile("file", "x.xlsx", null, "salom".getBytes())).with(csrf()).cookie(purchaser))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("prices.import.badFile"));
        Cookie operator = loginAs("OPERATOR", branch);
        mvc.perform(multipart("/api/prices/grid/import").file(new MockMultipartFile("file", "x.xlsx", null, file)).with(csrf()).cookie(operator))
                .andExpect(status().isForbidden());
    }

    @Test
    void validationsAndCancel() throws Exception {
        long branch = branch();
        long other = branch();
        long p = product("Validatsiya NO");
        long base = type("BASE");
        Cookie manager = loginAs("BRANCH_MANAGER", branch);
        String line = "[{\"productId\":" + p + ",\"priceTypeId\":" + base + ",\"newPrice\":\"5000\"}]";

        mvc.perform(json(post("/api/price-changes"), manager, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"2020-01-01\",\"lines\":" + line + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("priceChange.pastDate"));
        mvc.perform(json(post("/api/price-changes"), manager, "{\"branchId\":" + other + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":" + line + "}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/price-changes"), manager, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(post("/api/price-changes"), manager, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today()
                        + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base + ",\"newPrice\":\"5000\"},{\"productId\":" + p
                        + ",\"priceTypeId\":" + base + ",\"newPrice\":\"6000\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("priceChange.duplicateLine"));

        long doc = id(mvc.perform(json(post("/api/price-changes"), manager,
                        "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":" + line + "}"))
                .andExpect(status().isCreated())
                .andReturn());
        // Tasdiq faqat Direktor tasdig'ida turgan hujjatga
        Cookie director = loginAs("DIRECTOR", null);
        mvc.perform(json(post("/api/price-changes/" + doc + "/approve"), director, "{\"pin\":\"4826\"}")).andExpect(status().isConflict());
        mvc.perform(json(post("/api/price-changes/" + doc + "/approve"), manager, "{\"pin\":\"4826\"}")).andExpect(status().isForbidden());
        mvc.perform(json(post("/api/price-changes/" + doc + "/cancel"), manager, "{\"reason\":\"Xato kiritildi\"}"))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.decisionReason").value("Xato kiritildi"));
        mvc.perform(post("/api/price-changes/" + doc + "/submit").with(csrf()).cookie(manager)).andExpect(status().isConflict());
        Cookie operator = loginAs("OPERATOR", branch);
        mvc.perform(json(post("/api/price-changes"), operator, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":" + line + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/price-changes").param("branchId", String.valueOf(branch)).cookie(operator))
                .andExpect(jsonPath("$.items[0].status").value("CANCELLED"));
    }

    @Test
    void belowCostNeedsDirector() throws Exception {
        long branch = branch();
        long p = product("Tannarx NO sinov");
        long base = type("BASE");
        var w = tx.execute(st -> warehouses.create(branch, "NO ombor " + branch, null, java.util.Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == uz.yuzplus.inventory.ZoneType.MAIN).findFirst().orElseThrow().id();
        tx.executeWithoutResult(st -> {
            long b = ledger.createBatch(p, "T-1", null, LocalDate.of(2029, 1, 31), uz.yuzplus.shared.money.Money.of("12000"), false, "KR", null);
            long bonus = ledger.createBatch(p, "T-1", null, LocalDate.of(2029, 1, 31), uz.yuzplus.shared.money.Money.ZERO, true, "KR", null);
            ledger.post(new uz.yuzplus.inventory.StockLedger.DocRef("KR", 1, "KR-TST-000001"),
                    java.util.List.of(uz.yuzplus.inventory.StockLedger.Move.in(main, b, 5), uz.yuzplus.inventory.StockLedger.Move.in(main, bonus, 1)));
        });
        Cookie purchaser = loginAs("PURCHASER", branch);
        String body = "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base
                + ",\"newPrice\":\"PRICE\"}]}";
        // Tannarxdan past (bonus partiya 0 hisobga olinmaydi) — Direktor tasdig'iga
        long low = id(mvc.perform(json(post("/api/price-changes"), purchaser, body.replace("PRICE", "11999.99"))).andReturn());
        mvc.perform(post("/api/price-changes/" + low + "/submit").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        mvc.perform(get("/api/prices").param("branchId", String.valueOf(branch)).param("q", "tannarx no sinov").cookie(purchaser))
                .andExpect(jsonPath("$.items[0].prices['" + base + "']").doesNotExist());
        Cookie director = loginAs("DIRECTOR", null);
        mvc.perform(json(post("/api/price-changes/" + low + "/reject"), director, "{\"reason\":\"Tannarxdan past\"}"))
                .andExpect(jsonPath("$.status").value("REJECTED"));
        // NO hujjati: tannarx (eng yuqori partiya tannarxi) — faqat prices.cost bilan; ishlab chiqaruvchi qatorda
        mvc.perform(get("/api/price-changes/" + low).cookie(director))
                .andExpect(jsonPath("$.lines[0].cost").value("12000.00"))
                .andExpect(jsonPath("$.decidedBy").isNotEmpty());
        // XV-3 (08.12): tannarx — bitta kalit prices.cost; Xarid uni Narxlar sahifasida koʻradi (SPEC 3)
        mvc.perform(get("/api/price-changes/" + low).cookie(purchaser))
                .andExpect(jsonPath("$.lines[0].cost").value("12000.00"))
                .andExpect(jsonPath("$.lines[0].productName").value("Tannarx NO sinov"));
        // Bildirishnomalar: tasdiq kutmoqda — Direktorga (prices.below), rad etildi — muallifga (Xarid)
        String link = "/prices?tab=documents&open=" + low;
        assertThat(jdbc.sql("""
                SELECT count(*) FROM notification n JOIN employee e ON e.id = n.employee_id JOIN role r ON r.id = e.role_id
                WHERE n.kind = 'priceChange.approval' AND n.link = :l AND r.code = 'DIRECTOR'""").param("l", link).query(Integer.class).single())
                .isPositive();
        assertThat(jdbc.sql("""
                SELECT n.body FROM notification n JOIN price_change c ON c.created_by = n.employee_id
                WHERE n.kind = 'priceChange.rejected' AND n.link = :l AND c.id = :id""").param("l", link).param("id", low)
                .query(String.class).single()).isEqualTo("Tannarxdan past");
        // Ommaviy ustama kirim narxidan (+10%): XV-3 (08.12) — Xarid Narxlarda tannarxni koʻradi (prices.cost)
        for (String kind : new String[] {"AVG_RECEIPT", "LAST_RECEIPT"}) {
            mvc.perform(json(post("/api/price-changes/markup"), purchaser, "{\"branchId\":" + branch + ",\"productIds\":[" + p
                            + "],\"priceTypeId\":" + base + ",\"base\":\"" + kind + "\",\"percent\":10}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].basePrice").value("12000.00"))
                    .andExpect(jsonPath("$[0].newPrice").value("13200.00"));
        }
        // XH 27.12: prices.create bor, prices.cost yoʻq rol — kirim narxidan ustama rad (0% → aynan tannarx chiqardi); asos narxdan — mumkin
        String code = "NOCOST" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        long role = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :c, false, 'own') RETURNING id").param("c", code)
                .query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'prices.create')").param("r", role).update();
        Cookie noCost = loginAs(code, branch);
        for (String kind : new String[] {"AVG_RECEIPT", "LAST_RECEIPT"}) {
            mvc.perform(json(post("/api/price-changes/markup"), noCost, "{\"branchId\":" + branch + ",\"productIds\":[" + p
                            + "],\"priceTypeId\":" + base + ",\"base\":\"" + kind + "\",\"percent\":0}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(json(post("/api/price-changes/markup"), noCost, "{\"branchId\":" + branch + ",\"productIds\":[" + p
                        + "],\"priceTypeId\":" + base + ",\"base\":\"BASE_PRICE\",\"percent\":10}"))
                .andExpect(status().isOk());
        // Tannarxga teng — darhol kuchga kiradi
        long ok = id(mvc.perform(json(post("/api/price-changes"), purchaser, body.replace("PRICE", "12000"))).andReturn());
        mvc.perform(post("/api/price-changes/" + ok + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Autowired
    PriceBook priceBook;

    private long receiptLine(long receipt, int no, long product, long zone, int received) {
        return jdbc.sql("""
                INSERT INTO receipt_line (receipt_id, line_no, product_id, batch_number, expiry_date, zone_id, qty, price, received_qty,
                                          damaged_qty)
                VALUES (:r, :no, :p, :bn, DATE '2030-01-31', :z, :q, 1000, :q, 0) RETURNING id""")
                .param("q", received)
                .param("r", receipt)
                .param("no", no)
                .param("p", product)
                .param("bn", "KB-" + no)
                .param("z", zone)
                .query(Long.class)
                .single();
    }

    private long receipt(long branch, long warehouse, String status) {
        long supplier = jdbc.sql("INSERT INTO counterparty (tin, name, is_supplier) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(700_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "Ta'minotchi " + UUID.randomUUID().toString().substring(0, 6))
                .query(Long.class)
                .single();
        boolean posted = "POSTED".equals(status);
        return jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, prepaid, status,
                                     accepted_at, posted_at, debt_amount, created_by)
                VALUES (:n, :b, :w, :s, CURRENT_DATE, 'TRANSFER', true, :st, CASE WHEN :p THEN now() END, CASE WHEN :p THEN now() END,
                        CASE WHEN :p THEN 0 END, (SELECT min(id) FROM employee)) RETURNING id""")
                .param("n", "KR-T-" + UUID.randomUUID().toString().substring(0, 8))
                .param("b", branch)
                .param("w", warehouse)
                .param("s", supplier)
                .param("st", status)
                .param("p", posted)
                .query(Long.class)
                .single();
    }

    @Test
    void receiptModeSetsBatchPricesAndWeightedAverage() throws Exception {
        long branch = branch();
        long p = product("Kirimnarx sinov");
        long other = product("Boshqa kirim sinov");
        long base = type("BASE");
        var w = tx.execute(st -> warehouses.create(branch, "KB ombor " + branch, null, java.util.Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == uz.yuzplus.inventory.ZoneType.MAIN).findFirst().orElseThrow().id();
        // Partiya manbai — kirim QATORI (batch.source_id = receipt_line.id, Receipts.accept kabi), kirimning oʻzi emas (egasi 27.11:
        // 65 qatorli kirimdan faqat 1 ta partiya chiqqan edi).
        long rc = receipt(branch, w.id(), "DRAFT");
        long draftRc = receipt(branch, w.id(), "DRAFT");
        long l1 = receiptLine(rc, 1, p, main, 3);
        long l2 = receiptLine(rc, 2, p, main, 7);
        long l3 = receiptLine(draftRc, 1, other, main, 1);
        jdbc.sql("UPDATE receipt SET status = 'POSTED', accepted_at = now(), posted_at = now(), debt_amount = 0 WHERE id = :r")
                .param("r", rc)
                .update();
        long[] b = new long[3];
        tx.executeWithoutResult(st -> {
            b[0] = ledger.createBatch(p, "KB-1", null, LocalDate.of(2028, 1, 31), uz.yuzplus.shared.money.Money.of("1000"), false, "KR", l1);
            b[1] = ledger.createBatch(p, "KB-2", null, LocalDate.of(2029, 1, 31), uz.yuzplus.shared.money.Money.of("1000"), false, "KR", l2);
            b[2] = ledger.createBatch(other, "KB-3", null, LocalDate.of(2029, 1, 31), uz.yuzplus.shared.money.Money.of("500"), false, "KR", l3);
            ledger.post(new uz.yuzplus.inventory.StockLedger.DocRef("KR", rc, "KR-TST-" + rc),
                    java.util.List.of(uz.yuzplus.inventory.StockLedger.Move.in(main, b[0], 3), uz.yuzplus.inventory.StockLedger.Move.in(main, b[1], 7)));
        });
        Cookie purchaser = loginAs("PURCHASER", branch);
        // Bazaviy mahsulot narxi 1200
        long plain = id(mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today()
                + "\",\"lines\":[{\"productId\":" + p + ",\"priceTypeId\":" + base + ",\"newPrice\":\"1200\"}]}")).andReturn());
        mvc.perform(post("/api/price-changes/" + plain + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));

        String head = "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"receiptId\":RC,\"lines\":[";
        String line = "{\"productId\":@ID,\"priceTypeId\":" + base + ",\"newPrice\":\"@PRICE\",\"batchId\":@B}";
        // O'tkazilmagan kirim — rad
        mvc.perform(json(post("/api/price-changes"), purchaser, head.replace("RC", "" + draftRc)
                        + line.replace("@ID", "" + other).replace("@PRICE", "600").replace("@B", "" + b[2]) + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("priceChange.receiptNotPosted"));
        // Boshqa kirim partiyasi — rad
        mvc.perform(json(post("/api/price-changes"), purchaser, head.replace("RC", "" + rc)
                        + line.replace("@ID", "" + other).replace("@PRICE", "600").replace("@B", "" + b[2]) + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("priceChange.batchNotInReceipt"));
        // Rejimsiz partiya — rad
        mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today() + "\",\"lines\":["
                        + line.replace("@ID", "" + p).replace("@PRICE", "600").replace("@B", "" + b[0]) + "]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("priceChange.batchWithoutReceipt"));
        // Partiyalarga narx: KB-1 → 1000 (tannarxga teng), KB-2 → 1100
        MvcResult created = mvc.perform(json(post("/api/price-changes"), purchaser, head.replace("RC", "" + rc)
                        + line.replace("@ID", "" + p).replace("@PRICE", "1000").replace("@B", "" + b[0]) + ","
                        + line.replace("@ID", "" + p).replace("@PRICE", "1100").replace("@B", "" + b[1]) + "]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.receiptId").value(rc))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andExpect(jsonPath("$.lines[0].batchNumber").value("KB-1"))
                .andExpect(jsonPath("$.lines[0].oldPrice").value("1200.00"))
                .andReturn();
        long doc = id(created);
        mvc.perform(post("/api/price-changes/" + doc + "/submit").with(csrf()).cookie(purchaser)).andExpect(jsonPath("$.status").value("APPROVED"));
        // Server PDF (OpenHTMLtoPDF): raqam, oʻzbekcha harflar, partiya, pul formati
        byte[] pdfBytes = mvc.perform(get("/api/price-changes/" + doc + "/pdf").cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();
        try (var pdfDoc = org.apache.pdfbox.Loader.loadPDF(pdfBytes)) {
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(pdfDoc).replace('\u00A0', ' ');
            org.assertj.core.api.Assertions.assertThat(text).contains("Narx oʻzgarishi", "NO-", "KB-1", "1 100,00", "Kirim boʻyicha");
        }
        mvc.perform(get("/api/price-changes").param("branchId", String.valueOf(branch)).cookie(purchaser))
                .andExpect(jsonPath("$.items[0].receiptNumber").value(matchesPattern("^KR-T-.*")));
        // Mahsulot narxi o'zgarmaydi; partiya narxlari alohida
        mvc.perform(get("/api/prices").param("branchId", String.valueOf(branch)).param("q", "kirimnarx sinov").cookie(purchaser))
                .andExpect(jsonPath("$.items[0].prices['" + base + "']").value("1200.00"));
        mvc.perform(get("/api/price-changes/receipt-batches/" + rc).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].qty").value(3))
                .andExpect(jsonPath("$.items[0].cost").value("1000.00")) // XV-3: Xarid — prices.cost
                .andExpect(jsonPath("$.items[1].batchPrices['" + base + "']").value("1100.00"))
                .andExpect(jsonPath("$.items[1].productPrices['" + base + "']").value("1200.00"));
        mvc.perform(get("/api/price-changes/receipt-batches/" + draftRc).cookie(purchaser)).andExpect(status().isBadRequest());

        // Narx tanlash: partiya narxi ustun; bir necha partiya — o'rtacha tortilgan; partiyasiz qism — mahsulot narxida
        LocalDate t = LocalDate.parse(today());
        var q = priceBook.quotes(branch, null, java.util.Map.of(p, java.util.List.of(new PriceBook.BatchShare(b[0], 3),
                new PriceBook.BatchShare(b[1], 7))), t).get(p);
        org.assertj.core.api.Assertions.assertThat(q.price()).isEqualTo(uz.yuzplus.shared.money.Money.of("1070"));
        org.assertj.core.api.Assertions.assertThat(q.batchPriced()).isTrue();
        var mixed = priceBook.quotes(branch, null, java.util.Map.of(p, java.util.List.of(new PriceBook.BatchShare(b[1], 1),
                new PriceBook.BatchShare(null, 1))), t).get(p);
        org.assertj.core.api.Assertions.assertThat(mixed.price()).isEqualTo(uz.yuzplus.shared.money.Money.of("1150"));
        var none = priceBook.quotes(branch, null, java.util.Map.of(p, java.util.List.of(new PriceBook.BatchShare(null, 5))), t).get(p);
        org.assertj.core.api.Assertions.assertThat(none.price()).isEqualTo(uz.yuzplus.shared.money.Money.of("1200"));
        org.assertj.core.api.Assertions.assertThat(none.batchPriced()).isFalse();

        // Partiya tannarxidan past — Direktor tasdig'iga
        long low = id(mvc.perform(json(post("/api/price-changes"), purchaser, head.replace("RC", "" + rc)
                        + line.replace("@ID", "" + p).replace("@PRICE", "999.99").replace("@B", "" + b[0]) + "]}")).andReturn());
        mvc.perform(post("/api/price-changes/" + low + "/submit").with(csrf()).cookie(purchaser))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
    }

    @Test
    void priceGridSortingAndExcelExport() throws Exception {
        long branch = branch();
        String tag = "nx" + UUID.randomUUID().toString().substring(0, 5);
        long b = product("Beta " + tag);
        long a = product("Alfa " + tag);
        long base = type("BASE");
        Cookie purchaser = loginAs("PURCHASER", branch);
        long doc = id(mvc.perform(json(post("/api/price-changes"), purchaser, "{\"branchId\":" + branch + ",\"effectiveFrom\":\"" + today()
                        + "\",\"lines\":[{\"productId\":" + a + ",\"priceTypeId\":" + base + ",\"newPrice\":\"1250000\"}]}"))
                .andExpect(status().isCreated())
                .andReturn());
        mvc.perform(post("/api/price-changes/" + doc + "/submit").with(csrf()).cookie(purchaser)).andExpect(status().isOk());

        mvc.perform(get("/api/prices").param("branchId", "" + branch).param("q", tag).cookie(purchaser))
                .andExpect(jsonPath("$.items[*].productId").value(contains((int) a, (int) b)));
        mvc.perform(get("/api/prices").param("branchId", "" + branch).param("q", tag).param("sort", "NAME").param("desc", "true").cookie(purchaser))
                .andExpect(jsonPath("$.items[*].productId").value(contains((int) b, (int) a)));
        mvc.perform(get("/api/prices").param("branchId", "" + branch).param("q", tag).param("sort", "MANUFACTURER").cookie(purchaser))
                .andExpect(status().isOk());
        mvc.perform(get("/api/prices").param("branchId", "" + branch).param("q", tag).param("sort", "CODE").cookie(purchaser))
                .andExpect(status().isOk());

        MvcResult res = mvc.perform(get("/api/prices/export").param("branchId", "" + branch).param("q", tag).cookie(purchaser))
                .andExpect(status().isOk())
                .andReturn();
        String baseName = jdbc.sql("SELECT name FROM price_type WHERE id = :id").param("id", base).query(String.class).single();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(res.getResponse().getContentAsByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            Row h = sheet.getRow(0);
            int col = -1;
            for (int i = 3; i < h.getLastCellNum(); i++) {
                if (baseName.equals(h.getCell(i).getStringCellValue())) {
                    col = i;
                }
            }
            assertThat(col).isGreaterThanOrEqualTo(3);
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("Alfa " + tag);
            assertThat(sheet.getRow(1).getCell(col).getStringCellValue()).isEqualTo("1\u00A0250\u00A0000,00");
            assertThat(sheet.getRow(2).getCell(col).getStringCellValue()).isEmpty();
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("Jami");
            assertThat(sheet.getRow(3).getCell(1).getNumericCellValue()).isEqualTo(2.0);
        }
        // Boshqa filial xodimi — topilmaydi
        Cookie other = loginAs("PURCHASER", branch());
        mvc.perform(get("/api/prices/export").param("branchId", "" + branch).cookie(other)).andExpect(status().isNotFound());
    }
}
