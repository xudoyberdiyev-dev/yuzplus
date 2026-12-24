package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.inventory.ZoneType;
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

    @MockitoBean
    TelegramBot bot;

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

    private record Place(long branchId, String name, long main) {}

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
        return new Place(b, "TX sinov " + code, main);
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
        assertThat(morning.digest(today, null, branches).outOfStock())
                .contains(inA + " (" + a.name() + ")", inB + " (" + b.name() + ")");
        assertThat(morning.digest(today, a.branchId(), branches).outOfStock()).containsExactly(inA);
        assertThat(morning.digest(today, b.branchId(), branches).outOfStock()).containsExactly(inB);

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
}
