package uz.yuzplus.identity.telegram;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.identity.company.MaintenanceGate;
import uz.yuzplus.shared.text.Texts;

/** /start faqat shaxsiy chatda: guruh/kanaldan — javobsiz, kod bekor qilinadi; shaxsiy, lekin yuboruvchi chatga mos emas — ham javobsiz. */
class TelegramStartPrivacyTest {

    private final TelegramBot bot = mock(TelegramBot.class);
    private final MaintenanceGate maintenance = mock(MaintenanceGate.class);
    private final Texts texts = mock(Texts.class);
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc = mock(org.springframework.jdbc.core.simple.JdbcClient.class,
            org.mockito.Mockito.RETURNS_DEEP_STUBS);
    private final org.springframework.transaction.support.TransactionTemplate tx = mock(
            org.springframework.transaction.support.TransactionTemplate.class);
    private final TelegramApprovals approvals = new TelegramApprovals(jdbc, bot, null, null, List.of(), null, null, "", "", tx, null,
            mock(uz.yuzplus.shared.tenant.PlatformDirectory.class), maintenance, texts);

    {
        org.mockito.Mockito.doAnswer(inv -> {
            inv.<java.util.function.Consumer<org.springframework.transaction.TransactionStatus>>getArgument(0).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
    }
    private final JsonMapper json = JsonMapper.builder().build();

    private void start(String chatType, long chat, long from) {
        start(chatType, chat, from, "/start abc");
    }

    private void start(String chatType, long chat, long from, String text) {
        approvals.handle(json.readTree("{\"update_id\":1,\"message\":{\"chat\":{\"id\":" + chat + ",\"type\":\"" + chatType
                + "\"},\"from\":{\"id\":" + from + "},\"text\":\"" + text + "\"}}"));
    }

    @Test
    void startPayloadAcceptsBotMentionForm() {
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("/start abc")).contains("abc");
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("/start@Yuzplus_bot c5-abc")).contains("c5-abc");
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("/start@Yuzplus_bot")).contains("");
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("/start")).contains("");
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("  /start   abc  ")).contains("abc");
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("/started abc")).isEmpty();
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("/start@ abc")).isEmpty();
        org.assertj.core.api.Assertions.assertThat(TelegramApprovals.startPayload("salom")).isEmpty();
    }

    @Test
    void groupStartWithBotMentionAlsoRevokesCode() {
        when(maintenance.active()).thenReturn(Optional.empty());
        start("group", -100L, 7L, "/start@Yuzplus_bot abc");
        verify(bot, never()).send(anyLong(), any(), any());
        verify(jdbc).sql("DELETE FROM telegram_link_code WHERE code = :c");
        verify(jdbc.sql("DELETE FROM telegram_link_code WHERE code = :c")).param("c", "abc");
    }

    @Test
    void groupStartRevokesCodeSilently() {
        when(maintenance.active()).thenReturn(Optional.empty());
        start("group", -100L, 7L);
        start("supergroup", -1001L, 7L);
        start("channel", -1002L, 7L);
        verify(bot, never()).send(anyLong(), any(), any());
        // Kod ochiq chatda koʻrindi — bekor qilinadi
        verify(jdbc, org.mockito.Mockito.times(3)).sql("DELETE FROM telegram_link_code WHERE code = :c");
    }

    @Test
    void privateChatWithOtherSenderIsIgnoredSilently() {
        when(maintenance.active()).thenReturn(Optional.empty());
        start("private", 42L, 43L);
        start("private", 42L, 0L);
        verify(bot, never()).send(anyLong(), any(), any());
    }

    private void maintenanceOn() {
        Instant now = Instant.now();
        when(maintenance.active()).thenReturn(Optional.of(new MaintenanceGate.Window(1L, now.minusSeconds(60), now.plusSeconds(3600), "", "")));
    }

    @Test
    void maintenanceNoticeIsNotSentToGroups() {
        maintenanceOn();
        start("group", -100L, 7L);
        start("supergroup", -1001L, 7L);
        start("channel", -1002L, 7L);
        verify(bot, never()).send(anyLong(), any(), any());
    }

    @Test
    void maintenanceNoticeIsSentInPrivateChat() {
        maintenanceOn();
        start("private", 42L, 42L);
        verify(bot).send(eq(42L), any(), any());
    }
}
