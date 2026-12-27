package uz.yuzplus.shared.excel;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/** .xlsx eksport: xavfli boshlanishli matn «quote prefix» bilan, matn va bezak oʻzgarmaydi. */
class ExcelCellsTest {

    @Test
    void oqimliKitobdaHarQator() throws IOException {
        byte[] file;
        int styles;
        try (SXSSFWorkbook wb = new SXSSFWorkbook(10); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Font bold = wb.createFont();
            bold.setBold(true);
            CellStyle right = wb.createCellStyle();
            right.setFont(bold);
            right.setAlignment(HorizontalAlignment.RIGHT);
            Sheet sheet = wb.createSheet("A");
            for (int i = 0; i < 500; i++) { // oynadan (10) koʻp — eski qatorlar diskka tushadi
                Row row = sheet.createRow(i);
                row.createCell(0).setCellValue("=1+1");
                row.createCell(1).setCellValue("Analgin");
                row.createCell(2).setCellValue(-5);
                Cell styled = row.createCell(3);
                styled.setCellValue("@nom");
                styled.setCellStyle(right);
                ExcelCells.protect(row);
            }
            styles = wb.getNumCellStyles();
            wb.write(out);
            file = out.toByteArray();
        }
        assertThat(styles).as("har katakka yangi uslub ochilmaydi").isLessThanOrEqualTo(4);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            for (int i : List.of(0, 250, 499)) {
                Row row = wb.getSheetAt(0).getRow(i);
                assertThat(row.getCell(0).getStringCellValue()).isEqualTo("=1+1");
                assertThat(row.getCell(0).getCellStyle().getQuotePrefixed()).isTrue();
                assertThat(row.getCell(1).getCellStyle().getQuotePrefixed()).isFalse();
                assertThat(row.getCell(2).getNumericCellValue()).isEqualTo(-5);
                CellStyle s = row.getCell(3).getCellStyle();
                assertThat(s.getQuotePrefixed()).isTrue();
                assertThat(s.getAlignment()).isEqualTo(HorizontalAlignment.RIGHT);
                assertThat(wb.getFontAt(s.getFontIndex()).getBold()).isTrue();
            }
        }
    }

    @Test
    void oddiyKitobdaBirMarta() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Row row = wb.createSheet("A").createRow(0);
            row.createCell(0).setCellValue("+998");
            row.createCell(1).setCellValue("Dorixona");
            wb.createSheet("B").createRow(3).createCell(1).setCellValue("-izoh");
            ExcelCells.protect(wb);
            int n = wb.getNumCellStyles();
            ExcelCells.protect(wb); // takror — oʻzgarmaydi
            assertThat(wb.getNumCellStyles()).isEqualTo(n);
            assertThat(row.getCell(0).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(row.getCell(1).getCellStyle().getQuotePrefixed()).isFalse();
            assertThat(wb.getSheet("B").getRow(3).getCell(1).getCellStyle().getQuotePrefixed()).isTrue();
        }
    }

    /**
     * Yangi .xlsx eksport qoʻshilsa ham himoyasiz qolmasin. Istisno: oʻzgarmas matnli shablon ({@code OpeningExcel}) va koʻchish
     * ustasi fayllari ({@code integration/opening}).
     */
    @Test
    void harExcelYozuvchiHimoyadanFoydalanadi() throws IOException {
        Path migration = Path.of("src/main/java/uz/yuzplus/integration/opening");
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<String> bad = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.startsWith(migration) && !p.endsWith("OpeningExcel.java"))
                    .filter(p -> {
                        try {
                            String s = Files.readString(p);
                            return s.contains("SSFWorkbook(") && s.contains(".write(") && !s.contains("ExcelCells.protect(")
                                    && !s.contains("setQuotePrefixed(true)");
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .map(Path::toString)
                    .toList();
            assertThat(bad).isEmpty();
        }
    }
}
