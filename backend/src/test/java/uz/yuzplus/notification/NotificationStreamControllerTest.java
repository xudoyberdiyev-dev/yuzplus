package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.LiveSessionCheck;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** /stream: seans tekshiruvi bor-u iz olinmasa — oqim izsiz ochilmaydi (401); tekshiruv bean’i yoʻq boʻlsa — avvalgidek ochiladi. */
class NotificationStreamControllerTest {

    private static final Actor ME = new Actor(42L, 1L, false);

    private static NotificationController controller(NotificationStream stream, LiveSessionCheck check) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (check != null) {
            beans.addBean("liveSessionCheck", check);
        }
        return new NotificationController(null, () -> Optional.of(ME), stream, null, beans.getBeanProvider(LiveSessionCheck.class));
    }

    private static LiveSessionCheck capturing(Optional<LiveSessionCheck.Ticket> ticket) {
        return new LiveSessionCheck() {
            @Override
            public Optional<Ticket> capture(HttpServletRequest request, long employeeId) {
                return ticket;
            }

            @Override
            public Set<Ticket> stale(Collection<Ticket> tickets) {
                return Set.of();
            }
        };
    }

    @Test
    void noTicketRejectsStream() throws Exception {
        NotificationStream stream = new NotificationStream();
        try {
            NotificationController c = controller(stream, capturing(Optional.empty()));
            TenantContext.runAs(Tenant.DEFAULT, () -> assertThatThrownBy(
                    () -> c.stream(new MockHttpServletRequest(), new MockHttpServletResponse()))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED)));
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(ME.employeeId()))).isZero();
        } finally {
            stream.shutdown();
        }
    }

    @Test
    void ticketOrNoCheckBeanOpensStream() throws Exception {
        NotificationStream stream = new NotificationStream();
        try {
            LiveSessionCheck.Ticket ticket = new LiveSessionCheck.Ticket(1L, ME.employeeId(), "s-1", null, "iz");
            NotificationController withCheck = controller(stream, capturing(Optional.of(ticket)));
            NotificationController withoutCheck = controller(stream, null);
            TenantContext.runAs(Tenant.DEFAULT, () -> {
                assertThat(withCheck.stream(new MockHttpServletRequest(), new MockHttpServletResponse())).isNotNull();
                assertThat(withoutCheck.stream(new MockHttpServletRequest(), new MockHttpServletResponse())).isNotNull();
            });
            stream.awaitSent();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(ME.employeeId()))).isEqualTo(2);
        } finally {
            stream.shutdown();
        }
    }
}
