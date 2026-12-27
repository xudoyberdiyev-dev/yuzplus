package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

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

    @Test
    void pathIsDecodedAndNormalised() {
        assertThat(path("/api/notifications/str%65am")).isEqualTo(SupportSessionFilter.STREAM);
        assertThat(path("/api/notifications/stream;jsessionid=1")).isEqualTo(SupportSessionFilter.STREAM);
        assertThat(path("/api//notifications//stream/")).isEqualTo(SupportSessionFilter.STREAM);
        assertThat(path("/api/auth/support%2Dsession")).isEqualTo(SecurityConfig.SUPPORT_REDEEM);
        assertThat(SupportSessionFilter.normalize("")).isEqualTo("/");
    }

    @Test
    void exportsAndDownloadsRecognised() {
        assertThat(SupportSessionFilter.isExport("/api/reports/sales/export")).isTrue();
        assertThat(SupportSessionFilter.isExport("/api/company/legal/5/pdf")).isTrue();
        assertThat(SupportSessionFilter.isExport("/api/files/hisobot.XLSX")).isTrue();
        assertThat(SupportSessionFilter.isExport("/api/reports/sales")).isFalse();
        assertThat(SupportSessionFilter.isExport("/api/exports")).isFalse();
    }

    private static String path(String uri) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", uri);
        return SupportSessionFilter.pathOf(r);
    }
}
