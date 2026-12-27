package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import uz.yuzplus.identity.company.SupportAccess;

/** SA5-2: chiqishda «Kompaniya nomidan kirish» seansi «LOGOUT» sababi bilan yopiladi (sessiya bekor qilinishidan oldin). */
class SupportLogoutHandler implements LogoutHandler {

    private final SupportAccess access;

    SupportLogoutHandler(SupportAccess access) {
        this.access = access;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        var session = request.getSession(false);
        if (session != null && session.getAttribute(SupportAccess.SESSION_ATTR) instanceof Long id) {
            access.end(id, "LOGOUT", request.getRemoteAddr());
        }
    }
}
