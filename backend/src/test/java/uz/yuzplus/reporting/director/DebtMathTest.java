package uz.yuzplus.reporting.director;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** DH2: xavf balli, daraja, tavsiya, DSO va to'lov intizomi. */
class DebtMathTest {

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    @Test
    void longOverdueGrowingOverLimitIsHigh() {
        // 67 kun (30) + muddati o'tgani 2/3 (13) + intizom 0,4 (12) + o'syapti (10) + limitdan oshgan (10) + katta ulush (5) = 80
        DebtMath.Risk r = DebtMath.risk(new DebtMath.Input(m("126"), m("84"), 67, m("100"), m("10"), m("0.4"), m("1000")));
        assertThat(r.score()).isEqualTo(80);
        assertThat(r.level()).isEqualTo(DebtMath.Level.HIGH);
        assertThat(r.advice()).isEqualTo(DebtMath.Advice.STOP_AND_RECONCILE);
        assertThat(r.overLimit()).isTrue();
        assertThat(r.growing()).isTrue();
    }

    @Test
    void someOverdueIsMediumAndCall() {
        // 19 kun (12) + 22/58 (8) + intizom 0,7 (6) + o'smayapti + limit yo'q + ulush 5,8% (5) = 31
        DebtMath.Risk r = DebtMath.risk(new DebtMath.Input(m("58"), m("22"), 19, null, m("-5"), m("0.7"), m("1000")));
        assertThat(r.score()).isEqualTo(31);
        assertThat(r.level()).isEqualTo(DebtMath.Level.MEDIUM);
        assertThat(r.advice()).isEqualTo(DebtMath.Advice.CALL);
    }

    @Test
    void goodPayerWithLimitCanGetMore() {
        DebtMath.Risk r = DebtMath.risk(new DebtMath.Input(m("44"), m("0"), 0, m("100"), m("0"), m("1"), m("10000")));
        assertThat(r.score()).isZero();
        assertThat(r.level()).isEqualTo(DebtMath.Level.LOW);
        assertThat(r.advice()).isEqualTo(DebtMath.Advice.RAISE_LIMIT);
    }

    @Test
    void overLimitWithoutOtherSignsAsksPaymentFirst() {
        // limitdan oshgan (10) + tarix yo'q (5) = 15 — Past, lekin tavsiya: chegaradan oshgan
        DebtMath.Risk r = DebtMath.risk(new DebtMath.Input(m("120"), m("0"), 0, m("100"), m("0"), null, m("100000")));
        assertThat(r.level()).isEqualTo(DebtMath.Level.LOW);
        assertThat(r.advice()).isEqualTo(DebtMath.Advice.OVER_LIMIT);
    }

    @Test
    void lowWithoutLimitIsWatch() {
        DebtMath.Risk r = DebtMath.risk(new DebtMath.Input(m("10"), m("0"), 0, null, m("0"), m("0.95"), m("100000")));
        assertThat(r.advice()).isEqualTo(DebtMath.Advice.WATCH);
    }

    @Test
    void dsoAndRatio() {
        assertThat(DebtMath.dso(m("1948"), m("6493"), 90)).isEqualTo(27);
        assertThat(DebtMath.dso(m("10"), m("0"), 90)).isNull();
        assertThat(DebtMath.ratio(m("80"), m("100"))).isEqualByComparingTo("0.8");
        assertThat(DebtMath.ratio(m("150"), m("100"))).isEqualByComparingTo("1");
        assertThat(DebtMath.ratio(m("5"), m("0"))).isNull();
        assertThat(DebtMath.expected(m("100.00"), null)).isEqualByComparingTo("50.00");
        assertThat(DebtMath.expected(m("100.00"), m("0.8"))).isEqualByComparingTo("80.00");
    }
}
