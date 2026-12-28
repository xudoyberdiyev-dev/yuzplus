package uz.yuzplus.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;

/**
 * Super admin (platforma paneli, {@code /api/platform/**}) soʻrovining egasi. Platforma yoʻllari Spring Security da
 * {@code permitAll} (ruxsat har metodda {@code @platformAdmins.can(..)}) — shuning uchun ularda {@code Authentication}
 * super adminni bildirmaydi; kalit faqat server yozadigan sessiya atributidan (kirish + 2FA dan keyin) olinadi.
 */
public interface PlatformPrincipal {

    /** Joriy soʻrovning super admin hisob id si; sessiyada yoʻq — boʻsh. */
    Optional<Long> currentAccount(HttpServletRequest request);
}
