package uz.yuzplus.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class BatchKeysTest {

    @Test
    void writtenKeepsSpellingAndKey() {
        assertThat(BatchKeys.written(" \u0430\u0432\u2013 7\u200B ")).contains("\u0430\u0432- 7");
        assertThat(BatchKeys.written("\u2116  5*")).contains("\u2116 5*");
        for (String s : List.of(" x\u00A0\u2014 1", "\uFF21\uFF22-1", "\u2116 5", "ab\u00AD9")) {
            assertThat(BatchKeys.key(BatchKeys.written(s).orElseThrow())).isEqualTo(BatchKeys.key(s));
        }
        for (String bad : new String[] {null, "", " ", "\u200B\u00A0", "\uFE0F", "A\u202EB", "A\u0000B", "A\u001DB", "A\uD800"}) {
            assertThat(BatchKeys.written(bad)).as(String.valueOf(bad)).isEmpty();
        }
    }

    @Test
    void bonusSuffixIsFoundInAnySpelling() {
        assertThat(BatchKeys.withoutBonusSuffix("AB 1-B")).isEqualTo("AB 1");
        assertThat(BatchKeys.withoutBonusSuffix("ab 1 \u2013 \u0432")).isEqualTo("ab 1");
        assertThat(BatchKeys.withoutBonusSuffix("AB-12")).isEqualTo("AB-12");
        assertThat(BatchKeys.withoutBonusSuffix("-B")).isEqualTo("-B");
        assertThat(BatchKeys.bonusKey("x-\u0432")).isEqualTo("X-B").isEqualTo(BatchKeys.bonusKey("X"));
    }

    /** JVM tili (turkcha i → İ) kalitni oʻzgartirmaydi. */
    @Test
    void keyDoesNotDependOnJvmLocale() {
        Locale old = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            assertThat(BatchKeys.key("lib-1i")).isEqualTo("LIB-1I");
        } finally {
            Locale.setDefault(old);
        }
    }
}
