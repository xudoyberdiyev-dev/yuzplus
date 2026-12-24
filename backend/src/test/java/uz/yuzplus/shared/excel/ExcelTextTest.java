package uz.yuzplus.shared.excel;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ExcelTextTest {

    @Test
    void formulaInjection() {
        assertThat(ExcelText.safe(null)).isEmpty();
        assertThat(ExcelText.safe("")).isEmpty();
        assertThat(ExcelText.safe("Noutbuk")).isEqualTo("Noutbuk");
        assertThat(ExcelText.safe("=SUM(A1)")).isEqualTo("'=SUM(A1)");
        assertThat(ExcelText.safe("+998")).isEqualTo("'+998");
        assertThat(ExcelText.safe("-1")).isEqualTo("'-1");
        assertThat(ExcelText.safe("@cmd")).isEqualTo("'@cmd");
        assertThat(ExcelText.safe("\t=1")).isEqualTo("'\t=1");
        assertThat(ExcelText.safe("A=1")).isEqualTo("A=1");
    }
}
