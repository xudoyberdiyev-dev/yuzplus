package uz.yuzplus.reporting.director;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.money.Money;

/** DH1 prognoz hisobi: hafta kuni vaznlari, oy oxiri koeffitsiyenti, oraliq, «har 100 soʻmdan», foiz. */
class PnlMathTest {

    @Test
    void weightsWithoutDataAreOne() {
        Map<DayOfWeek, BigDecimal> w = PnlMath.weekdayWeights(Map.of(), LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));
        assertThat(w.values()).allMatch(v -> v.compareTo(BigDecimal.ONE) == 0);
        // Vaznlar bir xil — koeffitsiyent kunlar nisbati: 30 / 10 = 3
        assertThat(PnlMath.monthFactor(YearMonth.of(2026, 11), 10, w)).isEqualByComparingTo("3");
    }

    @Test
    void sundaysWithoutSalesLiftFactorOnlyForWorkingDays() {
        Map<LocalDate, BigDecimal> daily = new HashMap<>();
        LocalDate from = LocalDate.of(2026, 9, 7); // dushanba
        LocalDate to = from.plusWeeks(13).minusDays(1);
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                daily.put(d, new BigDecimal("600"));
            }
        }
        Map<DayOfWeek, BigDecimal> w = PnlMath.weekdayWeights(daily, from, to);
        assertThat(w.get(DayOfWeek.SUNDAY)).isEqualByComparingTo("0");
        assertThat(w.get(DayOfWeek.MONDAY)).isEqualByComparingTo(new BigDecimal("7").divide(new BigDecimal("6"), PnlMath.MC));
        // Dekabr 2026: 1-dekabr — seshanba; 1..6 (6 kun, yakshanba 6-dekabr) — 5 ish kuni; butun oy — 27 ish kuni
        BigDecimal f = PnlMath.monthFactor(YearMonth.of(2026, 12), 6, w);
        assertThat(f).isEqualByComparingTo(new BigDecimal("27").divide(new BigDecimal("5"), PnlMath.MC));
    }

    @Test
    void factorNeverBelowOneAndElapsedClamped() {
        Map<DayOfWeek, BigDecimal> w = PnlMath.weekdayWeights(Map.of(), LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 7));
        assertThat(PnlMath.monthFactor(YearMonth.of(2026, 2), 40, w)).isEqualByComparingTo("1");
        assertThat(PnlMath.monthFactor(YearMonth.of(2026, 2), 0, w)).isEqualByComparingTo("28");
    }

    @Test
    void spreadFromHistoryClampedAndDefault() {
        assertThat(PnlMath.spread(List.of())).isEqualByComparingTo("0.10");
        assertThat(PnlMath.spread(List.of(new PnlMath.Backtest(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE)))).isEqualByComparingTo("0.10");
        // 50 × 2 = 100 vs 95 → 5,26 %; 40 × 2 = 80 vs 100 → 20 % — eng kattasi
        assertThat(PnlMath.spread(List.of(new PnlMath.Backtest(new BigDecimal("50"), new BigDecimal("95"), new BigDecimal("2")),
                new PnlMath.Backtest(new BigDecimal("40"), new BigDecimal("100"), new BigDecimal("2"))))).isEqualByComparingTo("0.2");
        assertThat(PnlMath.spread(List.of(new PnlMath.Backtest(new BigDecimal("50"), new BigDecimal("100"), new BigDecimal("2")))))
                .isEqualByComparingTo("0.02");
        assertThat(PnlMath.spread(List.of(new PnlMath.Backtest(new BigDecimal("10"), new BigDecimal("100"), new BigDecimal("2")))))
                .isEqualByComparingTo("0.30");
    }

    @Test
    void per100AndPct() {
        assertThat(PnlMath.per100(Money.of("262"), Money.of("1950"))).isEqualTo("13.4");
        assertThat(PnlMath.per100(Money.of("10"), Money.ZERO)).isNull();
        assertThat(PnlMath.pct(Money.of("122"), Money.of("100"))).isEqualTo("22.0");
        assertThat(PnlMath.pct(Money.of("-50"), Money.of("-100"))).isEqualTo("50.0");
        assertThat(PnlMath.pct(Money.of("5"), Money.ZERO)).isNull();
    }
}
