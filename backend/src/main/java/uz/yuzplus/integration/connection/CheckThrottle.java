package uz.yuzplus.integration.connection;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * INT-0: oddiy cheklov — bitta kalit (kompaniya:filial:provayder) uchun {@code interval} ichida bitta tekshiruv.
 * Xotirada (bitta server nusxasi uchun); bir nechta nusxada har biri alohida sanaydi — Asl Belgisi sutkalik cheklovidan baribir uzoq.
 */
final class CheckThrottle {

    private static final int MAX_KEYS = 10_000;

    private final Duration interval;
    private final ConcurrentMap<String, Instant> last = new ConcurrentHashMap<>();

    CheckThrottle(Duration interval) {
        this.interval = interval;
    }

    /** Hisobdan sarflamay: yana qancha kutish kerak (ruxsat boʻlsa — boʻsh). */
    Optional<Duration> retryAfter(String key, Instant now) {
        if (interval.isZero() || interval.isNegative()) {
            return Optional.empty();
        }
        Instant prev = last.get(key);
        if (prev == null) {
            return Optional.empty();
        }
        Duration left = Duration.between(now, prev.plus(interval));
        return left.isZero() || left.isNegative() ? Optional.empty() : Optional.of(left);
    }

    /** {@code true} — ruxsat (vaqt yoziladi); {@code false} — juda tez-tez. */
    boolean tryAcquire(String key, Instant now) {
        if (interval.isZero() || interval.isNegative()) {
            return true;
        }
        if (last.size() > MAX_KEYS) {
            last.values().removeIf(t -> !t.plus(interval).isAfter(now));
        }
        boolean[] ok = {false};
        last.compute(key, (k, prev) -> {
            if (prev == null || !prev.plus(interval).isAfter(now)) {
                ok[0] = true;
                return now;
            }
            return prev;
        });
        return ok[0];
    }
}
