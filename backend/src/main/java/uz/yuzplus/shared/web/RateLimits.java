package uz.yuzplus.shared.web;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * XV-15: oddiy foydalanuvchi boʻyicha chastota cheklovi (bir daqiqalik oyna, bitta server nusxasi uchun).
 * Kirgan foydalanuvchi ogʻir soʻrovlar (eksport, Excel/ZIP) yoki telemetriya bilan serverni band qila olmasin.
 */
@Component
public class RateLimits {

    private static final int MAX_KEYS = 10_000;

    private record Window(long minute, AtomicInteger count) {}

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final LongSupplier millis;

    RateLimits() {
        this(System::currentTimeMillis);
    }

    RateLimits(LongSupplier millis) {
        this.millis = millis;
    }

    /** {@code true} — shu daqiqada {@code bucket} boʻyicha {@code perMinute} chegarasidan oshmadi (hisoblagich oshiriladi). */
    public boolean tryAcquire(String bucket, String user, int perMinute) {
        // SA0-1: kalitda kompaniya — xodim id/login lari kompaniyalar orasida takrorlanishi mumkin
        return acquire(TenantContext.effective().companyId() + "|" + bucket + '|' + user, perMinute);
    }

    /**
     * Kompaniyaga bogʻliq boʻlmagan kalit (super admin — platforma hisobi): sessiyadagi kompaniya almashsa ham hisob bitta,
     * kompaniya kalitlari bilan toʻqnashmaydi ({@code platform|} oldi qoʻshimchasi).
     */
    public boolean tryAcquirePlatform(String bucket, String account, int perMinute) {
        return acquire("platform|" + bucket + '|' + account, perMinute);
    }

    /** Joriy bir daqiqalik oyna tugashigacha qolgan soniyalar (1–60) — 429 javobidagi {@code Retry-After} uchun. */
    public long secondsToNextWindow() {
        long left = 60_000 - Math.floorMod(millis.getAsLong(), 60_000L);
        return (left + 999) / 1000;
    }

    private boolean acquire(String key, int perMinute) {
        long minute = millis.getAsLong() / 60_000;
        if (windows.size() > MAX_KEYS) {
            windows.values().removeIf(w -> w.minute() < minute);
        }
        Window w = windows.compute(key,
                (k, old) -> old == null || old.minute() != minute ? new Window(minute, new AtomicInteger()) : old);
        return w.count().incrementAndGet() <= perMinute;
    }
}
