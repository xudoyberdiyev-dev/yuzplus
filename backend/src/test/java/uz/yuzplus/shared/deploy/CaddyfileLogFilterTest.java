package uz.yuzplus.shared.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** deploy/Caddyfile: access-log sir sarlavhalarni yozmaydi (format filter … delete). */
class CaddyfileLogFilterTest {

    @Test
    void accessLogDropsSecretHeaders() throws Exception {
        Path file = Path.of("..", "deploy", "Caddyfile");
        assertThat(file).exists();
        String text = Files.readString(file).replaceAll("[ \\t]+", " ");
        assertThat(text).contains("format filter {").contains("wrap json");
        for (String header : new String[] {"X-Telegram-Bot-Api-Secret-Token", "X-Screen-Key", "X-Yuzplus-Signature"}) {
            assertThat(text).contains("request>headers>" + header + " delete");
        }
    }
}
