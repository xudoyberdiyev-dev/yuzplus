package uz.yuzplus.integration.connection;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * INT-1: tashqi xizmatga soʻrovlar tezligi — har kalit (ulanish) uchun alohida, soniyasiga koʻpi bilan {@code perSecond} ta
 * (standart 10; Asl Belgisi cheklovi kalit boʻyicha, 100 dan 10 ga tushishi rejalashtirilgan). Bitta server nusxasi doirasida.
 * Navbat oʻrni qulf ichida band qilinadi, kutish — qulfdan tashqarida. Muddatgacha oʻrin boʻlmasa — oʻrin band qilinmaydi va
 * {@code false} (chaqiruvchi qolgan kodlarni «tekshirib boʻlmadi» deb belgilaydi).
 */
final class RequestPacer {

    /** Vaqt manbai (sinovda soxta). */
    interface Ticker {
        long nanos();

        void sleepNanos(long nanos) throws InterruptedException;
    }

    static final Ticker SYSTEM = new Ticker() {
        @Override
        public long nanos() {
            return System.nanoTime();
        }

        @Override
        public void sleepNanos(long nanos) throws InterruptedException {
            Thread.sleep(nanos / 1_000_000, (int) (nanos % 1_000_000));
        }
    };

    /** Shundan koʻp kalit yigʻilsa — eskirgan (boʻsh turgan) yozuvlar tozalanadi. */
    static final int CLEANUP_THRESHOLD = 1_000;

    private final long intervalNanos;
    private final Ticker ticker;
    /** kalit → navbatdagi boʻsh oʻrin vaqti (nanos). */
    private final Map<String, Long> next = new HashMap<>();

    RequestPacer(int perSecond, Ticker ticker) {
        if (perSecond <= 0) {
            throw new IllegalArgumentException("perSecond > 0");
        }
        this.intervalNanos = 1_000_000_000L / perSecond;
        this.ticker = ticker;
    }

    long nanos() {
        return ticker.nanos();
    }

    /**
     * Shu kalit uchun navbatdagi soʻrov vaqtigacha kutadi.
     *
     * @param deadlineNanos {@link #nanos()} shkalasidagi muddat: oʻrin undan keyin boʻlsa — kutmaydi va {@code false}
     * @return {@code true} — soʻrov yuborish mumkin
     */
    boolean acquire(String key, long deadlineNanos) throws InterruptedException {
        long wait;
        synchronized (this) {
            long now = ticker.nanos();
            Long n = next.get(key);
            long slot = n == null || now - n > 0 ? now : n;
            if (slot - deadlineNanos > 0) {
                return false;
            }
            if (next.size() >= CLEANUP_THRESHOLD) {
                for (Iterator<Long> it = next.values().iterator(); it.hasNext();) {
                    if (now - it.next() > 0) {
                        it.remove();
                    }
                }
            }
            next.put(key, slot + intervalNanos);
            wait = slot - now;
        }
        if (wait > 0) {
            ticker.sleepNanos(wait);
        }
        return true;
    }

    /** Muddatsiz (sinov va oddiy holat uchun). */
    void acquire(String key) throws InterruptedException {
        acquire(key, ticker.nanos() + Long.MAX_VALUE / 4);
    }
}
