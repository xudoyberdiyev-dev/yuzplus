package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.error.YuzplusException;

/** XH-3: IP boʻyicha kirish cheklovi — chegara, oyna, yopilish muddati, boshqa manzillar taʼsirlanmaydi. */
class LoginIpThrottleTest {

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-21T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MutableClock clock = new MutableClock();
    private final LoginIpThrottle throttle = new LoginIpThrottle(clock);

    private static final String IP = "203.0.113.7";

    private void spray(String ip, int n) {
        for (int i = 0; i < n; i++) {
            throttle.fail(ip, "user" + (i % LoginIpThrottle.MIN_LOGINS));
        }
    }

    @Test
    void locksIpAfterManyFailuresOnManyLoginsAndUnlocksAfterLock() {
        spray(IP, LoginIpThrottle.MAX_FAILURES - 1);
        assertThatCode(() -> throttle.checkNotLocked(IP)).doesNotThrowAnyException();
        assertThat(throttle.fail(IP, "user0")).isTrue();
        assertThatThrownBy(() -> throttle.checkNotLocked(IP))
                .isInstanceOf(YuzplusException.class)
                .hasMessageContaining("auth.ipLocked");
        // boshqa manzil taʼsirlanmaydi
        assertThatCode(() -> throttle.checkNotLocked("198.51.100.2")).doesNotThrowAnyException();

        clock.now = clock.now.plus(LoginIpThrottle.LOCK).plusSeconds(1);
        assertThatCode(() -> throttle.checkNotLocked(IP)).doesNotThrowAnyException();
    }

    @Test
    void manyFailuresOnFewLoginsDoNotLockIp() {
        for (int i = 0; i < LoginIpThrottle.MAX_FAILURES * 2; i++) {
            assertThat(throttle.fail(IP, "user" + (i % (LoginIpThrottle.MIN_LOGINS - 1)))).isFalse();
        }
        assertThatCode(() -> throttle.checkNotLocked(IP)).doesNotThrowAnyException();
    }

    @Test
    void oldFailuresOutsideWindowAreForgotten() {
        spray(IP, LoginIpThrottle.MAX_FAILURES - 1);
        clock.now = clock.now.plus(LoginIpThrottle.WINDOW).plus(Duration.ofSeconds(1));
        assertThat(throttle.fail(IP, "user0")).isFalse();
        assertThatCode(() -> throttle.checkNotLocked(IP)).doesNotThrowAnyException();
    }

    @Test
    void localAndPrivateAddressesAreNotLimited() {
        for (String ip : new String[] {null, "127.0.0.1", "10.1.2.3", "192.168.0.5", "172.20.0.1", "100.64.3.4", "::1", "fd00::1"}) {
            spray(ip, LoginIpThrottle.MAX_FAILURES * 2);
            assertThatCode(() -> throttle.checkNotLocked(ip)).doesNotThrowAnyException();
        }
        assertThat(LoginIpThrottle.limited("203.0.113.7")).isTrue();
        assertThat(LoginIpThrottle.limited("172.32.0.1")).isTrue();
        assertThat(LoginIpThrottle.limited("2001:db8::1")).isTrue();
    }
}
