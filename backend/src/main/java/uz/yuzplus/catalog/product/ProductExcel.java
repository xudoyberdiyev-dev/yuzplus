package uz.yuzplus.catalog.product;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import uz.yuzplus.catalog.product.ProductModels.Filter;
import uz.yuzplus.catalog.product.ProductModels.ProductRequest;
import uz.yuzplus.catalog.product.ProductModels.ProductRow;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.excel.ExcelUploadGuard;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.Texts;

/**
 * Mahsulotlar .xlsx: eksport (jadval filtrlari bilan) va import (100+ shabloni bo'yicha; SmartUp ustunlari namunasi
 * kelganda moslashtiriladi). Import — hammasi yoki hech narsa: bitta xato qator bo'lsa, hech narsa yozilmaydi.
 */
@Service
class ProductExcel {

    static final int MAX_EXPORT_ROWS = 50_000;
    static final int MAX_IMPORT_ROWS = 20_000;

    /** Import shablonining ustunlari (sarlavha nomi bo'yicha topiladi, tartib muhim emas). */
    static final List<String> TEMPLATE = List.of("Kod", "Nomi", "Shartnomadagi nomi", "Klassifikator nomi", "Ishlab chiqaruvchi",
            "Kategoriya", "Davlat", "Birlik", "Shtrix-kod", "IKPU", "Farm ID", "QQS", "Min", "Max", "Markirovkali", "Nazoratdagi",
            "Retsept", "Hudud", "MNN");

    record ImportRowError(int row, String message) {}

    record ImportResult(boolean applied, int rows, int created, List<String> createdManufacturers, List<String> createdCategories,
            List<ImportRowError> errors) {}

    private final Products products;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Texts texts;

    ProductExcel(Products products, JdbcClient jdbc, AuditLog audit, Texts texts) {
        this.products = products;
        this.jdbc = jdbc;
        this.audit = audit;
        this.texts = texts;
    }

    /** Bitta shtrix-kod uzunligi — mahsulot formasi / koʻchirish ustasidagi umumiy qoida ({@link ProductImport#barcodeOk}: 4–50). */
    static final int MAX_BARCODE_LENGTH = 50;

    // ===== Eksport =====

    static final java.util.Map<ProductModels.DosageForm, String> FORM_NAMES = java.util.Map.of(
            ProductModels.DosageForm.TABLET, "Tabletka", ProductModels.DosageForm.CAPSULE, "Kapsula",
            ProductModels.DosageForm.AMPOULE, "Ampula", ProductModels.DosageForm.VIAL, "Flakon", ProductModels.DosageForm.SYRUP, "Sirop",
            ProductModels.DosageForm.OINTMENT, "Malham", ProductModels.DosageForm.PEN, "Shprits-ruchka",
            ProductModels.DosageForm.POWDER, "Kukun", ProductModels.DosageForm.GEL, "Gel");

    @Transactional(readOnly = true)
    void export(Filter filter, OutputStream out) throws IOException {
        List<ProductRow> rows = products.search(new Filter(filter.q(), filter.ids(), filter.manufacturerIds(), filter.categoryIds(),
                filter.countryIds(), filter.supplyEmployeeIds(), filter.status(), filter.view(), filter.controlled(), filter.marked(),
                filter.branchId(), filter.sort(), filter.desc(), 0, MAX_EXPORT_ROWS, filter.noIkpu())).items();
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Sheet sheet = wb.createSheet("Mahsulotlar");
            CellStyle header = headerStyle(wb);
            // Prototip `Products` ustunlari tartibida
            String[] titles = {"Kod", "Mahsulot nomi", "MNN", "Shartnomadagi nomi", "Klassifikator nomi", "Ishlab chiqaruvchi", "Davlat",
                "Kategoriya", "Dori shakli", "Doza", "Birlik", "Qadoqdagi soni", "Shtrix-kod", "IKPU", "Farm ID", "Taʼminot masʼuli",
                "Nazoratdagi", "Markirovka", "Retsept", "QQS, %", "Min", "Max", "Qoldiq", "Sotuv narxi", "Hudud", "Izoh", "Holat"};
            Row h = sheet.createRow(0);
            for (int i = 0; i < titles.length; i++) {
                Cell c = h.createCell(i);
                c.setCellValue(titles[i]);
                c.setCellStyle(header);
            }
            int r = 1;
            for (ProductRow p : rows) {
                Row row = sheet.createRow(r++);
                int i = 0;
                row.createCell(i++).setCellValue(p.code());
                row.createCell(i++).setCellValue(p.name());
                row.createCell(i++).setCellValue(Optional.ofNullable(p.mnn()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.contractName()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.classifierName()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.manufacturer()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.country()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.category()).orElse(""));
                row.createCell(i++).setCellValue(p.dosageForm() == null ? "" : FORM_NAMES.get(p.dosageForm()));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.dose()).orElse(""));
                row.createCell(i++).setCellValue(p.unit());
                setInt(row.createCell(i++), p.packQty());
                row.createCell(i++).setCellValue(Optional.ofNullable(p.barcode()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.ikpu()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.farmId()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.supplyEmployee()).orElse(""));
                row.createCell(i++).setCellValue(p.controlled() ? "ha" : "");
                row.createCell(i++).setCellValue(p.marked() ? "ha" : "");
                row.createCell(i++).setCellValue(p.prescription() ? "ha" : "");
                row.createCell(i++).setCellValue(p.vatRate().replace(".00", ""));
                setInt(row.createCell(i++), p.minQty());
                setInt(row.createCell(i++), p.maxQty());
                row.createCell(i++).setCellValue(p.stock());
                row.createCell(i++).setCellValue(p.price() == null ? "" : uz.yuzplus.shared.money.Money.ofStored(p.price()).format());
                row.createCell(i++).setCellValue(Optional.ofNullable(p.location()).orElse(""));
                row.createCell(i++).setCellValue(Optional.ofNullable(p.note()).orElse(""));
                row.createCell(i).setCellValue(p.active() ? "Faol" : "Nofaol");
                ExcelCells.protect(row);
            }
            int[] widths = {12, 44, 30, 30, 30, 26, 14, 20, 14, 10, 8, 10, 16, 20, 14, 22, 11, 11, 9, 8, 8, 8, 10, 14, 30, 10};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            wb.write(out);
        }
    }

    /** Bo'sh import shabloni (sarlavhalar va bitta namuna qator). */
    void template(OutputStream out) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Mahsulotlar");
            CellStyle header = headerStyle(wb);
            Row h = sheet.createRow(0);
            for (int i = 0; i < TEMPLATE.size(); i++) {
                Cell c = h.createCell(i);
                c.setCellValue(TEMPLATE.get(i));
                c.setCellStyle(header);
                sheet.setColumnWidth(i, (i == 1 ? 40 : 16) * 256);
            }
            String[] sample = {"", "Paracetamol 500 mg tabletka №10", "", "", "Nobel Pharmsanoat", "Analgetiklar", "Oʻzbekiston", "dona",
                "4780000000001", "", "", "12", "", "", "yoʻq", "yoʻq", "yoʻq"};
            Row s = sheet.createRow(1);
            for (int i = 0; i < sample.length; i++) {
                s.createCell(i).setCellValue(sample[i]);
            }
            sheet.createFreezePane(0, 1);
            wb.write(out);
        }
    }

    // ===== Import =====

    /** Bir vaqtda kompaniyaga bitta eski Excel importi (koʻrib chiqish yoki qoʻllash) — kalit: kompaniya sxemasi. */
    private static final ConcurrentHashMap<String, AtomicBoolean> RUNNING = new ConcurrentHashMap<>();

    /**
     * Eski Excel importi: {@code task} faqat shu kompaniyada boshqa eski import ketmayotgan boʻlsa bajariladi, aks holda darhol 409
     * {@code product.importInProgress}. Tranzaksiyadan OLDIN chaqiriladi — band soʻrov ulanish olmaydi va navbatda osilmaydi.
     */
    static <T> T exclusive(Supplier<T> task) {
        AtomicBoolean busy = RUNNING.computeIfAbsent(TenantContext.effective().schema(), k -> new AtomicBoolean());
        if (!busy.compareAndSet(false, true)) {
            throw YuzplusException.conflict("product.importInProgress");
        }
        try {
            return task.get();
        } finally {
            busy.set(false);
        }
    }

    /**
     * Faylni oʻqish va hajm tekshiruvi — tranzaksiyadan TASHQARIDA: fayl tahlili va {@link ExcelUploadGuard} navbati paytida bazaga
     * ulanish ushlanmaydi. Natija {@link #importRows} ga beriladi.
     */
    static List<Map<String, String>> parse(InputStream in) {
        List<Map<String, String>> rows = read(in);
        if (rows.size() > MAX_IMPORT_ROWS) {
            throw YuzplusException.badRequest("import.tooManyRows", MAX_IMPORT_ROWS);
        }
        return rows;
    }

    /**
     * Tayyor qatorlarni tekshirish ({@code apply=false}) yoki yozish ({@code apply=true}), bitta tranzaksiyada.
     * <p>Qoʻllash: bitta eksklyuziv nomlar maydoni qulfi butun import uchun (har qatorga emas) — koʻchirish ustasi / katalog importi
     * bilan bir xil tartib: shu qulf har qanday boshqa yozuvdan OLDIN. Koʻrib chiqish eksklyuziv qulf OLMAYDI (yakka yaratishni
     * bloklamasin): har qator yakka yaratishdagidek umumiy qulf bilan yoziladi va oxirida bekor qilinadi.
     */
    @Transactional
    ImportResult importRows(List<Map<String, String>> rows, boolean apply) {
        if (apply) {
            products.lockNamesForImport();
        } else {
            // Umumiy qulf bir marta, qatorlardan oldin: import qoʻllanayotgan boʻlsa ≤ 5 s da 409 (har qatorda kutib qolmaydi);
            // keyingi qatorlarda shu tranzaksiyadagi qulf darhol oʻtadi
            products.lockNameSpaceShared();
        }
        Map<String, Long> units = lookup("unit", true);
        Map<String, Long> manufacturers = lookup("manufacturer", false);
        Map<String, Long> categories = lookup("category", false);
        Map<String, Long> countries = lookup("country", true);
        // Nofaol yozuv nomi bilan yangi yozuv yaratilmaydi (nom UNIQUE) — qator xatosi, koʻchirish ustasidagi bilan bir xil matn
        Set<String> inactiveManufacturers = inactiveKeys("manufacturer");
        Set<String> inactiveCategories = inactiveKeys("category");
        List<String> newManufacturers = new ArrayList<>();
        List<String> newCategories = new ArrayList<>();
        List<ImportRowError> errors = new ArrayList<>();
        Map<String, Integer> seenCodes = new HashMap<>();
        Map<String, Integer> seenBarcodes = new HashMap<>();
        int created = 0;
        for (int i = 0; i < rows.size(); i++) {
            Map<String, String> r = rows.get(i);
            int rowNo = i + 2;
            try {
                String code = r.getOrDefault("Kod", "");
                if (!code.isEmpty()) {
                    if (!code.matches("^[1-9][0-9]{7}$")) {
                        throw new RowError(text("product.import.codeFormat", code));
                    }
                    Integer prev = seenCodes.put(code, rowNo);
                    if (prev != null) {
                        throw new RowError(text("product.import.codeDuplicate", code, String.valueOf(prev)));
                    }
                    if (products.codeTaken(code)) {
                        throw new RowError(text("product.import.codeTaken", code));
                    }
                }
                String name = r.getOrDefault("Nomi", "");
                if (name.isEmpty()) {
                    throw new RowError(text("product.import.nameRequired"));
                }
                Long unit = units.get(key(r.getOrDefault("Birlik", "")));
                if (unit == null) {
                    throw new RowError(text("product.import.unitNotFound", r.getOrDefault("Birlik", "")));
                }
                Long manufacturer = resolveOrCreate("manufacturer", r.get("Ishlab chiqaruvchi"), manufacturers, inactiveManufacturers,
                        "migration.product.pMakerInactive", newManufacturers);
                Long category = resolveOrCreate("category", r.get("Kategoriya"), categories, inactiveCategories,
                        "migration.product.pCatInactive", newCategories);
                Long country = null;
                String countryName = r.getOrDefault("Davlat", "");
                if (!countryName.isEmpty()) {
                    country = countries.get(key(countryName));
                    if (country == null) {
                        throw new RowError(text("product.import.countryNotFound", countryName));
                    }
                }
                List<String> barcodes = new ArrayList<>();
                for (String b : r.getOrDefault("Shtrix-kod", "").split("[\\s,;]+")) {
                    if (!b.isBlank()) {
                        // Chegaralar — qator xatosi (import yiqilmaydi); fayl ichidagi takror tekshiruvidan oldin
                        if (barcodes.size() >= ProductImport.MAX_BARCODES_PER_ROW) {
                            throw new RowError(text("product.import.barcodesTooMany", ProductImport.MAX_BARCODES_PER_ROW));
                        }
                        if (b.length() > MAX_BARCODE_LENGTH) {
                            throw new RowError(text("product.import.barcodeTooLong", MAX_BARCODE_LENGTH));
                        }
                        Integer prev = seenBarcodes.put(b, rowNo);
                        if (prev != null) {
                            throw new RowError(text("product.import.barcodeDuplicate", b, String.valueOf(prev)));
                        }
                        barcodes.add(b);
                    }
                }
                String vat = r.getOrDefault("QQS", "").replace(",", ".").replace("%", "");
                ProductRequest req = new ProductRequest(name, blank(r.get("Shartnomadagi nomi")), blank(r.get("Klassifikator nomi")),
                        manufacturer, category, country, unit, null, blank(r.get("IKPU")), blank(r.get("Farm ID")), barcodes,
                        yes(r.get("Nazoratdagi")), yes(r.get("Markirovkali")), yes(r.get("Retsept")), vat.isEmpty() ? "12" : vat,
                        intOrNull(r.get("Min"), "Min"), intOrNull(r.get("Max"), "Max"), null, null, null, null, null, null, false,
                        products.defaultLocation(blank(r.get("Hudud"))), barcodes.isEmpty() ? "Excel import" : null, blank(r.get("MNN")));
                checkFormats(req);
                if (apply) {
                    products.createUnderImportLock(req, code.isEmpty() ? null : code);
                } else {
                    products.create(req, code.isEmpty() ? null : code);
                }
                created++;
            } catch (RowError e) {
                errors.add(new ImportRowError(rowNo, e.getMessage()));
            } catch (YuzplusException e) {
                // Server xatosi (masalan, dublikat nom) — kalit emas, foydalanuvchi tilidagi matn
                errors.add(new ImportRowError(rowNo, text(e.code(), e.args())));
            }
            if (errors.size() >= 200) {
                break;
            }
        }
        boolean applied = apply && errors.isEmpty();
        if (!applied) {
            // Ko'rib chiqish yoki xato — hech narsa yozilmaydi.
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        } else {
            audit.record(AuditEntry.of("product.import", "product", null)
                    .change(null, Map.of("created", created, "manufacturers", newManufacturers.size(), "categories", newCategories.size())));
        }
        return new ImportResult(applied, rows.size(), created, newManufacturers, newCategories, errors);
    }

    /** Qator xatosi — soʻrov tilida. */
    private String text(String key, Object... args) {
        return texts.getIn(Texts.requestLocale(), key, args);
    }

    private static final class RowError extends RuntimeException {
        RowError(String message) {
            super(message, null, false, false);
        }
    }

    private Long resolveOrCreate(String table, String name, Map<String, Long> known, Set<String> inactive, String inactiveKey,
            List<String> createdNames) {
        if (name == null || name.isBlank()) {
            return null;
        }
        Long id = known.get(key(name));
        if (id != null) {
            return id;
        }
        if (inactive.contains(key(name))) {
            throw new RowError(text(inactiveKey, name.strip()));
        }
        long newId = jdbc.sql("INSERT INTO " + table + " (name) VALUES (:n) RETURNING id").param("n", name.strip()).query(Long.class).single();
        known.put(key(name), newId);
        createdNames.add(name.strip());
        return newId;
    }

    /** Nofaol yozuvlar nomi kaliti ({@link #key}) — import yangi yozuvni shu nom bilan yarata olmaydi (nom UNIQUE). */
    java.util.Set<String> inactiveKeys(String table) {
        java.util.Set<String> out = new java.util.HashSet<>();
        jdbc.sql("SELECT name FROM " + table + " WHERE NOT active").query((rs, n) -> out.add(key(rs.getString("name")))).list();
        return out;
    }

    /** Faol yozuvlar: nom (va qisqa nom) → id, katta-kichik harf farqsiz. */
    Map<String, Long> lookup(String table, boolean withShortName) {
        Map<String, Long> m = new HashMap<>();
        jdbc.sql("SELECT id, name, short_name FROM " + table + " WHERE active").query((rs, n) -> {
            m.put(key(rs.getString("name")), rs.getLong("id"));
            if (withShortName && rs.getString("short_name") != null) {
                m.putIfAbsent(key(rs.getString("short_name")), rs.getLong("id"));
            }
            return null;
        }).list();
        return m;
    }

    private void checkFormats(ProductRequest r) {
        if (r.ikpu() != null && !r.ikpu().matches("^[0-9]{17}$")) {
            throw new RowError(text("product.import.ikpuFormat"));
        }
        if (!r.vatRate().matches("^\\d{1,3}(\\.\\d{1,2})?$")) {
            throw new RowError(text("product.import.vatInvalid", r.vatRate()));
        }
        for (String b : r.barcodes()) {
            if (!b.matches("^[0-9A-Za-z-]{4,50}$")) {
                throw new RowError(text("product.import.barcodeInvalid", b));
            }
        }
        if (r.name().length() > 300) {
            throw new RowError(text("product.import.nameTooLong", "300"));
        }
        if (r.mnn() != null && r.mnn().length() > 300) {
            throw new RowError(text("product.import.mnnTooLong", "300"));
        }
    }

    private static List<Map<String, String>> read(InputStream in) {
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit(); Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(in))) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            Row header = sheet.getRow(sheet.getFirstRowNum());
            if (header == null) {
                throw YuzplusException.badRequest("import.empty");
            }
            Map<Integer, String> columns = new HashMap<>();
            for (Cell c : header) {
                String title = fmt.formatCellValue(c).strip();
                TEMPLATE.stream().filter(t -> t.equalsIgnoreCase(title)).findFirst().ifPresent(t -> columns.put(c.getColumnIndex(), t));
            }
            if (!columns.containsValue("Nomi") || !columns.containsValue("Birlik")) {
                throw YuzplusException.badRequest("import.badHeader");
            }
            List<Map<String, String>> rows = new ArrayList<>();
            // Tsikl chegaralangan: MAX+1 qatordan keyingisi oʻqilmaydi (A1048576 dagi bitta katak 1 mln qator tsikliga aylanmasin)
            int last = Math.min(sheet.getLastRowNum(), header.getRowNum() + MAX_IMPORT_ROWS + 1);
            if (last < sheet.getLastRowNum() && valuesAfter(sheet, last, columns.keySet(), fmt)) {
                throw YuzplusException.badRequest("import.tooManyRows", MAX_IMPORT_ROWS);
            }
            for (int i = header.getRowNum() + 1; i <= last; i++) {
                Row row = sheet.getRow(i);
                Map<String, String> values = new HashMap<>();
                if (row != null) {
                    for (Map.Entry<Integer, String> col : columns.entrySet()) {
                        Cell c = row.getCell(col.getKey());
                        String v = c == null ? "" : cellText(c, fmt);
                        if (!v.isEmpty()) {
                            values.put(col.getValue(), v);
                        }
                    }
                }
                if (!values.isEmpty()) {
                    rows.add(values);
                } else {
                    rows.add(Map.of("__empty", "1"));
                }
            }
            // Oxiridagi bo'sh qatorlar tashlanadi; o'rtadagilar qator raqami saqlanishi uchun bo'sh xarita bo'lib qoladi.
            while (!rows.isEmpty() && rows.getLast().containsKey("__empty")) {
                rows.removeLast();
            }
            return rows.stream().map(m -> m.containsKey("__empty") ? Map.<String, String>of() : m).toList();
        } catch (IOException | RuntimeException e) {
            if (e instanceof YuzplusException me) {
                throw me;
            }
            throw YuzplusException.badRequest("import.unreadable");
        }
    }

    /**
     * Chegaradan keyingi qatorlarda qiymat bormi — faqat faylda haqiqatda bor qatorlar koʻriladi (soni fayl hajmi bilan cheklangan),
     * boʻsh raqamlar boʻyicha yurilmaydi. Oxiridagi boʻsh (formatlangan) qatorlar xato emas.
     */
    private static boolean valuesAfter(Sheet sheet, int last, Set<Integer> columns, DataFormatter fmt) {
        for (Row row : sheet) {
            if (row.getRowNum() <= last) {
                continue;
            }
            for (int col : columns) {
                Cell c = row.getCell(col);
                if (c != null && !cellText(c, fmt).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Raqamli kataklar (kod, shtrix-kod) «4.78E12», foiz (QQS 12%) «0.12» bo'lib qolmasin — {@link ExcelText#cell}. */
    static String cellText(Cell c, DataFormatter fmt) {
        return ExcelText.cell(c, fmt);
    }

    private static CellStyle headerStyle(Workbook wb) {
        CellStyle s = wb.createCellStyle();
        Font f = wb.createFont();
        f.setBold(true);
        s.setFont(f);
        return s;
    }

    private static void setInt(Cell c, Integer v) {
        if (v != null) {
            c.setCellValue(v);
        }
    }

    static String key(String s) {
        return s == null ? "" : s.strip().toLowerCase(Locale.ROOT).replaceAll("[ʻʼ'`‘’]", "");
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static boolean yes(String s) {
        String k = key(s);
        return k.equals("ha") || k.equals("1") || k.equals("true") || k.equals("+") || k.equals("да");
    }

    private Integer intOrNull(String s, String column) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (!s.strip().matches("^\\d{1,7}$") || Integer.parseInt(s.strip()) < 1) {
            throw new RowError(text("product.import.notPositiveInt", column, s));
        }
        return Integer.parseInt(s.strip());
    }
}
