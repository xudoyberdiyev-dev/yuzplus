package uz.yuzplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** Test yordamchisi: noyob kodlar oraliqda, formatda va parallel chaqiruvda ham takrorlanmaydi. */
class UniqueCodesTest {

    @Test
    void eightDigitProductCodesNeverRepeatEvenInParallel() throws Exception {
        Set<Long> seen = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 25_000; i++) {
                        seen.add((long) UniqueCodes.nextInt(10_000_000, 10_000_000 + 89_999_999));
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        assertThat(seen).hasSize(100_000).allSatisfy(v -> assertThat(v).isBetween(10_000_000L, 99_999_998L));
    }

    @Test
    void permutationIsBijectiveSoSmallRangesAreFullyCoveredBeforeAnyRepeat() {
        for (long width : new long[] {1, 2, 9_000, 99_999, 1L << 16}) {
            Set<Long> seen = ConcurrentHashMap.newKeySet();
            for (long i = 0; i < width; i++) {
                seen.add(UniqueCodes.permute(i, width));
            }
            assertThat(seen).hasSize((int) width).allSatisfy(v -> assertThat(v).isBetween(0L, width - 1));
        }
    }

    @Test
    void rangesAndHexKeepTheirFormat() {
        for (int i = 0; i < 1_000; i++) {
            assertThat(UniqueCodes.nextLong(9_800_000L, 9_809_000L)).isBetween(9_800_000L, 9_808_999L);
            assertThat(UniqueCodes.nextInt(100_000, 999_999)).isBetween(100_000, 999_998);
            assertThat(UniqueCodes.hex(4)).matches("[0-9a-f]{4}");
            assertThat(UniqueCodes.hex(8)).matches("[0-9a-f]{8}");
        }
    }
}
