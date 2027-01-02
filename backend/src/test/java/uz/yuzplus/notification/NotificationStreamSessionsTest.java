package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.EmployeeSessionsEnded;
import uz.yuzplus.shared.security.LiveSessionCheck;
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

    /** Heartbeat tekshiruvi: faqat yaroqsiz deb topilgan iz bilan ochilgan ulanish yopiladi; izsiz ulanishga tegilmaydi. */
    @Test
    void staleTicketClosesOnlyItsStream() throws Exception {
        NotificationStream stream = new NotificationStream();
        LiveSessionCheck.Ticket gone = new LiveSessionCheck.Ticket(1L, 42L, "s-1", null, "iz");
        LiveSessionCheck.Ticket alive = new LiveSessionCheck.Ticket(1L, 43L, "s-2", null, "iz");
        LiveSessionCheck.Ticket otherCompany = new LiveSessionCheck.Ticket(2L, 42L, "s-3", null, "iz");
        java.util.List<java.util.Collection<LiveSessionCheck.Ticket>> asked = new java.util.ArrayList<>();
        stream.setSessionCheck(new LiveSessionCheck() {
            @Override
            public java.util.Optional<Ticket> capture(jakarta.servlet.http.HttpServletRequest request, long employeeId) {
                return java.util.Optional.empty();
            }

            @Override
            public java.util.Set<Ticket> stale(java.util.Collection<Ticket> tickets) {
                asked.add(tickets);
                return java.util.Set.of(gone);
            }
        });
        try {
            TenantContext.runAs(Tenant.DEFAULT, () -> {
                stream.subscribe(new Actor(42L, 1L, true), gone);
                stream.subscribe(new Actor(42L, 1L, true), gone);
                stream.subscribe(new Actor(43L, 1L, false), alive);
                stream.subscribe(new Actor(44L, 1L, false));
            });
            TenantContext.runAs(B, () -> stream.subscribe(new Actor(42L, 1L, false), otherCompany));
            stream.awaitSent();

            stream.verifySessions();
            stream.awaitSent();

            // bitta partiyali chaqiruv, takroriy iz bir marta
            assertThat(asked).hasSize(1);
            assertThat(asked.get(0)).containsExactlyInAnyOrder(gone, alive, otherCompany);
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(42L))).isZero();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(43L))).isEqualTo(1);
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(44L))).isEqualTo(1);
            assertThat(TenantContext.callAs(B, () -> stream.subscribers(42L))).isEqualTo(1);
        } finally {
            stream.shutdown();
        }
    }
}
