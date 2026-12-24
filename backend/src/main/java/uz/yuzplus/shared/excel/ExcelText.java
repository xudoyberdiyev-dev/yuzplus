package uz.yuzplus.shared.excel;

/**
 * Excel eksporti uchun foydalanuvchi kiritgan matn (nom, xona, izoh): «formula injection» himoyasi (CSV/Excel injection, OWASP).
 *
 * <p>Xavfli matn — tab / qatorni qaytarish belgisi bilan boshlanadigan yoki boshidagi boʻsh belgilardan (probel, qator oxiri,
 * uzilmaydigan boʻsh joy) keyin {@code =}, {@code +}, {@code -}, {@code @} keladigan matn.
 *
 * <ul>
 *   <li><b>xlsx</b> — matn oʻzgarmaydi: xavfli katakka {@code CellStyle.setQuotePrefixed(true)} qoʻyiladi ({@link #dangerous});
 *       Excel uni tahrirlab Enter bosilganda ham matn sifatida saqlaydi, faylda ortiqcha {@code '} koʻrinmaydi.</li>
 *   <li><b>CSV</b> — uslub yoʻq, shuning uchun {@link #safe}: oldiga {@code '} qoʻyiladi.</li>
 * </ul>
 */
public final class ExcelText {

    private ExcelText() {}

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
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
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
}
