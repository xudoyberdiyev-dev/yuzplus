package uz.yuzplus.identity.asset;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import uz.yuzplus.identity.asset.Assets.AssetExport;
import uz.yuzplus.identity.asset.Assets.AssetRow;
import uz.yuzplus.shared.text.Texts;

/** V2-M1 Inventar .xlsx: kesilgan eksport ogohlantirishi, «quote prefix» va fayl nomi — haqiqiy messages.properties ustida. */
class AssetsExcelTest {

    private static AssetsExcel excel() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return new AssetsExcel(new Texts(source));
    }

    private static AssetRow row(long id, String inv, String name, String cost) {
        return new AssetRow(id, inv, name, "Kompyuter", cost, LocalDate.of(2026, 3, 15), 1, "Toshkent", null, null, null,
                "IN_USE", null, null, null, 0);
    }

    private static XSSFWorkbook write(AssetExport export) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        excel().list(export, Texts.UZ, out);
        return new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()));
    }

    @Test
    void truncatedExportWarnsUnderTotal() throws IOException {
        var rows = List.of(row(1, "INV-1", "Noutbuk", "100.00"), row(2, "INV-2", "Printer", "50.50"));
        try (XSSFWorkbook wb = write(new AssetExport(rows, 2, true))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(3).getCell(0).getStringCellValue()).isEqualTo("Jami: 2 ta buyum");
            assertThat(sh.getRow(3).getCell(3).getNumericCellValue()).isEqualTo(150.50);
            assertThat(sh.getRow(4).getCell(0).getStringCellValue())
                    .isEqualTo("Faylda faqat birinchi 2 qator — qolganini koʻrish uchun filtrni toraytiring.");
            assertThat(sh.getLastRowNum()).isEqualTo(4);
        }
        try (XSSFWorkbook wb = write(new AssetExport(rows, 50_000, false))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(3); // sarlavha + 2 buyum + jami, ogohlantirish yoʻq
        }
        assertThat(AssetsExcel.count(50_000)).isEqualTo("50\u00A0000");
        assertThat(AssetsExcel.count(999)).isEqualTo("999");
    }

    @Test
    void dangerousTextKeptAsIsWithQuotePrefix() throws IOException {
        var rows = List.of(row(1, " =INV-1", "@cmd", "1.00"), row(2, "INV-2", "Noutbuk", "1.00"));
        try (XSSFWorkbook wb = write(new AssetExport(rows, 50_000, false))) {
            Sheet sh = wb.getSheetAt(0);
            assertThat(sh.getRow(1).getCell(0).getStringCellValue()).isEqualTo("@cmd");
            assertThat(sh.getRow(1).getCell(0).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(sh.getRow(1).getCell(1).getStringCellValue()).isEqualTo(" =INV-1");
            assertThat(sh.getRow(1).getCell(1).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(sh.getRow(2).getCell(0).getStringCellValue()).isEqualTo("Noutbuk");
            assertThat(sh.getRow(2).getCell(0).getCellStyle().getQuotePrefixed()).isFalse();
        }
    }

    @Test
    void historyFileNameFallsBackToId() {
        assertThat(AssetsController.historyFileName(7, "INV-0001")).isEqualTo("inventar-tarix-INV-0001.xlsx");
        assertThat(AssetsController.historyFileName(7, "ИНВ №1/2")).isEqualTo("inventar-tarix-12.xlsx");
        assertThat(AssetsController.historyFileName(42, "ИНВ")).isEqualTo("inventar-tarix-42.xlsx");
        assertThat(AssetsController.historyFileName(42, null)).isEqualTo("inventar-tarix-42.xlsx");
    }
}
