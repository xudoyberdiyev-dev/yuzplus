package uz.yuzplus.reporting.home;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** TVM-1: televizorda qisqa ism; ombor ekrani javob tiplarida pul/tannarx maydoni umuman yoʻq. */
class TvScreensTest {

    @Test
    void shortNames() {
        assertThat(TvScreens.shortName("Sardor Aliyev")).isEqualTo("Sardor A.");
        assertThat(TvScreens.shortName("  Dilnoza   Karimova Olimovna ")).isEqualTo("Dilnoza K.");
        assertThat(TvScreens.shortName("Jasur")).isEqualTo("Jasur");
    }

    @Test
    void onTimePercentRoundsHalfUp() {
        assertThat(TvScreens.onTimePct(77, 84)).isEqualTo(92);
        assertThat(TvScreens.onTimePct(1, 8)).isEqualTo(13); // 12,5 → 13
        assertThat(TvScreens.onTimePct(0, 0)).isZero();
        assertThat(TvScreens.onTimePct(3, 3)).isEqualTo(100);
    }

    @Test
    void warehouseScreenHasNoMoneyFields() {
        for (Class<?> type : List.of(TvScreens.Warehouse.class, TvScreens.QueueRow.class, TvScreens.PickRow.class, TvScreens.Leader.class,
                TvScreens.OnTime.class)) {
            for (RecordComponent c : type.getRecordComponents()) {
                String n = c.getName().toLowerCase();
                assertThat(Arrays.asList("total", "amount", "cost", "price", "sum", "sales", "debt", "money"))
                        .as(type.getSimpleName() + "." + c.getName())
                        .noneMatch(n::contains);
                assertThat(c.getType()).as(type.getSimpleName() + "." + c.getName()).isNotEqualTo(java.math.BigDecimal.class);
            }
        }
    }
}
