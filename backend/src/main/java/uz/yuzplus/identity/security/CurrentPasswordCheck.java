package uz.yuzplus.identity.security;

import java.time.Clock;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Joriy parol bilan tasdiqlanadigan amallar (parolni almashtirish, PIN oʻrnatish): notoʻgʻri urinishlar kirishdagi kabi
 * hisoblanadi ({@link LoginThrottle}, alohida kalit — loginga emas, oʻzgarmas xodim identifikatoriga bogʻlangan: loginni
 * almashtirish hisoblagichni nolga tushirmaydi), chegaradan keyin — {@code auth.locked} (429). Chaqiruvchi tranzaksiyasi
 * {@link YuzplusException} da orqaga qaytmasligi kerak (hisoblagich saqlansin).
 */
@Component
public class CurrentPasswordCheck {

    private final LoginThrottle throttle;
    private final Clock clock;

    CurrentPasswordCheck(LoginThrottle throttle, Clock clock) {
        this.throttle = throttle;
        this.clock = clock;
    }

    /** {@code employeeId} — xodimning oʻzi. */
    public void verify(long employeeId, BooleanSupplier matches) {
        String key = ThrottleKeys.of("current-password", "employee:" + employeeId);
        Instant now = clock.instant();
        throttle.acquire(key, now);
        if (!matches.getAsBoolean()) {
            YuzplusException f = throttle.fail(key, now);
            if ("auth.locked".equals(f.code())) {
                throw f;
            }
            throw YuzplusException.badRequest("auth.currentPasswordWrong");
        }
        throttle.reset(key);
    }
}
