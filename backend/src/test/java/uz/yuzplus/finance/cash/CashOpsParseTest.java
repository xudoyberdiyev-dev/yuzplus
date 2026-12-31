package uz.yuzplus.finance.cash;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;

/** Kunni yopish sanogʻi (mayda pul) va bank qoldigʻi — umumiy summa kiritma qoidasi (nuqta/vergul, boʻsh joy, U+00A0). */
class CashOpsParseTest {

    private static Money ok(String raw) {
        return CashOps.parseNonNegative(raw, "cashClose.coinsInvalid");
    }

    private static void bad(String raw) {
        assertThatThrownBy(() -> ok(raw)).isInstanceOf(YuzplusException.class)
                .satisfies(e -> assertThat(((YuzplusException) e).code()).isEqualTo("cashClose.coinsInvalid"));
    }

    @Test
    void acceptsCommaDotSpacesAndNbsp() {
        assertThat(ok("125000,50")).isEqualTo(Money.of("125000.50"));
        assertThat(ok("125000.50")).isEqualTo(Money.of("125000.50"));
        assertThat(ok("125 000,50")).isEqualTo(Money.of("125000.50"));
        assertThat(ok("1\u00A0250\u00A0000,5")).isEqualTo(Money.of("1250000.50"));
        assertThat(ok(" 350,5 ")).isEqualTo(Money.of("350.50"));
        assertThat(ok("0")).isEqualTo(Money.ZERO);
        assertThat(ok("0,00")).isEqualTo(Money.ZERO);
        assertThat(ok("9999999999999999,99")).isEqualTo(Money.of("9999999999999999.99"));
    }

    @Test
    void rejectsNegativeHugeThreeDecimalsAndGarbage() {
        bad("-1");
        bad("-0,01");
        bad("10000000000000000");
        bad("99999999999999999999,99");
        bad("1,005");
        bad("1.005");
        bad("12,5,0");
        bad("abc");
        bad("1E5");
        bad("");
        bad(null);
    }
}
