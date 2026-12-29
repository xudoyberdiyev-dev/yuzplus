package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SafePathsTest {

    @Test
    void pathTemplateReplacesIdsAndDropsQuery() {
        assertThat(SafePaths.pathTemplate("/api/orders/123/lines")).isEqualTo("/api/orders/{id}/lines");
        assertThat(SafePaths.pathTemplate("/api/orders/123/lines?token=abc&phone=998901234567")).isEqualTo("/api/orders/{id}/lines");
        assertThat(SafePaths.pathTemplate("/api/customers/3f2b6c1e-8a4d-4f7e-9b2a-1c3d5e7f9a0b")).isEqualTo("/api/customers/{id}");
        assertThat(SafePaths.pathTemplate("/api/platform/invite/abcSECRET123/accept")).isEqualTo("/api/platform/invite/{id}/accept");
        assertThat(SafePaths.pathTemplate("/api/platform/invite/onlylowercasetoken")).isEqualTo("/api/platform/invite/{id}");
        assertThat(SafePaths.pathTemplate("/api/platform/password/reset/tok_9-x")).isEqualTo("/api/platform/password/reset/{id}");
        assertThat(SafePaths.pathTemplate("/api/docs/BY-TSH-000355/print")).isEqualTo("/api/docs/{id}/print");
        assertThat(SafePaths.pathTemplate("/api/search/%D0%90%D0%BB%D0%B8")).isEqualTo("/api/search/{id}");
        assertThat(SafePaths.pathTemplate("/api/x/" + "a".repeat(41))).isEqualTo("/api/x/{id}");
        assertThat(SafePaths.pathTemplate("/api/x/abcdefghijklmnop;jsessionid=S1")).isEqualTo("/api/x/abcdefghijklmnop");
        assertThat(SafePaths.pathTemplate("/api/x/9;jsessionid=S1#f")).isEqualTo("/api/x/{id}");
        assertThat(SafePaths.pathTemplate("/api/price-type-customers/default-payment-type")).isEqualTo("/api/price-type-customers/default-payment-type");
        assertThat(SafePaths.pathTemplate("/api//x/")).isEqualTo("/api//x/");
        assertThat(SafePaths.pathTemplate(null)).isNull();
    }

    @Test
    void hidesOneTimeLinkValues() {
        assertThat(SafePaths.safeUri("/api/platform/invite/abc/accept")).isEqualTo("/api/platform/invite/REDACTED/accept")
                .doesNotContain("abc");
        assertThat(SafePaths.safeUri("/api/platform/invite/abc")).isEqualTo("/api/platform/invite/REDACTED");
        assertThat(SafePaths.safeUri("/api/platform/password/reset/tok_9-x")).isEqualTo("/api/platform/password/reset/REDACTED");
        assertThat(SafePaths.safeUri("/admin/invite/abc?x=1")).isEqualTo("/admin/invite/REDACTED?x=1");
        assertThat(SafePaths.safeUri("/admin/reset/abc")).isEqualTo("/admin/reset/REDACTED");
    }

    @Test
    void hidesSecretQueryParameters() {
        assertThat(SafePaths.safeUri("/api/x?token=abc&page=2")).isEqualTo("/api/x?token=REDACTED&page=2");
        assertThat(SafePaths.safeUri("/api/x?page=2&access_token=abc")).isEqualTo("/api/x?page=2&access_token=REDACTED");
        assertThat(SafePaths.safeUri("/api/x?X-Amz-Signature=ff&X-Amz-Credential=AK/1/s3&sig=1&api_key=k&secret=s&password=p&otp=1&ticket=t"))
                .isEqualTo("/api/x?X-Amz-Signature=REDACTED&X-Amz-Credential=REDACTED&sig=REDACTED&api_key=REDACTED&secret=REDACTED"
                        + "&password=REDACTED&otp=REDACTED&ticket=REDACTED");
        assertThat(SafePaths.safeUri("/api/x?TOKEN=abc")).isEqualTo("/api/x?TOKEN=REDACTED");
    }

    @Test
    void hidesBracketedSecretParameters() {
        assertThat(SafePaths.safeUri("/api/x?filter[token]=abc&page=2")).isEqualTo("/api/x?filter[token]=REDACTED&page=2");
        assertThat(SafePaths.safeUri("/api/x?filter%5Btoken%5D=abc&p=1")).isEqualTo("/api/x?filter%5Btoken%5D=REDACTED&p=1");
        assertThat(SafePaths.safeUri("/api/x?a[b][api_key][]=k")).isEqualTo("/api/x?a[b][api_key][]=REDACTED");
        assertThat(SafePaths.safeUri("/api/x?filter[name]=a&sort[code]=b")).isEqualTo("/api/x?filter[name]=a&sort[code]=b");
    }

    @Test
    void keyAndTicketAreMaskedBroadlyOnPurpose() {
        // Ataylab ortiqcha: faqat log yozuvi
        assertThat(SafePaths.safeUri("/api/x?sort_key=name&monkey=1")).isEqualTo("/api/x?sort_key=REDACTED&monkey=REDACTED");
    }

    @Test
    void keepsOrdinaryPaths() {
        for (String uri : new String[] {"/api/orders/15", "/api/platform/staff/invites/5/resend", "/api/platform/staff/7/password-reset",
                "/api/employees/3/reset-password", "/api/platform/messages/X/reset", "/api/platform/invite/",
                "/api/products?q=aspirin&page=2&code=A1&design=x", "/api/tokens/5"}) {
            assertThat(SafePaths.safeUri(uri)).isEqualTo(uri);
        }
        assertThat(SafePaths.safeUri(null)).isNull();
    }
}
