package uz.yuzplus.catalog.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.excel.ExcelText;

/** Import ustasi xato roʻyxati CSV’ini qaytadan yuklash: biz qoʻygan «'» olib tashlanadi, foydalanuvchiniki qoladi. */
class ProductImportFileTest {

    @Test
    void exportedErrorCsvRoundTrips() {
        List<String> original = List.of("=Paracetamol", "-5", "+998901234567", "@cmd", "'abc", "Noutbuk");
        // Frontend `toCsv` (csvSafe + «;» + BOM) bilan bir xil yozuv
        StringBuilder csv = new StringBuilder("\uFEFFNomi;Izoh\r\n");
        for (String v : original) {
            csv.append(ExcelText.safe(v)).append(";x\r\n");
        }
        List<List<String>> rows = ProductImport.readCsv(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
        assertThat(rows.subList(1, rows.size()).stream().map(List::getFirst).toList()).isEqualTo(original);
    }

    @Test
    void quotedCsvCellAndSpacesAroundAreHandled() {
        byte[] csv = "Nomi;Izoh\r\n\"'=A;B\"; '-1 \r\n".getBytes(StandardCharsets.UTF_8);
        List<List<String>> rows = ProductImport.readCsv(new ByteArrayInputStream(csv));
        assertThat(rows.get(1)).containsExactly("=A;B", "-1");
    }

    @Test
    void xlsxTextCellWithOurPrefixIsUnquoted() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            var row = wb.createSheet("A").createRow(0);
            Cell ours = row.createCell(0);
            ours.setCellValue("'-5");
            Cell user = row.createCell(1);
            user.setCellValue("'abc");
            DataFormatter fmt = new DataFormatter();
            assertThat(ProductExcel.cellText(ours, fmt)).isEqualTo("-5");
            assertThat(ProductExcel.cellText(user, fmt)).isEqualTo("'abc");
        }
    }
}
