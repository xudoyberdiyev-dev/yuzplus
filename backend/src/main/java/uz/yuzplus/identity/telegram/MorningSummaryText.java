package uz.yuzplus.identity.telegram;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import uz.yuzplus.reporting.moneyalert.MoneyAlerts;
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
     * @param companyWide kompaniya doirasi va bir nechta filial — «Pul nazorati» qatorlarida filial nomi koʻrsatiladi
     * @param salesCount  oʻtkazilgan sotuv hujjatlari soni
     * @param salesTotal  sof savdo (sotuv − qaytarishlar), manfiy boʻlishi mumkin
     * @param overdue     muddati oʻtgan qarz; {@code null} — qabul qiluvchida {@code cdebt.view} yoʻq, qator chiqmaydi
     * @param outOfStock  kecha tugagan tovarlar (nomi, kerak boʻlsa filial bilan) — tartiblangan
     * @param money       AI2-3 «Pul nazorati» boʻlimi; {@code null} — kalit oʻchiq yoki qabul qiluvchida {@code alerts.money} yoʻq
     */
    record Digest(LocalDate day, String scope, boolean companyWide, long salesCount, BigDecimal salesTotal, BigDecimal paid, BigDecimal overdue,
            long overdueCustomers, List<String> outOfStock, long pendingOrders, long pendingCash, long pendingCloses,
            MoneyAlerts.NewSummary money) {

        Digest {
            outOfStock = List.copyOf(outOfStock);
        }

        Digest(LocalDate day, String scope, long salesCount, BigDecimal salesTotal, BigDecimal paid, BigDecimal overdue,
                long overdueCustomers, List<String> outOfStock, long pendingOrders, long pendingCash, long pendingCloses) {
            this(day, scope, false, salesCount, salesTotal, paid, overdue, overdueCustomers, outOfStock, pendingOrders, pendingCash, pendingCloses,
                    null);
        }
    }

    /** «Pul nazorati» boʻlimi sarlavhasining boshi (boʻlim bor-yoʻqligini aniqlash uchun ham). */
    static final String MONEY_MARK = "⚠️ Pul nazorati";

    /** «Pul nazorati» boʻlimida eng kattalaridan nechtasi koʻrsatiladi. */
    static final int TOP_ALERTS = 5;

    /** Ogohlantirish turlari — «Pul nazorati» sahifasidagi nomlar bilan bir xil (frontend moneyAlerts.kind), shu tartibda. */
    static final Map<String, String> KINDS = kinds();

    private static Map<String, String> kinds() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("DEBT_OVERDUE", "Toʻlamaslik xavfi");
        m.put("CASH_UNHANDED", "Topshirilmagan naqd");
        m.put("BIG_DISCOUNT", "Katta chegirma");
        m.put("PRICE_OFF", "Notoʻgʻri narx");
        return java.util.Collections.unmodifiableMap(m);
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
        if (d.money() != null) {
            lines.add("");
            lines.addAll(moneySection(d.money(), d.companyWide()));
        }
        return String.join("\n", lines);
    }

    /**
     * AI2-3: «Pul nazorati» boʻlimi — koʻrilmagan ogohlantirishlar soni (tur boʻyicha) va summasi eng kattalari. Mijoz/haydovchi nomlari
     * yoʻq (xulosa qoidasi); faqat koʻrsatadi.
     *
     * @param withBranch har qatorda filial nomi (kompaniya doirasi, bir nechta filial)
     */
    static List<String> moneySection(MoneyAlerts.NewSummary m, boolean withBranch) {
        List<String> lines = new ArrayList<>();
        if (m.total() == 0) {
            lines.add(MONEY_MARK + ": yangi ogohlantirish yoʻq");
            return lines;
        }
        lines.add(MONEY_MARK + ": " + m.total() + " ta yangi ogohlantirish");
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> k : KINDS.entrySet()) {
            int n = m.byKind().getOrDefault(k.getKey(), 0);
            if (n > 0) {
                parts.add(k.getValue() + " — " + n);
            }
        }
        lines.add(String.join(", ", parts));
        List<MoneyAlerts.TopAlert> top = m.top().subList(0, Math.min(TOP_ALERTS, m.top().size()));
        if (!top.isEmpty()) {
            lines.add("Eng kattalari:");
            int i = 1;
            for (MoneyAlerts.TopAlert a : top) {
                lines.add(i++ + ". " + alert(a, withBranch));
            }
        }
        return lines;
    }

    static String alert(MoneyAlerts.TopAlert a, boolean withBranch) {
        StringBuilder b = new StringBuilder(KINDS.getOrDefault(a.kind(), a.kind()));
        if (a.amount() != null) {
            b.append(" — ").append(money(a.amount())).append(" soʻm");
        }
        if (a.days() != null && a.days() > 0 && ("DEBT_OVERDUE".equals(a.kind()) || "CASH_UNHANDED".equals(a.kind()))) {
            b.append(" · ").append(a.days()).append(" kun");
        }
        if (a.pct() != null && ("BIG_DISCOUNT".equals(a.kind()) || "PRICE_OFF".equals(a.kind()))) {
            b.append(" · ").append(a.pct().replace('.', ',')).append(" %");
        }
        if (a.docNumber() != null && !a.docNumber().isBlank()) {
            b.append(" · ").append(a.docNumber());
        }
        if (withBranch && a.branchName() != null) {
            b.append(" · ").append(a.branchName());
        }
        return b.toString();
    }

    static String money(BigDecimal v) {
        return MoneyFormat.format(new Money(v == null ? BigDecimal.ZERO : v));
    }
}
