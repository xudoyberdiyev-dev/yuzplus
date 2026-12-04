package uz.yuzplus.reporting.director;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * DH2 · Qarz va undirish — sof hisob qoidalari (Spring'siz, birlik testlari bilan): mijoz xavf balli (0–100), daraja, «Nima qilish kerak»
 * tavsiyasi, DSO va to'lash ehtimoli. Qoidalar sodda va tushuntiriladigan (dizayn: «oldin necha marta kechikkani, qarz summasi, qarz
 * o'syaptimi, chegaradan oshganmi»).
 */
final class DebtMath {

    private DebtMath() {}

    public enum Level {
        HIGH,
        MEDIUM,
        LOW
    }

    /** Tavsiya (frontend tarjima qiladi). */
    public enum Advice {
        /** Yangi buyurtmani to'xtatish, akt sverka qilish */
        STOP_AND_RECONCILE,
        /** Qarz chegarasidan oshgan — yangi buyurtma faqat to'lovdan keyin */
        OVER_LIMIT,
        /** Operator qo'ng'iroq qilsin */
        CALL,
        /** Kuzatib borish */
        WATCH,
        /** Qarz chegarasini oshirsa bo'ladi */
        RAISE_LIMIT
    }

    /**
     * @param debt          mijoz qarzi (avans ayrilgan), &gt; 0
     * @param overdue       muddati o'tgan qismi
     * @param maxOverdueDays eng eski muddati o'tgan hujjat necha kun kechikkan
     * @param limit         kredit limiti (null — belgilanmagan)
     * @param growth30      oxirgi 30 kunda qarz o'zgarishi (musbat — o'sdi)
     * @param payRatio      to'lov intizomi: oxirgi 6 oyda to'langan / sotilgan (null — tarix yo'q)
     * @param totalDebt     barcha mijozlar qarzi (ulush uchun)
     */
    record Input(BigDecimal debt, BigDecimal overdue, int maxOverdueDays, BigDecimal limit, BigDecimal growth30, BigDecimal payRatio,
            BigDecimal totalDebt) {}

    record Risk(int score, Level level, Advice advice, boolean overLimit, boolean growing) {}

    static Risk risk(Input in) {
        int score = 0;
        int d = in.maxOverdueDays();
        score += d >= 90 ? 35 : d >= 60 ? 30 : d >= 30 ? 22 : d >= 1 ? 12 : 0;
        if (in.debt().signum() > 0) {
            score += in.overdue().max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(20)).divide(in.debt(), 0, RoundingMode.HALF_UP)
                    .min(BigDecimal.valueOf(20)).intValue();
        }
        if (in.payRatio() == null) {
            score += 5;
        } else {
            BigDecimal r = in.payRatio().max(BigDecimal.ZERO).min(BigDecimal.ONE);
            score += BigDecimal.ONE.subtract(r).multiply(BigDecimal.valueOf(20)).setScale(0, RoundingMode.HALF_UP).intValue();
        }
        boolean growing = in.growth30() != null && in.growth30().signum() > 0;
        if (growing) {
            score += 10;
        }
        boolean overLimit = in.limit() != null && in.debt().compareTo(in.limit()) > 0;
        if (overLimit) {
            score += 10;
        }
        if (in.totalDebt().signum() > 0 && in.debt().multiply(BigDecimal.valueOf(20)).compareTo(in.totalDebt()) >= 0) {
            score += 5;
        }
        score = Math.min(100, score);
        Level level = score >= 60 ? Level.HIGH : score >= 30 ? Level.MEDIUM : Level.LOW;
        Advice advice;
        if (level == Level.HIGH) {
            advice = Advice.STOP_AND_RECONCILE;
        } else if (overLimit) {
            advice = Advice.OVER_LIMIT;
        } else if (level == Level.MEDIUM || in.overdue().signum() > 0) {
            advice = Advice.CALL;
        } else if (in.limit() != null && in.payRatio() != null && in.payRatio().compareTo(new BigDecimal("0.9")) >= 0) {
            advice = Advice.RAISE_LIMIT;
        } else {
            advice = Advice.WATCH;
        }
        return new Risk(score, level, advice, overLimit, growing);
    }

    /** DSO — qarz necha kunda qaytadi: qarz / (davrdagi savdo / kunlar). Savdo yo'q — null. */
    static Integer dso(BigDecimal debt, BigDecimal sales, int days) {
        if (sales == null || sales.signum() <= 0 || debt == null) {
            return null;
        }
        return debt.max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(days)).divide(sales, 0, RoundingMode.HALF_UP).intValue();
    }

    /** To'lov intizomi: to'langan / sotilgan, 0..1 (sotuv yo'q — null). */
    static BigDecimal ratio(BigDecimal paid, BigDecimal sold) {
        if (sold == null || sold.signum() <= 0) {
            return null;
        }
        BigDecimal p = paid == null ? BigDecimal.ZERO : paid.max(BigDecimal.ZERO);
        return p.divide(sold, 4, RoundingMode.HALF_UP).min(BigDecimal.ONE);
    }

    /** Kutilgan tushum: summa × ehtimol (tarix yo'q — 0,5), 2 kasr. */
    static BigDecimal expected(BigDecimal amount, BigDecimal ratio) {
        BigDecimal r = ratio == null ? new BigDecimal("0.5") : ratio;
        return amount.multiply(r).setScale(2, RoundingMode.HALF_UP);
    }
}
