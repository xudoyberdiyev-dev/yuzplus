package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.EmployeeSessionsEnded;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** Seanslar tugatilgach xodimning ochiq oynalari yopiladi — boshqa xodim va boshqa kompaniyadagi xuddi shu id ga tegilmaydi. */
class NotificationStreamSessionsTest {

    private static final Tenant B = new Tenant(2, "c_0002");

    @Test
    void sessionsEndedClosesOnlyThatEmployeeInThatCompany() throws Exception {
        NotificationStream stream = new NotificationStream();
        try {
            TenantContext.runAs(Tenant.DEFAULT, () -> {
                stream.subscribe(new Actor(42L, 1L, true));
                stream.subscribe(new Actor(42L, 1L, true));
                stream.subscribe(new Actor(43L, 1L, false));
            });
            TenantContext.runAs(B, () -> stream.subscribe(new Actor(42L, 1L, false)));
            stream.awaitSent();

            // tranzaksiyasiz — darhol (fallbackExecution)
            stream.onSessionsEnded(new EmployeeSessionsEnded(Tenant.DEFAULT.companyId(), 42L));
            stream.awaitSent();

            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(42L))).isZero();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(43L))).isEqualTo(1);
            assertThat(TenantContext.callAs(B, () -> stream.subscribers(42L))).isEqualTo(1);
            // yopilgan ulanish endi mavzu signalini olmaydi va xato bermaydi
            TenantContext.runAs(Tenant.DEFAULT, () -> stream.broadcast("orders", 2L));
            stream.awaitSent();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(42L))).isZero();
        } finally {
            stream.shutdown();
        }
    }
}
