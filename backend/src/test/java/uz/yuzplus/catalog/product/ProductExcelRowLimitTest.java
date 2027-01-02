package uz.yuzplus.catalog.product;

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

/** Mahsulot Excel importi: oxirgi qatordagi (A1048576) bitta qiymat 1 mln qatorli tsiklga aylanmaydi — darhol tooManyRows. */
class ProductExcelRowLimitTest {

    private static final int LAST_ROW = SpreadsheetVersion.EXCEL2007.getLastRowIndex();

    private static byte[] xlsx(int valueRow, String value, boolean emptyFormattedTail) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Mahsulotlar");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("Nomi");
            header.createCell(1).setCellValue("Birlik");
            Row one = sheet.createRow(1);
            one.createCell(0).setCellValue("Sitramon");
            one.createCell(1).setCellValue("dona");
            if (value != null) {
                sheet.createRow(valueRow).createCell(0).setCellValue(value);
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
        byte[] file = xlsx(LAST_ROW, "x", false);
        long start = System.nanoTime();
        assertThatThrownBy(() -> ProductExcel.parse(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("import.tooManyRows");
                });
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000);
    }

    /** Chegaradan bitta keyingi qatordagi qiymat ham rad etiladi (MAX+1 qator). */
    @Test
    void valueRightAfterLimitRejected() throws IOException {
        byte[] file = xlsx(ProductExcel.MAX_IMPORT_ROWS + 1, "x", false);
        assertThatThrownBy(() -> ProductExcel.parse(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.tooManyRows"));
    }

    /** Oxirgi qatorgacha boʻsh (formatlangan) qatorlar — xato emas, tez oʻqiladi, qatorlar soni chegaradan oshmaydi. */
    @Test
    void emptyFormattedTailAccepted() throws IOException {
        byte[] file = xlsx(0, null, true);
        long start = System.nanoTime();
        List<Map<String, String>> rows = ProductExcel.parse(new ByteArrayInputStream(file));
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("Nomi", "Sitramon");
    }

    /** Aynan chegara qatori (MAX-qator) qabul qilinadi. */
    @Test
    void lastAllowedRowAccepted() throws IOException {
        byte[] file = xlsx(ProductExcel.MAX_IMPORT_ROWS, "Oxirgi", false);
        List<Map<String, String>> rows = ProductExcel.parse(new ByteArrayInputStream(file));
        assertThat(rows).hasSize(ProductExcel.MAX_IMPORT_ROWS);
        assertThat(rows.getLast()).containsEntry("Nomi", "Oxirgi");
    }
}
