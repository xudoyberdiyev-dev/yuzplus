package uz.yuzplus.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TVM-1: {@code X-Screen-Key: <ekran kaliti>} — televizor ekrani. Faqat {@code /api/screen/**} da qabul qilinadi; boshqa yoʻlda
 * sarlavha eʼtiborga olinmaydi (kalit boshqa hech bir API'ga kirmaydi). Sessiya yaratilmaydi, kontekst faqat shu soʻrov uchun.
 * Kalit yaroqsiz, bekor qilingan yoki yaratuvchisi bloklangan / ruxsati olingan — 401 {@code screen.keyInvalid}; «Yangi imkoniyatlar» kaliti oʻchiq — 403 {@code feature.off}.
 */
class ScreenKeyFilter extends OncePerRequestFilter {

    static final String PATH = "/api/screen/";

    private final ScreenKeys keys;
    private final HandlerExceptionResolver resolver;
    private final PlatformDirectory directory;
    private final Features features;

    ScreenKeyFilter(ScreenKeys keys, HandlerExceptionResolver resolver, PlatformDirectory directory, Features features) {
        this.keys = keys;
        this.resolver = resolver;
        this.directory = directory;
        this.features = features;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = request.getHeader(ScreenKeys.HEADER);
        if (token == null || token.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        // Kalit qaysi kompaniyaniki — tokendan; qidiruv faqat shu kompaniya sxemasida (kompaniya devori)
        Optional<Tenant> tenant;
        try {
            tenant = ScreenKeys.companyOf(token.strip()).flatMap(directory::activeById);
        } catch (YuzplusException e) {
            resolver.resolveException(request, response, null, e); // kompaniyalar roʻyxati nomaʼlum — 503, kalit «yaroqsiz» emas
            return;
        }
        if (tenant.isEmpty()) {
            resolver.resolveException(request, response, null, YuzplusException.unauthorized("screen.keyInvalid"));
            return;
        }
        TenantContext.Scope scope = TenantContext.enter(tenant.get());
        try {
            authenticated(token.strip(), request, response, chain);
        } finally {
            scope.close();
        }
    }

    private void authenticated(String token, HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Avval kalitning oʻzi: notoʻgʻri kalitga sozlama holatidan qatʼi nazar bir xil javob
        var screen = keys.resolve(token);
        if (screen.isEmpty()) {
            resolver.resolveException(request, response, null, YuzplusException.unauthorized("screen.keyInvalid"));
            return;
        }
        if (!features.isOn(Feature.NEW_FEATURES)) {
            resolver.resolveException(request, response, null, YuzplusException.forbidden("feature.off"));
            return;
        }
        // Ishlatish (last_used_at, audit) — faqat barcha tekshiruvdan keyin: oʻchiq sozlamada kalit «ishlatilgan» boʻlmaydi
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(keys.use(screen.get()));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            var session = request.getSession(false);
            if (session != null && session.isNew()) {
                session.invalidate();
            }
        }
    }
}
