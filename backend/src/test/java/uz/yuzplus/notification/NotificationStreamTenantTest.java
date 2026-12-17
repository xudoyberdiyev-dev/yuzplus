package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** SA0-1 (7a-4): bir xil xodim id si ikki kompaniyada — SSE ulanishlari va signallari aralashmaydi. */
class NotificationStreamTenantTest {

    private static final Tenant B = new Tenant(2, "c_0002");

    @Test
    void sameEmployeeIdInTwoCompaniesIsSeparate() throws Exception {
        NotificationStream stream = new NotificationStream();
        try {
            Actor same = new Actor(42L, 1L, false);
            TenantContext.runAs(Tenant.DEFAULT, () -> stream.subscribe(same));
            TenantContext.runAs(B, () -> {
                stream.subscribe(same);
                stream.subscribe(same);
            });
            stream.awaitSent();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> stream.subscribers(42L))).isEqualTo(1);
            assertThat(TenantContext.callAs(B, () -> stream.subscribers(42L))).isEqualTo(2);
            // signal A kompaniyasida — B ulanishlari yopilmaydi va xato bermaydi
            TenantContext.runAs(Tenant.DEFAULT, () -> stream.signal(List.of(42L), "messages"));
            TenantContext.runAs(B, () -> stream.broadcast("orders", 1L));
            stream.awaitSent();
            assertThat(TenantContext.callAs(B, () -> stream.subscribers(42L))).isEqualTo(2);
        } finally {
            stream.shutdown();
        }
    }
}
