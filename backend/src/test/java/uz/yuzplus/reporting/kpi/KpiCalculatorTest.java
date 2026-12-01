package uz.yuzplus.reporting.kpi;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** OK4: KPI hisobining sof qoidalari (egasiga tushuntirilgan misol bilan). */
class KpiCalculatorTest {

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void ownerExample() {
        // reja 100 mln, savdo 120 mln, tushum 90 mln, KPI 7,5%, oshgan qism 10% → 75 mln × 7,5% + 15 mln × 10% = 7 125 000
        KpiCalculator.Split s = KpiCalculator.split(d("90000000"), d("100000000"), d("120000000"));
        assertThat(s.within()).isEqualByComparingTo("75000000");
        assertThat(s.over()).isEqualByComparingTo("15000000");
        assertThat(KpiCalculator.kpi(s, d("7.5"), d("10"))).isEqualByComparingTo("7125000.00");
    }

    @Test
    void underPlanAllCashAtKpiRate() {
        KpiCalculator.Split s = KpiCalculator.split(d("40000000"), d("100000000"), d("80000000"));
        assertThat(s.over()).isEqualByComparingTo("0");
        assertThat(KpiCalculator.kpi(s, d("7.5"), d("12"))).isEqualByComparingTo("3000000.00");
        assertThat(KpiCalculator.kpi(d("0"), d("100"), d("0"), d("7.5"), d("10"))).isEqualByComparingTo("0");
    }

    @Test
    void roundingHalfUpAndSplitSumsToCash() {
        // 100,01 × 100/300 = 33,336… → 33,34; oshgan 66,67
        KpiCalculator.Split s = KpiCalculator.split(d("100.01"), d("100"), d("300"));
        assertThat(s.within()).isEqualByComparingTo("33.34");
        assertThat(s.within().add(s.over())).isEqualByComparingTo("100.01");
        // 33,34 × 7,5% = 2,5005 → 2,50; 66,67 × 10% = 6,667 → 6,67
        assertThat(KpiCalculator.kpi(s, d("7.5"), d("10"))).isEqualByComparingTo("9.17");
        // Manfiy (qaytarish tuzatishi) ham shu qoida bilan
        assertThat(KpiCalculator.kpi(d("-10000"), d("100"), d("50"), d("7.5"), d("10"))).isEqualByComparingTo("-750.00");
    }

    @Test
    void percentToneAndDailyNeed() {
        assertThat(KpiCalculator.percent(d("112000000"), d("100000000"))).isEqualTo(112);
        assertThat(KpiCalculator.tone(d("112"), d("100"), d("0.5"))).isEqualTo(KpiCalculator.Tone.DONE);
        assertThat(KpiCalculator.tone(d("45"), d("100"), d("0.5"))).isEqualTo(KpiCalculator.Tone.NEAR);
        assertThat(KpiCalculator.tone(d("20"), d("100"), d("0.5"))).isEqualTo(KpiCalculator.Tone.BEHIND);
        assertThat(KpiCalculator.dailyNeed(d("1000"), 3)).isEqualByComparingTo("333.33");
        assertThat(KpiCalculator.dailyNeed(d("-5"), 3)).isEqualByComparingTo("0");
    }
}
