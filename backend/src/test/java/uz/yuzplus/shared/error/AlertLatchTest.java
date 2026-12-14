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
}
