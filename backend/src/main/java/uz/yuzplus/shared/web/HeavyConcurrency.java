package uz.yuzplus.shared.web;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bir vaqtdagi ogʻir soʻrovlar semafori (bitta server nusxasi uchun). Daraja:
 * <ul>
 *   <li><b>kalit</b> (foydalanuvchi) — har soʻrovda, {@code perKey} tagacha;</li>
 *   <li><b>guruh</b> (kompaniya) — faqat umumiy ({@code SHARED}) soʻrovlarda, {@code perGroup} tagacha;</li>
 *   <li><b>server</b> — umumiy soʻrovlarda (guruh server hisobiga kirsa): yumshoq chegara {@code serverSoft}; u toʻlgan boʻlsa
 *   ham hozir bitta ham oʻrni yoʻq guruh <b>kafolatli</b> 1 oʻrin oladi (qattiq chegara {@code serverHard} gacha) — bir-ikki
 *   kompaniya serverni toʻldirsa ham boshqa kompaniya toʻxtab qolmaydi.</li>
 * </ul>
 * Oʻrin kalit → guruh/server tartibida olinadi; band boʻlsa oldin olingani darhol qaytariladi (qisman olingan oʻrin oqmaydi).
 * Hisoblagich 0 ga tushsa yozuv xaritadan oʻchiriladi — xotira oqmaydi. Sof Java (Spring'siz).
 */
final class HeavyConcurrency {

    /** Chegaralar; {@code serverHard} ≥ {@code serverSoft}. */
    record Limits(int perKey, int perGroup, int serverSoft, int serverHard) {
        Limits {
            if (perKey < 1 || perGroup < 1 || serverSoft < 1 || serverHard < serverSoft) {
                throw new IllegalArgumentException("heavy limits: " + perKey + "/" + perGroup + "/" + serverSoft + "/" + serverHard);
            }
        }
    }

    /** Qaysi daraja band (429 matni shunga qarab). */
    enum Level { KEY, GROUP, SERVER }

    /** Natija: olingan {@link Permit} yoki band boʻlgan daraja. */
    record Result(Optional<Permit> permit, Optional<Level> busy) {
        static Result busy(Level level) {
            return new Result(Optional.empty(), Optional.of(level));
        }
    }

    private final Limits limits;
    private final Map<String, Integer> running = new ConcurrentHashMap<>();
    /** Guruh va server hisoblagichlari — bitta qulf ostida (kafolatli oʻrin qarori ikkalasiga bogʻliq). */
    private final Map<String, Integer> groups = new ConcurrentHashMap<>();
    private int server;

    /** Faqat kalit boʻyicha chegara (guruh va server — cheklanmagan). */
    HeavyConcurrency(int perKey) {
        this(new Limits(perKey, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    HeavyConcurrency(Limits limits) {
        this.limits = limits;
    }

    Limits limits() {
        return limits;
    }

    /** Faqat kalit darajasi. */
    Optional<Permit> tryAcquire(String key) {
        return acquire(key, null, false).permit();
    }

    /**
     * @param group null — faqat kalit darajasi ({@code USER}); aks holda guruh darajasi ham
     * @param countServer guruh server hisobiga kiradimi (super admin guruhi — yoʻq, oʻz chegarasi bilan)
     */
    Result acquire(String key, String group, boolean countServer) {
        if (!take(running, key, limits.perKey())) {
            return Result.busy(Level.KEY);
        }
        boolean ok = false;
        try {
            if (group != null) {
                synchronized (this) {
                    int g = groups.getOrDefault(group, 0);
                    if (g >= limits.perGroup()) {
                        return Result.busy(Level.GROUP);
                    }
                    if (countServer && (server >= limits.serverHard() || (server >= limits.serverSoft() && g > 0))) {
                        return Result.busy(Level.SERVER);
                    }
                    groups.put(group, g + 1);
                    if (countServer) {
                        server++;
                    }
                }
            }
            ok = true;
            return new Result(Optional.of(new Permit(key, group, countServer)), Optional.empty());
        } finally {
            if (!ok) {
                releaseKey(key);
            }
        }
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

    private void releaseKey(String key) {
        running.computeIfPresent(key, (k, n) -> n <= 1 ? null : n - 1);
    }

    private synchronized void releaseGroup(String group, boolean countServer) {
        groups.computeIfPresent(group, (k, n) -> n <= 1 ? null : n - 1);
        if (countServer && server > 0) {
            server--;
        }
    }

    /** Test va kuzatuv uchun: kalitdagi band oʻrinlar soni. */
    int running(String key) {
        return running.getOrDefault(key, 0);
    }

    /** Test va kuzatuv uchun: guruhdagi band oʻrinlar soni. */
    int runningGroup(String group) {
        return groups.getOrDefault(group, 0);
    }

    /** Test va kuzatuv uchun: server hisobidagi band oʻrinlar soni. */
    synchronized int runningTotal() {
        return server;
    }

    /** Test uchun: barcha darajalardagi yozuvlar soni (0 boʻlsa oqish yoʻq). */
    synchronized int keys() {
        return running.size() + groups.size() + (server > 0 ? 1 : 0);
    }

    /** Bitta olingan oʻrin (barcha darajalar); {@link #close()} takror chaqirilsa ham bir marta, teskari tartibda boʻshatadi. */
    final class Permit implements AutoCloseable {

        private final String key;
        private final String group;
        private final boolean countServer;
        private final AtomicBoolean released = new AtomicBoolean();

        private Permit(String key, String group, boolean countServer) {
            this.key = key;
            this.group = group;
            this.countServer = countServer;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                try {
                    if (group != null) {
                        releaseGroup(group, countServer);
                    }
                } finally {
                    releaseKey(key);
                }
            }
        }
    }
}
