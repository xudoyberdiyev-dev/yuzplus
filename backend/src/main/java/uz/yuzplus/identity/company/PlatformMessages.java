package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.net.URISyntaxException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.identity.company.MessageTemplate.Channel;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA4-2: platforma xabarlarini yuborish va yuborish jurnali {@code platform.message_log} (P15, faqat qoʻshiladi; telefon, chat id, pochta
 * manzili yozilmaydi — faqat qabul qiluvchi turi va ichki id).
 *
 * <p>Avtomatik xabarlar — billing hodisalari ({@link AutoMessage}: hisob-faktura yaratildi, avto-toʻxtatishdan oldin, kompaniya toʻxtatildi)
 * tranzaksiya yakunlangach; faqat {@code yuzplus.platform.messages.auto-send} yoqilgan (standart OʻCHIQ) va shablonda kanal yoqilgan boʻlsa.
 * Bir hodisa ({@code event_key}) — bir marta: maslahat qulfi + mavjudlik tekshiruvi + UNIQUE indeks. Qabul qiluvchi — kompaniya direktorlari
 * (Telegram bogʻlaganlar), til — kompaniyaning asosiy tili. SMS — provayder ulanmagan, Email — pochta xizmati tanlanmagan: SKIPPED.
 *
 * <p>Yuborish (SA4-2 kichik) — fonda: hodisa tranzaksiya yakunlangach {@link #on} da navbatga qoʻyiladi va alohida oqimda (bir vaqtda
 * {@value #WORKERS} tadan koʻp emas — ulanishlar havzasi soʻrovlarga yetsin) bajariladi; soʻrov oqimi Telegram javobini kutmaydi. Jurnal yozuvi
 * fon oqimida, yuborish bilan bir tranzaksiyada saqlanadi.
 *
 * <p>Kompaniya maʼlumoti (direktorlar, Telegram) har safar alohida yangi tranzaksiyada oʻqiladi — {@code TenantDataSource} ulanishni olishda
 * sxemani tanlaydi, shuning uchun platforma ulanishi orqali kompaniya jadvallariga murojaat qilinmaydi.
 */
@Component
class PlatformMessages implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(PlatformMessages.class);

    /** Avtomatik xabar hodisasi; {@code values} — shablon oʻzgaruvchilari (kompaniya nomi va toʻlov havolasi shu yerda qoʻshiladi). */
    record AutoMessage(MessageTemplate template, long companyId, String eventKey, Map<String, String> values) {}

    enum Status {
        SENT,
        FAILED,
        SKIPPED
    }

    enum Reason {
        /** Provayder ulanmagan (SMS — egasi qarori). */
        NOT_CONNECTED,
        /** Xizmat sozlanmagan (Email, Telegram tokeni). */
        NOT_CONFIGURED,
        /** Qabul qiluvchi Telegram’ni bogʻlamagan. */
        NOT_LINKED,
        /** Qabul qiluvchi yoʻq (direktor yoʻq, manzil yoʻq). */
        NO_RECIPIENT,
        /** Yuborishda xato (bot javob bermadi). */
        SEND_ERROR
    }

    record Result(Status status, Reason reason) {}

    record MessageLogRow(long id, String templateCode, @Schema(allowableValues = {"EMAIL", "SMS", "TELEGRAM"}) String channel,
            @Schema(nullable = true) Long companyId, @Schema(nullable = true) String companyName,
            @Schema(allowableValues = {"ACCOUNT", "EMPLOYEE", "COMPANY"},
                    description = "ACCOUNT — platforma xodimi (sinov), EMPLOYEE — kompaniya direktori, COMPANY — kompaniya (qabul qiluvchi aniqlanmagan)")
            String recipientKind,
            @Schema(nullable = true, description = "Platforma xodimi logini (faqat ACCOUNT)") String recipientLogin,
            @Schema(allowableValues = {"SENT", "FAILED", "SKIPPED"}) String status,
            @Schema(nullable = true, allowableValues = {"NOT_CONNECTED", "NOT_CONFIGURED", "NOT_LINKED", "NO_RECIPIENT", "SEND_ERROR"}) String reason,
            @Schema(description = "Sinov xabari") boolean test, Instant createdAt,
            @Schema(nullable = true, description = "Sinovni yuborgan login") String createdBy) {}

    /** Kanal matni (samarali: tahrirlangan yoki standart; uz-Cyrl — yozilmagan boʻlsa lotinchadan). */
    record Text(boolean enabled, String latn, String cyrl, String ru, Button button) {

        Text(boolean enabled, String latn, String cyrl, String ru) {
            this(enabled, latn, cyrl, ru, null);
        }

        String in(String locale) {
            return pick(locale, latn, cyrl, ru);
        }

        /**
         * Telegram tugmasi oʻzgaruvchilar bilan; tugmasiz yoki havola yaroqsiz boʻlsa — {@code null} (xabar tugmasiz ketadi, matn yetarli).
         * Havola sxemasiz boʻlsa (masalan «100plus.uz») — https:// qoʻshiladi; yakuniy havola {@link #safeButtonUrl} bilan tekshiriladi.
         */
        PlatformTelegram.Button button(String locale, Map<String, String> values) {
            if (button == null) {
                return null;
            }
            return safeButtonUrl(button.url(), values)
                    .map(url -> new PlatformTelegram.Button(MessageTexts.render(pick(locale, button.latn(), button.cyrl(), button.ru()), values), url))
                    .orElse(null);
        }
    }

    /**
     * Saqlanadigan tugma havolasi: {@code https://…} yoki havola boshida {@code {…_havolasi}} oʻzgaruvchisi; boshqa joyda oʻzgaruvchi, jingalak
     * qavs va boʻsh joy yoʻq.
     */
    static final Pattern BUTTON_URL = Pattern.compile("(https://[^\\s{}]+|\\{[a-z_]+_havolasi}[^\\s{}]*)");

    /**
     * Yakuniy tugma havolasi: shablon {@link #BUTTON_URL} ga mos, oʻrniga qoʻyilgandan keyin (sxemasiz boʻlsa https:// bilan) — faqat
     * {@code https}, xost bor, foydalanuvchi qismi va boʻsh joy yoʻq; aks holda boʻsh.
     */
    static Optional<String> safeButtonUrl(String template, Map<String, String> values) {
        if (template == null || !BUTTON_URL.matcher(template.strip()).matches()) {
            return Optional.empty();
        }
        String url = MessageTexts.render(template.strip(), values).strip();
        if (url.isEmpty() || url.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c))) {
            return Optional.empty();
        }
        if (url.indexOf(':') < 0) {
            url = "https://" + url;
        }
        try {
            URI uri = new URI(url);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank() || uri.getRawUserInfo() != null) {
                return Optional.empty();
            }
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        return Optional.of(url);
    }

    /** Saqlangan tugma (uz-Cyrl — samarali: yozilmagan boʻlsa lotinchadan). */
    record Button(String latn, String cyrl, String ru, String url) {}

    private static String pick(String locale, String latn, String cyrl, String ru) {
        return switch (locale == null ? "" : locale) {
            case "ru" -> ru;
            case "uz-Cyrl" -> cyrl;
            default -> latn;
        };
    }

    static final String[] LOCALES = {"uz-Latn", "uz-Cyrl", "ru"};

    /**
     * Bir vaqtda yuboriladigan avtomatik xabarlar soni. Har bir ish koʻpi bilan 2 ta ulanish oladi: platforma ulanishi (butun ish davomida)
     * va kompaniya ulanishi (direktorlarni oʻqish va har yuborish — alohida, ketma-ket yangi tranzaksiyada); jami ≤ 2 × WORKERS.
     */
    static final int WORKERS = 2;

    /** Navbatdagi (hali boshlanmagan) xabarlar chegarasi; toʻlsa yangi xabar rad etiladi va logga yoziladi. */
    static final int QUEUE = 1000;

    private final JdbcClient jdbc;
    private final TransactionTemplate newTx;
    private final PlatformMailer mailer;
    private final PlatformTelegram telegram;
    private final boolean autoSend;
    private final String payLink;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE),
            Thread.ofVirtual().name("platforma-xabar-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());

    PlatformMessages(JdbcClient jdbc, PlatformTransactionManager txManager, PlatformMailer mailer, PlatformTelegram telegram,
            @Value("${yuzplus.platform.messages.auto-send:false}") boolean autoSend, @Value("${yuzplus.telegram.app-url:}") String appUrl) {
        this.jdbc = jdbc;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.mailer = mailer;
        this.telegram = telegram;
        this.autoSend = autoSend;
        String url = appUrl == null ? "" : appUrl.strip().replaceAll("/+$", "");
        // onlayn toʻlov (Click/Payme/Uzum) hali ulanmagan — havola dastur manzili (egasi: SA3, shartnoma)
        this.payLink = url.isEmpty() ? "100plus.uz" : url;
    }

    boolean autoSend() {
        return autoSend;
    }

    // ===== avtomatik =====

    /**
     * Tranzaksiya yakunlangach (tranzaksiyasiz nashr — darhol) fon navbatiga qoʻyadi va darhol qaytadi: Telegram sekinligi yoki xatosi billing
     * soʻrovini/vazifasini ushlab turmaydi va yiqitmaydi.
     */
    @TransactionalEventListener(fallbackExecution = true)
    public void on(AutoMessage event) {
        if (!autoSend) {
            return;
        }
        try {
            pool.execute(() -> deliverQuietly(event));
        } catch (RejectedExecutionException e) {
            log.warn("Platforma xabari {} ({}): navbatga qoʻyilmadi — {}", event.template(), event.eventKey(),
                    pool.isShutdown() ? "dastur toʻxtamoqda" : "navbat toʻla (" + QUEUE + ")");
        }
    }

    private void deliverQuietly(AutoMessage event) {
        try {
            deliver(event);
        } catch (RuntimeException e) {
            // logda faqat shablon, hodisa kaliti (ichki id) va xato turi — matn, telefon, chat yozilmaydi
            log.warn("Platforma xabari {} ({}): yuborilmadi ({})", event.template(), event.eventKey(), e.getClass().getSimpleName());
        }
    }

    @Override
    public void destroy() throws InterruptedException {
        pool.shutdown();
        if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
            int dropped = pool.shutdownNow().size();
            log.warn("Platforma xabarlari: dastur toʻxtamoqda — navbatdagi {} ta xabar yuborilmadi", dropped);
        }
    }

    void deliver(AutoMessage e) {
        TenantContext.runPlatform(() -> newTx.executeWithoutResult(st -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", e.eventKey()).query((rs, n) -> 1).list();
            boolean done = Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.message_log WHERE event_key = :k)")
                    .param("k", e.eventKey()).query(Boolean.class).single());
            if (done) {
                return; // takroriy hodisa — qayta yuborilmaydi
            }
            Optional<String> name = jdbc.sql("SELECT name FROM platform.company WHERE id = :c").param("c", e.companyId()).query(String.class)
                    .optional();
            if (name.isEmpty()) {
                return;
            }
            Map<String, String> values = new HashMap<>(e.values());
            values.putIfAbsent("kompaniya_nomi", name.get());
            values.putIfAbsent("tolov_havolasi", payLink);
            for (Map.Entry<Channel, Text> x : texts(e.template()).entrySet()) {
                if (!x.getValue().enabled()) {
                    continue;
                }
                switch (x.getKey()) {
                    case SMS -> insert(e, Channel.SMS, "COMPANY", null, new Result(Status.SKIPPED, Reason.NOT_CONNECTED));
                    case EMAIL -> insert(e, Channel.EMAIL, "COMPANY", null,
                            new Result(Status.SKIPPED, mailer.configured() ? Reason.NO_RECIPIENT : Reason.NOT_CONFIGURED));
                    case TELEGRAM -> telegramToDirectors(e, x.getValue(), values);
                }
            }
        }));
    }

    private void telegramToDirectors(AutoMessage e, Text text, Map<String, String> values) {
        if (!telegram.configured()) {
            insert(e, Channel.TELEGRAM, "COMPANY", null, new Result(Status.SKIPPED, Reason.NOT_CONFIGURED));
            return;
        }
        Tenant tenant = new Tenant(e.companyId(), Tenant.schemaFor(e.companyId()));
        record Directors(String locale, List<Long> ids) {}
        Directors d = TenantContext.callAs(tenant, () -> newTx.execute(s -> new Directors(
                jdbc.sql("SELECT default_locale FROM company ORDER BY id LIMIT 1").query(String.class).optional().orElse("uz-Latn"),
                jdbc.sql("""
                        SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id
                        WHERE r.code = 'DIRECTOR' AND e.status = 'ACTIVE' ORDER BY e.id""").query(Long.class).list())));
        if (d == null || d.ids().isEmpty()) {
            insert(e, Channel.TELEGRAM, "COMPANY", null, new Result(Status.SKIPPED, Reason.NO_RECIPIENT));
            return;
        }
        String body = MessageTexts.render(text.in(d.locale()), values);
        PlatformTelegram.Button button = buttonOrWarn(text, d.locale(), values, e.template(), e.eventKey());
        for (long id : d.ids()) {
            PlatformTelegram.Outcome o = TenantContext.callAs(tenant, () -> newTx.execute(s -> send(id, body, button)));
            insert(e, Channel.TELEGRAM, "EMPLOYEE", id, result(o));
        }
    }

    /** Tugma; havola yaroqsiz boʻlsa — tugmasiz va log (faqat shablon va hodisa kaliti — havola va shaxsiy maʼlumot yozilmaydi). */
    private static PlatformTelegram.Button buttonOrWarn(Text text, String locale, Map<String, String> values, MessageTemplate template,
            String eventKey) {
        PlatformTelegram.Button button = text.button(locale, values);
        if (button == null && text.button() != null) {
            log.warn("Platforma xabari {} ({}): tugma havolasi yaroqsiz — xabar tugmasiz yuboriladi", template, eventKey);
        }
        return button;
    }

    private PlatformTelegram.Outcome send(long employeeId, String body, PlatformTelegram.Button button) {
        return button == null ? telegram.send(employeeId, body) : telegram.send(employeeId, body, button);
    }

    private void insert(AutoMessage e, Channel channel, String kind, Long recipientId, Result r) {
        jdbc.sql("""
                        INSERT INTO platform.message_log (template_code, channel, company_id, recipient_kind, recipient_id, status, reason, event_key)
                        VALUES (:t, :ch, :c, :k, :r, :s, :reason, :key) ON CONFLICT DO NOTHING""")
                .param("t", e.template().name()).param("ch", channel.name()).param("c", e.companyId()).param("k", kind)
                .param("r", recipientId).param("s", r.status().name()).param("reason", r.reason() == null ? null : r.reason().name())
                .param("key", e.eventKey()).update();
    }

    private static Result result(PlatformTelegram.Outcome o) {
        if (o == PlatformTelegram.Outcome.SENT) {
            return new Result(Status.SENT, null);
        }
        if (o == PlatformTelegram.Outcome.NOT_LINKED) {
            return new Result(Status.SKIPPED, Reason.NOT_LINKED);
        }
        return new Result(Status.FAILED, Reason.SEND_ERROR);
    }

    /** Shablon kanallari matni (platforma ulanishida). */
    Map<Channel, Text> texts(MessageTemplate template) {
        Map<Channel, Text> out = new EnumMap<>(Channel.class);
        jdbc.sql("""
                        SELECT channel, enabled, coalesce(body_latn, default_body_latn), body_cyrl, coalesce(body_ru, default_body_ru),
                               button_text_latn, button_text_cyrl, button_text_ru, button_url
                        FROM platform.message_template_text WHERE template_code = :c ORDER BY channel""")
                .param("c", template.name())
                .query((rs, n) -> {
                    String latn = rs.getString(3);
                    String cyrl = rs.getString(4);
                    String bLatn = rs.getString(6);
                    String bCyrl = rs.getString(7);
                    String bUrl = rs.getString(9);
                    Button button = bUrl == null ? null
                            : new Button(bLatn, bCyrl != null ? bCyrl : MessageTexts.toCyrl(bLatn), rs.getString(8), bUrl);
                    out.put(Channel.valueOf(rs.getString(1)),
                            new Text(rs.getBoolean(2), latn, cyrl != null ? cyrl : MessageTexts.toCyrl(latn), rs.getString(5), button));
                    return 1;
                }).list();
        return out;
    }

    // ===== sinov =====

    /**
     * «Sinov xabarini yuborish»: saqlangan matn namuna qiymatlari bilan joriy platforma xodimiga (Telegram — bot orqali, uning 1-kompaniyadagi
     * xodim yozuvi bogʻlagan chatga). SMS/Email — yuborilmaydi (SKIPPED). Natija jurnalga yoziladi.
     */
    Result sendTest(MessageTemplate template, Channel channel, String locale, long accountId) {
        Text text = TenantContext.callPlatform(() -> texts(template)).get(channel);
        if (text == null) {
            throw YuzplusException.badRequest("msgTemplate.channelUnknown", channel.name());
        }
        Result r = switch (channel) {
            case SMS -> new Result(Status.SKIPPED, Reason.NOT_CONNECTED);
            case EMAIL -> new Result(Status.SKIPPED, mailer.configured() ? Reason.NO_RECIPIENT : Reason.NOT_CONFIGURED);
            case TELEGRAM -> telegramTest(template, text, locale, accountId);
        };
        TenantContext.runPlatform(() -> jdbc.sql("""
                        INSERT INTO platform.message_log (template_code, channel, recipient_kind, recipient_id, status, reason, test, created_by)
                        VALUES (:t, :ch, 'ACCOUNT', :a, :s, :reason, true, :a)""")
                .param("t", template.name()).param("ch", channel.name()).param("a", accountId).param("s", r.status().name())
                .param("reason", r.reason() == null ? null : r.reason().name()).update());
        return r;
    }

    private Result telegramTest(MessageTemplate template, Text text, String locale, long accountId) {
        if (!telegram.configured()) {
            return new Result(Status.SKIPPED, Reason.NOT_CONFIGURED);
        }
        Optional<Long> employee = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT employee_id FROM platform.membership WHERE account_id = :a AND company_id = :main AND status = 'ACTIVE'""")
                .param("a", accountId).param("main", Tenant.DEFAULT.companyId()).query(Long.class).optional());
        if (employee.isEmpty()) {
            return new Result(Status.SKIPPED, Reason.NO_RECIPIENT);
        }
        String prefix = switch (locale) {
            case "ru" -> "[Тест] ";
            case "uz-Cyrl" -> "[Синов] ";
            default -> "[Sinov] ";
        };
        String body = prefix + MessageTexts.render(text.in(locale), MessageTemplate.SAMPLE);
        Map<String, String> sample = new HashMap<>(MessageTemplate.SAMPLE);
        sample.put("tolov_havolasi", payLink);
        PlatformTelegram.Button button = buttonOrWarn(text, locale, sample, template, "sinov");
        PlatformTelegram.Outcome o = TenantContext.callAs(Tenant.DEFAULT, () -> newTx.execute(s -> send(employee.get(), body, button)));
        return result(o);
    }

    // ===== jurnal =====

    /** Shablon boʻyicha yuborishlar (yangisi birinchi), ixtiyoriy filtr: holat, kanal. */
    List<MessageLogRow> log(MessageTemplate template, Status status, Channel channel, int limit) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT l.id, l.template_code, l.channel, l.company_id, c.name, l.recipient_kind, ra.login, l.status, l.reason, l.test,
                               l.created_at, ca.login
                        FROM platform.message_log l
                        LEFT JOIN platform.company c ON c.id = l.company_id
                        LEFT JOIN platform.account ra ON l.recipient_kind = 'ACCOUNT' AND ra.id = l.recipient_id
                        LEFT JOIN platform.account ca ON ca.id = l.created_by
                        WHERE l.template_code = :t
                          AND (CAST(:s AS text) IS NULL OR l.status = CAST(:s AS text))
                          AND (CAST(:ch AS text) IS NULL OR l.channel = CAST(:ch AS text))
                        ORDER BY l.id DESC LIMIT :lim""")
                .param("t", template.name()).param("s", status == null ? null : status.name())
                .param("ch", channel == null ? null : channel.name()).param("lim", limit)
                .query((rs, n) -> new MessageLogRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getObject(4, Long.class), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getBoolean(10), instant(rs.getTimestamp(11)),
                        rs.getString(12)))
                .list());
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
