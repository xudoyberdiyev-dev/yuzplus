package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.UniqueCodes;
import uz.yuzplus.identity.security.YuzplusPrincipal;

/** Push qabul qiluvchilari: faqat faol xodimning faol qurilma tokenlari. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PushRecipientsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PushSender push;

    @Autowired
    DeviceController devices;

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

    private void register(long employee, String token) {
        var principal = new YuzplusPrincipal(employee, "sinov", "Sinov Haydovchi", "DRIVER", "Haydovchi", null, false, Set.of(), false);
        SecurityContextHolder.getContext()
                .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, AuthorityUtils.NO_AUTHORITIES));
        try {
            devices.register(new DeviceController.DeviceRequest(token, DeviceController.Platform.ANDROID));
        } finally {
            SecurityContextHolder.clearContext();
        }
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

    /** Xodimga koʻpi bilan 10 ta qurilma: eng eski ishlatilgani oʻchadi, boshqa xodimnikiga tegilmaydi. */
    @Test
    void oldestDeviceIsDroppedOverLimit() {
        long me = driver();
        long other = driver();
        String foreign = "ExponentPushToken[" + UUID.randomUUID() + "]";
        device(other, foreign);
        List<String> mine = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String t = "ExponentPushToken[" + UUID.randomUUID() + "]";
            mine.add(t);
            device(me, t);
            jdbc.sql("UPDATE device_token SET last_seen_at = now() - make_interval(hours => :h) WHERE token = :t").param("h", 20 - i).param("t", t)
                    .update();
        }
        String fresh = "ExponentPushToken[" + UUID.randomUUID() + "]";
        register(me, fresh);
        List<String> expected = new java.util.ArrayList<>(mine.subList(3, 12));
        expected.add(fresh);
        assertThat(push.tokens(List.of(me))).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(push.tokens(List.of(other))).containsExactly(foreign);
        // Mavjud qurilmani qayta roʻyxatdan oʻtkazish hech kimni siqib chiqarmaydi
        register(me, mine.get(3));
        assertThat(push.tokens(List.of(me))).containsExactlyInAnyOrderElementsOf(expected);
    }
}
