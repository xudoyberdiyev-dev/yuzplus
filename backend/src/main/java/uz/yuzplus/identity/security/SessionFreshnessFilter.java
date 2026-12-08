package uz.yuzplus.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * XV-4 (egasi 08.12.2026): brauzer sessiyasi har soʻrovda tekshiriladi.
 * <ul>
 *   <li>Mutlaq muddat — sessiya yaratilganidan {@code sessionMaxHours} soat (Sozlamalar → Xavfsizlik, standart 12) oʻtsa,
 *       faollikdan qatʼi nazar bekor qilinadi (soʻrov anonim davom etadi → 401).</li>
 *   <li>Ruxsatlar — xodim rolining {@code perm_version} sessiyadagi qiymatdan farq qilsa (rol ruxsatlari yoki doirasi
 *       oʻzgargan), principal bazadan qayta oʻqiladi va sessiyaga yoziladi: ruxsat olib tashlansa — darhol kuchga kiradi.</li>
 * </ul>
 * Mobil ilova (Bearer token) — har soʻrovda bazadan oʻqiladi, bu filtrga tushmaydi.
 */
class SessionFreshnessFilter extends OncePerRequestFilter {

    static final String PERM_STAMP = "yuzplus.permStamp";

    private final AuthService auth;
    private final JdbcClient jdbc;
    private final SecurityContextRepository contextRepository;
    private final SystemSettings settings;
    private final Clock clock;

    SessionFreshnessFilter(AuthService auth, JdbcClient jdbc, SecurityContextRepository contextRepository, SystemSettings settings, Clock clock) {
        this.auth = auth;
        this.jdbc = jdbc;
        this.contextRepository = contextRepository;
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        var current = SecurityContextHolder.getContext().getAuthentication();
        if (session == null || MobileTokens.bearer(request.getHeader("Authorization")) != null
                || current == null || !(current.getPrincipal() instanceof YuzplusPrincipal p)) {
            chain.doFilter(request, response);
            return;
        }
        long maxMs = settings.intValue(SettingKey.sessionMaxHours) * 3_600_000L;
        if (clock.millis() - session.getCreationTime() > maxMs) {
            end(session);
            chain.doFilter(request, response);
            return;
        }
        Optional<Long> version = jdbc.sql("SELECT perm_version FROM role WHERE code = :c")
                .param("c", p.roleCode())
                .query(Long.class)
                .optional();
        if (version.isPresent() && !version.get().equals(session.getAttribute(PERM_STAMP))) {
            try {
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(auth.reload(p.id()));
                SecurityContextHolder.setContext(context);
                contextRepository.saveContext(context, request, response);
                session.setAttribute(PERM_STAMP, version.get());
            } catch (YuzplusException e) {
                end(session);
            }
        }
        chain.doFilter(request, response);
    }

    private static void end(HttpSession session) {
        try {
            session.invalidate();
        } catch (IllegalStateException ignored) {
            // allaqachon bekor qilingan
        }
        SecurityContextHolder.clearContext();
    }
}
