package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import uz.yuzplus.catalog.CatalogImport;
import uz.yuzplus.integration.opening.MigrationModels.SheetPlan;
import uz.yuzplus.integration.opening.MigrationSheets.SheetGuess;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
import uz.yuzplus.integration.opening.OpeningImportSheets.Parsed;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Koʻchirish va BQ importi: oxirgi qatordagi (A1048576) bitta qiymat 1 mln qatorli tsiklga aylanmaydi (faqat faylda bor qatorlar
 * koʻriladi), chegaradan oshgan varaq darhol {@code import.tooManyRows}.
 */
class MigrationRowLimitTest {

    private static final int LAST_ROW = SpreadsheetVersion.EXCEL2007.getLastRowIndex();

    private static void row(Sheet s, int i, String... values) {
        Row r = s.createRow(i);
        for (int c = 0; c < values.length; c++) {
            r.createCell(c).setCellValue(values[c]);
        }
    }

    private static byte[] bytes(XSSFWorkbook wb) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    /** Varaq turi aniqlash: A1048576 dagi qiymat — tez, faqat 2 ta maʼlumot qatori sanaladi. */
    @Test
    void classifyLastRowFast() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Kassa va bank");
            row(s, 0, "Filial", "Hisob", "Summa");
            row(s, 1, "TSH", "Asosiy kassa", "1000000");
            row(s, LAST_ROW, "TSH", "Bank", "5");
            long start = System.nanoTime();
            List<SheetGuess> g = MigrationSheets.classify(wb);
            assertThat(ms(start)).isLessThan(5_000);
            assertThat(g).hasSize(1);
            assertThat(g.getFirst().rows()).isEqualTo(2);
        }
    }

    /** Sanash chegaradan keyin toʻxtaydi: MAX+1 qaytadi (chaqiruvchi «> MAX» da rad etadi). */
    @Test
    void dataRowsStopsAfterLimit() throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Tovar");
            row(s, 0, "Mahsulot kodi");
            for (int i = 1; i <= Migrations.MAX_ROWS + 10; i++) {
                s.createRow(i).createCell(0).setCellValue("K" + i);
            }
            assertThat(MigrationSheets.dataRows(s, 1, new DataFormatter())).isEqualTo(Migrations.MAX_ROWS + 1);
        }
    }

    /** BQ fayli: A1048576 dagi qator tez oʻqiladi, qator raqami saqlanadi. */
    @Test
    void openingSheetLastRowFast() throws IOException {
        byte[] file;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Kassa va bank");
            row(s, 0, "Filial", "Hisob", "Summa");
            row(s, 1, "TSH", "Asosiy kassa", "3500000");
            row(s, LAST_ROW, "TSH", "Bank", "5");
            file = bytes(wb);
        }
        long start = System.nanoTime();
        Parsed parsed = OpeningImportSheets.read(new ByteArrayInputStream(file));
        assertThat(ms(start)).isLessThan(5_000);
        assertThat(parsed.sheets()).hasSize(1);
        assertThat(parsed.sheets().getFirst().rows()).hasSize(2);
        assertThat(parsed.sheets().getFirst().rows().getLast().rowNo()).isEqualTo(LAST_ROW + 1);
    }

    /** BQ fayli: chegaradan oshgan varaq — darhol tooManyRows (400). */
    @Test
    void openingSheetTooManyRows() throws IOException {
        byte[] file;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Kassa va bank");
            row(s, 0, "Filial", "Hisob", "Summa");
            for (int i = 1; i <= Migrations.MAX_ROWS + 1; i++) {
                row(s, i, "TSH", "Kassa " + i, "1");
            }
            file = bytes(wb);
        }
        assertThatThrownBy(() -> OpeningImportSheets.read(new ByteArrayInputStream(file)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("import.tooManyRows");
                });
    }

    /** Katalog varaqi: A1048576 dagi qator tez, chegaradan oshgani — tooManyRows. */
    @Test
    void catalogRowsLastRowAndLimit() throws IOException {
        SheetPlan plan = new SheetPlan(0, "Mahsulotlar", SheetKind.PRODUCTS, 1, Map.of("code", 0, "name", 1));
        byte[] sparse;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Mahsulotlar");
            row(s, 0, "Mahsulot kodi", "Mahsulot nomi");
            row(s, 1, "1001", "Paratsetamol");
            row(s, LAST_ROW, "1002", "Sitramon");
            sparse = bytes(wb);
        }
        long start = System.nanoTime();
        List<CatalogImport.Row> rows = Migrations.rows(sparse, plan);
        assertThat(ms(start)).isLessThan(5_000);
        assertThat(rows).hasSize(2);

        byte[] big;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Mahsulotlar");
            row(s, 0, "Mahsulot kodi", "Mahsulot nomi");
            for (int i = 1; i <= CatalogImport.MAX_PRODUCTS + 1; i++) {
                row(s, i, "K" + i, "N" + i);
            }
            big = bytes(wb);
        }
        assertThatThrownBy(() -> Migrations.rows(big, plan))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.tooManyRows"));
    }
}
