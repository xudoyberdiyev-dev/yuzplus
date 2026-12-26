package uz.yuzplus.notification;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** YAI: qoʻllanma indeksi va provayder tanlovi. Kalit boʻsh — soxta provayder (tarmoqsiz). */
@Configuration
class AssistantConfig {

    private static final Logger log = LoggerFactory.getLogger(AssistantConfig.class);
    static final String MANUAL = "assistant/manual.json";

    @Bean
    AssistantManual assistantManual(JsonMapper json) {
        try (InputStream in = new ClassPathResource(MANUAL).getInputStream()) {
            JsonNode root = json.readTree(in);
            List<AssistantManual.Entry> entries = new ArrayList<>();
            for (JsonNode e : root.path("entries")) {
                List<String> roles = new ArrayList<>();
                e.path("roles").forEach(r -> roles.add(r.asString("")));
                String path = e.path("path").isString() ? e.path("path").asString("") : null;
                entries.add(new AssistantManual.Entry(e.path("id").asString(""), List.copyOf(roles), e.path("kind").asString(""), path,
                        e.path("title").asString(""), e.path("text").asString("")));
            }
            return new AssistantManual(entries);
        } catch (IOException e) {
            throw new UncheckedIOException("YAI: " + MANUAL + " oʻqilmadi", e);
        }
    }

    @Bean
    AssistantProvider assistantProvider(@Value("${yuzplus.assistant.api-key:}") String apiKey,
            @Value("${yuzplus.assistant.base-url:https://api.anthropic.com}") String baseUrl,
            @Value("${yuzplus.assistant.model:claude-haiku-5-5}") String model,
            @Value("${yuzplus.assistant.timeout-ms:20000}") long timeoutMs, JsonMapper json) {
        if (apiKey == null || apiKey.isBlank()) {
            log.info("AI yordamchi: kalit yoʻq — qoʻllanma boʻyicha soxta javob");
            return new FakeAssistantProvider();
        }
        log.info("AI yordamchi: Anthropic, model {}", model);
        return new AnthropicAssistantProvider(baseUrl, apiKey.strip(), model, Duration.ofMillis(timeoutMs), json);
    }
}
