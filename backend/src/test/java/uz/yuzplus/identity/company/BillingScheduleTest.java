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
    void periodsKeepMonthEndAnchor() {
        LocalDate a = LocalDate.of(2027, 1, 31);
        LocalDate end = a.plusMonths(1).minusDays(1); // qoʻlda: 31.01–27.02
        String[] expected = {"2027-02-28/2027-03-30", "2027-03-31/2027-04-29", "2027-04-30/2027-05-30", "2027-05-31/2027-06-29",
            "2027-06-30/2027-07-30", "2027-07-31/2027-08-30"};
        for (String e : expected) {
            BillingAutoInvoices.Next n = BillingAutoInvoices.period(a, end);
            assertThat(n.periodStart() + "/" + n.periodEnd()).isEqualTo(e);
            assertThat(n.periodStart()).isEqualTo(end.plusDays(1)); // uzluksiz
            end = n.periodEnd();
        }
        LocalDate leap = LocalDate.of(2028, 2, 29);
        end = leap.plusMonths(1).minusDays(1);
        String[] leapExpected = {"2028-03-29/2028-04-28", "2028-04-29/2028-05-28", "2029-01-29/2029-02-27"};
        for (int i = 0; i < 11; i++) {
            BillingAutoInvoices.Next n = BillingAutoInvoices.period(leap, end);
            if (i < 2) {
                assertThat(n.periodStart() + "/" + n.periodEnd()).isEqualTo(leapExpected[i]);
            }
            if (i == 10) {
                assertThat(n.periodStart() + "/" + n.periodEnd()).isEqualTo(leapExpected[2]);
            }
            end = n.periodEnd();
        }
    }

    @Test
    void periodEndFollowsAnchorGrid() {
        LocalDate a = LocalDate.of(2027, 1, 31);
        assertThat(BillingAutoInvoices.periodEnd(null, LocalDate.of(2027, 2, 28))).isEqualTo(LocalDate.of(2027, 3, 27));
        assertThat(BillingAutoInvoices.periodEnd(a, LocalDate.of(2027, 2, 28))).isEqualTo(LocalDate.of(2027, 3, 30)); // toʻrda
        assertThat(BillingAutoInvoices.periodEnd(a, LocalDate.of(2027, 3, 15))).isEqualTo(LocalDate.of(2027, 4, 14)); // toʻrdan tashqari
        assertThat(BillingAutoInvoices.periodEnd(a, LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2027, 1, 30)); // langardan oldin
        // toʻrdan tashqari qoʻlda davrdan keyin ham uzluksiz
        BillingAutoInvoices.Next n = BillingAutoInvoices.period(a, LocalDate.of(2027, 4, 14));
        assertThat(n.periodStart()).isEqualTo(LocalDate.of(2027, 4, 15));
        assertThat(n.periodEnd()).isEqualTo(LocalDate.of(2027, 5, 14));
    }

    @Test
    void stages() {
        assertThat(BillingDebtors.stage("ACTIVE", LocalDate.of(2027, 5, 1), null)).isEqualTo(BillingDebtors.Stage.PAYMENT_AWAITED);
        assertThat(BillingDebtors.suspendDue(LocalDate.of(2027, 5, 1), null)).isFalse();
        LocalDate on = LocalDate.of(2027, 3, 20);
        assertThat(BillingDebtors.stage("ACTIVE", on.minusDays(3), on)).isEqualTo(BillingDebtors.Stage.PAYMENT_AWAITED);
        assertThat(BillingDebtors.stage("ACTIVE", on.minusDays(2), on)).isEqualTo(BillingDebtors.Stage.WARNING);
        assertThat(BillingDebtors.stage("TRIAL", on.minusDays(1), on)).isEqualTo(BillingDebtors.Stage.WARNING);
        assertThat(BillingDebtors.stage("ACTIVE", on, on)).isEqualTo(BillingDebtors.Stage.SUSPEND_DUE);
        assertThat(BillingDebtors.stage("SUSPENDED", on.minusDays(5), on)).isEqualTo(BillingDebtors.Stage.SUSPENDED);
    }
}
