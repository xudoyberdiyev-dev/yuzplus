package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import uz.yuzplus.integration.connection.IntegrationModels.ConnectRequest;
import uz.yuzplus.integration.connection.IntegrationModels.Provider;

/** INT-0 tekshiruv tuzatishlari: kalit oq roʻyxati, https, STIR normallashtirish, AAD, toString kalitsiz. */
class ConnectionRulesTest {

    @Test
    void keyWhitelistIsVisibleAsciiOnly() {
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("kalit-ABCD_1234!").matches()).isTrue();
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("abcd\u200Befgh1234").matches()).isFalse();
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("kalit-\u043a\u0438\u0440-1234").matches()).isFalse();
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("abcd\u0000efgh1234").matches()).isFalse();
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("abc def gh1").matches()).isFalse();
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("short").matches()).isFalse();
        assertThat(IntegrationConnections.KEY_PATTERN.matcher("x".repeat(513)).matches()).isFalse();
    }

    @Test
    void httpsRequiredHttpOnlyLocal() {
        assertThat(HttpAslBelgisiClient.allowedScheme(URI.create("https://api.example.uz/x"))).isTrue();
        assertThat(HttpAslBelgisiClient.allowedScheme(URI.create("http://api.example.uz/x"))).isFalse();
        assertThat(HttpAslBelgisiClient.allowedScheme(URI.create("http://127.0.0.1:8080/x"))).isTrue();
        assertThat(HttpAslBelgisiClient.allowedScheme(URI.create("http://localhost:8080/x"))).isTrue();
        assertThat(HttpAslBelgisiClient.allowedScheme(URI.create("ftp://127.0.0.1/x"))).isFalse();
    }

    @Test
    void tooLargeIsFoundThroughCauseChain() {
        var wrapped = new java.util.concurrent.ExecutionException(new java.io.IOException("obuna", new HttpAslBelgisiClient.TooLarge()));
        assertThat(HttpAslBelgisiClient.isTooLarge(wrapped.getCause())).isTrue();
        assertThat(HttpAslBelgisiClient.isTooLarge(new HttpAslBelgisiClient.TooLarge())).isTrue();
        assertThat(HttpAslBelgisiClient.isTooLarge(new java.io.IOException("boshqa"))).isFalse();
        assertThat(HttpAslBelgisiClient.isTooLarge(null)).isFalse();
    }

    @Test
    void tinDigitsAndAadAndToString() {
        assertThat(IntegrationConnections.digits(" 305 123-456 ")).isEqualTo("305123456");
        assertThat(IntegrationConnections.digits(null)).isEmpty();
        assertThat(IntegrationKeyVault.aad(2, 7, Provider.ASL_BELGISI)).isEqualTo("2:7:ASL_BELGISI");
        assertThat(new ConnectRequest(1L, "maxfiy-kalit-1234").toString()).doesNotContain("maxfiy").contains("••••");
    }
}
