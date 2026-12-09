package uz.yuzplus.reporting.avgsales;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** T8-4: oʻrtacha (dori yoʻq kunlarsiz), trend, necha kunga yetadi, tavsiya va qutiga yaxlitlash. */
class AvgSalesMathTest {

    private static final LocalDate D0 = LocalDate.of(2026, 11, 1);

    @Test
    void stockoutDaysAreExcludedFromAverage() {
        Map<LocalDate, AvgSalesMath.Day> rows = new HashMap<>();
        // 1-kun: 10 sotildi, qoldiq 0 boʻldi; 2–3-kun: dori yoʻq (sotuv yoʻq); 4-kun: kirim 50, 20 sotildi, 2 qaytdi
        rows.put(D0, new AvgSalesMath.Day(10, 0, 0));
        rows.put(D0.plusDays(3), new AvgSalesMath.Day(20, 2, 30));
        AvgSalesMath.Series s = AvgSalesMath.series(D0, D0.plusDays(4), 10, rows);
        assertThat(s.available()).containsExactly(true, false, false, true, true);
        // (10 + 18 + 0) / 3 kun = 9.33
        assertThat(AvgSalesMath.dailyAverage(s, D0, D0.plusDays(4))).isEqualByComparingTo("9.33");
        assertThat(AvgSalesMath.unavailableDays(s, D0, D0.plusDays(4))).isEqualTo(2);
        assertThat(AvgSalesMath.sum(s, D0, D0.plusDays(4))).isEqualTo(28);
    }

    @Test
    void noSalesGivesZeroAndNoCover() {
        AvgSalesMath.Series s = AvgSalesMath.series(D0, D0.plusDays(9), 100, Map.of());
        BigDecimal daily = AvgSalesMath.dailyAverage(s, D0, D0.plusDays(9));
        assertThat(daily).isEqualByComparingTo("0");
        assertThat(AvgSalesMath.coverDays(daily, 100, 0)).isNull();
        assertThat(AvgSalesMath.level(null)).isEqualTo(AvgSalesMath.Level.NONE);
        AvgSalesMath.Recommendation r = AvgSalesMath.recommend(daily, 5, 30, 100, 0, 10);
        assertThat(r.orderQty()).isZero();
        assertThat(r.surplus()).isEqualTo(100);
    }

    @Test
    void recommendationRoundsUpToBoxes() {
        // Dizayndagi misol: kuniga 42, 5 + 30 kun → 1 470; ishlatsa boʻladigan 170 → 1 300 → qutida 100 → 13 quti
        AvgSalesMath.Recommendation r = AvgSalesMath.recommend(new BigDecimal("42"), 5, 30, 170, 0, 100);
        assertThat(r.need()).isEqualTo(1470);
        assertThat(r.orderQty()).isEqualTo(1300);
        assertThat(r.boxes()).isEqualTo(13);
        // 1 301 kerak boʻlsa — 14 quti
        AvgSalesMath.Recommendation up = AvgSalesMath.recommend(new BigDecimal("42"), 5, 30, 169, 0, 100);
        assertThat(up.orderQty()).isEqualTo(1400);
        assertThat(up.boxes()).isEqualTo(14);
        // Qutisiz — aniq son; kasr kunlik yuqoriga
        AvgSalesMath.Recommendation noBox = AvgSalesMath.recommend(new BigDecimal("0.40"), 5, 30, 3, 2, null);
        assertThat(noBox.need()).isEqualTo(14);
        assertThat(noBox.orderQty()).isEqualTo(9);
        assertThat(noBox.boxes()).isNull();
    }

    @Test
    void coverLevelsAndTrend() {
        assertThat(AvgSalesMath.coverDays(new BigDecimal("42"), 210, 0)).isEqualTo(5);
        assertThat(AvgSalesMath.coverDays(new BigDecimal("18"), 220, 100)).isEqualTo(17);
        assertThat(AvgSalesMath.level(5)).isEqualTo(AvgSalesMath.Level.RED);
        assertThat(AvgSalesMath.level(7)).isEqualTo(AvgSalesMath.Level.YELLOW);
        assertThat(AvgSalesMath.level(20)).isEqualTo(AvgSalesMath.Level.YELLOW);
        assertThat(AvgSalesMath.level(21)).isEqualTo(AvgSalesMath.Level.GREEN);
        assertThat(AvgSalesMath.trendPercent(new BigDecimal("10"), new BigDecimal("11.8"))).isEqualTo(18);
        assertThat(AvgSalesMath.trendPercent(new BigDecimal("10"), new BigDecimal("7.6"))).isEqualTo(-24);
        assertThat(AvgSalesMath.trendPercent(BigDecimal.ZERO, new BigDecimal("5"))).isNull();
        assertThat(AvgSalesMath.times(new BigDecimal("42"), 30)).isEqualTo(1260);
    }

    @Test
    void nextOrderWhenSurplusRunsOut() {
        // 28/kun, ortiqcha 476 → 17 kundan keyin; 30 kun zaxira = 840 → qutida 100 → 9 quti
        AvgSalesMath.NextOrder n = AvgSalesMath.nextOrder(new BigDecimal("28.00"), 476, 30, 100, D0);
        assertThat(n.date()).isEqualTo(D0.plusDays(17));
        assertThat(n.boxes()).isEqualTo(9);
        assertThat(n.qty()).isEqualTo(900);
        AvgSalesMath.NextOrder noBox = AvgSalesMath.nextOrder(new BigDecimal("1.50"), 0, 7, null, D0);
        assertThat(noBox.date()).isEqualTo(D0);
        assertThat(noBox.qty()).isEqualTo(11);
        assertThat(noBox.boxes()).isNull();
        assertThat(AvgSalesMath.nextOrder(BigDecimal.ZERO, 10, 30, null, D0)).isNull();
    }
}
