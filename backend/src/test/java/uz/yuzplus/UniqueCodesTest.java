package uz.yuzplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * Test yordamchisi: noyob kodlar oraliqda, formatda va parallel chaqiruvda ham takrorlanmaydi. Katta tsikllar
 * alohida {@link UniqueCodes.Source} nusxasida — boshqa testlar ishlatadigan umumiy hisoblagichlar sarflanmaydi.
 */
class UniqueCodesTest {

    @Test
    void eightDigitProductCodesNeverRepeatEvenInParallel() throws Exception {
        UniqueCodes.Source src = new UniqueCodes.Source(0x5EED_0001L);
        Set<Long> seen = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 25_000; i++) {
                        seen.add(src.nextLong(10_000_000, 10_000_000 + 89_999_999));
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
    void narrowRangeIsFullyCoveredInParallelBeforeAnyRepeat() throws Exception {
        UniqueCodes.Source src = new UniqueCodes.Source(0x5EED_0002L);
        Set<Long> seen = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 2_250; i++) {
                        seen.add(src.nextLong(1_000, 10_000));
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        assertThat(seen).hasSize(9_000).allSatisfy(v -> assertThat(v).isBetween(1_000L, 9_999L));
    }

    /** Har kenglik alohida: bir oraliqda koʻp chaqiruv boshqa tor oraliqning takrorlanmasligini buzmaydi. */
    @Test
    void manyCallsOnOneWidthDoNotBreakUniquenessOfAnotherNarrowWidth() {
        UniqueCodes.Source src = new UniqueCodes.Source(0x5EED_0003L);
        Set<Long> docNumbers = new HashSet<>();
        Set<Long> plates = new HashSet<>();
        Set<String> hex4 = new HashSet<>();
        for (int i = 0; i < 4_500; i++) {
            docNumbers.add(src.nextLong(1_000, 10_000));
        }
        for (int i = 0; i < 450; i++) {
            plates.add(src.nextLong(100, 999));
        }
        for (int i = 0; i < 200_000; i++) { // boshqa kenglik — avval umumiy hisoblagichni ~3 marta aylantirardi
            src.nextLong(10_000_000, 99_999_999);
            src.hex(8);
        }
        for (int i = 0; i < 4_500; i++) {
            docNumbers.add(src.nextLong(1_000, 10_000));
        }
        for (int i = 0; i < 449; i++) {
            plates.add(src.nextLong(100, 999));
        }
        for (int i = 0; i < 65_536; i++) {
            hex4.add(src.hex(4));
        }
        assertThat(docNumbers).hasSize(9_000);
        assertThat(plates).hasSize(899);
        assertThat(hex4).hasSize(65_536);
    }

    @Test
    void sameWidthDifferentOriginSharesCounterAndSeedsDifferPerWidth() {
        UniqueCodes.Source src = new UniqueCodes.Source(0x5EED_0004L);
        Set<Long> offsets = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            offsets.add(src.nextLong(0, 100) % 100);
            offsets.add(src.nextLong(500, 600) % 100);
        }
        assertThat(offsets).hasSize(20);
        assertThat(UniqueCodes.offset(1L, 1_000_000L)).isNotEqualTo(UniqueCodes.offset(1L, 1_000_001L));
    }

    @Test
    void permutationIsBijectiveSoSmallRangesAreFullyCoveredBeforeAnyRepeat() {
        for (long width : new long[] {1, 2, 899, 9_000, 99_999, 1L << 16, 26L * 26 * 26 * 26}) {
            Set<Long> seen = new HashSet<>();
            for (long i = 0; i < width; i++) {
                seen.add(UniqueCodes.permute(i, width));
            }
            assertThat(seen).hasSize((int) width).allSatisfy(v -> assertThat(v).isBetween(0L, width - 1));
        }
    }

    @Test
    void lettersCoverTheWholeAlphabetRangeAndKeepFormat() {
        UniqueCodes.Source src = new UniqueCodes.Source(0x5EED_0005L);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 26 * 26 * 26; i++) {
            String s = src.letters(3);
            assertThat(s).matches("[A-Z]{3}");
            seen.add(s);
        }
        assertThat(seen).hasSize(17_576);
    }

    @Test
    void rangesAndHexKeepTheirFormat() {
        for (int i = 0; i < 100; i++) {
            assertThat(UniqueCodes.nextLong(9_800_000L, 9_809_000L)).isBetween(9_800_000L, 9_808_999L);
            assertThat(UniqueCodes.nextInt(100_000, 999_999)).isBetween(100_000, 999_998);
            assertThat(UniqueCodes.hex(4)).matches("[0-9a-f]{4}");
            assertThat(UniqueCodes.hex(8)).matches("[0-9a-f]{8}");
            assertThat(UniqueCodes.letters(4)).matches("[A-Z]{4}");
        }
    }
}
