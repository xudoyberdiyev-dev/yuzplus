package uz.yuzplus.inventory.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import uz.yuzplus.shared.error.YuzplusException;

/** BQ Excel importi: oxirgi qatordagi (A1048576) bitta qiymat 1 mln qatorli tsiklga aylanmaydi — darhol tooManyRows. */
class OpeningExcelRowLimitTest {

    private static final int LAST_ROW = SpreadsheetVersion.EXCEL2007.getLastRowIndex();

    private static byte[] xlsx(int valueRow, boolean emptyFormattedTail) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Qoldiq");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("Mahsulot kodi");
            header.createCell(1).setCellValue("Soni");
            header.createCell(2).setCellValue("Yaroqlilik");
            Row one = sheet.createRow(1);
            one.createCell(0).setCellValue("P-1");
            one.createCell(1).setCellValue("5");
            one.createCell(2).setCellValue("01.01.2028");
            if (valueRow > 0) {
                sheet.createRow(valueRow).createCell(0).setCellValue("P-2");
            }
            if (emptyFormattedTail) {
                sheet.createRow(LAST_ROW).createCell(0).setCellValue("");
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void valueInLastRowRejectedFast() throws IOException {
        byte[] file = xlsx(LAST_ROW, false);
        long start = System.nanoTime();
        assertThatThrownBy(() -> OpeningExcel.read(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("import.tooManyRows");
                });
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000);
    }

    @Test
    void valueRightAfterLimitRejected() throws IOException {
        byte[] file = xlsx(OpeningModels.MAX_LINES + 1, false);
        assertThatThrownBy(() -> OpeningExcel.read(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.tooManyRows"));
    }

    /** Oxirgi qatorgacha boʻsh (formatlangan) qatorlar — xato emas; oʻqilgan qatorlar soni ≤ MAX+1. */
    @Test
    void emptyFormattedTailAccepted() throws IOException {
        byte[] file = xlsx(0, true);
        long start = System.nanoTime();
        List<Map<String, Object>> rows = OpeningExcel.read(new ByteArrayInputStream(file));
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("Mahsulot kodi", "P-1");
    }

    /** Aynan chegara qatori qabul qilinadi (importFile dagi «> MAX» tekshiruvi oʻzgarmagan). */
    @Test
    void lastAllowedRowAccepted() throws IOException {
        byte[] file = xlsx(OpeningModels.MAX_LINES, false);
        List<Map<String, Object>> rows = OpeningExcel.read(new ByteArrayInputStream(file));
        assertThat(rows).hasSize(OpeningModels.MAX_LINES);
    }
}
