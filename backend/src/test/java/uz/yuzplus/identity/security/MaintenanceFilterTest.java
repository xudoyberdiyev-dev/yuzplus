package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** SA6-5: texnik ishlar davomida ochiq yoʻllar — faqat aniq roʻyxat; oʻxshash nomlar, katta harf va qoʻsh qiya chiziq — yopiq. */
class MaintenanceFilterTest {

    @Test
    void onlyAllowListIsOpen() {
        for (String open : List.of("/api/platform/login", "/api/platform/maintenance", "/api/platform/maintenance/5/end", "/api/auth/csrf",
                "/api/auth/logout", "/actuator/health", "/actuator/health/liveness", "/error")) {
            assertThat(MaintenanceFilter.open(open)).as(open).isTrue();
        }
        for (String closed : List.of("/api/auth/login", "/api/auth/me", "/api/mobile/auth/login", "/api/mobile/deliveries", "/api/platformx",
                "/api/platform-x/a", "/API/platform/login", "//api/platform/login", "/api/screen/board", "/api/announcements",
                "/actuator", "/actuator/metrics", "/actuator/prometheus", "/actuator/info", "/actuator/healthx", "/actuatorx",
                "/api/auth/csrf/x", "/", "")) {
            assertThat(MaintenanceFilter.open(closed)).as(closed).isFalse();
        }
    }
}
