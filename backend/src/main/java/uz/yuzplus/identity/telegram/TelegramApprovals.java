package uz.yuzplus.identity.telegram;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import uz.yuzplus.identity.security.AuthService;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.telegram.TelegramNotifier;
import uz.yuzplus.shared.telegram.TelegramOrderActions;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * V5-5 (egasi 09.12.2026): muammoli buyurtma — Telegram orqali tasdiq. Bogʻlash: profil → bir martalik kod → bot /start &lt;kod&gt;.
 * Tasdiq soʻrovi tasdiqlash ruxsati bor (filial doirasida), Telegram bogʻlagan xodimlarga inline tugmalar bilan ketadi; tugma
 * bosilganda — chat bogʻlamasi, xodim faolligi va JORIY ruxsatlari serverda tekshiriladi, amal oddiy API bilan bir xil yoʻldan
 * (holat «tasdiqda» boʻlishi shart — ikkinchi bosish / ikkinchi direktor — «allaqachon hal qilingan»). Audit — kanal Telegram.
 */
@Service
public class TelegramApprovals implements TelegramNotifier {

    private static final Logger log = LoggerFactory.getLogger(TelegramApprovals.class);
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    static final String STANDARD_REJECT = "Telegram orqali rad etildi";

    private final JdbcClient jdbc;
    private final TelegramBot bot;
    private final AuthService auth;
    private final AuditLog audit;
    private final List<TelegramOrderActions> orders;
    private final org.springframework.beans.factory.ObjectProvider<uz.yuzplus.shared.telegram.TelegramTaskActions> tasks;
    private final org.springframework.beans.factory.ObjectProvider<uz.yuzplus.shared.telegram.TelegramCashCloseActions> cashCloses;
    private final Clock clock;
    private final String botUsername;
    private final String appUrl;
    private final SecureRandom random = new SecureRandom();
    private final TransactionTemplate tx;

    private final PlatformDirectory directory;
    private final uz.yuzplus.identity.company.MaintenanceGate maintenance;
    private final uz.yuzplus.shared.text.Texts texts;

    TelegramApprovals(JdbcClient jdbc, TelegramBot bot, AuthService auth, AuditLog audit, List<TelegramOrderActions> orders,
            org.springframework.beans.factory.ObjectProvider<uz.yuzplus.shared.telegram.TelegramTaskActions> tasks, Clock clock,
            @Value("${yuzplus.telegram.bot-username:}") String botUsername, @Value("${yuzplus.telegram.app-url:}") String appUrl,
            TransactionTemplate tx, org.springframework.beans.factory.ObjectProvider<uz.yuzplus.shared.telegram.TelegramCashCloseActions> cashCloses,
            PlatformDirectory directory, uz.yuzplus.identity.company.MaintenanceGate maintenance, uz.yuzplus.shared.text.Texts texts) {
        this.directory = directory;
        this.texts = texts;
        this.maintenance = maintenance;
        this.tx = tx;
        this.cashCloses = cashCloses;
        this.jdbc = jdbc;
        this.bot = bot;
        this.auth = auth;
        this.audit = audit;
        this.orders = orders;
        this.tasks = tasks;
        this.clock = clock;
        this.botUsername = botUsername == null ? "" : botUsername.strip().replaceFirst("^@", "");
        this.appUrl = appUrl == null ? "" : appUrl.strip().replaceAll("/+$", "");
    }

    /** Q12-5: Sozlamalar → Telegram — bot ulanganmi (token koʻrsatilmaydi). */
    public boolean botEnabled() {
        return bot.enabled();
    }

    // ===== Bogʻlash =====

    public record TelegramLink(boolean linked, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String username,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant linkedAt, boolean available,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true, description = "Bir martalik havola (15 daqiqa)") String url,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String code) {}

    TelegramLink status(long employeeId) {
        record Row(String username, Instant linkedAt) {}
        Optional<Row> r = jdbc.sql("SELECT username, linked_at FROM employee_telegram WHERE employee_id = :e").param("e", employeeId)
                .query((rs, n) -> new Row(rs.getString(1), rs.getTimestamp(2).toInstant())).optional();
        return new TelegramLink(r.isPresent(), r.map(Row::username).orElse(null), r.map(Row::linkedAt).orElse(null), bot.enabled(), null,
                null);
    }

    /** @param sessionLive soʻrov seansi hali yaroqlimi — xodim qatori qulfi ostida tekshiriladi */
    TelegramLink newCode(long employeeId, java.util.function.BooleanSupplier sessionLive) {
        if (!bot.enabled()) {
            throw YuzplusException.conflict("telegram.notConfigured");
        }
        byte[] b = new byte[12];
        random.nextBytes(b);
        // SA0-3 (7a-15): 2-kompaniyadan boshlab kodda kompaniya («c<id>-…»); 1-kompaniya — avvalgi koʻrinish. Bazada — prefikssiz
        // (webhook prefiksni kompaniyani tanlash uchun ajratib oladi va qolganini qidiradi)
        String secret = HexFormat.of().formatHex(b);
        String code = companyPrefix("-") + secret;
        tx.executeWithoutResult(st -> {
            lockForNewCode(employeeId);
            if (!sessionLive.getAsBoolean()) {
                throw YuzplusException.unauthorized("auth.unauthorized");
            }
            // Faqat shu xodim kodlari: boshqa xodimlarning qatorlari qulflanmaydi (parallel newCode’lar bir-birini kutmaydi)
            jdbc.sql("DELETE FROM telegram_link_code WHERE employee_id = :e").param("e", employeeId).update();
            jdbc.sql("INSERT INTO telegram_link_code (code, employee_id, expires_at) VALUES (:c, :e, :x)").param("c", secret)
                    .param("e", employeeId).param("x", java.sql.Timestamp.from(clock.instant().plusSeconds(15 * 60))).update();
        });
        purgeExpiredCodes();
        TelegramLink s = status(employeeId);
        String url = botUsername.isEmpty() ? null : "https://t.me/" + botUsername + "?start=" + code;
        return new TelegramLink(s.linked(), s.username(), s.linkedAt(), true, url, code);
    }

    /** Eskirgan kodlar alohida tranzaksiyada, band qatorlarni kutmasdan tozalanadi (link/SELECT muddatni baribir tekshiradi). */
    private void purgeExpiredCodes() {
        try {
            tx.executeWithoutResult(st -> jdbc.sql("""
                    DELETE FROM telegram_link_code WHERE code IN (
                        SELECT code FROM telegram_link_code WHERE expires_at < now() FOR UPDATE SKIP LOCKED)""").update());
        } catch (RuntimeException e) {
            log.warn("Eskirgan Telegram kodlari tozalanmadi: {}", e.getClass().getSimpleName());
        }
    }

    void unlink(long employeeId) {
        tx.executeWithoutResult(s -> {
            // parallel bogʻlash va yangi kod bilan navbatda: avval xodim qatori
            jdbc.sql("SELECT id FROM employee WHERE id = :e FOR NO KEY UPDATE").param("e", employeeId).query(Long.class).optional();
            jdbc.sql("DELETE FROM employee_telegram WHERE employee_id = :e").param("e", employeeId).update();
            jdbc.sql("DELETE FROM telegram_link_code WHERE employee_id = :e").param("e", employeeId).update();
            audit.record(AuditEntry.of("telegram.unlink", "employee", employeeId));
        });
    }

    // ===== Tasdiq soʻrovi =====

    @Override
    public void approvalRequest(long orderId, long branchId, long submission, List<String> permissions, String text) {
        if (!bot.enabled()) {
            return;
        }
        Runnable send = () -> CompletableFuture.runAsync(TenantContext.wrap(() -> sendRequest(orderId, branchId, submission, permissions, text)));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    @Override
    public void approvalClosed(long orderId, String text) {
        if (!bot.enabled()) {
            return;
        }
        // Xabarlar roʻyxati tranzaksiya ichida olinadi: keyingi yuborishning yangi xabari bu roʻyxatga tushmaydi
        List<Msg> msgs = messages(orderId);
        if (msgs.isEmpty()) {
            return;
        }
        Runnable edit = () -> CompletableFuture.runAsync(() -> msgs.forEach(m -> bot.edit(m.chat(), m.message(), text)));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    edit.run();
                }
            });
        } else {
            edit.run();
        }
    }

    void sendRequest(long orderId, long branchId, long submission, List<String> permissions, String text) {
        try {
            List<Long> chats = jdbc.sql("""
                    SELECT DISTINCT t.chat_id FROM employee_telegram t JOIN employee e ON e.id = t.employee_id JOIN role r ON r.id = e.role_id
                    WHERE e.status = 'ACTIVE' AND (e.branch_id = :b OR r.code IN ('DIRECTOR', 'ADMIN') OR e.all_branches OR r.scope = 'all')
                      AND EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = e.role_id AND rp.permission_key IN (:p))""")
                    .param("b", branchId).param("p", permissions).query(Long.class).list();
            Object markup = keyboard(orderId, submission);
            for (long chat : chats) {
                bot.send(chat, text, markup).ifPresent(mid -> jdbc.sql("""
                        INSERT INTO telegram_approval_message (order_id, chat_id, message_id) VALUES (:o, :c, :m)
                        ON CONFLICT (order_id, chat_id) DO UPDATE SET message_id = EXCLUDED.message_id, created_at = now()""")
                        .param("o", orderId).param("c", chat).param("m", mid).update());
            }
        } catch (RuntimeException e) {
            log.warn("Telegram tasdiq soʻrovi yuborilmadi (buyurtma {}): {}", orderId, e.getMessage());
        }
    }

    // ===== Q12-3: kassa kunini yopish =====

    @Override
    public void cashCloseRequest(long closeId, long branchId, String text) {
        if (!bot.enabled()) {
            return;
        }
        Runnable send = () -> CompletableFuture.runAsync(TenantContext.wrap(() -> sendCashCloseRequest(closeId, branchId, text)));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }

    void sendCashCloseRequest(long closeId, long branchId, String text) {
        try {
            List<Long> chats = jdbc.sql("""
                    SELECT DISTINCT t.chat_id FROM employee_telegram t JOIN employee e ON e.id = t.employee_id JOIN role r ON r.id = e.role_id
                    WHERE e.status = 'ACTIVE' AND (e.branch_id = :b OR r.code IN ('DIRECTOR', 'ADMIN') OR e.all_branches OR r.scope = 'all')
                      AND EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = e.role_id AND rp.permission_key = 'cash.closeApprove')""")
                    .param("b", branchId).query(Long.class).list();
            List<List<Map<String, Object>>> rows = new java.util.ArrayList<>();
            rows.add(List.of(Map.of("text", "✓ Tasdiqlash", "callback_data", cb("ka:" + closeId)),
                    Map.of("text", "✕ Rad etish", "callback_data", cb("kr:" + closeId))));
            if (!appUrl.isEmpty()) {
                rows.add(List.of(Map.of("text", "Dasturda ochish", "url", appUrl + "/cash?tab=close")));
            }
            Object markup = Map.of("inline_keyboard", rows);
            for (long chat : chats) {
                bot.send(chat, text, markup).ifPresent(mid -> jdbc.sql("""
                        INSERT INTO telegram_cash_close_message (close_id, chat_id, message_id) VALUES (:o, :c, :m)
                        ON CONFLICT (close_id, chat_id) DO UPDATE SET message_id = EXCLUDED.message_id, created_at = now()""")
                        .param("o", closeId).param("c", chat).param("m", mid).update());
            }
        } catch (RuntimeException e) {
            log.warn("Telegram kunni yopish tasdiq soʻrovi yuborilmadi ({}): {}", closeId, e.getMessage());
        }
    }

    /** «✓ Tasdiqlash / ✕ Rad etish» — kassa kunini yopish, xodim nomidan va joriy ruxsatlari bilan. */
    String cashCloseDecide(long chat, long closeId, boolean approve) {
        var actions = cashCloses.getObject();
        var previous = SecurityContextHolder.getContext();
        try {
            YuzplusPrincipal principal = tx.execute(s -> {
                YuzplusPrincipal who = authorize(chat, "cash.closeApprove");
                if (approve) {
                    actions.approve(closeId);
                } else {
                    actions.reject(closeId, STANDARD_REJECT);
                }
                audit.record(AuditEntry.of(approve ? "cash.close.approve.telegram" : "cash.close.reject.telegram", "cash_day_close", closeId)
                        .change(null, Map.of("channel", "telegram")));
                return who;
            });
            String when = HM.format(clock.instant().atZone(TASHKENT));
            String result = (approve ? "✓ Tasdiqlandi — " : "✕ Rad etildi — ") + principal.fullName() + ", " + when;
            String text = "Kassa kunini yopish: " + actions.label(closeId) + "\n" + result;
            record Msg(long chat, long message) {}
            for (Msg m : jdbc.sql("SELECT chat_id, message_id FROM telegram_cash_close_message WHERE close_id = :o").param("o", closeId)
                    .query((rs, n) -> new Msg(rs.getLong(1), rs.getLong(2))).list()) {
                bot.edit(m.chat(), m.message(), text);
            }
            return result;
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    // ===== CHT-5: shaxsiy eslatma =====

    @Override
    public boolean personal(long employeeId, String text, String path, Long taskId) {
        if (!bot.enabled()) {
            return false;
        }
        Optional<Long> chat = jdbc.sql("""
                SELECT t.chat_id FROM employee_telegram t JOIN employee e ON e.id = t.employee_id
                WHERE t.employee_id = :e AND e.status = 'ACTIVE'""").param("e", employeeId).query(Long.class).optional();
        if (chat.isEmpty()) {
            return false;
        }
        List<List<Map<String, Object>>> rows = new java.util.ArrayList<>();
        if (taskId != null) {
            rows.add(List.of(Map.of("text", "✓ Bajarildi", "callback_data", cb("td:" + taskId))));
        }
        if (!appUrl.isEmpty() && path != null) {
            rows.add(List.of(Map.of("text", "Dasturda ochish", "url", appUrl + path)));
        }
        return bot.send(chat.get(), text, rows.isEmpty() ? null : Map.of("inline_keyboard", rows)).isPresent();
    }

    /**
     * AI2-3: shaxsiy xabar bir nechta «dasturda ochish» tugmasi bilan (har biri alohida qatorda; {@code app.url} boʻlmasa — tugmasiz).
     *
     * @param buttons tugma matni → dastur ichidagi yoʻl (masalan {@code /money-alerts})
     */
    boolean personalPaths(long employeeId, String text, List<Map.Entry<String, String>> buttons) {
        if (!bot.enabled()) {
            return false;
        }
        Optional<Long> chat = jdbc.sql("""
                SELECT t.chat_id FROM employee_telegram t JOIN employee e ON e.id = t.employee_id
                WHERE t.employee_id = :e AND e.status = 'ACTIVE'""").param("e", employeeId).query(Long.class).optional();
        if (chat.isEmpty()) {
            return false;
        }
        List<List<Map<String, Object>>> rows = new java.util.ArrayList<>();
        if (!appUrl.isEmpty()) {
            for (Map.Entry<String, String> b : buttons) {
                rows.add(List.of(Map.of("text", b.getKey(), "url", appUrl + b.getValue())));
            }
        }
        return bot.send(chat.get(), text, rows.isEmpty() ? null : Map.of("inline_keyboard", rows)).isPresent();
    }

    @Override
    public boolean personalLink(long employeeId, String text, String buttonText, String url) {
        if (!bot.enabled()) {
            return false;
        }
        Optional<Long> chat = jdbc.sql("""
                SELECT t.chat_id FROM employee_telegram t JOIN employee e ON e.id = t.employee_id
                WHERE t.employee_id = :e AND e.status = 'ACTIVE'""").param("e", employeeId).query(Long.class).optional();
        if (chat.isEmpty()) {
            return false;
        }
        Object markup = buttonText == null || buttonText.isBlank() || url == null || url.isBlank() ? null
                : Map.of("inline_keyboard", List.of(List.of(Map.of("text", buttonText, "url", url))));
        return bot.send(chat.get(), text, markup).isPresent();
    }

    /** {@code o[ar]:<buyurtma>:<yuborilish belgisi>} — prefiks bilan birga koʻpi bilan 50 bayt (Telegram chegarasi 64). */
    private Object keyboard(long orderId, long submission) {
        List<Map<String, Object>> row1 = List.of(Map.of("text", "✓ Tasdiqlash", "callback_data", cb("oa:" + orderId + ":" + submission)),
                Map.of("text", "✕ Rad etish", "callback_data", cb("or:" + orderId + ":" + submission)));
        List<List<Map<String, Object>>> rows = new java.util.ArrayList<>();
        rows.add(row1);
        if (!appUrl.isEmpty()) {
            rows.add(List.of(Map.of("text", "Dasturda ochish", "url", appUrl + "/orders?open=" + orderId)));
        }
        return Map.of("inline_keyboard", rows);
    }

    // ===== Webhook =====

    /** Telegram yangilanishi (update): /start &lt;kod&gt; yoki tugma bosilishi. */
    void handle(JsonNode update) {
        JsonNode cb = update.path("callback_query");
        // SA6-5: texnik ishlar davomida kompaniya maʼlumotiga hech narsa yozilmaydi (tugma, /start). Javob 200 qoladi —
        // aks holda Telegram yangilanishni qayta-qayta yuboradi; foydalanuvchiga sabab va muddat aytiladi.
        Optional<uz.yuzplus.identity.company.MaintenanceGate.Window> off = maintenance.active();
        if (off.isPresent()) {
            String text = maintenanceText(off.get());
            if (!cb.isMissingNode() && !cb.isNull()) {
                bot.answer(cb.path("id").asString(""), text);
            } else {
                // Guruh/kanalga javob yozilmaydi — faqat bot bilan shaxsiy chatda.
                JsonNode m = update.path("message");
                long chat = m.path("chat").path("id").asLong(0);
                if (chat != 0 && "private".equals(m.path("chat").path("type").asString(""))) {
                    bot.send(chat, text, null);
                }
            }
            return;
        }
        if (!cb.isMissingNode() && !cb.isNull()) {
            callback(cb);
            return;
        }
        // Kanaldagi xabar Telegram'da "channel_post" boʻlib keladi.
        JsonNode msg = update.path("message").isMissingNode() ? update.path("channel_post") : update.path("message");
        String text = msg.path("text").asString("");
        long chat = msg.path("chat").path("id").asLong(0);
        Optional<String> payload = startPayload(text);
        if (chat != 0 && payload.isPresent()) {
            // Ulash faqat bot bilan shaxsiy chatda; kod oʻchirilmaydi — shaxsiy chatda qayta ishlatish mumkin.
            if (!"private".equals(msg.path("chat").path("type").asString(""))) {
                // Guruh/kanal: kod ochiq joyda koʻrinib qoldi — jimgina bekor qilinadi (javob yozilmaydi).
                revoke(payload.get());
                return;
            }
            // Yuboruvchi chatga mos kelmasa (shaxsiy chatda Telegram uchun doim chat = yuboruvchi) — jim eʼtiborsiz.
            if (msg.path("from").path("id").asLong(0) != chat) {
                return;
            }
            String raw = payload.get();
            Routed r = route(raw, '-');
            String reply = r.tenant().isEmpty() ? "100+: havola eskirgan yoki notoʻgʻri. Dasturda yangi havola oling."
                    : TenantContext.callAs(r.tenant().get(), () -> tx.execute(s -> link(chat, msg.path("from").path("username").asString(""), r.rest())));
            bot.send(chat, reply, null);
        }
    }

    private static final java.util.regex.Pattern START = java.util.regex.Pattern.compile("/start(?:@[A-Za-z0-9_]+)?(?:\\s+(.*))?",
            java.util.regex.Pattern.DOTALL);

    /**
     * {@code /start}, {@code /start <kod>} va guruhdagi {@code /start@BotNomi <kod>} → kod (boʻsh boʻlishi mumkin);
     * boshqa matn ({@code /started} kabi) — boʻsh Optional.
     */
    static Optional<String> startPayload(String text) {
        java.util.regex.Matcher m = START.matcher(text.strip());
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(m.group(1) == null ? "" : m.group(1).strip());
    }

    /** Ochiq chatda koʻringan bogʻlash kodini oʻchiradi (javobsiz). Kompaniyasi topilmasa yoki kod boʻsh boʻlsa — hech narsa. */
    private void revoke(String raw) {
        Routed r = route(raw, '-');
        if (r.rest().isEmpty() || r.tenant().isEmpty()) {
            return;
        }
        TenantContext.runAs(r.tenant().get(), () -> tx.executeWithoutResult(s -> jdbc.sql("DELETE FROM telegram_link_code WHERE code = :c")
                .param("c", r.rest()).update()));
    }

    /** Bot xabarlari — oʻzbekcha (lotin), {@code Texts.UZ}. */
    private String maintenanceText(uz.yuzplus.identity.company.MaintenanceGate.Window w) {
        return texts.get("maintenance.telegram", java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm")
                .withZone(java.time.ZoneId.of("Asia/Tashkent")).format(w.endsAt()));
    }

    /** SA0-3 (7a-15): kod / tugma maʼlumoti → kompaniya. Prefikssiz — 1-kompaniya (eski xabarlar ham ishlaydi). */
    record Routed(Optional<Tenant> tenant, String rest) {}

    Routed route(String value, char separator) {
        return route(value, separator, directory::activeById);
    }

    static Routed route(String value, char separator, java.util.function.LongFunction<Optional<Tenant>> lookup) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("c(\\d{1,9})" + java.util.regex.Pattern.quote(String.valueOf(separator)) + "(.*)")
                .matcher(value);
        if (!m.matches()) {
            return new Routed(Optional.of(Tenant.DEFAULT), value);
        }
        long id = Long.parseLong(m.group(1));
        return new Routed(id == Tenant.DEFAULT.companyId() ? Optional.of(Tenant.DEFAULT) : lookup.apply(id), m.group(2));
    }

    private static String companyPrefix(String separator) {
        long id = TenantContext.effective().companyId();
        return id == Tenant.DEFAULT.companyId() ? "" : "c" + id + separator;
    }

    private static String cb(String data) {
        return companyPrefix(".") + data;
    }

    /** Xodim qatorini (bloklash/blokdan chiqarish bilan bir tartibda) qulflaydi; faol boʻlmasa — 403. */
    private void lockActive(long employeeId) {
        if (!isActiveLocked(employeeId)) {
            throw YuzplusException.forbidden("auth.blocked");
        }
    }

    /**
     * Tugma amali tranzaksiyasi ichida: bogʻlanish, xodim, rol va ruxsatlar qulf ostida oʻqiladi va shu natija joriy
     * foydalanuvchi sifatida oʻrnatiladi (oldingi kontekstni chaqiruvchi tiklaydi). Qulf tartibi: xodim → bogʻlanish → rol →
     * hujjat; rol va xodim tahriri hujjat qatorini qulflab turib bularni kutmaydi. Rol ruxsatlarini oʻzgartirish rol qatorini
     * yangilaydi ({@code perm_version}) — shuning uchun rolga FOR SHARE yetarli.
     */
    private YuzplusPrincipal authorize(long chat, String... anyOf) {
        long employeeId = jdbc.sql("SELECT employee_id FROM employee_telegram WHERE chat_id = :c").param("c", chat).query(Long.class)
                .optional().orElseThrow(() -> YuzplusException.forbidden("telegram.notLinked"));
        lockActive(employeeId);
        jdbc.sql("SELECT employee_id FROM employee_telegram WHERE chat_id = :c AND employee_id = :e FOR SHARE").param("c", chat)
                .param("e", employeeId).query(Long.class).optional()
                .orElseThrow(() -> YuzplusException.forbidden("telegram.notLinked"));
        jdbc.sql("SELECT id FROM role WHERE id = (SELECT role_id FROM employee WHERE id = :e) FOR SHARE").param("e", employeeId)
                .query(Long.class).single();
        var authentication = auth.reload(employeeId);
        var principal = (YuzplusPrincipal) authentication.getPrincipal();
        if (java.util.Arrays.stream(anyOf).noneMatch(principal.permissions()::contains)) {
            throw YuzplusException.forbidden("telegram.forbidden");
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        return principal;
    }

    /** {@link #lockActive} kabi, lekin shu xodimning parallel yangi kodlari ham navbat bilan — bitta amal qiluvchi kod qoladi. */
    private void lockForNewCode(long employeeId) {
        jdbc.sql("SELECT status FROM employee WHERE id = :e FOR NO KEY UPDATE").param("e", employeeId).query(String.class).optional()
                .filter("ACTIVE"::equals).orElseThrow(() -> YuzplusException.forbidden("auth.blocked"));
    }

    private boolean isActiveLocked(long employeeId) {
        return jdbc.sql("SELECT status FROM employee WHERE id = :e FOR SHARE").param("e", employeeId).query(String.class).optional()
                .filter("ACTIVE"::equals).isPresent();
    }

    /** Faqat tranzaksiya ichida chaqiriladi (webhook — {@code tx.execute}). */
    String link(long chat, String username, String code) {
        if (code.isEmpty()) {
            return "100+: Telegramni ulash uchun dasturda Profil → «Telegramni ulash» tugmasini bosing.";
        }
        Optional<Long> owner = jdbc.sql("SELECT employee_id FROM telegram_link_code WHERE code = :c AND expires_at > now()")
                .param("c", code).query(Long.class).optional();
        // Xodim qatori kod qatoridan OLDIN qulflanadi (bloklash bilan bir xil tartib) va holat qulf ostida tekshiriladi
        Optional<Long> employee = Optional.empty();
        if (owner.isPresent() && isActiveLocked(owner.get())) {
            employee = jdbc.sql("DELETE FROM telegram_link_code WHERE code = :c AND employee_id = :e AND expires_at > now() RETURNING employee_id")
                    .param("c", code).param("e", owner.get()).query(Long.class).optional();
        }
        if (employee.isEmpty()) {
            owner.ifPresent(e -> jdbc.sql("DELETE FROM telegram_link_code WHERE code = :c").param("c", code).update());
            return "100+: havola eskirgan yoki notoʻgʻri. Dasturda yangi havola oling.";
        }
        jdbc.sql("DELETE FROM employee_telegram WHERE chat_id = :c AND employee_id <> :e").param("c", chat).param("e", employee.get()).update();
        jdbc.sql("""
                INSERT INTO employee_telegram (employee_id, chat_id, username) VALUES (:e, :c, :u)
                ON CONFLICT (employee_id) DO UPDATE SET chat_id = EXCLUDED.chat_id, username = EXCLUDED.username, linked_at = now()""")
                .param("e", employee.get()).param("c", chat).param("u", username.isEmpty() ? null : username).update();
        audit.record(AuditEntry.of("telegram.link", "employee", employee.get()),
                new uz.yuzplus.shared.security.Actor(employee.get(), null, false));
        return "✓ 100+: Telegram ulandi. Endi tasdiq kerak boʻlgan buyurtmalar shu yerga keladi.";
    }

    private void callback(JsonNode cb) {
        String id = cb.path("id").asString("");
        String data = cb.path("data").asString("");
        long chat = cb.path("from").path("id").asLong(0);
        String answer;
        try {
            Routed r = route(data, '.');
            answer = r.tenant().isEmpty() ? "Topilmadi yoki ruxsat yoʻq." : TenantContext.callAs(r.tenant().get(), () -> decide(chat, r.rest()));
        } catch (YuzplusException e) {
            answer = switch (e.code()) {
                case "order.badStatus", "order.notPending" -> "Bu buyurtma allaqachon hal qilingan.";
                case "telegram.orderChanged" -> texts.get("telegram.orderChanged");
                case "cashClose.notPending" -> "Bu kunni yopish allaqachon hal qilingan.";
                case "cashClose.changed" -> "Kassada oʻzgarish bor — dasturda oching.";
                case "order.directorOnly", "order.approveForbidden", "auth.blocked", "telegram.forbidden" -> "Sizda tasdiqlash huquqi yoʻq.";
                case "telegram.notLinked" -> "Telegram dasturdagi foydalanuvchiga ulanmagan.";
                case "messages.taskStatus" -> "Topshiriq holati allaqachon oʻzgargan.";
                case "error.notFound" -> "Topilmadi yoki ruxsat yoʻq.";
                default -> "Bajarilmadi: dasturda oching.";
            };
        } catch (RuntimeException e) {
            log.warn("Telegram callback xatosi: {}", e.getClass().getSimpleName());
            answer = "Bajarilmadi: dasturda oching.";
        }
        if (!id.isEmpty()) {
            bot.answer(id, answer);
        }
    }

    private static final java.util.regex.Pattern ORDER_BUTTON = java.util.regex.Pattern.compile("o([ar]):(\\d{1,18})(?::(\\d{1,18}))?");

    String decide(long chat, String data) {
        if (data.matches("td:\\d{1,18}")) {
            return taskDone(chat, Long.parseLong(data.substring(3)));
        }
        if (data.matches("k[ar]:\\d{1,18}")) {
            return cashCloseDecide(chat, Long.parseLong(data.substring(3)), data.charAt(1) == 'a');
        }
        java.util.regex.Matcher order = ORDER_BUTTON.matcher(data);
        if (!order.matches()) {
            throw YuzplusException.badRequest("telegram.badData");
        }
        long orderId = Long.parseLong(order.group(2));
        boolean approve = "a".equals(order.group(1));
        TelegramOrderActions actions = orders.stream().findFirst().orElseThrow();
        var previous = SecurityContextHolder.getContext();
        String result;
        try {
            YuzplusPrincipal principal = tx.execute(s -> {
                // TK-9: tannarxdan past sotuv soʻrovi approvals.belowCost egalariga ham yuboriladi — ular ham tugmani bosa olsin
                // (qaysi buyurtmani kim tasdiqlashi — Orders.canDecide, web API bilan bir xil)
                YuzplusPrincipal who = authorize(chat, "approvals.director", "approvals.branch", "approvals.belowCost");
                if (order.group(3) == null) {
                    // Belgisiz (avvalgi koʻrinishdagi) tugma — qaysi yuborishga tegishliligi nomaʼlum
                    throw YuzplusException.conflict("telegram.orderChanged");
                }
                long submission = Long.parseLong(order.group(3));
                if (approve) {
                    actions.approve(orderId, submission);
                } else {
                    actions.reject(orderId, STANDARD_REJECT, submission);
                }
                audit.record(AuditEntry.of(approve ? "order.approve.telegram" : "order.reject.telegram", "sales_order", orderId)
                        .change(null, Map.of("channel", "telegram")));
                return who;
            });
            String when = HM.format(clock.instant().atZone(TASHKENT));
            result = (approve ? "✓ Tasdiqlandi — " : "✕ Rad etildi — ") + principal.fullName() + ", " + when;
            String number = actions.number(orderId);
            finish(orderId, number + "\n" + result);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
        return result;
    }

    /** CHT-5: «✓ Bajarildi» — xodim nomidan, joriy ruxsatlari bilan. */
    String taskDone(long chat, long messageId) {
        var previous = SecurityContextHolder.getContext();
        try {
            String title = tx.execute(s -> {
                authorize(chat, "messages.use");
                return tasks.getObject().done(messageId);
            });
            return "✓ Bajarildi: " + title;
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    /** Natija — shu buyurtma soʻrovi ketgan barcha chatlarda xabar tahrirlanadi (tugmalar olib tashlanadi). */
    private void finish(long orderId, String text) {
        for (Msg m : messages(orderId)) {
            bot.edit(m.chat(), m.message(), text);
        }
    }

    private record Msg(long chat, long message) {}

    private List<Msg> messages(long orderId) {
        return jdbc.sql("SELECT chat_id, message_id FROM telegram_approval_message WHERE order_id = :o").param("o", orderId)
                .query((rs, n) -> new Msg(rs.getLong(1), rs.getLong(2))).list();
    }
}
