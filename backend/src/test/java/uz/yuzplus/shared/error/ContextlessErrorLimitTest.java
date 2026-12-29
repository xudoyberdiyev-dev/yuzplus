package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Kontekstsiz xato yozuvlari chegarasi: oynada koʻpi bilan N ta turli kalit + bitta umumiy «ortiqcha» yozuv; takrorlar
 * yangi yozuv emas, mavjud yozuvning urinishlar sonini oshiradi — hech bir urinish yoʻqolmaydi.
 */
class ContextlessErrorLimitTest {

    @Test
    void capsDistinctKeysAndCountsOverflowInOneRow() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(3);
        long t = 1_000_000;
        for (String p : new String[] {"/a", "/b", "/c"}) {
            var d = limit.admit("GET", p, "E", t);
            assertThat(d.insert()).isTrue();
            assertThat(d.overflow()).isFalse();
            limit.bind(d.slot(), p.charAt(1));
        }
        ContextlessErrorLimit.Decision first = limit.admit("GET", "/d", "E", t + 3);
        assertThat(first.insert()).as("ortiqchalar uchun bitta umumiy yozuv").isTrue();
        assertThat(first.overflow()).isTrue();
        assertThat(first.firstDrop()).isTrue();
        assertThat(limit.bind(first.slot(), 99)).isZero();
        ContextlessErrorLimit.Decision second = limit.admit("GET", "/e", "E", t + 4);
        assertThat(second.insert()).isFalse();
        assertThat(second.increment()).as("ortiqcha — umumiy yozuvga qoʻshiladi").isEqualTo(99L);
        assertThat(second.firstDrop()).as("ogohlantirish oynada bir marta").isFalse();
        assertThat(limit.admit("GET", "/a", "E", t + 5).increment()).as("mavjud kalit — oʻz yozuviga").isEqualTo((long) 'a');

        ContextlessErrorLimit.Decision next = limit.admit("GET", "/d", "E", t + ContextlessErrorLimit.WINDOW_MILLIS);
        assertThat(next.insert()).as("yangi daqiqa — yana yoziladi").isTrue();
        assertThat(next.overflow()).isFalse();
    }

    @Test
    void sameKeyIsMergedWithinWindowAndCounted() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(30);
        long t = 5_000;
        var d = limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t);
        assertThat(d.insert()).isTrue();
        // yozuv id si hali maʼlum emas — takrorlar kutadi
        for (int i = 1; i <= 4; i++) {
            var r = limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t + i);
            assertThat(r.insert()).isFalse();
            assertThat(r.increment()).isNull();
        }
        assertThat(limit.bind(d.slot(), 7)).as("kutgan takrorlar").isEqualTo(4);
        for (int i = 5; i <= 100; i++) {
            assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t + i).increment()).isEqualTo(7L);
        }
        assertThat(limit.admit("GET", "/api/x/{id}", "java.lang.IllegalStateException", t + 200).insert()).as("boshqa metod").isTrue();
        assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.NullPointerException", t + 201).insert()).as("boshqa istisno").isTrue();
        assertThat(limit.admit("other", "POST", "/api/x/{id}", "java.lang.IllegalStateException", t + 202).insert())
                .as("boshqa jurnal").isTrue();
        assertThat(limit.admit("POST", "/api/x/{id}", "java.lang.IllegalStateException", t + ContextlessErrorLimit.WINDOW_MILLIS).insert())
                .as("keyingi daqiqada yana bitta").isTrue();
    }

    @Test
    void clockGoingBackStartsNewWindow() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(1);
        assertThat(limit.admit("GET", "/a", "E", 100_000).overflow()).isFalse();
        assertThat(limit.admit("GET", "/b", "E", 100_001).overflow()).isTrue();
        var d = limit.admit("GET", "/b", "E", 50_000);
        assertThat(d.insert()).isTrue();
        assertThat(d.overflow()).isFalse();
    }

    @Test
    void resetClearsWindow() {
        ContextlessErrorLimit limit = new ContextlessErrorLimit(1);
        assertThat(limit.admit("GET", "/a", "E", 1).insert()).isTrue();
        assertThat(limit.admit("GET", "/a", "E", 2).insert()).isFalse();
        limit.reset();
        assertThat(limit.admit("GET", "/a", "E", 3).insert()).isTrue();
    }
}
