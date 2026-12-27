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

    /** SA0-1: bir xil foydalanuvchi kaliti ikki kompaniyada — chegaralar alohida. */
    @Test
    void perCompany() {
        RateLimits limits = new RateLimits(() -> 1_000_000_000L);
        uz.yuzplus.shared.tenant.Tenant b = new uz.yuzplus.shared.tenant.Tenant(2, "c_0002");
        uz.yuzplus.shared.tenant.TenantContext.runAs(uz.yuzplus.shared.tenant.Tenant.DEFAULT, () -> {
            assertThat(limits.tryAcquire("heavy", "7", 1)).isTrue();
            assertThat(limits.tryAcquire("heavy", "7", 1)).isFalse();
        });
        uz.yuzplus.shared.tenant.TenantContext.runAs(b, () -> assertThat(limits.tryAcquire("heavy", "7", 1)).isTrue());
    }

    @Test
    void heavyPaths() {
        assertThat(HeavyRequestLimit.heavy("/api/reports/sales/export")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/orders/15/client-docs/zip")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/orders/15/invoice/xlsx")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/avg-sales/order-list.xlsx")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/products/import")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/products/import/read")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/products/import/check")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/counterparties/import")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/counterparties/import/read")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/counterparties/import/check")).isTrue();
        assertThat(HeavyRequestLimit.heavy("/api/migration/runs/7/apply")).isTrue();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/migration/runs")).isTrue();
        assertThat(HeavyRequestLimit.heavy("GET", "/api/migration/runs")).isFalse();
        assertThat(HeavyRequestLimit.heavy("/api/migration/runs/7/reconcile")).isFalse();
        assertThat(HeavyRequestLimit.heavy("/api/orders/15")).isFalse();
        assertThat(HeavyRequestLimit.heavy("/api/orders")).isFalse();
    }
}
