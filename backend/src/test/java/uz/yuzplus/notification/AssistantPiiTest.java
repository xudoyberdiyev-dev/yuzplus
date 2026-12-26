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
        // harfga yopishgan raqamlar
        "STIR301234567 | STIR[STIR]",
        "inn305123456 boʻyicha | inn[STIR] boʻyicha",
        "tel998901234567 | tel[telefon]",
        "karta8600123456789012 | karta[karta]",
        // boshqa ajratgichlar
        "8600.1234.5678.9012 orqali | [karta] orqali",
        "8600/1234/5678/9012 | [karta]",
        "1.250.000 soʻm | [son] soʻm",
        "1.250.000,00 soʻm | [son] soʻm",
        "90/123/45/67 ga | [telefon] ga",
        "90_123_45_67 ga | [telefon] ga",
        // Unicode raqamlar (toʻliq kenglik, arab-hind)
        "STIR ３０１２３４５６７ | STIR [STIR]",
        "STIR ٣٠١٢٣٤٥٦٧ | STIR [STIR]",
        // pasport: 2 harf + 7 raqam
        "pasport AA1234567 | pasport [hujjat]",
        "pasport AA 1234567 | pasport [hujjat]",
        "паспорт АА1234567 | паспорт [hujjat]",
        "pasportAB1234567 | pasport[hujjat]",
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
    void masksPipeSeparatedNumbers() {
        assertThat(AssistantPii.mask("90|123|45|67 ga")).isEqualTo("[telefon] ga");
    }

    /** Probelli chiziqcha va nuqtali guruhlar — qaysi belgi qoʻyilishidan qatʼi nazar, raqamning oʻzi qolmasin. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"STIR 301 - 234 - 567", "STIR 301.234.567", "tel 90 - 123 - 45 - 67", "summa 1 250 000.50",
        "karta 8600 - 1234 - 5678 - 9012", "STIR 301 234 567"})
    void noLongDigitRunLeaks(String in) {
        String out = AssistantPii.mask(in);
        assertThat(out).doesNotContainPattern("\\d{3}").contains("[");
    }

    /** Ataylab qoldiriladi: sanalar (dd.mm.yyyy, dd/mm/yyyy) va ≤ 4 xonali sonlar — maxfiy emas, savol mazmuni uchun kerak. */
    @Test
    void keepsDatesAndShortNumbersOnPurpose() {
        String s = "04.10.2026 dagi 3 ta, 17/12/2026 va 2026 yil, 12.5 dona, 1250 soʻm";
        assertThat(AssistantPii.mask(s)).isEqualTo(s);
    }

    @Test
    void masksEveryOccurrenceAndEmpty() {
        assertThat(AssistantPii.mask("301234567 va 302345678")).isEqualTo("[STIR] va [STIR]");
        assertThat(AssistantPii.mask(null)).isEmpty();
        assertThat(AssistantPii.mask("")).isEmpty();
    }
}
