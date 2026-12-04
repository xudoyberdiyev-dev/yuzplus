package uz.yuzplus.reporting.director;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** DH4: kunlik sotuv, tugash kuni, tezlik guruhi, FEFO bo'yicha sotiladigan miqdor va tavsiya. */
class StockMathTest {

    @Test
    void speedGroups() {
        BigDecimal d = StockMath.daily(900, 90);
        assertThat(d).isEqualByComparingTo("10");
        assertThat(StockMath.coverDays(300, d)).isEqualTo(30);
        assertThat(StockMath.speed(30)).isEqualTo(StockMath.Speed.FAST);
        assertThat(StockMath.speed(31)).isEqualTo(StockMath.Speed.MEDIUM);
        assertThat(StockMath.speed(61)).isEqualTo(StockMath.Speed.SLOW);
        assertThat(StockMath.coverDays(5, BigDecimal.ZERO)).isNull();
        assertThat(StockMath.speed(null)).isEqualTo(StockMath.Speed.DEAD);
    }

    @Test
    void fefoSellable() {
        // Kuniga 9,5: 73 kunda 693 dona; birinchi partiya (20 kun, 100 dona) to'liq sotiladi, ikkinchisiga 693 − 100 = 593 qoladi
        BigDecimal d = new BigDecimal("9.5");
        List<Long> s = StockMath.sellable(List.of(new StockMath.Lot(20, 100), new StockMath.Lot(73, 1240), new StockMath.Lot(-3, 50)), d);
        assertThat(s).containsExactly(100L, 593L, 0L);
    }

    @Test
    void advice() {
        assertThat(StockMath.advice(29, 380, 177)).isEqualTo(StockMath.Advice.RETURN_SUPPLIER);
        assertThat(StockMath.advice(73, 1240, 694)).isEqualTo(StockMath.Advice.PROMO);
        assertThat(StockMath.advice(104, 2100, 1456)).isEqualTo(StockMath.Advice.TRANSFER);
        assertThat(StockMath.advice(200, 100, 10)).isEqualTo(StockMath.Advice.RETURN_SUPPLIER);
    }
}
