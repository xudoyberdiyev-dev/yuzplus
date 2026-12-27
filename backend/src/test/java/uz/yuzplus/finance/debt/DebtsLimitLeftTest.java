package uz.yuzplus.finance.debt;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.money.Money;

/** Qarz kartasi «Qolgan limit» — buyurtma kredit nazorati qoidasi: limit − sof qarz (avans ayirilgan) − ochiq buyurtmalar. */
class DebtsLimitLeftTest {

    private static Aging.Result r(String debt, String advance) {
        return new Aging.Result(Money.ofStored(debt), Money.ofStored(advance), Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO, 0);
    }

    @Test
    void openOrdersCountAndAdvanceAddsRoom() {
        Money limit = Money.ofStored("10000.00");
        assertThat(Debts.limitLeft(limit, r("2900.00", "0.00"), Money.ofStored("1000.00")).toString()).isEqualTo("6100.00");
        // faqat avans — limitga qoʻshiladi (Orders.evaluate: qarz = sof qoldiq)
        assertThat(Debts.limitLeft(limit, r("0.00", "500.00"), Money.ZERO).toString()).isEqualTo("10500.00");
        // limitdan oshgan — manfiy
        assertThat(Debts.limitLeft(limit, r("9000.00", "0.00"), Money.ofStored("1500.50")).toString()).isEqualTo("-500.50");
    }
}
