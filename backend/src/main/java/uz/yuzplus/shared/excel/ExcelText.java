package uz.yuzplus.shared.excel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;

/**
 * Excel eksporti uchun foydalanuvchi kiritgan matn (nom, xona, izoh): «formula injection» himoyasi (CSV/Excel injection, OWASP).
 *
 * <p>Xavfli matn — tab / qatorni qaytarish belgisi bilan boshlanadigan yoki boshidagi boʻsh belgilardan (probel, qator oxiri,
 * uzilmaydigan boʻsh joy, BOM {@code U+FEFF}) keyin {@code =}, {@code +}, {@code -}, {@code @} keladigan matn.
 *
 * <ul>
 *   <li><b>xlsx</b> — matn oʻzgarmaydi: xavfli katakka {@code CellStyle.setQuotePrefixed(true)} qoʻyiladi ({@link #dangerous});
 *       Excel uni tahrirlab Enter bosilganda ham matn sifatida saqlaydi, faylda ortiqcha {@code '} koʻrinmaydi.</li>
 *   <li><b>CSV</b> — uslub yoʻq, shuning uchun {@link #safe}: oldiga {@code '} qoʻyiladi.</li>
 *   <li><b>Import</b> — shunday fayl qayta yuklanganda {@link #unquote} biz qoʻygan {@code '} ni olib tashlaydi.</li>
 * </ul>
 */
public final class ExcelText {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private ExcelText() {}

    /**
     * Import katagi matni (barcha katalog importlari uchun bitta qoida): son — toʻliq raqamlari bilan («4.78E+12» emas), foiz
     * formatli — foizi («12%» → 12, 0.12 emas), «00001045» formatli — boshidagi nollari bilan, sana — «30.09.2028», mantiqiy —
     * «TRUE» / «FALSE». Formula katagi — faylda saqlangan oxirgi natijasi turiga qarab (son, matn, mantiqiy); formula matni («=A1»)
     * hech qachon qaytmaydi, natijasi saqlanmagan yoki xato boʻlsa — boʻsh. Matn chetidagi boʻsh joylar (uzilmaydigani ham) olib
     * tashlanadi, {@link #unquote} qoʻllanadi.
     */
    public static String cell(Cell c, DataFormatter fmt) {
        if (c == null) {
            return "";
        }
        CellType type = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        if (type == CellType.NUMERIC) {
            if (DateUtil.isCellDateFormatted(c)) {
                return c.getLocalDateTimeCellValue().format(DAY);
            }
            BigDecimal n = BigDecimal.valueOf(c.getNumericCellValue());
            String format = c.getCellStyle() == null ? null : c.getCellStyle().getDataFormatString();
            if (percent(format)) {
                n = n.movePointRight(2).setScale(10, RoundingMode.HALF_UP);
            }
            if (tooLong(n)) {
                return String.format(java.util.Locale.ROOT, "%.14E", n); // «3.004001001000101E+15» — hech bir kod / MXIK qoidasidan oʻtmaydi
            }
            String plain = n.stripTrailingZeros().toPlainString();
            return zeroPadded(c, plain).orElse(plain);
        }
        if (type == CellType.STRING) {
            return trim(unquote(trim(c.getStringCellValue())));
        }
        if (type == CellType.BOOLEAN) {
            return c.getBooleanCellValue() ? "TRUE" : "FALSE";
        }
        if (type == CellType.ERROR || c.getCellType() == CellType.FORMULA) {
            return ""; // xato yoki natijasi saqlanmagan formula — formula matni qiymat emas
        }
        return trim(unquote(trim(fmt.formatCellValue(c))));
    }

    /** Foiz formati: «0%», «0.00%»; qoʻshtirnoq yoki «\\» bilan yozilgan % — shunchaki belgi (qiymat 100 ga koʻpaytirilmagan). */
    public static boolean percent(String format) {
        return format != null && format.replaceAll("\"[^\"]*\"|\\\\.|_.|\\*.", "").contains("%");
    }

    /**
     * 15 xonadan uzun SON katak: Excel oxirgi raqamlarini yoʻqotgan (17 xonali MXIK son boʻlib yozilsa) — kod sifatida ishonib boʻlmaydi,
     * matn boʻlishi kerak.
     */
    public static boolean tooLong(BigDecimal n) {
        return n.abs().compareTo(BigDecimal.TEN.pow(15)) >= 0;
    }

    /** «0000000000000» formatli kod katagi (Excel boshidagi nollarni shunday koʻrsatadi) — koʻringanidek, nollari bilan. */
    public static java.util.Optional<String> zeroPadded(Cell c, String plain) {
        String format = c.getCellStyle() == null ? null : c.getCellStyle().getDataFormatString();
        if (format == null || !format.matches("0{2,}") || !plain.matches("\\d+") || plain.length() >= format.length()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of("0".repeat(format.length() - plain.length()) + plain);
    }

    /**
     * Import katagidagi summa matni → son (barcha importlar uchun bitta tahlilchi: boshlangʻich qoldiq/qarz fayli va kontragent
     * kredit limiti). Minglar ajratkichi — har qanday boʻsh joy (oddiy, U+00A0, U+202F) yoki {@code '}; oxiridagi «soʻm» tashlanadi;
     * nuqta va vergul ikkalasi boʻlsa — oxirgisi kasr («1.250.000,50», «1,250,000.50»); bittasi boʻlsa — «1.250.000» / «1,250»
     * koʻrinishi minglar, aks holda kasr («12,5»); {@code (5)} va {@code -5} — manfiy. Notoʻgʻri yoki 16 xonadan katta — {@code null}.
     * Faqat {@link BigDecimal} (float yoʻq), kasr xonalari yaxlitlanmaydi — chegarani chaqiruvchi tekshiradi.
     */
    public static BigDecimal number(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.replaceAll("[\\s\\p{Z}'\\uFEFF]", "").replaceAll("(?i)(soʻm|so'm|som|сум|сўм|uzs)$", "");
        boolean negative = false;
        if (t.startsWith("(") && t.endsWith(")")) {
            negative = true;
            t = t.substring(1, t.length() - 1);
        }
        if (t.startsWith("-") || t.startsWith("−")) {
            negative = !negative;
            t = t.substring(1);
        }
        if (t.isEmpty()) {
            return null;
        }
        int comma = t.lastIndexOf(',');
        int dot = t.lastIndexOf('.');
        if (comma >= 0 && dot >= 0) {
            t = comma > dot ? t.replace(".", "").replace(",", ".") : t.replace(",", "");
        } else if (comma >= 0 || dot >= 0) {
            char sep = comma >= 0 ? ',' : '.';
            String q = Pattern.quote(String.valueOf(sep));
            if (t.matches("^\\d{1,3}(" + q + "\\d{3})+$")) {
                t = t.replace(String.valueOf(sep), "");
            } else {
                t = t.replace(',', '.');
            }
        }
        if (!t.matches("^\\d{1,16}(\\.\\d+)?$")) {
            return null;
        }
        BigDecimal n = new BigDecimal(t);
        return negative ? n.negate() : n;
    }

    /** Chetdagi boʻsh joylar — oddiy, uzilmaydigan (U+00A0, U+202F) va BOM. */
    public static String trim(String value) {
        return value == null ? "" : value.replaceAll("^[\\s\\p{Z}\\uFEFF]+|[\\s\\p{Z}\\uFEFF]+$", "");
    }

    /** Matn Excel/CSV’da formula sifatida oʻqilishi mumkinmi (boshidagi boʻsh belgilardan keyingi birinchi belgi boʻyicha). */
    public static boolean dangerous(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        if (first == '\t' || first == '\r') {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\uFEFF') {
                continue;
            }
            return c == '=' || c == '+' || c == '-' || c == '@';
        }
        return false;
    }

    /** CSV uchun: {@code null} — boʻsh satr; xavfli boshlanish — {@code '} bilan. */
    public static String safe(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return dangerous(value) ? "'" + value : value;
    }

    /**
     * Importda {@link #safe} ning teskarisi: boshidagi bitta {@code '} faqat undan keyingi matn {@link #dangerous} boʻlsa olib
     * tashlanadi ({@code '=SUM(A1)} → {@code =SUM(A1)}, {@code '-5} → {@code -5}); foydalanuvchining oddiy {@code 'abc} matni
     * oʻzgarmaydi. Barcha fayl oʻquvchilari (CSV va xlsx katagi) shu metod orqali.
     */
    public static String unquote(String value) {
        if (value == null || value.length() < 2 || value.charAt(0) != '\'') {
            return value;
        }
        String rest = value.substring(1);
        return dangerous(rest) ? rest : value;
    }
}
