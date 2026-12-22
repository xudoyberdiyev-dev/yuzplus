package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** INT-0: AES-256-GCM — shifrlash/ochish, tasodifiy nonce, notoʻgʻri master-kalit, boshqa qator (AAD), buzilgan qiymat. */
class KeyCipherTest {

    private static String randomKey() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getEncoder().encodeToString(b);
    }

    @Test
    void roundTripAndRandomNonce() {
        KeyCipher c = KeyCipher.fromBase64(randomKey());
        byte[] a = c.encrypt("sinov-kalit-ABCD1234", "1:ASL_BELGISI");
        byte[] b = c.encrypt("sinov-kalit-ABCD1234", "1:ASL_BELGISI");
        assertThat(a).isNotEqualTo(b);
        assertThat(a[0]).isEqualTo(KeyCipher.VERSION);
        assertThat(new String(a, StandardCharsets.ISO_8859_1)).doesNotContain("sinov-kalit");
        assertThat(c.decrypt(a, "1:ASL_BELGISI")).isEqualTo("sinov-kalit-ABCD1234");
        assertThat(c.decrypt(b, "1:ASL_BELGISI")).isEqualTo("sinov-kalit-ABCD1234");
    }

    @Test
    void wrongMasterKeyFails() {
        byte[] enc = KeyCipher.fromBase64(randomKey()).encrypt("sinov-kalit-ABCD1234", "1:ASL_BELGISI");
        KeyCipher other = KeyCipher.fromBase64(randomKey());
        assertThatThrownBy(() -> other.decrypt(enc, "1:ASL_BELGISI")).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("sinov-kalit");
    }

    @Test
    void otherRowOrTamperedValueFails() {
        KeyCipher c = KeyCipher.fromBase64(randomKey());
        byte[] enc = c.encrypt("sinov-kalit-ABCD1234", "1:ASL_BELGISI");
        assertThatThrownBy(() -> c.decrypt(enc, "2:ASL_BELGISI")).isInstanceOf(IllegalStateException.class);
        byte[] tampered = enc.clone();
        tampered[tampered.length - 1] ^= 1;
        assertThatThrownBy(() -> c.decrypt(tampered, "1:ASL_BELGISI")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> c.decrypt(new byte[] {1, 2, 3}, "1:ASL_BELGISI")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void masterKeyMustBe32BytesBase64() {
        assertThatThrownBy(() -> KeyCipher.fromBase64("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyCipher.fromBase64("bu-base64-emas!")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeyCipher.fromBase64(Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void vaultWithoutOrWithBadMasterKeyIsOffButDoesNotThrow() {
        assertThat(new IntegrationKeyVault("").cipher()).isEmpty();
        assertThat(new IntegrationKeyVault("notoʻgʻri").cipher()).isEmpty();
        assertThat(new IntegrationKeyVault(randomKey()).cipher()).isPresent();
    }
}
