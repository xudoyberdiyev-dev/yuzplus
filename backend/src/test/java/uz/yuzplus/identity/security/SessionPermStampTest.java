package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

/** Kompaniya almashtirishda yangi seans faqat login ham, parol ham seans ochilgandagidek boʻlsa ochiladi. */
class SessionPermStampTest {

    private final SessionPermStamp stamps = new SessionPermStamp(null);

    @Test
    void newSessionOnlyWithUnchangedCredentials() {
        MockHttpSession old = session(SessionPermStamp.passwordStamp("h1"));
        assertThat(stamps.sameCredentials(old, "ali", reloaded("ali", "h1"))).isTrue();
        assertThat(stamps.sameCredentials(old, "ali", reloaded("ali", "h2"))).as("parol almashgan").isFalse();
        assertThat(stamps.sameCredentials(old, "ali", reloaded("vali", "h1"))).as("login almashgan").isFalse();
    }

    @Test
    void sessionWithoutStampChecksLogin() {
        assertThat(stamps.sameCredentials(session(null), "ali", reloaded("ali", "h2"))).as("iz joriy qilinishidan oldingi seans").isTrue();
        assertThat(stamps.sameCredentials(session(null), "ali", reloaded("vali", "h2"))).isFalse();
    }

    private static MockHttpSession session(String stamp) {
        MockHttpSession s = new MockHttpSession();
        if (stamp != null) {
            s.setAttribute(SessionPermStamp.PASSWORD_ATTR, stamp);
        }
        return s;
    }

    private static UsernamePasswordAuthenticationToken reloaded(String login, String hash) {
        var a = UsernamePasswordAuthenticationToken.authenticated(login, null, List.of());
        a.setDetails(SessionPermStamp.passwordStamp(hash));
        return a;
    }
}
