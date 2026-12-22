package uz.yuzplus.integration.connection;

/**
 * INT-1: tashqi xizmatga soʻrovlar tezligi — soniyasiga koʻpi bilan {@code perSecond} ta (standart 10; Asl Belgisi cheklovi
 * 100 dan 10 ga tushishi rejalashtirilgan). Bitta server nusxasi uchun umumiy (barcha foydalanuvchilar birga). Navbat oʻrni
 * qulf ichida band qilinadi, kutish — qulfdan tashqarida.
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

    private final long intervalNanos;
    private final Ticker ticker;
    private long next;
    private boolean started;

    RequestPacer(int perSecond, Ticker ticker) {
        if (perSecond <= 0) {
            throw new IllegalArgumentException("perSecond > 0");
        }
        this.intervalNanos = 1_000_000_000L / perSecond;
        this.ticker = ticker;
    }

    /** Navbatdagi soʻrov vaqtigacha kutadi. */
    void acquire() throws InterruptedException {
        long wait;
        synchronized (this) {
            long now = ticker.nanos();
            long slot = !started || now - next > 0 ? now : next;
            started = true;
            next = slot + intervalNanos;
            wait = slot - now;
        }
        if (wait > 0) {
            ticker.sleepNanos(wait);
        }
    }
}
