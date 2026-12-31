package uz.yuzplus.identity.company;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Testlar uchun ilova kodi: har chaqiruvda yangi qadam (server bir qadamni bir marta qabul qiladi), kerak boʻlsa kutadi. */
final class TotpCodes {

    private static final Map<String, Long> LAST = new ConcurrentHashMap<>();

    private TotpCodes() {}

    static synchronized String next(String secret) {
        while (true) {
            long now = Instant.now().getEpochSecond() / Totp.STEP_SECONDS;
            long step = Math.max(now, LAST.getOrDefault(secret, Long.MIN_VALUE) + 1);
            if (step <= now + 1) {
                LAST.put(secret, step);
                return Totp.code(secret, step);
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }
}
