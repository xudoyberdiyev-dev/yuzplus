package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TelegramWebhookRegistrarTest {

    /** Soxta, lekin toʻgʻri koʻrinishdagi token (tarmoqqa chiqilmaydi). */
    static final String TOKEN = "12345:" + "x".repeat(35);

    private static TelegramWebhookRegistrar registrar(String token, String secret, String url) {
        return new TelegramWebhookRegistrar(new TelegramBot(token, JsonMapper.builder().build()), secret, url);
    }

    @Test
    void manzilDasturManzilidanTuziladi() {
        assertThat(registrar(TOKEN, "s", "https://app.100plus.uz/").webhookUrl())
                .isEqualTo("https://app.100plus.uz/api/telegram/webhook");
        assertThat(registrar(TOKEN, "s", "https://app.100plus.uz").webhookUrl())
                .isEqualTo("https://app.100plus.uz/api/telegram/webhook");
    }

    @Test
    void sozlamaYetarliBolmasaRoyxatdanOtkazilmaydi() {
        assertThat(registrar("", "s", "https://app.100plus.uz").webhookUrl()).isNull();
        assertThat(registrar(TOKEN, "", "https://app.100plus.uz").webhookUrl()).isNull();
        assertThat(registrar(TOKEN, "s", "").webhookUrl()).isNull();
    }
}
