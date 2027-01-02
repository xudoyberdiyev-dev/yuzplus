package uz.yuzplus.shared.text;

/**
 * Prefiks + sabab matni {@code VARCHAR(300)} ustunga sigʻishi uchun: jurnal izohi ({@code party_ledger.note}, {@code money_move.note}),
 * markirovka kodi yopilish sababi ({@code sales_order_mark.close_reason} — «Yetkazilmadi: » / «Qisman yetkazildi: » + sabab). Bekor qilish izohi
 * «Bekor: » + sabab (sabab API da ≤ 300) ustundan uzun boʻlib, butun hujjat 500 bilan yiqilardi. Toʻliq sabab hujjatning oʻzida
 * ({@code cancel_reason}) saqlanadi, jurnalda — qisqartirilgan nusxa. PostgreSQL {@code VARCHAR(n)} belgilarni (kod nuqtalari) sanaydi —
 * surrogat juftlik ikkiga boʻlinmaydi.
 */
public final class ColumnText {

    /** {@code VARCHAR(300)} ustunlar: jurnal izohi (V12, V25), markirovka kodi yopilish sababi ({@code sales_order_mark.close_reason}, V19). */
    public static final int VARCHAR_300 = 300;

    /** {@code VARCHAR(500)} ustunlar: hisobdan chiqarish izohi ({@code write_off.note}, V37 — «FS/OK raqam: » + izoh ≤ 500). */
    public static final int VARCHAR_500 = 500;

    private ColumnText() {}

    /** {@code max} belgidan uzun boʻlsa — boshidan {@code max − 1} belgi + «…»; {@code null} — {@code null}. */
    public static String fit(String text, int max) {
        if (text == null || text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…";
    }
}
