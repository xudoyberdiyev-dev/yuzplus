package uz.yuzplus.shared.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Har HTTP soʻrovga kompaniya konteksti (SA0-1). Eng birinchi filtr — sessiya (Spring Session JDBC) va xavfsizlik
 * filtrlaridan oldin, chunki ular ham bazaga murojaat qiladi.
 *
 * <p>SA0-1: bazada bitta kompaniya — har soʻrov 1-kompaniyada. SA0-3 da kompaniya sessiyadagi aʼzolikdan aniqlanadi.
 */
class TenantFilter extends OncePerRequestFilter implements Ordered {

    private final Tenants tenants;

    TenantFilter(Tenants tenants) {
        this.tenants = tenants;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Tenant previous = TenantContext.current().orElse(null);
        TenantContext.set(resolve());
        try {
            chain.doFilter(request, response);
        } finally {
            TenantContext.set(previous);
        }
    }

    private Tenant resolve() {
        return tenants.active().getFirst();
    }
}
