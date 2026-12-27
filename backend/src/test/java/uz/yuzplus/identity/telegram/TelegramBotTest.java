package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/** Bot tokeni notoʻgʻri koʻrinishda boʻlsa — bot oʻchiq, token logga tushmaydi. */
@ExtendWith(OutputCaptureExtension.class)
class TelegramBotTest {

    private static TelegramBot bot(String token) {
        return new TelegramBot(token, JsonMapper.builder().build());
    }

    @Test
    void malformedTokenDisablesBotWithoutLoggingIt(CapturedOutput output) {
        String bad = "maxfiy qism bo'sh joy bilan/7654321:yashirin";
        TelegramBot b = bot(bad);
        assertThat(b.enabled()).isFalse();
        assertThat(b.send(1L, "salom", null)).isEmpty();
        assertThat(b.setWebhook("https://app.100plus.uz/api/telegram/webhook", "s")).isFalse();
        assertThat(output.getAll()).contains("Telegram bot tokeni").doesNotContain(bad).doesNotContain("yashirin");
    }

    @Test
    void tokenFormat() {
        assertThat(bot("").enabled()).isFalse();
        assertThat(bot("t").enabled()).isFalse();
        assertThat(bot("12345:short").enabled()).isFalse();
        assertThat(bot("abc:" + "x".repeat(35)).enabled()).isFalse();
        assertThat(bot(TelegramWebhookRegistrarTest.TOKEN).enabled()).isTrue();
        assertThat(bot("  " + TelegramWebhookRegistrarTest.TOKEN + "\n").enabled()).isTrue();
    }
}
