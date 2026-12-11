package uz.yuzplus.shared.docs;

import java.util.List;
import java.util.Optional;

/** CHT-1 (egasi 11.12.2026): izoh yoziladigan hujjat turlari va ularni koʻrish ruxsatlari (rol matritsasidan). */
public enum DocType {
    ORDER("BY", List.of("orders.view", "approvals.view")),
    RECEIPT("KR", List.of("receipt.view")),
    EXPECTED_RECEIPT("KK", List.of("kk.view", "kk.create", "kk.approve")),
    CUSTOMER(null, List.of("clients.view", "suppliers.view"));

    private final String prefix;
    private final List<String> viewPermissions;

    DocType(String prefix, List<String> viewPermissions) {
        this.prefix = prefix;
        this.viewPermissions = viewPermissions;
    }

    /** Hujjat raqami prefiksi (BY-TSH-000355 → BY); mijozda yoʻq. */
    public Optional<String> prefix() {
        return Optional.ofNullable(prefix);
    }

    /** Shulardan biri bor xodim hujjatni koʻradi (filial doirasi alohida tekshiriladi). */
    public List<String> viewPermissions() {
        return viewPermissions;
    }

    public static Optional<DocType> ofNumber(String number) {
        if (number == null) {
            return Optional.empty();
        }
        for (DocType t : values()) {
            if (t.prefix != null && number.startsWith(t.prefix + "-")) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
