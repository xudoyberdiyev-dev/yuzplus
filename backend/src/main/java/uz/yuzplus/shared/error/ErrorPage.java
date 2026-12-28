package uz.yuzplus.shared.error;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.MessageSource;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import org.springframework.web.util.HtmlUtils;

/**
 * Brauzer oynasida ochilgan fayl havolasi (PDF, rasm) xato bersa — {@link GlobalExceptionHandler} ning ProblemDetail javobi xom JSON
 * emas, sodda HTML sahifa boʻlib koʻrinadi (nima boʻldi + nima qilish kerak, foydalanuvchi tilida). Holat kodi va sarlavhalar oʻzgarmaydi.
 * <p>Faqat brauzer navigatsiyasida ({@link #navigation}); {@code fetch}, mobil ilova va boshqa API mijozlari JSON oladi.
 * <p>Sahifada skript, havola va soʻrovdan olingan qiymat yoʻq; barcha matn escape qilinadi, keshlanmaydi.
 */
@ControllerAdvice
class ErrorPage implements ResponseBodyAdvice<Object> {

    private static final String CSP = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    private final MessageSource messages;
    private final LocaleResolver locales;

    ErrorPage(MessageSource messages, LocaleResolver locales) {
        this.messages = messages;
        this.locales = locales;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return ProblemDetail.class.isAssignableFrom(returnType.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType selectedContentType,
            Class<? extends HttpMessageConverter<?>> selectedConverterType,
            ServerHttpRequest request,
            ServerHttpResponse response) {
        if (!(body instanceof ProblemDetail problem)
                || !(request instanceof ServletServerHttpRequest req)
                || !(response instanceof ServletServerHttpResponse res)
                || !navigation(req.getServletRequest())) {
            return body;
        }
        HttpServletResponse out = res.getServletResponse();
        // Til — cookie boʻyicha: xavfsizlik filtrlarida LocaleContextHolder hali Accept-Language tilida boʻlishi mumkin
        Locale locale = locales.resolveLocale(req.getServletRequest());
        byte[] html = html(problem, out.getHeader(HttpHeaders.RETRY_AFTER), locale).getBytes(StandardCharsets.UTF_8);
        out.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        out.setHeader("Content-Security-Policy", CSP);
        out.setHeader("X-Content-Type-Options", "nosniff");
        out.setContentType("text/html;charset=UTF-8");
        try {
            out.getOutputStream().write(html);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return null; // javob yozildi — konverter ishlamaydi
    }

    /** Brauzer manzilni oynada ochyapti: GET, {@code Accept} da {@code text/html}, {@code Sec-Fetch-Mode} (boʻlsa) — navigate. */
    static boolean navigation(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        String mode = request.getHeader("Sec-Fetch-Mode");
        return "GET".equals(request.getMethod())
                && accept != null
                && accept.toLowerCase(Locale.ROOT).contains(MediaType.TEXT_HTML_VALUE)
                && (mode == null || "navigate".equals(mode));
    }

    String html(ProblemDetail problem, String retryAfter, Locale locale) {
        String title = switch (problem.getStatus()) {
            case 401 -> text("error.page.unauthorized", locale);
            case 403 -> text("error.page.forbidden", locale);
            case 429 -> text("error.page.tooMany", locale);
            case 503 -> text("error.page.unavailable", locale);
            default -> text("error.page.failed", locale);
        };
        Long retry = retryAfter != null && retryAfter.matches("\\d{1,6}") ? Long.valueOf(retryAfter) : null;
        String detail = switch (problem.getStatus()) {
            case 429 -> retry != null ? text("error.page.retryIn", locale, retryAfter) : detail(problem, locale);
            case 503 -> unavailable(problem, retry, locale);
            default -> detail(problem, locale);
        };
        return """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s</title>
                <style>:root{color-scheme:light dark}body{font:16px/1.5 system-ui,sans-serif;max-width:32rem;margin:20vh auto 0;padding:0 1rem}h1{font-size:1.5rem;line-height:1.3}</style>
                </head>
                <body>
                <main role="alert">
                <h1>%s</h1>
                <p>%s</p>
                </main>
                </body>
                </html>
                """.formatted(escape(locale.toLanguageTag()), escape(title), escape(title), escape(detail));
    }

    /**
     * 503 (texnik ishlar, xizmat vaqtincha ishlamayapti): texnik ishlar oynasida — server matni (tugash vaqti bilan);
     * aks holda {@code Retry-After} boʻyicha («N soniyadan» / «taxminan N daqiqadan keyin yangilang»), u ham boʻlmasa — umumiy matn.
     */
    private String unavailable(ProblemDetail problem, Long retry, Locale locale) {
        Map<String, Object> properties = problem.getProperties();
        boolean maintenance = properties != null && "maintenance.active".equals(properties.get("code"));
        if (maintenance && problem.getDetail() != null && !problem.getDetail().isBlank()) {
            return problem.getDetail();
        }
        if (retry != null) {
            return retry < 60
                    ? text("error.page.unavailableRetrySeconds", locale, retry.toString())
                    : text("error.page.unavailableRetryMinutes", locale, Long.toString((retry + 59) / 60));
        }
        return text("error.page.unavailableText", locale);
    }

    /** Xato matni sahifa tilida: oʻrinbosarsiz kalit qayta oʻqiladi, aks holda — ProblemDetail dagi tayyor matn. */
    private String detail(ProblemDetail problem, Locale locale) {
        Map<String, Object> properties = problem.getProperties();
        if (properties != null && properties.get("code") instanceof String code) {
            String pattern = messages.getMessage(code, null, "", locale);
            if (pattern != null && !pattern.isEmpty() && !pattern.contains("{")) {
                return pattern;
            }
        }
        return problem.getDetail() == null ? "" : problem.getDetail();
    }

    private String text(String key, Locale locale, Object... args) {
        return messages.getMessage(key, args, locale);
    }

    private static String escape(String s) {
        return HtmlUtils.htmlEscape(s, "UTF-8");
    }
}
