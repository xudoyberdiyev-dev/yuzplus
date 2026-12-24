package uz.yuzplus.finance.debt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** CH1: akt sverkadagi «Chegirma (bonus) hisobi» jadvali (PDF/Excel modeli). */
class ReconActBonusTest {

    private static final LocalDate D = LocalDate.of(2026, 12, 2);

    @Test
    void noBonusNoSection() {
        assertThat(ReconActDoc.bonus("ru", null)).isNull();
    }

    @Test
    void rowsInOrderWithSignedAmounts() {
        Debts.ActBonus b = new Debts.ActBonus("80000.00", "50000.00", "25000.00", "105000.00",
                List.of(new Debts.ActBonusLine(D, "BNS", 1, "BNS-TSH-000001", 7L, "KR-TSH-000007", LocalDate.of(2026, 11, 20), "50000.00")),
                List.of(new Debts.ActBonusLine(D, "KR", 8, "KR-TSH-000008", 8L, "KR-TSH-000008", D, "-30000.00"),
                        new Debts.ActBonusLine(D, "QY", 9, "QY-TSH-000009", null, null, null, "5000.00")));
        ReconActDoc.Bonus ru = ReconActDoc.bonus("ru", b);
        assertThat(ru.title()).startsWith("4. Учёт скидок");
        assertThat(ru.rows()).extracting(ReconActDoc.BonusRow::kind)
                .containsExactly("SUM", "SECTION", "LINE", "SUM", "SECTION", "LINE", "LINE", "SUM", "SUM");
        assertThat(ru.rows().get(0).amount()).isEqualTo("80\u00A0000,00");
        assertThat(ru.rows().get(2).doc()).isEqualTo("Подтверждение скидки №BNS-TSH-000001 от 02.12.2026 (поступление №KR-TSH-000007 от 20.11.2026)");
        assertThat(ru.rows().get(5).amount()).isEqualTo("30\u00A0000,00");
        assertThat(ru.rows().get(6).amount()).isEqualTo("-5\u00A0000,00");
        assertThat(ru.rows().get(8).amount()).isEqualTo("105\u00A0000,00");

        ReconActDoc.Bonus uz = ReconActDoc.bonus("uz-Latn", b);
        assertThat(uz.rows().get(8).doc()).isEqualTo("Davr oxiridagi bonus balans");
        assertThat(uz.rows().get(8).amount()).isEqualTo("105\u00A0000,00");
        assertThat(ReconActDoc.bonus("uz-Cyrl", b).rows().get(8).doc()).isEqualTo("Давр охиридаги бонус баланс");
    }

    @Test
    void emptyListsSayNoMovement() {
        Debts.ActBonus b = new Debts.ActBonus("10000.00", "0.00", "0.00", "10000.00", List.of(), List.of());
        assertThat(ReconActDoc.bonus("uz-Latn", b).rows()).extracting(ReconActDoc.BonusRow::kind)
                .containsExactly("SUM", "SECTION", "NONE", "SUM", "SECTION", "NONE", "SUM", "SUM");
    }

    @Test
    void totalsAboveColumnLimitStillRender() {
        // koʻp qatorlar yigʻindisi bitta ustun chegarasidan (10^16) oshishi mumkin — akt baribir ochilishi kerak
        Debts.ActBonus b = new Debts.ActBonus("12000000000000000.00", "12000000000000000.00", "0.00", "24000000000000000.00",
                List.of(new Debts.ActBonusLine(D, "BNS", 1, "BNS-TSH-000001", null, null, null, "12000000000000000.00")), List.of());
        ReconActDoc.Bonus uz = ReconActDoc.bonus("uz-Latn", b);
        assertThat(uz.rows().get(uz.rows().size() - 1).amount()).isEqualTo("24\u00A0000\u00A0000\u00A0000\u00A0000\u00A0000,00");
    }
}
