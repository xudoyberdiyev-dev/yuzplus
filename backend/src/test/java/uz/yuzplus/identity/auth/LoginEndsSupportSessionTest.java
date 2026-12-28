package uz.yuzplus.identity.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import uz.yuzplus.identity.company.PlatformAdmins;
import uz.yuzplus.identity.company.SupportAccess;
import uz.yuzplus.identity.role.Roles;
import uz.yuzplus.identity.security.AuthService;
import uz.yuzplus.identity.security.SessionPermStamp;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;

/**
 * SA5-2: shu brauzerda ochiq «Kompaniya nomidan kirish» seansi oddiy kirish bilan yopilsa — {@code supportAccess.end} («REPLACED»,
 * boshqa yopilish yoʻllaridagidek). Yopish xatosi kirishni toʻxtatmaydi. (HTTP orqali bu yoʻl yordam seansi filtrida yopiq — himoya qatlami.)
 */
class LoginEndsSupportSessionTest {

    private final AuthService auth = mock(AuthService.class);
    private final PlatformDirectory directory = mock(PlatformDirectory.class);
    private final SupportAccess support = mock(SupportAccess.class);
    private final AuthController controller = new AuthController(auth, mock(SecurityContextRepository.class),
            mock(SessionAuthenticationStrategy.class), mock(Roles.class), mock(SystemSettings.class), mock(SessionPermStamp.class), directory,
            mock(MeFactory.class), java.time.Clock.systemUTC(), mock(PlatformAdmins.class), support);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest requestWith(Object supportAttr) {
        var principal = new YuzplusPrincipal(7L, "xodim", "Xodim", "OPERATOR", "Operator", null, false, Set.of(), false);
        when(auth.login("xodim", "parol")).thenReturn(UsernamePasswordAuthenticationToken.authenticated(principal, null, java.util.List.of()));
        when(directory.forLogin("xodim")).thenReturn(Tenant.DEFAULT);
        var request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr("10.9.8.7");
        var old = new MockHttpSession();
        if (supportAttr != null) {
            old.setAttribute(SupportAccess.SESSION_ATTR, supportAttr);
        }
        request.setSession(old);
        return request;
    }

    @Test
    void loginEndsOpenSupportSession() {
        var request = requestWith(42L);
        var old = (MockHttpSession) request.getSession(false);
        controller.login(new LoginRequest("xodim", "parol"), request, new MockHttpServletResponse());
        verify(support).end(42L, "REPLACED", "10.9.8.7");
        assertThat(old.isInvalid()).isTrue();
        assertThat(request.getSession(false)).isNotSameAs(old);
    }

    @Test
    void supportEndFailureDoesNotBlockLogin() {
        var request = requestWith(43L);
        var old = (MockHttpSession) request.getSession(false);
        doThrow(new IllegalStateException("audit")).when(support).end(eq(43L), anyString(), anyString());
        controller.login(new LoginRequest("xodim", "parol"), request, new MockHttpServletResponse());
        assertThat(old.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void plainSessionNoSupportEnd() {
        var request = requestWith(null);
        controller.login(new LoginRequest("xodim", "parol"), request, new MockHttpServletResponse());
        verify(support, never()).end(anyLong(), anyString(), anyString());
    }
}
