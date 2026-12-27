package uz.yuzplus.shared.excel;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;

/**
 * .xlsx eksportida formula himoyasi: {@link ExcelText#dangerous} matnli katak uslubiga «quote prefix» qoʻshiladi — matn va qolgan
 * bezak (qalin, tekislash …) oʻzgarmaydi. Qator toʻliq yozilib, uslublar qoʻyilgandan KEYIN chaqiriladi.
 *
 * <ul>
 *   <li>{@code SXSSFWorkbook} (oqimli) — har maʼlumot qatoridan keyin {@link #protect(Row)}: eski qatorlar diskka tushib, keyin
 *       oʻqilmaydi;</li>
 *   <li>{@code XSSFWorkbook} — faylga yozishdan oldin bir marta {@link #protect(Workbook)}.</li>
 * </ul>
 */
public final class ExcelCells {

    /** Kitob → (asl uslub indeksi → himoyalangan nusxasi indeksi): har katakka yangi uslub ochilmasin (Excel chegarasi 64 000). */
    private static final Map<Workbook, Map<Integer, Integer>> STYLES = new WeakHashMap<>();

    private ExcelCells() {}

    public static void protect(Workbook wb) {
        for (Sheet sheet : wb) {
            for (Row row : sheet) {
                protect(row);
            }
        }
    }

    public static void protect(Row row) {
        for (Cell cell : row) {
            if (cell.getCellType() == CellType.STRING && ExcelText.dangerous(cell.getStringCellValue())
                    && !cell.getCellStyle().getQuotePrefixed()) {
                cell.setCellStyle(quoted(row.getSheet().getWorkbook(), cell.getCellStyle()));
            }
        }
    }

    private static CellStyle quoted(Workbook wb, CellStyle base) {
        synchronized (STYLES) {
            Map<Integer, Integer> known = STYLES.computeIfAbsent(wb, _ -> new HashMap<>());
            Integer index = known.get(base.getIndex() & 0xFFFF);
            if (index != null) {
                return wb.getCellStyleAt(index);
            }
            CellStyle style = wb.createCellStyle();
            style.cloneStyleFrom(base);
            style.setQuotePrefixed(true);
            known.put(base.getIndex() & 0xFFFF, style.getIndex() & 0xFFFF);
            return style;
        }
    }
}
