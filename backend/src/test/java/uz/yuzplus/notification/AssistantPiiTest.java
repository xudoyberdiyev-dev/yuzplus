package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** YAI: savoldagi STIR, telefon, karta, JShShIR, summa, e-pochta va hujjat raqami AI’ga yuborishdan oldin yashiriladi. */
class AssistantPiiTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "STIR 301234567 boʻyicha mijoz | STIR [STIR] boʻyicha mijoz",
        "+998 90 123-45-67 ga qoʻngʻiroq | [telefon] ga qoʻngʻiroq",
        "tel: 90 123 45 67 | tel: [telefon]",
        "(90) 123-45-67 dan | [telefon] dan",
        "998901234567 raqami | [telefon] raqami",
        "karta 8600 1234 5678 9012 orqali | karta [karta] orqali",
        "karta 8600-1234-5678-9012 | karta [karta]",
        "JShShIR 31234567890123 | JShShIR [JShShIR]",
        "1 250 000,00 soʻm qaytmadi | [son] soʻm qaytmadi",
        "125000 soʻm | [son] soʻm",
        "BY-TSH-000355 buyurtmani | [hujjat] buyurtmani",
        "info@shifo.uz ga | [email] ga",
    })
    void masks(String in, String out) {
        assertThat(AssistantPii.mask(in)).isEqualTo(out);
    }

    @Test
    void keepsSmallNumbersAndDates() {
        String s = "2-qator 50 dona, 2026 yil 17.12.2026 dagi 5 000 soʻm";
        assertThat(AssistantPii.mask(s)).isEqualTo(s);
    }

    @Test
    void masksEveryOccurrenceAndEmpty() {
        assertThat(AssistantPii.mask("301234567 va 302345678")).isEqualTo("[STIR] va [STIR]");
        assertThat(AssistantPii.mask(null)).isEmpty();
        assertThat(AssistantPii.mask("")).isEmpty();
    }
}
