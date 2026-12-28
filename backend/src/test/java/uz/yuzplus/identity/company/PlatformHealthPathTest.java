package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SA-KARKAS: «Platforma holati» xatolar roʻyxatida yoʻldagi raqamli segmentlar {id} ga almashadi (guruhlash aniqroq). */
class PlatformHealthPathTest {

    @Test
    void numericSegmentsBecomeId() {
        assertThat(PlatformHealthController.normalizePath("GET /api/orders/123")).isEqualTo("GET /api/orders/{id}");
        assertThat(PlatformHealthController.normalizePath("POST /api/orders/123/lines/7/confirm"))
                .isEqualTo("POST /api/orders/{id}/lines/{id}/confirm");
        assertThat(PlatformHealthController.normalizePath("GET /api/orders/12?x=1")).isEqualTo("GET /api/orders/{id}?x=1");
    }

    @Test
    void mixedSegmentsStay() {
        assertThat(PlatformHealthController.normalizePath("GET /api/v2/reports")).isEqualTo("GET /api/v2/reports");
        assertThat(PlatformHealthController.normalizePath("GET /api/docs/BY-TSH-000355")).isEqualTo("GET /api/docs/BY-TSH-000355");
        assertThat(PlatformHealthController.normalizePath("GET /api/sinov-holat")).isEqualTo("GET /api/sinov-holat");
        assertThat(PlatformHealthController.normalizePath(null)).isNull();
    }
}
