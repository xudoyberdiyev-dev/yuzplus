package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * SA4-2 kichik: bot soʻrovi chegaralari qisqa — platforma xabarlari fon oqimi Telegram javobini kutganda maʼlumotlar bazasi ulanishi va
 * maslahat qulfini bitta qabul qiluvchi uchun koʻpi bilan 15 soniya ushlab turadi (ulanish ≤ 5 s + javob ≤ 10 s).
 */
class TelegramBotTimeoutTest {

    @Test
    void botRequestTimeoutsAreShort() {
        assertThat(TelegramBot.CONNECT_TIMEOUT).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(5));
        assertThat(TelegramBot.REQUEST_TIMEOUT).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(10));
        assertThat(TelegramBot.CONNECT_TIMEOUT.plus(TelegramBot.REQUEST_TIMEOUT)).isLessThanOrEqualTo(Duration.ofSeconds(15));
    }
}
