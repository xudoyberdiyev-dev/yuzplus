package uz.yuzplus.shared.pdf;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** KS5-5: PDF dagi kasr miqdor — frontend {@code formatQuantity(q, scale)} bilan bir xil. */
class PdfFormatTest {

    private static final String NB = "\u00A0";

    @Test
    void qtyWithScale() {
        assertThat(PdfFormat.qty(1250, 0)).isEqualTo("1" + NB + "250");
        assertThat(PdfFormat.qty(1500, 3)).isEqualTo("1,500");
        assertThat(PdfFormat.qty(5, 3)).isEqualTo("0,005");
        assertThat(PdfFormat.qty(1234500, 3)).isEqualTo("1" + NB + "234,500");
        assertThat(PdfFormat.qty(25, 1)).isEqualTo("2,5");
        assertThat(PdfFormat.qty(-1500, 3)).isEqualTo("-1,500");
    }

    @Test
    void qtyTotalSumsSameScaleAndGroupsMixed() {
        assertThat(PdfFormat.qtyTotal(List.of(new PdfFormat.Qty(10, 0, "dona"), new PdfFormat.Qty(1240, 0, "quti"))))
                .isEqualTo("1" + NB + "250");
        assertThat(PdfFormat.qtyTotal(List.of(new PdfFormat.Qty(1500, 3, "kg"), new PdfFormat.Qty(2000, 3, "kg")))).isEqualTo("3,500" + NB + "kg");
        assertThat(PdfFormat.qtyTotal(List.of(new PdfFormat.Qty(12, 0, "dona"), new PdfFormat.Qty(1500, 3, "kg"),
                new PdfFormat.Qty(2000, 3, "kg")))).isEqualTo("12 · 3,500" + NB + "kg");
        assertThat(PdfFormat.qtyTotal(List.of())).isEqualTo("0");
    }
}
