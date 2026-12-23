package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** SA3-2 tekshiruv tuzatishlari: avto-faktura muddati (kamida bugun + 5), toʻxtatish sanasi (imtiyoz bilan) va bosqich. */
class BillingScheduleTest {

    private static final LocalDate PS = LocalDate.of(2027, 2, 10);

    @Test
    void autoInvoiceDueIsNeverInThePast() {
        assertThat(BillingAutoInvoices.dueDate(PS, PS.minusDays(5))).isEqualTo(PS); // oʻz vaqtida
        assertThat(BillingAutoInvoices.dueDate(PS, PS.minusDays(9))).isEqualTo(PS);
        assertThat(BillingAutoInvoices.dueDate(PS, PS.minusDays(2))).isEqualTo(PS.plusDays(3)); // 3 kun kechikdi
        assertThat(BillingAutoInvoices.dueDate(PS, PS.plusDays(10))).isEqualTo(PS.plusDays(15)); // davr boshi oʻtgan
    }

    @Test
    void suspendOnRespectsGrace() {
        LocalDate due = LocalDate.of(2027, 1, 31);
        assertThat(BillingDebtors.suspendOn(due, null)).isEqualTo(due.plusDays(14));
        assertThat(BillingDebtors.suspendOn(due, due.plusDays(3))).isEqualTo(due.plusDays(14)); // imtiyoz oldinroq tugaydi
        assertThat(BillingDebtors.suspendOn(due, due.plusDays(40))).isEqualTo(due.plusDays(40));
    }

    @Test
    void stages() {
        LocalDate on = LocalDate.of(2027, 3, 20);
        assertThat(BillingDebtors.stage("ACTIVE", on.minusDays(3), on)).isEqualTo(BillingDebtors.Stage.PAYMENT_AWAITED);
        assertThat(BillingDebtors.stage("ACTIVE", on.minusDays(2), on)).isEqualTo(BillingDebtors.Stage.WARNING);
        assertThat(BillingDebtors.stage("TRIAL", on.minusDays(1), on)).isEqualTo(BillingDebtors.Stage.WARNING);
        assertThat(BillingDebtors.stage("ACTIVE", on, on)).isEqualTo(BillingDebtors.Stage.SUSPEND_DUE);
        assertThat(BillingDebtors.stage("SUSPENDED", on.minusDays(5), on)).isEqualTo(BillingDebtors.Stage.SUSPENDED);
    }
}
