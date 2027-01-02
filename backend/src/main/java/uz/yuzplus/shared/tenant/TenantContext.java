package uz.yuzplus.shared.tenant;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Joriy oqimning kompaniyasi (SA0-1).
 *
 * <p>Kim oʻrnatadi: HTTP soʻrov — {@link TenantFilter}; rejali ishlar — {@link Tenants#forEachActive}; fon oqimlari —
 * {@link #wrap(Runnable)} (kontekst ishga tushirgan oqimdan olinadi).
 *
 * <p><b>Kontekst yoʻq boʻlsa</b> ({@link #effective()}): qatʼiy rejimda — {@link Tenant#NONE} (boʻsh sxema, har soʻrov
 * xato beradi, hech qachon boshqa kompaniyaga tushmaydi). Yumshoq rejimda (1-reliz: bazada faqat 1-kompaniya bor) —
 * {@link Tenant#DEFAULT}, hisoblagich oshadi va birinchi holatlar WARN bilan loglanadi (qaysi joyda kontekst
 * unutilganini topish uchun). Qatʼiy rejim SA0-4 da (ikkinchi kompaniya paydo boʻlishi bilan) majburiy boʻladi.
 */
public final class TenantContext {

    private static final Logger log = LoggerFactory.getLogger(TenantContext.class);
    private static final ThreadLocal<Tenant> CURRENT = new ThreadLocal<>();
    /**
     * «Imtiyozli» blok (SA0-4): ulanishda kompaniya baza roli oʻrnatilmaydi — migratsiyalar, platforma jadvallari
     * ({@link #callPlatform}), kompaniya yaratish. Oddiy {@link #callAs} uni har doim oʻchiradi.
     */
    private static final ThreadLocal<Boolean> ELEVATED = new ThreadLocal<>();
    /**
     * HTTP soʻrovda sessiyada kompaniya yoʻq (kirishsiz, super admin): {@link TenantFilter} {@link Tenant#DEFAULT} ni faqat
     * oʻrinbosar sifatida qoʻygan — soʻrov hech qaysi kompaniyaga tegishli emas ({@link #unresolved()}). Har qanday aniq
     * kirish ({@link #callAs}, {@link #enter}, …) uni blok davomida oʻchiradi.
     */
    private static final ThreadLocal<Boolean> UNRESOLVED = new ThreadLocal<>();
    private static final AtomicLong FALLBACKS = new AtomicLong();
    private static final AtomicLong LOGGED = new AtomicLong();
    private static final int LOGGED_FALLBACKS = 20;

    private static volatile boolean strict;
    /** Ishga tushish (Flyway, Hibernate tekshiruvi) tugaganmi — undan oldingi kontekstsiz ulanishlar logga yozilmaydi. */
    private static volatile boolean ready;
    /** Hozir ishga tushayotgan ilova kontekstlari soni (testlarda bir nechta) — bu vaqtda qatʼiy rejim yumshatiladi. */
    private static final java.util.concurrent.atomic.AtomicInteger STARTING = new java.util.concurrent.atomic.AtomicInteger();

    private TenantContext() {}

    public static Optional<Tenant> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /** Bazaga ulanish va xotiradagi keshlar uchun amaldagi kompaniya (yuqoridagi qoida). */
    public static Tenant effective() {
        Tenant t = CURRENT.get();
        if (t != null) {
            return t;
        }
        if (strict && ready && STARTING.get() == 0) {
            return Tenant.NONE;
        }
        if (strict) {
            return Tenant.DEFAULT; // ishga tushish (Flyway, Hibernate tekshiruvi, boshlangʻich hisob) — 1-kompaniya
        }
        long n = FALLBACKS.incrementAndGet();
        if (ready && LOGGED.incrementAndGet() <= LOGGED_FALLBACKS) {
            log.warn("Kompaniya konteksti yoʻq — 1-kompaniya ishlatildi (oqim {}, {}-holat)", Thread.currentThread().getName(), n,
                    new IllegalStateException("tenant-fallback"));
        }
        return Tenant.DEFAULT;
    }

    public static void runAs(Tenant tenant, Runnable task) {
        callAs(tenant, () -> {
            task.run();
            return null;
        });
    }

    public static <T> T callAs(Tenant tenant, Supplier<T> task) {
        return call(tenant, false, task);
    }

    /** Imtiyozli blok: kompaniya sxemasi, lekin baza roli oʻrnatilmaydi (migratsiyalar, rollar, kompaniya yaratish). */
    public static <T> T callElevated(Tenant tenant, Supplier<T> task) {
        return call(tenant, true, task);
    }

    public static void runElevated(Tenant tenant, Runnable task) {
        callElevated(tenant, () -> {
            task.run();
            return null;
        });
    }

    /** Platforma jadvallari ({@code platform.*}) — kompaniya rolisiz (ularga kompaniya rollarining ruxsati yoʻq). */
    public static <T> T callPlatform(Supplier<T> task) {
        return callElevated(Tenant.DEFAULT, task);
    }

    public static void runPlatform(Runnable task) {
        runElevated(Tenant.DEFAULT, task);
    }

    /** Joriy kontekst — kompaniyasiz HTTP soʻrovdagi oʻrinbosar 1-kompaniya (yuqoridagi {@code UNRESOLVED}). */
    public static boolean unresolved() {
        return Boolean.TRUE.equals(UNRESOLVED.get());
    }

    static void setUnresolved(boolean value) {
        if (value) {
            UNRESOLVED.set(Boolean.TRUE);
        } else {
            UNRESOLVED.remove();
        }
    }

    /** Joriy blok imtiyozlimi ({@link #callElevated}). */
    public static boolean elevated() {
        return Boolean.TRUE.equals(ELEVATED.get());
    }

    private static <T> T call(Tenant tenant, boolean elevated, Supplier<T> task) {
        if (tenant == null) {
            throw new IllegalArgumentException("tenant");
        }
        Tenant previous = CURRENT.get();
        Boolean previousElevated = ELEVATED.get();
        boolean previousUnresolved = unresolved();
        CURRENT.set(tenant);
        setElevated(elevated);
        setUnresolved(false);
        try {
            return task.get();
        } finally {
            restore(previous);
            setElevated(Boolean.TRUE.equals(previousElevated));
            setUnresolved(previousUnresolved);
        }
    }

    private static void setElevated(boolean value) {
        if (value) {
            ELEVATED.set(Boolean.TRUE);
        } else {
            ELEVATED.remove();
        }
    }

    /** Tekshiriladigan istisno tashlaydigan kod uchun (filtrlar): {@code Scope s = TenantContext.enter(t); try { … } finally { s.close(); }}. */
    public static Scope enter(Tenant tenant) {
        if (tenant == null) {
            throw new IllegalArgumentException("tenant");
        }
        Tenant previous = CURRENT.get();
        boolean previousElevated = elevated();
        boolean previousUnresolved = unresolved();
        CURRENT.set(tenant);
        setElevated(false);
        setUnresolved(false);
        return () -> {
            restore(previous);
            setElevated(previousElevated);
            setUnresolved(previousUnresolved);
        };
    }

    /** {@link #enter} natijasi — yopilganda oldingi kontekst tiklanadi. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** Fon oqimiga uzatish: hozirgi oqimning kompaniyasi vazifa bajarilayotganda oʻrnatiladi. */
    public static Runnable wrap(Runnable task) {
        Tenant captured = CURRENT.get();
        boolean capturedUnresolved = unresolved();
        return () -> {
            Tenant previous = CURRENT.get();
            boolean previousElevated = elevated();
            boolean previousUnresolved = unresolved();
            set(captured);
            setElevated(false);
            setUnresolved(capturedUnresolved);
            try {
                task.run();
            } finally {
                restore(previous);
                setElevated(previousElevated);
                setUnresolved(previousUnresolved);
            }
        };
    }

    public static <T> Supplier<T> wrap(Supplier<T> task) {
        Tenant captured = CURRENT.get();
        boolean capturedUnresolved = unresolved();
        return () -> {
            Tenant previous = CURRENT.get();
            boolean previousElevated = elevated();
            boolean previousUnresolved = unresolved();
            set(captured);
            setElevated(false);
            setUnresolved(capturedUnresolved);
            try {
                return task.get();
            } finally {
                restore(previous);
                setElevated(previousElevated);
                setUnresolved(previousUnresolved);
            }
        };
    }

    /** Kontekstsiz holatlar soni (yumshoq rejim) — monitoring va testlar uchun. */
    public static long fallbacks() {
        return FALLBACKS.get();
    }

    public static boolean strict() {
        return strict;
    }

    /** Ishga tushishda {@code yuzplus.tenant.strict} dan; testlar ham oʻzgartiradi. */
    public static void setStrict(boolean value) {
        strict = value;
    }

    static void markReady() {
        ready = true;
    }

    static void startupBegan() {
        STARTING.incrementAndGet();
    }

    static void startupEnded() {
        STARTING.updateAndGet(n -> Math.max(0, n - 1));
    }

    static void set(Tenant tenant) {
        if (tenant == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(tenant);
        }
    }

    static void clear() {
        CURRENT.remove();
        ELEVATED.remove();
        UNRESOLVED.remove();
    }

    private static void restore(Tenant previous) {
        set(previous);
    }
}
