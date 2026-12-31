package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** INT-0: «Ulanishni tekshirish» — filial × provayder boʻyicha daqiqasiga 1 marta. */
class CheckThrottleTest {

    @Test
    void oncePerMinutePerKey() {
        CheckThrottle t = new CheckThrottle(Duration.ofMinutes(1));
        Instant t0 = Instant.parse("2026-12-22T10:00:00Z");
        assertThat(t.tryAcquire("1:5:ASL_BELGISI", t0)).isTrue();
        assertThat(t.tryAcquire("1:5:ASL_BELGISI", t0.plusSeconds(30))).isFalse();
        assertThat(t.tryAcquire("1:6:ASL_BELGISI", t0.plusSeconds(30))).isTrue(); // boshqa filial — alohida
        assertThat(t.tryAcquire("2:5:ASL_BELGISI", t0.plusSeconds(30))).isTrue(); // boshqa kompaniya — alohida
        assertThat(t.tryAcquire("1:5:ASL_BELGISI", t0.plusSeconds(59))).isFalse();
        assertThat(t.tryAcquire("1:5:ASL_BELGISI", t0.plusSeconds(60))).isTrue();
    }

    @Test
    void retryAfterPeeksWithoutConsuming() {
        CheckThrottle t = new CheckThrottle(Duration.ofMinutes(1));
        Instant t0 = Instant.parse("2026-12-22T10:00:00Z");
        assertThat(t.retryAfter("k", t0)).isEmpty();
        assertThat(t.retryAfter("k", t0)).isEmpty(); // koʻrish sarflamaydi
        assertThat(t.tryAcquire("k", t0)).isTrue();
        assertThat(t.retryAfter("k", t0.plusSeconds(15))).contains(Duration.ofSeconds(45));
        assertThat(t.retryAfter("k", t0.plusSeconds(60))).isEmpty();
    }

    @Test
    void zeroIntervalIsOff() {
        CheckThrottle t = new CheckThrottle(Duration.ZERO);
        Instant now = Instant.now();
        assertThat(t.tryAcquire("k", now)).isTrue();
        assertThat(t.tryAcquire("k", now)).isTrue();
    }
}
