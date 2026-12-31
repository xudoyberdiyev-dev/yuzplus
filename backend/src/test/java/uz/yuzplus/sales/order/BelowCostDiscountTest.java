package uz.yuzplus.sales.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import uz.yuzplus.sales.order.OrderModels.OrderLineRequest;

/** TK-9: tannarx tekshiruvida mahsulot boʻyicha chegirma — bir mahsulot bir necha qatorda boʻlsa, eng kattasi. */
class BelowCostDiscountTest {

    @Test
    void largestDiscountPerProductIsChecked() {
        Map<Long, BigDecimal> d = Orders.lineDiscounts(List.of(
                new OrderLineRequest(1L, 1, new BigDecimal("2")),
                new OrderLineRequest(1L, 1, new BigDecimal("40")),
                new OrderLineRequest(1L, 1, null),
                new OrderLineRequest(2L, 1, null)), new BigDecimal("3"));
        assertThat(d.get(1L)).isEqualByComparingTo("40");
        assertThat(d.get(2L)).isEqualByComparingTo("3");
    }

    @Test
    void orderOfLinesDoesNotMatter() {
        Map<Long, BigDecimal> d = Orders.lineDiscounts(List.of(
                new OrderLineRequest(1L, 1, new BigDecimal("40")),
                new OrderLineRequest(1L, 1, new BigDecimal("2"))), BigDecimal.ZERO);
        assertThat(d.get(1L)).isEqualByComparingTo("40");
    }
}
