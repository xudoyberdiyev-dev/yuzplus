package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** XV-15: foydalanuvchi boʻyicha daqiqalik chegara; ogʻir soʻrovlar roʻyxati. */
class RateLimitsTest {

    @Test
    void perUserPerMinute() {
        AtomicLong now = new AtomicLong(1_000_000_000L);
        RateLimits limits = new RateLimits(now::get);
        for (int i = 0; i < 3; i++) {
            assertThat(limits.tryAcquire("heavy", "ali", 3)).isTrue();
        }
        assertThat(limits.tryAcquire("heavy", "ali", 3)).isFalse();
        assertThat(limits.tryAcquire("heavy", "vali", 3)).isTrue();
        assertThat(limits.tryAcquire("telemetry", "ali", 3)).isTrue();
        now.addAndGet(60_000);
        assertThat(limits.tryAcquire("heavy", "ali", 3)).isTrue();
    }

    @Test
    void heavyPaths() {
        assertThat(HeavyRequestLimit.heavy("/api/reports/sales/export")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/orders/15/client-docs/zip")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/orders/15/invoice/xlsx")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/avg-sales/order-list.xlsx")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/orders/15")).isFalse();
        assertThat(HeavyRequestLimit.heavy("/api/orders")).isFalse();
    }
}
