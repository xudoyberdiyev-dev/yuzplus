package uz.yuzplus.shared.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * XH-4 (docs/xavfsizlik/integratsiya.md): tashqi tizimlar uchun API kalit. Kalit {@code yp_<prefiks>_<sir>} koʻrinishida
 * bir marta koʻrsatiladi; bazada faqat prefiks (qidirish va roʻyxatda koʻrsatish uchun) va SHA-256 xeshi saqlanadi.
 * Kalit 256 bit tasodifiy — sekin xesh (bcrypt) shart emas, har soʻrovda tez tekshiriladi.
 */
public final class ApiKeys {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    /** Yangi kalit: toʻliq matn (faqat yaratilganda koʻrsatiladi), prefiks va xesh (bazaga). */
    public record Issued(String plain, String prefix, String hash) {}

    /** Tekshirish uchun ajratilgan kalit: prefiks (bazadan qidirish) va xesh. */
    public record Parsed(String prefix, String hash) {}

    private ApiKeys() {}

    public static Issued issue() {
        byte[] p = new byte[6];
        byte[] s = new byte[32];
        RANDOM.nextBytes(p);
        RANDOM.nextBytes(s);
        String prefix = HexFormat.of().formatHex(p);
        String plain = "yp_" + prefix + "_" + B64.encodeToString(s);
        return new Issued(plain, prefix, hash(plain));
    }

    /** Notoʻgʻri koʻrinishdagi kalit — {@code null}. */
    public static Parsed parse(String plain) {
        if (plain == null) {
            return null;
        }
        String v = plain.strip();
        if (v.length() > 100 || !v.matches("yp_[0-9a-f]{12}_[A-Za-z0-9_-]{43}")) {
            return null;
        }
        return new Parsed(v.substring(3, 15), hash(v));
    }

    /** Bazadagi xesh bilan doimiy vaqtda solishtirish. */
    public static boolean matches(String storedHash, String candidateHash) {
        if (storedHash == null || candidateHash == null) {
            return false;
        }
        return MessageDigest.isEqual(storedHash.getBytes(StandardCharsets.US_ASCII), candidateHash.getBytes(StandardCharsets.US_ASCII));
    }

    static String hash(String plain) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 mavjud emas", e);
        }
    }
}
