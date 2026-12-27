package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SA5-2: audit uchun API guruhi — raqamli id va uzun tokenlar yoziladi emas. */
class SupportSessionFilterTest {

    @Test
    void groupDropsIdsAndLongSegments() {
        assertThat(SupportSessionFilter.group("/api/sales/orders/123/lines")).isEqualTo("sales/orders");
        assertThat(SupportSessionFilter.group("/api/support/tickets")).isEqualTo("support/tickets");
        assertThat(SupportSessionFilter.group("/api/42/x")).isEqualTo("x");
        assertThat(SupportSessionFilter.group("/api/auth/" + "a".repeat(50))).isEqualTo("auth");
        assertThat(SupportSessionFilter.group("/api/")).isEqualTo("-");
        assertThat(SupportSessionFilter.group("/api/a b/c")).isEqualTo("a_b/c");
    }
}
