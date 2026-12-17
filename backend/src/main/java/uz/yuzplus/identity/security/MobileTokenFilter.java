package uz.yuzplus.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * {@code Authorization: Bearer <qurilma tokeni>} — haydovchi mobil ilovasi (M2). Sessiya yaratilmaydi: kontekst faqat
 * shu soʻrov uchun. Token yaroqsiz boʻlsa — 401 {@code mobile.tokenInvalid} (ilova login ekraniga qaytadi).
 */
class MobileTokenFilter extends OncePerRequestFilter {

    private final MobileTokens tokens;
    private final HandlerExceptionResolver resolver;

    private final PlatformDirectory directory;

    MobileTokenFilter(MobileTokens tokens, HandlerExceptionResolver resolver, PlatformDirectory directory) {
        this.directory = directory;
        this.tokens = tokens;
        this.resolver = resolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = MobileTokens.bearer(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (token == null) {
            chain.doFilter(request, response);
            return;
        }
        // SA0-3: token qaysi kompaniyaniki — platforma yoʻnaltirishidan; qolgan soʻrov shu kompaniyada
        TenantContext.Scope scope = TenantContext.enter(directory.forDeviceToken(MobileTokens.hash(token)));
        try {
            authenticated(token, request, response, chain);
        } finally {
            scope.close();
        }
    }

    private void authenticated(String token, HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = tokens.authenticate(token);
        if (authentication.isEmpty()) {
            resolver.resolveException(request, response, null, YuzplusException.unauthorized("mobile.tokenInvalid"));
            return;
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication.get());
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            // Bearer soʻrovida sessiya kerak emas — tasodifan yaratilgan boʻlsa, saqlanmasin
            var session = request.getSession(false);
            if (session != null && session.isNew()) {
                session.invalidate();
            }
        }
    }
}
