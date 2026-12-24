package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** SA4-2 kichik: «Avtomatik toʻxtatishdan oldin» hodisasi boʻsh maydonda ham yiqilmaydi (Map.of null qabul qilmasdi). */
class BillingDebtorsWarningTest {

    @Test
    void warningToleratesMissingInvoiceNumber() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        BillingDebtors.BillingDebtor d = new BillingDebtors.BillingDebtor(7, "Kompaniya", "ACTIVE", "1200000.00", "1200000.00", 3, null,
                today.minusDays(13), 13, today.plusDays(1), "WARNING", null);
        PlatformMessages.AutoMessage m = BillingDebtors.warning(d, today);
        assertThat(m.eventKey()).isEqualTo("SUSPEND_WARNING:7:2026-12-25");
        assertThat(m.values()).containsEntry("hisob_faktura_raqami", "").containsEntry("qolgan_kun", "1")
                .containsEntry("toxtatish_sanasi", MessageTexts.date(today.plusDays(1)));
    }
}
