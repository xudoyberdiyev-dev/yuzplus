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
     * KS5: hujjat jami miqdori (frontend {@code qtyTotals} bilan bir xil): butun birlikdagilar — bitta son («1 250»), kasr birlikdagilar —
     * birlik va aniqlik boʻyicha guruhlab nomi bilan; masalan «12 · 3,500 kg». Faqat kasr qatorlar — «3,500 kg».
     */
    public static String qtyTotal(java.util.Collection<Qty> lines) {
        long whole = 0;
        java.util.Map<String, long[]> groups = new java.util.TreeMap<>();
        java.util.Map<String, String> names = new java.util.HashMap<>();
        for (Qty q : lines) {
            if (q.scale() <= 0) {
                whole += q.qty();
                continue;
            }
            String unit = q.unit() == null ? "" : q.unit();
            String key = unit + "\u0000" + q.scale();
            names.put(key, unit);
            groups.computeIfAbsent(key, k -> new long[] {0, q.scale()})[0] += q.qty();
        }
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (whole != 0 || groups.isEmpty()) {
            parts.add(qty(whole));
        }
        groups.forEach((key, g) -> {
            String n = qty(g[0], (int) g[1]);
            parts.add(names.get(key).isEmpty() ? n : n + "\u00A0" + names.get(key));
        });
        return String.join(" · ", parts);
    }

    /** Pul satri (API formatidagi «1250000.00») → «1 250 000,00»; null → «—». */
    public static String money(String amount) {
        return amount == null ? DASH : Money.ofStored(amount).format();
    }

    public static String orDash(String s) {
        return s == null || s.isBlank() ? DASH : s;
    }
}
