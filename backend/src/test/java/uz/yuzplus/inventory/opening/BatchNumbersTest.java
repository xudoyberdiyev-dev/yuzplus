package uz.yuzplus.inventory.opening;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Partiya raqami kaliti: koʻzga bir xil koʻrinadigan raqamlar bitta kalitga tushadi (BQ takror himoyasi). */
class BatchNumbersTest {

    @Test
    void lookalikesShareOneKey() {
        String key = BatchNumbers.batchKey("AB-123");
        assertThat(key).isEqualTo("AB-123");
        for (String s : new String[] {"AB-123\u00A0", "\u00A0AB-123", "AB\u200B-123", "\uFEFFAB-123", "AB\u2007-\u202F123", "AB -123",
                "\u0410\u0412-123", "\u0430\u0432-123", "AB\u2013123", "AB\u2014123", "AB\u2212123", "ab-123", "\uFF21\uFF22-123",
                "AB\t-123", "AB\u3000-123"}) {
            assertThat(BatchNumbers.batchKey(s)).as(s).isEqualTo(key);
        }
    }

    @Test
    void cyrillicLookalikesMappedToLatin() {
        assertThat(BatchNumbers.batchKey("\u0421\u0415\u041D\u041A\u041C\u041E\u0420\u0422\u0425")).isEqualTo("CEHKMOPTX");
    }

    @Test
    void leadingZerosAndRealDifferencesKept() {
        assertThat(BatchNumbers.batchKey("007")).isEqualTo("007");
        assertThat(BatchNumbers.batchKey("AB-0123")).isNotEqualTo(BatchNumbers.batchKey("AB-123"));
        assertThat(BatchNumbers.batchKey("AB-124")).isNotEqualTo(BatchNumbers.batchKey("AB-123"));
        assertThat(BatchNumbers.batchKey(null)).isEmpty();
        assertThat(BatchNumbers.batchKey("\u200B\u00A0")).isEmpty();
    }

    @Test
    void greekAndOtherLookalikesFolded() {
        assertThat(BatchNumbers.batchKey("\u0391\u0392-123")).isEqualTo("AB-123");
        assertThat(BatchNumbers.batchKey("\u03B1\u03B2-123")).isEqualTo("AB-123");
        assertThat(BatchNumbers.batchKey("A\u00ADB\u2060-\u180E123")).isEqualTo("AB-123");
        assertThat(BatchNumbers.batchKey("AB\u2011123")).isEqualTo("AB-123");
        assertThat(BatchNumbers.batchKey("AB-\uFF11\uFF12\uFF13")).isEqualTo("AB-123");
        assertThat(BatchNumbers.batchKey("\u04AE\u0423\u0408\u0405\u0406\u04C0\u051A\u051C")).isEqualTo("YYJSIIQW");
    }

    /** Oq roʻyxat: kanonik shaklda faqat A–Z 0–9 . / _ - (boshi va oxiri — harf/raqam), 60 belgigacha. */
    @Test
    void canonicalIsWhitelistOnly() {
        assertThat(BatchNumbers.canonical("\u0430\u0432-12/3.x_y")).contains("AB-12/3.X_Y");
        assertThat(BatchNumbers.canonical(" \u00A0ab-123\u200B ")).contains("AB-123");
        assertThat(BatchNumbers.canonical("X".repeat(60))).isPresent();
        for (String s : new String[] {"A\u0301B-123", "\u0411-123", "\u0531B-123", "AB\u0007-123", "AB-123\uFE0F", "-AB-123", "AB-123-",
                "AB\u2044123", "AB#123", "AB\u00E9", "\u4E00", "X".repeat(61), "", "\u200B", null}) {
            assertThat(BatchNumbers.canonical(s)).as(String.valueOf(s)).isEmpty();
        }
    }

    /** Ikki xil kanonik shakl — koʻzga ham farqli: kanonik shakl faqat ASCII. */
    @Test
    void canonicalFormsAreAscii() {
        for (String s : new String[] {"\u0410\u0412-123", "\u0391\u0392-1", "q-1\u2011b", "\uFF21-1"}) {
            assertThat(BatchNumbers.canonical(s).orElseThrow()).as(s).matches("[A-Z0-9./_-]+");
        }
    }

    /** Bonus: omborda «<seriya>-B»; «X» va «X-B» (bonus) — bitta partiya; bonus emas «X-B» — bonus partiya nomi bilan bir xil kalit. */
    @Test
    void bonusSuffixKeys() {
        assertThat(BatchNumbers.effectiveKey("X-1", true)).isEqualTo("X-1-B");
        assertThat(BatchNumbers.effectiveKey("x-1\u2011b", true)).isEqualTo("X-1-B");
        assertThat(BatchNumbers.effectiveKey("X-1-B", false)).isEqualTo("X-1-B");
        assertThat(BatchNumbers.effectiveKey("X-1", false)).isEqualTo("X-1");
        assertThat(BatchNumbers.seriesKey("X-1-B", true)).isEqualTo("X-1");
        assertThat(BatchNumbers.seriesKey("X-1", true)).isEqualTo("X-1");
        assertThat(BatchNumbers.seriesKey("X-1-B", false)).isEqualTo("X-1-B");
    }

    @Test
    void problemRules() {
        assertThat(BatchNumbers.problem("X-1", false)).isNull();
        assertThat(BatchNumbers.problem("X-1", true)).isNull();
        assertThat(BatchNumbers.problem("X-1-B", true)).isNull();
        assertThat(BatchNumbers.problem("XB", false)).isNull();
        assertThat(BatchNumbers.problem("X-1-B", false)).contains("bonus");
        assertThat(BatchNumbers.problem("x-1-b", false)).contains("bonus");
        assertThat(BatchNumbers.problem("X-1-B-B", true)).contains("bir martadan");
        assertThat(BatchNumbers.problem("B", true)).isNull();
        assertThat(BatchNumbers.problem("\u200B", false)).contains("kiritilmagan");
        assertThat(BatchNumbers.problem("\u0411-1", false)).contains("lotin");
    }
}
