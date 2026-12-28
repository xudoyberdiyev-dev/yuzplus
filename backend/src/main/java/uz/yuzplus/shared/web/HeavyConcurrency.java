package uz.yuzplus.shared.web;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foydalanuvchi boʻyicha bir vaqtdagi ogʻir soʻrovlar semafori (bitta server nusxasi uchun): bitta kalitda bir vaqtda
 * {@code max} tagacha. Hisoblagich 0 ga tushsa yozuv xaritadan oʻchiriladi — xotira oqmaydi. Sof Java (Spring'siz).
 */
final class HeavyConcurrency {

    private final int max;
    private final Map<String, Integer> running = new ConcurrentHashMap<>();

    HeavyConcurrency(int max) {
        this.max = max;
    }

    /** Oʻrin olindi — {@link Permit} (bir marta bo'shatiladi); oʻrin yoʻq — boʻsh. */
    Optional<Permit> tryAcquire(String key) {
        boolean[] got = {false};
        running.compute(key, (k, n) -> {
            int cur = n == null ? 0 : n;
            if (cur >= max) {
                return n;
            }
            got[0] = true;
            return cur + 1;
        });
        return got[0] ? Optional.of(new Permit(key)) : Optional.empty();
    }

    private void release(String key) {
        running.computeIfPresent(key, (k, n) -> n <= 1 ? null : n - 1);
    }

    /** Test va kuzatuv uchun: kalitdagi band oʻrinlar soni. */
    int running(String key) {
        return running.getOrDefault(key, 0);
    }

    /** Test uchun: xaritadagi yozuvlar soni (0 boʻlsa oqish yoʻq). */
    int keys() {
        return running.size();
    }

    /** Bitta olingan oʻrin; {@link #close()} takror chaqirilsa ham bir marta boʻshatadi (sinxron va async yakun ikkalasidan). */
    final class Permit implements AutoCloseable {

        private final String key;
        private final AtomicBoolean released = new AtomicBoolean();

        private Permit(String key) {
            this.key = key;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                release(key);
            }
        }
    }
}
