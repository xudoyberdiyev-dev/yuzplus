package uz.yuzplus.shared.error;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * MON-2: takror yubormaslik — bitta muammo uchun bitta «🔴» xabar, tuzalganda bitta «✅» xabar. Holat xotirada (bitta nusxa);
 * dastur qayta ishga tushsa, davom etayotgan muammo haqida yana bir marta xabar keladi (bu maqbul).
 */
final class AlertLatch {

    private final Set<String> active = new HashSet<>();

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

    synchronized boolean isActive(String key) {
        return active.contains(key);
    }
}
