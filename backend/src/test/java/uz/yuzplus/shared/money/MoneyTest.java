package uz.yuzplus.shared.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "0         | 0,00",
        "5         | 5,00",
        "999.5     | 999,50",
        "1000      | 1\u00A0000,00",
        "1250000   | 1\u00A0250\u00A0000,00",
        "1250000.5 | 1\u00A0250\u00A0000,50",
        "48250000  | 48\u00A0250\u00A0000,00",
        "-4200000  | -4\u00A0200\u00A0000,00",
        "123456789012.34 | 123\u00A0456\u00A0789\u00A0012,34"
    })
    void formatsLikeDesignSystem(String amount, String expected) {
        assertThat(Money.of(amount).format()).isEqualTo(expected);
    }

    @Test
    void roundsHalfUpToTiyin() {
        assertThat(Money.of("10.005").amount()).isEqualByComparingTo("10.01");
        assertThat(Money.of("10.004").amount()).isEqualByComparingTo("10.00");
        assertThat(Money.of("-10.005").amount()).isEqualByComparingTo("-10.01");
    }

    @Test
    void fractionalQuantityRoundsOnceHalfUp() {
        // KS5: 1,250 kg × 12 345,67 = 15 432,0875 → 15 432,09
        assertThat(Money.of("12345.67").times(1250, 3)).isEqualTo(Money.of("15432.09"));
        // 0,5 l × 0,01 = 0,005 → 0,01 (HALF_UP)
        assertThat(Money.of("0.01").times(500, 3)).isEqualTo(Money.of("0.01"));
        // 0,4 × 0,01 = 0,004 → 0,00
        assertThat(Money.of("0.01").times(4, 1)).isEqualTo(Money.ZERO);
        // scale 0 — oddiy koʻpaytirish bilan bir xil
        assertThat(Money.of("12500.50").times(3, 0)).isEqualTo(Money.of("12500.50").times(3));
        assertThatThrownBy(() -> Money.of(1).times(1, 4)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void qtyScalesDefaultToWholeUnits() {
        // KS5-3: roʻyxatda yoʻq mahsulot — butun birlik (0); bor boʻlsa — narx × miqdor / 10^aniqlik
        QtyScales.Scales sc = new QtyScales.Scales(java.util.Map.of(7L, 3));
        assertThat(sc.scale(7)).isEqualTo(3);
        assertThat(sc.scale(8)).isZero();
        assertThat(sc.amount(Money.of("10000.55"), 7, 1250)).isEqualTo(Money.of("12500.69"));
        assertThat(sc.amount(Money.of("10000.55"), 8, 3)).isEqualTo(Money.of("30001.65"));
        assertThat(QtyScales.Scales.NONE.amount(Money.of("1.10"), 7, 2)).isEqualTo(Money.of("2.20"));
        // FS: baza = tannarx × miqdor / 10^aniqlik, QQS ustiga (12%)
        var fs = uz.yuzplus.inventory.transfer.FsPricing.line(new java.math.BigDecimal("8000.00"), 2_500L, 3, new java.math.BigDecimal("12"));
        assertThat(fs.net()).isEqualTo(Money.of("20000.00"));
        assertThat(fs.vat()).isEqualTo(Money.of("2400.00"));
        assertThat(fs.gross()).isEqualTo(Money.of("22400.00"));
    }

    @Test
    void arithmeticKeepsScale() {
        Money price = Money.of("12500.50");
        assertThat(price.times(3)).isEqualTo(Money.of("37501.50"));
        assertThat(price.plus(Money.of(1)).minus(Money.of("0.50"))).isEqualTo(Money.of("12501.00"));
        assertThat(Money.ZERO.minus(price).isNegative()).isTrue();
        assertThat(new Money(new BigDecimal("7")).amount().scale()).isEqualTo(2);
    }

    @Test
    void ofRejectsValuesThatDoNotFitNumeric18_2() {
        // NUMERIC(18,2): |summa| < 10^16. Kattasi bazada «numeric field overflow» (500) berardi — endi OutOfRange (NumberFormatException).
        assertThat(Money.of("9999999999999999.99").amount()).isEqualByComparingTo("9999999999999999.99");
        assertThat(Money.of("-9999999999999999.99").isNegative()).isTrue();
        assertThatThrownBy(() -> Money.of("99999999999999999999.99")).isInstanceOf(Money.OutOfRange.class)
                .isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> Money.of("10000000000000000")).isInstanceOf(Money.OutOfRange.class);
        assertThatThrownBy(() -> Money.of("-10000000000000000.00")).isInstanceOf(Money.OutOfRange.class);
        // yaxlitlangandan keyin chegaraga yetadi
        assertThatThrownBy(() -> Money.of("9999999999999999.995")).isInstanceOf(Money.OutOfRange.class);
        // ulkan daraja — xotira yeb ketmasdan darhol rad etiladi
        assertThatThrownBy(() -> Money.of("1E999999999")).isInstanceOf(Money.OutOfRange.class);
        assertThat(Money.of(1).fitsColumn()).isTrue();
        assertThat(new Money(new BigDecimal("1E16")).fitsColumn()).isFalse();
    }

    @Test
    void ofRejectsExtremeScaleQuickly() {
        // juda koʻp kasr xona (yoki daraja) — yaxlitlashdan oldin darhol rad etiladi
        for (String bad : List.of("1E-99999999", "-5E-2147483647", "1e-999999", "0.000000000000000000000000000000000001", "1E+40")) {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThatThrownBy(() -> Money.of(bad))
                    .isInstanceOf(Money.OutOfRange.class).isInstanceOf(NumberFormatException.class));
        }
        // oddiy daraja yozuvi va bazadan oʻqilgan koʻp kasrli qiymat (masalan, AVG) ishlayveradi
        assertThat(Money.of("1E+3").amount()).isEqualByComparingTo("1000.00");
        assertThat(Money.of("1.2500000000000000").amount()).isEqualByComparingTo("1.25");
    }

    @Test
    void ofStoredReadsReportSumsBeyondColumnLimit() {
        // Hisobot yigʻindisi (koʻp qatorlar SUM) NUMERIC(18,2) dan katta boʻlishi mumkin — GET hisobot yiqilmasin.
        assertThat(Money.ofStored("123456789012345678.50").amount()).isEqualByComparingTo("123456789012345678.50");
        assertThat(Money.ofStored("123456789012345678.50").fitsColumn()).isFalse();
        assertThat(Money.ofStored("-10000000000000000").plus(Money.of(1)).isNegative()).isTrue();
        assertThat(Money.ofStored("10.005")).isEqualTo(Money.of("10.01"));
    }

    @Test
    void parseInputIsStrict() {
        assertThat(Money.parseInput("250000,00")).contains(Money.of("250000.00"));
        assertThat(Money.parseInput(" 1\u00A0250 000.5 ")).contains(Money.of("1250000.50"));
        assertThat(Money.parseInput("9999999999999999.99")).contains(Money.of("9999999999999999.99"));
        assertThat(Money.parseInput("-5")).contains(Money.of("-5"));
        assertThat(Money.parseInput("100.000")).contains(Money.of("100"));
        assertThat(Money.parseInput("99999999999999999999.99")).isEmpty();
        assertThat(Money.parseInput("10000000000000000")).isEmpty();
        assertThat(Money.parseInput("1.005")).isEmpty();
        assertThat(Money.parseInput("1E999999999")).isEmpty();
        assertThat(Money.parseInput("1E-999999999")).isEmpty();
        assertThat(Money.parseInput("abc")).isEmpty();
        assertThat(Money.parseInput("")).isEmpty();
        assertThat(Money.parseInput(null)).isEmpty();
        // faqat ASCII raqamlar, ixtiyoriy minus va kasr qismi (frontend bilan bir xil)
        assertThat(Money.parseInput("1e15")).isEmpty();
        assertThat(Money.parseInput("+5")).isEmpty();
        assertThat(Money.parseInput("\u0661\u0662")).isEmpty();
        assertThat(Money.parseInput("5.")).isEmpty();
        assertThat(Money.parseInput(".5")).isEmpty();
    }
}
