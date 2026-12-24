package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import uz.yuzplus.identity.company.MessageTemplate.Channel;
import uz.yuzplus.identity.company.PlatformMessageController.MessageButtonUpdate;
import uz.yuzplus.identity.company.PlatformMessageController.MessageTextUpdate;
import uz.yuzplus.identity.company.PlatformMessageController.Row;
import uz.yuzplus.shared.error.YuzplusException;

/** SA4-1: SMS uzunligi — uz-Cyrl yozilmagan boʻlsa avtomatik kirill bilan tekshiriladi; audit uchun oʻzgargan tillar. */
class PlatformMessageValidateTest {

    private static final String RU = "{kompaniya_nomi}: долг {summa} сум. {tolov_havolasi}";

    private static MessageTextUpdate sms(String latn, String cyrl) {
        return new MessageTextUpdate("SMS", true, null, null, null, latn, cyrl, RU, null);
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
        MessageTextUpdate off = new MessageTextUpdate("SMS", false, null, null, null, latn, "Бошқа матн", RU, null);
        assertThat(PlatformMessageController.changes(standard, off, latn, null)).isEqualTo("enabled,cyrl");
        // Email: faqat ruscha mavzu
        Row email = new Row(Channel.EMAIL, true, "Mavzu", "Тема", latn, RU, null, null, null, null, null, null);
        MessageTextUpdate ru = new MessageTextUpdate("EMAIL", true, "Mavzu", null, "Новая тема", latn, null, RU, null);
        assertThat(PlatformMessageController.changes(email, ru, latn, "Mavzu")).isEqualTo("ru");
    }

    /** Telegram tugmasi: toʻliq yoki yoʻq; havola https:// yoki oʻzgaruvchi bilan; nomaʼlum oʻzgaruvchi — 400; avtomatik kirill saqlanmaydi. */
    @Test
    void telegramButton() {
        assertThat(PlatformMessageController.button(null)).isNull();
        assertThat(PlatformMessageController.button(new MessageButtonUpdate(" ", null, "", null))).isNull();
        assertThat(PlatformMessageController.button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", "{tolov_havolasi}")))
                .isEqualTo(new PlatformMessageController.Button("Toʻlash", null, "Оплатить", "{tolov_havolasi}"));
        assertThat(PlatformMessageController.button(new MessageButtonUpdate("Toʻlash", MessageTexts.toCyrl("Toʻlash"), "Оплатить",
                "https://100plus.uz/pay")).cyrl()).isNull();
        for (MessageButtonUpdate bad : new MessageButtonUpdate[] {new MessageButtonUpdate("Toʻlash", null, null, "https://a.uz"),
                new MessageButtonUpdate("Toʻlash", null, "Оплатить", null), new MessageButtonUpdate(null, null, null, "https://a.uz")}) {
            assertThatThrownBy(() -> PlatformMessageController.button(bad))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.buttonIncomplete"));
        }
        for (String url : new String[] {"http://a.uz", "javascript:alert(1)", "100plus.uz", "https://a.uz/ b"}) {
            assertThatThrownBy(() -> PlatformMessageController.button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", url)))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.buttonUrl"));
        }
        MessageTextUpdate tg = new MessageTextUpdate("TELEGRAM", true, null, null, null, "{kompaniya_nomi}", null, RU,
                new MessageButtonUpdate("Toʻlash {summ}", null, "Оплатить", "{tolov_havolasi}"));
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.TELEGRAM, tg))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.unknownVariable"));
    }
}
