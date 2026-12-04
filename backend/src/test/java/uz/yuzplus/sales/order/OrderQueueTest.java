package uz.yuzplus.sales.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import uz.yuzplus.sales.order.OrderModels.OrderStatus;
import uz.yuzplus.sales.order.OrderQueue.Level;
import uz.yuzplus.sales.order.OrderQueue.Sla;
import uz.yuzplus.sales.order.OrderQueue.StopReason;
import uz.yuzplus.sales.order.OrderQueue.StuckOrder;

/** NQ: kutish darajasi, samarali toʻxtatish sababi va «Turib qolgan buyurtmalar» guruhlari. */
class OrderQueueTest {

    @Test
    void levelBoundaries() {
        Sla sla = new Sla(24, 48);
        assertThat(OrderQueue.level(Duration.ofMinutes(24 * 60 - 1), sla)).isEqualTo(Level.NORMAL);
        assertThat(OrderQueue.level(Duration.ofHours(24), sla)).isEqualTo(Level.WARN);
        assertThat(OrderQueue.level(Duration.ofMinutes(48 * 60 - 1), sla)).isEqualTo(Level.WARN);
        assertThat(OrderQueue.level(Duration.ofHours(48), sla)).isEqualTo(Level.ALERT);
        assertThat(OrderQueue.level(Duration.ofHours(5), new Sla(2, 4))).isEqualTo(Level.ALERT);
    }

    @Test
    void stopReasonManualWinsThenApproval() {
        assertThat(OrderQueue.stopReason(OrderStatus.QUEUED, null, false)).isNull();
        assertThat(OrderQueue.stopReason(OrderStatus.QUEUED, "NO_STOCK", false)).isEqualTo(StopReason.NO_STOCK);
        assertThat(OrderQueue.stopReason(OrderStatus.PENDING_APPROVAL, null, true)).isEqualTo(StopReason.DEBT_LIMIT);
        assertThat(OrderQueue.stopReason(OrderStatus.PENDING_APPROVAL, null, false)).isEqualTo(StopReason.APPROVAL);
        assertThat(OrderQueue.stopReason(OrderStatus.PENDING_APPROVAL, "CUSTOMER_ASKED", true)).isEqualTo(StopReason.CUSTOMER_ASKED);
    }

    private static StuckOrder o(long id, long hours, StopReason r) {
        return new StuckOrder(id, "BY-" + id, 1, "Markaz", "Mijoz", OrderStatus.QUEUED, Instant.EPOCH, hours, Level.WARN, false, r, null);
    }

    @Test
    void groupsByReasonWithAverageDays() {
        var groups = OrderQueue.groups(List.of(o(1, 30, null), o(2, 50, StopReason.NO_STOCK), o(3, 70, StopReason.NO_STOCK), o(4, 25, null),
                o(5, 100, StopReason.DEBT_LIMIT)));
        assertThat(groups).hasSize(3);
        assertThat(groups.get(0).count()).isEqualTo(2);
        var noStock = groups.stream().filter(g -> g.reason() == StopReason.NO_STOCK).findFirst().orElseThrow();
        assertThat(noStock.avgDays()).isEqualTo("2.5"); // (50+70)/2/24 = 2,5
        assertThat(noStock.maxHours()).isEqualTo(70);
        var none = groups.stream().filter(g -> g.reason() == null).findFirst().orElseThrow();
        assertThat(none.avgDays()).isEqualTo("1.1"); // 27,5/24 = 1,146 → 1,1
        assertThat(groups.get(2).reason()).isEqualTo(StopReason.DEBT_LIMIT);
    }
}
