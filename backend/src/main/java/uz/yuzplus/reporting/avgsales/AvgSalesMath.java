package uz.yuzplus.reporting.avgsales;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * T8-4: «Oʻrtacha sotuv» hisob-kitobi (Spring'siz, birlik testlari bilan). Kunlik qator: sotilgan − qaytarilgan; dori yoʻq kun
 * (kun boshida qoldiq 0 va shu kuni sotuv yoʻq) oʻrtachaga kirmaydi. Miqdor — butun son, oʻrtacha — BigDecimal (HALF_UP).
 */
final class AvgSalesMath {

    static final int DEFAULT_LEAD_DAYS = 5;
    static final int RED_BELOW = 7;
    static final int YELLOW_MAX = 20;

    private AvgSalesMath() {}

    /** Yigʻma jadval qatori: closing — kun oxiri qoldigʻi (null — shu kuni harakat boʻlmagan). */
    record Day(int sold, int returned, Integer closing) {}

    /** Kunlar ketma-ketligi: net[i] — sof sotuv, available[i] — dori bor edi (oʻrtachaga kiradi). */
    record Series(LocalDate from, int[] net, boolean[] available) {

        int index(LocalDate d) {
            return (int) ChronoUnit.DAYS.between(from, d);
        }

        int length() {
            return net.length;
        }
    }

    enum Level {
        RED, YELLOW, GREEN, NONE
    }

    record Recommendation(int need, int usable, int inTransit, int orderQty, Integer boxes, int surplus) {}

    static Series series(LocalDate from, LocalDate to, Integer openingBefore, Map<LocalDate, Day> rows) {
        int n = (int) ChronoUnit.DAYS.between(from, to) + 1;
        int[] net = new int[Math.max(n, 0)];
        boolean[] available = new boolean[Math.max(n, 0)];
        int opening = openingBefore == null ? 0 : openingBefore;
        for (int i = 0; i < n; i++) {
            Day d = rows.get(from.plusDays(i));
            int sold = d == null ? 0 : d.sold();
            int ret = d == null ? 0 : d.returned();
            net[i] = sold - ret;
            available[i] = opening > 0 || sold > 0;
            if (d != null && d.closing() != null) {
                opening = d.closing();
            }
        }
        return new Series(from, net, available);
    }

    /** Kunlik oʻrtacha [from, to] oraligʻida (ikkala chegara ham kiradi), faqat dori bor kunlar; manfiy boʻlsa 0. */
    static BigDecimal dailyAverage(Series s, LocalDate from, LocalDate to) {
        int a = Math.max(0, s.index(from));
        int b = Math.min(s.length() - 1, s.index(to));
        long sum = 0;
        int days = 0;
        for (int i = a; i <= b; i++) {
            if (s.available()[i]) {
                sum += s.net()[i];
                days++;
            }
        }
        if (days == 0 || sum <= 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP);
    }

    /** Dori boʻlmagan kunlar soni [from, to] oraligʻida. */
    static int unavailableDays(Series s, LocalDate from, LocalDate to) {
        int a = Math.max(0, s.index(from));
        int b = Math.min(s.length() - 1, s.index(to));
        int n = 0;
        for (int i = a; i <= b; i++) {
            if (!s.available()[i]) {
                n++;
            }
        }
        return n;
    }

    static int sum(Series s, LocalDate from, LocalDate to) {
        int a = Math.max(0, s.index(from));
        int b = Math.min(s.length() - 1, s.index(to));
        int sum = 0;
        for (int i = a; i <= b; i++) {
            sum += s.net()[i];
        }
        return sum;
    }

    static int times(BigDecimal daily, int days) {
        return daily.multiply(BigDecimal.valueOf(days)).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Trend, %: oxirgi qism kunlik oʻrtachasi oldingi qismga nisbatan; oldingisi 0 boʻlsa — null. */
    static Integer trendPercent(BigDecimal before, BigDecimal recent) {
        if (before.signum() == 0) {
            return null;
        }
        return recent.subtract(before).multiply(BigDecimal.valueOf(100)).divide(before, 0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Necha kunga yetadi: (ishlatsa boʻladigan + yoʻlda) / kunlik, pastga yaxlitlab; sotuv yoʻq boʻlsa — null. */
    static Integer coverDays(BigDecimal daily, int usable, int inTransit) {
        if (daily.signum() <= 0) {
            return null;
        }
        int stock = Math.max(0, usable) + Math.max(0, inTransit);
        return BigDecimal.valueOf(stock).divide(daily, 0, RoundingMode.FLOOR).intValueExact();
    }

    static Level level(Integer coverDays) {
        if (coverDays == null) {
            return Level.NONE;
        }
        if (coverDays < RED_BELOW) {
            return Level.RED;
        }
        return coverDays <= YELLOW_MAX ? Level.YELLOW : Level.GREEN;
    }

    /**
     * Tavsiya = kunlik × (yetkazish muddati + zaxira kunlari) − (ishlatsa boʻladigan + yoʻlda), qutiga yuqoriga yaxlitlab; ≤ 0 — kerak
     * emas, ortiqcha = −farq.
     */
    static Recommendation recommend(BigDecimal daily, int leadDays, int reserveDays, int usable, int inTransit, Integer boxQty) {
        int need = daily.multiply(BigDecimal.valueOf((long) leadDays + reserveDays)).setScale(0, RoundingMode.CEILING).intValueExact();
        int have = Math.max(0, usable) + Math.max(0, inTransit);
        int diff = need - have;
        if (diff <= 0) {
            return new Recommendation(need, usable, inTransit, 0, null, -diff);
        }
        if (boxQty != null && boxQty > 1) {
            int boxes = (diff + boxQty - 1) / boxQty;
            return new Recommendation(need, usable, inTransit, boxes * boxQty, boxes, 0);
        }
        return new Recommendation(need, usable, inTransit, diff, null, 0);
    }

    record NextOrder(java.time.LocalDate date, int qty, Integer boxes) {}

    /**
     * T9-2 «Hozir shart emas · DD.MM da N quti»: ortiqcha zaxira (surplus) kunlik sotuv bilan tugaydigan kun — buyurtma sanasi; oʻsha kuni
     * zaxira kunlari uchun kerak boʻladigan miqdor (qutiga yuqoriga yaxlitlab). Sotuv yoʻq boʻlsa — null.
     */
    static NextOrder nextOrder(BigDecimal daily, int surplus, int reserveDays, Integer boxQty, java.time.LocalDate today) {
        if (daily.signum() <= 0) {
            return null;
        }
        int days = BigDecimal.valueOf(Math.max(0, surplus)).divide(daily, 0, RoundingMode.FLOOR).intValueExact();
        int qty = daily.multiply(BigDecimal.valueOf(Math.max(1, reserveDays))).setScale(0, RoundingMode.CEILING).intValueExact();
        if (boxQty != null && boxQty > 1) {
            int boxes = (qty + boxQty - 1) / boxQty;
            return new NextOrder(today.plusDays(days), boxes * boxQty, boxes);
        }
        return new NextOrder(today.plusDays(days), qty, null);
    }
}
