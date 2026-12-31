package uz.yuzplus.shared.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * XH-4 (docs/xavfsizlik/integratsiya.md): webhook imzosi — HMAC-SHA256({@code "<unix soniya>.<tana>"}), hex.
 * Sarlavhalar: {@code X-Yuzplus-Timestamp} va {@code X-Yuzplus-Signature: v1=<hex>}. Vaqt tamgʻasi
 * {@link #TOLERANCE} dan eski/yangi boʻlsa rad etiladi (qayta yuborish hujumi); solishtirish doimiy vaqtda.
 */
public final class WebhookSignature {

    public static final String TIMESTAMP_HEADER = "X-Yuzplus-Timestamp";
    public static final String SIGNATURE_HEADER = "X-Yuzplus-Signature";
    public static final Duration TOLERANCE = Duration.ofMinutes(5);
    private static final String VERSION = "v1=";

    private WebhookSignature() {}

    /** Imzo sarlavhasi qiymati ({@code v1=<hex>}). */
    public static String sign(byte[] secret, long timestampSeconds, byte[] body) {
        return VERSION + HexFormat.of().formatHex(hmac(secret, timestampSeconds, body));
    }

    /** Imzo va vaqt tamgʻasi toʻgʻri boʻlsa — {@code true}. Har qanday notoʻgʻri kiritishda {@code false} (istisno yoʻq). */
    public static boolean verify(byte[] secret, String timestampHeader, String signatureHeader, byte[] body, Instant now) {
        if (secret == null || secret.length == 0 || timestampHeader == null || signatureHeader == null || body == null) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestampHeader.strip());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(now.getEpochSecond() - ts) > TOLERANCE.toSeconds()) {
            return false;
        }
        String sig = signatureHeader.strip();
        if (!sig.startsWith(VERSION)) {
            return false;
        }
        byte[] given;
        try {
            given = HexFormat.of().parseHex(sig.substring(VERSION.length()));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return MessageDigest.isEqual(hmac(secret, ts, body), given);
    }

    private static byte[] hmac(byte[] secret, long timestampSeconds, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((timestampSeconds + ".").getBytes(StandardCharsets.US_ASCII));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 mavjud emas", e);
        }
    }
}
