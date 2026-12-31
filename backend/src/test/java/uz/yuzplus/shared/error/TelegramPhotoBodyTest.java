package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** TK-14: sendPhoto multipart tanasi — maydonlar, UTF-8 izoh, rasm baytlari oʻzgarmasdan, yopuvchi chegara. */
class TelegramPhotoBodyTest {

    @Test
    void buildsMultipartWithCaptionAndImage() {
        byte[] image = {(byte) 0x89, 'P', 'N', 'G', 0, (byte) 0xFF};
        byte[] body = SystemErrors.photoBody("CHEGARA", "-100123", "Izoh: oʻqib boʻlmadi\n│ <b>", image, "image/png");
        String text = new String(body, StandardCharsets.ISO_8859_1);
        String utf = new String(body, StandardCharsets.UTF_8);
        assertThat(utf).startsWith("--CHEGARA\r\nContent-Disposition: form-data; name=\"chat_id\"");
        assertThat(utf).contains("\r\n\r\n-100123\r\n--CHEGARA\r\n");
        assertThat(utf).contains("name=\"caption\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nIzoh: oʻqib boʻlmadi\n│ <b>\r\n");
        assertThat(utf).contains("name=\"photo\"; filename=\"muammo.png\"\r\nContent-Type: image/png\r\n\r\n");
        assertThat(text).endsWith("\r\n--CHEGARA--\r\n");
        int start = text.indexOf("image/png\r\n\r\n") + "image/png\r\n\r\n".length();
        assertThat(Arrays.copyOfRange(body, start, start + image.length)).isEqualTo(image);
        assertThat(new String(SystemErrors.photoBody("B", "1", "", new byte[] {1}, "image/jpeg"), StandardCharsets.UTF_8)).contains("filename=\"muammo.jpg\"");
    }
}
