package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import uz.yuzplus.identity.company.BillingMath.Allocation;
import uz.yuzplus.identity.company.BillingMath.LineKind;
import uz.yuzplus.identity.company.BillingMath.Open;
import uz.yuzplus.identity.company.BillingMath.Status;
import uz.yuzplus.shared.money.Money;

/** SA3-1: billing hisoblari — raqam, summa kiritish, qatorlar, FIFO taqsimot, holat. */
class BillingMathTest {

    private static Money m(String s) {
        return Money.of(s);
    }

    @Test
    void invoiceNumberFormat() {
        assertThat(BillingMath.invoiceNumber(2026, 412)).isEqualTo("HF-2026-0412");
        assertThat(BillingMath.invoiceNumber(2026, 1)).isEqualTo("HF-2026-0001");
        assertThat(BillingMath.invoiceNumber(2027, 10000)).isEqualTo("HF-2027-10000");
        assertThatThrownBy(() -> BillingMath.invoiceNumber(2026, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void amountParsingNeverRounds() {
        assertThat(BillingMath.parseAmount("1200000")).contains(m("1200000.00"));
        assertThat(BillingMath.parseAmount("1 200 000,50")).contains(m("1200000.50"));
        assertThat(BillingMath.parseAmount("1\u00A0200\u00A0000.5")).contains(m("1200000.50"));
        assertThat(BillingMath.parseAmount("1.005")).isEmpty();
        assertThat(BillingMath.parseAmount("0")).isEmpty();
        assertThat(BillingMath.parseAmount("0.00")).isEmpty();
        assertThat(BillingMath.parseAmount("-5")).isEmpty();
        assertThat(BillingMath.parseAmount("1e5")).isEmpty();
        assertThat(BillingMath.parseAmount("")).isEmpty();
        assertThat(BillingMath.parseAmount(null)).isEmpty();
        assertThat(BillingMath.parseAmount("99999999999999999")).isEmpty();
    }

    @Test
    void linesTariffPlusExcess() {
        // Biznes: 3 filial / 25 foydalanuvchi; 5 filial va 27 foydalanuvchi → +2 × 250 000 va +2 × 150 000
        var lines = BillingMath.lines(m("1200000.00"), 3, 5, m("250000.00"), 25, 27, m("150000.00"));
        assertThat(lines).extracting(BillingMath.Line::kind).containsExactly(LineKind.TARIFF, LineKind.EXTRA_BRANCH, LineKind.EXTRA_USER);
        assertThat(lines.get(1).qty()).isEqualTo(2);
        assertThat(lines.get(1).amount()).isEqualTo(m("500000.00"));
        assertThat(BillingMath.total(lines)).isEqualTo(m("2000000.00"));
        // limit ichida — faqat tarif
        var plain = BillingMath.lines(m("750000.00"), 1, 1, m("250000.00"), 10, 3, m("150000.00"));
        assertThat(plain).hasSize(1);
        assertThat(BillingMath.total(plain)).isEqualTo(m("750000.00"));
    }

    @Test
    void planFifoPartialAndAdvance() {
        List<Open> invoices = List.of(new Open(10, m("1200000.00")), new Open(11, m("750000.00")));
        // qisman: 750 000 → 10-hisob-fakturaga, qoldiq 450 000
        assertThat(BillingMath.plan(List.of(new Open(1, m("750000.00"))), invoices))
                .containsExactly(new Allocation(1, 10, m("750000.00")));
        // ortiqcha: 2 500 000 → 10 (1 200 000) + 11 (750 000), 550 000 — avans (taqsimlanmaydi)
        assertThat(BillingMath.plan(List.of(new Open(2, m("2500000.00"))), invoices))
                .containsExactly(new Allocation(2, 10, m("1200000.00")), new Allocation(2, 11, m("750000.00")));
        // ikki toʻlov bitta hisob-fakturani birga yopadi, ortgani keyingisiga
        assertThat(BillingMath.plan(List.of(new Open(3, m("1000000.00")), new Open(4, m("300000.00"))), invoices))
                .containsExactly(new Allocation(3, 10, m("1000000.00")), new Allocation(4, 10, m("200000.00")),
                        new Allocation(4, 11, m("100000.00")));
        // ochiq hisob-faktura yoʻq — hammasi avans
        assertThat(BillingMath.plan(List.of(new Open(5, m("10.00"))), List.of())).isEmpty();
        // qoldigʻi 0 boʻlgan hisob-faktura oʻtkazib yuboriladi
        assertThat(BillingMath.plan(List.of(new Open(6, m("5.00"))), List.of(new Open(20, Money.ZERO), new Open(21, m("3.00")))))
                .containsExactly(new Allocation(6, 21, m("3.00")));
    }

    @Test
    void statusIsDerived() {
        LocalDate due = LocalDate.of(2026, 12, 13);
        assertThat(BillingMath.status(m("100.00"), Money.ZERO, false, due, due)).isEqualTo(Status.ISSUED);
        assertThat(BillingMath.status(m("100.00"), m("40.00"), false, due, due)).isEqualTo(Status.PARTIAL);
        assertThat(BillingMath.status(m("100.00"), m("40.00"), false, due, due.plusDays(1))).isEqualTo(Status.OVERDUE);
        assertThat(BillingMath.status(m("100.00"), m("100.00"), false, due, due.plusDays(30))).isEqualTo(Status.PAID);
        assertThat(BillingMath.status(m("100.00"), Money.ZERO, true, due, due)).isEqualTo(Status.CANCELLED);
    }
}
