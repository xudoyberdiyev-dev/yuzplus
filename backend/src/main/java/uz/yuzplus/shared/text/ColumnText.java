package uz.yuzplus.shared.text;

/**
 * Jurnal izohi ({@code party_ledger.note}, {@code money_move.note} — {@code VARCHAR(300)}) ustunga sigʻishi uchun. Bekor qilish izohi
 * «Bekor: » + sabab (sabab API da ≤ 300) ustundan uzun boʻlib, butun hujjat 500 bilan yiqilardi. Toʻliq sabab hujjatning oʻzida
 * ({@code cancel_reason}) saqlanadi, jurnalda — qisqartirilgan nusxa. PostgreSQL {@code VARCHAR(n)} belgilarni (kod nuqtalari) sanaydi —
 * surrogat juftlik ikkiga boʻlinmaydi.
 */
public final class ColumnText {

    /** Jurnal izohi ustunining uzunligi (V12, V25). */
    public static final int LEDGER_NOTE = 300;

    private ColumnText() {}

    /** {@code max} belgidan uzun boʻlsa — boshidan {@code max − 1} belgi + «…»; {@code null} — {@code null}. */
    public static String fit(String text, int max) {
        if (text == null || text.codePointCount(0, text.length()) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…";
    }
}
