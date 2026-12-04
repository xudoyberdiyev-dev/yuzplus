package uz.yuzplus.reporting.director;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** DH3: kunma-kun qoldiq, oraliq, o'tgan sanalar ertaga, ufqdan keyingilar kirmaydi, eng past nuqta va birinchi manfiy kun. */
class CashFlowMathTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 17);

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    private static CashFlowMath.Flow out(LocalDate d, String v) {
        return new CashFlowMath.Flow(d, m(v).negate(), m(v).negate(), m(v).negate());
    }

    @Test
    void seriesWithRangeAndShortfall() {
        List<CashFlowMath.Flow> flows = List.of(
                out(TODAY.minusDays(3), "180"), // muddati o'tgan to'lov — ertaga
                new CashFlowMath.Flow(TODAY.plusDays(3), m("60"), m("96"), m("100")),
                out(TODAY.plusDays(7), "260"),
                new CashFlowMath.Flow(TODAY.plusDays(9), m("40"), m("84"), m("90")),
                out(TODAY.plusDays(40), "999")); // ufqdan tashqari
        List<CashFlowMath.Point> s = CashFlowMath.series(TODAY, 10, m("456"), flows, m("1"));
        assertThat(s).hasSize(11);
        assertThat(s.get(0).mid()).isEqualByComparingTo("456");
        assertThat(s.get(1).mid()).isEqualByComparingTo("275"); // 456 − 1 − 180
        assertThat(s.get(3).mid()).isEqualByComparingTo("369"); // 275 − 2 + 96
        assertThat(s.get(3).low()).isEqualByComparingTo("333");
        assertThat(s.get(3).high()).isEqualByComparingTo("373");
        assertThat(s.get(7).mid()).isEqualByComparingTo("105"); // 369 − 4 − 260
        assertThat(s.get(10).mid()).isEqualByComparingTo("186"); // 105 − 3 + 84

        CashFlowMath.Point low = CashFlowMath.lowest(s);
        assertThat(low.date()).isEqualTo(TODAY.plusDays(8));
        assertThat(low.mid()).isEqualByComparingTo("104");
        assertThat(CashFlowMath.firstNegative(s)).isNull();

        List<CashFlowMath.Point> s2 = CashFlowMath.series(TODAY, 10, m("100"), flows, m("0"));
        assertThat(CashFlowMath.firstNegative(s2).date()).isEqualTo(TODAY.plusDays(1));
        assertThat(CashFlowMath.firstNegative(s2).mid()).isEqualByComparingTo("-80");
    }

    @Test
    void dailyFromMonthly() {
        assertThat(CashFlowMath.daily(m("365000"))).isEqualByComparingTo("12000.00");
    }
}
