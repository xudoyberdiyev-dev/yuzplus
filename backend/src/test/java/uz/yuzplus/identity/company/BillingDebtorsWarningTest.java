package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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

    private static BillingDebtors.BillingDebtor debtor(long companyId, LocalDate today) {
        return new BillingDebtors.BillingDebtor(companyId, "Kompaniya " + companyId, "ACTIVE", "1000.00", "1000.00", companyId * 10, "HF-" + companyId,
                today.minusDays(13), 13, today.plusDays(1), "WARNING", null);
    }

    /** Bitta kompaniyadagi xato (hodisa nashri yoki toʻxtatish) qolgan kompaniyalarni toʻxtatmaydi. */
    @Test
    void oneCompanyFailureDoesNotStopOthers() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        List<Object> published = new ArrayList<>();
        List<Long> suspendTried = new ArrayList<>();
        BillingDebtors debtors = new BillingDebtors(null, null, null, null, null, true, event -> {
            if (event instanceof PlatformMessages.AutoMessage m && m.companyId() == 2) {
                throw new IllegalStateException("sinov");
            }
            published.add(event);
        }) {
            @Override
            List<BillingDebtor> debtors(LocalDate day) {
                return List.of(debtor(1, day), debtor(2, day), debtor(3, day));
            }

            @Override
            List<Long> candidates(LocalDate day) {
                return List.of(1L, 2L, 3L);
            }

            @Override
            boolean suspendIfDue(long companyId, LocalDate day) {
                suspendTried.add(companyId);
                if (companyId == 2) {
                    throw new IllegalStateException("sinov");
                }
                return true;
            }
        };

        assertThat(debtors.warn(today)).isEqualTo(2);
        assertThat(published).extracting(e -> ((PlatformMessages.AutoMessage) e).companyId()).containsExactly(1L, 3L);
        assertThat(debtors.run(today)).isEqualTo(2);
        assertThat(suspendTried).containsExactly(1L, 2L, 3L);
    }
}
