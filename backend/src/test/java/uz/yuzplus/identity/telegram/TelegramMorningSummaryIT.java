package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.reporting.moneyalert.MoneyAlerts;
import uz.yuzplus.shared.money.Money;

/**
 * TK-10: ertalabki Telegram xulosa — oʻchiq boʻlsa yubormaydi, kuniga bir marta, filial doirasi (filial xodimi faqat oʻz filialini
 * koʻradi), sozlama va holat — faqat ruxsat bilan. Telegram — soxta ({@link TelegramBot} mock).
 *
 * <p>Rejali {@code tick()} test vaqtida ishlab ketmasligi uchun xulosa vaqti 23:59 qilib qoʻyiladi va {@code sendIfDue} ga vaqt
 * qoʻlda beriladi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class TelegramMorningSummaryIT {

    private static final String PASSWORD = "Sinov-parol-2026";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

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

    @Autowired
    TelegramMorningSummary morning;

    @Autowired
    TelegramDailyReport evening;

    @MockitoBean
    TelegramBot bot;

    @MockitoSpyBean
    MoneyAlerts moneyAlerts;

    @MockitoSpyBean
    TelegramApprovals approvals;

    private final Map<Long, Long> chats = new HashMap<>();

    @BeforeEach
    void fakeBot() {
        when(bot.enabled()).thenReturn(true);
        when(bot.send(anyLong(), anyString(), any())).thenReturn(Optional.of(1L));
        jdbc.sql("DELETE FROM telegram_report_recipient").update();
        setting("telegramMorningTime", 1439);
    }

    @AfterEach
    void restore() {
        jdbc.sql("DELETE FROM telegram_report_recipient").update();
        setting("telegramMorningOn", 0);
        setting("telegramMorningTime", 480);
    }

    private void setting(String key, int value) {
        jdbc.sql("UPDATE app_setting SET value = :v WHERE key = :k").param("v", value).param("k", key).update();
    }

    private record Place(long branchId, String name, long main, long warehouseId, long shipping) {}

    private Place place() {
        jdbc.sql("INSERT INTO company (name) SELECT 'Shifo Dori' WHERE NOT EXISTS (SELECT 1 FROM company)").update();
        var rnd = ThreadLocalRandom.current();
        String code = "" + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26)) + (char) ('A' + rnd.nextInt(26));
        Long branch = jdbc.sql("""
                INSERT INTO branch (company_id, code, name, legal_name, tin)
                SELECT id, :c, 'TX sinov ' || :c, 'MChJ', :t FROM company ON CONFLICT DO NOTHING RETURNING id""")
                .param("c", code).param("t", String.valueOf(300_000_000L + rnd.nextLong(99_999_999L)))
                .query(Long.class).optional().orElse(null);
        if (branch == null) {
            return place();
        }
        long b = branch;
        Warehouses.Warehouse w = tx.execute(s -> warehouses.create(b, "TX ombor " + code, null, Set.of()));
        long main = w.zones().stream().filter(z -> z.type() == ZoneType.MAIN).findFirst().orElseThrow().id();
        long shipping = w.zones().stream().filter(z -> z.type() == ZoneType.SHIPPING).findFirst().orElseThrow().id();
        return new Place(b, "TX sinov " + code, main, w.id(), shipping);
    }

    /** Mahsulot: 10 dona kirim, keyin hammasi chiqim — bugun shu filialda tugagan. */
    private String soldOut(Place p) {
        String name = "TX Sitramon " + UUID.randomUUID().toString().substring(0, 6);
        long id = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name).query(Long.class).single();
        tx.executeWithoutResult(s -> {
            long b = ledger.createBatch(id, "S-" + id, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", id, "BQ-TX-" + id), List.of(Move.in(p.main(), b, 10)));
            ledger.post(new DocRef("SP", id, "SP-TX-" + id), List.of(Move.out(p.main(), b, 10)));
        });
        return name;
    }

    private record Emp(long id, Cookie cookie) {}

    /** Faqat {@code reports.view} li maxsus rol (cdebt.view yoʻq), filial doirasi. */
    private String reportsOnlyRole() {
        String code = "TXR" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        long id = jdbc.sql("INSERT INTO role (code, name, system, scope) VALUES (:c, :c, false, 'own') RETURNING id").param("c", code)
                .query(Long.class).single();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) VALUES (:r, 'reports.view')").param("r", id).update();
        return code;
    }

    private long customer() {
        return jdbc.sql("INSERT INTO counterparty (tin, name, is_customer) VALUES (:t, :n, true) RETURNING id")
                .param("t", String.valueOf(500_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L)))
                .param("n", "TX Dorixona " + UUID.randomUUID().toString().substring(0, 6)).query(Long.class).single();
    }

    /** Sotuv sarlavhasi (qatorlarsiz — xulosa faqat jamiga qaraydi); {id, buyurtma id}. */
    private long[] sale(Place p, long customer, long by, LocalDate day, String total, String status) {
        String n = UUID.randomUUID().toString().substring(0, 8);
        long o = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, payment_type, status, total, created_by)
                VALUES (:n, :b, :w, :c, :d, 'DELIVERY', 'CASH', 'DELIVERED', CAST(:a AS NUMERIC), :e) RETURNING id""")
                .param("n", "BY-TX-" + n).param("b", p.branchId()).param("w", p.warehouseId()).param("c", customer)
                .param("d", java.sql.Date.valueOf(day)).param("a", total).param("e", by).query(Long.class).single();
        long s = jdbc.sql("""
                INSERT INTO sale (number, invoice_number, order_id, branch_id, warehouse_id, customer_id, sale_date, total, vat_total, cost_total,
                                  status, created_by, cancelled_by, cancelled_at, cancel_reason)
                VALUES (:n, :i, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), 0, 0, :st, :e, CASE WHEN :st = 'CANCELLED' THEN :e END,
                        CASE WHEN :st = 'CANCELLED' THEN now() END, CASE WHEN :st = 'CANCELLED' THEN 'Yetkazilmadi' END) RETURNING id""")
                .param("n", "SV-TX-" + n).param("i", "HF-TX-" + n).param("o", o).param("b", p.branchId()).param("w", p.warehouseId())
                .param("c", customer).param("d", java.sql.Date.valueOf(day)).param("a", total).param("st", status).param("e", by)
                .query(Long.class).single();
        return new long[] {s, o};
    }

    private void returned(long[] sale, Place p, long customer, long by, LocalDate day, String total) {
        jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, return_date, total, vat_total, cost_total,
                                          reason, created_by)
                VALUES (:n, :s, :o, :b, :w, :c, :d, CAST(:a AS NUMERIC), 0, 0, 'Qisman', :e)""")
                .param("n", "QM-TX-" + UUID.randomUUID().toString().substring(0, 8)).param("s", sale[0]).param("o", sale[1])
                .param("b", p.branchId()).param("w", p.warehouseId()).param("c", customer).param("d", java.sql.Date.valueOf(day))
                .param("a", total).param("e", by).update();
    }

    private void ledgerRow(Place p, long customer, String amount, LocalDate due, String docType) {
        long id = 900_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L);
        jdbc.sql("""
                INSERT INTO party_ledger (branch_id, counterparty_id, side, amount, due_date, doc_type, doc_id, doc_number)
                VALUES (:b, :c, 'CUSTOMER', CAST(:a AS NUMERIC), :d, :t, :i, :n)""")
                .param("b", p.branchId()).param("c", customer).param("a", amount).param("d", due == null ? null : java.sql.Date.valueOf(due))
                .param("t", docType).param("i", id).param("n", docType + "-TX-" + id).update();
    }

    private Emp employee(String role, Long branchId, boolean linked) throws Exception {
        String login = "tx" + UUID.randomUUID().toString().substring(0, 8);
        long id = jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, branch_id, password_hash, must_change_password)
                SELECT :login, 'Ertalab ' || :role, id, :b, :hash, false FROM role WHERE code = :role RETURNING id""")
                .param("login", login).param("b", branchId).param("hash", encoder.encode(PASSWORD)).param("role", role)
                .query(Long.class).single();
        if (linked) {
            long chat = 8_000_000_000L + ThreadLocalRandom.current().nextLong(999_999_999L);
            jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id) VALUES (:e, :c)").param("e", id).param("c", chat).update();
            chats.put(id, chat);
        }
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Emp(id, new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';'))));
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private void recipient(long employeeId) {
        jdbc.sql("INSERT INTO telegram_report_recipient (employee_id) VALUES (:e)").param("e", employeeId).update();
    }

    /** Shu chat’ga yuborilgan ertalabki xulosalar (kechki hisobot va boshqa xabarlar hisobga olinmaydi). */
    private List<String> morningTexts(long employeeId) {
        ArgumentCaptor<Long> chat = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(bot, atLeast(0)).send(chat.capture(), text.capture(), any());
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < chat.getAllValues().size(); i++) {
            if (chat.getAllValues().get(i).equals(chats.get(employeeId)) && text.getAllValues().get(i).contains("ertalabki xulosa")) {
                out.add(text.getAllValues().get(i));
            }
        }
        return out;
    }

    @Test
    void offNotDueAndOncePerDayWithBranchScope() throws Exception {
        Place a = place();
        Place b = place();
        String inA = soldOut(a);
        String inB = soldOut(b);
        Emp director = employee("DIRECTOR", null, true);
        Emp manager = employee("BRANCH_MANAGER", a.branchId(), true);
        recipient(director.id());
        recipient(manager.id());

        LocalDate today = LocalDate.now(TASHKENT);
        jdbc.sql("DELETE FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(today)).update();
        LocalDateTime due = today.plusDays(1).atTime(23, 59);

        // oʻchiq (standart) — hech narsa yuborilmaydi va kun band qilinmaydi
        setting("telegramMorningOn", 0);
        assertThat(morning.sendIfDue(due)).isZero();
        assertThat(sentRows(today)).isZero();

        // yoqilgan, lekin vaqti kelmagan
        setting("telegramMorningOn", 1);
        assertThat(morning.sendIfDue(today.plusDays(1).atTime(23, 58))).isZero();
        assertThat(sentRows(today)).isZero();

        // vaqti keldi — ikkalasiga; qayta chaqirilsa (server qayta ishga tushdi) — yana yuborilmaydi
        assertThat(morning.sendIfDue(due)).isEqualTo(2);
        assertThat(morning.sendIfDue(due.plusMinutes(1).minusSeconds(1))).isZero();
        assertThat(sentRows(today)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT recipients FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(today))
                .query(Integer.class).single()).isEqualTo(2);

        List<String> dir = morningTexts(director.id());
        assertThat(dir).hasSize(1);
        assertThat(dir.getFirst()).contains("kecha, " + today.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")))
                .contains("Barcha filiallar")
                .contains("Kecha tugagan tovar: ")
                .contains("Tasdiq");
        // kompaniya doirasi — ikkala filial (matnda faqat 5 ta nom chiqadi, shuning uchun roʻyxatning oʻzi tekshiriladi)
        Map<Long, String> branches = morning.activeBranches();
        assertThat(morning.digest(today, null, branches, null).outOfStock())
                .contains(inA + " (" + a.name() + ")", inB + " (" + b.name() + ")");
        assertThat(morning.digest(today, a.branchId(), branches, null).outOfStock()).containsExactly(inA);
        assertThat(morning.digest(today, b.branchId(), branches, null).outOfStock()).containsExactly(inB);

        List<String> mgr = morningTexts(manager.id());
        assertThat(mgr).hasSize(1);
        assertThat(mgr.getFirst()).contains("Filial: " + a.name()).contains(inA).doesNotContain(inB).doesNotContain(b.name());

        // holat sahifada: oxirgi yuborilgan kun
        mvc.perform(get("/api/settings/telegram-report").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.morningEnabled").value(true))
                .andExpect(jsonPath("$.morningTime").value("23:59"))
                .andExpect(jsonPath("$.morningLastSent").isNotEmpty());
    }

    @Test
    void botOffOrNoRecipientsNothingClaimed() throws Exception {
        LocalDate day = LocalDate.of(2041, 3, 1 + ThreadLocalRandom.current().nextInt(27));
        jdbc.sql("DELETE FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day)).update();
        LocalDateTime due = day.plusDays(1).atTime(23, 59);
        setting("telegramMorningOn", 1);

        // qabul qiluvchi yoʻq
        assertThat(morning.sendIfDue(due)).isZero();
        assertThat(sentRows(day)).isZero();

        // filialga biriktirilmagan filial xodimi — doirasi yoʻq, yuborilmaydi
        Emp loose = employee("BRANCH_MANAGER", null, true);
        recipient(loose.id());
        assertThat(morning.sendIfDue(due)).isZero();
        assertThat(sentRows(day)).isZero();

        // bot yoʻq
        Emp director = employee("DIRECTOR", null, true);
        recipient(director.id());
        when(bot.enabled()).thenReturn(false);
        assertThat(morning.sendIfDue(due)).isZero();
        assertThat(sentRows(day)).isZero();
    }

    @Test
    void settingsOnlyWithPermission() throws Exception {
        Emp director = employee("DIRECTOR", null, false);
        Emp picker = employee("PICKER", null, false);
        mvc.perform(get("/api/settings/telegram-report").cookie(picker.cookie())).andExpect(status().isForbidden());
        mvc.perform(get("/api/settings/telegram-report").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.morningEnabled").value(false))
                .andExpect(jsonPath("$.morningTime").value("23:59"));
        mvc.perform(put("/api/settings").with(csrf()).cookie(picker.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"values\":{\"telegramMorningOn\":\"1\"}}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/settings").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"values\":{\"telegramMorningOn\":\"2\"}}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/settings").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"values\":{\"telegramMorningTime\":\"1440\"}}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/settings").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"values\":{\"telegramMorningOn\":\"1\",\"telegramMorningTime\":\"1439\"}}")).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT value FROM app_setting WHERE key = 'telegramMorningOn'").query(Integer.class).single()).isEqualTo(1);
    }

    private long sentRows(LocalDate day) {
        return jdbc.sql("SELECT count(*) FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day))
                .query(Long.class).single();
    }

    @Test
    void recipientsNeedReportPermissionAndDebtLineNeedsCdebtView() throws Exception {
        Place a = place();
        Emp director = employee("DIRECTOR", null, true);
        Emp cashier = employee("CASHIER", a.branchId(), true); // cdebt.view bor, hisobot ruxsati yoʻq
        Emp reportsOnly = employee(reportsOnlyRole(), a.branchId(), true); // reports.view bor, cdebt.view yoʻq
        Emp manager = employee("BRANCH_MANAGER", a.branchId(), true);

        // nomzodlar roʻyxatida ruxsatsiz rol yoʻq; uni tanlab boʻlmaydi
        mvc.perform(get("/api/settings/telegram-report").cookie(director.cookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates[?(@.employeeId == " + cashier.id() + ")]").isEmpty())
                .andExpect(jsonPath("$.candidates[?(@.employeeId == " + reportsOnly.id() + ")]").isNotEmpty());
        mvc.perform(put("/api/settings/telegram-report").with(csrf()).cookie(director.cookie()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"employeeIds\":[" + cashier.id() + "]}")).andExpect(status().isBadRequest());

        // avval saqlangan boʻlsa ham (rol keyin oʻzgargan) — yuborilmaydi
        recipient(cashier.id());
        recipient(reportsOnly.id());
        recipient(manager.id());
        LocalDate day = LocalDate.of(2043, 1 + ThreadLocalRandom.current().nextInt(12), 1 + ThreadLocalRandom.current().nextInt(27));
        jdbc.sql("DELETE FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day)).update();
        setting("telegramMorningOn", 1);
        assertThat(morning.sendIfDue(day.plusDays(1).atTime(23, 59))).isEqualTo(2);
        assertThat(morningTexts(cashier.id())).isEmpty();
        List<String> ro = morningTexts(reportsOnly.id());
        assertThat(ro).hasSize(1);
        assertThat(ro.getFirst()).contains("Filial: " + a.name()).doesNotContain("qarz");
        List<String> mgr = morningTexts(manager.id());
        assertThat(mgr).hasSize(1);
        assertThat(mgr.getFirst()).contains("Muddati oʻtgan qarz");
    }

    @Test
    void inactiveBranchEmployeeSkipped() throws Exception {
        Place a = place();
        Emp manager = employee("BRANCH_MANAGER", a.branchId(), true);
        recipient(manager.id());
        jdbc.sql("UPDATE branch SET active = false WHERE id = :b").param("b", a.branchId()).update();
        try {
            LocalDate day = LocalDate.of(2044, 1 + ThreadLocalRandom.current().nextInt(12), 1 + ThreadLocalRandom.current().nextInt(27));
            jdbc.sql("DELETE FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day)).update();
            setting("telegramMorningOn", 1);
            assertThat(morning.sendIfDue(day.plusDays(1).atTime(23, 59))).isZero();
            assertThat(sentRows(day)).isZero();
        } finally {
            jdbc.sql("UPDATE branch SET active = true WHERE id = :b").param("b", a.branchId()).update();
        }
    }

    /** TK-10 (egasi 27.12.2026, 5-band): kechki hisobotda filial xodimi faqat oʻz filiali raqamlarini, Direktor — kompaniya jamini oladi. */
    @Test
    void eveningReportBranchScope() throws Exception {
        // rejali tick() test paytida kechki hisobotni yubormasin — vaqt avval 23:59
        int before = jdbc.sql("SELECT value FROM app_setting WHERE key = 'telegramReportTime'").query(Integer.class).single();
        setting("telegramReportTime", 1439);
        Place a = place();
        Place b = place();
        long c = customer();
        Emp director = employee("DIRECTOR", null, true);
        Emp manager = employee("BRANCH_MANAGER", a.branchId(), true);
        recipient(director.id());
        recipient(manager.id());
        LocalDate day = LocalDate.of(2047, 1 + ThreadLocalRandom.current().nextInt(12), 1 + ThreadLocalRandom.current().nextInt(27));
        sale(a, c, director.id(), day, "111000.00", "POSTED");
        sale(b, c, director.id(), day, "222000.00", "POSTED");
        try {
            jdbc.sql("DELETE FROM telegram_report_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day)).update();
            assertThat(evening.sendIfDue(day.atTime(23, 58))).isZero();
            assertThat(evening.sendIfDue(day.atTime(23, 59))).isEqualTo(2);
            assertThat(evening.sendIfDue(day.atTime(23, 59))).isZero();

            List<String> mgr = eveningTexts(manager.id());
            assertThat(mgr).hasSize(1);
            assertThat(mgr.getFirst()).contains("Filial: " + a.name()).contains("Sotuv: 1 ta · " + money("111000.00") + " soʻm")
                    .doesNotContain(b.name()).doesNotContain(money("222000.00")).doesNotContain(money("333000.00"));
            List<String> dir = eveningTexts(director.id());
            assertThat(dir).hasSize(1);
            assertThat(dir.getFirst()).contains("Barcha filiallar").contains("Sotuv: 2 ta · " + money("333000.00") + " soʻm")
                    .doesNotContain("Filial: ");
        } finally {
            setting("telegramReportTime", before);
            jdbc.sql("DELETE FROM telegram_report_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day)).update();
        }
    }

    private static String money(String v) {
        return uz.yuzplus.shared.money.MoneyFormat.format(new Money(new java.math.BigDecimal(v)));
    }

    /** Shu chat’ga yuborilgan kechki (kunlik) hisobotlar. */
    private List<String> eveningTexts(long employeeId) {
        ArgumentCaptor<Long> chat = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(bot, atLeast(0)).send(chat.capture(), text.capture(), any());
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < chat.getAllValues().size(); i++) {
            if (chat.getAllValues().get(i).equals(chats.get(employeeId)) && text.getAllValues().get(i).contains("kunlik hisobot")) {
                out.add(text.getAllValues().get(i));
            }
        }
        return out;
    }

    @Test
    void netSalesSubtractReturnsOfThatDay() throws Exception {
        Place a = place();
        long c = customer();
        Emp by = employee("DIRECTOR", null, false);
        LocalDate day = LocalDate.of(2045, 1 + ThreadLocalRandom.current().nextInt(12), 1 + ThreadLocalRandom.current().nextInt(27));
        long[] s1 = sale(a, c, by.id(), day, "1000000.00", "POSTED");
        sale(a, c, by.id(), day, "500000.50", "POSTED");
        sale(a, c, by.id(), day, "777777.00", "CANCELLED"); // yetkazilmagan — kirmaydi
        returned(s1, a, c, by.id(), day, "200000.00");
        returned(s1, a, c, by.id(), day.plusDays(1), "50000.00"); // ertasi kungi qaytarish — bu kunga kirmaydi
        Map<Long, String> branches = morning.activeBranches();
        MorningSummaryText.Digest d = morning.digest(day, a.branchId(), branches, null);
        assertThat(d.salesCount()).isEqualTo(2);
        assertThat(d.salesTotal()).isEqualByComparingTo("1300000.50");
        assertThat(d.overdue()).isNull();
        // faqat qaytarish boʻlgan kun — sof savdo manfiy
        MorningSummaryText.Digest next = morning.digest(day.plusDays(1), a.branchId(), branches, null);
        assertThat(next.salesCount()).isZero();
        assertThat(next.salesTotal()).isEqualByComparingTo("-50000.00");
    }

    @Test
    void overdueDebtTakesAdvancesIntoAccount() throws Exception {
        Place a = place();
        Emp manager = employee("BRANCH_MANAGER", a.branchId(), false);
        LocalDate today = LocalDate.now(TASHKENT);
        long withAdvance = customer();
        ledgerRow(a, withAdvance, "1000000.00", today.minusDays(10), "SV"); // muddati oʻtgan
        ledgerRow(a, withAdvance, "-400000.00", null, "MT"); // avans (hujjatga bogʻlanmagan toʻlov)
        long covered = customer();
        ledgerRow(a, covered, "300000.00", today.minusDays(5), "SV");
        ledgerRow(a, covered, "-300000.00", null, "MT"); // avans qarzni toʻliq yopadi — muddati oʻtgan yoʻq
        long notYet = customer();
        ledgerRow(a, notYet, "250000.00", today.plusDays(5), "SV"); // muddati kelmagan

        Map<Long, String> branches = morning.activeBranches();
        MorningSummaryText.Digest d = morning.digest(today.minusDays(1), a.branchId(), branches,
                new uz.yuzplus.shared.security.Actor(manager.id(), a.branchId(), false));
        assertThat(d.overdue()).isEqualByComparingTo("600000.00");
        assertThat(d.overdueCustomers()).isEqualTo(1);
    }

    @Test
    void tashkentMidnightBoundaryAndSellableZones() throws Exception {
        Place a = place();
        LocalDate day = LocalDate.of(2046, 1 + ThreadLocalRandom.current().nextInt(12), 1 + ThreadLocalRandom.current().nextInt(27));
        long late = rawOut(a, day.atTime(23, 59, 59)); // Toshkent 23:59:59 — shu kun
        long early = rawOut(a, day.plusDays(1).atTime(0, 0)); // Toshkent 00:00 — ertasi kun
        Map<Long, String> branches = morning.activeBranches();
        assertThat(morning.digest(day, a.branchId(), branches, null).outOfStock()).containsExactly(name(late));
        assertThat(morning.digest(day.plusDays(1), a.branchId(), branches, null).outOfStock()).containsExactly(name(early));

        // qoldigʻi faqat sotilmaydigan zonada (Joʻnatish) — tugagan hisoblanadi
        String shipped = soldOut(a);
        long id = jdbc.sql("SELECT id FROM product WHERE name = :n").param("n", shipped).query(Long.class).single();
        tx.executeWithoutResult(st -> {
            long b = ledger.createBatch(id, "S2-" + id, null, LocalDate.now().plusYears(2), Money.of("100"), false, "BQ", null);
            ledger.post(new DocRef("BQ", id + 1, "BQ-TX2-" + id), List.of(Move.in(a.shipping(), b, 5)));
        });
        assertThat(morning.digest(LocalDate.now(TASHKENT), a.branchId(), branches, null).outOfStock()).contains(shipped);
    }

    private String name(long product) {
        return jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", product).query(String.class).single();
    }

    /** Toʻgʻridan-toʻgʻri chiqim yozuvi berilgan Toshkent vaqtida (qoldiq jadvaliga tegmaydi — mahsulot qoldigʻi 0). */
    private long rawOut(Place p, LocalDateTime tashkent) {
        String name = "TX Chegara " + UUID.randomUUID().toString().substring(0, 6);
        long product = jdbc.sql("""
                INSERT INTO product (code, name, unit_id, search_text) SELECT :c, :n, id, lower(:n) FROM unit WHERE short_name = 'dona' RETURNING id""")
                .param("c", String.valueOf(10_000_000 + ThreadLocalRandom.current().nextInt(89_999_999)))
                .param("n", name).query(Long.class).single();
        long batch = jdbc.sql("""
                INSERT INTO batch (product_id, number, expiry_date, cost, source_type) VALUES (:p, 'B1', :x, 100, 'TST') RETURNING id""")
                .param("p", product).param("x", java.sql.Date.valueOf(LocalDate.now().plusYears(3))).query(Long.class).single();
        jdbc.sql("""
                INSERT INTO stock_move (branch_id, warehouse_id, zone_id, product_id, batch_id, qty, doc_type, doc_id, doc_number, occurred_at)
                VALUES (:br, :w, :z, :p, :b, -1, 'SP', :p, :n, :at)""")
                .param("br", p.branchId()).param("w", p.warehouseId()).param("z", p.main()).param("p", product).param("b", batch)
                .param("n", "SP-TX-" + product).param("at", java.sql.Timestamp.from(tashkent.atZone(TASHKENT).toInstant())).update();
        return product;
    }

    private void newFeatures(boolean on) {
        jdbc.sql("UPDATE company_feature SET enabled = :on WHERE key = 'new_features'").param("on", on).update();
    }

    private void alert(long branch, String kind, String subjectType, String amount, Integer days, String pct, String doc, Long seenBy) {
        jdbc.sql("""
                INSERT INTO money_alert (branch_id, kind, subject_type, subject_id, ref_key, amount, days, pct, doc_number, seen_at, seen_by)
                VALUES (:b, :k, :st, :s, :r, CAST(:a AS NUMERIC), :d, CAST(:p AS NUMERIC), :doc,
                        CASE WHEN CAST(:by AS BIGINT) IS NULL THEN NULL ELSE now() END, :by)""")
                .param("b", branch).param("k", kind).param("st", subjectType)
                .param("s", 700_000_000L + ThreadLocalRandom.current().nextLong(99_999_999L))
                .param("r", "tx:" + UUID.randomUUID()).param("a", amount).param("d", days).param("p", pct).param("doc", doc)
                .param("by", seenBy).update();
    }

    /** Faqat {@code reports.view} + {@code alerts.money} li filial doirasidagi maxsus rol. */
    private String moneyOwnRole() {
        String code = reportsOnlyRole();
        jdbc.sql("INSERT INTO role_permission (role_id, permission_key) SELECT id, 'alerts.money' FROM role WHERE code = :c").param("c", code)
                .update();
        return code;
    }

    /**
     * AI2-3: ertalabki xulosadagi «Pul nazorati» boʻlimi — faqat {@code alerts.money} bilan, filial doirasida (filial roli faqat oʻz
     * filialini koʻradi), koʻrilganlari kirmaydi, summalar aniq; «Yangi imkoniyatlar» oʻchiq — boʻlim yoʻq.
     */
    @Test
    void moneyAlertsSectionScopePermissionAndFlag() throws Exception {
        Place a = place();
        Place b = place();
        Emp director = employee("DIRECTOR", null, true);
        Emp own = employee(moneyOwnRole(), a.branchId(), true);
        Emp manager = employee("BRANCH_MANAGER", a.branchId(), true);
        recipient(director.id());
        recipient(own.id());
        recipient(manager.id());
        alert(a.branchId(), "DEBT_OVERDUE", "CUSTOMER", "5123456.78", 12, null, "BY-TX-A1", null);
        alert(a.branchId(), "BIG_DISCOUNT", "ORDER", "250000.50", null, "15.5", "BY-TX-A2", null);
        alert(a.branchId(), "PRICE_OFF", "ORDER", "99999999.99", null, "40", "BY-TX-SEEN", director.id());
        alert(b.branchId(), "CASH_UNHANDED", "DRIVER", "7777777.77", 3, null, null, null);
        setting("telegramMorningOn", 1);
        int y = 2042 + ThreadLocalRandom.current().nextInt(50);
        LocalDate dayOn = LocalDate.of(y, 5, 10);
        LocalDate dayOff = LocalDate.of(y, 5, 11);
        jdbc.sql("DELETE FROM telegram_morning_sent WHERE report_date IN (:a, :b)")
                .param("a", java.sql.Date.valueOf(dayOn)).param("b", java.sql.Date.valueOf(dayOff)).update();

        newFeatures(true);
        try {
            // filial doirasi: faqat oʻz filialining koʻrilmagan ogohlantirishlari, summa boʻyicha kamayish tartibida, aniq qiymatlar
            var sa = morning.moneySection(a.branchId());
            assertThat(sa).isNotNull();
            assertThat(sa.total()).isEqualTo(2);
            assertThat(sa.byKind()).containsEntry("DEBT_OVERDUE", 1).containsEntry("BIG_DISCOUNT", 1).containsEntry("PRICE_OFF", 0)
                    .containsEntry("CASH_UNHANDED", 0);
            assertThat(sa.top()).extracting(t -> t.amount().toPlainString()).containsExactly("5123456.78", "250000.50");
            assertThat(sa.top().getFirst().days()).isEqualTo(12);
            assertThat(sa.top().get(1).pct()).isEqualTo("15.5");
            var sb = morning.moneySection(b.branchId());
            assertThat(sb.total()).isEqualTo(1);
            assertThat(sb.top()).extracting(t -> t.amount().toPlainString()).containsExactly("7777777.77");
            // kompaniya doirasi — ikkala filial (boshqa testlarning yozuvlari ham boʻlishi mumkin, shuning uchun kamida)
            var all = morning.moneySection(null);
            assertThat(all.total()).isGreaterThanOrEqualTo(3);
            assertThat(all.byKind().get("CASH_UNHANDED")).isGreaterThanOrEqualTo(1);

            assertThat(morning.sendIfDue(dayOn.plusDays(1).atTime(23, 59))).isEqualTo(3);
            String ownText = onlyOne(morningTexts(own.id()));
            assertThat(ownText).contains("Filial: " + a.name())
                    .contains("⚠️ Pul nazorati: 2 ta yangi ogohlantirish")
                    .contains("Toʻlamaslik xavfi — 1, Katta chegirma — 1")
                    .contains("1. Toʻlamaslik xavfi — 5\u00A0123\u00A0456,78 soʻm · 12 kun · BY-TX-A1")
                    .contains("2. Katta chegirma — 250\u00A0000,50 soʻm · 15,5 % · BY-TX-A2")
                    .doesNotContain("7\u00A0777\u00A0777,77").doesNotContain("BY-TX-SEEN").doesNotContain(b.name());
            assertThat(onlyOne(morningTexts(director.id()))).contains("Barcha filiallar").contains("⚠️ Pul nazorati: ");
            // ruxsatsiz (BRANCH_MANAGER — alerts.money yoʻq) — boʻlim yoʻq
            assertThat(onlyOne(morningTexts(manager.id()))).doesNotContain("Pul nazorati");
        } finally {
            newFeatures(false);
        }

        // «Yangi imkoniyatlar» oʻchiq — boʻlim hech kimga chiqmaydi
        assertThat(morning.moneySection(a.branchId())).isNull();
        clearInvocations(bot);
        assertThat(morning.sendIfDue(dayOff.plusDays(1).atTime(23, 59))).isEqualTo(3);
        assertThat(onlyOne(morningTexts(director.id()))).doesNotContain("Pul nazorati");
        assertThat(onlyOne(morningTexts(own.id()))).doesNotContain("Pul nazorati");
    }

    private static String onlyOne(List<String> texts) {
        assertThat(texts).hasSize(1);
        return texts.getFirst();
    }

    /**
     * AI2-3 keyin: «Pul nazorati» boʻlimini tayyorlashda xato — xulosaning qolgani baribir yuboriladi (kun band qilinadi), boʻlim
     * matnda yoʻq va «Pul nazoratini ochish» tugmasi qoʻshilmaydi (oddiy «Dasturda ochish» bilan yuboriladi).
     */
    @Test
    void moneySectionFailureStillSendsSummaryWithoutMoneyButton() throws Exception {
        Place a = place();
        Emp own = employee(moneyOwnRole(), a.branchId(), true);
        recipient(own.id());
        alert(a.branchId(), "DEBT_OVERDUE", "CUSTOMER", "1000.00", 5, null, "BY-TX-F1", null);
        setting("telegramMorningOn", 1);
        LocalDate day = LocalDate.of(2142 + ThreadLocalRandom.current().nextInt(50), 6, 10);
        jdbc.sql("DELETE FROM telegram_morning_sent WHERE report_date = :d").param("d", java.sql.Date.valueOf(day)).update();
        doThrow(new IllegalStateException("baza xatosi")).when(moneyAlerts)
                .newSummary(any(), anyInt());
        newFeatures(true);
        try {
            clearInvocations(bot);
            assertThat(morning.sendIfDue(day.plusDays(1).atTime(23, 59))).isEqualTo(1);
            assertThat(sentRows(day)).isEqualTo(1);
            String text = onlyOne(morningTexts(own.id()));
            assertThat(text).contains("Filial: " + a.name()).contains("Tasdiq").doesNotContain("Pul nazorati");
            verify(approvals, never()).personalPaths(anyLong(), anyString(), any());
            verify(approvals).personal(eq(own.id()), anyString(),
                    eq("/reports/director"), isNull());
        } finally {
            newFeatures(false);
        }
    }
}
