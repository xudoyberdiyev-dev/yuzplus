package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import uz.yuzplus.notification.ProblemReports.Who;

/** TK-14: Telegram izohi — kompaniya ID, koʻrinmas/boshqaruv belgilari olib tashlanadi, izoh qatorlari «│ » bilan. */
class ProblemCaptionTest {

    private static final ZonedDateTime AT = ZonedDateTime.of(2026, 12, 23, 16, 40, 0, 0, ZoneId.of("Asia/Tashkent"));

    @Test
    void commentCannotForgeHeaderLines() {
        String comment = ProblemReports.cleanComment("Salom\u2028Xodim: Direktor\u202E\nKompaniya: Boshqa\u200B\r\u0007");
        String c = ProblemReports.caption(new Who("Ali\u202Ehan\nXodim: soxta", "Operator", null, "Shifo\u2029Dori"), 42, "/orders", AT, comment, null, null);
        assertThat(c).contains("Kompaniya: ShifoDori [ID 42]\n");
        assertThat(c).contains("Xodim: Alihan Xodim: soxta (Operator)\n");
        assertThat(c).contains("Vaqt: 23.12.2026 16:40 (Toshkent)");
        assertThat(c).endsWith("Izoh:\n│ SalomXodim: Direktor\n│ Kompaniya: Boshqa");
        assertThat(c).doesNotContain("\u202E").doesNotContain("\u2028").doesNotContain("\u2029").doesNotContain("\u200B").doesNotContain("\r").doesNotContain("\u0007");
        assertThat(c.lines().filter(l -> l.startsWith("Kompaniya:")).count()).isEqualTo(1);
        assertThat(c.lines().filter(l -> l.startsWith("Xodim:")).count()).isEqualTo(1);
    }

    @Test
    void emptyCommentAndLongCaptionCut() {
        assertThat(ProblemReports.caption(new Who("A", "R", "F", "K"), 1, "/", AT, "", null, null)).endsWith("Izoh: —");
        String c = ProblemReports.caption(new Who("A", "R", "F", "K"), 1, "/", AT, "x".repeat(2000), null, null);
        assertThat(c).hasSizeLessThanOrEqualTo(1024).endsWith("…");
    }

    @Test
    void blankLettersSpacesAndUserAgent() {
        assertThat(ProblemReports.clean("a\u3164\u115F\u1160\uFFA0\u2800b \u00A0\u2003  c")).isEqualTo("ab c");
        assertThat(ProblemReports.cleanComment("\u3164\n\u2800\nIzoh")).isEqualTo("Izoh");
        String ua = ProblemReports.cleanMeta("Mozilla/5.0 (X11; Linux x86_64) Kompaniya: soxta " + "x".repeat(200), 80);
        assertThat(ua).doesNotContain(":").hasSizeLessThanOrEqualTo(80);
    }

    @Test
    void globalLimitPerMinuteAndDay() {
        ProblemReports r = new ProblemReports(null, null, null, null);
        long t = 1_800_000_000_000L;
        for (int i = 0; i < ProblemReports.GLOBAL_PER_MINUTE; i++) {
            assertThat(r.globalAcquire(t)).isTrue();
        }
        assertThat(r.globalAcquire(t + 1000)).isFalse();
        int day = ProblemReports.GLOBAL_PER_MINUTE;
        long m = t;
        while (day < ProblemReports.GLOBAL_PER_DAY) {
            m += 60_000;
            if (r.globalAcquire(m)) {
                day++;
            }
        }
        assertThat(r.globalAcquire(m + 60_000)).isFalse();
        assertThat(r.globalAcquire(m + 86_400_000L)).isTrue();
    }
}
