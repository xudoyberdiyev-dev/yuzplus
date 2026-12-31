package uz.yuzplus.pricing.reference;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import uz.yuzplus.pricing.reference.ReferenceModels.RefFile;
import uz.yuzplus.pricing.reference.ReferenceModels.RefSheet;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.CsvReader;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.excel.ExcelUploadGuard;

/** Referent narxlar fayli (.xlsx/.xls/.csv) → varaqlar va katakchalar (matn). Katalog import ustasidagi o'qish bilan bir xil. */
public final class ReferenceSheetReader {

    private static final int MAX_ROWS = ReferenceModels.MAX_ROWS;
    private static final int MAX_COLS = 100;
    private static final int MAX_SHEETS = 20;

    private ReferenceSheetReader() {}

    private static String cellText(Cell c, DataFormatter fmt) {
        if (c.getCellType() == CellType.NUMERIC) {
            return BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString();
        }
        if (c.getCellType() == CellType.FORMULA && c.getCachedFormulaResultType() == CellType.NUMERIC) {
            return BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString();
        }
        return ExcelText.unquote(fmt.formatCellValue(c).strip()).strip();
    }

    public static RefFile read(String fileName, long size, InputStream in) {
        String name = fileName == null ? "fayl" : fileName;
        if (name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            return new RefFile(name, size, List.of(new RefSheet(name.replaceAll("(?i)\\.csv$", ""), readCsv(in))));
        }
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit(); Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(in))) {
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            List<RefSheet> sheets = new ArrayList<>();
            for (int s = 0; s < Math.min(wb.getNumberOfSheets(), MAX_SHEETS); s++) {
                Sheet sheet = wb.getSheetAt(s);
                List<List<String>> rows = new ArrayList<>();
                int last = Math.min(sheet.getLastRowNum(), MAX_ROWS + 50);
                for (int i = 0; i <= last; i++) {
                    Row row = sheet.getRow(i);
                    List<String> cells = new ArrayList<>();
                    if (row != null) {
                        int lastCell = Math.min(row.getLastCellNum(), MAX_COLS);
                        for (int j = 0; j < lastCell; j++) {
                            Cell c = row.getCell(j);
                            cells.add(c == null ? "" : cellText(c, fmt));
                        }
                    }
                    while (!cells.isEmpty() && cells.getLast().isEmpty()) {
                        cells.removeLast();
                    }
                    rows.add(cells);
                }
                while (!rows.isEmpty() && rows.getLast().isEmpty()) {
                    rows.removeLast();
                }
                sheets.add(new RefSheet(sheet.getSheetName(), rows));
            }
            if (sheets.stream().allMatch(sh -> sh.rows().isEmpty())) {
                throw YuzplusException.badRequest("import.empty");
            }
            return new RefFile(name, size, sheets);
        } catch (IOException | RuntimeException e) {
            if (e instanceof YuzplusException me) {
                throw me;
            }
            throw YuzplusException.badRequest("import.unreadableAny");
        }
    }

    /** CSV: UTF-8 (BOM bilan ham), ajratkich — «;», «,» yoki tab; hajm chegaralari — {@link CsvReader}. */
    private static List<List<String>> readCsv(InputStream in) {
        return CsvReader.rows(in, MAX_ROWS + 51, MAX_COLS);
    }
}
