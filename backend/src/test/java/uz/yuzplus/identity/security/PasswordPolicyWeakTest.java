package uz.yuzplus.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** XH-3: oson topiladigan parollar rad etiladi, testlar va oddiy kuchli parollar oʻtadi. */
class PasswordPolicyWeakTest {

    @ParameterizedTest
    @ValueSource(strings = {"12345678", "Password123", "QWERTY123", " parol123 ", "aaaaaaaaaa", "1111111111", "Toshkent123"})
    void rejectsCommonAndRepeated(String password) {
        assertThat(PasswordPolicy.isWeak(password, "ali")).isTrue();
    }

    @Test
    void rejectsPasswordEqualToLogin() {
        assertThat(PasswordPolicy.isWeak("Aziz.Karimov2026", "aziz.karimov2026")).isTrue();
        assertThat(PasswordPolicy.isWeak("Aziz.Karimov2026", null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Sinov-parol-2026", "Yangi-CEO-parol-2026", "Abcdefgh23", "Boshlangich-123", "kok-olma-yoz-7"})
    void acceptsOrdinaryPasswords(String password) {
        assertThat(PasswordPolicy.isWeak(password, "ali")).isFalse();
    }

    @Test
    void commonListIsLowerCase() {
        assertThat(PasswordPolicy.COMMON).allMatch(p -> p.equals(p.toLowerCase(java.util.Locale.ROOT)));
    }
}
