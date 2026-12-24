package uz.yuzplus.shared.excel;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ExcelTextTest {

    @Test
    void csvFormulaInjection() {
        assertThat(ExcelText.safe(null)).isEmpty();
        assertThat(ExcelText.safe("")).isEmpty();
        assertThat(ExcelText.safe("Noutbuk")).isEqualTo("Noutbuk");
        assertThat(ExcelText.safe("=SUM(A1)")).isEqualTo("'=SUM(A1)");
        assertThat(ExcelText.safe("+998")).isEqualTo("'+998");
        assertThat(ExcelText.safe("-1")).isEqualTo("'-1");
        assertThat(ExcelText.safe("@cmd")).isEqualTo("'@cmd");
        assertThat(ExcelText.safe("\t=1")).isEqualTo("'\t=1");
        assertThat(ExcelText.safe("  =1")).isEqualTo("'  =1");
        assertThat(ExcelText.safe("A=1")).isEqualTo("A=1");
    }

    @Test
    void dangerousSkipsLeadingWhitespace() {
        assertThat(ExcelText.dangerous(null)).isFalse();
        assertThat(ExcelText.dangerous("")).isFalse();
        assertThat(ExcelText.dangerous("   ")).isFalse();
        assertThat(ExcelText.dangerous("Noutbuk")).isFalse();
        assertThat(ExcelText.dangerous("A=1")).isFalse();
        assertThat(ExcelText.dangerous(" Noutbuk -1")).isFalse();
        assertThat(ExcelText.dangerous("=1")).isTrue();
        assertThat(ExcelText.dangerous("\t")).isTrue();
        assertThat(ExcelText.dangerous("\rx")).isTrue();
        assertThat(ExcelText.dangerous(" =HYPERLINK(1)")).isTrue();
        assertThat(ExcelText.dangerous("\n+998")).isTrue();
        assertThat(ExcelText.dangerous("\u00A0-1")).isTrue();
        assertThat(ExcelText.dangerous(" \n @cmd")).isTrue();
    }
}
