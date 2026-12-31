package uz.yuzplus.identity.company;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Tasdiqlanishi kutilayotgan telefon ilovasi siri (sessiya atributi, satr koʻrinishida). Muddati {@link #TTL}; {@code passwordStamp} —
 * ulash boshlangan paytdagi parol izi (xesh ustidan SHA-256).
 */
record PendingTotp(long accountId, Instant expiresAt, String passwordStamp, String secret) {

    static final Duration TTL = Duration.ofMinutes(10);

    static PendingTotp start(long accountId, String secret, String passwordHash, Instant now) {
        return new PendingTotp(accountId, now.plus(TTL), stamp(passwordHash), secret);
    }

    String encode() {
        return accountId + ":" + expiresAt.toEpochMilli() + ":" + passwordStamp + ":" + secret;
    }

    /** Notoʻgʻri yoki eski koʻrinishdagi qiymat — boʻsh (ulash kirishdan qaytadan boshlanadi). */
    static Optional<PendingTotp> parse(Object value) {
        if (!(value instanceof String s)) {
            return Optional.empty();
        }
        String[] parts = s.split(":", -1);
        if (parts.length != 4) {
            return Optional.empty();
        }
        try {
            return Optional.of(new PendingTotp(Long.parseLong(parts[0]), Instant.ofEpochMilli(Long.parseLong(parts[1])), parts[2], parts[3]));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    boolean expired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    boolean samePassword(String passwordHash) {
        return MessageDigest.isEqual(passwordStamp.getBytes(StandardCharsets.UTF_8), stamp(passwordHash).getBytes(StandardCharsets.UTF_8));
    }

    private static String stamp(String passwordHash) {
        return PlatformAdmins.hex(PlatformAdmins.sha256(String.valueOf(passwordHash)));
    }
}
