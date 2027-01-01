package uz.yuzplus.notification;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
    static final String MANUAL_RU = "assistant/manual.ru.json";

    @Bean
    AssistantManuals assistantManuals(JsonMapper json) {
        AssistantManual uz = new AssistantManual(read(json, MANUAL, true));
        AssistantManual ru = uz.translated(read(json, MANUAL_RU, false));
        log.info("AI yordamchi: qoʻllanma {} ta parcha, ruscha tarjima {} ta", uz.size(), ru.translatedCount(uz));
        return new AssistantManuals(uz, ru);
    }

    /** Parchalar roʻyxati; {@code required=false} — fayl yoʻq boʻlsa boʻsh roʻyxat (tarjima ixtiyoriy). */
    static List<AssistantManual.Entry> read(JsonMapper json, String resource, boolean required) {
        ClassPathResource res = new ClassPathResource(resource);
        if (!required && !res.exists()) {
            return List.of();
        }
        try (InputStream in = res.getInputStream()) {
            JsonNode root = json.readTree(in);
            List<AssistantManual.Entry> entries = new ArrayList<>();
            for (JsonNode e : root.path("entries")) {
                List<String> roles = new ArrayList<>();
                e.path("roles").forEach(r -> roles.add(r.asString("")));
                String path = e.path("path").isString() ? e.path("path").asString("") : null;
                entries.add(new AssistantManual.Entry(e.path("id").asString(""), List.copyOf(roles), e.path("kind").asString(""), path,
                        e.path("title").asString(""), e.path("text").asString("")));
            }
            return entries;
        } catch (IOException e) {
            throw new UncheckedIOException("YAI: " + resource + " oʻqilmadi", e);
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
        // tekshiruv va provayder bir xil (strip qilingan) manzilni oladi — tekshirilgan va ishlatiladigan manzil farq qilmasin
        String url = baseUrl == null ? null : baseUrl.strip();
        if (!allowedBaseUrl(url)) {
            // kalit tashqi (ichki emas) https manzilgagina yuboriladi; notoʻgʻri sozlama — AI oʻchiq, qoʻllanma boʻyicha javob
            log.error("AI yordamchi: YUZPLUS_AI_BASE_URL rad etildi — faqat https va tashqi (ichki/lokal emas) manzil. Soxta javob ishlatiladi");
            return new FakeAssistantProvider();
        }
        log.info("AI yordamchi: Anthropic, model {}", model);
        return new AnthropicAssistantProvider(url, apiKey.strip(), model, Duration.ofMillis(timeoutMs), json);
    }

    /**
     * AI provayder manzili: faqat {@code https}, xost bor, foydalanuvchi qismi (user:parol@) yoʻq; xost {@code localhost} yoki
     * ichki/maxsus IP literal emas (127.*, 10.*, 172.16–31.*, 192.168.*, 169.254.*, 0.0.0.0, 100.64/10, IPv6 ::1, fc00::/7, fe80::/10,
     * IPv4-mapped). API kalit ichki xizmatga (masalan, bulut metadata manziliga) yuborilmasin.
     */
    static boolean allowedBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        URI uri;
        try {
            uri = new URI(baseUrl.strip());
        } catch (URISyntaxException e) {
            return false;
        }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || host.isEmpty() || uri.getRawUserInfo() != null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        if (h.isEmpty() || h.equals("localhost") || h.endsWith(".localhost")) {
            return false;
        }
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        boolean ipv6 = h.indexOf(':') >= 0;
        if (!ipv6 && !h.matches("[0-9.]+") && !h.matches("(.*\\.)?0x[0-9a-f]*(\\..*)?")) {
            return true; // domen nomi (DNS soʻralmaydi)
        }
        if (!ipv6 && !h.matches("(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])){3}")) {
            return false; // 127.1, 2130706433, 0x7f.0.0.1 kabi gʻalati raqamli yozuv
        }
        InetAddress ip;
        try {
            ip = InetAddress.getByName(h); // faqat IP literal — tarmoqqa chiqmaydi
        } catch (java.net.UnknownHostException e) {
            return false;
        }
        return publicAddress(ip);
    }

    private static boolean publicAddress(InetAddress ip) {
        if (ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isAnyLocalAddress() || ip.isMulticastAddress()) {
            return false;
        }
        byte[] b = ip.getAddress();
        if (ip instanceof Inet6Address) {
            if ((b[0] & 0xfe) == 0xfc) {
                return false; // fc00::/7 — unique local
            }
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                mapped &= b[i] == 0;
            }
            if (mapped && (b[10] == (byte) 0xff && b[11] == (byte) 0xff || b[10] == 0 && b[11] == 0)) {
                try {
                    return publicAddress(InetAddress.getByAddress(new byte[] {b[12], b[13], b[14], b[15]}));
                } catch (java.net.UnknownHostException e) {
                    return false;
                }
            }
            return true;
        }
        int a0 = b[0] & 0xff;
        int a1 = b[1] & 0xff;
        return a0 != 0 && !(a0 == 100 && a1 >= 64 && a1 <= 127);
    }
}
