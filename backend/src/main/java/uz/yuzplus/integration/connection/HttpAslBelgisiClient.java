package uz.yuzplus.integration.connection;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * INT-0: {@link AslBelgisiClient} HTTP orqali. Bazaviy manzil konfiguratsiyadan ({@code yuzplus.integration.asl-belgisi.base-url});
 * standart — boʻsh, yaʼni oʻchiq: hech qayerga soʻrov ketmaydi, natija «xizmat sozlanmagan». Timeout bilan — xizmat ishlamasa
 * ERP kutib qolmaydi. Kalit faqat sarlavhada ketadi; logga va xato matniga yozilmaydi.
 */
@Component
class HttpAslBelgisiClient implements AslBelgisiClient {

    static final String CHECK_PATH = "/public/api/v1/party/parties/tin/api-keys/check";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final Logger log = LoggerFactory.getLogger(HttpAslBelgisiClient.class);

    // Rasmiy javob maydonlari INT-1 oldidan PDF bilan solishtiriladi; hozircha keng tarqalgan nomlar
    private static final List<String> TIN_FIELDS = List.of("tin", "partyTin", "inn");
    private static final List<String> EXPIRY_FIELDS = List.of("expireDate", "expiresAt", "expirationDate", "expiredAt", "validTo", "expireAt");

    private final String baseUrl;
    private final String keyHeader;
    private final Duration timeout;
    private final JsonMapper json;
    private final HttpClient http;

    HttpAslBelgisiClient(@Value("${yuzplus.integration.asl-belgisi.base-url:}") String baseUrl,
            @Value("${yuzplus.integration.asl-belgisi.key-header:X-API-KEY}") String keyHeader,
            @Value("${yuzplus.integration.asl-belgisi.timeout-ms:8000}") long timeoutMs, JsonMapper json) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.keyHeader = keyHeader;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public KeyCheck check(String apiKey) {
        if (baseUrl.isEmpty()) {
            throw new ProviderException("integration.providerDisabled", null);
        }
        URI uri;
        try {
            uri = URI.create(baseUrl + CHECK_PATH);
        } catch (IllegalArgumentException e) {
            throw new ProviderException("integration.providerDisabled", "base-url");
        }
        if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) {
            throw new ProviderException("integration.providerDisabled", "scheme");
        }
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header(keyHeader, apiKey).header("Accept", "application/json").GET().build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            log.warn("Asl Belgisi: kalit tekshiruvi vaqti tugadi ({} ms)", timeout.toMillis());
            throw new ProviderException("integration.providerTimeout", null);
        } catch (IOException e) {
            log.warn("Asl Belgisi: xizmatga ulanib boʻlmadi: {}", e.getClass().getSimpleName());
            throw new ProviderException("integration.providerUnavailable", null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException("integration.providerUnavailable", null);
        }
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new ProviderException("integration.keyRejected", String.valueOf(status));
        }
        if (status == 429) {
            throw new ProviderException("integration.providerLimit", null);
        }
        if (status < 200 || status >= 300) {
            log.warn("Asl Belgisi: kalit tekshiruvi HTTP {}", status);
            throw new ProviderException("integration.providerError", String.valueOf(status));
        }
        return parse(response.body());
    }

    KeyCheck parse(String body) {
        JsonNode root;
        try {
            root = json.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (RuntimeException e) {
            throw new ProviderException("integration.providerError", "json");
        }
        JsonNode node = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
        for (String f : List.of("valid", "isValid", "active")) {
            if (node.has(f) && node.get(f).isBoolean() && !node.get(f).booleanValue()) {
                throw new ProviderException("integration.keyRejected", f);
            }
        }
        Optional<String> tin = TIN_FIELDS.stream().filter(node::has).map(f -> node.get(f).asString()).filter(s -> !s.isBlank())
                .map(String::trim).findFirst();
        Optional<Instant> expires = EXPIRY_FIELDS.stream().filter(node::has).map(f -> node.get(f).asString())
                .map(HttpAslBelgisiClient::instant).flatMap(Optional::stream).findFirst();
        return new KeyCheck(tin, expires);
    }

    static Optional<Instant> instant(String v) {
        if (v == null || v.isBlank()) {
            return Optional.empty();
        }
        String s = v.trim();
        try {
            return Optional.of(OffsetDateTime.parse(s).toInstant());
        } catch (DateTimeParseException ignored) {
            // keyingi shakl
        }
        try {
            return Optional.of(LocalDateTime.parse(s).atZone(TASHKENT).toInstant());
        } catch (DateTimeParseException ignored) {
            // keyingi shakl
        }
        try {
            return Optional.of(LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s).atStartOfDay(TASHKENT).toInstant());
        } catch (DateTimeParseException ignored) {
            return Optional.empty();
        }
    }
}
