package uz.yuzplus.catalog.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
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
import uz.yuzplus.UniqueCodes;

/**
 * V1Y-1: mahsulotning ixtiyoriy «Xalqaro nomi (MNN)» maydoni — yaratish/tahrirlash, ro'yxat va qidiruv (mahsulotlar, «O'rtacha sotuv»,
 * buyurtmaga mahsulot qo'shish), import (usta va .xlsx) hamda eksport ustuni.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProductMnnIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "mnn" + UniqueCodes.hex(8);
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

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie session, String body) {
        return b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String uniq() {
        return UniqueCodes.hex(6);
    }

    private String body(String name, String mnn) {
        long unit = jdbc.sql("SELECT id FROM unit WHERE short_name = 'dona'").query(Long.class).single();
        return "{\"name\":\"" + name + "\",\"unitId\":" + unit
                + ",\"barcodes\":[\"IT-" + UUID.randomUUID().toString().substring(0, 12) + "\"]"
                + ",\"controlled\":false,\"marked\":false,\"prescription\":false,\"vatRate\":\"12\""
                + (mnn == null ? "" : ",\"mnn\":\"" + mnn + "\"") + "}";
    }

    private static long id(MvcResult r) throws Exception {
        return Long.parseLong(r.getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*", "$1"));
    }

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = java.util.concurrent.ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Filial ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(UniqueCodes.nextLong(500_000_000L, 500_000_000L + 99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    @Test
    void createEditAndSearchByMnn() throws Exception {
        Cookie purchaser = loginAs("PURCHASER", null);
        String tag = uniq();
        String mnn = "Omeprazolum" + tag;
        // Yaratish: MNN saqlanadi va kartada qaytadi
        long id = id(mvc.perform(json(post("/api/products"), purchaser, body("Omez " + tag + " 20 mg", "  " + mnn + " ")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mnn").value(mnn))
                .andReturn());
        // MNNsiz mahsulot — null; bo'sh satr ham null
        long plain = id(mvc.perform(json(post("/api/products"), purchaser, body("Oddiy " + tag, "   ")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mnn").doesNotExist())
                .andReturn());
        assertThat(jdbc.sql("SELECT mnn FROM product WHERE id = :id").param("id", plain).query(String.class).optional()).isEmpty();

        // Ro'yxat: MNN bo'yicha (lotin va kirill) topiladi, qatorda mnn bor, «topilgan joy» yo'q (MNN nom ostida ko'rinadi)
        mvc.perform(get("/api/products").param("q", mnn.toLowerCase()).cookie(purchaser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].mnn").value(mnn))
                .andExpect(jsonPath("$.items[0].match").doesNotExist());
        mvc.perform(get("/api/products").param("q", "омепразолум" + tag).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id));
        // Bir nechta so'z: nom + MNN
        mvc.perform(get("/api/products").param("q", "omez " + mnn).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1));
        // LIKE belgilari ekranlanadi
        mvc.perform(get("/api/products").param("q", "omeprazolum%" + tag).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(0));

        // Tahrirlash: yangi MNN — eski bo'yicha topilmaydi, yangisi bo'yicha topiladi
        String mnn2 = "Pantoprazolum" + tag;
        mvc.perform(json(put("/api/products/" + id), purchaser, body("Omez " + tag + " 20 mg", mnn2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mnn").value(mnn2));
        mvc.perform(get("/api/products").param("q", "pantoprazolum" + tag).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].mnn").value(mnn2));
        mvc.perform(get("/api/products").param("q", "omeprazolum" + tag).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(0));
        // Tarix (audit) — MNN o'zgarishi yozilgan
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE entity_type = 'product' AND entity_id = :id AND action = 'product.update'"
                        + " AND new_value ->> 'mnn' = :m").param("id", String.valueOf(id)).param("m", mnn2).query(Long.class).single())
                .isEqualTo(1L);
        // Juda uzun — 400
        mvc.perform(json(put("/api/products/" + id), purchaser, body("Omez " + tag + " 20 mg", "M".repeat(301))))
                .andExpect(status().isBadRequest());
        // MNNsiz tahrir — tozalanadi
        mvc.perform(json(put("/api/products/" + id), purchaser, body("Omez " + tag + " 20 mg", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mnn").doesNotExist());
        mvc.perform(get("/api/products").param("q", "pantoprazolum" + tag).cookie(purchaser))
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void avgSalesAndOrderCatalogFindByMnn() throws Exception {
        long b = branch();
        long w = jdbc.sql("INSERT INTO warehouse (branch_id, name) VALUES (:b, :n) RETURNING id").param("b", b).param("n", "MNN " + uniq())
                .query(Long.class).single();
        Cookie purchaser = loginAs("PURCHASER", null);
        String tag = uniq();
        String mnn = "Metamizolum" + tag;
        long id = id(mvc.perform(json(post("/api/products"), purchaser, body("Analgin " + tag, mnn))).andExpect(status().isCreated()).andReturn());

        // «O'rtacha sotuv» qidiruvi
        Cookie director = loginAs("DIRECTOR", b);
        mvc.perform(get("/api/avg-sales/search").param("q", "metamizolum" + tag).cookie(director))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].productId").value(id));
        // Buyurtma qatoriga mahsulot qo'shish katalogi (qoldiqsiz ham)
        Cookie operator = loginAs("OPERATOR", b);
        mvc.perform(get("/api/orders/catalog").param("warehouseId", String.valueOf(w)).param("q", "метамизолум" + tag)
                        .param("inStockOnly", "false").cookie(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].productId").value(id));
    }

    private static String row(int n, String... kv) {
        StringBuilder sb = new StringBuilder("{\"row\":" + n + ",\"values\":{");
        for (int i = 0; i < kv.length; i += 2) {
            sb.append(i == 0 ? "" : ",").append('"').append(kv[i]).append("\":\"").append(kv[i + 1]).append('"');
        }
        return sb.append("}}").toString();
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
    void importColumnAndExport() throws Exception {
        Cookie c = loginAs("PURCHASER", null);
        String tag = uniq();
        String ikpu = "12345678901234567";
        // Import ustasi: ixtiyoriy «mnn» ustuni; bo'sh — null; juda uzun — xato
        String body = "{\"rows\":[" + String.join(",",
                row(1, "name", "Mnn A " + tag, "classifier", "Ibuprofen", "maker", "Mnn Zavod " + tag, "cat", "Mnn Kat " + tag,
                        "ikpu", ikpu, "farmId", "M1", "barcode", "IT-A" + tag, "mnn", "Ibuprofenum" + tag),
                row(2, "name", "Mnn B " + tag, "classifier", "X", "maker", "Mnn Zavod " + tag, "cat", "Mnn Kat " + tag,
                        "ikpu", ikpu, "farmId", "M2", "barcode", "IT-B" + tag, "mnn", ""),
                row(3, "name", "Mnn C " + tag, "classifier", "X", "maker", "Mnn Zavod " + tag, "cat", "Mnn Kat " + tag,
                        "ikpu", ikpu, "farmId", "M3", "barcode", "IT-C" + tag, "mnn", "M".repeat(301))) + "]}";
        mvc.perform(post("/api/products/import/check").param("apply", "true").contentType(MediaType.APPLICATION_JSON).content(body)
                        .with(csrf()).cookie(c))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(2))
                .andExpect(jsonPath("$.rows[2].status").value("ERROR"))
                .andExpect(jsonPath("$.rows[2].messages[0].key").value("pTooLong"))
                .andExpect(jsonPath("$.rows[2].messages[0].params.f").value("mnn"));
        assertThat(jdbc.sql("SELECT mnn FROM product WHERE name = :n").param("n", "Mnn A " + tag).query(String.class).single())
                .isEqualTo("Ibuprofenum" + tag);
        assertThat(jdbc.sql("SELECT mnn FROM product WHERE name = :n").param("n", "Mnn B " + tag).query(String.class).optional()).isEmpty();
        mvc.perform(get("/api/products").param("q", "ibuprofenum" + tag).cookie(c)).andExpect(jsonPath("$.total").value(1));

        // .xlsx import: «MNN» sarlavhasi
        String code = String.valueOf(UniqueCodes.nextInt(10_000_000, 10_000_000 + 89_999_999));
        MockMultipartFile file = xlsx(new String[][] {
            {"Kod", "Nomi", "Birlik", "Shtrix-kod", "MNN"},
            {code, "Mnn X " + tag, "dona", "IT-X" + tag, "Diclofenacum" + tag},
        });
        mvc.perform(multipart("/api/products/import").file(file).param("apply", "true").with(csrf()).cookie(c))
                .andExpect(jsonPath("$.applied").value(true));
        assertThat(jdbc.sql("SELECT mnn FROM product WHERE code = :c").param("c", code).query(String.class).single())
                .isEqualTo("Diclofenacum" + tag);

        // Eksport: «MNN» ustuni (nomdan keyin) — MNN bo'yicha qidiruv bilan
        byte[] out = mvc.perform(get("/api/products/export").param("q", "diclofenacum" + tag).cookie(c))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet s = wb.getSheetAt(0);
            assertThat(s.getRow(0).getCell(2).getStringCellValue()).isEqualTo("MNN");
            assertThat(s.getRow(1).getCell(0).getStringCellValue()).isEqualTo(code);
            assertThat(s.getRow(1).getCell(2).getStringCellValue()).isEqualTo("Diclofenacum" + tag);
            assertThat(s.getLastRowNum()).isEqualTo(1);
        }
    }
}
