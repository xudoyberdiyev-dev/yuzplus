package uz.yuzplus.inventory.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** BQ Excel importi: «Soni» va «Tannarx» minglar ajratgichini bir xil qabul qiladi (oddiy, U+00A0, U+202F; sinovchi 13-ssenariy). */
class OpeningExcelNumbersTest {

    @Test
    void qtyAcceptsAllThousandsSpaces() {
        assertThat(OpeningExcel.qty("1200")).isEqualTo(1200);
        assertThat(OpeningExcel.qty("1 200")).isEqualTo(1200);
        assertThat(OpeningExcel.qty("1\u00a0200")).isEqualTo(1200);
        assertThat(OpeningExcel.qty("1\u202f200")).isEqualTo(1200);
        assertThat(OpeningExcel.qty("1\u2007200")).isEqualTo(1200);
        assertThat(OpeningExcel.qty("\u00a012\u00a0345\u00a0")).isEqualTo(12345);
    }

    @Test
    void qtyStillRejectsNonIntegers() {
        assertThatThrownBy(() -> OpeningExcel.qty("1,5")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> OpeningExcel.qty("0")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> OpeningExcel.qty("-3")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> OpeningExcel.qty("\u00a0")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void moneyAcceptsSameSpacesAsQty() {
        assertThat(OpeningExcel.money("1 234,56", false)).isEqualTo("1234.56");
        assertThat(OpeningExcel.money("1\u00a0234,56", false)).isEqualTo("1234.56");
        assertThat(OpeningExcel.money("1\u202f234,56", false)).isEqualTo("1234.56");
        assertThat(OpeningExcel.money("12.500,50", false)).isEqualTo("12500.50");
        assertThat(OpeningExcel.money("", true)).isEqualTo("0");
    }
}
