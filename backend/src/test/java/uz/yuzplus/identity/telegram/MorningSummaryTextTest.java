package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import uz.yuzplus.reporting.moneyalert.MoneyAlerts;

/** TK-10: ertalabki xulosa matni — pul formati (minglar U+00A0), boʻsh kun, tugagan tovarlar roʻyxati, filial doirasi. */
class MorningSummaryTextTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

    private static MorningSummaryText.Digest digest(long sales, String total, String paid, String overdue, long debtors, List<String> out,
            String scope, long orders, long cash, long closes) {
        return new MorningSummaryText.Digest(DAY, scope, sales, new BigDecimal(total), new BigDecimal(paid), overdue == null ? null : new BigDecimal(overdue), debtors,
                out, orders, cash, closes);
    }

    @Test
    void fullDayMoneyFormatAndCounts() {
        String t = MorningSummaryText.render(digest(12, "1250000.00", "800000.5", "3400000.00", 5, List.of("Analgin", "Sitramon"),
                null, 2, 1, 0));
        assertThat(t).startsWith("🌅 100+ · ertalabki xulosa · kecha, 23.12.2026\n\n");
        assertThat(t).contains("Sof savdo: 1\u00A0250\u00A0000,00 soʻm · 12 ta sotuv (qaytarishlar ayirilgan)");
        assertThat(t).contains("Tushum (mijoz toʻlovlari): 800\u00A0000,50 soʻm");
        assertThat(t).contains("Muddati oʻtgan qarz: 3\u00A0400\u00A0000,00 soʻm · 5 ta mijoz");
        assertThat(t).contains("Kecha tugagan tovar: 2 ta — Analgin, Sitramon");
        assertThat(t).contains("Tasdiq kutmoqda: buyurtmalar — 2, kassa chiqimlari — 1, kun yopish — 0");
        // oddiy boʻsh joy minglar ajratuvchisi sifatida ishlatilmaydi
        assertThat(t).doesNotContain("1 250 000");
    }

    @Test
    void emptyDay() {
        String t = MorningSummaryText.render(digest(0, "0", "0.00", "0", 0, List.of(), null, 0, 0, 0));
        assertThat(t).contains("Kecha sotuv va tushum boʻlmadi.")
                .contains("Muddati oʻtgan qarz yoʻq")
                .contains("Kecha tugagan tovar yoʻq")
                .contains("Tasdiq kutayotgan hujjat yoʻq")
                .doesNotContain("Sof savdo:")
                .doesNotContain("Tasdiq kutmoqda");
    }

    @Test
    void outOfStockListIsCappedAndScopeShown() {
        List<String> out = List.of("A1", "A2", "A3", "A4", "A5", "A6", "A7");
        String t = MorningSummaryText.render(digest(1, "100", "0", "0", 0, out, "Filial: Chilonzor", 0, 0, 1));
        assertThat(t).contains("\nFilial: Chilonzor\n");
        assertThat(t).contains("Kecha tugagan tovar: 7 ta — A1, A2, A3, A4, A5 va yana 2 ta");
        assertThat(t).doesNotContain("A6");
        assertThat(t).contains("Sof savdo: 100,00 soʻm · 1 ta sotuv").contains("Tushum (mijoz toʻlovlari): 0,00 soʻm");
        assertThat(t).contains("kun yopish — 1");
    }

    @Test
    void returnsOnlyDayShowsNegativeNetSales() {
        // kecha sotuv yoʻq, faqat qaytarish — sof savdo manfiy, «sotuv boʻlmadi» deyilmaydi
        String t = MorningSummaryText.render(digest(0, "-250000.00", "0", "0", 0, List.of(), null, 0, 0, 0));
        assertThat(t).contains("Sof savdo: -250\u00A0000,00 soʻm · 0 ta sotuv").doesNotContain("sotuv va tushum boʻlmadi");
    }

    @Test
    void noDebtPermissionNoDebtLine() {
        String t = MorningSummaryText.render(digest(3, "900", "100", null, 7, List.of(), null, 0, 0, 0));
        assertThat(t).doesNotContain("qarz").doesNotContain("ta mijoz");
        assertThat(MorningSummaryText.render(digest(3, "900", "100", "0", 0, List.of(), null, 0, 0, 0))).contains("Muddati oʻtgan qarz yoʻq");
    }

    private static MorningSummaryText.Digest withMoney(String scope, MoneyAlerts.NewSummary money) {
        return withMoney(scope, "Barcha filiallar".equals(scope), money);
    }

    private static MorningSummaryText.Digest withMoney(String scope, boolean companyWide, MoneyAlerts.NewSummary money) {
        return new MorningSummaryText.Digest(DAY, scope, companyWide, 0, BigDecimal.ZERO, BigDecimal.ZERO, null, 0, List.of(), 0, 0, 0, money);
    }

    @Test
    void moneySectionCountsTopAndFormat() {
        var top = List.of(
                new MoneyAlerts.TopAlert("DEBT_OVERDUE", "Toshkent", new BigDecimal("12500000.00"), 45, null, "BY-TSH-000123"),
                new MoneyAlerts.TopAlert("CASH_UNHANDED", "Samarqand", new BigDecimal("3400000.50"), 3, null, null),
                new MoneyAlerts.TopAlert("BIG_DISCOUNT", "Toshkent", new BigDecimal("150000.00"), null, "12.5", "BY-TSH-000200"),
                new MoneyAlerts.TopAlert("PRICE_OFF", "Toshkent", null, null, "8", "BY-TSH-000201"));
        var m = new MoneyAlerts.NewSummary(Map.of("DEBT_OVERDUE", 3, "CASH_UNHANDED", 1, "BIG_DISCOUNT", 1, "PRICE_OFF", 2), 7, top);
        String t = MorningSummaryText.render(withMoney("Barcha filiallar", m));
        assertThat(t).contains("\n\n⚠️ Pul nazorati: 7 ta yangi ogohlantirish\n"
                + "Toʻlamaslik xavfi — 3, Topshirilmagan naqd — 1, Katta chegirma — 1, Notoʻgʻri narx — 2\n"
                + "Eng kattalari:\n"
                + "1. Toʻlamaslik xavfi — 12\u00A0500\u00A0000,00 soʻm · 45 kun · BY-TSH-000123 · Toshkent\n"
                + "2. Topshirilmagan naqd — 3\u00A0400\u00A0000,50 soʻm · 3 kun · Samarqand\n"
                + "3. Katta chegirma — 150\u00A0000,00 soʻm · 12,5 % · BY-TSH-000200 · Toshkent\n"
                + "4. Notoʻgʻri narx · 8 % · BY-TSH-000201 · Toshkent");
        // filial doirasida — filial nomi har qatorda takrorlanmaydi
        String own = MorningSummaryText.render(withMoney("Filial: Toshkent", m));
        assertThat(own).contains("1. Toʻlamaslik xavfi — 12\u00A0500\u00A0000,00 soʻm · 45 kun · BY-TSH-000123\n");
    }

    @Test
    void moneySectionEmptyZeroKindsHiddenAndAbsent() {
        assertThat(MorningSummaryText.render(withMoney(null, new MoneyAlerts.NewSummary(Map.of("DEBT_OVERDUE", 0), 0, List.of()))))
                .endsWith("\n\n⚠️ Pul nazorati: yangi ogohlantirish yoʻq");
        var one = new MoneyAlerts.NewSummary(Map.of("DEBT_OVERDUE", 0, "PRICE_OFF", 1), 1,
                List.of(new MoneyAlerts.TopAlert("PRICE_OFF", "A", new BigDecimal("1000"), null, "5", null)));
        assertThat(MorningSummaryText.render(withMoney(null, one))).contains("\nNotoʻgʻri narx — 1\n").doesNotContain("Toʻlamaslik");
        // boʻlim yoʻq (ruxsat yoʻq yoki kalit oʻchiq)
        assertThat(MorningSummaryText.render(withMoney(null, null))).doesNotContain("Pul nazorati");
    }

    @Test
    void moneySectionShowsAtMostFive() {
        List<MoneyAlerts.TopAlert> many = new java.util.ArrayList<>();
        for (int i = 0; i < 7; i++) {
            many.add(new MoneyAlerts.TopAlert("BIG_DISCOUNT", "A", new BigDecimal(1000 - i), null, "20", null));
        }
        String t = MorningSummaryText.render(withMoney(null, new MoneyAlerts.NewSummary(Map.of("BIG_DISCOUNT", 7), 7, many)));
        assertThat(t).contains("\n5. Katta chegirma").doesNotContain("\n6. ");
    }

    @Test
    void branchNameInMoneySectionDecidedByFlagNotScopeText() {
        var m = new MoneyAlerts.NewSummary(Map.of("PRICE_OFF", 1), 1,
                List.of(new MoneyAlerts.TopAlert("PRICE_OFF", "Toshkent", new BigDecimal("1000"), null, "5", null)));
        // matn boshqacha boʻlsa ham (masalan, tarjima) — bayroq hal qiladi
        assertThat(MorningSummaryText.render(withMoney("Все филиалы", true, m))).contains("· 5 % · Toshkent");
        assertThat(MorningSummaryText.render(withMoney("Barcha filiallar", false, m))).doesNotContain("· Toshkent");
    }
}
