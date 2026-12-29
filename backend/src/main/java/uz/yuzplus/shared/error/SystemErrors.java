package uz.yuzplus.shared.error;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * P4: ushlanmagan server xatolari (5xx) jurnali — «Tizim holati» (Sozlamalar → Xavfsizlik) va kunlik Telegram xulosasi.
 * Faqat texnik maʼlumot: metod, yoʻl (soʻrov parametrlarisiz), istisno turi, xavfsiz qisqa tavsif (XV-12 — xom matn emas). Yozish hech qachon asosiy javobni buzmaydi.
 */
@Component
public class SystemErrors {

    private static final Logger log = LoggerFactory.getLogger(SystemErrors.class);
    static final int KEEP_DAYS = 30;

    public record SystemErrorRow(Instant occurredAt, String method, String path, String exception, String message) {}

    public record SystemErrorGroup(String exception, String path, long count) {}

    public record SystemErrorStatus(Instant startedAt, long last24h, long last7d, List<SystemErrorGroup> top24h, List<SystemErrorRow> recent) {}

    private final JdbcClient jdbc;
    private final String botToken;
    private final String chatId;
    private final Instant startedAt = Instant.now();

    private final Tenants tenants;

    SystemErrors(Tenants tenants, JdbcClient jdbc, @Value("${yuzplus.telegram.bot-token:}") String botToken,
            @Value("${yuzplus.telegram.chat-id:}") String chatId) {
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.botToken = botToken;
        this.chatId = chatId;
    }

    /**
     * NQ: boshqa modullar uchun — tizim Telegram chatiga qisqa xabar (token/chat berilmagan bo'lsa — hech narsa qilinmaydi).
     * Shaxsiy maʼlumot (mijoz nomi, telefon) yuborilmaydi — faqat hujjat raqamlari va sonlar. Qaytaradi: yuborishga urinildimi.
     */
    public boolean telegram(String text) {
        if (botToken.isBlank() || chatId.isBlank()) {
            return false;
        }
        send(text);
        return true;
    }

    /** TK-14: rasmli xabar natijasi. */
    public enum TelegramDelivery { SENT, NOT_CONFIGURED, FAILED }

    /** TK-14: Telegram matn izohi (caption) chegarasi — Bot API. */
    public static final int CAPTION_MAX = 1024;

    /**
     * TK-14: tizim Telegram chatiga (faqat egasi) rasm + izoh ({@code sendPhoto}, multipart). Izoh oddiy matn —
     * {@code parse_mode} berilmaydi, shuning uchun HTML/Markdown injeksiyasi imkonsiz; {@value #CAPTION_MAX} belgidan uzuni kesiladi.
     * Token/chat berilmagan boʻlsa — hech narsa yuborilmaydi ({@link TelegramDelivery#NOT_CONFIGURED}).
     */
    public TelegramDelivery telegramPhoto(byte[] image, String contentType, String caption) {
        if (botToken.isBlank() || chatId.isBlank()) {
            return TelegramDelivery.NOT_CONFIGURED;
        }
        String boundary = "yuzplus" + java.util.UUID.randomUUID().toString().replace("-", "");
        String text = caption == null ? "" : caption.length() <= CAPTION_MAX ? caption : caption.substring(0, CAPTION_MAX - 1) + "…";
        byte[] body = photoBody(boundary, chatId, text, image, contentType);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + botToken + "/sendPhoto"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                HttpResponse<Void> r = client.send(request, HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() != 200) {
                    log.warn("Telegram rasmi yuborilmadi: HTTP {}", r.statusCode());
                    return TelegramDelivery.FAILED;
                }
                return TelegramDelivery.SENT;
            }
        } catch (java.io.IOException e) {
            log.warn("Telegram rasmi yuborilmadi: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return TelegramDelivery.FAILED;
    }

    /** sendPhoto multipart tanasi: chat_id, caption (UTF-8 matn) va photo (PNG/JPEG). */
    static byte[] photoBody(String boundary, String chatId, String caption, byte[] image, String contentType) {
        String ext = "image/png".equals(contentType) ? "png" : "jpg";
        var body = new java.io.ByteArrayOutputStream(image.length + 2048);
        body.writeBytes(part(boundary, "chat_id", chatId));
        body.writeBytes(part(boundary, "caption", caption));
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"muammo." + ext
                + "\"\r\nContent-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(image);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return body.toByteArray();
    }

    private static byte[] part(String boundary, String name, String value) {
        return ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n"
                + value + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    /** Kontekstsiz (kirishsiz) HTTP soʻrov xatolari chegarasi — jurnal va monitoringni toʻldirib boʻlmasin. */
    private final ContextlessErrorLimit contextless = new ContextlessErrorLimit(ContextlessErrorLimit.DEFAULT_MAX);

    /**
     * Ushlanmagan xatoni yozadi.
     *
     * <p><b>Shart: tranzaksiya ichidan chaqirilmaydi</b> — oʻz ulanishi bilan (avtokommit) yozadi; chaqiruvchi tranzaksiyasi
     * bu paytda allaqachon bekor qilingan boʻladi (xato ishlovchisi, rejali vazifa oʻrami).
     *
     * <p>Joriy kompaniya konteksti boʻlsa — oʻsha kompaniya jurnaliga, cheklovsiz. Kontekst yoʻq yoki {@link Tenant#NONE} boʻlsa
     * (kirishsiz soʻrovdagi 5xx, rejali vazifa xatosi — qatʼiy rejimda kontekstsiz soʻrov boʻsh sxemaga tushib yiqiladi) —
     * 1-kompaniya jurnaliga ({@link Tenant#DEFAULT}; 2.01 dan texnik kompaniya, u yerda mijoz maʼlumoti yoʻq). Kontekstsiz HTTP
     * xatolari chegaralanadi ({@link ContextlessErrorLimit}: daqiqada koʻpi bilan 30 ta,
     * bir xil metod + yoʻl + istisno takrori daqiqada bitta yozuv); rejali vazifa ({@code SCHEDULED}) xatolari cheklanmaydi.
     * Yozuvda faqat texnik maʼlumot ({@link #safeMessage}) — boshqa kompaniya maʼlumoti tushmaydi; monitoring ({@code HealthAlerts})
     * uni sanaydi.
     */
    public void record(String method, String path, Throwable e) {
        String m = cut(method == null ? "?" : method, 10);
        String p = cut(path == null ? "?" : path, 300);
        String type = cut(e.getClass().getName(), 200);
        var current = TenantContext.current().filter(t -> !Tenant.NONE.equals(t));
        if (current.isEmpty() && !"SCHEDULED".equals(m) && !admitContextless(m, p, type)) {
            return;
        }
        Tenant target = current.orElse(Tenant.DEFAULT);
        try {
            TenantContext.runAs(target, () -> jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES (:m, :p, :e, :msg)")
                    .param("m", m)
                    .param("p", p)
                    .param("e", type)
                    .param("msg", cut(safeMessage(e), 500))
                    .update());
        } catch (RuntimeException ex) {
            log.warn("Server xatosini jurnalga yozib bo'lmadi ({}): {}", ex.getClass().getSimpleName(), ex.getMessage());
        }
    }

    private boolean admitContextless(String method, String path, String exception) {
        ContextlessErrorLimit.Decision d = contextless.admit(method, path, exception, System.currentTimeMillis());
        if (d.droppedBefore() > 0) {
            log.warn("Kontekstsiz server xatolari: oldingi daqiqada {} ta yozuv jurnalga yozilmadi (chegara yoki takror)", d.droppedBefore());
        }
        if (d.firstDrop()) {
            log.warn("Kontekstsiz server xatolari chegarasi: shu daqiqadagi takror/ortiqcha yozuvlar jurnalga yozilmaydi");
        }
        return d.record();
    }

    /** Test uchun: kontekstsiz yozuvlar oynasini boshidan boshlash. */
    void resetContextlessLimit() {
        contextless.reset();
    }

    private static final Pattern CONSTRAINT = Pattern.compile("constraint \"([A-Za-z0-9_]{1,63})\"");

    /**
     * XV-12: xom xato matni saqlanmaydi (baza xatolarida SQL boʻlagi va kalit qiymatlari — STIR, telefon — boʻlishi mumkin).
     * Faqat texnik belgilar: ildiz istisno turi, SQLState, cheklov nomi va kodimizdagi birinchi joy (klass.metod:qator).
     */
    static String safeMessage(Throwable e) {
        Throwable root = e;
        String sqlState = null;
        String constraint = null;
        Throwable t = e;
        for (int depth = 0; t != null && depth < 20; depth++, t = t.getCause() == t ? null : t.getCause()) {
            root = t;
            if (t instanceof SQLException sql && sqlState == null) {
                sqlState = sql.getSQLState();
            }
            if (constraint == null && t.getMessage() != null) {
                Matcher m = CONSTRAINT.matcher(t.getMessage());
                if (m.find()) {
                    constraint = m.group(1);
                }
            }
        }
        StringBuilder sb = new StringBuilder(root.getClass().getName());
        if (sqlState != null) {
            sb.append(" · SQLState ").append(sqlState);
        }
        if (constraint != null) {
            sb.append(" · constraint ").append(constraint);
        }
        for (StackTraceElement f : e.getStackTrace()) {
            if (f.getClassName().startsWith("uz.yuzplus.")) {
                sb.append(" · at ").append(f.getClassName(), "uz.yuzplus.".length(), f.getClassName().length())
                        .append('.').append(f.getMethodName()).append(':').append(f.getLineNumber());
                break;
            }
        }
        return sb.toString();
    }

    public SystemErrorStatus status() {
        long day = count("24 hours");
        long week = count("7 days");
        List<SystemErrorGroup> top = jdbc.sql("""
                SELECT exception, path, count(*) AS n FROM system_error WHERE occurred_at > now() - interval '24 hours'
                GROUP BY exception, path ORDER BY n DESC, max(occurred_at) DESC LIMIT 5""")
                .query((rs, n) -> new SystemErrorGroup(rs.getString("exception"), rs.getString("path"), rs.getLong("n")))
                .list();
        List<SystemErrorRow> recent = jdbc.sql("SELECT occurred_at, method, path, exception, message FROM system_error ORDER BY occurred_at DESC, id DESC LIMIT 20")
                .query((rs, n) -> new SystemErrorRow(rs.getTimestamp("occurred_at").toInstant(), rs.getString("method"), rs.getString("path"),
                        rs.getString("exception"), rs.getString("message")))
                .list();
        return new SystemErrorStatus(startedAt, day, week, top, recent);
    }

    private long count(String interval) {
        return jdbc.sql("SELECT count(*) FROM system_error WHERE occurred_at > now() - CAST(:i AS interval)")
                .param("i", interval)
                .query(Long.class)
                .single();
    }

    /** Har kuni 08:10 (Toshkent): oxirgi 24 soatda xato bo'lsa — Telegram'ga xulosa (soni va turlari, shaxsiy maʼlumotsiz); eskilarini tozalash. */
    @Scheduled(cron = "0 10 8 * * *", zone = "Asia/Tashkent")
    void dailySummary() {
        tenants.forEachActive("SystemErrors.dailySummary", this::sendDailySummary);
    }

    private void sendDailySummary() {
        jdbc.sql("DELETE FROM system_error WHERE occurred_at < now() - make_interval(days => :d)").param("d", KEEP_DAYS).update();
        if (botToken.isBlank() || chatId.isBlank()) {
            return;
        }
        SystemErrorStatus s = status();
        if (s.last24h() == 0) {
            return;
        }
        send(summaryText(s));
    }

    static String summaryText(SystemErrorStatus s) {
        StringBuilder text = new StringBuilder("⚠️ 100+: oxirgi 24 soatda ").append(s.last24h()).append(" ta server xatosi (7 kunda ")
                .append(s.last7d()).append(").");
        for (SystemErrorGroup g : s.top24h()) {
            String type = g.exception().substring(g.exception().lastIndexOf('.') + 1);
            text.append("\n• ").append(g.count()).append(" × ").append(type).append(" — ").append(g.path().replaceAll("/\\d+", "/{id}"));
        }
        text.append("\nTafsilot: Sozlamalar → Xavfsizlik → Tizim holati.");
        return text.toString();
    }

    private void send(String text) {
        try {
            String body = "chat_id=" + URLEncoder.encode(chatId, StandardCharsets.UTF_8) + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + botToken + "/sendMessage"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                HttpResponse<Void> r = client.send(request, HttpResponse.BodyHandlers.discarding());
                if (r.statusCode() != 200) {
                    log.warn("Telegram xulosasi yuborilmadi: HTTP {}", r.statusCode());
                }
            }
        } catch (java.io.IOException e) {
            log.warn("Telegram xulosasi yuborilmadi: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
