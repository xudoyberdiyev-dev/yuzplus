package uz.yuzplus.reporting.home;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.money.Money;

/** V1Y-6 DB1: oy oxiri prognozi, foiz, oʻrtacha kunlik chiqim, pul qoldigʻi necha kunga yetadi. */
class DirectorKpiMathTest {

    @Test
    void forecastIsLinear() {
        // 15 kunda 1 500 000 → 31 kunlik oy: 3 100 000
        assertThat(DirectorKpiMath.forecast(Money.of("1500000.00"), 15, 31)).isEqualTo(Money.of("3100000.00"));
        // 7 kunda 1 000 000 → 30 kun: 4 285 714,285… → HALF_UP 4 285 714,29
        assertThat(DirectorKpiMath.forecast(Money.of("1000000.00"), 7, 30)).isEqualTo(Money.of("4285714.29"));
        assertThat(DirectorKpiMath.forecast(Money.ZERO, 10, 31)).isEqualTo(Money.ZERO);
    }

    @Test
    void pct() {
        assertThat(DirectorKpiMath.pct(Money.of("700000.00"), Money.of("1500000.00"))).isEqualTo(47);
        assertThat(DirectorKpiMath.pct(Money.of("1"), null)).isNull();
        assertThat(DirectorKpiMath.pct(Money.of("1"), Money.ZERO)).isNull();
        assertThat(DirectorKpiMath.pct(Money.of("150"), Money.of("100"))).isEqualTo(150);
    }

    @Test
    void runway() {
        // 30 kunda 3 000 000 chiqim → kuniga 100 000; qoldiq 650 000 → 6 kun (pastga)
        assertThat(DirectorKpiMath.avgDailyOut(Money.of("3000000.00"))).isEqualTo(Money.of("100000.00"));
        assertThat(DirectorKpiMath.runwayDays(Money.of("650000.00"), Money.of("3000000.00"))).isEqualTo(6);
        assertThat(DirectorKpiMath.runwayDays(Money.of("700000.00"), Money.of("3000000.00"))).isEqualTo(7);
        // Oraliq yaxlitlashsiz: 1 000 000 chiqim (kuniga 33 333,33…), qoldiq 100 000 → 3 kun
        assertThat(DirectorKpiMath.runwayDays(Money.of("100000.00"), Money.of("1000000.00"))).isEqualTo(3);
        assertThat(DirectorKpiMath.runwayDays(Money.of("-5.00"), Money.of("1000.00"))).isZero();
        assertThat(DirectorKpiMath.runwayDays(Money.of("5.00"), Money.ZERO)).isNull();
        assertThat(DirectorKpiMath.avgDailyOut(Money.ZERO)).isNull();
        assertThat(DirectorKpiMath.runwayDays(Money.of("999999999999.00"), Money.of("30.00"))).isEqualTo(DirectorKpiMath.RUNWAY_MAX_DAYS);
    }
}
