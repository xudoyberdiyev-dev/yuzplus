package uz.yuzplus.reporting.director;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.money.Money;

/** DH5: reja ulushi, holat va temp. */
class PlanMathTest {

    private static final LocalDate M1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate M2 = LocalDate.of(2026, 12, 31);

    @Test
    void monthShare() {
        assertThat(PlanMath.monthShare(new BigDecimal("3100000.00"), M1, M2, M1, M2)).isEqualTo(Money.of("3100000.00"));
        // 25.11–4.12 (10 kun), dekabrga 4 kun tushadi
        assertThat(PlanMath.monthShare(new BigDecimal("1000000.00"), LocalDate.of(2026, 11, 25), LocalDate.of(2026, 12, 4), M1, M2))
                .isEqualTo(Money.of("400000.00"));
        assertThat(PlanMath.monthShare(new BigDecimal("1000000.00"), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), M1, M2))
                .isEqualTo(Money.ZERO);
    }

    @Test
    void statusAndTempo() {
        Money plan = Money.of("4200.00");
        assertThat(PlanMath.status(null, Money.of("10.00"), Money.of("20.00"))).isEqualTo(PlanMath.Status.NO_PLAN);
        assertThat(PlanMath.status(plan, Money.of("4200.00"), Money.of("4200.00"))).isEqualTo(PlanMath.Status.DONE);
        assertThat(PlanMath.status(plan, Money.of("2184.00"), Money.of("4300.00"))).isEqualTo(PlanMath.Status.ON_TRACK);
        assertThat(PlanMath.status(plan, Money.of("2184.00"), Money.of("3950.00"))).isEqualTo(PlanMath.Status.NEAR);
        assertThat(PlanMath.status(plan, Money.of("1000.00"), Money.of("3000.00"))).isEqualTo(PlanMath.Status.BEHIND);
        assertThat(PlanMath.pct(Money.of("2184.00"), plan)).isEqualTo(52);
        assertThat(PlanMath.pct(Money.of("1.00"), null)).isNull();
        assertThat(PlanMath.needed(plan, Money.of("2184.00"), 14)).isEqualTo(Money.of("144.00"));
        assertThat(PlanMath.needed(plan, Money.of("5000.00"), 14)).isNull();
        assertThat(PlanMath.needed(plan, Money.of("100.00"), 0)).isNull();
        assertThat(PlanMath.perDay(Money.of("2184.00"), 17)).isEqualTo(Money.of("128.47"));
    }
}
