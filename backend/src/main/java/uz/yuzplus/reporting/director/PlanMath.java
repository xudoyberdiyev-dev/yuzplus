package uz.yuzplus.reporting.director;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import uz.yuzplus.shared.money.Money;

/**
 * Reja va fakt (DH5) uchun sof hisob-kitob (Spring'siz, birlik testli). Reja — operator savdo rejasi ({@code sales_plan}, QQS bilan);
 * davri oyga toʻliq tushmasa — oyga tushgan kunlar ulushi. Holat: fakt ≥ reja — bajarildi; prognoz ≥ 100 % — bajariladi; ≥ 90 % — yaqin;
 * aks holda — ortda. Hamma kasr hisoblar BigDecimal.
 */
final class PlanMath {

    enum Status { DONE, ON_TRACK, NEAR, BEHIND, NO_PLAN }

    static final BigDecimal NEAR_PCT = new BigDecimal("90");

    private PlanMath() {}

    /** Rejaning [monthStart, monthEnd] ga tushgan qismi: summa × kesishgan kunlar ÷ reja kunlari (HALF_UP, 2 kasr); kesishmasa — 0. */
    static Money monthShare(BigDecimal amount, LocalDate from, LocalDate to, LocalDate monthStart, LocalDate monthEnd) {
        LocalDate a = from.isAfter(monthStart) ? from : monthStart;
        LocalDate b = to.isBefore(monthEnd) ? to : monthEnd;
        if (a.isAfter(b)) {
            return Money.ZERO;
        }
        long overlap = ChronoUnit.DAYS.between(a, b) + 1;
        long total = ChronoUnit.DAYS.between(from, to) + 1;
        if (overlap == total) {
            return new Money(amount);
        }
        return new Money(amount.multiply(BigDecimal.valueOf(overlap)).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP));
    }

    /** part ÷ whole × 100, butun foiz; whole ≤ 0 — null. */
    static Integer pct(Money part, Money whole) {
        if (whole == null || whole.amount().signum() <= 0) {
            return null;
        }
        return part.amount().multiply(BigDecimal.valueOf(100)).divide(whole.amount(), 0, RoundingMode.HALF_UP).intValue();
    }

    static Status status(Money plan, Money fact, Money forecast) {
        if (plan == null || plan.amount().signum() <= 0) {
            return Status.NO_PLAN;
        }
        if (fact.compareTo(plan) >= 0) {
            return Status.DONE;
        }
        BigDecimal p = forecast.amount().multiply(BigDecimal.valueOf(100)).divide(plan.amount(), 2, RoundingMode.HALF_UP);
        if (p.compareTo(BigDecimal.valueOf(100)) >= 0) {
            return Status.ON_TRACK;
        }
        return p.compareTo(NEAR_PCT) >= 0 ? Status.NEAR : Status.BEHIND;
    }

    /** Kunlik oʻrtacha: summa ÷ kunlar (HALF_UP, 2 kasr); kunlar ≤ 0 — null. */
    static Money perDay(Money sum, int days) {
        if (days <= 0) {
            return null;
        }
        return new Money(sum.amount().divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP));
    }

    /** Kerakli temp: (reja − fakt) ÷ qolgan kunlar; reja yoʻq, bajarilgan yoki kun qolmagan — null. */
    static Money needed(Money plan, Money fact, int remainingDays) {
        if (plan == null || fact.compareTo(plan) >= 0) {
            return null;
        }
        return perDay(plan.minus(fact), remainingDays);
    }
}
