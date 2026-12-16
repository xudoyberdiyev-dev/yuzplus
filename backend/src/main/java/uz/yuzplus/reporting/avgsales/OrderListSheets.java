package uz.yuzplus.reporting.avgsales;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * V1Y-8 (egasi 15.12.2026, «Oʻrtacha sotuv» A varianti): buyurtma roʻyxati Excel’i taʼminotchi boʻyicha varaqlarga boʻlinadi —
 * har taʼminotchiga alohida varaq (nom boʻyicha tartib), taʼminotchisizlar oxirida «Taʼminotchisiz» varaqda.
 */
final class OrderListSheets {

    static final String NO_SUPPLIER = "Taʼminotchisiz";
    static final int MAX_NAME = 31;

    private OrderListSheets() {
    }

    /** Elementlarni taʼminotchi boʻyicha guruhlaydi; kalit — Excel varaq nomi (xavfsiz, takrorlanmas, ≤ 31 belgi). */
    static <T> Map<String, List<T>> group(List<T> items, Function<T, String> supplierOf) {
        Map<String, List<T>> bySupplier = new LinkedHashMap<>();
        List<T> none = new ArrayList<>();
        for (T it : items) {
            String s = supplierOf.apply(it);
            if (s == null || s.isBlank()) {
                none.add(it);
            } else {
                bySupplier.computeIfAbsent(s.strip(), k -> new ArrayList<>()).add(it);
            }
        }
        List<String> names = new ArrayList<>(bySupplier.keySet());
        names.sort(Comparator.comparing((String n) -> n.toLowerCase(java.util.Locale.ROOT)).thenComparing(Comparator.naturalOrder()));
        Map<String, List<T>> out = new LinkedHashMap<>();
        Set<String> used = new HashSet<>();
        for (String n : names) {
            out.put(unique(safe(n), used), bySupplier.get(n));
        }
        if (!none.isEmpty()) {
            out.put(unique(NO_SUPPLIER, used), none);
        }
        return out;
    }

    /** Excel varaq nomida taqiqlangan belgilar ( \ / ? * [ ] : ) va chetdagi apostrof olib tashlanadi, ≤ 31 belgi. */
    static String safe(String name) {
        String s = name.replaceAll("[\\\\/?*\\[\\]:]", " ").replaceAll("\\s+", " ").strip();
        while (s.startsWith("'")) {
            s = s.substring(1).strip();
        }
        while (s.endsWith("'")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        if (s.length() > MAX_NAME) {
            s = s.substring(0, MAX_NAME).strip();
        }
        return s.isEmpty() ? NO_SUPPLIER : s;
    }

    /** Excel varaq nomlari katta-kichik harfga befarq takrorlanmas boʻlishi kerak: «Nom (2)», «Nom (3)» … */
    static String unique(String base, Set<String> used) {
        String name = base;
        int i = 2;
        while (used.contains(name.toLowerCase(java.util.Locale.ROOT))) {
            String suffix = " (" + i++ + ")";
            String head = base.length() + suffix.length() > MAX_NAME ? base.substring(0, MAX_NAME - suffix.length()).strip() : base;
            name = head + suffix;
        }
        used.add(name.toLowerCase(java.util.Locale.ROOT));
        return name;
    }
}
