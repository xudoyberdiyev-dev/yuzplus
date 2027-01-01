package uz.yuzplus.shared.error;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * MON-2: takror yubormaslik — bitta muammo uchun bitta «🔴» xabar, tuzalganda bitta «✅» xabar. Holat xotirada (bitta nusxa);
 * dastur qayta ishga tushsa, davom etayotgan muammo haqida yana bir marta xabar keladi (bu maqbul).
 */
final class AlertLatch {

    private final Set<String> active = new HashSet<>();
    /** Ketma-ket toza tekshiruvlar soni (faqat {@link #updateDebounced}). */
    private final Map<String, Integer> cleanStreak = new HashMap<>();
    /** Oxirgi «muammo» xabari vaqti (faqat {@link #updateDebounced}). */
    private final Map<String, Long> lastBadSent = new HashMap<>();
    /** Sukut oynasida ochilgan muammolar — ular uchun «tuzaldi» ham yuborilmaydi. */
    private final Set<String> silent = new HashSet<>();

    /** Muammo holati yangilanadi; yuborilishi kerak boʻlgan matn (yoʻq boʻlsa — boʻsh). */
    synchronized Optional<String> update(String key, boolean bad, String badText, String okText) {
        if (bad && active.add(key)) {
            return Optional.of(badText);
        }
        if (!bad && active.remove(key)) {
            return Optional.of(okText);
        }
        return Optional.empty();
    }

    /**
     * Yoqilib-oʻchib turadigan muammo (masalan, kirishsiz soʻrovlar xatolari) uchun: «tuzaldi» faqat {@code cleanChecks} ta
     * ketma-ket toza tekshiruvdan keyin; «muammo» xabari {@code cooldownMillis} ichida qayta yuborilmaydi (shu oraliqda ochilgan
     * muammo jim kuzatiladi va uning «tuzaldi» xabari ham yoʻq).
     */
    synchronized Optional<String> updateDebounced(String key, boolean bad, String badText, String okText, int cleanChecks,
            long cooldownMillis, long nowMillis) {
        if (bad) {
            cleanStreak.remove(key);
            if (!active.add(key)) {
                return Optional.empty();
            }
            Long last = lastBadSent.get(key);
            if (last != null && nowMillis >= last && nowMillis - last < cooldownMillis) {
                silent.add(key);
                return Optional.empty();
            }
            lastBadSent.put(key, nowMillis);
            return Optional.of(badText);
        }
        if (!active.contains(key)) {
            return Optional.empty();
        }
        int streak = cleanStreak.merge(key, 1, Integer::sum);
        if (streak < cleanChecks) {
            return Optional.empty();
        }
        active.remove(key);
        cleanStreak.remove(key);
        return silent.remove(key) ? Optional.empty() : Optional.of(okText);
    }

    synchronized boolean isActive(String key) {
        return active.contains(key);
    }
}
