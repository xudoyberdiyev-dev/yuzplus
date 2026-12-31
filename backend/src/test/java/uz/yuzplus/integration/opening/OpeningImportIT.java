package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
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
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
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
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;

/** BQ1: bitta fayl → tekshirish → qoralamalar → (qayta yuklash — almashtiriladi) → o'tkazish → takror — xato; ruxsatlar. */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class OpeningImportIT {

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
    TransactionTemplate tx;

    private record Place(long branchId, String code, long warehouseId, String warehouse, long main) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'BQ1 sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code)
                .param("t", String.valueOf(600_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class)
                .optional()
                .orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        String name = "BQ1 ombor " + code;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, name, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        return new Place(b, code, w.id(), name, main);
    }

    private record Product(long id, String code, String name) {}

    private Product product() {
        String code = String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999));
        String name = "BQ1 dori " + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text)
                SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", code)
                .param("n", name)
                .query(Long.class)
                .single();
        return new Product(id, code, name);
    }

    private record Party(long id, String tin) {}

    private Party party(boolean supplier) {
        String tin = String.valueOf(700_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L));
        long id = jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, :c, :s) RETURNING id")
                .param("t", tin)
                .param("n", "BQ1 kontragent " + UUID.randomUUID().toString().substring(0, 6))
                .param("c", !supplier)
                .param("s", supplier)
                .query(Long.class)
                .single();
        return new Party(id, tin);
    }

    private record Account(long id, String name) {}

    private Account cash(long branch) {
        String code = "Q1" + UUID.randomUUID().toString().substring(0, 8);
        String name = "Kassa " + code;
        long id = jdbc.sql("INSERT INTO money_account (branch_id, kind, code, name) VALUES (:b, 'CASH', :c, :n) RETURNING id")
                .param("b", branch)
                .param("c", code)
                .param("n", name)
                .query(Long.class)
                .single();
        return new Account(id, name);
    }

    private Cookie loginAs(String role, Long branchId) throws Exception {
        String login = "bqi" + UUID.randomUUID().toString().substring(0, 8);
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

    private static String today() {
        return LocalDate.now(ZoneId.of("Asia/Tashkent")).toString();
    }

    private static byte[] workbook(List<List<String>> goods, List<List<String>> customers, List<List<String>> suppliers, List<List<String>> money)
            throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Tovar", List.of("Филиал", "Склад", "Код", "Наименование", "Серия", "Срок годности", "Себестоимость", "Количество"), goods);
            sheet(wb, "Mijozlar qarzi", List.of("Filial", "STIR", "Mijoz", "Summa", "Toʻlov muddati", "Asos №"), customers);
            sheet(wb, "YB qarzi", List.of("Filial", "STIR", "Yetkazib beruvchi", "Summa"), suppliers);
            sheet(wb, "Kassa va bank", List.of("Filial", "Hisob", "Summa"), money);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static void sheet(XSSFWorkbook wb, String name, List<String> header, List<List<String>> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Sheet s = wb.createSheet(name);
        List<List<String>> all = new java.util.ArrayList<>();
        all.add(header);
        all.addAll(rows);
        for (int i = 0; i < all.size(); i++) {
            Row r = s.createRow(i);
            for (int c = 0; c < all.get(i).size(); c++) {
                r.createCell(c).setCellValue(all.get(i).get(c));
            }
        }
    }

    private ResultActions upload(String path, Cookie session, byte[] file, boolean post) throws Exception {
        MockMultipartFile f = new MockMultipartFile("file", "smartup.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file);
        return mvc.perform(multipart("/api/opening-import/" + path).file(f).param("cutoffDate", today()).param("post", String.valueOf(post))
                        .with(csrf()).cookie(session))
                .andDo(r -> {
                    if (r.getResponse().getStatus() >= 500) {
                        throw new AssertionError("500: " + r.getResolvedException(), r.getResolvedException());
                    }
                });
    }

    private long stock(long zone, long product) {
        return jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE zone_id = :z AND product_id = :p")
                .param("z", zone)
                .param("p", product)
                .query(Long.class)
                .single();
    }

    @Test
    void oneFileCreatesDraftsReplacesThemAndPostsEverything() throws Exception {
        Place p = place();
        Product a = product();
        Product b = product();
        Party customer = party(false);
        Party supplier = party(true);
        Account cash = cash(p.branchId());
        Cookie admin = loginAs("ADMIN", null);

        byte[] first = workbook(
                List.of(List.of(p.code(), p.warehouse(), a.code(), "", "PR-1", "30.09.2028", "12 500,00", "100"),
                        List.of(p.code(), p.warehouse(), "", b.name(), "IB-7", "09.2020", "8000", "5")),
                List.of(List.of(p.code(), customer.tin(), "", "15 000 000,00", "15.12.2026", "SU-1")),
                List.of(List.of(p.code(), supplier.tin(), "", "-500000")),
                List.of(List.of(p.code(), cash.name(), "3500000")));

        upload("preview", admin, first, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canApply").value(true))
                .andExpect(jsonPath("$.errors", hasSize(0)))
                .andExpect(jsonPath("$.warnings[0].sheet").value("Tovar"))
                .andExpect(jsonPath("$.warnings[0].row").value(3))
                .andExpect(jsonPath("$.groups", hasSize(4)))
                .andExpect(jsonPath("$.sections[0].section").value("GOODS"))
                .andExpect(jsonPath("$.sections[0].rows").value(2))
                .andExpect(jsonPath("$.sections[0].qty").value(105))
                .andExpect(jsonPath("$.sections[0].amount").value("1290000.00"))
                .andExpect(jsonPath("$.sections[1].amount").value("15000000.00"))
                .andExpect(jsonPath("$.groups[0].existing").value("NONE"));
        // Ko'rib chiqish hech narsa yozmaydi
        assertThat(jdbc.sql("SELECT count(*) FROM opening_balance WHERE warehouse_id = :w").param("w", p.warehouseId()).query(Long.class).single())
                .isZero();

        MvcResult drafts = upload("apply", admin, first, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.posted").value(false))
                .andExpect(jsonPath("$.documents", hasSize(4)))
                .andReturn();
        int goodsDoc = JsonPath.read(drafts.getResponse().getContentAsString(), "$.documents[0].id");
        assertThat(stock(p.main(), a.id())).isZero();
        assertThat(jdbc.sql("SELECT source FROM opening_balance WHERE id = :id").param("id", goodsDoc).query(String.class).single()).isEqualTo("IMPORT");

        // Qayta yuklash: qoralamalar almashtiriladi (yangi hujjat yaratilmaydi) va hammasi o'tkaziladi
        byte[] second = workbook(
                List.of(List.of(p.code(), p.warehouse(), a.code(), "", "PR-1", "30.09.2028", "12500", "110")),
                List.of(List.of(p.code(), customer.tin(), "", "15000000", "", "")),
                List.of(List.of(p.code(), supplier.tin(), "", "-500000")),
                List.of(List.of(p.code(), cash.name(), "3500000")));
        upload("preview", admin, second, false).andExpect(jsonPath("$.groups[0].existing").value("DRAFT"));
        upload("apply", admin, second, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.posted").value(true))
                .andExpect(jsonPath("$.documents[0].id").value(goodsDoc));
        assertThat(jdbc.sql("SELECT count(*) FROM opening_balance WHERE warehouse_id = :w").param("w", p.warehouseId()).query(Long.class).single())
                .isEqualTo(1);
        assertThat(stock(p.main(), a.id())).isEqualTo(110);
        assertThat(stock(p.main(), b.id())).isZero();
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'")
                .param("c", customer.id()).query(BigDecimal.class).single()).isEqualByComparingTo("15000000");
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'")
                .param("c", supplier.id()).query(BigDecimal.class).single()).isEqualByComparingTo("-500000");
        assertThat(jdbc.sql("SELECT balance FROM money_account WHERE id = :a").param("a", cash.id()).query(BigDecimal.class).single())
                .isEqualByComparingTo("3500000");

        // Takror: o'tkazilgan — xato, hech narsa o'zgarmaydi
        upload("preview", admin, second, false)
                .andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.errors[*].sheet", hasItem("Tovar")))
                .andExpect(jsonPath("$.errors[*].sheet", hasItem("Kassa va bank")));
        upload("apply", admin, second, true).andExpect(status().isBadRequest());
        assertThat(stock(p.main(), a.id())).isEqualTo(110);
    }

    /** SmartUp hisobotlari «qanday bo'lsa shunday»: ikki qatorli sarlavha, «Склад: …» / «Филиал: …» guruhlari, Дебет/Кредит. */
    @Test
    void smartUpReportsAsExportedAreImportedAndPosted() throws Exception {
        Place p = place();
        Product a = product();
        Party customer = party(false);
        Party supplier = party(true);
        Cookie admin = loginAs("ADMIN", null);
        byte[] file;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet g = wb.createSheet("Остатки ТМЦ");
            cells(g, 0, "Остатки ТМЦ на " + today());
            cells(g, 2, "Код", "Наименование ТМЦ", "Серия", "Срок годности", "Остаток на начало", "", "Остаток на конец", "");
            cells(g, 3, "", "", "", "", "Кол-во", "Сумма", "Кол-во", "Сумма");
            for (int col = 0; col < 4; col++) {
                g.addMergedRegion(new CellRangeAddress(2, 3, col, col));
            }
            g.addMergedRegion(new CellRangeAddress(2, 2, 4, 5));
            g.addMergedRegion(new CellRangeAddress(2, 2, 6, 7));
            cells(g, 4, "Склад: " + p.warehouse());
            cells(g, 5, "", "Лекарственные средства");
            nums(cells(g, 6, a.code(), a.name(), "SU-1", "30.09.2028"), 99, 999, 10, 125000);
            cells(g, 7, "Итого", "", "", "", "", "", "10", "125000");
            saldo(wb.createSheet("Дебиторская задолженность"), "Клиент", p.code(), customer.tin(), 300000);
            saldo(wb.createSheet("Кредиторская задолженность"), "Поставщик", p.code(), supplier.tin(), 700000);
            wb.write(out);
            file = out.toByteArray();
        }
        upload("preview", admin, file, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors", hasSize(0)))
                .andExpect(jsonPath("$.warnings", hasSize(0)))
                .andExpect(jsonPath("$.canApply").value(true))
                .andExpect(jsonPath("$.sections[0].section").value("GOODS"))
                .andExpect(jsonPath("$.sections[0].rows").value(1))
                .andExpect(jsonPath("$.sections[0].qty").value(10))
                .andExpect(jsonPath("$.sections[0].amount").value("125000.00"));
        upload("apply", admin, file, true).andExpect(status().isOk()).andExpect(jsonPath("$.posted").value(true));
        assertThat(stock(p.main(), a.id())).isEqualTo(10);
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'")
                .param("c", customer.id()).query(BigDecimal.class).single()).isEqualByComparingTo("300000");
        assertThat(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'")
                .param("c", supplier.id()).query(BigDecimal.class).single()).isEqualByComparingTo("700000");
    }

    /** Oborot-saldo: boshlang'ich saldo va oborotlar (boshqa sonlar) e'tiborga olinmaydi; mijoz — Дт, YB — Кт. */
    private static void saldo(Sheet s, String party, String branch, String tin, double amount) {
        cells(s, 0, party, "ИНН", "Сальдо на начало периода", "", "Обороты за период", "", "Сальдо на конец периода", "");
        cells(s, 1, "", "", "Дебет", "Кредит", "Дебет", "Кредит", "Дебет", "Кредит");
        s.addMergedRegion(new CellRangeAddress(0, 1, 0, 0));
        s.addMergedRegion(new CellRangeAddress(0, 1, 1, 1));
        s.addMergedRegion(new CellRangeAddress(0, 0, 2, 3));
        s.addMergedRegion(new CellRangeAddress(0, 0, 4, 5));
        s.addMergedRegion(new CellRangeAddress(0, 0, 6, 7));
        cells(s, 2, "Филиал: " + branch);
        boolean customer = party.equals("Клиент");
        nums(cells(s, 3, "Smartup nomi", tin), 111, 222, 333, 444, customer ? amount : 0, customer ? 0 : amount);
    }

    private static Row cells(Sheet s, int index, String... values) {
        Row r = s.createRow(index);
        for (int i = 0; i < values.length; i++) {
            r.createCell(i).setCellValue(values[i]);
        }
        return r;
    }

    private static Row nums(Row r, double... values) {
        int start = r.getLastCellNum();
        for (int i = 0; i < values.length; i++) {
            r.createCell(start + i).setCellValue(values[i]);
        }
        return r;
    }

    @Test
    void rowErrorsPointToSheetAndRowAndNothingIsWritten() throws Exception {
        Place p = place();
        Product a = product();
        Party supplier = party(true);
        Cookie admin = loginAs("ADMIN", null);

        byte[] file = workbook(
                List.of(List.of(p.code(), p.warehouse(), "99999999", "", "X-1", "30.09.2028", "100", "1"),
                        List.of(p.code(), p.warehouse(), a.code(), "", "X-2", "ertaga", "100", "1"),
                        List.of(p.code(), "Yoʻq ombor", a.code(), "", "X-3", "30.09.2028", "100", "1"),
                        List.of(p.code(), p.warehouse(), a.code(), "", "X-4", "30.09.2028", "100", "1,5")),
                List.of(List.of(p.code(), supplier.tin(), "", "1000", "", ""), List.of("Yoʻq filial", "", "Nomaʼlum", "1000", "", "")),
                List.of(),
                List.of());
        upload("preview", admin, file, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.errors", hasSize(6)))
                .andExpect(jsonPath("$.errors[0].row").value(2))
                .andExpect(jsonPath("$.errors[0].message", containsString("99999999")))
                .andExpect(jsonPath("$.errors[1].message", containsString("ertaga")))
                .andExpect(jsonPath("$.errors[2].message", containsString("Yoʻq ombor")))
                .andExpect(jsonPath("$.errors[3].row").value(5))
                // YB mijoz varag'ida — tur mos emas
                .andExpect(jsonPath("$.errors[4].sheet").value("Mijozlar qarzi"))
                .andExpect(jsonPath("$.errors[5].message", containsString("Yoʻq filial")));
        upload("apply", admin, file, false).andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT count(*) FROM opening_balance WHERE warehouse_id = :w").param("w", p.warehouseId()).query(Long.class).single())
                .isZero();
    }

    @Test
    void permissionsAndBranchScope() throws Exception {
        Place p = place();
        Place other = place();
        Product a = product();
        byte[] file = workbook(List.of(List.of(p.code(), p.warehouse(), a.code(), "", "P-1", "30.09.2028", "100", "1")), List.of(), List.of(),
                List.of());

        // Buxgalter: BQ yaratadi, lekin tovar qoldig'i (opening.goods) yo'q — tovar varag'i xato
        Cookie accountant = loginAs("ACCOUNTANT", p.branchId());
        upload("preview", accountant, file, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.errors[0].sheet").value("Tovar"));
        // Boshqa filial buxgalteri — filial «topilmadi»; o'z filialida qoralama yaratadi, lekin o'tkaza olmaydi (opening.approve yo'q)
        Party customer = party(false);
        Cookie stranger = loginAs("ACCOUNTANT", other.branchId());
        byte[] debt = workbook(List.of(), List.of(List.of(p.code(), customer.tin(), "", "1000", "", "")), List.of(), List.of());
        upload("preview", stranger, debt, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors[0].message", containsString(p.code())));
        upload("preview", accountant, debt, false).andExpect(jsonPath("$.canApply").value(true));
        upload("apply", accountant, debt, true).andExpect(status().isForbidden());
        upload("apply", accountant, debt, false).andExpect(status().isOk()).andExpect(jsonPath("$.documents[0].section").value("CUSTOMER_DEBT"));
        // Ombor mudiri (egasi 16.12.2026): tovar varag'i — mumkin; qarz/kassa varaqlari — opening.finance yo'q, xato
        Cookie keeper = loginAs("WAREHOUSE_MANAGER", p.branchId());
        upload("preview", keeper, file, false).andExpect(status().isOk()).andExpect(jsonPath("$.errors").isEmpty());
        upload("preview", keeper, debt, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.errors[0].message", containsString("Qarz, kassa va bank")));
        mvc.perform(get("/api/opening-import/template").cookie(keeper)).andExpect(status().isOk());
        // Yig'uvchi — ruxsat yo'q
        Cookie picker = loginAs("PICKER", p.branchId());
        upload("preview", picker, file, false).andExpect(status().isForbidden());
        mvc.perform(get("/api/opening-import/template").cookie(picker)).andExpect(status().isForbidden());
        Cookie admin = loginAs("ADMIN", null);
        mvc.perform(get("/api/opening-import/template").cookie(admin)).andExpect(status().isOk());
    }

    // ===== KOʻCH: maʼlumotnomalar faqat fayldagi qiymatlar boʻyicha — natija butun katalog yuklangandagi bilan bir xil =====

    private long productWith(String code, String name, Long maker, boolean active) {
        return jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text, manufacturer_id, active)
                SELECT :c, :n, id, lower(:n), :m, :a FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", code)
                .param("n", name)
                .param("m", maker)
                .param("a", active)
                .query(Long.class)
                .single();
    }

    private static String code8() {
        return String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999));
    }

    private static byte[] refsBook(List<List<String>> goods, List<List<String>> customers) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            sheet(wb, "Tovar", List.of("Филиал", "Склад", "Код", "Штрихкод", "Наименование", "Серия", "Срок годности", "Себестоимость", "Количество"),
                    goods);
            sheet(wb, "Mijozlar qarzi", List.of("Filial", "STIR", "Mijoz", "Summa", "Toʻlov muddati", "Asos №"), customers);
            wb.write(out);
            return out.toByteArray();
        }
    }

    private long debt(long party) {
        return jdbc.sql("SELECT count(*) FROM party_ledger WHERE counterparty_id = :c AND doc_type = 'BQ'").param("c", party).query(Long.class).single();
    }

    @Test
    void referencesByFileValuesGiveSameResultAsWholeCatalog() throws Exception {
        Place p = place();
        Cookie admin = loginAs("ADMIN", null);
        String tag = UUID.randomUUID().toString().substring(0, 8);
        // Katalogda fayldagidan boshqa mahsulotlar ham bor — natijaga taʼsir qilmaydi
        for (int i = 0; i < 30; i++) {
            product();
        }
        Product byCode = product();
        Product byBarcode = product();
        Product codeIsBarcode = product();
        Product byName = product();
        String barcode = "RB-" + tag;
        String barcode2 = "RC-" + tag;
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", byBarcode.id()).param("b", barcode).update();
        jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)").param("p", codeIsBarcode.id()).param("b", barcode2).update();
        // Bir xil nomli ikki mahsulot (turli ishlab chiqaruvchi) — nom boʻyicha noaniq
        String twin = "BQ1 egizak " + tag;
        for (int i = 0; i < 2; i++) {
            long maker = jdbc.sql("INSERT INTO manufacturer (name) VALUES (:n) RETURNING id").param("n", "BQ1 zavod " + i + " " + tag)
                    .query(Long.class).single();
            productWith(code8(), twin, maker, true);
        }
        // Nofaol mahsulot — kodi boʻyicha topilmaydi
        String inactiveCode = code8();
        productWith(inactiveCode, "BQ1 nofaol " + tag, null, false);
        Party byTin = party(false);
        Party named = party(false);
        String namedName = jdbc.sql("SELECT name FROM counterparty WHERE id = :i").param("i", named.id()).query(String.class).single();
        String twinParty = "BQ1 egizak mijoz " + tag;
        for (int i = 0; i < 2; i++) {
            jdbc.sql("INSERT INTO counterparty (tin, name, is_customer, is_supplier) VALUES (:t, :n, true, false)")
                    .param("t", String.valueOf(710_000_000L + ThreadLocalRandom.current().nextLong(89_999_999L)))
                    .param("n", twinParty)
                    .update();
        }

        List<List<String>> okGoods = List.of(
                List.of(p.code(), p.warehouse(), byCode.code(), "", "", "R-1", "30.09.2028", "100", "1"),
                List.of(p.code(), p.warehouse(), "", barcode, "", "R-2", "30.09.2028", "100", "2"),
                List.of(p.code(), p.warehouse(), barcode2, "", "", "R-3", "30.09.2028", "100", "3"),
                // Nom kaliti: katta-kichik harf va ortiqcha boʻshliqlar
                List.of(p.code(), p.warehouse(), "", "", "  " + byName.name().toUpperCase(java.util.Locale.ROOT).replace(" ", "   ") + " ", "R-4",
                        "30.09.2028", "100", "4"));
        List<List<String>> badGoods = List.of(
                List.of(p.code(), p.warehouse(), "", "", twin, "R-5", "30.09.2028", "100", "5"),
                List.of(p.code(), p.warehouse(), inactiveCode, "", "", "R-6", "30.09.2028", "100", "6"));
        List<List<String>> okDebt = List.of(List.of(p.code(), byTin.tin(), "", "1000", "", ""), List.of(p.code(), "", namedName.toUpperCase(), "2000", "", ""));
        List<List<String>> badDebt = List.of(List.of(p.code(), "", twinParty, "3000", "", ""));

        List<List<String>> goods = new java.util.ArrayList<>(okGoods);
        goods.addAll(badGoods);
        List<List<String>> debt = new java.util.ArrayList<>(okDebt);
        debt.addAll(badDebt);
        byte[] bad = refsBook(goods, debt);
        upload("preview", admin, bad, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canApply").value(false))
                .andExpect(jsonPath("$.errors", hasSize(3)))
                .andExpect(jsonPath("$.errors[0].sheet").value("Tovar"))
                .andExpect(jsonPath("$.errors[0].row").value(6))
                .andExpect(jsonPath("$.errors[0].message", containsString("bir necha mahsulotga")))
                .andExpect(jsonPath("$.errors[1].row").value(7))
                .andExpect(jsonPath("$.errors[1].message", containsString(inactiveCode)))
                .andExpect(jsonPath("$.errors[2].sheet").value("Mijozlar qarzi"))
                .andExpect(jsonPath("$.errors[2].row").value(4))
                .andExpect(jsonPath("$.errors[2].message", containsString(twinParty)));
        // Tekshirish = qoʻllash: oʻsha xatolar, hech narsa yozilmaydi
        upload("apply", admin, bad, false)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.issues", hasSize(3)))
                .andExpect(jsonPath("$.issues[0].row").value(6))
                .andExpect(jsonPath("$.issues[1].row").value(7))
                .andExpect(jsonPath("$.issues[2].row").value(4));
        assertThat(jdbc.sql("SELECT count(*) FROM opening_balance WHERE warehouse_id = :w").param("w", p.warehouseId()).query(Long.class).single())
                .isZero();

        byte[] ok = refsBook(okGoods, okDebt);
        upload("preview", admin, ok, false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors", hasSize(0)))
                .andExpect(jsonPath("$.canApply").value(true))
                .andExpect(jsonPath("$.sections[0].rows").value(4))
                .andExpect(jsonPath("$.sections[0].qty").value(10))
                .andExpect(jsonPath("$.sections[1].rows").value(2));
        upload("apply", admin, ok, true).andExpect(status().isOk()).andExpect(jsonPath("$.posted").value(true));
        assertThat(stock(p.main(), byCode.id())).isEqualTo(1);
        assertThat(stock(p.main(), byBarcode.id())).isEqualTo(2);
        assertThat(stock(p.main(), codeIsBarcode.id())).isEqualTo(3);
        assertThat(stock(p.main(), byName.id())).isEqualTo(4);
        assertThat(debt(byTin.id())).isEqualTo(1);
        assertThat(debt(named.id())).isEqualTo(1);
    }

    /**
     * Hujjatlar yaratish va oʻtkazish tartibi fayldagi qator / varaq tartibiga bogʻliq emas (tovar → pul → qarz, filial id, ombor id):
     * bir xil fayl → har doim bir xil hujjatlar tartibi. Qatorlari teskari tartibdagi ikki fayl bir vaqtda oʻtkaziladi — deadlock / 500 /
     * kutib qolish yoʻq: har biri 200 yoki (ikkinchisi birinchisi commit boʻlgach reja tuzsa) 400 {@code openingImport.goodsPosted},
     * kamida bittasi 200, qoldiq faqat oʻtganlarniki (qulflar — ombor, filial × tur — bir xil tartibda olinadi).
     */
    @Test
    void documentsAreOrderedIndependentOfFileAndParallelImportsDoNotDeadlock() throws Exception {
        Place p1 = place();
        Place p2 = place();
        Place lo = p1.branchId() < p2.branchId() ? p1 : p2;
        Place hi = lo == p1 ? p2 : p1;
        Product a = product();
        Product b = product();
        Product c = product();
        Product d = product();
        Account cash1 = cash(p1.branchId());
        Account cash2 = cash(p2.branchId());
        Cookie admin = loginAs("ADMIN", null);

        // Qarz, pul va tovar aralash; qatorlar «yuqori» filialdan boshlanadi
        Party customer = party(false);
        byte[] mixed = workbook(
                List.of(List.of(hi.code(), hi.warehouse(), a.code(), "", "OR-1", "30.09.2028", "100", "3"),
                        List.of(lo.code(), lo.warehouse(), b.code(), "", "OR-2", "30.09.2028", "100", "4")),
                List.of(List.of(hi.code(), customer.tin(), "", "1000", "", "")),
                List.of(),
                List.of(List.of(hi.code(), (hi == p1 ? cash1 : cash2).name(), "500")));
        String first = upload("apply", admin, mixed, false).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String again = upload("apply", admin, mixed, false).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<String> order = List.of("GOODS:" + lo.branchId(), "GOODS:" + hi.branchId(), "MONEY:" + hi.branchId(), "CUSTOMER_DEBT:" + hi.branchId());
        assertThat(docOrder(first)).isEqualTo(order);
        // Qayta yuklash — oʻsha qoralamalar, oʻsha tartib
        assertThat(docOrder(again)).isEqualTo(order);
        assertThat(JsonPath.<List<Integer>>read(again, "$.documents[*].id")).isEqualTo(JsonPath.<List<Integer>>read(first, "$.documents[*].id"));
        upload("apply", admin, mixed, true).andExpect(status().isOk());
        assertThat(stock(hi.main(), a.id())).isEqualTo(3);
        assertThat(stock(lo.main(), b.id())).isEqualTo(4);

        // Ikki fayl: biri q1 → q2, ikkinchisi q2 → q1 (boshqa mahsulotlar) — bir vaqtda. Yangi omborlar: oʻtkazilgan tovar BQ li omborga
        // fayldan ikkinchi BQ kiritilmaydi (openingImport.goodsPosted).
        Place q1 = place();
        Place q2 = place();
        byte[] forward = workbook(
                List.of(List.of(q1.code(), q1.warehouse(), c.code(), "", "PF-1", "30.09.2028", "100", "5"),
                        List.of(q2.code(), q2.warehouse(), c.code(), "", "PF-1", "30.09.2028", "100", "6")),
                List.of(), List.of(), List.of());
        byte[] backward = workbook(
                List.of(List.of(q2.code(), q2.warehouse(), d.code(), "", "PB-1", "30.09.2028", "100", "7"),
                        List.of(q1.code(), q1.warehouse(), d.code(), "", "PB-1", "30.09.2028", "100", "8")),
                List.of(), List.of(), List.of());
        var pool = uz.yuzplus.TestTenants.pool(2);
        var gate = new java.util.concurrent.CyclicBarrier(2);
        boolean[] ok = new boolean[2];
        try {
            var f1 = pool.submit(() -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return upload("apply", admin, forward, true).andReturn().getResponse();
            });
            var f2 = pool.submit(() -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return upload("apply", admin, backward, true).andReturn().getResponse();
            });
            var r1 = f1.get(60, java.util.concurrent.TimeUnit.SECONDS);
            var r2 = f2.get(60, java.util.concurrent.TimeUnit.SECONDS);
            for (var r : List.of(r1, r2)) {
                if (r.getStatus() != 200) {
                    // Faqat «omborda BQ allaqachon oʻtkazilgan» (openingImport.goodsPosted) — boshqa xato yoʻq
                    String body = r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                    assertThat(r.getStatus()).as(body).isEqualTo(400);
                    assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo("openingImport.hasErrors");
                    assertThat(JsonPath.<List<String>>read(body, "$.issues[*].message")).as(body).isNotEmpty()
                            .allMatch(m -> m.contains("allaqachon oʻtkazilgan") || m.contains("уже проведён") || m.contains("аллақачон ўтказилган"));
                }
            }
            ok[0] = r1.getStatus() == 200;
            ok[1] = r2.getStatus() == 200;
            assertThat(ok[0] || ok[1]).isTrue();
        } finally {
            pool.shutdown();
        }
        assertThat(List.of(stock(q1.main(), c.id()), stock(q2.main(), c.id()))).containsExactly(ok[0] ? 5L : 0L, ok[0] ? 6L : 0L);
        assertThat(List.of(stock(q2.main(), d.id()), stock(q1.main(), d.id()))).containsExactly(ok[1] ? 7L : 0L, ok[1] ? 8L : 0L);
    }

    // ===== Bir omborga parallel import: «omborda BQ allaqachon oʻtkazilgan» tekshiruvi oʻtkazish navbati ichida =====

    /** Ikki soʻrovni bir vaqtda yuboradi (darvoza bilan) — javoblar tartibda. */
    private List<org.springframework.mock.web.MockHttpServletResponse> together(java.util.concurrent.Callable<MvcResult> a,
            java.util.concurrent.Callable<MvcResult> b) throws Exception {
        var pool = uz.yuzplus.TestTenants.pool(2);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try {
            var f1 = pool.submit(() -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return a.call().getResponse();
            });
            var f2 = pool.submit(() -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return b.call().getResponse();
            });
            gate.countDown();
            return List.of(f1.get(60, java.util.concurrent.TimeUnit.SECONDS), f2.get(60, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
        }
    }

    private static String body(org.springframework.mock.web.MockHttpServletResponse r) throws Exception {
        return r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Yutqazgan import: 400 {@code openingImport.hasErrors}, izohi — faqat {@code openingImport.goodsPosted} (shu ombor nomi bilan). */
    private static void assertGoodsPosted(org.springframework.mock.web.MockHttpServletResponse r, String warehouse) throws Exception {
        String body = body(r);
        assertThat(r.getStatus()).as(body).isEqualTo(400);
        assertThat(JsonPath.<String>read(body, "$.code")).as(body).isEqualTo("openingImport.hasErrors");
        assertThat(JsonPath.<List<String>>read(body, "$.issues[*].message")).as(body).hasSize(1)
                .allMatch(m -> m.contains(warehouse) && (m.contains("allaqachon oʻtkazilgan") || m.contains("уже проведён")
                        || m.contains("аллақачон ўтказилган")));
    }

    private long docs(long warehouse, String status) {
        return jdbc.sql("SELECT count(*) FROM opening_balance WHERE warehouse_id = :w AND status = :s")
                .param("w", warehouse)
                .param("s", status)
                .query(Long.class)
                .single();
    }

    /** Qoldiq jadvali = jurnal (ombor boʻyicha, har zona × partiya). */
    private void assertStockMatchesLedger(long warehouse) {
        long diff = jdbc.sql("""
                SELECT count(*) FROM (
                    SELECT zone_id, batch_id, sum(qty) AS q FROM stock_move WHERE warehouse_id = :w GROUP BY zone_id, batch_id
                ) m FULL JOIN (
                    SELECT b.zone_id, b.batch_id, b.qty AS q FROM stock_balance b JOIN zone z ON z.id = b.zone_id WHERE z.warehouse_id = :w
                ) s ON s.zone_id = m.zone_id AND s.batch_id = m.batch_id
                WHERE coalesce(m.q, 0) <> coalesce(s.q, 0)""")
                .param("w", warehouse)
                .query(Long.class)
                .single();
        assertThat(diff).as("qoldiq = jurnal").isZero();
    }

    /**
     * Bir omborga ikki import bir vaqtda (oʻtkazish bilan): faqat bittasi oʻtadi, ikkinchisi — 400 {@code openingImport.goodsPosted}
     * (reja tuzishdagi tekshiruv bilan bir xil). Turli mahsulotli fayllar ham (partiya takrori yoʻq — oʻtkazishdagi partiya tekshiruvi
     * ushlamaydi): omborda bitta oʻtkazilgan BQ, qoldiq = jurnal = faqat oʻtganniki. Bir xil fayl — qoldiq ikki baravar emas.
     */
    @Test
    void parallelImportsIntoOneWarehousePostOnlyOneOpening() throws Exception {
        Cookie admin = loginAs("ADMIN", null);
        for (int round = 0; round < 4; round++) {
            boolean sameFile = round % 2 == 1;
            Place p = place();
            Product a = product();
            Product b = sameFile ? a : product();
            byte[] first = workbook(List.of(List.of(p.code(), p.warehouse(), a.code(), "", "PL-1", "30.09.2028", "100", "5")),
                    List.of(), List.of(), List.of());
            byte[] second = sameFile ? first
                    : workbook(List.of(List.of(p.code(), p.warehouse(), b.code(), "", "PL-2", "30.09.2028", "100", "7")),
                            List.of(), List.of(), List.of());
            var rs = together(() -> upload("apply", admin, first, true).andReturn(), () -> upload("apply", admin, second, true).andReturn());
            boolean firstOk = rs.get(0).getStatus() == 200;
            boolean secondOk = rs.get(1).getStatus() == 200;
            assertThat(firstOk ^ secondOk).as("round " + round + ": " + body(rs.get(0)) + " | " + body(rs.get(1))).isTrue();
            assertGoodsPosted(firstOk ? rs.get(1) : rs.get(0), p.warehouse());
            assertThat(docs(p.warehouseId(), "POSTED")).isEqualTo(1);
            assertThat(docs(p.warehouseId(), "DRAFT")).isZero();
            if (sameFile) {
                assertThat(stock(p.main(), a.id())).isEqualTo(5);
            } else {
                assertThat(List.of(stock(p.main(), a.id()), stock(p.main(), b.id()))).containsExactly(firstOk ? 5L : 0L, firstOk ? 0L : 7L);
            }
            assertStockMatchesLedger(p.warehouseId());
        }
    }

    /** Faqat qoralama (post=false) — ikki parallel import bir omborda bitta qoralama qoldiradi (ikkinchisi birinchisini almashtiradi). */
    @Test
    void parallelDraftImportsKeepOneDraftPerWarehouse() throws Exception {
        Cookie admin = loginAs("ADMIN", null);
        Place p = place();
        Product a = product();
        Product b = product();
        byte[] first = workbook(List.of(List.of(p.code(), p.warehouse(), a.code(), "", "PD-1", "30.09.2028", "100", "5")), List.of(), List.of(), List.of());
        byte[] second = workbook(List.of(List.of(p.code(), p.warehouse(), b.code(), "", "PD-2", "30.09.2028", "100", "7"),
                List.of(p.code(), p.warehouse(), a.code(), "", "PD-3", "30.09.2028", "100", "1")), List.of(), List.of(), List.of());
        var rs = together(() -> upload("apply", admin, first, false).andReturn(), () -> upload("apply", admin, second, false).andReturn());
        assertThat(rs.get(0).getStatus()).as(body(rs.get(0))).isEqualTo(200);
        assertThat(rs.get(1).getStatus()).as(body(rs.get(1))).isEqualTo(200);
        assertThat(docs(p.warehouseId(), "DRAFT")).isEqualTo(1);
        long lines = jdbc.sql("SELECT count(*) FROM opening_balance_line l JOIN opening_balance o ON o.id = l.opening_id WHERE o.warehouse_id = :w")
                .param("w", p.warehouseId())
                .query(Long.class)
                .single();
        assertThat(lines).isIn(1L, 2L);
        assertThat(stock(p.main(), a.id())).isZero();
    }

    /** Bekor qilingan BQ hisobga olinmaydi: bekor qilingach shu fayl qayta import qilinadi — qoldiq bir marta. */
    @Test
    void importPassesAgainAfterCancel() throws Exception {
        Cookie admin = loginAs("ADMIN", null);
        Cookie director = loginAs("DIRECTOR", null);
        Place p = place();
        Product a = product();
        byte[] file = workbook(List.of(List.of(p.code(), p.warehouse(), a.code(), "", "PC-1", "30.09.2028", "100", "6")), List.of(), List.of(), List.of());
        String res = upload("apply", admin, file, true).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long doc = JsonPath.<Number>read(res, "$.documents[0].id").longValue();
        assertGoodsPosted(upload("apply", admin, file, true).andReturn().getResponse(), p.warehouse());
        mvc.perform(post("/api/opening-balances/" + doc + "/cancel").with(csrf()).cookie(director).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Qayta yuklash\"}"))
                .andExpect(status().isOk());
        assertThat(stock(p.main(), a.id())).isZero();
        upload("apply", admin, file, true).andExpect(status().isOk());
        assertThat(stock(p.main(), a.id())).isEqualTo(6);
        assertThat(docs(p.warehouseId(), "POSTED")).isEqualTo(1);
        assertThat(docs(p.warehouseId(), "CANCELLED")).isEqualTo(1);
        assertStockMatchesLedger(p.warehouseId());
    }

    /** Turli omborlarga parallel importlar bir-birini toʻsmaydi: ikkalasi ham oʻtadi. */
    @Test
    void parallelImportsIntoDifferentWarehousesBothPass() throws Exception {
        Cookie admin = loginAs("ADMIN", null);
        Place p1 = place();
        Place p2 = place();
        Product a = product();
        byte[] f1 = workbook(List.of(List.of(p1.code(), p1.warehouse(), a.code(), "", "PW-1", "30.09.2028", "100", "3")), List.of(), List.of(), List.of());
        byte[] f2 = workbook(List.of(List.of(p2.code(), p2.warehouse(), a.code(), "", "PW-1", "30.09.2028", "100", "4")), List.of(), List.of(), List.of());
        var rs = together(() -> upload("apply", admin, f1, true).andReturn(), () -> upload("apply", admin, f2, true).andReturn());
        assertThat(rs.get(0).getStatus()).as(body(rs.get(0))).isEqualTo(200);
        assertThat(rs.get(1).getStatus()).as(body(rs.get(1))).isEqualTo(200);
        assertThat(stock(p1.main(), a.id())).isEqualTo(3);
        assertThat(stock(p2.main(), a.id())).isEqualTo(4);
        assertStockMatchesLedger(p1.warehouseId());
        assertStockMatchesLedger(p2.warehouseId());
    }

    /**
     * Qoʻlda oʻtkazish (BQ sahifasidagi «Oʻtkazish») va shu omborga import bir vaqtda — qulflar bir xil tartibda (ombor navbati → hujjat
     * qatori): deadlock / 500 yoʻq, omborda bitta oʻtkazilgan BQ, qoldiq ikki baravar emas.
     */
    @Test
    void manualPostAndImportIntoOneWarehouseDoNotDeadlock() throws Exception {
        Cookie admin = loginAs("ADMIN", null);
        for (int round = 0; round < 3; round++) {
            Place p = place();
            Product a = product();
            byte[] file = workbook(List.of(List.of(p.code(), p.warehouse(), a.code(), "", "PM-1", "30.09.2028", "100", "9")), List.of(), List.of(), List.of());
            String res = upload("apply", admin, file, false).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            long draft = JsonPath.<Number>read(res, "$.documents[0].id").longValue();
            var rs = together(() -> mvc.perform(post("/api/opening-balances/" + draft + "/post").with(csrf()).cookie(admin)).andReturn(),
                    () -> upload("apply", admin, file, true).andReturn());
            var manual = rs.get(0);
            var imported = rs.get(1);
            assertThat(manual.getStatus()).as(body(manual)).isLessThan(500);
            if (imported.getStatus() == 200) {
                // Import qoralamani oʻzi oʻtkazdi — qoʻlda oʻtkazish «qoralama emas» (409)
                assertThat(manual.getStatus()).as(body(manual)).isEqualTo(409);
            } else {
                assertThat(manual.getStatus()).as(body(manual)).isEqualTo(200);
                assertGoodsPosted(imported, p.warehouse());
            }
            assertThat(docs(p.warehouseId(), "POSTED")).isEqualTo(1);
            assertThat(stock(p.main(), a.id())).isEqualTo(9);
            assertStockMatchesLedger(p.warehouseId());
        }
    }

    /** Natijadagi hujjatlar: «BOʻLIM:filial» tartibda. */
    private static List<String> docOrder(String json) {
        List<String> sections = JsonPath.read(json, "$.documents[*].section");
        List<Number> branches = JsonPath.read(json, "$.documents[*].branchId");
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            out.add(sections.get(i) + ":" + branches.get(i).longValue());
        }
        return out;
    }
}
