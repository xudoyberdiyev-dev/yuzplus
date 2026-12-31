package uz.yuzplus.shared.money;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MoneyWordsTest {

    @Test
    void groupsZerosAndTiyin() {
        assertThat(MoneyWords.of(Money.of("1250000.50"))).isEqualTo("bir million ikki yuz ellik ming soʻm 50 tiyin");
        assertThat(MoneyWords.of(Money.of("0.00"))).isEqualTo("nol soʻm 00 tiyin");
        assertThat(MoneyWords.of(Money.of("1001"))).isEqualTo("bir ming bir soʻm 00 tiyin");
        assertThat(MoneyWords.of(Money.of("2000000000.05"))).isEqualTo("ikki milliard soʻm 05 tiyin");
        assertThat(MoneyWords.of(Money.of("94017.9"))).isEqualTo("toʻqson toʻrt ming oʻn yetti soʻm 90 tiyin");
        assertThat(MoneyWords.of(Money.of("-310"))).isEqualTo("minus uch yuz oʻn soʻm 00 tiyin");
    }

    @Test
    void sumsAboveColumnLimit() {
        // yigʻindi (akt sverka qoldigʻi) bitta ustun chegarasidan (10^16) oshishi mumkin
        Money m = Money.ofStored("12000000000000000.00");
        assertThat(MoneyWords.of(m)).isEqualTo("oʻn ikki kvadrillion soʻm 00 tiyin");
        assertThat(MoneyWords.ru(m)).isEqualTo("Двенадцать квадриллионов сум 00 тийин");
        assertThat(MoneyWords.inLang(m, "uz-Cyrl")).isEqualTo("Ўн икки квадриллион сўм 00 тийин");
    }

    @Test
    void hugeSumsFallBackToDigits() {
        Money m = Money.ofStored("1000000000000000000.00");
        String digits = m.format();
        assertThat(MoneyWords.of(m)).isEqualTo(digits + " soʻm");
        assertThat(MoneyWords.ru(m)).isEqualTo(digits + " сум");
        assertThat(MoneyWords.inLang(m, "uz-Latn")).isEqualTo(digits + " soʻm");
        assertThat(MoneyWords.of(Money.ofStored("-1000000000000000000.00"))).startsWith("-").endsWith(" soʻm");
        // 10^18 dan biroz kichik — hali soʻz bilan
        assertThat(MoneyWords.of(Money.ofStored("999999999999999999.99"))).contains("kvadrillion");
    }
}
