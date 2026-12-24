package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import uz.yuzplus.identity.company.MessageTemplate.Channel;
import uz.yuzplus.identity.company.PlatformMessageController.MessageButtonUpdate;
import uz.yuzplus.identity.company.PlatformMessageController.MessageTextUpdate;
import uz.yuzplus.identity.company.PlatformMessageController.Row;
import uz.yuzplus.shared.error.YuzplusException;

/** SA4-1: SMS uzunligi — uz-Cyrl yozilmagan boʻlsa avtomatik kirill bilan tekshiriladi; audit uchun oʻzgargan tillar. */
class PlatformMessageValidateTest {

    private static final String RU = "{kompaniya_nomi}: долг {summa} сум. {tolov_havolasi}";

    /** Dastur manzili berilmagan (toʻlov havolasi — 100plus.uz). */
    private static final PlatformMessages.Links LINKS = PlatformMessages.Links.of("");

    private static PlatformMessageController.Button button(MessageButtonUpdate b) {
        return PlatformMessageController.button(b, LINKS);
    }

    private static MessageTextUpdate sms(String latn, String cyrl) {
        return new MessageTextUpdate("SMS", true, null, null, null, latn, cyrl, RU, null);
    }

    @Test
    void smsLengthUsesAutoCyrlWhenCyrlMissing() {
        String ok = "{kompaniya_nomi}: qarz {summa} soʻm. Toʻlang: {tolov_havolasi}";
        for (String cyrl : new String[] {null, "", "  "}) {
            assertThatCode(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.SMS, sms(ok, cyrl), LINKS))
                    .doesNotThrowAnyException();
        }
        // 10 qismdan uzun lotincha — kirilcha yozilmagan boʻlsa ham (avtomatik kirill ham uzun) xato, NPE emas
        String longLatn = "{kompaniya_nomi}: " + "qarzingizni toʻlang ".repeat(40);
        assertThat(MessageTexts.smsParts(MessageTexts.render(MessageTexts.toCyrl(longLatn), MessageTemplate.SAMPLE)))
                .isGreaterThan(PlatformMessageController.SMS_MAX_PARTS);
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.SMS, sms(longLatn, null), LINKS))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.smsTooLong"));
        // qoʻlda yozilgan uzun kirilcha — xato
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.SMS, sms(ok, "тўланг ".repeat(120)), LINKS))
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
        assertThat(button(null)).isNull();
        assertThat(button(new MessageButtonUpdate(" ", null, "", null))).isNull();
        assertThat(button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", "{tolov_havolasi}")))
                .isEqualTo(new PlatformMessageController.Button("Toʻlash", null, "Оплатить", "{tolov_havolasi}"));
        assertThat(button(new MessageButtonUpdate("Toʻlash", MessageTexts.toCyrl("Toʻlash"), "Оплатить", "https://100plus.uz/pay")).cyrl())
                .isNull();
        for (MessageButtonUpdate bad : new MessageButtonUpdate[] {new MessageButtonUpdate("Toʻlash", null, null, "https://100plus.uz"),
                new MessageButtonUpdate("Toʻlash", null, "Оплатить", null), new MessageButtonUpdate(null, null, null, "https://100plus.uz")}) {
            assertThatThrownBy(() -> button(bad))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.buttonIncomplete"));
        }
        for (String url : new String[] {"{tolov_havolasi}/x?a=1", "{tolov_havolasi}?a=1", "{tolov_havolasi}#b", "https://app.100plus.uz/x",
                "https://100PLUS.uz"}) {
            assertThat(button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", url)).url()).as(url).isEqualTo(url);
        }
        for (String url : new String[] {"http://a.uz", "javascript:alert(1)", "100plus.uz", "https://a.uz/ b", "{kompaniya_nomi}",
                "https://a.uz/{tolov_havolasi}", "x{tolov_havolasi}", "{nomalum_havolasi}", "https://", "https://foydalanuvchi@100plus.uz",
                "{tolov_havolasi}{kirish_havolasi}",
                // hodisa qiymat bermaydigan havola oʻzgaruvchisi
                "{kirish_havolasi}/x?a=1", "{tarif_havolasi}",
                // oʻzgaruvchidan keyin xostni davom ettirish
                "{tolov_havolasi}.boshqa.uz/x", "{tolov_havolasi}:8443@boshqa.uz", "{tolov_havolasi}-x.uz", "{tolov_havolasi}\\@boshqa.uz",
                // ruxsat etilmagan xost
                "https://a.uz", "https://100plus.uz.boshqa.uz/pay", "https://boshqa100plus.uz", "https://xn--100plus-.uz",
                "https://100plus.uz\\@boshqa.uz", "https://100рlus.uz"}) {
            assertThatThrownBy(() -> button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", url))).as(url)
                    .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.buttonUrl"));
        }
        MessageTextUpdate tg = new MessageTextUpdate("TELEGRAM", true, null, null, null, "{kompaniya_nomi}", null, RU,
                new MessageButtonUpdate("Toʻlash {summ}", null, "Оплатить", "{tolov_havolasi}"));
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.SUSPEND_WARNING, Channel.TELEGRAM, tg, LINKS))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.unknownVariable"));
        // shablonda toʻlov havolasi yoʻq (sinov tugashi) — {tolov_havolasi} ham rad etiladi
        MessageTextUpdate trial = new MessageTextUpdate("TELEGRAM", true, null, null, null, "{kompaniya_nomi}", null, "{kompaniya_nomi}",
                new MessageButtonUpdate("Ochish", null, "Открыть", "{tolov_havolasi}"));
        assertThatThrownBy(() -> PlatformMessageController.validate(MessageTemplate.TRIAL_ENDING, Channel.TELEGRAM, trial, LINKS))
                .isInstanceOf(YuzplusException.class);
        assertThat(PlatformMessageController.buttonVariables(MessageTemplate.INVOICE_ISSUED)).containsExactly("tolov_havolasi");
        assertThat(PlatformMessageController.buttonVariables(MessageTemplate.TRIAL_ENDING)).isEmpty();
    }

    /** Saqlashda haqiqiy toʻlov havolasi qoʻyiladi: dastur manzili https boʻlmasa — oʻzgaruvchili havola saqlanmaydi. */
    @Test
    void storableUsesRealPayLink() {
        PlatformMessages.Links app = PlatformMessages.Links.of("https://erp.mijoz.uz/");
        assertThat(app.payLink()).isEqualTo("https://erp.mijoz.uz");
        assertThat(app.hosts()).containsExactly("100plus.uz", "*.100plus.uz", "erp.mijoz.uz");
        assertThat(PlatformMessageController.button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", "{tolov_havolasi}/pay"), app).url())
                .isEqualTo("{tolov_havolasi}/pay");
        assertThat(app.storable("https://erp.mijoz.uz/x")).isTrue();
        assertThat(app.storable("https://sub.erp.mijoz.uz/x")).isFalse();
        assertThat(app.storable("{tolov_havolasi}.boshqa.uz")).isFalse();
        PlatformMessages.Links http = PlatformMessages.Links.of("http://localhost:3000");
        assertThatThrownBy(() -> PlatformMessageController.button(new MessageButtonUpdate("Toʻlash", null, "Оплатить", "{tolov_havolasi}"), http))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("msgTemplate.buttonUrl"));
        assertThat(PlatformMessages.Links.of("https://app.100plus.uz").hosts()).containsExactly("100plus.uz", "*.100plus.uz");
    }

    /** Yakuniy havola: faqat https, ruxsat etilgan ASCII xost, boʻsh joy va foydalanuvchi qismi yoʻq; sxemasiz qiymatga https:// qoʻshiladi. */
    @Test
    void safeButtonUrl() {
        assertThat(LINKS.url("{tolov_havolasi}", Map.of("tolov_havolasi", "100plus.uz/pay/1"))).contains("https://100plus.uz/pay/1");
        assertThat(LINKS.url("{tolov_havolasi}/x", Map.of("tolov_havolasi", "https://app.100plus.uz"))).contains("https://app.100plus.uz/x");
        assertThat(LINKS.url("https://100plus.uz/tarif", Map.of())).contains("https://100plus.uz/tarif");
        for (String value : new String[] {"javascript:alert(1)", "http://a.uz", "https://a b.uz", "https://a.uz\u00a0", "", "https://",
                "https://u:p@100plus.uz", "data:text/html,x", "https://100plus.uz/\nx", "https://a.uz", "boshqa.uz/pay", "https://bücher.uz",
                "{kompaniya_nomi}"}) {
            assertThat(LINKS.url("{tolov_havolasi}", Map.of("tolov_havolasi", value))).as(value).isEmpty();
        }
        assertThat(LINKS.url("{tolov_havolasi}", Map.of())).isEmpty();
        assertThat(LINKS.url("{kompaniya_nomi}", Map.of("kompaniya_nomi", "100plus.uz"))).isEmpty();
        assertThat(LINKS.url("{kirish_havolasi}", Map.of("kirish_havolasi", "100plus.uz"))).isEmpty();
        assertThat(LINKS.url(null, Map.of())).isEmpty();
    }
}
