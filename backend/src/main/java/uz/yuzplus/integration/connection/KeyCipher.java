package uz.yuzplus.integration.connection;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * INT-0: mijozning tashqi xizmat kalitini AES-256-GCM bilan shifrlash (master-kalit faqat env’da).
 *
 * <p>Saqlash shakli: {@code [1 bayt versiya][12 bayt nonce][shifrmatn + 16 bayt teg]}. AAD — filial va provayder
 * ({@code "kompaniya:filial:provayder"}): bir qatordagi shifrni boshqa filial/provayder qatoriga koʻchirib boʻlmaydi.
 * Notoʻgʻri master-kalit yoki buzilgan qiymat — {@link IllegalStateException} (ochiq matn hech qachon xato matniga kirmaydi).
 */
final class KeyCipher {

    static final byte VERSION = 1;
    private static final int NONCE = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    private KeyCipher(byte[] raw) {
        this.key = new SecretKeySpec(raw, "AES");
    }

    /** Base64 32 bayt; boshqa uzunlik yoki notoʻgʻri base64 — {@link IllegalArgumentException}. */
    static KeyCipher fromBase64(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalArgumentException("master-kalit berilmagan");
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(masterKey.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("master-kalit base64 emas", e);
        }
        if (raw.length != 32) {
            throw new IllegalArgumentException("master-kalit 32 bayt boʻlishi kerak, berilgan: " + raw.length);
        }
        try {
            return new KeyCipher(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    byte[] encrypt(String plain, String aad) {
        byte[] nonce = new byte[NONCE];
        RANDOM.nextBytes(nonce);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] body = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + NONCE + body.length).put(VERSION).put(nonce).put(body).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("shifrlab boʻlmadi", e);
        }
    }

    String decrypt(byte[] stored, String aad) {
        if (stored == null || stored.length < 1 + NONCE + 16 + 1 || stored[0] != VERSION) {
            throw new IllegalStateException("shifrlangan kalit shakli notoʻgʻri");
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, stored, 1, NONCE));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(c.doFinal(stored, 1 + NONCE, stored.length - 1 - NONCE), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            // AEADBadTagException: boshqa master-kalit, boshqa qator (AAD) yoki buzilgan qiymat
            throw new IllegalStateException("kalitni ochib boʻlmadi (master-kalit yoki qiymat mos emas)", e);
        }
    }
}
