package uz.yuzplus.sales.lapsed;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import uz.yuzplus.sales.lapsed.LapsedMath.Outcome;

/** TK-1: odatiy oraliq (mediana), zaxira kunlar, kechikish va qoʻngʻiroq belgisidan keyin qayta chiqish. */
class LapsedMathTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);

    /** Har {@code every} kunda {@code n} ta buyurtma, oxirgisi {@code lastAgo} kun oldin. */
    private static List<LocalDate> every(int every, int n, int lastAgo) {
        List<LocalDate> d = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            d.add(TODAY.minusDays(lastAgo + (long) i * every));
        }
        return d;
    }

    @Test
    void medianAndGrace() {
        assertThat(LapsedMath.median(List.of())).isZero();
        assertThat(LapsedMath.median(List.of(9, 3, 7))).isEqualTo(7);
        assertThat(LapsedMath.median(List.of(4, 7))).isEqualTo(6);
        assertThat(LapsedMath.median(List.of(7, 7, 30, 6))).isEqualTo(7);
        assertThat(LapsedMath.grace(1)).isEqualTo(2);
        assertThat(LapsedMath.grace(4)).isEqualTo(2);
        assertThat(LapsedMath.grace(5)).isEqualTo(3);
        assertThat(LapsedMath.grace(7)).isEqualTo(4);
        assertThat(LapsedMath.grace(10)).isEqualTo(5);
    }

    @Test
    void designExamples() {
        // «odatda har 7 kunda · oxirgisi 12 kun oldin» — 11 kungacha kutiladi, 12-kundan roʻyxatda
        assertThat(LapsedMath.lapsed(every(7, 6, 11), TODAY)).isEmpty();
        var r = LapsedMath.lapsed(every(7, 6, 12), TODAY).orElseThrow();
        assertThat(r.intervalDays()).isEqualTo(7);
        assertThat(r.daysSince()).isEqualTo(12);
        assertThat(r.overdueDays()).isEqualTo(5);
        assertThat(r.lastOrder()).isEqualTo(TODAY.minusDays(12));
        assertThat(LapsedMath.lapsed(every(5, 5, 8), TODAY)).isEmpty();
        assertThat(LapsedMath.lapsed(every(5, 5, 9), TODAY)).isPresent();
        assertThat(LapsedMath.lapsed(every(10, 4, 15), TODAY)).isEmpty();
        assertThat(LapsedMath.lapsed(every(10, 4, 16), TODAY)).isPresent();
    }

    @Test
    void needsThreeDistinctDaysAndRegularRhythm() {
        // bir kunda ikki buyurtma — bitta kun
        List<LocalDate> twoDays = List.of(TODAY.minusDays(40), TODAY.minusDays(40), TODAY.minusDays(30));
        assertThat(LapsedMath.lapsed(twoDays, TODAY)).isEmpty();
        // tartibsiz (oraliq > 45 kun) — roʻyxatga kirmaydi
        assertThat(LapsedMath.lapsed(every(50, 3, 120), TODAY)).isEmpty();
        assertThat(LapsedMath.lapsed(every(45, 3, 80), TODAY)).isPresent();
        // bir kunda bir necha marta (oraliq 0) — kamida 1 kun deb olinadi
        assertThat(LapsedMath.lapsed(every(1, 5, 4), TODAY).orElseThrow().intervalDays()).isEqualTo(1);
        // kelajakdagi sana hisobga olinmaydi; tartib ahamiyatsiz
        List<LocalDate> mixed = new ArrayList<>(every(7, 4, 20));
        mixed.add(TODAY.plusDays(3));
        java.util.Collections.reverse(mixed);
        assertThat(LapsedMath.lapsed(mixed, TODAY).orElseThrow().daysSince()).isEqualTo(20);
        // bitta uzun tanaffus medianani buzmaydi
        List<LocalDate> gap = new ArrayList<>(every(7, 5, 13));
        gap.add(TODAY.minusDays(13 + 4 * 7 + 60));
        assertThat(LapsedMath.lapsed(gap, TODAY).orElseThrow().intervalDays()).isEqualTo(7);
    }

    @Test
    void dueAfterCallMarks() {
        LocalDate last = TODAY.minusDays(12);
        assertThat(LapsedMath.due(null, null, last, 7, TODAY)).isTrue();
        // belgi oxirgi buyurtmadan oldin — eskirgan
        assertThat(LapsedMath.due(last.minusDays(1), Outcome.REACHED, last, 7, TODAY)).isTrue();
        // javob bermadi: bugun — yoʻq, ertasiga — yana
        assertThat(LapsedMath.due(TODAY, Outcome.NO_ANSWER, last, 7, TODAY)).isFalse();
        assertThat(LapsedMath.due(TODAY.minusDays(1), Outcome.NO_ANSWER, last, 7, TODAY)).isTrue();
        // gaplashdi: odatiy oraliq oʻtguncha yoʻq
        assertThat(LapsedMath.due(TODAY, Outcome.REACHED, last, 7, TODAY)).isFalse();
        assertThat(LapsedMath.due(TODAY.minusDays(6), Outcome.REACHED, last, 7, TODAY)).isFalse();
        assertThat(LapsedMath.due(TODAY.minusDays(7), Outcome.REACHED, last, 7, TODAY)).isTrue();
    }
}
