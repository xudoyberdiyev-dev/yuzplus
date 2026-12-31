package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import uz.yuzplus.identity.company.SupportAccess;

/**
 * SA5-2: chiqishda «Kompaniya nomidan kirish» seansi «LOGOUT» sababi bilan yopiladi (sessiya bekor qilinishidan oldin). Xatosi chiqishni
 * toʻxtatmaydi — sessiya baribir bekor qilinadi (keyingi handler’lar ishlaydi).
 */
class SupportLogoutHandler implements LogoutHandler {

    private static final Logger log = LoggerFactory.getLogger(SupportLogoutHandler.class);

    private final SupportAccess access;

    SupportLogoutHandler(SupportAccess access) {
        this.access = access;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        var session = request.getSession(false);
        if (session != null && session.getAttribute(SupportAccess.SESSION_ATTR) instanceof Long id) {
            try {
                access.end(id, "LOGOUT", request.getRemoteAddr());
            } catch (RuntimeException e) {
                log.warn("Yordam seansi {} chiqishda yopilishi yozilmadi: {}", id, e.getClass().getSimpleName());
            }
        }
    }
}
