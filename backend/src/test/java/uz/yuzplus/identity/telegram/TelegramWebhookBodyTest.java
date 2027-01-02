package uz.yuzplus.identity.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

/** Webhook tanasi: sirdan keyin va cheklangan oqimdan oʻqiladi (Content-Length nomaʼlum — chunked — boʻlsa ham). */
class TelegramWebhookBodyTest {

    private static final String SECRET = "tg-unit-secret";

    private final TelegramApprovals approvals = mock(TelegramApprovals.class);
    private final TelegramController controller = new TelegramController(approvals, null, JsonMapper.builder().build(), SECRET, null, null);

    /** Content-Length sarlavhasisiz soʻrov (chunked). */
    private static MockHttpServletRequest chunked(byte[] body) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/telegram/webhook") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
        r.setContent(body);
        return r;
    }

    @Test
    void wrongSecretDoesNotReadBody() throws Exception {
        MockHttpServletRequest r = chunked(new byte[2 * 1024 * 1024]);
        assertThat(controller.telegramWebhook(null, r).getStatusCode().value()).isEqualTo(403);
        assertThat(controller.telegramWebhook("boshqa", r).getStatusCode().value()).isEqualTo(403);
        assertThat(r.getInputStream().readAllBytes()).hasSize(2 * 1024 * 1024);
        verify(approvals, never()).handle(any());
    }

    @Test
    void chunkedBodyOverLimitIsIgnoredWith200() throws Exception {
        byte[] big = new byte[TelegramController.MAX_BODY_BYTES + 1];
        java.util.Arrays.fill(big, (byte) ' ');
        assertThat(controller.telegramWebhook(SECRET, chunked(big)).getStatusCode().value()).isEqualTo(200);
        verify(approvals, never()).handle(any());
    }

    @Test
    void declaredLengthOverLimitIsIgnoredWith200() throws Exception {
        byte[] big = new byte[TelegramController.MAX_BODY_BYTES + 1];
        java.util.Arrays.fill(big, (byte) ' ');
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/telegram/webhook");
        r.setContent(big);
        assertThat(controller.telegramWebhook(SECRET, r).getStatusCode().value()).isEqualTo(200);
        verify(approvals, never()).handle(any());
    }

    @Test
    void smallUpdateIsHandled() throws Exception {
        byte[] ok = "{\"update_id\":7}".getBytes(StandardCharsets.UTF_8);
        assertThat(controller.telegramWebhook(SECRET, chunked(ok)).getStatusCode().value()).isEqualTo(200);
        verify(approvals).handle(any());
    }

    @Test
    void disabledWithoutSecret() throws Exception {
        TelegramController off = new TelegramController(approvals, null, JsonMapper.builder().build(), "", null, null);
        assertThat(off.telegramWebhook(SECRET, chunked(new byte[1])).getStatusCode().value()).isEqualTo(404);
    }
}
