package uz.yuzplus.reporting.director;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * DH3 · Pul oqimi prognozi — sof hisob (Spring'siz, birlik testlari bilan): kunma-kun pul qoldig'i (kutilgan / past / yuqori), eng past nuqta
 * va birinchi manfiy kun. Kirim (+) va chiqim (−) har kun uchun past/o'rta/yuqori qiymat bilan beriladi.
 */
final class CashFlowMath {

    private CashFlowMath() {}

    /** Bir kundagi harakat: mid — kutilgan, low/high — oraliq chegaralari (chiqimda uchalasi bir xil). */
    record Flow(LocalDate date, BigDecimal low, BigDecimal mid, BigDecimal high) {}

    record Point(LocalDate date, BigDecimal low, BigDecimal mid, BigDecimal high) {}

    /**
     * @param today     bugun (qoldiq = start)
     * @param days      necha kun oldinga (bugundan keyin)
     * @param start     hozirgi pul
     * @param flows     sanalangan harakatlar (bugungi va o'tgan sanalar ertangi kunga o'tkaziladi)
     * @param dailyCost har kunlik doimiy chiqim (musbat son)
     * @return bugun + days ta nuqta
     */
    static List<Point> series(LocalDate today, int days, BigDecimal start, List<Flow> flows, BigDecimal dailyCost) {
        Map<LocalDate, BigDecimal[]> byDay = new TreeMap<>();
        LocalDate end = today.plusDays(days);
        for (Flow f : flows) {
            LocalDate d = f.date().isAfter(today) ? f.date() : today.plusDays(1);
            if (d.isAfter(end)) {
                continue;
            }
            BigDecimal[] v = byDay.computeIfAbsent(d, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
            v[0] = v[0].add(f.low());
            v[1] = v[1].add(f.mid());
            v[2] = v[2].add(f.high());
        }
        List<Point> out = new ArrayList<>();
        BigDecimal low = start;
        BigDecimal mid = start;
        BigDecimal high = start;
        out.add(new Point(today, scale(low), scale(mid), scale(high)));
        for (int i = 1; i <= days; i++) {
            LocalDate d = today.plusDays(i);
            BigDecimal[] v = byDay.get(d);
            low = low.subtract(dailyCost);
            mid = mid.subtract(dailyCost);
            high = high.subtract(dailyCost);
            if (v != null) {
                low = low.add(v[0]);
                mid = mid.add(v[1]);
                high = high.add(v[2]);
            }
            out.add(new Point(d, scale(low), scale(mid), scale(high)));
        }
        return out;
    }

    /** Eng past kutilgan nuqta (teng bo'lsa — birinchisi). */
    static Point lowest(List<Point> series) {
        Point min = series.getFirst();
        for (Point p : series) {
            if (p.mid().compareTo(min.mid()) < 0) {
                min = p;
            }
        }
        return min;
    }

    /** Kutilgan qoldiq birinchi marta manfiy bo'ladigan kun (yo'q — null). */
    static Point firstNegative(List<Point> series) {
        for (Point p : series) {
            if (p.mid().signum() < 0) {
                return p;
            }
        }
        return null;
    }

    /** Oylik summa → kunlik (× 12 / 365), 2 kasr. */
    static BigDecimal daily(BigDecimal monthly) {
        return monthly.multiply(BigDecimal.valueOf(12)).divide(BigDecimal.valueOf(365), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal scale(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }
}
