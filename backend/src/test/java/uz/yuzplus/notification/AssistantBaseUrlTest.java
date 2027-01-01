package uz.yuzplus.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** AI yordamchi manzili: API kalit faqat tashqi https manzilga ketadi — http va ichki/lokal manzil rad etiladi. */
class AssistantBaseUrlTest {

    @ParameterizedTest
    @ValueSource(strings = {"https://api.anthropic.com", "https://api.anthropic.com/", "https://cafe.de", "https://gw.example.com:8443/ai",
            "https://8.8.8.8", "https://172.32.0.1", "https://[::ffff:8.8.8.8]"})
    void externalHttpsAllowed(String url) {
        assertThat(AssistantConfig.allowedBaseUrl(url)).as(url).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.anthropic.com", "ftp://api.anthropic.com", "api.anthropic.com", "", " ", "https:///x",
            "https://user:parol@api.anthropic.com", "https://localhost", "https://localhost.", "https://ai.localhost", "https://127.0.0.1",
            "https://127.1", "https://2130706433", "https://0x7f.0.0.1", "https://0.0.0.0", "https://10.0.0.5", "https://172.16.0.1",
            "https://172.31.255.254", "https://192.168.1.10", "https://169.254.169.254", "https://100.64.0.1", "https://[::1]",
            "https://[fd00::1]", "https://[fe80::1]", "https://[::ffff:127.0.0.1]", "https://[::ffff:10.0.0.1]"})
    void plainHttpAndInternalRejected(String url) {
        assertThat(AssistantConfig.allowedBaseUrl(url)).as(url).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://api.anthropic.com", "https://169.254.169.254", "https://localhost"})
    void rejectedUrlKeepsKeyAwayFromNetwork(String url) {
        // kalit bor, lekin manzil rad — Anthropic mijozi yaratilmaydi (kalit hech qayerga yuborilmaydi)
        AssistantProvider p = new AssistantConfig().assistantProvider("sinov-kalit", url, "claude-haiku-5-5", 1000, JsonMapper.builder().build());
        assertThat(p).isInstanceOf(FakeAssistantProvider.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.anthropic.com"})
    void allowedUrlUsesAnthropic(String url) {
        AssistantProvider p = new AssistantConfig().assistantProvider("sinov-kalit", url, "claude-haiku-5-5", 1000, JsonMapper.builder().build());
        assertThat(p).isInstanceOf(AnthropicAssistantProvider.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"  https://api.anthropic.com  ", "\thttps://api.anthropic.com/\n", " https://api.anthropic.com"})
    void providerGetsSameStrippedUrlAsCheck(String url) {
        // tekshiruvdan oʻtgan (strip qilingan) manzilning aynan oʻzi provayderga boradi — boʻsh joyli xom qiymat emas
        AssistantProvider p = new AssistantConfig().assistantProvider("sinov-kalit", url, "claude-haiku-5-5", 1000, JsonMapper.builder().build());
        assertThat(p).isInstanceOf(AnthropicAssistantProvider.class);
        assertThat(((AnthropicAssistantProvider) p).endpoint()).hasToString("https://api.anthropic.com/v1/messages");
    }
}
