package uz.yuzplus.shared.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import uz.yuzplus.shared.web.SafePaths;

/**
 * deploy/Caddyfile: access log ham, xato/standart log ({@code log default}) ham sir sarlavhalar va havola qiymatlarini yozmaydi;
 * yoʻl maskasi backend {@link SafePaths} bilan bir xil; Caddy image tegi pin qilingan.
 */
class CaddyfileLogFilterTest {

    private static final Path CADDYFILE = Path.of("..", "deploy", "Caddyfile");

    private static String text() throws Exception {
        assertThat(CADDYFILE).exists();
        return Files.readString(CADDYFILE).replaceAll("[ \\t]+", " ");
    }

    /** Har {@code fields { … }} blokidagi filtr qatorlari (izohsiz). */
    private static List<Set<String>> fieldBlocks(String text) {
        List<Set<String>> blocks = new ArrayList<>();
        Set<String> current = null;
        for (String raw : text.split("\n")) {
            String line = raw.strip();
            if (line.equals("fields {")) {
                current = new LinkedHashSet<>();
            } else if (current != null && line.equals("}")) {
                blocks.add(current);
                current = null;
            } else if (current != null && !line.isEmpty() && !line.startsWith("#")) {
                current.add(line);
            }
        }
        return blocks;
    }

    /** Go almashtirish sintaksisi ({@code ${1}}) → Java ({@code $1}); moslashmagan guruh ikkalasida ham boʻsh satr. */
    private static String goToJava(String replacement) {
        return replacement.replaceAll("\\$\\{(\\d+)}", "\\$$1");
    }

    private static String[] regexpFilter(String text, String field) {
        Matcher m = Pattern.compile(Pattern.quote(field) + " regexp (\\S+) (\\S+)").matcher(text);
        assertThat(m.find()).as(field + " regexp filtri").isTrue();
        return new String[] {m.group(1), m.group(2)};
    }

    @Test
    void accessLogAndDefaultLogShareSecretFilters() throws Exception {
        String text = text();
        assertThat(text).contains("log default {").contains("format filter {").contains("wrap json");
        List<Set<String>> blocks = fieldBlocks(text);
        assertThat(blocks).as("global log default + sayt access log").hasSize(2);
        Set<String> defaultLog = blocks.get(0);
        Set<String> accessLog = blocks.get(1);
        List<String> required = new ArrayList<>();
        for (String header : new String[] {"Cookie", "Authorization", "X-Xsrf-Token", "X-Telegram-Bot-Api-Secret-Token", "X-Screen-Key",
                "X-Yuzplus-Signature", "Referer", "Next-Router-State-Tree", "Next-Url", "Next-Router-Segment-Prefetch"}) {
            required.add("request>headers>" + header + " delete");
        }
        required.add("request>uri regexp " + SafePaths.URI_REGEX + " " + SafePaths.URI_REPLACEMENT_GO);
        assertThat(defaultLog).containsAll(required);
        assertThat(accessLog).containsAll(defaultLog);
        for (String header : new String[] {"Set-Cookie", "X-Nextjs-Rewritten-Path", "X-Nextjs-Rewritten-Query"}) {
            assertThat(accessLog).contains("resp_headers>" + header + " delete");
        }
    }

    /**
     * Go {@code textproto.CanonicalMIMEHeaderKey}: har «-» boʻlagi — birinchi harf katta, qolgani kichik. Caddy log JSON'ida
     * sarlavhalar shu koʻrinishda chiqadi; filtr kaliti harfma-harf solishtiriladi.
     */
    static String goCanonical(String header) {
        StringBuilder out = new StringBuilder(header.length());
        boolean upper = true;
        for (char c : header.toCharArray()) {
            out.append(upper ? Character.toUpperCase(c) : Character.toLowerCase(c));
            upper = c == '-';
        }
        return out.toString();
    }

    @Test
    void goCanonicalMatchesGoRules() {
        assertThat(goCanonical("x-xsrf-token")).isEqualTo("X-Xsrf-Token");
        assertThat(goCanonical("X-XSRF-TOKEN")).isEqualTo("X-Xsrf-Token");
        assertThat(goCanonical("x-telegram-bot-api-secret-token")).isEqualTo("X-Telegram-Bot-Api-Secret-Token");
        assertThat(goCanonical("set-cookie")).isEqualTo("Set-Cookie");
    }

    /** Filtrdagi sarlavha nomi kanonik boʻlmasa (masalan {@code X-XSRF-TOKEN}) Caddy uni topmaydi — sir jurnalga tushadi. */
    @Test
    void headerFilterNamesAreGoCanonical() throws Exception {
        Matcher m = Pattern.compile("(?m)^\\s*(?:request>headers|resp_headers)>([^\\s>]+) ").matcher(Files.readString(CADDYFILE));
        int n = 0;
        while (m.find()) {
            assertThat(m.group(1)).as("Caddyfile sarlavha nomi Go kanonik shaklda").isEqualTo(goCanonical(m.group(1)));
            n++;
        }
        assertThat(n).as("sarlavha filtrlari topildi").isGreaterThanOrEqualTo(20);
    }

    @Test
    void uriMaskIsTheSameAsSafePaths() throws Exception {
        String[] f = regexpFilter(text(), "request>uri");
        assertThat(f[0]).isEqualTo(SafePaths.URI_REGEX);
        assertThat(f[1]).isEqualTo(SafePaths.URI_REPLACEMENT_GO);
        Pattern re = Pattern.compile(f[0]);
        String replacement = goToJava(f[1]);
        for (String uri : new String[] {"/api/platform/invite/abcDEF123/accept", "/api/platform/password/reset/tok_9-x", "/admin/invite/abc?x=1",
                "/admin/reset/abc", "/api/x?token=abc&page=2", "/api/x?X-Amz-Signature=ff", "/api/orders/1",
                "/api/platform/staff/invites/5/resend", "/api/platform/staff/7/password-reset", "/api/products?q=aspirin&code=A1",
                "/api/x?filter[token]=abc&page=2", "/api/x?filter%5Btoken%5D=abc", "/api/x?a[b][api_key][]=k", "/api/x?filter[name]=a"}) {
            assertThat(re.matcher(uri).replaceAll(replacement)).as(uri).isEqualTo(SafePaths.safeUri(uri));
        }
        assertThat(re.matcher("/api/platform/invite/abc").replaceAll(replacement)).isEqualTo("/api/platform/invite/REDACTED");
    }

    @Test
    void redirectLocationHidesLinkValuesAndAllQueryValues() throws Exception {
        String[] f = regexpFilter(text(), "resp_headers>Location");
        Pattern re = Pattern.compile(f[0]);
        String replacement = goToJava(f[1]);
        for (String[] c : new String[][] {
                {"https://objects.githubusercontent.com/s?sig=1&X-Amz-Credential=AK/2/x",
                        "https://objects.githubusercontent.com/s?sig=REDACTED&X-Amz-Credential=REDACTED"},
                {"/admin/reset/tok", "/admin/reset/REDACTED"},
                {"/admin/invite/abc/next?t=1", "/admin/invite/REDACTED/next?t=REDACTED"},
                {"/login", "/login"},
                {"/orders/15", "/orders/15"},
        }) {
            assertThat(re.matcher(c[0]).replaceAll(replacement)).as(c[0]).isEqualTo(c[1]);
        }
    }

    @Test
    void oneTimeLinkPagesSendNoReferrer() throws Exception {
        assertThat(text()).contains("/admin/invite/*").contains("/admin/reset/*").contains("/api/platform/invite/*")
                .contains("/api/platform/password/reset/*").contains("Referrer-Policy \"no-referrer\"");
    }

    @Test
    void caddyImageIsPinnedTheSameEverywhere() throws Exception {
        Pattern pinned = Pattern.compile("caddy:(\\d+\\.\\d+\\.\\d+)\\b");
        Set<String> versions = new LinkedHashSet<>();
        for (Path p : new Path[] {Path.of("..", "deploy", "docker-compose.yml"), Path.of("..", ".github", "workflows", "docker.yml")}) {
            String s = Files.readString(p);
            assertThat(s).as(p + ": suzuvchi «caddy:2» tegi").doesNotContainPattern("caddy:2(?![.\\d])");
            Matcher m = pinned.matcher(s);
            assertThat(m.find()).as(p + ": aniq caddy versiyasi").isTrue();
            versions.add(m.group(1));
        }
        assertThat(versions).as("compose va CI bir xil versiyada").hasSize(1);
    }
}
