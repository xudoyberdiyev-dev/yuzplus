package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** INT-1: soʻrovlar tezligi — standart 10 / soniya, kalit boʻyicha alohida, muddat bilan (soxta soat bilan). */
class RequestPacerTest {

    private static final class FakeTicker implements RequestPacer.Ticker {
        long now = 1_000_000_000L;
        long slept;

        @Override
        public synchronized long nanos() {
            return now;
        }

        @Override
        public synchronized void sleepNanos(long nanos) {
            slept += nanos;
            now += nanos;
        }
    }

    @Test
    void tenPerSecond() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        for (int i = 0; i < 25; i++) {
            p.acquire("k");
        }
        // birinchisi darhol, keyingi 24 tasi 100 ms dan
        assertThat(t.slept).isEqualTo(2_400_000_000L);
    }

    @Test
    void idleTimeIsNotBanked() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        p.acquire("k");
        t.now += 5_000_000_000L; // 5 soniya boʻsh
        p.acquire("k");
        p.acquire("k");
        assertThat(t.slept).isEqualTo(100_000_000L); // ikkinchisi darhol, uchinchisi 100 ms kutadi
    }

    @Test
    void configurableRate() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(2, t);
        p.acquire("k");
        p.acquire("k");
        assertThat(t.slept).isEqualTo(500_000_000L);
        assertThatThrownBy(() -> new RequestPacer(0, t)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keysArePacedSeparately() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        p.acquire("filial-1");
        p.acquire("filial-2");
        p.acquire("filial-3");
        assertThat(t.slept).isZero(); // har kalitning birinchi soʻrovi darhol
        p.acquire("filial-1");
        assertThat(t.slept).isEqualTo(100_000_000L);
    }

    @Test
    void deadlineRefusesWithoutReservingSlot() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        long deadline = t.now + 250_000_000L; // 250 ms
        assertThat(p.acquire("k", deadline)).isTrue(); // 0 ms
        assertThat(p.acquire("k", deadline)).isTrue(); // 100 ms
        assertThat(p.acquire("k", deadline)).isTrue(); // 200 ms
        assertThat(p.acquire("k", deadline)).isFalse(); // 300 ms > muddat — kutmaydi
        assertThat(t.slept).isEqualTo(200_000_000L);
        // rad etilgan urinish oʻrin band qilmagan: keyingi soʻrov 300 ms da
        assertThat(p.acquire("k", t.now + 1_000_000_000L)).isTrue();
        assertThat(t.slept).isEqualTo(300_000_000L);
    }

    @Test
    void parallelCallersNeverExceedRate() throws Exception {
        RequestPacer p = new RequestPacer(10, RequestPacer.SYSTEM);
        List<Long> times = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                fs.add(pool.submit(() -> {
                    start.await();
                    for (int j = 0; j < 2; j++) {
                        p.acquire("umumiy");
                        times.add(System.nanoTime());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : fs) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        List<Long> sorted = new ArrayList<>(times);
        Collections.sort(sorted);
        assertThat(sorted).hasSize(16);
        // 16 ta soʻrov 10 / s da — birinchisidan oxirgisigacha kamida ~1,5 s (oʻrinlar ketma-ket 100 ms dan)
        assertThat(sorted.get(15) - sorted.get(0)).isGreaterThanOrEqualTo(1_400_000_000L);
    }

    @Test
    void staleKeysAreCleanedUp() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        for (int i = 0; i < RequestPacer.CLEANUP_THRESHOLD + 5; i++) {
            p.acquire("k" + i);
            t.now += 200_000_000L;
        }
        assertThat(t.slept).isZero();
    }

    @Test
    void lanesAreSeparatePerCompanyForSameConnectionId() throws InterruptedException {
        // har kompaniya oʻz sxemasida — ikkala kompaniyaning 1-ulanishi bitta navbatga tushmasligi kerak
        String a = AslCodeChecks.lane(1, 1);
        String b = AslCodeChecks.lane(2, 1);
        assertThat(a).isNotEqualTo(b);
        assertThat(AslCodeChecks.lane(1, 1)).isEqualTo(a);
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        p.acquire(a);
        p.acquire(b);
        assertThat(t.slept).isZero(); // turli navbat — ikkinchisi kutmaydi
        p.acquire(a);
        assertThat(t.slept).isEqualTo(100_000_000L); // bir navbat — kutadi
    }
}
