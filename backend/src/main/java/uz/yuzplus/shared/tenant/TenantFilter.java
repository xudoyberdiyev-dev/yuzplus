package uz.yuzplus.shared.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import org.springframework.core.Ordered;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Har HTTP soʻrovga kompaniya konteksti. Sessiya filtridan (sessiyalar {@code platform} da — kompaniyaga bogʻliq emas)
 * keyin, xavfsizlik filtrlaridan oldin.
 *
 * <ul>
 *   <li>Sessiyada kompaniya bor ({@link #SESSION_ATTR}, kirishda yoziladi) — oʻsha kompaniya. Kompaniya toʻxtatilgan yoki
 *       yoʻq boʻlsa — sessiya bekor qilinadi va soʻrov boʻsh sxemada davom etadi (fail-closed: hech qachon boshqa
 *       kompaniyaga tushmaydi).</li>
 *   <li>Sessiyada kompaniya yoʻq (kirishdan oldingi soʻrovlar, mobil token) — 1-kompaniya; kirish va mobil token
 *       oʻz kompaniyasini {@link PlatformDirectory} orqali oʻzi oʻrnatadi.</li>
 * </ul>
 */
public class TenantFilter extends OncePerRequestFilter implements Ordered {

    /** Sessiyadagi kompaniya id si (Long). */
    public static final String SESSION_ATTR = "YUZPLUS_COMPANY";

    private final PlatformDirectory directory;

    TenantFilter(PlatformDirectory directory) {
        this.directory = directory;
    }

    @Override
    public int getOrder() {
        return SessionRepositoryFilter.DEFAULT_ORDER + 1;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Tenant previous = TenantContext.current().orElse(null);
        boolean previousUnresolved = TenantContext.unresolved();
        HttpSession session = request.getSession(false);
        // sessiyada kompaniya yoʻq — DEFAULT faqat oʻrinbosar (xato jurnali uni kompaniyaga yozmaydi, SystemErrors)
        // YUZPLUS_COMPANY atributisiz eski (SA0 dan oldingi) sessiyalar ham shu yerga tushadi: xatolari platforma jurnaliga yoziladi
        boolean noCompany = !((session == null ? null : session.getAttribute(SESSION_ATTR)) instanceof Long);
        TenantContext.set(resolve(request));
        TenantContext.setUnresolved(noCompany);
        try {
            chain.doFilter(request, response);
        } finally {
            TenantContext.set(previous);
            TenantContext.setUnresolved(previousUnresolved);
        }
    }

    private Tenant resolve(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object id = session == null ? null : session.getAttribute(SESSION_ATTR);
        if (!(id instanceof Long companyId)) {
            return Tenant.DEFAULT;
        }
        Optional<Tenant> t = directory.activeById(companyId);
        if (t.isEmpty()) {
            session.invalidate();
            return Tenant.NONE;
        }
        return t.get();
    }
}
