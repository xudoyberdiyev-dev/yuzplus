package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TelegramWebhookRegistrarTest {

    private static TelegramWebhookRegistrar registrar(String token, String secret, String url) {
        return new TelegramWebhookRegistrar(new TelegramBot(token, JsonMapper.builder().build()), secret, url);
    }

    @Test
    void manzilDasturManzilidanTuziladi() {
        assertThat(registrar("t", "s", "https://app.100plus.uz/").webhookUrl())
                .isEqualTo("https://app.100plus.uz/api/telegram/webhook");
        assertThat(registrar("t", "s", "https://app.100plus.uz").webhookUrl())
                .isEqualTo("https://app.100plus.uz/api/telegram/webhook");
    }

    @Test
    void sozlamaYetarliBolmasaRoyxatdanOtkazilmaydi() {
        assertThat(registrar("", "s", "https://app.100plus.uz").webhookUrl()).isNull();
        assertThat(registrar("t", "", "https://app.100plus.uz").webhookUrl()).isNull();
        assertThat(registrar("t", "s", "").webhookUrl()).isNull();
    }
}
