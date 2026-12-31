package uz.yuzplus.identity.security;

import java.time.Clock;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Joriy parol bilan tasdiqlanadigan amallar (parolni almashtirish, PIN oʻrnatish): notoʻgʻri urinishlar kirishdagi kabi
 * hisoblanadi ({@link LoginThrottle}, alohida kalit — loginga emas, oʻzgarmas hisob/xodim identifikatoriga bogʻlangan: loginni
 * almashtirish hisoblagichni nolga tushirmaydi), chegaradan keyin — {@code auth.locked} (429). Chaqiruvchi tranzaksiyasi
 * {@link YuzplusException} da orqaga qaytmasligi kerak (hisoblagich saqlansin).
 */
@Component
public class CurrentPasswordCheck {

    private final LoginThrottle throttle;
    private final Clock clock;
    private final JdbcClient jdbc;

    CurrentPasswordCheck(LoginThrottle throttle, Clock clock, JdbcClient jdbc) {
        this.throttle = throttle;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /** {@code employeeId} — joriy kompaniya sxemasidagi xodim (oʻzi). */
    public void verify(long employeeId, BooleanSupplier matches) {
        String key = ThrottleKeys.of("current-password", subject(employeeId));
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

    /** «100+ ID» hisobi boʻlsa — hisob (barcha kompaniyalarda bitta), boʻlmasa — sxema va xodim id. */
    private String subject(long employeeId) {
        return jdbc.sql("SELECT COALESCE('account:' || account_id, 'employee:' || current_schema() || ':' || id) FROM employee WHERE id = :id")
                .param("id", employeeId)
                .query(String.class)
                .optional()
                .orElse("employee:" + uz.yuzplus.shared.tenant.TenantContext.effective().schema() + ":" + employeeId);
    }
}
