package uz.yuzplus.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.LocaleResolver;
import uz.yuzplus.identity.company.MaintenanceGate;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * SA6-5: texnik ishlar rejimi yoqilganda kompaniyalar ERP’ga (veb kirish, ochiq sessiya), haydovchi ilovasiga (mobil kirish va token),
 * televizor ekraniga va boshqa barcha API ga kira olmaydi — 503 {@code maintenance.active} (foydalanuvchi tilida, tugash vaqti bilan).
 *
 * <p><b>Ruxsat roʻyxati</b> (qolgani yopiq — yangi yoʻl qoʻshilsa ham avtomatik yopiladi): platforma paneli {@code /api/platform/**},
 * CSRF tokeni, chiqish, faqat holat tekshiruvi {@code /actuator/health} (qolgan actuator — kompaniya ruxsati bilan, yopiq),
 * Telegram webhook (Telegram 200 olmasa qayta yuboradi — rejimda {@code TelegramApprovals.handle} hech qanday amal bajarmaydi,
 * faqat sababini aytadi), xato sahifasi. Filtr autentifikatsiyadan
 * <b>oldin</b> va undan mustaqil — sessiya, mobil token yoki ekran kaliti uni chetlab oʻta olmaydi. Yoʻl Spring Security firewall’idan
 * oʻtgan (normallashtirilgan, {@code ..}/{@code ;} rad etilgan) URI boʻyicha, kontekst yoʻlisiz.
 */
class MaintenanceFilter extends OncePerRequestFilter {

    private static final List<String> OPEN_PREFIXES = List.of("/api/platform/", "/actuator/health/");
    private static final List<String> OPEN_EXACT = List.of("/api/platform", "/api/auth/csrf", "/api/auth/logout", "/actuator/health",
            "/api/telegram/webhook", "/error");
    private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm").withZone(ZoneId.of("Asia/Tashkent"));

    private final MaintenanceGate gate;
    private final LocaleResolver locales;
    private final HandlerExceptionResolver resolver;

    MaintenanceFilter(MaintenanceGate gate, LocaleResolver locales, HandlerExceptionResolver resolver) {
        this.gate = gate;
        this.locales = locales;
        this.resolver = resolver;
    }

    static boolean open(String path) {
        return OPEN_EXACT.contains(path) || OPEN_PREFIXES.stream().anyMatch(path::startsWith);
    }

    /** Kompaniyalarga matn foydalanuvchi tilida: ru (boʻlmasa — oʻzbekcha), uz-Cyrl — lotinchadan transliteratsiya. */
    static String localized(MaintenanceGate.Window w, java.util.Locale locale) {
        if ("ru".equals(locale.getLanguage()) && w.messageRu() != null) {
            return w.messageRu();
        }
        return "Cyrl".equals(locale.getScript()) ? uz.yuzplus.shared.text.UzTranslit.toCyrl(w.messageLatn()) : w.messageLatn();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<MaintenanceGate.Window> on = gate.active();
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (on.isEmpty() || open(path)) {
            chain.doFilter(request, response);
            return;
        }
        Instant ends = on.get().endsAt();
        long retry = Math.max(1, Duration.between(Instant.now(), ends).toSeconds());
        response.setHeader("Retry-After", Long.toString(retry));
        // Filtrda LocaleContext — Accept-Language; foydalanuvchi tanlagan til esa YUZPLUS_LOCALE cookie’da (LocaleConfig)
        LocaleContext previous = LocaleContextHolder.getLocaleContext();
        LocaleContextHolder.setLocale(locales.resolveLocale(request));
        try {
            MaintenanceGate.Window w = on.get();
            java.util.Locale locale = LocaleContextHolder.getLocale();
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("message", localized(w, locale));
            if (w.messageRu() != null) {
                info.put("messageRu", w.messageRu());
            }
            info.put("startsAt", w.startsAt().toString());
            info.put("endsAt", ends.toString());
            resolver.resolveException(request, response, null,
                    new YuzplusException(HttpStatus.SERVICE_UNAVAILABLE, "maintenance.active", UNTIL.format(ends))
                            .withProperties(Map.of("maintenance", info)));
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }
}
