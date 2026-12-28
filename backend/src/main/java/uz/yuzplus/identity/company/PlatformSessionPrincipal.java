package uz.yuzplus.identity.company;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.web.PlatformPrincipal;

/**
 * Ogʻir soʻrovlar chegarasi uchun super admin kaliti: sessiyadagi platforma hisobi (faqat toʻliq kirish — parol + 2FA —
 * yozadi, seans kaliti bilan birga). Soʻrov parametri yoki sarlavhasidan olinmaydi.
 */
@Component
class PlatformSessionPrincipal implements PlatformPrincipal {

    @Override
    public Optional<Long> currentAccount(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null || !(s.getAttribute(PlatformAdmins.SESSION_ATTR) instanceof Long id)
                || !(s.getAttribute(PlatformAdmins.KEY_ATTR) instanceof String)) {
            return Optional.empty();
        }
        return Optional.of(id);
    }
}
