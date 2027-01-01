package uz.yuzplus.shared.excel;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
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

    @Test
    void importCellKeepsFullNumbersPercentDatesAndZeros() throws Exception {
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
            var row = wb.createSheet("A").createRow(0);
            var fmt = new org.apache.poi.ss.usermodel.DataFormatter(java.util.Locale.ROOT);
            row.createCell(0).setCellValue(4780091100014d);
            assertThat(ExcelText.cell(row.getCell(0), fmt)).isEqualTo("4780091100014");
            row.createCell(1).setCellValue(0.12);
            row.getCell(1).setCellStyle(style(wb, "0%"));
            assertThat(ExcelText.cell(row.getCell(1), fmt)).isEqualTo("12");
            row.createCell(2).setCellValue(0.075);
            row.getCell(2).setCellStyle(style(wb, "0.00%"));
            assertThat(ExcelText.cell(row.getCell(2), fmt)).isEqualTo("7.5");
            row.createCell(3).setCellValue(0.12);
            assertThat(ExcelText.cell(row.getCell(3), fmt)).isEqualTo("0.12");
            row.createCell(4).setCellValue(java.time.LocalDate.of(2029, 9, 30));
            row.getCell(4).setCellStyle(style(wb, "m/d/yy"));
            assertThat(ExcelText.cell(row.getCell(4), fmt)).isEqualTo("30.09.2029");
            row.createCell(5).setCellValue(1045);
            row.getCell(5).setCellStyle(style(wb, "00000000"));
            assertThat(ExcelText.cell(row.getCell(5), fmt)).isEqualTo("00001045");
            row.createCell(6).setCellValue("\u00a0Dori\u202f");
            assertThat(ExcelText.cell(row.getCell(6), fmt)).isEqualTo("Dori");
            row.createCell(7).setCellFormula("A1");
            wb.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(row.getCell(7));
            assertThat(ExcelText.cell(row.getCell(7), fmt)).isEqualTo("4780091100014");
            // Formula — saqlangan natijasi turiga qarab, formula matni emas
            row.createCell(8).setCellFormula("\"Dori\"&\" 500\"");
            row.createCell(9).setCellFormula("1=1");
            row.createCell(10).setCellFormula("1/0");
            var eval = wb.getCreationHelper().createFormulaEvaluator();
            eval.evaluateFormulaCell(row.getCell(8));
            eval.evaluateFormulaCell(row.getCell(9));
            eval.evaluateFormulaCell(row.getCell(10));
            assertThat(ExcelText.cell(row.getCell(8), fmt)).isEqualTo("Dori 500");
            assertThat(ExcelText.cell(row.getCell(9), fmt)).isEqualTo("TRUE");
            assertThat(ExcelText.cell(row.getCell(10), fmt)).isEmpty();
            row.createCell(11).setCellValue(false);
            assertThat(ExcelText.cell(row.getCell(11), fmt)).isEqualTo("FALSE");
            assertThat(ExcelText.cell(null, fmt)).isEmpty();
        }
    }

    private static org.apache.poi.ss.usermodel.CellStyle style(org.apache.poi.ss.usermodel.Workbook wb, String format) {
        var s = wb.createCellStyle();
        s.setDataFormat(wb.createDataFormat().getFormat(format));
        return s;
    }

    @Test
    void literalPercentAndTooLongNumbers() throws Exception {
        assertThat(ExcelText.percent("0%")).isTrue();
        assertThat(ExcelText.percent("0.00%")).isTrue();
        assertThat(ExcelText.percent("0\"%\"")).isFalse();
        assertThat(ExcelText.percent("0\\%")).isFalse();
        assertThat(ExcelText.percent("General")).isFalse();
        assertThat(ExcelText.percent(null)).isFalse();
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
            var row = wb.createSheet("A").createRow(0);
            var fmt = new org.apache.poi.ss.usermodel.DataFormatter(java.util.Locale.ROOT);
            row.createCell(0).setCellValue(12);
            row.getCell(0).setCellStyle(style(wb, "0\"%\""));
            assertThat(ExcelText.cell(row.getCell(0), fmt)).isEqualTo("12");
            // 17 xonali MXIK son boʻlsa Excel oxirgi raqamlarini yoʻqotadi — kod oʻrniga oʻtib ketmasin
            row.createCell(1).setCellValue(13004001001000101d);
            assertThat(ExcelText.cell(row.getCell(1), fmt)).doesNotMatch("\\d+").doesNotMatch("[0-9A-Za-z-]+");
            row.createCell(2).setCellValue(31234567890123d);
            assertThat(ExcelText.cell(row.getCell(2), fmt)).isEqualTo("31234567890123");
        }
    }

    @Test
    void numberOneParserForAllImports() {
        assertThat(ExcelText.number("1.250.000,50")).isEqualByComparingTo("1250000.50");
        assertThat(ExcelText.number("1 250 000,50")).isEqualByComparingTo("1250000.50");
        assertThat(ExcelText.number("1\u00a0250\u00a0000,50")).isEqualByComparingTo("1250000.50");
        assertThat(ExcelText.number("1\u202f250\u202f000,50")).isEqualByComparingTo("1250000.50");
        assertThat(ExcelText.number("1,250,000.50")).isEqualByComparingTo("1250000.50");
        assertThat(ExcelText.number("1250000.5")).isEqualByComparingTo("1250000.50");
        assertThat(ExcelText.number("1.250.000")).isEqualByComparingTo("1250000");
        assertThat(ExcelText.number("12,5")).isEqualByComparingTo("12.5");
        assertThat(ExcelText.number("5 000 000 soʻm")).isEqualByComparingTo("5000000");
        assertThat(ExcelText.number("(5)")).isEqualByComparingTo("-5");
        assertThat(ExcelText.number("-5")).isEqualByComparingTo("-5");
        assertThat(ExcelText.number("0")).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(ExcelText.number(null)).isNull();
        assertThat(ExcelText.number("")).isNull();
        assertThat(ExcelText.number(" \u00a0")).isNull();
        assertThat(ExcelText.number("abc")).isNull();
        assertThat(ExcelText.number("1.2.3,4,5")).isNull();
        assertThat(ExcelText.number("12345678901234567")).isNull();
    }
}
