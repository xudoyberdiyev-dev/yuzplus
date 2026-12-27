package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SafePathsTest {

    @Test
    void hidesOneTimeLinkValues() {
        assertThat(SafePaths.safeUri("/api/platform/invite/abc/accept")).isEqualTo("/api/platform/invite/…").doesNotContain("abc");
        assertThat(SafePaths.safeUri("/api/platform/invite/abc")).isEqualTo("/api/platform/invite/…");
        assertThat(SafePaths.safeUri("/api/platform/password/reset/tok_9-x")).isEqualTo("/api/platform/password/reset/…");
    }

    @Test
    void keepsOrdinaryPaths() {
        for (String uri : new String[] {"/api/orders/15", "/api/platform/staff/invites/5/resend", "/api/platform/staff/7/password-reset",
                "/api/employees/3/reset-password", "/api/platform/messages/X/reset", "/api/platform/invite/"}) {
            assertThat(SafePaths.safeUri(uri)).isEqualTo(uri);
        }
        assertThat(SafePaths.safeUri(null)).isNull();
    }
}
