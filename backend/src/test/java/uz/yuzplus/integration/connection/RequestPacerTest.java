package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** INT-1: soʻrovlar tezligi — standart 10 / soniya (soxta soat bilan). */
class RequestPacerTest {

    private static final class FakeTicker implements RequestPacer.Ticker {
        long now = 1_000_000_000L;
        long slept;

        @Override
        public long nanos() {
            return now;
        }

        @Override
        public void sleepNanos(long nanos) {
            slept += nanos;
            now += nanos;
        }
    }

    @Test
    void tenPerSecond() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        for (int i = 0; i < 25; i++) {
            p.acquire();
        }
        // birinchisi darhol, keyingi 24 tasi 100 ms dan
        assertThat(t.slept).isEqualTo(2_400_000_000L);
    }

    @Test
    void idleTimeIsNotBanked() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(10, t);
        p.acquire();
        t.now += 5_000_000_000L; // 5 soniya boʻsh
        p.acquire();
        p.acquire();
        assertThat(t.slept).isEqualTo(100_000_000L); // ikkinchisi darhol, uchinchisi 100 ms kutadi
    }

    @Test
    void configurableRate() throws InterruptedException {
        FakeTicker t = new FakeTicker();
        RequestPacer p = new RequestPacer(2, t);
        p.acquire();
        p.acquire();
        assertThat(t.slept).isEqualTo(500_000_000L);
        assertThatThrownBy(() -> new RequestPacer(0, t)).isInstanceOf(IllegalArgumentException.class);
    }
}
