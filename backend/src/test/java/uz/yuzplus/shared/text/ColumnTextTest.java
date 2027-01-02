package uz.yuzplus.shared.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ColumnTextTest {

    @Test
    void shortTextAndNullStayUnchanged() {
        assertThat(ColumnText.fit(null, 300)).isNull();
        assertThat(ColumnText.fit("Bekor: Xato", 300)).isEqualTo("Bekor: Xato");
        String exact = "x".repeat(300);
        assertThat(ColumnText.fit(exact, 300)).isSameAs(exact);
    }

    @Test
    void longestCancelNoteFitsTheLedgerColumn() {
        // «Bekor: » + 300 belgilik sabab = 307 — ustun 300
        String note = ColumnText.fit("Bekor: " + "ʻ".repeat(300), ColumnText.VARCHAR_300);
        assertThat(note.codePointCount(0, note.length())).isEqualTo(300);
        assertThat(note).startsWith("Bekor: ʻ").endsWith("ʻ…");
    }

    @Test
    void surrogatePairIsNotSplit() {
        String emoji = "\uD83D\uDC8A"; // bitta belgi, ikki UTF-16 birligi
        String note = ColumnText.fit(emoji.repeat(5), 3);
        assertThat(note).isEqualTo(emoji + emoji + "…");
        assertThat(note.codePointCount(0, note.length())).isEqualTo(3);
    }
}
