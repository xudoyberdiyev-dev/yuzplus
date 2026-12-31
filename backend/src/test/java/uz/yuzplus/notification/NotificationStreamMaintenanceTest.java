package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.security.Actor;

/** SA6-5: texnik ishlar yoqilganda navbatdagi ping siklida ochiq SSE ulanishlar yopiladi; rejim yoʻq — ochiq qoladi. */
class NotificationStreamMaintenanceTest {

    @Test
    void openStreamsAreClosedWhenMaintenanceStarts() throws Exception {
        NotificationStream stream = new NotificationStream();
        AtomicBoolean on = new AtomicBoolean(false);
        stream.setMaintenance(on::get);
        try {
            stream.subscribe(new Actor(42L, 1L, false));
            stream.subscribe(new Actor(42L, 1L, false));
            stream.awaitSent();
            stream.heartbeat();
            stream.awaitSent();
            assertThat(stream.subscribers(42L)).isEqualTo(2);

            on.set(true);
            stream.heartbeat();
            stream.awaitSent();
            assertThat(stream.subscribers(42L)).isZero();
        } finally {
            stream.shutdown();
        }
    }
}
