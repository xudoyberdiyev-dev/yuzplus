package uz.yuzplus.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** XH-4: webhook HMAC imzosi (vaqt tamgʻasi, oʻzgartirilgan tana, notoʻgʻri kiritish) va API kalit (faqat xesh). */
class IntegrationSecurityTest {

    private static final byte[] SECRET = "maxfiy-sinov-kalit-32-bayt-uzun!".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BODY = "{\"order\":15,\"total\":\"1250000.00\"}".getBytes(StandardCharsets.UTF_8);
    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");

    @Test
    void validSignatureWithinToleranceIsAccepted() {
        long ts = NOW.getEpochSecond() - 60;
        String sig = WebhookSignature.sign(SECRET, ts, BODY);
        assertThat(sig).startsWith("v1=").hasSize(3 + 64);
        assertThat(WebhookSignature.verify(SECRET, String.valueOf(ts), sig, BODY, NOW)).isTrue();
    }

    @Test
    void tamperedOldOrMalformedIsRejected() {
        long ts = NOW.getEpochSecond();
        String sig = WebhookSignature.sign(SECRET, ts, BODY);
        byte[] tampered = "{\"order\":15,\"total\":\"9250000.00\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(WebhookSignature.verify(SECRET, String.valueOf(ts), sig, tampered, NOW)).isFalse();
        assertThat(WebhookSignature.verify("boshqa".getBytes(StandardCharsets.UTF_8), String.valueOf(ts), sig, BODY, NOW)).isFalse();
        long old = NOW.getEpochSecond() - WebhookSignature.TOLERANCE.toSeconds() - 1;
        assertThat(WebhookSignature.verify(SECRET, String.valueOf(old), WebhookSignature.sign(SECRET, old, BODY), BODY, NOW)).isFalse();
        // vaqt tamgʻasini almashtirib qayta yuborish
        assertThat(WebhookSignature.verify(SECRET, String.valueOf(ts + 1), sig, BODY, NOW)).isFalse();
        assertThat(WebhookSignature.verify(SECRET, "abc", sig, BODY, NOW)).isFalse();
        assertThat(WebhookSignature.verify(SECRET, String.valueOf(ts), "v1=zz", BODY, NOW)).isFalse();
        assertThat(WebhookSignature.verify(SECRET, String.valueOf(ts), sig.substring(3), BODY, NOW)).isFalse();
        assertThat(WebhookSignature.verify(SECRET, null, sig, BODY, NOW)).isFalse();
        assertThat(WebhookSignature.verify(new byte[0], String.valueOf(ts), sig, BODY, NOW)).isFalse();
    }

    @Test
    void apiKeyIsStoredOnlyAsHashAndParsesBack() {
        ApiKeys.Issued k = ApiKeys.issue();
        assertThat(k.plain()).matches("yp_[0-9a-f]{12}_[A-Za-z0-9_-]{43}");
        assertThat(k.hash()).hasSize(64).doesNotContain(k.plain());
        ApiKeys.Parsed p = ApiKeys.parse(" " + k.plain() + " ");
        assertThat(p).isNotNull();
        assertThat(p.prefix()).isEqualTo(k.prefix());
        assertThat(ApiKeys.matches(k.hash(), p.hash())).isTrue();
        assertThat(ApiKeys.matches(k.hash(), ApiKeys.issue().hash())).isFalse();
        assertThat(ApiKeys.issue().plain()).isNotEqualTo(k.plain());
    }

    @Test
    void malformedApiKeyIsRejected() {
        assertThat(ApiKeys.parse(null)).isNull();
        assertThat(ApiKeys.parse("yp_123")).isNull();
        assertThat(ApiKeys.parse("Bearer yp_0123456789ab_" + "a".repeat(43))).isNull();
        assertThat(ApiKeys.parse("yp_0123456789ab_" + "a".repeat(43))).isNotNull();
        assertThat(ApiKeys.matches(null, "x")).isFalse();
    }
}
