package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** XV-15: foydalanuvchi boʻyicha daqiqalik chegara. */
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
    void secondsToNextWindow() {
        AtomicLong now = new AtomicLong(60_000L * 100);
        RateLimits limits = new RateLimits(now::get);
        assertThat(limits.secondsToNextWindow()).isEqualTo(60);
        now.addAndGet(17_500);
        assertThat(limits.secondsToNextWindow()).isEqualTo(43);
        now.addAndGet(42_499);
        assertThat(limits.secondsToNextWindow()).isEqualTo(1);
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

    /** Super admin: platforma hisobi sessiyadagi kompaniyaga bogʻliq emas va kompaniya kalitlari bilan toʻqnashmaydi. */
    @Test
    void platformAcrossCompanies() {
        RateLimits limits = new RateLimits(() -> 1_000_000_000L);
        uz.yuzplus.shared.tenant.Tenant b = new uz.yuzplus.shared.tenant.Tenant(2, "c_0002");
        uz.yuzplus.shared.tenant.TenantContext.runAs(uz.yuzplus.shared.tenant.Tenant.DEFAULT,
                () -> assertThat(limits.tryAcquirePlatform("heavy", "admin:7", 1)).isTrue());
        uz.yuzplus.shared.tenant.TenantContext.runAs(b, () -> {
            assertThat(limits.tryAcquirePlatform("heavy", "admin:7", 1)).isFalse();
            assertThat(limits.tryAcquire("heavy", "admin:7", 1)).isTrue();
        });
    }
}
