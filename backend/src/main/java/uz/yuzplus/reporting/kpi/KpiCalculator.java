package uz.yuzplus.reporting.kpi;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * OK4 (egasi 01.12.2026): operator KPI hisobining sof qoidalari (bazasiz, BigDecimal HALF_UP, 2 xona).
 *
 * <p>KPI faqat PULI TUSHGAN summadan. Tushum sotuv davri rejasining «rejagacha» va «rejadan oshgan» qismlari nisbatida
 * boʻlinadi: {@code rejagacha = tushum × min(reja, savdo) / savdo}, {@code oshgan = tushum − rejagacha};
 * {@code KPI = rejagacha × kpi% + oshgan × oshgan%}. Misol: reja 100 mln, savdo 120 mln, tushum 90 mln, oshgan foiz 10% →
 * 75 mln × 7,5% + 15 mln × 10% = 7 125 000.
 */
final class KpiCalculator {

    private static final int SCALE = 2;
    private static final RoundingMode HALF_UP = RoundingMode.HALF_UP;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private KpiCalculator() {}

    /** Tushumning ikki qismi: rejagacha va rejadan oshgan. */
    record Split(BigDecimal within, BigDecimal over) {}

    /**
     * Tushumni boʻlish. {@code sales} — sotuv davridagi sof savdo (QQS bilan, qaytarishlarsiz); {@code plan} — reja summasi.
     * Savdo ≤ reja (yoki savdo ≤ 0) boʻlsa — hammasi rejagacha.
     */
    static Split split(BigDecimal cash, BigDecimal plan, BigDecimal sales) {
        BigDecimal c = cash.setScale(SCALE, HALF_UP);
        if (sales.signum() <= 0 || sales.compareTo(plan) <= 0) {
            return new Split(c, BigDecimal.ZERO.setScale(SCALE));
        }
        BigDecimal within = c.multiply(plan).divide(sales, SCALE, HALF_UP);
        return new Split(within, c.subtract(within));
    }

    /** KPI summasi: rejagacha × kpi% + oshgan × oshgan% (har qism alohida yaxlitlanadi, keyin qoʻshiladi). */
    static BigDecimal kpi(Split s, BigDecimal kpiPct, BigDecimal overPct) {
        BigDecimal a = s.within().multiply(kpiPct).divide(HUNDRED, SCALE, HALF_UP);
        BigDecimal b = s.over().multiply(overPct).divide(HUNDRED, SCALE, HALF_UP);
        return a.add(b);
    }

    /** Bitta qadam: tushum → KPI. */
    static BigDecimal kpi(BigDecimal cash, BigDecimal plan, BigDecimal sales, BigDecimal kpiPct, BigDecimal overPct) {
        return kpi(split(cash, plan, sales), kpiPct, overPct);
    }

    /** Bajarilish foizi (butun, pastga): savdo / reja × 100. Reja 0 boʻlsa — 0. */
    static int percent(BigDecimal sales, BigDecimal plan) {
        if (plan.signum() <= 0) {
            return 0;
        }
        return sales.multiply(HUNDRED).divide(plan, 0, RoundingMode.DOWN).intValue();
    }

    /** Holat: ≥ 100% — yashil (DONE), kutilgan tempdan ortda emas yoki ≥ 80% — sariq (NEAR), aks holda qizil (BEHIND). */
    enum Tone { DONE, NEAR, BEHIND }

    /**
     * {@code elapsedShare} — davrning oʻtgan qismi (0..1). Reja bajarilgan — DONE; savdo kutilgan tempning 90% idan
     * kam boʻlmasa yoki 80% dan oshgan — NEAR; boshqasi — BEHIND.
     */
    static Tone tone(BigDecimal sales, BigDecimal plan, BigDecimal elapsedShare) {
        if (plan.signum() <= 0 || sales.compareTo(plan) >= 0) {
            return Tone.DONE;
        }
        BigDecimal expected = plan.multiply(elapsedShare).multiply(new BigDecimal("0.90"));
        if (sales.compareTo(expected) >= 0 || percent(sales, plan) >= 80) {
            return Tone.NEAR;
        }
        return Tone.BEHIND;
    }

    /** Kunlik kerakli temp: qolgan / qolgan kunlar (kun 0 boʻlsa — qolgan summaning oʻzi). */
    static BigDecimal dailyNeed(BigDecimal remaining, long daysLeft) {
        if (remaining.signum() <= 0) {
            return BigDecimal.ZERO.setScale(SCALE);
        }
        return remaining.divide(BigDecimal.valueOf(Math.max(daysLeft, 1)), SCALE, HALF_UP);
    }
}
