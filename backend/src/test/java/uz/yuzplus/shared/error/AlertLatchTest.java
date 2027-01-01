package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** MON-2: bitta muammo — bitta xabar va bitta «tuzaldi» xabari; takrorlanmaydi. */
class AlertLatchTest {

    @Test
    void oneMessagePerProblemAndOneRecovery() {
        AlertLatch latch = new AlertLatch();
        assertThat(latch.update("e", false, "bad", "ok")).isEmpty();
        assertThat(latch.update("e", true, "bad", "ok")).contains("bad");
        assertThat(latch.update("e", true, "bad", "ok")).isEmpty();
        assertThat(latch.isActive("e")).isTrue();
        assertThat(latch.update("db", true, "db", "dbok")).contains("db");
        assertThat(latch.update("e", false, "bad", "ok")).contains("ok");
        assertThat(latch.update("e", false, "bad", "ok")).isEmpty();
        assertThat(latch.isActive("db")).isTrue();
        assertThat(latch.update("e", true, "bad2", "ok")).contains("bad2");
    }

    private static final long H = 3_600_000;

    /** Yoqilib-oʻchib turish: 🟠/toza/🟠/toza — bitta 🟠, «tuzaldi» faqat 2 ta ketma-ket toza tekshiruvdan keyin. */
    @Test
    void flappingSendsOneAlert() {
        AlertLatch latch = new AlertLatch();
        long t = 10 * H;
        assertThat(latch.updateDebounced("a", true, "bad", "ok", 2, 6 * H, t)).contains("bad");
        assertThat(latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + 1)).isEmpty();
        assertThat(latch.updateDebounced("a", true, "bad", "ok", 2, 6 * H, t + 2)).isEmpty();
        assertThat(latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + 3)).isEmpty();
        assertThat(latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + 4)).contains("ok");
        assertThat(latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + 5)).isEmpty();
    }

    /** Tuzalgandan keyin 6 soat ichida qaytsa — jim (va uning «tuzaldi» si ham yoʻq); 6 soatdan keyin — yana xabar. */
    @Test
    void cooldownSuppressesRepeatAlert() {
        AlertLatch latch = new AlertLatch();
        long t = 10 * H;
        assertThat(latch.updateDebounced("a", true, "bad", "ok", 2, 6 * H, t)).contains("bad");
        latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + 1);
        assertThat(latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + 2)).contains("ok");
        assertThat(latch.updateDebounced("a", true, "bad", "ok", 2, 6 * H, t + H)).isEmpty();
        latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + H + 1);
        assertThat(latch.updateDebounced("a", false, "bad", "ok", 2, 6 * H, t + H + 2)).isEmpty();
        assertThat(latch.updateDebounced("a", true, "bad", "ok", 2, 6 * H, t + 7 * H)).contains("bad");
    }
}
