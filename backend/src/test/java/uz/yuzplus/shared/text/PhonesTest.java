package uz.yuzplus.shared.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.error.YuzplusException;

/** V1T-1: telefon E.164, +998 — aynan 9 raqam, chet el kodlari, eski qiymat oʻzgarmasa tekshirilmaydi. */
class PhonesTest {

    @Test
    void normalizesUzbekNumbers() {
        assertThat(Phones.normalize("+998 90 123 45 67")).isEqualTo("+998901234567");
        assertThat(Phones.normalize("901234567")).isEqualTo("+998901234567");
        assertThat(Phones.normalize("998 (71) 200-00-00")).isEqualTo("+998712000000");
        assertThat(Phones.normalize("  ")).isNull();
        assertThat(Phones.normalize(null)).isNull();
    }

    @Test
    void foreignCodes() {
        assertThat(Phones.normalize("+7 916 123 45 67")).isEqualTo("+79161234567");
        assertThat(Phones.normalize("0049 30 123456")).isEqualTo("+4930123456");
    }

    @Test
    void rejectsWrongLength() {
        for (String bad : new String[] {"+99890123456", "+9989012345678", "90123", "+7 12", "abc", "+998 90 123 45 67 ichki"}) {
            assertThatThrownBy(() -> Phones.normalize(bad)).isInstanceOf(YuzplusException.class)
                    .extracting(e -> ((YuzplusException) e).code()).isEqualTo("validation.phone");
        }
    }

    @Test
    void unchangedOldValueIsKept() {
        assertThat(Phones.normalizeChanged("71-200 (ichki 12)", "71-200 (ichki 12)")).isEqualTo("71-200 (ichki 12)");
        assertThat(Phones.normalizeChanged("+998 90 123 45 67", null)).isEqualTo("+998901234567");
        assertThat(Phones.normalizeChanged("", "71-200")).isNull();
        assertThatThrownBy(() -> Phones.normalizeChanged("71-201", "71-200")).isInstanceOf(YuzplusException.class);
    }

    @Test
    void keyComparesOldAndNewFormats() {
        assertThat(Phones.key("+998 90 123 45 67")).isEqualTo(Phones.key("+998901234567"));
        assertThat(Phones.key("901234567")).isEqualTo("998901234567");
        assertThat(Phones.key(null)).isEmpty();
    }
}
