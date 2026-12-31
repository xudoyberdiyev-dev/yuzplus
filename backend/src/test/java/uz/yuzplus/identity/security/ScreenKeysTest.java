package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** TVM-1: ekran kaliti koʻrinishi — kompaniya raqami tokenda, sir 256 bit; notoʻgʻri koʻrinish — boʻsh. */
class ScreenKeysTest {

    @Test
    void tokenCarriesCompanyAndRandomSecret() {
        String a = ScreenKeys.newToken(7);
        String b = ScreenKeys.newToken(7);
        assertThat(a).startsWith("tv1.7.").hasSize("tv1.7.".length() + 43).isNotEqualTo(b);
        assertThat(ScreenKeys.companyOf(a)).contains(7L);
    }

    @Test
    void malformedTokensHaveNoCompany() {
        for (String t : new String[] {null, "", "tv1.", "tv1.x.abc", "tv2.1.abc", "Bearer tv1.1.abc", "tv1.1"}) {
            assertThat(ScreenKeys.companyOf(t)).as(String.valueOf(t)).isEmpty();
        }
    }
}
