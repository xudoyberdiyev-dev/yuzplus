package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.security.Actor;

/** XV-11: bitta xodim cheksiz SSE ulanish ocha olmaydi — chegaradan oshsa eng eskisi yopiladi. */
class NotificationStreamLimitTest {

    @Test
    void oldestConnectionIsClosedAboveLimit() throws Exception {
        NotificationStream stream = new NotificationStream();
        try {
            Actor me = new Actor(42L, 1L, false);
            Actor other = new Actor(43L, 1L, false);
            for (int i = 0; i < NotificationStream.MAX_PER_EMPLOYEE + 3; i++) {
                stream.subscribe(me);
            }
            stream.subscribe(other);
            stream.awaitSent();
            assertThat(stream.subscribers(42L)).isEqualTo(NotificationStream.MAX_PER_EMPLOYEE);
            assertThat(stream.subscribers(43L)).isEqualTo(1);
        } finally {
            stream.shutdown();
        }
    }
}
