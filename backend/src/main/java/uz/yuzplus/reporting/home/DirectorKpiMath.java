package uz.yuzplus.reporting.home;

import java.math.BigDecimal;
import java.math.RoundingMode;
import uz.yuzplus.shared.money.Money;

/**
 * V1Y-6 DB1: direktor bosh sahifasi KPI kartalari uchun sof hisob (Spring'siz, birlik testli). Hamma kasr hisob BigDecimal, HALF_UP.
 */
final class DirectorKpiMath {

    /** Pul qoldigʻi shu kundan kam yetsa — ogohlantirish. */
    static final int RUNWAY_WARN_DAYS = 7;
    /** Oʻrtacha kunlik chiqim oynasi (kun). */
    static final int OUT_WINDOW_DAYS = 30;
    /** Juda katta qiymatlar uchun yuqori chegara (kun). */
    static final int RUNWAY_MAX_DAYS = 9999;

    private DirectorKpiMath() {}

    /** Oy oxiri prognozi (oddiy chiziqli): oy boshidan savdo ÷ oʻtgan kunlar × oydagi kunlar (HALF_UP, 2 kasr). */
    static Money forecast(Money toDate, int elapsedDays, int monthDays) {
        if (elapsedDays <= 0) {
            return toDate;
        }
        return new Money(toDate.amount().multiply(BigDecimal.valueOf(monthDays)).divide(BigDecimal.valueOf(elapsedDays), Money.SCALE,
                RoundingMode.HALF_UP));
    }

    /** part ÷ whole × 100, butun foiz (HALF_UP); whole yoʻq yoki ≤ 0 — null. */
    static Integer pct(Money part, Money whole) {
        if (whole == null || whole.amount().signum() <= 0) {
            return null;
        }
        return part.amount().multiply(BigDecimal.valueOf(100)).divide(whole.amount(), 0, RoundingMode.HALF_UP).intValue();
    }

    /** Oʻrtacha kunlik chiqim: oyna chiqimi ÷ 30 (HALF_UP, 2 kasr); chiqim yoʻq — null. */
    static Money avgDailyOut(Money outWindow) {
        if (outWindow.amount().signum() <= 0) {
            return null;
        }
        return new Money(outWindow.amount().divide(BigDecimal.valueOf(OUT_WINDOW_DAYS), Money.SCALE, RoundingMode.HALF_UP));
    }

    /**
     * Pul qoldigʻi necha kunga yetadi: qoldiq × 30 ÷ 30 kunlik chiqim, pastga yaxlitlangan butun kun (oraliq yaxlitlashsiz); chiqim yoʻq — null,
     * qoldiq ≤ 0 — 0.
     */
    static Integer runwayDays(Money balance, Money outWindow) {
        if (outWindow.amount().signum() <= 0) {
            return null;
        }
        if (balance.amount().signum() <= 0) {
            return 0;
        }
        BigDecimal d = balance.amount().multiply(BigDecimal.valueOf(OUT_WINDOW_DAYS)).divide(outWindow.amount(), 0, RoundingMode.DOWN);
        return d.compareTo(BigDecimal.valueOf(RUNWAY_MAX_DAYS)) > 0 ? RUNWAY_MAX_DAYS : d.intValueExact();
    }
}
