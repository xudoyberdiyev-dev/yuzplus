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
}
