package uz.yuzplus.shared.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

class NumberListTest {

    private static String text(String code, String lang, int count) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        List<String> numbers = IntStream.rangeClosed(1, count).mapToObj(i -> "BY-" + i).toList();
        return source.getMessage(code, new Object[] {NumberList.of(numbers)}, Locale.forLanguageTag(lang));
    }

    @Test
    void upToFiveNumbersAreShownInFull() {
        for (String code : List.of("receipt.batchReserved", "opening.batchReserved")) {
            assertThat(text(code, "uz-Latn", 1)).contains("(BY-1)");
            assertThat(text(code, "uz-Latn", 5)).contains("(BY-1, BY-2, BY-3, BY-4, BY-5)");
        }
    }

    @Test
    void longListIsShortenedInEveryLanguage() {
        for (String code : List.of("receipt.batchReserved", "opening.batchReserved")) {
            assertThat(text(code, "uz-Latn", 6)).contains("(BY-1, BY-2, BY-3, BY-4, BY-5 … va yana 1 ta)");
            assertThat(text(code, "uz-Cyrl", 1505)).contains("(BY-1, BY-2, BY-3, BY-4, BY-5 … ва яна 1500 та)");
            assertThat(text(code, "ru", 8)).contains("(BY-1, BY-2, BY-3, BY-4, BY-5 … и ещё 3)");
        }
    }
}
