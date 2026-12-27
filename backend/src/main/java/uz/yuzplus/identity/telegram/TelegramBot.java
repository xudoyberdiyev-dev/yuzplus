package uz.yuzplus.identity.telegram;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** V5-5: Telegram Bot API mijoz (sendMessage, editMessageText, answerCallbackQuery). Token berilmagan boʻlsa — hech narsa yuborilmaydi. */
@Component
class TelegramBot {

    private static final Logger log = LoggerFactory.getLogger(TelegramBot.class);

    /**
     * Bot soʻrovi chegaralari (qisqa): yuboruvchi — masalan platforma xabarlari fon oqimi — maʼlumotlar bazasi ulanishi va qulfini bitta
     * qabul qiluvchi uchun koʻpi bilan {@code CONNECT_TIMEOUT + REQUEST_TIMEOUT} ushlab turadi.
     */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final String token;
    private final JsonMapper json;

    /** Bot API token koʻrinishi: {@code <raqamli id>:<maxfiy qism>}. */
    private static final java.util.regex.Pattern TOKEN_FORMAT = java.util.regex.Pattern.compile("^\\d{5,}:[A-Za-z0-9_-]{30,}$");

    TelegramBot(@Value("${yuzplus.telegram.bot-token:}") String token, JsonMapper json) {
        String t = token == null ? "" : token.strip();
        if (!t.isEmpty() && !TOKEN_FORMAT.matcher(t).matches()) {
            log.warn("Telegram bot tokeni notoʻgʻri koʻrinishda — bot oʻchiq. YUZPLUS_TELEGRAM_BOT_TOKEN qiymatini tekshiring.");
            t = "";
        }
        this.token = t;
        this.json = json;
    }

    boolean enabled() {
        return !token.isEmpty();
    }

    /** Xabar yuboradi; muvaffaqiyatli boʻlsa — message_id. */
    Optional<Long> send(long chatId, String text, Object replyMarkup) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        if (replyMarkup != null) {
            body.put("reply_markup", replyMarkup);
        }
        return call("sendMessage", body).map(r -> r.path("result").path("message_id").asLong());
    }

    void edit(long chatId, long messageId, String text) {
        call("editMessageText", Map.of("chat_id", chatId, "message_id", messageId, "text", text));
    }

    void answer(String callbackId, String text) {
        call("answerCallbackQuery", Map.of("callback_query_id", callbackId, "text", text));
    }

    /** Webhook manzilini Telegram'ga roʻyxatdan oʻtkazadi (setWebhook); muvaffaqiyatli boʻlsa — true. */
    boolean setWebhook(String url, String secretToken) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("url", url);
        body.put("secret_token", secretToken);
        body.put("allowed_updates", java.util.List.of("message", "callback_query"));
        return call("setWebhook", body).map(r -> r.path("ok").asBoolean(false)).orElse(false);
    }

    private Optional<JsonNode> call(String method, Map<String, Object> body) {
        if (!enabled()) {
            return Optional.empty();
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/" + method))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            try (HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()) {
                HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (r.statusCode() != 200) {
                    log.warn("Telegram {}: HTTP {}", method, r.statusCode());
                    return Optional.empty();
                }
                return Optional.of(json.readTree(r.body()));
            }
        } catch (IOException | IllegalArgumentException e) {
            // Xato matnida soʻrov manzili (token bilan) boʻlishi mumkin — logga faqat metod va xato turi.
            log.warn("Telegram {}: {}", method, e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return Optional.empty();
    }
}
