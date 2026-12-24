package uz.yuzplus.identity;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.assertj.core.api.Assertions;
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
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;

/**
 * V2-M1 Inventar: qoʻshish (raqam takrorlanmaydi, qiymat BigDecimal), tahrir (version), topshirish/qaytarish (jurnal + joriy
 * masʼul bitta tranzaksiyada, parallel topshirishda faqat bittasi), holat, hisobdan chiqarish (keyin oʻzgarmaydi), jurnal va
 * buyum oʻchirilmaydi (trigger), xodimdagi buyumlar, begona filial (404), ruxsat va «Yangi imkoniyatlar» kaliti (403).
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class AssetsIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final String URL = "/api/assets";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    private record Session(Cookie cookie, long id) {}

    private long branch() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        return jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'Inventar sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElseGet(this::branch);
    }

    private long employee(String role, long branchId) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", "tc" + UUID.randomUUID().toString().substring(0, 8))
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
    }

    private Session loginAs(String role, long branchId) throws Exception {
        String login = "tc" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Sinov ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login)
                .param("b", branchId)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .query(Long.class)
                .single();
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Session(new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))), id);
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private ResultActions send(Session s, String method, String url, String body) throws Exception {
        var req = "PUT".equals(method) ? put(url) : post(url);
        return mvc.perform(req.with(csrf()).cookie(s.cookie()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String asset(String number, long branch, String cost) {
        return "{\"invNumber\":\"" + number + "\",\"name\":\"Noutbuk Lenovo\",\"category\":\"Kompyuter\",\"cost\":\"" + cost
                + "\",\"purchasedOn\":\"2026-03-15\",\"branchId\":" + branch + ",\"room\":\"Buxgalteriya, 2-xona\"}";
    }

    private long version(long id) {
        return jdbc.sql("SELECT version FROM asset WHERE id = :id").param("id", id).query(Long.class).single();
    }

    @Test
    void assets() throws Exception {
        jdbc.sql("UPDATE company_feature SET enabled = true WHERE key = 'new_features'").update();
        try {
            scenario();
        } finally {
            jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        }
    }

    private void scenario() throws Exception {
        long b = branch();
        long other = branch();
        String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        // Filial doirasini sinash uchun — ruxsat berilgan, lekin faqat oʻz filialini koʻradigan rol (Direktor — barcha filiallar)
        String role = "INV_" + tag;
        long roleId = jdbc.sql("INSERT INTO role (code, name, system) VALUES (:c, :c, false) RETURNING id").param("c", role)
                .query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'assets.view'), (:r, 'assets.manage')")
                .param("r", roleId).update();
        Session director = loginAs(role, b);
        Session foreignDirector = loginAs(role, other);
        Session realDirector = loginAs("DIRECTOR", other);
        long worker = employee("OPERATOR", b);
        long worker2 = employee("PICKER", b);
        long foreignWorker = employee("OPERATOR", other);
        String number = "INV-" + tag;

        // Qoʻshish: qiymat vergul bilan → 1250000.50
        String json = send(director, "POST", URL, asset(number, b, "1250000,5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.cost").value("1250000.50"))
                .andExpect(jsonPath("$.asset.status").value("IN_USE"))
                .andExpect(jsonPath("$.history.length()").value(0))
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(json, "$.asset.id")).longValue();
        Assertions.assertThat(jdbc.sql("SELECT cost FROM asset WHERE id = :id").param("id", id).query(java.math.BigDecimal.class).single())
                .isEqualByComparingTo("1250000.50");

        // Inventar raqami takrorlanmaydi (katta-kichik harf farqsiz); manfiy qiymat va kelajak sana — 400
        send(director, "POST", URL, asset(number.toLowerCase(), b, "100")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("assets.numberTaken"));
        send(director, "POST", URL, asset("INV2-" + tag, b, "-5")).andExpect(status().isBadRequest());
        send(director, "POST", URL, asset("INV2-" + tag, b, "100").replace("2026-03-15", "2999-01-01"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("assets.dateFuture"));
        // Qiymat minglar ajratgichi bilan (oddiy boʻsh joy va U+00A0) — qabul qilinadi
        send(director, "POST", URL, asset("INVS-" + tag, b, "1 250 000,50")).andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.cost").value("1250000.50"));
        send(director, "POST", URL, asset("INVN-" + tag, b, "1\u00A0250\u00A0000,50")).andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.cost").value("1250000.50"));
        send(director, "POST", URL, asset("INV5-" + tag, b, "12a")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation.money"));
        // Begona filialga qoʻshib boʻlmaydi
        send(director, "POST", URL, asset("INV3-" + tag, other, "100")).andExpect(status().isNotFound());

        // Tahrir: version majburiy va mos boʻlishi kerak
        long v0 = version(id);
        send(director, "PUT", URL + "/" + id, asset(number, b, "1300000").replace("}", ",\"version\":" + (v0 + 5) + "}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("assets.stale"));
        send(director, "PUT", URL + "/" + id, asset(number, b, "1300000").replace("}", ",\"version\":" + v0 + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.asset.cost").value("1300000.00"));

        // Topshirish: jurnal + joriy masʼul
        send(director, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + worker + ",\"version\":" + version(id) + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.holderId").value(worker))
                .andExpect(jsonPath("$.history[0].kind").value("ISSUE"))
                .andExpect(jsonPath("$.history[0].employeeId").value(worker));
        // Shu xodimga qayta — 409; begona filial xodimiga — 404
        send(director, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + worker + ",\"version\":" + version(id) + "}")
                .andExpect(status().isConflict());
        send(director, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + foreignWorker + ",\"version\":" + version(id) + "}")
                .andExpect(status().isNotFound());

        // Parallel: bir xil version bilan 2 xodimga bir vaqtda topshirish — faqat bittasi oʻtadi
        long v = version(id);
        ExecutorService pool = TestTenants.pool(2);
        try {
            List<Future<Integer>> fs = new ArrayList<>();
            for (long target : new long[] {worker2, director.id()}) {
                fs.add(pool.submit(() -> send(director, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + target + ",\"version\":" + v + "}")
                        .andReturn().getResponse().getStatus()));
            }
            List<Integer> codes = new ArrayList<>();
            for (var f : fs) {
                codes.add(f.get());
            }
            Assertions.assertThat(codes).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdown();
        }
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM asset_movement WHERE asset_id = :id AND kind = 'ISSUE'").param("id", id)
                .query(Long.class).single()).isEqualTo(2);
        long holder = jdbc.sql("SELECT holder_id FROM asset WHERE id = :id").param("id", id).query(Long.class).single();
        Assertions.assertThat(holder).isIn(worker2, director.id());

        // Xodimdagi buyumlar
        mvc.perform(get(URL + "/by-employee/" + holder).cookie(director.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));
        mvc.perform(get(URL + "/by-employee/" + foreignWorker).cookie(director.cookie())).andExpect(status().isNotFound());

        // Qaytarish → masʼul yoʻq; qayta qaytarish — 409
        send(director, "POST", URL + "/" + id + "/return", "{\"note\":\"Taʼtilga chiqdi\",\"version\":" + version(id) + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.holderId").doesNotExist())
                .andExpect(jsonPath("$.history[0].kind").value("RETURN"))
                .andExpect(jsonPath("$.history[0].prevEmployeeId").value(holder));
        send(director, "POST", URL + "/" + id + "/return", "{\"version\":" + version(id) + "}").andExpect(status().isConflict());

        // Holat: taʼmirda; notoʻgʻri holat — 400
        send(director, "POST", URL + "/" + id + "/status", "{\"status\":\"REPAIR\",\"version\":" + version(id) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.asset.status").value("REPAIR"));
        send(director, "POST", URL + "/" + id + "/status", "{\"status\":\"WRITTEN_OFF\",\"version\":" + version(id) + "}")
                .andExpect(status().isBadRequest());

        // Roʻyxat: filtrlar
        mvc.perform(get(URL + "?status=REPAIR&q=" + tag.toLowerCase()).cookie(director.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.categories[0]").value("Kompyuter"));
        mvc.perform(get(URL + "?status=IN_USE&q=" + tag).cookie(director.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2));
        // Jami — butun filtr boʻyicha serverda: 1 300 000,00 + 2 × 1 250 000,50
        mvc.perform(get(URL + "?q=" + tag).cookie(director.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.totalCount").value(3)).andExpect(jsonPath("$.totalCost").value("3800001.00"));
        mvc.perform(get(URL + "?status=REPAIR&q=" + tag).cookie(director.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1)).andExpect(jsonPath("$.totalCost").value("1300000.00"));

        // Excel eksporti: roʻyxat filtrlari bilan, qiymati raqamli katak (#,##0.00), holat va «Masʼuli yoʻq» — foydalanuvchi tilida
        send(director, "POST", URL, asset("=INVX-" + tag, b, "10,5").replace("Noutbuk Lenovo", "=HYPERLINK(\\\"x\\\")"))
                .andExpect(status().isOk());
        try (XSSFWorkbook wb = xlsx(mvc.perform(get(URL + "/export?q=" + tag).cookie(director.cookie())).andExpect(status().isOk())
                .andReturn())) {
            Sheet sh = wb.getSheetAt(0);
            Assertions.assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Nomi");
            Assertions.assertThat(sh.getRow(0).getCell(6).getStringCellValue()).isEqualTo("Masʼul");
            Assertions.assertThat(sh.getLastRowNum()).isEqualTo(5); // sarlavha + 4 buyum + jami
            var repair = byNumber(sh, number);
            Assertions.assertThat(repair.getCell(1).getStringCellValue()).isEqualTo(number);
            Assertions.assertThat(repair.getCell(3).getCellType()).isEqualTo(CellType.NUMERIC);
            Assertions.assertThat(repair.getCell(3).getCellStyle().getDataFormatString()).isEqualTo("#,##0.00");
            Assertions.assertThat(repair.getCell(3).getNumericCellValue()).isEqualTo(1300000.00);
            Assertions.assertThat(repair.getCell(4).getStringCellValue()).isEqualTo("15.03.2026");
            Assertions.assertThat(repair.getCell(5).getStringCellValue()).endsWith(", Buxgalteriya, 2-xona");
            Assertions.assertThat(repair.getCell(6).getStringCellValue()).isEqualTo("Masʼuli yoʻq");
            Assertions.assertThat(repair.getCell(7).getStringCellValue()).isEqualTo("Taʼmirda");
            // Formula injection: «=» bilan boshlangan matn oʻzgarmaydi, katak — matn + «quote prefix» uslubi (formula emas)
            var injected = byNumber(sh, "=INVX-" + tag);
            Assertions.assertThat(injected.getCell(0).getCellType()).isEqualTo(CellType.STRING);
            Assertions.assertThat(injected.getCell(0).getStringCellValue()).isEqualTo("=HYPERLINK(\"x\")");
            Assertions.assertThat(injected.getCell(0).getCellStyle().getQuotePrefixed()).isTrue();
            Assertions.assertThat(injected.getCell(1).getStringCellValue()).isEqualTo("=INVX-" + tag);
            Assertions.assertThat(injected.getCell(1).getCellStyle().getQuotePrefixed()).isTrue();
            Assertions.assertThat(repair.getCell(0).getCellStyle().getQuotePrefixed()).isFalse();
            var total = sh.getRow(5);
            Assertions.assertThat(total.getCell(0).getStringCellValue()).isEqualTo("Jami: 4 ta buyum");
            Assertions.assertThat(total.getCell(3).getNumericCellValue()).isEqualTo(3800011.50);
        }
        // Rus tilida; holat filtri ishlaydi
        try (XSSFWorkbook wb = xlsx(mvc.perform(get(URL + "/export?status=REPAIR&q=" + tag).cookie(director.cookie())
                .cookie(new Cookie("YUZPLUS_LOCALE", "ru"))).andExpect(status().isOk()).andReturn())) {
            Sheet sh = wb.getSheetAt(0);
            Assertions.assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Наименование");
            Assertions.assertThat(sh.getLastRowNum()).isEqualTo(2);
            Assertions.assertThat(sh.getRow(1).getCell(6).getStringCellValue()).isEqualTo("Без ответственного");
            Assertions.assertThat(sh.getRow(1).getCell(7).getStringCellValue()).isEqualTo("В ремонте");
        }
        // Buyum tarixi Excel: yangisi birinchi (holat → qaytarildi → topshirildi …)
        try (XSSFWorkbook wb = xlsx(mvc.perform(get(URL + "/" + id + "/history/export").cookie(director.cookie()))
                .andExpect(status().isOk()).andReturn())) {
            Sheet sh = wb.getSheetAt(0);
            Assertions.assertThat(sh.getRow(0).getCell(0).getStringCellValue()).isEqualTo(number + " — Noutbuk Lenovo");
            Assertions.assertThat(sh.getRow(2).getCell(1).getStringCellValue()).isEqualTo("Amal");
            Assertions.assertThat(sh.getRow(3).getCell(1).getStringCellValue()).isEqualTo("Holat oʻzgardi");
            Assertions.assertThat(sh.getRow(3).getCell(3).getStringCellValue()).isEqualTo("Ishlayapti → Taʼmirda");
            Assertions.assertThat(sh.getRow(4).getCell(1).getStringCellValue()).isEqualTo("Qaytarildi");
            Assertions.assertThat(sh.getRow(4).getCell(4).getStringCellValue()).isEqualTo("Taʼtilga chiqdi");
            Assertions.assertThat(sh.getLastRowNum()).isEqualTo(6);
        }
        // Begona filial: eksportda buyum yoʻq, tarix — 404
        try (XSSFWorkbook wb = xlsx(mvc.perform(get(URL + "/export?q=" + tag).cookie(foreignDirector.cookie())).andExpect(status().isOk())
                .andReturn())) {
            Assertions.assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(1); // sarlavha + jami
        }
        try (XSSFWorkbook wb = xlsx(mvc.perform(get(URL + "/export?branchId=" + b + "&q=" + tag).cookie(foreignDirector.cookie()))
                .andExpect(status().isOk()).andReturn())) {
            Assertions.assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(1);
        }
        mvc.perform(get(URL + "/" + id + "/history/export").cookie(foreignDirector.cookie())).andExpect(status().isNotFound());

        // Direktor (barcha filiallar) — koʻradi
        mvc.perform(get(URL + "/" + id).cookie(realDirector.cookie())).andExpect(status().isOk());

        // Topshirish: boshqa filial xodimiga — 400 (aniq sabab); «Barcha filiallar» xodimiga (Direktor) — mumkin
        send(realDirector, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + foreignWorker + ",\"version\":" + version(id) + "}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("assets.holderBranch"));
        send(realDirector, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + realDirector.id() + ",\"version\":" + version(id) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.asset.holderId").value(realDirector.id()));

        // Begona filial xodimi: roʻyxatda yoʻq, id bilan ochib/oʻzgartirib boʻlmaydi
        mvc.perform(get(URL + "?q=" + tag).cookie(foreignDirector.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(0))
                .andExpect(jsonPath("$.totalCount").value(0)).andExpect(jsonPath("$.totalCost").value("0.00"));
        mvc.perform(get(URL + "/" + id).cookie(foreignDirector.cookie())).andExpect(status().isNotFound());
        send(foreignDirector, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + foreignWorker + ",\"version\":" + version(id) + "}")
                .andExpect(status().isNotFound());
        mvc.perform(get(URL + "?branchId=" + b + "&q=" + tag).cookie(foreignDirector.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(0));

        // Filialni oʻzgartirish: masʼul yangi filialga mos boʻlmasa — 409 (avval qaytarish); qaytarilgach — 200;
        // «Barcha filiallar» xodimidagi buyum filiali oʻzgaraveradi
        String moveNumber = "INVM-" + tag;
        String moved = send(director, "POST", URL, asset(moveNumber, b, "100")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long mid = ((Number) JsonPath.read(moved, "$.asset.id")).longValue();
        send(director, "POST", URL + "/" + mid + "/issue", "{\"employeeId\":" + worker + ",\"version\":" + version(mid) + "}")
                .andExpect(status().isOk());
        send(realDirector, "PUT", URL + "/" + mid, asset(moveNumber, other, "100").replace("}", ",\"version\":" + version(mid) + "}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("assets.returnFirst"));
        Assertions.assertThat(jdbc.sql("SELECT branch_id FROM asset WHERE id = :id").param("id", mid).query(Long.class).single())
                .isEqualTo(b);
        send(director, "POST", URL + "/" + mid + "/return", "{\"version\":" + version(mid) + "}").andExpect(status().isOk());
        send(realDirector, "PUT", URL + "/" + mid, asset(moveNumber, other, "100").replace("}", ",\"version\":" + version(mid) + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.asset.branchId").value(other));
        send(realDirector, "POST", URL + "/" + mid + "/issue", "{\"employeeId\":" + realDirector.id() + ",\"version\":" + version(mid) + "}")
                .andExpect(status().isOk());
        send(realDirector, "PUT", URL + "/" + mid, asset(moveNumber, b, "100").replace("}", ",\"version\":" + version(mid) + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.asset.branchId").value(b))
                .andExpect(jsonPath("$.asset.holderId").value(realDirector.id()));

        // Hisobdan chiqarish: sabab majburiy; keyin oʻzgartirib boʻlmaydi
        send(director, "POST", URL + "/" + id + "/write-off", "{\"reason\":\" \",\"version\":" + version(id) + "}")
                .andExpect(status().isBadRequest());
        send(director, "POST", URL + "/" + id + "/write-off", "{\"reason\":\"Ekrani singan, taʼmirlab boʻlmaydi\",\"version\":" + version(id) + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asset.status").value("WRITTEN_OFF"))
                .andExpect(jsonPath("$.history[0].kind").value("WRITE_OFF"));
        send(director, "POST", URL + "/" + id + "/issue", "{\"employeeId\":" + worker + ",\"version\":" + version(id) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("assets.writtenOff"));

        // Bazada himoya: jurnal faqat qoʻshiladi, buyum oʻchirilmaydi, hisobdan chiqarilgani oʻzgarmaydi
        Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM asset_movement WHERE asset_id = :id").param("id", id).update())
                .isInstanceOf(RuntimeException.class);
        Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE asset_movement SET note = 'x' WHERE asset_id = :id").param("id", id).update())
                .isInstanceOf(RuntimeException.class);
        Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM asset WHERE id = :id").param("id", id).update())
                .isInstanceOf(RuntimeException.class);
        Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE asset SET cost = 1 WHERE id = :id").param("id", id).update())
                .isInstanceOf(RuntimeException.class);
        Assertions.assertThatThrownBy(() -> jdbc.sql("TRUNCATE asset_movement").update()).isInstanceOf(RuntimeException.class)
                .hasMessageContaining("TRUNCATE");
        Assertions.assertThatThrownBy(() -> jdbc.sql("TRUNCATE asset CASCADE").update()).isInstanceOf(RuntimeException.class)
                .hasMessageContaining("TRUNCATE");
        Assertions.assertThat(jdbc.sql("SELECT count(*) FROM asset_movement WHERE asset_id = :id").param("id", id).query(Long.class).single())
                .isPositive();

        // Ruxsat: Operator — 403; kalit oʻchiq — 403
        Session operator = loginAs("OPERATOR", b);
        mvc.perform(get(URL).cookie(operator.cookie())).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/export").cookie(operator.cookie())).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/" + id + "/history/export").cookie(operator.cookie())).andExpect(status().isForbidden());
        send(operator, "POST", URL, asset("INV4-" + tag, b, "100")).andExpect(status().isForbidden());
        jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update();
        mvc.perform(get(URL).cookie(director.cookie())).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/" + id).cookie(director.cookie())).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/export").cookie(director.cookie())).andExpect(status().isForbidden());
        mvc.perform(get(URL + "/" + id + "/history/export").cookie(director.cookie())).andExpect(status().isForbidden());
    }

    /** Eksport qatori inventar raqami boʻyicha (tartib baza collation’iga bogʻliq boʻlmasin). */
    private static org.apache.poi.ss.usermodel.Row byNumber(Sheet sh, String number) {
        for (int i = 1; i < sh.getLastRowNum(); i++) {
            if (number.equals(sh.getRow(i).getCell(1).getStringCellValue())) {
                return sh.getRow(i);
            }
        }
        throw new AssertionError("qator yoʻq: " + number);
    }

    private static XSSFWorkbook xlsx(MvcResult r) throws Exception {
        Assertions.assertThat(r.getResponse().getContentType()).startsWith("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        return new XSSFWorkbook(new ByteArrayInputStream(r.getResponse().getContentAsByteArray()));
    }
}
