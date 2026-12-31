package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.net.URI;
import java.net.URISyntaxException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
 * <p>Yuborish (SA4-2 kichik) — fonda: hodisa {@link #on} da billing tranzaksiyasi bilan birga {@code platform.message_outbox} ga (P17) yoziladi,
 * tranzaksiya yakunlangach xotiradagi navbatga qoʻyiladi va alohida oqimda (bir vaqtda {@value #WORKERS} tadan koʻp emas — ulanishlar havzasi
 * soʻrovlarga yetsin) bajariladi; soʻrov oqimi Telegram javobini kutmaydi. Jurnal yozuvi va navbat qatorini oʻchirish — bitta tranzaksiyada.
 * Navbat toʻlsa, dastur toʻxtasa yoki yuborish xato bilan tugasa — qator qoladi va {@link #retryDue} uni keyinroq (koʻpi bilan
 * {@value #MAX_ATTEMPTS} marta) qayta yuboradi; takror yuborishdan {@code event_key} boʻyicha jurnal tekshiruvi himoya qiladi.
 *
 * <p>Kompaniya maʼlumoti (direktorlar, Telegram) har safar alohida yangi tranzaksiyada oʻqiladi — {@code TenantDataSource} ulanishni olishda
 * sxemani tanlaydi, shuning uchun platforma ulanishi orqali kompaniya jadvallariga murojaat qilinmaydi.
 */
@Component
class PlatformMessages implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(PlatformMessages.class);

    /** Avtomatik xabar hodisasi; {@code values} — shablon oʻzgaruvchilari (kompaniya nomi va toʻlov havolasi shu yerda qoʻshiladi). */
    record AutoMessage(MessageTemplate template, long companyId, String eventKey, Map<String, String> values, Recipient recipient) {

        AutoMessage(MessageTemplate template, long companyId, String eventKey, Map<String, String> values) {
            this(template, companyId, eventKey, values, null);
        }
    }

    /**
     * SA5-1: aniq qabul qiluvchi — {@code companyId} kompaniyasidagi xodim (murojaatchi; SLA ogohlantirishida — 1-kompaniyadagi platforma
     * xodimi). {@code null} — kompaniya direktorlari (SA4-2).
     */
    record Recipient(long companyId, long employeeId) {}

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
         * Havola sxemasiz boʻlsa (masalan «100plus.uz») — https:// qoʻshiladi; yakuniy havola {@link Links#url} bilan tekshiriladi.
         */
        PlatformTelegram.Button button(String locale, Map<String, String> values, Links links) {
            if (button == null) {
                return null;
            }
            return links.url(button.url(), values)
                    .map(url -> new PlatformTelegram.Button(MessageTexts.render(pick(locale, button.latn(), button.cyrl(), button.ru()), values), url))
                    .orElse(null);
        }
    }

    /** Tugma havolasida ishlatish mumkin boʻlgan oʻzgaruvchilar — avtomatik yuborishda qiymati beriladiganlari (hozircha faqat toʻlov havolasi). */
    static final Set<String> LINK_VARIABLES = Set.of("tolov_havolasi");

    /** Sayt domeni: tugma havolasi shu domen, uning subdomenlari yoki dastur manzili ({@code yuzplus.telegram.app-url}) xostiga boʻladi. */
    static final String SITE_HOST = "100plus.uz";

    /**
     * Saqlanadigan tugma havolasi: {@code https://…} yoki havola boshida {@code {…_havolasi}} oʻzgaruvchisi, undan keyin — hech narsa yoki
     * {@code /}, {@code ?}, {@code #} bilan boshlanadigan qism; boshqa joyda oʻzgaruvchi, jingalak qavs va boʻsh joy yoʻq.
     */
    static final Pattern BUTTON_URL = Pattern.compile("https://[^\\s{}]+|\\{([a-z_]+_havolasi)}([/?#][^\\s{}]*)?");

    /** Xost — faqat ASCII (kichik harf, raqam, chiziqcha, nuqta bilan ajratilgan qismlar). */
    private static final Pattern ASCII_HOST = Pattern.compile("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*");

    /**
     * Tugma havolasi qoidasi: toʻlov havolasining haqiqiy qiymati va ruxsat etilgan xostlar ({@link #SITE_HOST}, uning subdomenlari va dastur
     * manzili xosti). Saqlashda ham, yuborishda ham shu bitta qoida ishlatiladi.
     */
    record Links(String payLink, String appHost) {

        static Links of(String appUrl) {
            String url = appUrl == null ? "" : appUrl.strip().replaceAll("/+$", "");
            // onlayn toʻlov (Click/Payme/Uzum) hali ulanmagan — havola dastur manzili (egasi: SA3, shartnoma)
            return new Links(url.isEmpty() ? SITE_HOST : url, hostOf(url));
        }

        private static String hostOf(String url) {
            if (url.isEmpty()) {
                return "";
            }
            try {
                String host = new URI(url.contains("://") ? url : "https://" + url).getHost();
                return host == null ? "" : host.toLowerCase(Locale.ROOT);
            } catch (URISyntaxException e) {
                return "";
            }
        }

        /** Avtomatik yuborishda havola oʻzgaruvchilari qiymati. */
        Map<String, String> values() {
            return Map.of("tolov_havolasi", payLink);
        }

        /** Ruxsat etilgan xostlar («*.» — subdomenlari); ekranda havolani oldindan tekshirish uchun. */
        List<String> hosts() {
            return appHost.isEmpty() || siteHost(appHost) ? List.of(SITE_HOST, "*." + SITE_HOST) : List.of(SITE_HOST, "*." + SITE_HOST, appHost);
        }

        boolean hostAllowed(String host) {
            return siteHost(host) || !appHost.isEmpty() && host.equals(appHost);
        }

        private static boolean siteHost(String host) {
            return host.equals(SITE_HOST) || host.endsWith("." + SITE_HOST);
        }

        /** Saqlashda: havola haqiqiy qiymatlar bilan yaroqli boʻlishi kerak. */
        boolean storable(String template) {
            return url(template, values()).isPresent();
        }

        /**
         * Yakuniy tugma havolasi: shablon {@link #BUTTON_URL} ga mos, oʻzgaruvchi — {@link #LINK_VARIABLES} dan; oʻrniga qoʻyilgandan keyin
         * (sxemasiz boʻlsa https:// bilan) — faqat {@code https}, ASCII xost ruxsat etilganlardan, foydalanuvchi qismi va boʻsh joy yoʻq; aks
         * holda boʻsh.
         */
        Optional<String> url(String template, Map<String, String> values) {
            if (template == null) {
                return Optional.empty();
            }
            String tpl = template.strip();
            Matcher m = BUTTON_URL.matcher(tpl);
            if (!m.matches() || m.group(1) != null && !LINK_VARIABLES.contains(m.group(1))) {
                return Optional.empty();
            }
            String url = MessageTexts.render(tpl, values).strip();
            if (url.isEmpty() || url.indexOf('{') >= 0 || url.indexOf('}') >= 0
                    || url.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c))) {
                return Optional.empty();
            }
            if (url.indexOf(':') < 0) {
                url = "https://" + url;
            }
            try {
                URI uri = new URI(url);
                String host = uri.getHost();
                if (!"https".equals(uri.getScheme()) || host == null || uri.getRawUserInfo() != null) {
                    return Optional.empty();
                }
                String h = host.toLowerCase(Locale.ROOT);
                if (!ASCII_HOST.matcher(h).matches() || !hostAllowed(h)) {
                    return Optional.empty();
                }
            } catch (URISyntaxException e) {
                return Optional.empty();
            }
            return Optional.of(url);
        }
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

    /** Navbatdagi (hali boshlanmagan) xabarlar chegarasi; toʻlsa yangi xabar xotiradagi navbatga qoʻyilmaydi — {@link #retryDue} yuboradi. */
    static final int QUEUE = 1000;

    /** Bir hodisani yuborishga urinishlar chegarasi (xato bilan tugaganlari); oshsa qator navbat jadvalida qoladi va logga yoziladi. */
    static final int MAX_ATTEMPTS = 6;

    /** Navbat jadvalidagi yangi qator shuncha daqiqadan keyin qayta yuborishga tushadi (oddiy holatda fon oqimi undan oldin yuboradi). */
    static final int RETRY_AFTER_MINUTES = 2;

    /** Bir {@link #retryDue} chaqiruvida koʻpi bilan shuncha hodisa olinadi. */
    static final int RETRY_BATCH = 50;

    private final JdbcClient jdbc;
    private final TransactionTemplate newTx;
    private final PlatformMailer mailer;
    private final PlatformTelegram telegram;
    private final boolean autoSend;
    private final Links links;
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
        this.links = Links.of(appUrl);
    }

    boolean autoSend() {
        return autoSend;
    }

    /** Tugma havolasi qoidasi (haqiqiy toʻlov havolasi va ruxsat etilgan xostlar). */
    Links links() {
        return links;
    }

    // ===== avtomatik =====

    /**
     * Hodisani navbat jadvaliga nashr qiluvchi tranzaksiyasida yozadi (bekor qilinsa — xabar ham yoʻq) va tranzaksiya yakunlangach
     * (tranzaksiyasiz nashr — darhol) fon navbatiga qoʻyadi: Telegram sekinligi yoki xatosi billing soʻrovini/vazifasini ushlab turmaydi va
     * yiqitmaydi. Nashr qiluvchilar — platforma kontekstida (billing).
     */
    @EventListener
    public void on(AutoMessage event) {
        if (!autoSend) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.isSynchronizationActive()) {
            save(event);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(event);
                }
            });
        } else {
            TenantContext.runPlatform(() -> save(event));
            submit(event);
        }
    }

    private void save(AutoMessage e) {
        jdbc.sql("""
                        INSERT INTO platform.message_outbox (event_key, template_code, company_id, vals, next_attempt_at,
                                                             recipient_company_id, recipient_employee_id)
                        VALUES (:k, :t, :c, CAST(:v AS jsonb), now() + make_interval(mins => :m), :rc, :re) ON CONFLICT (event_key) DO NOTHING""")
                .param("k", e.eventKey()).param("t", e.template().name()).param("c", e.companyId()).param("v", PlatformAdmins.json(e.values()))
                .param("rc", e.recipient() == null ? null : e.recipient().companyId())
                .param("re", e.recipient() == null ? null : e.recipient().employeeId())
                .param("m", RETRY_AFTER_MINUTES).update();
    }

    /** Xotiradagi navbatga; qoʻyilmasa — qator navbat jadvalida qoladi ({@link #retryDue}). Qoʻyildimi — {@code true}. */
    private boolean submit(AutoMessage event) {
        try {
            pool.execute(() -> deliverQuietly(event));
            return true;
        } catch (RejectedExecutionException e) {
            log.warn("Platforma xabari {} ({}): navbatga qoʻyilmadi — {}; keyinroq qayta yuboriladi", event.template(), event.eventKey(),
                    pool.isShutdown() ? "dastur toʻxtamoqda" : "navbat toʻla (" + QUEUE + ")");
            return false;
        }
    }

    private void deliverQuietly(AutoMessage event) {
        try {
            deliver(event);
        } catch (RuntimeException e) {
            // logda faqat shablon, hodisa kaliti (ichki id) va xato turi — matn, telefon, chat yozilmaydi
            log.warn("Platforma xabari {} ({}): yuborilmadi ({}) — keyinroq qayta uriniladi", event.template(), event.eventKey(),
                    e.getClass().getSimpleName());
            postpone(event);
        }
    }

    /** Xato bilan tugagan urinish: hisoblagich +1, keyingi urinish — kechroq (urinish soni × 5 daqiqa). */
    private void postpone(AutoMessage event) {
        try {
            Optional<Integer> attempts = TenantContext.callPlatform(() -> jdbc.sql("""
                            UPDATE platform.message_outbox
                            SET attempts = attempts + 1, next_attempt_at = now() + make_interval(mins => 5 * (attempts + 1))
                            WHERE event_key = :k RETURNING attempts""")
                    .param("k", event.eventKey()).query(Integer.class).optional());
            if (attempts.isPresent() && attempts.get() >= MAX_ATTEMPTS) {
                log.warn("Platforma xabari {} ({}): {} ta urinish muvaffaqiyatsiz — qayta yuborilmaydi", event.template(), event.eventKey(),
                        attempts.get());
            }
        } catch (RuntimeException e) {
            log.warn("Platforma xabari {} ({}): urinish hisoblanmadi ({})", event.template(), event.eventKey(), e.getClass().getSimpleName());
        }
    }

    /**
     * Navbat jadvalidagi muddati kelgan hodisalarni qayta yuboradi: xotiradagi navbatga sigʻmagan, dastur toʻxtaganda yuborilmay qolgan yoki
     * xato bilan tugaganlari. Olingan qator keyingi urinishgacha surib qoʻyiladi (ikki marta navbatga tushmasin; tushsa ham jurnal tekshiruvi
     * takror yuborishga yoʻl qoʻymaydi). Qoʻyilgan hodisalar soni qaytariladi.
     */
    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    void retryScheduled() {
        try {
            retryDue();
        } catch (RuntimeException e) {
            log.warn("Platforma xabarlari: qayta yuborish navbati oʻqilmadi ({})", e.getClass().getSimpleName());
        }
    }

    int retryDue() {
        if (!autoSend) {
            return 0;
        }
        record Due(String key, String template, long companyId, Recipient recipient) {}
        List<Due> due = TenantContext.callPlatform(() -> jdbc.sql("""
                        UPDATE platform.message_outbox SET next_attempt_at = now() + make_interval(mins => 5)
                        WHERE event_key IN (SELECT event_key FROM platform.message_outbox
                                            WHERE next_attempt_at <= now() AND attempts < :max
                                            ORDER BY next_attempt_at LIMIT :n FOR UPDATE SKIP LOCKED)
                        RETURNING event_key, template_code, company_id, recipient_company_id, recipient_employee_id""")
                .param("max", MAX_ATTEMPTS).param("n", RETRY_BATCH)
                .query((rs, n) -> new Due(rs.getString(1), rs.getString(2), rs.getLong(3),
                        rs.getObject(4) == null ? null : new Recipient(rs.getLong(4), rs.getLong(5)))).list());
        int submitted = 0;
        for (Due d : due) {
            MessageTemplate template;
            try {
                template = MessageTemplate.valueOf(d.template());
            } catch (IllegalArgumentException e) {
                continue;
            }
            Map<String, String> values = new HashMap<>();
            for (String[] kv : TenantContext.callPlatform(() -> jdbc.sql("""
                            SELECT e.key, coalesce(e.value, '') FROM platform.message_outbox o, jsonb_each_text(o.vals) e WHERE o.event_key = :k""")
                    .param("k", d.key()).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).list())) {
                values.put(kv[0], kv[1]);
            }
            if (!submit(new AutoMessage(template, d.companyId(), d.key(), Map.copyOf(values), d.recipient()))) {
                break;
            }
            submitted++;
        }
        return submitted;
    }

    @Override
    public void destroy() throws InterruptedException {
        pool.shutdown();
        if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
            int dropped = pool.shutdownNow().size();
            log.warn("Platforma xabarlari: dastur toʻxtamoqda — navbatdagi {} ta xabar keyingi ishga tushishda yuboriladi", dropped);
        }
    }

    /**
     * Bitta hodisa, bitta platforma tranzaksiyasi: maslahat qulfi, navbat qatorini oʻchirish, jurnal tekshiruvi (takroriy — qayta yuborilmaydi),
     * har yoqilgan kanal boʻyicha jurnal yozuvi. Istisno boʻlsa — hammasi bekor, qator navbatda qoladi.
     */
    void deliver(AutoMessage e) {
        TenantContext.runPlatform(() -> newTx.executeWithoutResult(st -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", e.eventKey()).query((rs, n) -> 1).list();
            jdbc.sql("DELETE FROM platform.message_outbox WHERE event_key = :k").param("k", e.eventKey()).update();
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
            links.values().forEach(values::putIfAbsent);
            for (Map.Entry<Channel, Text> x : texts(e.template()).entrySet()) {
                if (!x.getValue().enabled()) {
                    continue;
                }
                switch (x.getKey()) {
                    case SMS -> insert(e, Channel.SMS, "COMPANY", null, new Result(Status.SKIPPED, Reason.NOT_CONNECTED));
                    case EMAIL -> insert(e, Channel.EMAIL, "COMPANY", null,
                            new Result(Status.SKIPPED, mailer.configured() ? Reason.NO_RECIPIENT : Reason.NOT_CONFIGURED));
                    case TELEGRAM -> {
                        if (e.recipient() == null) {
                            telegramToDirectors(e, x.getValue(), values);
                        } else {
                            telegramToRecipient(e, x.getValue(), values);
                        }
                    }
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
        PlatformTelegram.Button button = buttonOrWarn(text, d.locale(), values, links, e.template(), e.eventKey());
        for (long id : d.ids()) {
            // har qabul qiluvchi alohida: bittasidagi xato boshqalariga yuborilganini (jurnal yozuvini) bekor qilmaydi
            Result r;
            try {
                r = result(TenantContext.callAs(tenant, () -> newTx.execute(s -> send(id, body, button))));
            } catch (RuntimeException x) {
                log.warn("Platforma xabari {} ({}): xodim {} — yuborishda xato ({})", e.template(), e.eventKey(), id, x.getClass().getSimpleName());
                r = new Result(Status.FAILED, Reason.SEND_ERROR);
            }
            insert(e, Channel.TELEGRAM, "EMPLOYEE", id, r);
        }
    }

    /** SA5-1: bitta aniq xodimga (murojaatchi yoki platforma xodimi), uning kompaniyasi tilida. */
    private void telegramToRecipient(AutoMessage e, Text text, Map<String, String> values) {
        if (!telegram.configured()) {
            insert(e, Channel.TELEGRAM, "EMPLOYEE", e.recipient().employeeId(), new Result(Status.SKIPPED, Reason.NOT_CONFIGURED));
            return;
        }
        long to = e.recipient().employeeId();
        Tenant tenant = new Tenant(e.recipient().companyId(), Tenant.schemaFor(e.recipient().companyId()));
        String locale = TenantContext.callAs(tenant, () -> newTx.execute(s -> jdbc.sql("SELECT default_locale FROM company ORDER BY id LIMIT 1")
                .query(String.class).optional().orElse("uz-Latn")));
        String body = MessageTexts.render(text.in(locale == null ? "uz-Latn" : locale), values);
        PlatformTelegram.Button button = buttonOrWarn(text, locale == null ? "uz-Latn" : locale, values, links, e.template(), e.eventKey());
        Result r;
        try {
            r = result(TenantContext.callAs(tenant, () -> newTx.execute(s -> send(to, body, button))));
        } catch (RuntimeException x) {
            log.warn("Platforma xabari {} ({}): xodim {} — yuborishda xato ({})", e.template(), e.eventKey(), to, x.getClass().getSimpleName());
            r = new Result(Status.FAILED, Reason.SEND_ERROR);
        }
        insert(e, Channel.TELEGRAM, "EMPLOYEE", to, r);
    }

    /** Tugma; havola yaroqsiz boʻlsa — tugmasiz va log (faqat shablon va hodisa kaliti — havola va shaxsiy maʼlumot yozilmaydi). */
    private static PlatformTelegram.Button buttonOrWarn(Text text, String locale, Map<String, String> values, Links links,
            MessageTemplate template, String eventKey) {
        PlatformTelegram.Button button = text.button(locale, values, links);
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
        sample.putAll(links.values());
        PlatformTelegram.Button button = buttonOrWarn(text, locale, sample, links, template, "sinov");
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
