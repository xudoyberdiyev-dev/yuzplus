package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import uz.yuzplus.identity.company.MessageTemplate.Channel;
import uz.yuzplus.identity.company.PlatformMessageController.MessageTextUpdate;
import uz.yuzplus.identity.company.PlatformMessageController.Row;
import uz.yuzplus.shared.error.YuzplusException;

/** SA4-1: SMS uzunligi — uz-Cyrl yozilmagan boʻlsa avtomatik kirill bilan tekshiriladi; audit uchun oʻzgargan tillar. */
class PlatformMessageValidateTest {

    private static final String RU = "{kompaniya_nomi}: долг {summa} сум. {tolov_havolasi}";

    private static MessageTextUpdate sms(String latn, String cyrl) {
        return new MessageTextUpdate("SMS", true, null, null, null, latn, cyrl, RU);
    }

    @Test
    void smsLengthUsesAutoCyrlWhenCyrlMissing() {
        String ok = "{kompaniya_nomi}: qarz {summa} soʻm. Toʻlang: {tolov_havolasi}";
        for (String cyrl : new String[] {null, "", "  "}) {
            assertThatCode(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.SMS, sms(ok, cyrl)))
                    .doesNotThrowAnyException();
        }
        // 10 qismdan uzun lotincha — kirilcha yozilmagan boʻlsa ham (avtomatik kirill ham uzun) xato, NPE emas
        String longLatn = "{kompaniya_nomi}: " + "qarzingizni toʻlang ".repeat(40);
        assertThat(MessageTexts.smsParts(MessageTexts.render(MessageTexts.toCyrl(longLatn), MessageTemplate.SAMPLE)))
                .isGreaterThan(PlatformMessageController.SMS_MAX_PARTS);
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.SMS, sms(longLatn, null)))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.smsTooLong"));
        // qoʻlda yozilgan uzun kirilcha — xato
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.SMS, sms(ok, "тўланг ".repeat(120))))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.smsTooLong"));
    }

    @Test
    void changesListsChannelLanguages() {
        String latn = "{kompaniya_nomi}: qarz {summa} soʻm.";
        Row standard = new Row(Channel.SMS, true, null, null, latn, RU, null, null, null, null, null, null);
        assertThat(PlatformMessageController.changes(standard, sms(latn, null), latn, null)).isEmpty();
        // lotincha oʻzgardi — avtomatik kirill ham
        String other = latn + " Toʻlang.";
        assertThat(PlatformMessageController.changes(standard, sms(other, null), other, null)).isEqualTo("latn,cyrl");
        // faqat kirilcha qoʻlda + oʻchirildi
        MessageTextUpdate off = new MessageTextUpdate("SMS", false, null, null, null, latn, "Бошқа матн", RU);
        assertThat(PlatformMessageController.changes(standard, off, latn, null)).isEqualTo("enabled,cyrl");
        // Email: faqat ruscha mavzu
        Row email = new Row(Channel.EMAIL, true, "Mavzu", "Тема", latn, RU, null, null, null, null, null, null);
        MessageTextUpdate ru = new MessageTextUpdate("EMAIL", true, "Mavzu", null, "Новая тема", latn, null, RU);
        assertThat(PlatformMessageController.changes(email, ru, latn, "Mavzu")).isEqualTo("ru");
    }
}
