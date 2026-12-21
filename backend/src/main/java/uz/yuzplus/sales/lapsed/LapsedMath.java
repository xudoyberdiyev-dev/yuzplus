package uz.yuzplus.sales.lapsed;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * TK-1 «Odatda oladi, lekin bu hafta olmadi» — sof hisob (Spring’siz, birlik testlari bilan).
 *
 * <p>Odatiy oraliq — oxirgi {@link #LOOKBACK_DAYS} kundagi buyurtma kunlari orasidagi kunlarning medianasi (kamida
 * {@link #MIN_ORDER_DAYS} xil kun). Oraliq {@link #MAX_INTERVAL} kundan uzun boʻlsa — mijoz tartibsiz oladi, roʻyxatga kirmaydi.
 * Kechikish: oxirgi buyurtmadan beri {@code oraliq + zaxira} kundan koʻp oʻtgan; zaxira = max(2, ⌈oraliq / 2⌉)
 * (har 7 kunda → 12-kundan, har 5 kunda → 9-kundan, har 10 kunda → 16-kundan).
 */
final class LapsedMath {

    static final int LOOKBACK_DAYS = 180;
    static final int MIN_ORDER_DAYS = 3;
    static final int MAX_INTERVAL = 45;

    /** Qoʻngʻiroq natijasi. */
    enum Outcome {
        /** Gaplashdi — keyingi qoʻngʻiroq odatiy oraliqdan keyin (shu orada buyurtma bermasa). */
        REACHED,
        /** Javob bermadi — ertaga yana roʻyxatda. */
        NO_ANSWER
    }

    record Rhythm(int intervalDays, LocalDate lastOrder, int daysSince, int overdueDays) {}

    private LapsedMath() {}

    /** Zaxira kunlar: max(2, ⌈oraliq / 2⌉). */
    static int grace(int interval) {
        return Math.max(2, (interval + 1) / 2);
    }

    /** Mediana (juft sonda — ikki oʻrtadagining yuqoriga yaxlitlangan oʻrtachasi). Boʻsh roʻyxat — 0. */
    static int median(List<Integer> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Integer> s = new ArrayList<>(values);
        s.sort(null);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2) + 1) / 2;
    }

    /**
     * Mijoz kechikkanmi. {@code days} — buyurtma kunlari (istalgan tartibda, takrorlar mumkin); bugungi kundan keyingilar
     * hisobga olinmaydi.
     */
    static Optional<Rhythm> lapsed(List<LocalDate> days, LocalDate today) {
        List<LocalDate> d = days.stream().filter(x -> !x.isAfter(today)).distinct().sorted().toList();
        if (d.size() < MIN_ORDER_DAYS) {
            return Optional.empty();
        }
        List<Integer> gaps = new ArrayList<>();
        for (int i = 1; i < d.size(); i++) {
            gaps.add((int) ChronoUnit.DAYS.between(d.get(i - 1), d.get(i)));
        }
        int interval = Math.max(1, median(gaps));
        if (interval > MAX_INTERVAL) {
            return Optional.empty();
        }
        LocalDate last = d.get(d.size() - 1);
        int since = (int) ChronoUnit.DAYS.between(last, today);
        if (since <= interval + grace(interval)) {
            return Optional.empty();
        }
        return Optional.of(new Rhythm(interval, last, since, since - interval));
    }

    /**
     * Bugun qoʻngʻiroq qilish kerakmi (oxirgi belgiga qarab). Belgi oxirgi buyurtmadan oldin boʻlsa — hisobga olinmaydi.
     * Javob bermadi — ertasiga yana; gaplashdi — oraliq oʻtgach yana (shu orada buyurtma boʻlmasa).
     */
    static boolean due(LocalDate callDay, Outcome outcome, LocalDate lastOrder, int interval, LocalDate today) {
        if (callDay == null || callDay.isBefore(lastOrder)) {
            return true;
        }
        return switch (outcome) {
            case NO_ANSWER -> callDay.isBefore(today);
            case REACHED -> !callDay.plusDays(interval).isAfter(today);
        };
    }
}
