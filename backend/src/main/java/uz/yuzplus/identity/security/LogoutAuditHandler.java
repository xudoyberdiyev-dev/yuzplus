package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import uz.yuzplus.identity.company.SupportAccess;

/**
 * Brauzerdan chiqish auditga yoziladi ({@code auth.logout}; kirish — {@code auth.login}). Yordam seansi oʻz yozuvi bilan
 * ({@link SupportLogoutHandler}). Jurnal xatosi chiqishni toʻxtatmaydi — seans baribir yopiladi.
 */
class LogoutAuditHandler implements LogoutHandler {

    private static final Logger log = LoggerFactory.getLogger(LogoutAuditHandler.class);

    private final AuthService auth;

    LogoutAuditHandler(AuthService auth) {
        this.auth = auth;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof YuzplusPrincipal p)) {
            return;
        }
        var session = request.getSession(false);
        if (session != null && session.getAttribute(SupportAccess.SESSION_ATTR) != null) {
            return;
        }
        try {
            auth.recordLogout(p);
        } catch (RuntimeException e) {
            log.warn("Chiqish auditga yozilmadi (xodim {}): {}", p.id(), e.getClass().getSimpleName());
        }
    }
}
