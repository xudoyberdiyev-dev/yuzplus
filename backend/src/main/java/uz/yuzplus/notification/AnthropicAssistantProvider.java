package uz.yuzplus.notification;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * YAI: Anthropic Messages API ({@code POST /v1/messages}). Kalit faqat server env’da ({@code YUZPLUS_AI_API_KEY}), brauzerga
 * chiqmaydi va logga yozilmaydi. Asboblar (tools) yoʻq — model faqat matn qaytaradi. Xato/vaqt tugashi — {@link Kind#ERROR}.
 */
final class AnthropicAssistantProvider implements AssistantProvider {

    private static final Logger log = LoggerFactory.getLogger(AnthropicAssistantProvider.class);
    static final String API_VERSION = "2023-06-01";
    static final int MAX_TOKENS = 1000;

    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final JsonMapper json;
    private final HttpClient http;

    AnthropicAssistantProvider(String baseUrl, String apiKey, String model, Duration timeout, JsonMapper json) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.endpoint = URI.create(base + "/v1/messages");
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    /** Soʻrov manzili (test uchun). */
    URI endpoint() {
        return endpoint;
    }

    @Override
    public String source() {
        return "ai";
    }

    @Override
    public Reply ask(Request r) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("max_tokens", MAX_TOKENS);
            // Haiku 5.5: temperature/top_p/top_k yuborilsa — 400. Fikrlash standart yoqiq va `max_tokens` ni yeydi: oʻchiramiz.
            body.put("thinking", Map.of("type", "disabled"));
            body.put("system", AssistantPrompt.system(r));
            body.put("messages", List.of(Map.of("role", "user", "content", AssistantPrompt.user(r))));
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(timeout)
                    .header("content-type", "application/json")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", API_VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.warn("AI yordamchi: HTTP {} {}", resp.statusCode(), reason(resp.body()));
                return Reply.error();
            }
            return parse(json.readTree(resp.body()));
        } catch (IOException | JacksonException e) {
            log.warn("AI yordamchi: {}", e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            // Kutilmagan xato (notoʻgʻri javob shakli va h.k.) — savol «pending» boʻlib qolmasin
            log.warn("AI yordamchi: {}", e.getClass().getSimpleName());
        }
        return Reply.error();
    }

    /** Xizmat bergan xato sababi (turi va qisqa matni) — jurnal uchun, bir qatorda. Kalit va savol matni yozilmaydi. */
    private String reason(String body) {
        try {
            JsonNode e = json.readTree(body).path("error");
            return ProblemReports.cut((e.path("type").asString("") + ": " + e.path("message").asString("")).replaceAll("\\s+", " "), 200);
        } catch (JacksonException ex) {
            return "";
        }
    }

    /** {@code content[]} dagi {@code text} bloklari birlashtiriladi; {@code usage} — token hisobi (xarajat uchun). */
    static Reply parse(JsonNode root) {
        StringBuilder text = new StringBuilder();
        for (JsonNode block : root.path("content")) {
            if ("text".equals(block.path("type").asString(""))) {
                text.append(block.path("text").asString(""));
            }
        }
        int in = root.path("usage").path("input_tokens").asInt(0);
        int out = root.path("usage").path("output_tokens").asInt(0);
        Kind kind = AssistantPrompt.kind(text.toString());
        return new Reply(kind, kind == Kind.ANSWER ? AssistantPrompt.cut(text.toString()) : null, in, out);
    }
}
