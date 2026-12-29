package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Kontekstsiz xato yozuvlari chegarasi: daqiqada koʻpi bilan N ta, bir xil takror — bitta, ogohlantirish — bir marta. */
class ContextlessErrorLimitTest {

    @Test
    void capsPerMinuteAndReportsDroppedOnce() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(3);
        long t = 1_000_000;
        assertThat(limit.admit("GET", "/a", "E", t).record()).isTrue();
        assertThat(limit.admit("GET", "/b", "E", t + 1).record()).isTrue();
        assertThat(limit.admit("GET", "/c", "E", t + 2).record()).isTrue();
        ContextlessErrorLimit.Decision first = limit.admit("GET", "/d", "E", t + 3);
        assertThat(first.record()).isFalse();
        assertThat(first.firstDrop()).isTrue();
        ContextlessErrorLimit.Decision second = limit.admit("GET", "/e", "E", t + 4);
        assertThat(second.record()).isFalse();
        assertThat(second.firstDrop()).as("ogohlantirish oynada bir marta").isFalse();

        ContextlessErrorLimit.Decision next = limit.admit("GET", "/d", "E", t + ContextlessErrorLimit.WINDOW_MILLIS);
        assertThat(next.record()).as("yangi daqiqa — yana yoziladi").isTrue();
        assertThat(next.droppedBefore()).isEqualTo(2);
        assertThat(limit.admit("GET", "/f", "E", t + ContextlessErrorLimit.WINDOW_MILLIS + 1).droppedBefore()).isZero();
    }

    @Test
    void sameKeyIsMergedWithinWindow() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(30);
        long t = 5_000;
        assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t).record()).isTrue();
        for (int i = 1; i <= 100; i++) {
            assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t + i).record()).isFalse();
        }
        assertThat(limit.admit("GET", "/api/x/{id}", "java.lang.IllegalStateException", t + 200).record()).as("boshqa metod").isTrue();
        assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.NullPointerException", t + 201).record()).as("boshqa istisno").isTrue();
        assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t + ContextlessErrorLimit.WINDOW_MILLIS).record())
                .as("keyingi daqiqada yana bitta").isTrue();
    }

    @Test
    void clockGoingBackStartsNewWindow() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(1);
        assertThat(limit.admit("GET", "/a", "E", 100_000).record()).isTrue();
        assertThat(limit.admit("GET", "/b", "E", 100_001).record()).isFalse();
        assertThat(limit.admit("GET", "/b", "E", 50_000).record()).isTrue();
    }

    @Test
    void resetClearsWindow() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(1);
        assertThat(limit.admit("GET", "/a", "E", 1).record()).isTrue();
        assertThat(limit.admit("GET", "/a", "E", 2).record()).isFalse();
        limit.reset();
        assertThat(limit.admit("GET", "/a", "E", 3).record()).isTrue();
    }
}
