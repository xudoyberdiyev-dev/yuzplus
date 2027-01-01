package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;

/** Push qabul qiluvchilari: faqat faol xodimning faol qurilma tokenlari. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PushRecipientsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PushSender push;

    private long driver() {
        String login = "p" + UniqueCodes.hex(8);
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, status, must_change_password)
                SELECT :l, 'Sinov Haydovchi', id, 'x', 'ACTIVE', false FROM role WHERE code = 'DRIVER' RETURNING id""")
                .param("l", login)
                .query(Long.class)
                .single();
    }

    private void device(long employee, String token) {
        jdbc.sql("INSERT INTO device_token (employee_id, token, platform) VALUES (:e, :t, 'ANDROID')").param("e", employee).param("t", token).update();
    }

    @Test
    void blockedEmployeeGetsNoPush() {
        long active = driver();
        long blocked = driver();
        String t1 = "ExponentPushToken[" + UUID.randomUUID() + "]";
        String t2 = "ExponentPushToken[" + UUID.randomUUID() + "]";
        device(active, t1);
        device(blocked, t2);
        assertThat(push.tokens(List.of(active, blocked))).containsExactly(t1, t2);
        jdbc.sql("UPDATE employee SET status = 'BLOCKED' WHERE id = :id").param("id", blocked).update();
        assertThat(push.tokens(List.of(active, blocked))).containsExactly(t1);
        assertThat(push.tokens(List.of(blocked))).isEmpty();
    }
}
