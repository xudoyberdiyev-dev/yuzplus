package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;

/** MON-2: server xatolari chegarasi va baza hajmi — bitta «🔴» xabar, takror yoʻq, tuzalganda bitta «✅». */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@Import(TestcontainersConfig.class)
class HealthAlertsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    SystemErrors errors;

    private long recent() {
        return jdbc.sql("SELECT count(*) FROM system_error WHERE occurred_at > now() - interval '10 minutes'").query(Long.class).single();
    }

    @Test
    void errorsThresholdAlertsOnceAndRecovers() {
        String marker = "mon-it-" + UUID.randomUUID();
        // Boshqa testlar ham xato yozishi mumkin — chegara hozirgi sondan 5 ta yuqori
        HealthAlerts alerts = new HealthAlerts(jdbc, errors, true, 10, recent() + 5, 0, 85);
        assertThat(alerts.check()).isEmpty();
        for (int i = 0; i < 5; i++) {
            jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/x', 'java.lang.IllegalStateException', :m)")
                    .param("m", marker)
                    .update();
        }
        assertThat(alerts.check()).singleElement().asString().startsWith("🔴").contains("server xatosi");
        assertThat(alerts.check()).isEmpty();
        jdbc.sql("DELETE FROM system_error WHERE message = :m").param("m", marker).update();
        assertThat(alerts.check()).singleElement().asString().startsWith("✅");
        assertThat(alerts.check()).isEmpty();
    }

    @Test
    void dbSizeOverLimitAlerts() {
        HealthAlerts alerts = new HealthAlerts(jdbc, errors, true, 10, Long.MAX_VALUE, 1, 85);
        assertThat(alerts.check()).singleElement().asString().startsWith("🟠").contains("baza hajmi");
        assertThat(alerts.check()).isEmpty();
        assertThat(new HealthAlerts(jdbc, errors, true, 10, Long.MAX_VALUE, 0, 85).check()).isEmpty();
    }
}
