package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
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
import org.springframework.test.web.servlet.ResultActions;
import uz.yuzplus.TestcontainersConfig;

/**
 * KOʻCH-2: {@code POST /api/migration/runs} — varaq turlari, BQ1 tekshiruvi, hech narsa yaratilmaydi, run saqlanadi (fayl matni emas),
 * «allaqachon koʻchirilgan» ogohlantirishi, tarix; ruxsat ({@code migration.run}) va «Yangi imkoniyatlar» kaliti.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class MigrationIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private Cookie loginAs(String role) throws Exception {
        String login = "koch" + UUID.randomUUID().toString().substring(0, 8);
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

    private static void sheet(XSSFWorkbook wb, String name, List<List<String>> rows) {
        Sheet s = wb.createSheet(name);
        for (int i = 0; i < rows.size(); i++) {
            Row r = s.createRow(i);
            for (int c = 0; c < rows.get(i).size(); c++) {
                r.createCell(c).setCellValue(rows.get(i).get(c));
            }
        }
    }

    /** Mahsulotlar + mijozlar roʻyxati + kassa (kassa — filial topilmasa xato beradi, shuning uchun alohida). */
    private static byte[] cards(String marker) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Mahsulotlar", List.of(
                    List.of("Mahsulot kodi", "Mahsulot nomi", "Ishlab chiqaruvchi", "MXIK", "Toifa"),
                    List.of("K" + marker, "Koʻch dori " + marker, "Nika Pharm", "03004001001000000", "Dorilar"),
                    List.of("K2" + marker, "Koʻch dori 2 " + marker, "Nika Pharm", "03004001001000000", "Dorilar")));
            sheet(wb, "Mijozlar", List.of(List.of("STIR", "Mijoz nomi", "Manzil", "Telefon"),
                    List.of("301234567", "Shifo " + marker, "Toshkent", "+998901234567")));
            sheet(wb, "Izoh", List.of(List.of("Bu fayl sinov uchun")));
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] money(String branch) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Kassa va bank", List.of(List.of("Filial", "Hisob", "Summa"), List.of(branch, "Yoʻq kassa", "1000")));
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static MockMultipartFile file(String name, byte[] bytes) {
        return new MockMultipartFile("files", name, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);
    }

    private ResultActions start(Cookie session, MockMultipartFile... files) throws Exception {
        var req = multipart("/api/migration/runs");
        for (MockMultipartFile f : files) {
            req.file(f);
        }
        return mvc.perform(req.param("source", "SMARTUP").param("date", LocalDate.now(ZoneId.of("Asia/Tashkent")).toString())
                        .with(csrf()).cookie(session))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    @Test
    void checkRecognisesSheetsWritesNothingAndKeepsHistory() throws Exception {
        Cookie director = loginAs("DIRECTOR");
        String marker = String.valueOf(ThreadLocalRandom.current().nextInt(1_000_000, 9_999_999));
        byte[] cards = cards(marker);
        long products = count("SELECT count(*) FROM product");
        long parties = count("SELECT count(*) FROM counterparty");
        long docs = count("SELECT count(*) FROM opening_finance");

        // Kalit oʻchiq — API yopiq
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        start(director, file("smartup.xlsx", cards)).andExpect(status().isForbidden());

        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            MvcResult r = start(director, file("smartup.xlsx", cards), file("kassa.xlsx", money("YOQ" + marker)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("CHECKED"))
                    .andExpect(jsonPath("$.source").value("SMARTUP"))
                    .andExpect(jsonPath("$.createdBy").value("Sinov DIRECTOR"))
                    .andExpect(jsonPath("$.files", hasSize(2)))
                    .andExpect(jsonPath("$.files[0].sha256").value(Migrations.sha256(cards)))
                    .andExpect(jsonPath("$.files[0].prior").doesNotExist())
                    .andExpect(jsonPath("$.sheets", hasSize(4)))
                    .andExpect(jsonPath("$.sheets[0].kind").value("PRODUCTS"))
                    .andExpect(jsonPath("$.sheets[0].rows").value(2))
                    .andExpect(jsonPath("$.sheets[1].kind").value("CUSTOMERS"))
                    .andExpect(jsonPath("$.sheets[2].kind").value("UNKNOWN"))
                    .andExpect(jsonPath("$.sheets[3].file").value(1))
                    .andExpect(jsonPath("$.sheets[3].kind").value("MONEY"))
                    // Kassa varagʻi BQ1 qoidasi bilan tekshirildi: filial topilmadi — qoʻllash yopiq
                    .andExpect(jsonPath("$.opening", hasSize(1)))
                    .andExpect(jsonPath("$.opening[0].canApply").value(false))
                    .andExpect(jsonPath("$.canApply").value(false))
                    .andReturn();
            long runId = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();

            // Hech narsa yaratilmadi; faqat run va fayl xeshlari saqlandi (fayl matni emas)
            assertThat(count("SELECT count(*) FROM product")).isEqualTo(products);
            assertThat(count("SELECT count(*) FROM counterparty")).isEqualTo(parties);
            assertThat(count("SELECT count(*) FROM opening_finance")).isEqualTo(docs);
            assertThat(jdbc.sql("SELECT status FROM migration_run WHERE id = :id").param("id", runId).query(String.class).single())
                    .isEqualTo("CHECKED");
            assertThat(jdbc.sql("SELECT count(*) FROM migration_run_file WHERE run_id = :id").param("id", runId).query(Long.class).single())
                    .isEqualTo(2);
            assertThat(jdbc.sql("SELECT summary::text FROM migration_run WHERE id = :id").param("id", runId).query(String.class).single())
                    .contains("PRODUCTS").doesNotContain("Koʻch dori");
            assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'migration.check' AND entity_id = :id")
                    .param("id", String.valueOf(runId)).query(Long.class).single()).isEqualTo(1);

            // Toʻgʻri kassa fayli — qoʻllash mumkin
            start(director, file("smartup.xlsx", cards)).andExpect(status().isCreated()).andExpect(jsonPath("$.canApply").value(true));

            // Shu fayl bilan koʻchirish oʻtkazilgan boʻlsa — «allaqachon koʻchirilgan» ogohlantirishi
            jdbc.sql("UPDATE migration_run SET status = 'POSTED', applied_at = now() WHERE id = :id").param("id", runId).update();
            start(director, file("qayta.xlsx", cards))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.files[0].prior.runId").value(runId))
                    .andExpect(jsonPath("$.files[0].prior.status").value("POSTED"))
                    .andExpect(jsonPath("$.files[0].prior.by").value("Sinov DIRECTOR"));

            mvc.perform(get("/api/migration/runs").cookie(director))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].id", hasItem((int) runId)))
                    .andExpect(jsonPath("$[0].files[0]").value("qayta.xlsx"))
                    .andExpect(jsonPath("$[0].summary.sheets[0].kind").value("PRODUCTS"));
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    @Test
    void onlyMigrationRunHoldersMayStart() throws Exception {
        Cookie admin = loginAs("ADMIN");
        Cookie accountant = loginAs("ACCOUNTANT");
        Cookie keeper = loginAs("WAREHOUSE_MANAGER");
        byte[] cards = cards("R" + ThreadLocalRandom.current().nextInt(100_000));
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            start(accountant, file("a.xlsx", cards)).andExpect(status().isForbidden());
            start(keeper, file("a.xlsx", cards)).andExpect(status().isForbidden());
            mvc.perform(get("/api/migration/runs").cookie(accountant)).andExpect(status().isForbidden());
            start(admin, file("a.xlsx", cards)).andExpect(status().isCreated());
            mvc.perform(get("/api/migration/runs").cookie(admin)).andExpect(status().isOk());
            // Fayl yoʻq yoki juda koʻp fayl — tushunarli xato
            mvc.perform(multipart("/api/migration/runs").param("source", "SMARTUP").param("date", "2026-12-19").with(csrf()).cookie(admin))
                    .andExpect(status().isBadRequest());
            MockMultipartFile[] many = new MockMultipartFile[MigrationModels.MAX_FILES + 1];
            for (int i = 0; i < many.length; i++) {
                many[i] = file(i + ".xlsx", cards);
            }
            start(admin, many).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("migration.tooManyFiles"));
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }
}
