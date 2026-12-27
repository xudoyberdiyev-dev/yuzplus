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

/** /start faqat shaxsiy chatda: guruh/kanaldan — javobsiz; shaxsiy, lekin yuboruvchi chatga mos emas — ham javobsiz. */
class TelegramStartPrivacyTest {

    private final TelegramBot bot = mock(TelegramBot.class);
    private final MaintenanceGate maintenance = mock(MaintenanceGate.class);
    private final Texts texts = mock(Texts.class);
    private final TelegramApprovals approvals = new TelegramApprovals(null, bot, null, null, List.of(), null, null, "", "", null, null, null,
            maintenance, texts);
    private final JsonMapper json = JsonMapper.builder().build();

    private void start(String chatType, long chat, long from) {
        approvals.handle(json.readTree("{\"update_id\":1,\"message\":{\"chat\":{\"id\":" + chat + ",\"type\":\"" + chatType
                + "\"},\"from\":{\"id\":" + from + "},\"text\":\"/start abc\"}}"));
    }

    @Test
    void groupStartIsIgnoredSilently() {
        when(maintenance.active()).thenReturn(Optional.empty());
        start("group", -100L, 7L);
        start("supergroup", -1001L, 7L);
        start("channel", -1002L, 7L);
        verify(bot, never()).send(anyLong(), any(), any());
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
