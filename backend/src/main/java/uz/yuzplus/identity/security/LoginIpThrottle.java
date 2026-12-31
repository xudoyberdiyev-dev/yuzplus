package uz.yuzplus.identity.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * XH-3: IP manzil boʻyicha kirish cheklovi. {@link LoginThrottle} bitta loginni himoyalaydi; bu esa bitta manzildan
 * koʻp loginlarga parol terishni (password spraying) toʻxtatadi: {@link #WINDOW} ichida {@value #MAX_FAILURES} ta
 * notoʻgʻri urinish kamida {@value #MIN_LOGINS} xil loginga boʻlsa — manzil {@link #LOCK} ga yopiladi. Ofis NAT’i ortidagi
 * oddiy xatolar yopmasin deb chegara yuqori. Ichki/lokal manzillar (proksi ortida hammaning manzili bir xil boʻlishi
 * mumkin) cheklanmaydi. Xotirada (bitta server nusxasi uchun); login boʻyicha bazadagi cheklov baribir ishlaydi.
 */
@Component
public class LoginIpThrottle {

    static final int MAX_FAILURES = 30;
    static final int MIN_LOGINS = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final Duration LOCK = Duration.ofMinutes(15);
    private static final int MAX_KEYS = 20_000;

    private static final class Entry {
        final Deque<Failure> failures = new ArrayDeque<>();
        Instant lockedUntil;
    }

    private record Failure(Instant at, String login) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    @Autowired
    LoginIpThrottle(Clock clock) {
        this.clock = clock;
    }

    /** Joriy soʻrov manzili (yoʻq boʻlsa — cheklanmaydi). */
    static String currentIp() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                ? attrs.getRequest().getRemoteAddr()
                : null;
    }

    /** Manzil yopiq boʻlsa — {@code auth.ipLocked} (429, qolgan daqiqalar bilan). */
    void checkNotLocked(String ip) {
        if (!limited(ip)) {
            return;
        }
        Entry e = entries.get(ip);
        if (e == null) {
            return;
        }
        Instant now = clock.instant();
        synchronized (e) {
            if (e.lockedUntil != null && e.lockedUntil.isAfter(now)) {
                throw locked(e.lockedUntil, now);
            }
        }
    }

    /** Notoʻgʻri urinishni yozadi; chegara oshsa manzil yopiladi. {@code true} — shu urinish bilan yopildi. */
    boolean fail(String ip, String login) {
        if (!limited(ip)) {
            return false;
        }
        Instant now = clock.instant();
        if (entries.size() > MAX_KEYS) {
            entries.entrySet().removeIf(en -> stale(en.getValue(), now));
        }
        Entry e = entries.computeIfAbsent(ip, k -> new Entry());
        synchronized (e) {
            Instant from = now.minus(WINDOW);
            while (!e.failures.isEmpty() && !e.failures.peekFirst().at().isAfter(from)) {
                e.failures.pollFirst();
            }
            e.failures.addLast(new Failure(now, login));
            if (e.failures.size() >= MAX_FAILURES
                    && e.failures.stream().map(Failure::login).distinct().limit(MIN_LOGINS).count() >= MIN_LOGINS) {
                e.failures.clear();
                e.lockedUntil = now.plus(LOCK);
                return true;
            }
            return false;
        }
    }

    private static boolean stale(Entry e, Instant now) {
        synchronized (e) {
            boolean unlocked = e.lockedUntil == null || !e.lockedUntil.isAfter(now);
            Failure last = e.failures.peekLast();
            return unlocked && (last == null || !last.at().isAfter(now.minus(WINDOW)));
        }
    }

    /** Lokal, ichki (RFC 1918, CGNAT 100.64/10, link-local) va IPv6 lokal manzillar cheklanmaydi. */
    public static boolean limited(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        String v = ip.strip().toLowerCase(java.util.Locale.ROOT);
        if (v.contains(":")) {
            return !(v.equals("::1") || v.equals("0:0:0:0:0:0:0:1") || v.startsWith("fc") || v.startsWith("fd")
                    || v.startsWith("fe80") || v.startsWith("::ffff:"));
        }
        String[] o = v.split("\\.");
        if (o.length != 4) {
            return false;
        }
        int a;
        int b;
        try {
            a = Integer.parseInt(o[0]);
            b = Integer.parseInt(o[1]);
        } catch (NumberFormatException ex) {
            return false;
        }
        return !(a == 127 || a == 10 || a == 0 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31)
                || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254));
    }

    private static YuzplusException locked(Instant until, Instant now) {
        long minutes = Math.max(1, (Duration.between(now, until).toSeconds() + 59) / 60);
        return new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "auth.ipLocked", minutes);
    }
}
