package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** TK-10: ertalabki xulosa matni — pul formati (minglar U+00A0), boʻsh kun, tugagan tovarlar roʻyxati, filial doirasi. */
class MorningSummaryTextTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

    private static MorningSummaryText.Digest digest(long sales, String total, String paid, String overdue, long debtors, List<String> out,
            String scope, long orders, long cash, long closes) {
        return new MorningSummaryText.Digest(DAY, scope, sales, new BigDecimal(total), new BigDecimal(paid), new BigDecimal(overdue), debtors,
                out, orders, cash, closes);
    }

    @Test
    void fullDayMoneyFormatAndCounts() {
        String t = MorningSummaryText.render(digest(12, "1250000.00", "800000.5", "3400000.00", 5, List.of("Analgin", "Sitramon"),
                null, 2, 1, 0));
        assertThat(t).startsWith("🌅 100+ · ertalabki xulosa · kecha, 23.12.2026\n\n");
        assertThat(t).contains("Sotuv: 12 ta · 1\u00A0250\u00A0000,00 soʻm");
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
                .doesNotContain("Sotuv:")
                .doesNotContain("Tasdiq kutmoqda");
    }

    @Test
    void outOfStockListIsCappedAndScopeShown() {
        List<String> out = List.of("A1", "A2", "A3", "A4", "A5", "A6", "A7");
        String t = MorningSummaryText.render(digest(1, "100", "0", "0", 0, out, "Filial: Chilonzor", 0, 0, 1));
        assertThat(t).contains("\nFilial: Chilonzor\n");
        assertThat(t).contains("Kecha tugagan tovar: 7 ta — A1, A2, A3, A4, A5 va yana 2 ta");
        assertThat(t).doesNotContain("A6");
        assertThat(t).contains("Sotuv: 1 ta · 100,00 soʻm").contains("Tushum (mijoz toʻlovlari): 0,00 soʻm");
        assertThat(t).contains("kun yopish — 1");
    }
}
