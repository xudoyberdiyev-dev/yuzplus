package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uz.yuzplus.shared.telegram.BotToken;

/** Tizim xabarlari: token koʻrinishi notoʻgʻri boʻlsa — oʻchiq, istisno chiqmaydi, qiymat logga tushmaydi. */
@ExtendWith(OutputCaptureExtension.class)
class SystemErrorsTelegramTest {

    private static final String TOKEN = "12345:" + "x".repeat(35);

    @Test
    void malformedTokenDisablesMessages(CapturedOutput output) {
        String bad = "7654321:yashirin qism\nikkinchi";
        SystemErrors errors = new SystemErrors(null, null, bad, "-100123");
        assertThat(errors.telegram("salom")).isFalse();
        assertThat(errors.telegramPhoto(new byte[] {1}, "image/png", "izoh")).isEqualTo(SystemErrors.TelegramDelivery.NOT_CONFIGURED);
        assertThat(output.getAll()).contains("Telegram bot tokeni").doesNotContain("yashirin").doesNotContain("ikkinchi");
    }

    @Test
    void emptySettingsStaySilent(CapturedOutput output) {
        assertThat(new SystemErrors(null, null, "", "").telegram("salom")).isFalse();
        assertThat(new SystemErrors(null, null, TOKEN, " ").telegram("salom")).isFalse();
        assertThat(output.getAll()).doesNotContain("Telegram bot tokeni");
    }

    @Test
    void tokenIsCleaned() {
        assertThat(BotToken.clean("  " + TOKEN + "\n")).isEqualTo(TOKEN);
        assertThat(BotToken.clean(null)).isEmpty();
        assertThat(BotToken.clean("12345:short")).isEmpty();
        assertThat(BotToken.clean(TOKEN + " x")).isEmpty();
    }
}
