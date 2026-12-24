package uz.yuzplus.identity.security;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantRoles;

/**
 * Kirishdagi noto'g'ri urinishlarni cheklash: {@value #MAX_ATTEMPTS} ta noto'g'ri urinishdan keyin login
 * {@link #LOCK} ga yopiladi. Login matni bo'yicha hisoblanadi (mavjud bo'lmagan login ham) — javob bir xil.
 *
 * <p>Jadval platformada: har soʻrov {@link TenantRoles#platform} ichida (kirish tranzaksiyasining oʻzida, kompaniya rolisiz).
 */
@Component
class LoginThrottle {

    static final int MAX_ATTEMPTS = 5;
    static final Duration LOCK = Duration.ofMinutes(15);

    private final JdbcClient jdbc;
    private final TenantRoles roles;

    LoginThrottle(JdbcClient jdbc, TenantRoles roles) {
        this.jdbc = jdbc;
        this.roles = roles;
    }

    /**
     * Urinishni parol tekshiruvidan OLDIN atomik hisoblaydi (qator shu tranzaksiya oxirigacha band — bir login boʻyicha
     * urinishlar navbat bilan). Login yopiq boʻlsa — {@code auth.locked} (qolgan daqiqalar bilan).
     */
    void acquire(String login, Instant now) {
        var row = roles.platform(() -> jdbc.sql("""
                INSERT INTO platform.login_throttle AS t (login, failed_count, updated_at) VALUES (:l, 1, :now)
                ON CONFLICT (login) DO UPDATE SET
                    failed_count = CASE WHEN t.locked_until > :now THEN t.failed_count ELSE t.failed_count + 1 END,
                    updated_at = :now
                RETURNING failed_count, locked_until""")
                .param("l", login)
                .param("now", Timestamp.from(now))
                .query((rs, i) -> new Row(rs.getInt(1), rs.getTimestamp(2)))
                .single());
        if (row.lockedUntil() != null && row.lockedUntil().toInstant().isAfter(now)) {
            throw locked(row.lockedUntil().toInstant(), now);
        }
        if (row.failed() > MAX_ATTEMPTS) {
            throw lock(login, now);
        }
    }

    /** Noto'g'ri urinish ({@link #acquire} hisoblagan) natijasi: qolgan urinishlar soni yoki yopilganlik. */
    YuzplusException fail(String login, Instant now) {
        int failed = roles.platform(() -> jdbc.sql("SELECT failed_count FROM platform.login_throttle WHERE login = :l")
                .param("l", login)
                .query(Integer.class)
                .optional())
                .orElse(MAX_ATTEMPTS);
        if (failed >= MAX_ATTEMPTS) {
            return lock(login, now);
        }
        return YuzplusException.unauthorized("auth.badCredentialsLeft", MAX_ATTEMPTS - failed);
    }

    private YuzplusException lock(String login, Instant now) {
        Instant until = now.plus(LOCK);
        roles.platform(() -> jdbc.sql("""
                INSERT INTO platform.login_throttle AS t (login, failed_count, locked_until, updated_at) VALUES (:l, 0, :until, :now)
                ON CONFLICT (login) DO UPDATE SET failed_count = 0, locked_until = :until, updated_at = :now""")
                .param("l", login)
                .param("until", Timestamp.from(until))
                .param("now", Timestamp.from(now))
                .update());
        return locked(until, now);
    }

    void reset(String login) {
        roles.platform(() -> jdbc.sql("DELETE FROM platform.login_throttle WHERE login = :l").param("l", login).update());
    }

    private static YuzplusException locked(Instant until, Instant now) {
        long minutes = Math.max(1, (Duration.between(now, until).toSeconds() + 59) / 60);
        return new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "auth.locked", minutes);
    }

    private record Row(int failed, Timestamp lockedUntil) {}
}
