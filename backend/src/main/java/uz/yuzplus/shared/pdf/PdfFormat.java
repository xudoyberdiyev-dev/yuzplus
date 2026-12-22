package uz.yuzplus.shared.pdf;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import uz.yuzplus.shared.money.Money;

/** PDF shakllari uchun matn formatlari (frontend {@code lib/format.ts} bilan bir xil): sana 04.10.2026, miqdor 1.250, pul 1.250.000,00. */
public final class PdfFormat {

    public static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    public static final String DASH = "—";

    private PdfFormat() {}

    /** KS4: muddatsiz partiya ({@code 9999-12-31}) — «—». */
    public static String date(LocalDate d) {
        return d == null || uz.yuzplus.shared.feature.Expiry.isNone(d) ? DASH : d.format(DATE);
    }

    public static String dateTime(Instant t) {
        return t == null ? DASH : t.atZone(TASHKENT).format(DATE_TIME);
    }

    /** Butun son, minglar U+00A0 bilan (T8-2): 1250 → «1 250». */
    public static String qty(long n) {
        String digits = Long.toString(Math.abs(n));
        StringBuilder sb = new StringBuilder();
        int lead = digits.length() % 3;
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (i - lead) % 3 == 0) {
                sb.append(uz.yuzplus.shared.money.MoneyFormat.THOUSANDS);
            }
            sb.append(digits.charAt(i));
        }
        return (n < 0 ? "-" : "") + sb;
    }

    /**
     * KS5: kichik birlikdagi miqdor (haqiqiy × 10^scale) → «1 234,500» (frontend {@code formatQuantity(q, scale)} bilan bir xil);
     * scale 0 — {@link #qty(long)}.
     */
    public static String qty(long n, int scale) {
        if (scale <= 0) {
            return qty(n);
        }
        long abs = Math.abs(n);
        long pow = (long) Math.pow(10, scale);
        String frac = Long.toString(abs % pow);
        frac = "0".repeat(scale - frac.length()) + frac;
        return (n < 0 ? "-" : "") + qty(abs / pow) + "," + frac;
    }

    /** KS5: jami miqdor uchun bitta qator — kichik birlikdagi miqdor, aniqlik va birlik nomi. */
    public record Qty(long qty, int scale, String unit) {}

    /**
     * KS5: hujjat jami miqdori. Hamma qatorning aniqligi bir xil — oddiy yigʻindi («1 250» yoki «3,500»); turli aniqlik (dona + kg) —
     * birlik boʻyicha guruhlab «12 dona · 3,500 kg» (frontend {@code qtyTotals} bilan bir maʼnoda).
     */
    public static String qtyTotal(java.util.Collection<Qty> lines) {
        if (lines.stream().map(Qty::scale).distinct().count() <= 1) {
            int sc = lines.isEmpty() ? 0 : lines.iterator().next().scale();
            return qty(lines.stream().mapToLong(Qty::qty).sum(), sc);
        }
        java.util.Map<String, long[]> by = new java.util.LinkedHashMap<>();
        for (Qty q : lines) {
            String key = (q.unit() == null || q.unit().isBlank() ? "" : q.unit()) + "\u0000" + q.scale();
            by.computeIfAbsent(key, k -> new long[] {0, q.scale()})[0] += q.qty();
        }
        return by.entrySet().stream()
                .map(e -> {
                    String unit = e.getKey().substring(0, e.getKey().indexOf('\u0000'));
                    String n = qty(e.getValue()[0], (int) e.getValue()[1]);
                    return unit.isEmpty() ? n : n + " " + unit;
                })
                .collect(java.util.stream.Collectors.joining(" · "));
    }

    /** Pul satri (API formatidagi «1250000.00») → «1 250 000,00»; null → «—». */
    public static String money(String amount) {
        return amount == null ? DASH : Money.of(amount).format();
    }

    public static String orDash(String s) {
        return s == null || s.isBlank() ? DASH : s;
    }
}
