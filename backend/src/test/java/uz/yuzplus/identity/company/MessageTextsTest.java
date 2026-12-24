package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** SA4-1: shablon matni — oʻzgaruvchi tekshiruvi, namuna bilan koʻrinish, kirill (oʻzgaruvchilar tegilmaydi), SMS qismlari (70 / 67). */
class MessageTextsTest {

    @Test
    void unknownVariablesInOrderWithoutDuplicates() {
        assertThat(MessageTexts.unknownVariables("{kompaniya_nomi}: qarz {sumaa} {sumaa} {summa} {x_y}",
                MessageTemplate.SUSPEND_WARNING.variables)).containsExactly("sumaa", "x_y");
        assertThat(MessageTexts.unknownVariables("{summa} {tolov_havolasi}", MessageTemplate.SUSPEND_WARNING.variables)).isEmpty();
        // katta harf / boʻsh joy — oʻzgaruvchi emas, oddiy matn
        assertThat(MessageTexts.unknownVariables("{Summa} { summa } {}", MessageTemplate.SUSPEND_WARNING.variables)).isEmpty();
        assertThat(MessageTexts.unknownVariables(null, MessageTemplate.SUSPEND_WARNING.variables)).isEmpty();
    }

    @Test
    void renderWithSampleMatchesDesign() {
        // dizayn «Sozlamalar 12b» B: 126 belgi · 2 ta SMS
        String sms = "{kompaniya_nomi}: qarz {summa} soʻm. {toxtatish_sanasi} kuni ERP toʻxtatiladi. Hoziroq toʻlang: {tolov_havolasi}.";
        String out = MessageTexts.render(sms, MessageTemplate.SAMPLE);
        assertThat(out).isEqualTo("Shifo-Nur Farm Distribyutsiya: qarz 1\u00a0200\u00a0000,00 soʻm. 27.11.2026 kuni ERP toʻxtatiladi. "
                + "Hoziroq toʻlang: 100plus.uz/pay/0412.");
        assertThat(out).hasSize(126);
        assertThat(MessageTexts.smsParts(out)).isEqualTo(2);
        // nomaʼlum oʻzgaruvchi oʻzgarmaydi; qiymatdagi $ va \ — oddiy belgi
        assertThat(MessageTexts.render("{a} {b}", Map.of("a", "$1\\"))).isEqualTo("$1\\ {b}");
    }

    @Test
    void smsParts() {
        assertThat(MessageTexts.smsParts("")).isZero();
        assertThat(MessageTexts.smsParts("a".repeat(70))).isEqualTo(1);
        assertThat(MessageTexts.smsParts("a".repeat(71))).isEqualTo(2);
        assertThat(MessageTexts.smsParts("a".repeat(134))).isEqualTo(2);
        assertThat(MessageTexts.smsParts("a".repeat(135))).isEqualTo(3);
    }

    @Test
    void cyrillicKeepsVariables() {
        assertThat(MessageTexts.toCyrl("{kompaniya_nomi}: qarz {summa} soʻm. {toxtatish_sanasi} kuni ERP toʻxtatiladi."))
                .isEqualTo("{kompaniya_nomi}: қарз {summa} сўм. {toxtatish_sanasi} куни ERP тўхтатилади.");
        assertThat(MessageTexts.toCyrl("Kirish: https://100plus.uz/i/7Kq2 yoki 100plus.uz/pay")).isEqualTo("Кириш: https://100plus.uz/i/7Kq2 ёки 100plus.uz/pay");
        assertThat(MessageTexts.toCyrl(null)).isNull();
    }

    @Test
    void sampleCoversEveryVariable() {
        for (MessageTemplate t : MessageTemplate.values()) {
            assertThat(MessageTemplate.SAMPLE.keySet()).as(t.name()).containsAll(t.variables);
            assertThat(t.channels).as(t.name()).isNotEmpty();
            if (t.payment) {
                assertThat(t.variables).as(t.name()).contains("tolov_havolasi");
            }
        }
        assertThat(MessageTemplate.of("SUSPEND_WARNING")).contains(MessageTemplate.SUSPEND_WARNING);
        assertThat(MessageTemplate.of("suspend_warning")).isEmpty();
    }

    @Test
    void moneyAndDateForMessages() {
        assertThat(MessageTexts.money(new java.math.BigDecimal("1200000"))).isEqualTo("1\u00a0200\u00a0000,00");
        assertThat(MessageTexts.money(new java.math.BigDecimal("950.005"))).isEqualTo("950,01");
        assertThat(MessageTexts.money(new java.math.BigDecimal("0.00"))).isEqualTo("0,00");
        assertThat(MessageTexts.date(java.time.LocalDate.of(2026, 10, 4))).isEqualTo("04.10.2026");
    }
}
