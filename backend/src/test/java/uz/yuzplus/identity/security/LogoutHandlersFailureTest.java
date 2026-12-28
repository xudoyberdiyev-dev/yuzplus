package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import uz.yuzplus.identity.company.SupportAccess;

/** Chiqish handler’lari: yordam seansini yopish yoki chiqish auditi yiqilsa ham xato tashlanmaydi — chiqish (sessiyani bekor qilish) davom etadi. */
class LogoutHandlersFailureTest {

    private static final YuzplusPrincipal P = new YuzplusPrincipal(5L, "xodim", "Xodim", "OPERATOR", "Operator", null, false, Set.of(), false);

    @Test
    void supportEndFailureDoesNotStopLogout() {
        SupportAccess access = mock(SupportAccess.class);
        doThrow(new IllegalStateException("audit")).when(access).end(anyLong(), anyString(), any());
        var request = new MockHttpServletRequest("POST", "/api/auth/logout");
        var session = new MockHttpSession();
        session.setAttribute(SupportAccess.SESSION_ATTR, 11L);
        request.setSession(session);
        assertThatCode(() -> new SupportLogoutHandler(access).logout(request, new MockHttpServletResponse(), null)).doesNotThrowAnyException();
        verify(access).end(11L, "LOGOUT", request.getRemoteAddr());
    }

    @Test
    void logoutAuditFailureDoesNotStopLogout() {
        AuthService auth = mock(AuthService.class);
        doThrow(new IllegalStateException("audit")).when(auth).recordLogout(any());
        var request = new MockHttpServletRequest("POST", "/api/auth/logout");
        request.setSession(new MockHttpSession());
        var authentication = UsernamePasswordAuthenticationToken.authenticated(P, null, java.util.List.of());
        assertThatCode(() -> new LogoutAuditHandler(auth).logout(request, new MockHttpServletResponse(), authentication))
                .doesNotThrowAnyException();
        verify(auth).recordLogout(P);
    }
}
