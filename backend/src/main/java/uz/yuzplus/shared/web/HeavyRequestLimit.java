package uz.yuzplus.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * XV-15: ogʻir soʻrovlar (Excel/ZIP eksport, hisobot fayllari, mahsulotlar Excel importi) — foydalanuvchiga daqiqasiga {@value #PER_MINUTE} tagacha.
 * Oddiy ishda yetarli (bitta hujjatni chop etish — 1 soʻrov), lekin skript bilan serverni band qilib boʻlmaydi.
 */
class HeavyRequestLimit implements HandlerInterceptor {

    static final int PER_MINUTE = 60;
    static final Pattern HEAVY =
            Pattern.compile("^/api/(.*(/export|/export-selected|/verify-export|/xlsx|\\.xlsx|/zip)|products/import(/read)?)$");

    private final RateLimits limits;

    HeavyRequestLimit(RateLimits limits) {
        this.limits = limits;
    }

    static boolean heavy(String uri) {
        return uri != null && HEAVY.matcher(uri).matches();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!heavy(request.getRequestURI())) {
            return true;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return true;
        }
        if (!limits.tryAcquire("heavy", auth.getName(), PER_MINUTE)) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "error.tooManyRequests");
        }
        return true;
    }
}
