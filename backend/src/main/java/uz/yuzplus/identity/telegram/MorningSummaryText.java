package uz.yuzplus.identity.telegram;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.MoneyFormat;

/**
 * TK-10: ertalabki Telegram xulosa matni (oddiy matn, uz-Latn — boshqa Telegram xabarlari kabi). Maʼlumot bazadan
 * {@link TelegramMorningSummary} da yigʻiladi; bu yerda faqat matn shakllanadi (birlik testi bilan). Mijoz nomlari yoʻq.
 */
final class MorningSummaryText {

    /** Tugagan tovarlardan matnda nechtasining nomi koʻrsatiladi (qolgani — «va yana N ta»). */
    static final int NAMES = 5;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    /**
     * Kechagi kun xulosasi.
     *
     * @param scope       {@code null} — bitta filialli kompaniya; aks holda «Filial: …» yoki «Barcha filiallar»
     * @param salesCount  oʻtkazilgan sotuv hujjatlari soni
     * @param salesTotal  sof savdo (sotuv − qaytarishlar), manfiy boʻlishi mumkin
     * @param overdue     muddati oʻtgan qarz; {@code null} — qabul qiluvchida {@code cdebt.view} yoʻq, qator chiqmaydi
     * @param outOfStock  kecha tugagan tovarlar (nomi, kerak boʻlsa filial bilan) — tartiblangan
     */
    record Digest(LocalDate day, String scope, long salesCount, BigDecimal salesTotal, BigDecimal paid, BigDecimal overdue,
            long overdueCustomers, List<String> outOfStock, long pendingOrders, long pendingCash, long pendingCloses) {

        Digest {
            outOfStock = List.copyOf(outOfStock);
        }
    }

    private MorningSummaryText() {}

    static String render(Digest d) {
        List<String> lines = new ArrayList<>();
        lines.add("🌅 100+ · ertalabki xulosa · kecha, " + d.day().format(DATE));
        if (d.scope() != null) {
            lines.add(d.scope());
        }
        lines.add("");
        if (d.salesCount() == 0 && d.salesTotal().signum() == 0 && d.paid().signum() == 0) {
            lines.add("Kecha sotuv va tushum boʻlmadi.");
        } else {
            lines.add("Sof savdo: " + money(d.salesTotal()) + " soʻm · " + d.salesCount() + " ta sotuv (qaytarishlar ayirilgan)");
            lines.add("Tushum (mijoz toʻlovlari): " + money(d.paid()) + " soʻm");
        }
        lines.add("");
        if (d.overdue() != null) {
            lines.add(d.overdue().signum() > 0
                    ? "Muddati oʻtgan qarz: " + money(d.overdue()) + " soʻm · " + d.overdueCustomers() + " ta mijoz"
                    : "Muddati oʻtgan qarz yoʻq");
        }
        List<String> out = d.outOfStock();
        if (out.isEmpty()) {
            lines.add("Kecha tugagan tovar yoʻq");
        } else {
            String names = String.join(", ", out.subList(0, Math.min(NAMES, out.size())));
            lines.add("Kecha tugagan tovar: " + out.size() + " ta — " + names
                    + (out.size() > NAMES ? " va yana " + (out.size() - NAMES) + " ta" : ""));
        }
        lines.add("");
        lines.add(d.pendingOrders() + d.pendingCash() + d.pendingCloses() == 0
                ? "Tasdiq kutayotgan hujjat yoʻq"
                : "Tasdiq kutmoqda: buyurtmalar — " + d.pendingOrders() + ", kassa chiqimlari — " + d.pendingCash()
                        + ", kun yopish — " + d.pendingCloses());
        return String.join("\n", lines);
    }

    static String money(BigDecimal v) {
        return MoneyFormat.format(new Money(v == null ? BigDecimal.ZERO : v));
    }
}
