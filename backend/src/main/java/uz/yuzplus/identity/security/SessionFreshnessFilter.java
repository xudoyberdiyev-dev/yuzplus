package uz.yuzplus.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * XV-4 (egasi 08.12.2026): brauzer sessiyasi har soʻrovda tekshiriladi.
 * <ul>
 *   <li>Mutlaq muddat — dastlabki kirishdan (kompaniya almashtirish muddatni yangilamaydi) {@code sessionMaxHours} soat (Sozlamalar → Xavfsizlik, standart 12) oʻtsa,
 *       faollikdan qatʼi nazar bekor qilinadi (soʻrov anonim davom etadi → 401).</li>
 *   <li>Ruxsatlar — xodim rolining {@code perm_version} sessiyadagi qiymatdan farq qilsa (rol ruxsatlari yoki doirasi
 *       oʻzgargan), principal bazadan qayta oʻqiladi va sessiyaga yoziladi: ruxsat olib tashlansa — darhol kuchga kiradi.</li>
 *   <li>Hisob — xodim bazadan ID boʻyicha tekshiriladi: topilmasa, faol boʻlmasa, logini yoki paroli kirishdan keyin
 *       oʻzgargan boʻlsa — seans yopiladi (401). Rol, filial yoki doirasi oʻzgargan boʻlsa — principal qayta oʻqiladi.</li>
 * </ul>
 * Mobil ilova (Bearer token) — har soʻrovda bazadan oʻqiladi, bu filtrga tushmaydi.
 */
class SessionFreshnessFilter extends OncePerRequestFilter {

    private final AuthService auth;
    private final SessionPermStamp stamps;
    private final SecurityContextRepository contextRepository;
    private final SystemSettings settings;
    private final Clock clock;

    SessionFreshnessFilter(AuthService auth, SessionPermStamp stamps, SecurityContextRepository contextRepository, SystemSettings settings,
            Clock clock) {
        this.auth = auth;
        this.stamps = stamps;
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
        // yosh — dastlabki kirishdan (kompaniya almashtirilganda meros yosh bilan; {@link SessionAge})
        if (SessionAge.ageMs(session, clock.millis()) > maxMs) {
            end(session);
            chain.doFilter(request, response);
            return;
        }
        // SA5-2: nomidan kirish seansi — ruxsatlar seans boshida qatʼiy (qayta oʻqilsa haqiqiy xodim seansiga aylanardi); yaroqlilik SupportSessionFilter’da
        if (session.getAttribute(uz.yuzplus.identity.company.SupportAccess.SESSION_ATTR) != null) {
            chain.doFilter(request, response);
            return;
        }
        Optional<SessionPermStamp.State> found = stamps.state(p.id());
        if (found.isEmpty() || "BLOCKED".equals(found.get().status())) {
            end(session);
            chain.doFilter(request, response);
            return;
        }
        SessionPermStamp.State state = found.get();
        if (!state.matches(p, session.getAttribute(SessionPermStamp.PASSWORD_ATTR))) {
            if (state.justChanged()) {
                // shu seansning oʻzi login/parolni almashtirayotgan boʻlishi mumkin (parallel soʻrov) — soʻrov rad, seans oʻchirilmaydi
                SecurityContextHolder.clearContext();
            } else {
                end(session);
            }
            chain.doFilter(request, response);
            return;
        }
        Object stored = session.getAttribute(SessionPermStamp.ATTR);
        if (!Long.valueOf(state.permVersion()).equals(stored) || !state.sameScope(p)) {
            try {
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(auth.reload(p.id()));
                SecurityContextHolder.setContext(context);
                contextRepository.saveContext(context, request, response);
                // Versiya kirishda yozilgan boʻlsa — faqat yangilanadi; yoʻq boʻlsa (oʻzgarishdan oldingi sessiya) yangi atribut
                // qoʻshilmaydi (parallel soʻrovlarda toʻqnashuv) — bunday sessiya har soʻrovda bazadan oʻqiladi, muddati tugaguncha.
                if (stored != null) {
                    session.setAttribute(SessionPermStamp.ATTR, state.permVersion());
                }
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
