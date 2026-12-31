package uz.yuzplus.integration.opening;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import uz.yuzplus.integration.opening.OpeningImports.MissingProduct;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.excel.ExcelUploadGuard;

/**
 * KOʻCH-4: koʻchish ustasining Excel fayllari (reja 1-boʻlim, 3-qadam). Bazaga bogʻliq emas — birlik testlari bilan.
 * <ul>
 *   <li>Xatolar fayli — har varaqning xatoli qatorlari asl ustunlari bilan + oxirida «Xato» ustuni; qator raqamisiz xatolar — alohida
 *       varaqda. Tuzatib, qayta yuklash uchun.</li>
 *   <li>«Yetishmayotgan mahsulotlar» — qoldiq faylida boʻlib katalogda yoʻq mahsulotlar, mahsulot shabloni ustunlarida (kod, nom,
 *       shtrix-kod toʻldirilgan; MXIK, ishlab chiqaruvchi kabi majburiy maydonlar — boʻsh). Toʻldirib, ustaga qayta yuklanadi.</li>
 * </ul>
 */
final class MigrationExcel {

    private MigrationExcel() {}

    /** Xato: fayl (0 dan), varaq, Excel qator raqami (1 dan; {@code null} — varaq yoki umumiy xato) va matn. */
    record ErrorRow(int file, String sheet, Integer row, String message) {}

    /** Ustun sarlavhalari (foydalanuvchi tilida): «Xato», umumiy varaq nomi, «Fayl», «Varaq». */
    record Labels(String error, String general, String file, String sheet) {}

    /** Oʻrin ({@link ExcelUploadGuard#permit}) manba va natija fayllari toʻliq yopilguncha ushlab turiladi. */
    static void errors(List<byte[]> files, List<String> fileNames, List<ErrorRow> errors, Labels labels, OutputStream out) throws IOException {
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
            writeErrors(files, fileNames, errors, labels, out);
        }
    }

    private static void writeErrors(List<byte[]> files, List<String> fileNames, List<ErrorRow> errors, Labels labels, OutputStream out) throws IOException {
        DataFormatter fmt = new DataFormatter(Locale.ROOT);
        // Bir vaqtda faqat bitta manba fayl ochiq turadi (fayllar ketma-ket koʻriladi).
        Workbook src = null;
        int srcFile = -1;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            CellStyle bold = boldStyle(wb);
            Set<String> used = new HashSet<>();
            Map<String, CellStyle> styles = new java.util.HashMap<>();
            // (fayl, varaq) → qator → xatolar
            Map<String, Map<Integer, List<String>>> bySheet = new LinkedHashMap<>();
            List<ErrorRow> general = new ArrayList<>();
            for (ErrorRow e : errors) {
                if (e.row() == null || e.file() < 0 || e.file() >= files.size()) {
                    general.add(e);
                    continue;
                }
                bySheet.computeIfAbsent(e.file() + "\u0000" + e.sheet(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(e.row(), k -> new ArrayList<>())
                        .add(e.message());
            }
            List<Map.Entry<String, Map<Integer, List<String>>>> sheets = new ArrayList<>(bySheet.entrySet());
            sheets.sort(java.util.Comparator.comparingInt(en -> fileOf(en.getKey())));
            for (Map.Entry<String, Map<Integer, List<String>>> en : sheets) {
                int file = fileOf(en.getKey());
                String sheetName = en.getKey().substring(en.getKey().indexOf('\u0000') + 1);
                if (file != srcFile) {
                    if (src != null) {
                        Workbook prev = src;
                        src = null;
                        prev.close();
                    }
                    src = open(files.get(file));
                    srcFile = file;
                }
                Sheet from = src.getSheet(sheetName);
                if (from == null) {
                    en.getValue().forEach((row, msgs) -> msgs.forEach(m -> general.add(new ErrorRow(file, sheetName, row, m))));
                    continue;
                }
                int header = Math.max(MigrationSheets.guess(from, fmt).headerRow(), 1) - 1;
                Sheet to = wb.createSheet(unique(used, sheetName));
                int width = copyRow(from.getRow(header), to.createRow(0), fmt, bold, styles);
                Cell h = to.getRow(0).createCell(width);
                h.setCellValue(labels.error());
                h.setCellStyle(bold);
                int r = 1;
                for (Map.Entry<Integer, List<String>> row : new java.util.TreeMap<>(en.getValue()).entrySet()) {
                    Row target = to.createRow(r++);
                    copyRow(from.getRow(row.getKey() - 1), target, fmt, null, styles);
                    target.createCell(width).setCellValue(String.join("; ", row.getValue()));
                }
                to.setColumnWidth(width, 60 * 256);
                to.createFreezePane(0, 1);
            }
            if (!general.isEmpty() || wb.getNumberOfSheets() == 0) {
                Sheet g = wb.createSheet(unique(used, labels.general()));
                Row h = g.createRow(0);
                String[] titles = {labels.file(), labels.sheet(), labels.error()};
                for (int i = 0; i < titles.length; i++) {
                    Cell c = h.createCell(i);
                    c.setCellValue(titles[i]);
                    c.setCellStyle(bold);
                }
                int r = 1;
                for (ErrorRow e : general) {
                    Row row = g.createRow(r++);
                    row.createCell(0).setCellValue(e.file() >= 0 && e.file() < fileNames.size() ? fileNames.get(e.file()) : "");
                    row.createCell(1).setCellValue(e.sheet() == null ? "" : e.sheet() + (e.row() == null ? "" : " · " + e.row()));
                    row.createCell(2).setCellValue(e.message());
                }
                g.setColumnWidth(0, 30 * 256);
                g.setColumnWidth(1, 30 * 256);
                g.setColumnWidth(2, 80 * 256);
            }
            protect(wb);
            wb.write(out);
        } finally {
            if (src != null) {
                src.close();
            }
        }
    }

    private static int fileOf(String key) {
        return Integer.parseInt(key.substring(0, key.indexOf('\u0000')));
    }

    static void missingProducts(List<MissingProduct> missing, OutputStream out) throws IOException {
        OpeningImportTemplate.SheetSpec spec = MigrationTemplate.CATALOG.getFirst();
        List<List<String>> rows = new ArrayList<>();
        for (MissingProduct m : missing) {
            // Ustunlar: Kod, Nomi, Klassifikator nomi, Ishlab chiqaruvchi, Kategoriya, Shtrix-kod, IKPU, Farm ID, QQS
            rows.add(List.of(m.code(), m.name(), "", "", "", m.barcode(), "", "", ""));
        }
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit(); XSSFWorkbook wb = new XSSFWorkbook()) {
            OpeningImportTemplate.sheets(wb, List.of(new OpeningImportTemplate.SheetSpec(spec.name(), spec.headers(), List.of(), rows)));
            protect(wb);
            wb.write(out);
        }
    }

    private static Workbook open(byte[] bytes) {
        try {
            return WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(bytes)));
        } catch (IOException | RuntimeException e) {
            if (e instanceof YuzplusException me) {
                throw me;
            }
            throw YuzplusException.badRequest("import.unreadable");
        }
    }

    /** Qator qiymatlarini matn sifatida koʻchiradi; ustunlar soni (oxirgi katakdan keyingi indeks) qaytadi. */
    private static int copyRow(Row from, Row to, DataFormatter fmt, CellStyle style, Map<String, CellStyle> styles) {
        if (from == null) {
            return 0;
        }
        int last = Math.max(from.getLastCellNum(), 0);
        for (int i = 0; i < last; i++) {
            Cell c = from.getCell(i);
            if (c == null) {
                continue;
            }
            Cell t = to.createCell(i);
            copyValue(c, t, fmt, styles);
            if (style != null) {
                t.setCellStyle(style);
            }
        }
        return last;
    }

    /**
     * Son — son katagi boʻlib qoladi (850,125 matn «850.125» boʻlsa qayta yuklashda 850125 deb oʻqilardi); foiz va «0000» formati saqlanadi,
     * uzun kod «4.78E+12» koʻrinmaydi. Sana — «30.09.2028» matni, qolgani — matn.
     */
    private static void copyValue(Cell from, Cell to, DataFormatter fmt, Map<String, CellStyle> styles) {
        CellType type = from.getCellType() == CellType.FORMULA ? from.getCachedFormulaResultType() : from.getCellType();
        if (type != CellType.NUMERIC || DateUtil.isCellDateFormatted(from)) {
            to.setCellValue(ExcelText.cell(from, fmt));
            return;
        }
        double v = from.getNumericCellValue();
        to.setCellValue(v);
        String format = from.getCellStyle().getDataFormatString();
        String keep = ExcelText.percent(format) || format != null && format.matches("0{2,}") ? format
                : Math.abs(v) >= 1e11 && v == Math.rint(v) ? "0" : null;
        if (keep != null) {
            Workbook wb = to.getSheet().getWorkbook();
            to.setCellStyle(styles.computeIfAbsent(keep, k -> {
                CellStyle s = wb.createCellStyle();
                s.setDataFormat(wb.createDataFormat().getFormat(k));
                return s;
            }));
        }
    }

    /** Formula himoyasi: «=», «+», «-», «@» bilan boshlanadigan matn kataklari Excel’da matn boʻlib qoladi (qiymati oʻzgarmaydi). */
    private static void protect(XSSFWorkbook wb) {
        Map<Integer, CellStyle> quoted = new java.util.HashMap<>();
        for (Sheet sheet : wb) {
            for (Row row : sheet) {
                for (Cell c : row) {
                    if (c.getCellType() == CellType.STRING && ExcelText.dangerous(c.getStringCellValue())) {
                        CellStyle own = c.getCellStyle();
                        c.setCellStyle(quoted.computeIfAbsent((int) own.getIndex(), k -> {
                            CellStyle s = wb.createCellStyle();
                            s.cloneStyleFrom(own);
                            s.setQuotePrefixed(true);
                            return s;
                        }));
                    }
                }
            }
        }
    }

    private static String unique(Set<String> used, String name) {
        String base = WorkbookUtil.createSafeSheetName(name == null || name.isBlank() ? "Varaq" : name);
        String n = base;
        for (int i = 2; !used.add(n.toLowerCase(Locale.ROOT)); i++) {
            String suffix = " (" + i + ")";
            n = (base.length() + suffix.length() > 31 ? base.substring(0, 31 - suffix.length()) : base) + suffix;
        }
        return n;
    }

    private static CellStyle boldStyle(XSSFWorkbook wb) {
        CellStyle s = wb.createCellStyle();
        Font f = wb.createFont();
        f.setBold(true);
        s.setFont(f);
        return s;
    }
}
