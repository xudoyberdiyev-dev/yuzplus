package uz.yuzplus.reporting.director;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * DH4 · Ombor salomatligi — sof hisob (Spring'siz, birlik testlari bilan): sotilish tezligi guruhi, qoldiq necha kunda tugashi va FEFO
 * bo'yicha partiya muddatigacha qancha sotilishi (o'rtacha kunlik sotuv × muddatgacha qolgan kun; avval muddati yaqin partiya sotiladi).
 */
final class StockMath {

    private StockMath() {}

    public enum Speed {
        /** ≤ 30 kunda tugaydi */
        FAST,
        /** 31–60 kun */
        MEDIUM,
        /** 61+ kun */
        SLOW,
        /** oxirgi 90 kunda sotilmagan */
        DEAD
    }

    public enum Advice {
        /** Ta'minotchiga qaytarish (muddat yaqin yoki deyarli sotilmaydi) */
        RETURN_SUPPLIER,
        /** Boshqa filialga ko'chirish (ko'p qismi sotiladi, qoldig'i oz) */
        TRANSFER,
        /** Aksiya (chegirma) */
        PROMO
    }

    /** Kunlik sotuv (4 kasr): davrdagi sotuv / kunlar. */
    static BigDecimal daily(long sold, int days) {
        return BigDecimal.valueOf(Math.max(0, sold)).divide(BigDecimal.valueOf(days), 4, RoundingMode.HALF_UP);
    }

    /** Qoldiq necha kunda tugaydi (sotuv yo'q — null). */
    static Integer coverDays(long qty, BigDecimal daily) {
        if (daily.signum() <= 0) {
            return null;
        }
        return BigDecimal.valueOf(qty).divide(daily, 0, RoundingMode.HALF_UP).intValue();
    }

    static Speed speed(Integer cover) {
        if (cover == null) {
            return Speed.DEAD;
        }
        return cover <= 30 ? Speed.FAST : cover <= 60 ? Speed.MEDIUM : Speed.SLOW;
    }

    /** Partiya: daysLeft — muddatgacha qolgan kun (≤ 0 — muddati o'tgan). Ro'yxat muddat bo'yicha o'sish tartibida. */
    record Lot(int daysLeft, long qty) {}

    /** FEFO: har partiyadan muddatigacha sotiladigan miqdor (butun, pastga yaxlitlangan). */
    static List<Long> sellable(List<Lot> lots, BigDecimal daily) {
        List<Long> out = new ArrayList<>();
        long before = 0;
        for (Lot l : lots) {
            long capacity = l.daysLeft() <= 0 ? 0 : daily.multiply(BigDecimal.valueOf(l.daysLeft())).setScale(0, RoundingMode.DOWN).longValue();
            long s = Math.max(0, Math.min(l.qty(), capacity - before));
            out.add(s);
            before += s;
        }
        return out;
    }

    static Advice advice(int daysLeft, long qty, long sellable) {
        if (daysLeft <= 45 || sellable * 10 < qty * 3) {
            return Advice.RETURN_SUPPLIER;
        }
        if (sellable * 10 >= qty * 6) {
            return Advice.TRANSFER;
        }
        return Advice.PROMO;
    }
}
