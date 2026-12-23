package uz.yuzplus.integration.connection;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    static final String CODES_PATH = "/public/api/cod/public/codes";
    static final int MAX_BODY = 64 * 1024;
    /** 1 000 kod × ~1 KB — javob 4 MB dan oshsa xato (xotira toʻlmasin). */
    static final int MAX_CODES_BODY = 4 * 1024 * 1024;
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final Logger log = LoggerFactory.getLogger(HttpAslBelgisiClient.class);

    // Javob maydonlari: INT-reja 9-boʻlimida (xTrace Open API v1.45.0, 14.09.2026) faqat usul va cheklov yozilgan, javob sxemasi yoʻq;
    // PDF bu muhitda oʻqilmadi. Shuning uchun quyidagi nomlar (TIN_FIELDS, EXPIRY_FIELDS va holat maydonlari valid/isValid/active,
    // «data» oʻrami) TAXMIN — INT-1 dan oldin rasmiy PDF bilan tasdiqlanadi.
    // Xavfsizlik: STIR topilmasa ulanish «Ulangan» boʻlmaydi (integration.tinUnknown, fail-closed).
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
        URI uri = uri(CHECK_PATH);
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header(keyHeader, apiKey).header("Accept", "application/json").GET().build();
        return parse(send(request, MAX_BODY, "kalit tekshiruvi"));
    }

    @Override
    public List<CodeInfo> codes(String apiKey, List<String> codes) {
        if (codes.isEmpty()) {
            return List.of();
        }
        if (codes.size() > MAX_CODES_PER_REQUEST) {
            throw new IllegalArgumentException("codes > " + MAX_CODES_PER_REQUEST);
        }
        URI uri = uri(CODES_PATH);
        String body = json.writeValueAsString(Map.of(CodeFields.REQUEST_CODES, codes));
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header(keyHeader, apiKey).header("Accept", "application/json")
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        return CodeFields.parse(json, send(request, MAX_CODES_BODY, "kodlar tekshiruvi"));
    }

    private URI uri(String path) {
        if (baseUrl.isEmpty()) {
            throw new ProviderException("integration.providerDisabled", null);
        }
        URI uri;
        try {
            uri = URI.create(baseUrl + path);
        } catch (IllegalArgumentException e) {
            throw new ProviderException("integration.providerDisabled", "base-url");
        }
        if (!allowedScheme(uri)) {
            throw new ProviderException("integration.providerDisabled", "scheme");
        }
        return uri;
    }

    /** Soʻrov yuborish va 2xx tanasini qaytarish; tarmoq xatosi, timeout, 4xx/5xx — {@link ProviderException} (kalit matnga kirmaydi). */
    private String send(HttpRequest request, int maxBody, String what) {
        HttpResponse<String> response;
        CompletableFuture<HttpResponse<String>> future = http.sendAsync(request, limited(maxBody));
        try {
            // umumiy muddat: ulanish + sarlavha + tana (sekin «tomchilab» javob ham shu bilan uziladi)
            response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("Asl Belgisi: {} vaqti tugadi ({} ms)", what, timeout.toMillis());
            throw new ProviderException("integration.providerTimeout", null);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) {
                log.warn("Asl Belgisi: {} vaqti tugadi ({} ms)", what, timeout.toMillis());
                throw new ProviderException("integration.providerTimeout", null);
            }
            if (isTooLarge(cause)) {
                throw new ProviderException("integration.providerError", "size");
            }
            log.warn("Asl Belgisi: xizmatga ulanib boʻlmadi ({}): {}", what, cause == null ? "?" : cause.getClass().getSimpleName());
            throw new ProviderException("integration.providerUnavailable", null);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderException("integration.providerUnavailable", null);
        }
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new ProviderException("integration.keyRejected", String.valueOf(status), status);
        }
        if (status == 429) {
            throw new ProviderException("integration.providerLimit", null, status);
        }
        if (status < 200 || status >= 300) {
            log.warn("Asl Belgisi: {} HTTP {}", what, status);
            throw new ProviderException("integration.providerError", String.valueOf(status), status);
        }
        return response.body();
    }

    /** HttpClient obuna xatosini oʻz IOException’iga oʻrashi mumkin — butun sabablar zanjiri koʻriladi. */
    static boolean isTooLarge(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof TooLarge) {
                return true;
            }
            if (c.getCause() == c) {
                break;
            }
        }
        return false;
    }

    /** Faqat {@code https}; {@code http} — faqat 127.0.0.1 / localhost (sinov soxta serveri). */
    static boolean allowedScheme(URI uri) {
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if ("https".equals(scheme)) {
            return host != null;
        }
        return "http".equals(scheme) && ("127.0.0.1".equals(host) || "localhost".equals(host));
    }

    /** Javob tanasi {@code maxBody} baytdan oshsa — xato (xotira toʻlmasin). */
    private static HttpResponse.BodyHandler<String> limited(int maxBody) {
        return info -> {
            HttpResponse.BodySubscriber<byte[]> bytes = HttpResponse.BodySubscribers.ofByteArray();
            return new HttpResponse.BodySubscriber<String>() {
                private long received;
                private boolean done;
                private Flow.Subscription subscription;

                @Override
                public CompletionStage<String> getBody() {
                    return bytes.getBody().thenApply(b -> new String(b, StandardCharsets.UTF_8));
                }

                @Override
                public void onSubscribe(Flow.Subscription s) {
                    subscription = s;
                    bytes.onSubscribe(s);
                }

                @Override
                public void onNext(List<ByteBuffer> items) {
                    if (done) {
                        return;
                    }
                    for (ByteBuffer b : items) {
                        received += b.remaining();
                    }
                    if (received > maxBody) {
                        done = true;
                        subscription.cancel();
                        bytes.onError(new TooLarge());
                        return;
                    }
                    bytes.onNext(items);
                }

                @Override
                public void onError(Throwable t) {
                    if (!done) {
                        done = true;
                        bytes.onError(t);
                    }
                }

                @Override
                public void onComplete() {
                    if (!done) {
                        done = true;
                        bytes.onComplete();
                    }
                }
            };
        };
    }

    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;

        TooLarge() {
            super("javob juda katta");
        }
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
