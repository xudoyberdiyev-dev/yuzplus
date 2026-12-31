package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.i18n.FixedLocaleResolver;

/** Brauzer oynasidagi xato sahifasi: matn uch tilda, escape, navigatsiyani aniqlash. */
class ErrorPageTest {

    private static final Locale UZ = Locale.forLanguageTag("uz-Latn");
    private static final String BROWSER = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    private final ErrorPage page = new ErrorPage(messages(), new FixedLocaleResolver(UZ));

    private static ResourceBundleMessageSource messages() {
        ResourceBundleMessageSource m = new ResourceBundleMessageSource();
        m.setBasename("messages");
        m.setDefaultEncoding("UTF-8");
        m.setFallbackToSystemLocale(false);
        return m;
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setProperty("code", code);
        return pd;
    }

    @Test
    void retryAfterInThreeLanguages() {
        ProblemDetail pd = problem(HttpStatus.TOO_MANY_REQUESTS, "error.tooManyRequests", "x");
        assertThat(page.html(pd, "42", UZ)).contains("42 soniyadan keyin qayta urining").contains("lang=\"uz-Latn\"");
        assertThat(page.html(pd, "42", Locale.forLanguageTag("uz-Cyrl"))).contains("42 сониядан кейин қайта урининг");
        assertThat(page.html(pd, "42", Locale.forLanguageTag("ru"))).contains("через 42 с");
        // Sarlavha yoʻq yoki son emas — server matni, sarlavha qiymati sahifaga tushmaydi
        assertThat(page.html(pd, null, UZ)).contains("Bir daqiqadan keyin");
        assertThat(page.html(pd, "<script>", UZ)).contains("Bir daqiqadan keyin").doesNotContain("<script");
    }

    @Test
    void serviceUnavailableHasOwnTitleAndUsesRetryAfter() {
        ProblemDetail pd = problem(HttpStatus.SERVICE_UNAVAILABLE, "assistant.unavailable", "x");
        assertThat(page.html(pd, "30", UZ)).contains("<title>Xizmat vaqtincha ishlamayapti</title>")
                .contains("30 soniyadan keyin shu sahifani yangilang").doesNotContain("Soʻrovlar juda koʻp");
        // 61 soniya — yuqoriga yaxlitlanadi: «taxminan 2 daqiqadan»
        assertThat(page.html(pd, "61", UZ)).contains("Taxminan 2 daqiqadan keyin");
        assertThat(page.html(pd, "120", Locale.forLanguageTag("ru"))).contains("Сервис временно недоступен").contains("примерно через 2 мин");
        assertThat(page.html(pd, "5", Locale.forLanguageTag("uz-Cyrl"))).contains("Хизмат вақтинча ишламаяпти").contains("5 сониядан кейин");
        // Sarlavha yoʻq yoki son emas — umumiy matn, qiymat sahifaga tushmaydi
        assertThat(page.html(pd, null, UZ)).contains("Bir necha daqiqadan keyin shu sahifani yangilang");
        assertThat(page.html(pd, "<b>", UZ)).contains("Bir necha daqiqadan keyin").doesNotContain("<b>");
        // Texnik ishlar oynasi — server matni (tugash vaqti bilan), sarlavha 503 niki
        ProblemDetail maintenance = problem(HttpStatus.SERVICE_UNAVAILABLE, "maintenance.active", "Texnik ishlar 18:30 gacha");
        assertThat(page.html(maintenance, "3600", UZ)).contains("Xizmat vaqtincha ishlamayapti").contains("Texnik ishlar 18:30 gacha");
    }

    @Test
    void detailInPageLanguageAndEscaped() {
        // Filtr boshqa tilda tayyorlagan matn oʻrniga — sahifa tilidagi
        assertThat(page.html(problem(HttpStatus.UNAUTHORIZED, "auth.unauthorized", "boshqa til"), null, Locale.forLanguageTag("ru")))
                .contains("Войдите заново")
                .doesNotContain("boshqa til");
        assertThat(page.html(problem(HttpStatus.BAD_REQUEST, "yoq.kalit", "<img src=x onerror=\"a\">"), null, UZ))
                .contains("&lt;img src=x onerror=&quot;a&quot;&gt;")
                .doesNotContain("<img");
    }

    @Test
    void onlyBrowserNavigation() {
        assertThat(ErrorPage.navigation(request("GET", BROWSER, "navigate"))).isTrue();
        assertThat(ErrorPage.navigation(request("GET", BROWSER, null))).isTrue();
        assertThat(ErrorPage.navigation(request("GET", BROWSER, "cors"))).isFalse();
        assertThat(ErrorPage.navigation(request("POST", BROWSER, "navigate"))).isFalse();
        assertThat(ErrorPage.navigation(request("GET", "*/*", "cors"))).isFalse();
        assertThat(ErrorPage.navigation(request("GET", "application/json", null))).isFalse();
        assertThat(ErrorPage.navigation(request("GET", null, null))).isFalse();
    }

    private static MockHttpServletRequest request(String method, String accept, String mode) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, "/api/orders/1/invoice/pdf");
        if (accept != null) {
            r.addHeader("Accept", accept);
        }
        if (mode != null) {
            r.addHeader("Sec-Fetch-Mode", mode);
        }
        return r;
    }
}
