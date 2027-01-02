package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import uz.yuzplus.shared.error.YuzplusException;

/** Kompaniya sessiyasi faqat bazadan «toʻxtatilgan / yoʻq» tasdiqlansa bekor qilinadi; roʻyxat xatosida — 503, sessiya qoladi. */
class TenantFilterTest {

    private static final Tenant SECOND = new Tenant(2, "c_0002");

    private final AtomicReference<List<Tenant>> rows = new AtomicReference<>();
    private final TenantFilter filter = new TenantFilter(
            new PlatformDirectory(null, new Tenants(TenantTest.companies(rows, new AtomicInteger()), () -> 0), null),
            new AcceptHeaderLocaleResolver(), (request, response, handler, e) -> {
                response.setStatus(((YuzplusException) e).status().value());
                return new ModelAndView();
            });
    private final MockHttpSession session = new MockHttpSession();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final AtomicReference<Tenant> seen = new AtomicReference<>();
    private boolean strictBefore;

    @BeforeEach
    void strict() {
        strictBefore = TenantContext.strict();
        TenantContext.setStrict(true);
        session.setAttribute(TenantFilter.SESSION_ATTR, SECOND.companyId());
    }

    @AfterEach
    void restore() {
        TenantContext.setStrict(strictBefore);
    }

    private void request() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.setSession(session);
        filter.doFilter(request, response, (req, res) -> seen.set(TenantContext.current().orElse(null)));
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void unknownCompaniesKeepSession() throws Exception {
        request();
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(seen.get()).as("soʻrov davom etmaydi").isNull();
        assertThat(session.isInvalid()).isFalse();
    }

    @Test
    void activeCompanyIsSet() throws Exception {
        rows.set(List.of(Tenant.DEFAULT, SECOND));
        request();
        assertThat(seen.get()).isEqualTo(SECOND);
        assertThat(session.isInvalid()).isFalse();
    }

    @Test
    void suspendedCompanyEndsSession() throws Exception {
        rows.set(List.of(Tenant.DEFAULT));
        request();
        assertThat(seen.get()).isEqualTo(Tenant.NONE);
        assertThat(session.isInvalid()).isTrue();
    }
}
