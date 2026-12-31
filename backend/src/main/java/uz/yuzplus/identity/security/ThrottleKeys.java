package uz.yuzplus.identity.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Urinishlar cheklovi kalitlari ({@code platform.login_throttle}): har tur oʻz nom maydonida — {@code <tur>:<xesh>}, xesh
 * qismlar uzunligi bilan hisoblanadi. Foydalanuvchi kiritgan matn hech qachon boshqa tur (yoki boshqa qismlar) kalitiga teng chiqmaydi.
 */
public final class ThrottleKeys {

    private ThrottleKeys() {}

    public static String of(String kind, String... parts) {
        if (!kind.matches("[a-z-]+")) {
            throw new IllegalArgumentException("kind");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(kind.getBytes(StandardCharsets.UTF_8));
            for (String p : parts) {
                byte[] b = p.getBytes(StandardCharsets.UTF_8);
                md.update((byte) 0);
                md.update(Integer.toString(b.length).getBytes(StandardCharsets.US_ASCII));
                md.update((byte) 0);
                md.update(b);
            }
            return kind + ":" + HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
