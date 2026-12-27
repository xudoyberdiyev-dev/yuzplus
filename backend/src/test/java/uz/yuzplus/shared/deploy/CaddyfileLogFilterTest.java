package uz.yuzplus.shared.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
        assertThat(text).contains("request>headers>Referer delete");
        // Next.js mijoz navigatsiyasi sarlavhalari (yoʻl / segment qiymatlari)
        for (String header : new String[] {"Next-Router-State-Tree", "Next-Url", "Next-Router-Segment-Prefetch"}) {
            assertThat(text).contains("request>headers>" + header + " delete");
        }
        for (String header : new String[] {"X-Nextjs-Rewritten-Path", "X-Nextjs-Rewritten-Query"}) {
            assertThat(text).contains("resp_headers>" + header + " delete");
        }
    }

    @Test
    void accessLogRedactsOneTimeLinkTokens() throws Exception {
        String text = Files.readString(Path.of("..", "deploy", "Caddyfile")).replaceAll("[ \\t]+", " ");
        Matcher m = Pattern.compile("request>uri regexp (\\S+) (\\S+)").matcher(text);
        assertThat(m.find()).as("request>uri regexp filtri").isTrue();
        Pattern re = Pattern.compile(m.group(1));
        // Go: $1 → Java: $1 (bir xil)
        String replacement = m.group(2);
        for (String[] c : new String[][] {
                {"/api/platform/invite/abcDEF123", "/api/platform/invite/REDACTED"},
                {"/api/platform/invite/abcDEF123/accept", "/api/platform/invite/REDACTED/accept"},
                {"/api/platform/password/reset/tok_9-x", "/api/platform/password/reset/REDACTED"},
                {"/admin/invite/abc?x=1", "/admin/invite/REDACTED?x=1"},
                {"/admin/reset/abc", "/admin/reset/REDACTED"},
        }) {
            assertThat(re.matcher(c[0]).replaceAll(replacement)).isEqualTo(c[1]);
        }
        for (String unchanged : new String[] {"/api/orders/1", "/api/platform/staff/invites/5/resend",
                "/api/platform/staff/7/password-reset", "/api/employees/3/reset-password", "/api/platform/messages/X/reset"}) {
            assertThat(re.matcher(unchanged).replaceAll(replacement)).as(unchanged).isEqualTo(unchanged);
        }
    }

    @Test
    void oneTimeLinkPagesSendNoReferrer() throws Exception {
        String text = Files.readString(Path.of("..", "deploy", "Caddyfile")).replaceAll("[ \\t]+", " ");
        assertThat(text).contains("/admin/invite/*").contains("/admin/reset/*").contains("/api/platform/invite/*")
                .contains("/api/platform/password/reset/*").contains("Referrer-Policy \"no-referrer\"");
    }
}
