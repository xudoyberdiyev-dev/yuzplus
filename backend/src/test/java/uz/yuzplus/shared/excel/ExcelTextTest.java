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
        assertThat(ExcelText.dangerous("\uFEFF=1")).isTrue();
        assertThat(ExcelText.dangerous("\uFEFF Ali")).isFalse();
    }

    @Test
    void unquoteReversesOnlyOurPrefix() {
        assertThat(ExcelText.unquote(null)).isNull();
        assertThat(ExcelText.unquote("")).isEmpty();
        assertThat(ExcelText.unquote("'")).isEqualTo("'");
        assertThat(ExcelText.unquote("'=SUM(A1)")).isEqualTo("=SUM(A1)");
        assertThat(ExcelText.unquote("'+998")).isEqualTo("+998");
        assertThat(ExcelText.unquote("'-1")).isEqualTo("-1");
        assertThat(ExcelText.unquote("'@cmd")).isEqualTo("@cmd");
        assertThat(ExcelText.unquote("'\t=1")).isEqualTo("\t=1");
        assertThat(ExcelText.unquote("'\rx")).isEqualTo("\rx");
        assertThat(ExcelText.unquote("'  =1")).isEqualTo("  =1");
        // Foydalanuvchining oʻz «'» belgisi — tegilmaydi
        assertThat(ExcelText.unquote("'abc")).isEqualTo("'abc");
        assertThat(ExcelText.unquote("'s Gravenhage")).isEqualTo("'s Gravenhage");
        assertThat(ExcelText.unquote("''=1")).isEqualTo("''=1");
        assertThat(ExcelText.unquote("=1")).isEqualTo("=1");
        assertThat(ExcelText.unquote("A'=1")).isEqualTo("A'=1");
    }

    @Test
    void unquoteIsInverseOfSafe() {
        for (String v : new String[] {"Noutbuk", "=SUM(A1)", "+998", "-1", "@cmd", "\t=1", "\rx", "  =1", " \n @cmd", "'abc"}) {
            assertThat(ExcelText.unquote(ExcelText.safe(v))).as(v).isEqualTo(v);
        }
    }
}
