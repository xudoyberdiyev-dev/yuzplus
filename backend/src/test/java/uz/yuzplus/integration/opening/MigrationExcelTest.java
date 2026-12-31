package uz.yuzplus.integration.opening;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import uz.yuzplus.integration.opening.MigrationExcel.ErrorRow;
import uz.yuzplus.integration.opening.MigrationExcel.Labels;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
import uz.yuzplus.integration.opening.OpeningImports.MissingProduct;

/** KOʻCH-4: xatolar fayli (asl ustunlar + «Xato») va «Yetishmayotgan mahsulotlar» fayli. */
class MigrationExcelTest {

    private static final Labels LABELS = new Labels("Xato", "Umumiy xatolar", "Fayl", "Varaq");

    private static byte[] smartUpGoods() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Tovar");
            s.createRow(0).createCell(0).setCellValue("Остатки товаров");
            String[][] rows = {
                    {"Склад", "Код", "Наименование", "Серия", "Срок годности", "Себестоимость", "Количество"},
                    {"Asosiy", "1001", "Paratsetamol", "P-1", "30.09.2028", "1200", "10"},
                    {"Asosiy", "1002", "Ibuprofen", "", "30.09.2028", "1500", "-5"}};
            for (int i = 0; i < rows.length; i++) {
                Row r = s.createRow(i + 2);
                for (int c = 0; c < rows[i].length; c++) {
                    r.createCell(c).setCellValue(rows[i][c]);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void errorRowsKeepOriginalColumnsAndGetErrorColumn() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MigrationExcel.errors(List.of(smartUpGoods()), List.of("smartup.xlsx"), List.of(
                new ErrorRow(0, "Tovar", 5, "Partiya koʻrsatilmagan"),
                new ErrorRow(0, "Tovar", 5, "Soni — butun musbat son"),
                new ErrorRow(0, "Kassa", null, "Varaq tanilmadi")), LABELS, out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            Sheet t = wb.getSheet("Tovar");
            assertThat(t.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Склад");
            assertThat(t.getRow(0).getCell(7).getStringCellValue()).isEqualTo("Xato");
            assertThat(t.getLastRowNum()).isEqualTo(1);
            assertThat(t.getRow(1).getCell(1).getStringCellValue()).isEqualTo("1002");
            assertThat(t.getRow(1).getCell(6).getStringCellValue()).isEqualTo("-5");
            assertThat(t.getRow(1).getCell(7).getStringCellValue()).isEqualTo("Partiya koʻrsatilmagan; Soni — butun musbat son");
            Sheet g = wb.getSheet("Umumiy xatolar");
            assertThat(g.getRow(1).getCell(0).getStringCellValue()).isEqualTo("smartup.xlsx");
            assertThat(g.getRow(1).getCell(2).getStringCellValue()).isEqualTo("Varaq tanilmadi");
        }
    }

    @Test
    void missingProductsFileIsAProductSheetForTheWizard() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MigrationExcel.missingProducts(List.of(new MissingProduct("1001", "4780000000017", "Paratsetamol 500 mg"),
                new MissingProduct("", "", "Ibuprofen 200 mg")), out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet s = wb.getSheet("Mahsulotlar");
            assertThat(s.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Kod");
            assertThat(s.getRow(1).getCell(1).getStringCellValue()).isEqualTo("Paratsetamol 500 mg");
            assertThat(s.getRow(1).getCell(5).getStringCellValue()).isEqualTo("4780000000017");
            assertThat(s.getRow(2).getCell(1).getStringCellValue()).isEqualTo("Ibuprofen 200 mg");
            List<MigrationSheets.SheetGuess> g = MigrationSheets.classify(wb);
            assertThat(g).extracting(MigrationSheets.SheetGuess::kind).containsExactly(SheetKind.PRODUCTS);
            assertThat(g.getFirst().rows()).isEqualTo(2);
        }
    }

    @Test
    void errorRowsKeepNumbersAndDatesForReupload() throws Exception {
        byte[] file;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Tovar");
            Row h = s.createRow(0);
            String[] titles = {"Shtrix kod", "Partiya", "Yaroqlilik", "Tannarx", "Soni"};
            for (int i = 0; i < titles.length; i++) {
                h.createCell(i).setCellValue(titles[i]);
            }
            Row r = s.createRow(1);
            r.createCell(0).setCellValue(4780091100014d);
            r.createCell(1).setCellValue("=1+1");
            r.createCell(3).setCellValue(850.125);
            r.createCell(2).setCellValue(java.time.LocalDate.of(2029, 9, 10));
            var date = wb.createCellStyle();
            date.setDataFormat((short) 14);
            r.getCell(2).setCellStyle(date);
            wb.write(out);
            file = out.toByteArray();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MigrationExcel.errors(List.of(file), List.of("a.xlsx"), List.of(new ErrorRow(0, "Tovar", 2, "Soni yoʻq")), LABELS, out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Row r = wb.getSheet("Tovar").getRow(1);
            // Son — son boʻlib qoladi: qayta yuklashda 850,125 ming marta kattalashmaydi, shtrix-kod toʻliq
            assertThat(OpeningImportSheets.amount(java.math.BigDecimal.valueOf(r.getCell(3).getNumericCellValue()))).isEqualByComparingTo("850.13");
            assertThat(uz.yuzplus.shared.excel.ExcelText.cell(r.getCell(0), new org.apache.poi.ss.usermodel.DataFormatter())).isEqualTo("4780091100014");
            assertThat(r.getCell(0).getCellStyle().getDataFormatString()).isEqualTo("0");
            // Foydalanuvchi matni formula boʻlib ishlamaydi
            assertThat(r.getCell(1).getStringCellValue()).isEqualTo("=1+1");
            assertThat(r.getCell(1).getCellStyle().getQuotePrefixed()).isTrue();
            assertThat(r.getCell(2).getStringCellValue()).isEqualTo("10.09.2029");
        }
    }

    /** Xatolar fayli ham umumiy Excel oʻrin chegarasida: ikkala oʻrin band — 429, boʻshagach ishlaydi. */
    @Test
    void errorsFileWaitsForSharedExcelSlot() throws Exception {
        byte[] file = smartUpGoods();
        List<ErrorRow> errors = List.of(new ErrorRow(0, "Tovar", 5, "Xato"));
        var held = new java.util.concurrent.CountDownLatch(2);
        var done = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 2; i++) {
                long id = 50 + i; // bitta kompaniyaga bitta oʻrin — ikki kompaniya global chegarani toʻldiradi
                var company = new uz.yuzplus.shared.tenant.Tenant(id, uz.yuzplus.shared.tenant.Tenant.schemaFor(id));
                pool.submit(() -> {
                    try (var _ = uz.yuzplus.shared.tenant.TenantContext.enter(company);
                            uz.yuzplus.shared.excel.ExcelUploadGuard.Permit _ = uz.yuzplus.shared.excel.ExcelUploadGuard.permit()) {
                        held.countDown();
                        done.await();
                    }
                    return null;
                });
            }
            assertThat(held.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> MigrationExcel.errors(List.of(file), List.of("a.xlsx"), errors, LABELS, new ByteArrayOutputStream()))
                    .isInstanceOfSatisfying(uz.yuzplus.shared.error.YuzplusException.class, e -> assertThat(e.code()).isEqualTo("import.busy"));
        } finally {
            done.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MigrationExcel.errors(List.of(file), List.of("a.xlsx"), errors, LABELS, out);
        assertThat(out.size()).isPositive();
    }

    /** «Yetishmayotgan mahsulotlar» va umumiy xatolar varagʻi: foydalanuvchi matni (kod, nom, xato) formula boʻlib ishlamaydi. */
    @Test
    void missingProductsAndGeneralErrorsAreQuoted() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MigrationExcel.missingProducts(List.of(new MissingProduct("=1+1", "-5", "@dori")), out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            assertThat(quoted(wb.getSheetAt(0), "=1+1")).isTrue();
            assertThat(quoted(wb.getSheetAt(0), "-5")).isTrue();
            assertThat(quoted(wb.getSheetAt(0), "@dori")).isTrue();
        }
        out = new ByteArrayOutputStream();
        MigrationExcel.errors(List.of(smartUpGoods()), List.of("a.xlsx"), List.of(new ErrorRow(0, "Yoʻq varaq", 2, "+cmd")), LABELS, out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            assertThat(quoted(wb.getSheet("Umumiy xatolar"), "+cmd")).isTrue();
        }
    }

    private static boolean quoted(Sheet sheet, String value) {
        for (Row r : sheet) {
            for (org.apache.poi.ss.usermodel.Cell c : r) {
                if (c.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING && c.getStringCellValue().equals(value)) {
                    return c.getCellStyle().getQuotePrefixed();
                }
            }
        }
        throw new AssertionError("katak topilmadi: " + value);
    }
}
