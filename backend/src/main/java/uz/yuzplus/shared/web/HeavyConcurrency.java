package uz.yuzplus.shared.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bir vaqtdagi ogʻir soʻrovlar semafori (bitta server nusxasi uchun), uch daraja: kalit (foydalanuvchi) boʻyicha
 * {@code perKey}, guruh (kompaniya) boʻyicha {@code perGroup} va butun server boʻyicha {@code total} tagacha. Oʻrin
 * darajalar tartibida olinadi (kalit → guruh → server); biror daraja band boʻlsa, oldin olinganlari darhol qaytariladi —
 * qisman olingan oʻrin oqib ketmaydi. Hisoblagich 0 ga tushsa yozuv xaritadan oʻchiriladi — xotira oqmaydi. Sof Java (Spring'siz).
 */
final class HeavyConcurrency {

    /** Server darajasidagi yagona hisoblagich kaliti (kalit/guruh nomlari bilan toʻqnashmaydi — alohida xarita). */
    private static final String SERVER = "*";

    private final int perKey;
    private final int perGroup;
    private final int total;
    private final Map<String, Integer> running = new ConcurrentHashMap<>();
    private final Map<String, Integer> groups = new ConcurrentHashMap<>();
    private final Map<String, Integer> server = new ConcurrentHashMap<>();

    /** Faqat kalit boʻyicha chegara (guruh va server — cheklanmagan). */
    HeavyConcurrency(int perKey) {
        this(perKey, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    HeavyConcurrency(int perKey, int perGroup, int total) {
        this.perKey = perKey;
        this.perGroup = perGroup;
        this.total = total;
    }

    /** Qaysi daraja band boʻlgani (429 sababini kuzatish va test uchun). */
    enum Level { KEY, GROUP, SERVER }

    /** Natija: olingan {@link Permit} yoki band boʻlgan daraja. */
    record Result(Optional<Permit> permit, Optional<Level> busy) {}

    /** Faqat kalit (guruhsiz) — guruh darajasi hisobga olinmaydi, server darajasi hisobga olinadi. */
    Optional<Permit> tryAcquire(String key) {
        return acquire(key, null).permit();
    }

    /** Oʻrin olindi — {@link Permit} (bir marta boʻshatiladi); oʻrin yoʻq — boʻsh. */
    Optional<Permit> tryAcquire(String key, String group) {
        return acquire(key, group).permit();
    }

    Result acquire(String key, String group) {
        List<Slot> taken = new ArrayList<>(3);
        try {
            if (!take(running, key, perKey)) {
                return busy(taken, Level.KEY);
            }
            taken.add(new Slot(running, key));
            if (group != null) {
                if (!take(groups, group, perGroup)) {
                    return busy(taken, Level.GROUP);
                }
                taken.add(new Slot(groups, group));
            }
            if (!take(server, SERVER, total)) {
                return busy(taken, Level.SERVER);
            }
            taken.add(new Slot(server, SERVER));
            Permit permit = new Permit(List.copyOf(taken));
            taken.clear();
            return new Result(Optional.of(permit), Optional.empty());
        } finally {
            // Kutilmagan istisno boʻlsa ham olingan oʻrinlar qaytariladi (muvaffaqiyatda roʻyxat boʻsh)
            releaseAll(taken);
        }
    }

    private static Result busy(List<Slot> taken, Level level) {
        releaseAll(taken);
        taken.clear();
        return new Result(Optional.empty(), Optional.of(level));
    }

    private static boolean take(Map<String, Integer> map, String key, int max) {
        boolean[] got = {false};
        map.compute(key, (k, n) -> {
            int cur = n == null ? 0 : n;
            if (cur >= max) {
                return n;
            }
            got[0] = true;
            return cur + 1;
        });
        return got[0];
    }

    /** Teskari tartibda (server → guruh → kalit) boʻshatadi. */
    private static void releaseAll(List<Slot> slots) {
        for (int i = slots.size() - 1; i >= 0; i--) {
            Slot s = slots.get(i);
            s.map().computeIfPresent(s.key(), (k, n) -> n <= 1 ? null : n - 1);
        }
    }

    private record Slot(Map<String, Integer> map, String key) {}

    /** Test va kuzatuv uchun: kalitdagi band oʻrinlar soni. */
    int running(String key) {
        return running.getOrDefault(key, 0);
    }

    /** Test va kuzatuv uchun: guruhdagi band oʻrinlar soni. */
    int runningGroup(String group) {
        return groups.getOrDefault(group, 0);
    }

    /** Test va kuzatuv uchun: serverdagi band oʻrinlar soni. */
    int runningTotal() {
        return server.getOrDefault(SERVER, 0);
    }

    /** Test uchun: barcha darajalardagi xarita yozuvlari soni (0 boʻlsa oqish yoʻq). */
    int keys() {
        return running.size() + groups.size() + server.size();
    }

    /** Bitta olingan oʻrin (barcha darajalar); {@link #close()} takror chaqirilsa ham bir marta boʻshatadi. */
    static final class Permit implements AutoCloseable {

        private final List<Slot> slots;
        private final AtomicBoolean released = new AtomicBoolean();

        private Permit(List<Slot> slots) {
            this.slots = slots;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                releaseAll(slots);
            }
        }
    }
}
