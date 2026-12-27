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
    void cleanKeepsVisibleNumber() {
        assertThat(BatchNumbers.clean("\u00A0X\u200B-9\u202F")).isEqualTo("X-9");
        assertThat(BatchNumbers.clean("  AB 12  ")).isEqualTo("AB 12");
        assertThat(BatchNumbers.clean("\u0410\u0412-123")).isEqualTo("\u0410\u0412-123");
        assertThat(BatchNumbers.clean(null)).isEmpty();
    }
}
