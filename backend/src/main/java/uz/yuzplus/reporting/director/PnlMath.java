package uz.yuzplus.reporting.director;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import uz.yuzplus.shared.money.Money;

/**
 * Foyda va zarar (DH1) prognozi uchun sof hisob-kitob (Spring'siz, birlik testli). Usul (dizayn izohi, PLAN DH):
 * <ul>
 *   <li><b>Hafta kuni taʼsiri</b> — oxirgi 13 hafta kunlik savdosi: har hafta kuni oʻrtachasi ÷ umumiy kunlik oʻrtacha (maʼlumot yoʻq — hammasi 1).</li>
 *   <li><b>Oy oxiri</b> — hozirgacha × (butun oy vaznlari ÷ oʻtgan kunlar vaznlari).</li>
 *   <li><b>Oraliq</b> — oxirgi 3 tugagan oyda shu usul shu kunda qancha adashgani (eng kattasi, 2–30 %); tarix yoʻq — 10 %.</li>
 * </ul>
 * Hamma kasr hisoblar BigDecimal (float/double yoʻq).
 */
final class PnlMath {

    static final MathContext MC = MathContext.DECIMAL64;
    static final BigDecimal MIN_SPREAD = new BigDecimal("0.02");
    static final BigDecimal MAX_SPREAD = new BigDecimal("0.30");
    static final BigDecimal DEFAULT_SPREAD = new BigDecimal("0.10");

    private PnlMath() {}

    /** Hafta kuni vaznlari: {@code daily} — kun → savdo; {@code from..to} oraligʻidagi yoʻq kunlar 0 hisoblanadi. */
    static Map<DayOfWeek, BigDecimal> weekdayWeights(Map<LocalDate, BigDecimal> daily, LocalDate from, LocalDate to) {
        Map<DayOfWeek, BigDecimal> sum = new EnumMap<>(DayOfWeek.class);
        Map<DayOfWeek, Integer> cnt = new EnumMap<>(DayOfWeek.class);
        BigDecimal total = BigDecimal.ZERO;
        int days = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            BigDecimal v = daily.getOrDefault(d, BigDecimal.ZERO);
            sum.merge(d.getDayOfWeek(), v, BigDecimal::add);
            cnt.merge(d.getDayOfWeek(), 1, Integer::sum);
            total = total.add(v);
            days++;
        }
        Map<DayOfWeek, BigDecimal> w = new EnumMap<>(DayOfWeek.class);
        boolean usable = days > 0 && total.signum() > 0;
        BigDecimal avg = usable ? total.divide(BigDecimal.valueOf(days), MC) : BigDecimal.ONE;
        for (DayOfWeek dow : DayOfWeek.values()) {
            int c = cnt.getOrDefault(dow, 0);
            w.put(dow, usable && c > 0 ? sum.get(dow).divide(BigDecimal.valueOf(c), MC).divide(avg, MC) : BigDecimal.ONE);
        }
        return w;
    }

    /** Oy oxiri koeffitsiyenti: butun oy vaznlari ÷ 1..elapsed kunlar vaznlari (≥ 1). Oʻtgan kunlarda vazn 0 boʻlsa — kunlar nisbati. */
    static BigDecimal monthFactor(YearMonth month, int elapsed, Map<DayOfWeek, BigDecimal> weights) {
        int len = month.lengthOfMonth();
        int e = Math.max(1, Math.min(elapsed, len));
        BigDecimal all = BigDecimal.ZERO;
        BigDecimal done = BigDecimal.ZERO;
        for (int d = 1; d <= len; d++) {
            BigDecimal w = weights.get(month.atDay(d).getDayOfWeek());
            all = all.add(w);
            if (d <= e) {
                done = done.add(w);
            }
        }
        BigDecimal f = done.signum() > 0 ? all.divide(done, MC) : BigDecimal.valueOf(len).divide(BigDecimal.valueOf(e), MC);
        return f.compareTo(BigDecimal.ONE) < 0 ? BigDecimal.ONE : f;
    }

    /** Oʻtgan oy: shu usul {@code elapsed}-kunda bergan prognoz va haqiqiy natija. */
    record Backtest(BigDecimal toDate, BigDecimal actual, BigDecimal factor) {}

    /** Oraliq (nisbiy): oʻtgan oylardagi eng katta xato, [2 %, 30 %]; haqiqiy savdo &gt; 0 boʻlgan oy yoʻq — 10 %. */
    static BigDecimal spread(List<Backtest> history) {
        BigDecimal max = null;
        for (Backtest b : history) {
            if (b.actual().signum() <= 0) {
                continue;
            }
            BigDecimal err = b.toDate().multiply(b.factor(), MC).divide(b.actual(), MC).subtract(BigDecimal.ONE).abs();
            max = max == null || err.compareTo(max) > 0 ? err : max;
        }
        if (max == null) {
            return DEFAULT_SPREAD;
        }
        return max.max(MIN_SPREAD).min(MAX_SPREAD);
    }

    static Money scale(Money m, BigDecimal f) {
        return new Money(m.amount().multiply(f, MC));
    }

    /** «Har 100 soʻmdan X soʻm»: part ÷ whole × 100, 1 kasr; whole ≤ 0 — null. */
    static String per100(Money part, Money whole) {
        if (whole.amount().signum() <= 0) {
            return null;
        }
        return part.amount().multiply(BigDecimal.valueOf(100)).divide(whole.amount(), 1, RoundingMode.HALF_UP).toPlainString();
    }

    /** Oʻzgarish foizi (cur − prev) ÷ |prev| × 100, 1 kasr; prev = 0 — null. */
    static String pct(Money cur, Money prev) {
        if (prev.amount().signum() == 0) {
            return null;
        }
        return cur.amount().subtract(prev.amount()).multiply(BigDecimal.valueOf(100)).divide(prev.amount().abs(), 1, RoundingMode.HALF_UP)
                .toPlainString();
    }
}
