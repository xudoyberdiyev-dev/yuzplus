package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * MON-2: server xatolari chegarasi va baza hajmi — bitta «🔴» xabar, takror yoʻq, tuzalganda bitta «✅».
 *
 * <p>Tekshiruv har doim kompaniya kontekstisiz alohida oqimda chaqiriladi — xuddi rejali ijrochidagidek (qatʼiy rejim:
 * kontekstsiz soʻrov boʻsh sxemaga tushadi). Baza rollari bilan — {@link HealthAlertsRolesIT}.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@Import(TestcontainersConfig.class)
class HealthAlertsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    SystemErrors errors;

    @Autowired
    Tenants tenants;

    private long recent() {
        return jdbc.sql("SELECT count(*) FROM system_error WHERE occurred_at > now() - interval '10 minutes'").query(Long.class).single();
    }

    /** Rejali oqim kabi: kompaniya konteksti yoʻq (test metodi oqimidagi 1-kompaniya uzatilmaydi). */
    static <T> T bare(Supplier<T> task) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                assertThat(TenantContext.current()).isEmpty();
                return task.get();
            }, r -> Thread.ofPlatform().start(r)).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    private HealthAlerts alerts(long threshold, long sizeLimitMb) {
        return new HealthAlerts(jdbc, errors, tenants, true, 10, threshold, sizeLimitMb, 85);
    }

    private static List<String> check(HealthAlerts alerts) {
        return bare(alerts::check);
    }

    @Test
    void strictWithoutContextHealthyDbNoFalseAlert() {
        // test haqiqatan qatʼiy rejimda: kontekstsiz toʻgʻridan-toʻgʻri soʻrov yiqiladi
        AtomicReference<RuntimeException> raw = new AtomicReference<>();
        bare(() -> {
            try {
                jdbc.sql("SELECT count(*) FROM system_error").query(Long.class).single();
            } catch (RuntimeException e) {
                raw.set(e);
            }
            return null;
        });
        assertThat(raw.get()).as("kontekstsiz soʻrov qatʼiy rejimda yiqilishi kerak").isNotNull();

        HealthAlerts alerts = alerts(Long.MAX_VALUE, 0);
        assertThat(check(alerts)).as("sogʻlom baza — «baza ishlamayapti» yoʻq").isEmpty();
        assertThat(check(alerts)).isEmpty();
        assertThat(check(alerts(Long.MAX_VALUE, Long.MAX_VALUE / 1000))).isEmpty();
    }

    @Test
    void errorsThresholdAlertsOnceAndRecovers() {
        String marker = "mon-it-" + UUID.randomUUID();
        // Boshqa testlar ham xato yozishi mumkin — chegara hozirgi sondan 5 ta yuqori
        HealthAlerts alerts = alerts(recent() + 5, 0);
        assertThat(check(alerts)).isEmpty();
        for (int i = 0; i < 5; i++) {
            jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/x', 'java.lang.IllegalStateException', :m)")
                    .param("m", marker)
                    .update();
        }
        assertThat(check(alerts)).singleElement().asString().startsWith("🔴").contains("server xatosi");
        assertThat(check(alerts)).isEmpty();
        jdbc.sql("DELETE FROM system_error WHERE message = :m").param("m", marker).update();
        assertThat(check(alerts)).singleElement().asString().startsWith("✅");
        assertThat(check(alerts)).isEmpty();
    }

    @Test
    void dbSizeOverLimitAlerts() {
        HealthAlerts alerts = alerts(Long.MAX_VALUE, 1);
        assertThat(check(alerts)).singleElement().asString().startsWith("🟠").contains("baza hajmi");
        assertThat(check(alerts)).isEmpty();
        assertThat(check(alerts(Long.MAX_VALUE, 0))).isEmpty();
    }

    @Test
    void realDbOutageStillAlerts() {
        DriverManagerDataSource dead = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/yoq?connectTimeout=2", "x", "x");
        JdbcClient deadJdbc = JdbcClient.create(dead);
        HealthAlerts alerts = new HealthAlerts(deadJdbc, errors, new Tenants(deadJdbc), true, 10, 1, 1, 85);
        assertThat(check(alerts)).singleElement().asString().startsWith("🔴").contains("baza javob bermayapti");
        assertThat(check(alerts)).isEmpty();
    }
}
