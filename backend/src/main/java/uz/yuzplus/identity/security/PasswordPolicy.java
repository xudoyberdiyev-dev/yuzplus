package uz.yuzplus.identity.security;

import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * Parol siyosati: minimal uzunlik — Sozlamalar → Xavfsizlik ({@code pwMin}); maksimal 128 — so'rov validatsiyasida.
 * XH-3: eng koʻp sizdirilgan (oson topiladigan) parollar, bitta belgining takrori va loginning oʻzi rad etiladi.
 */
@Component
public class PasswordPolicy {

    /** Platforma (super admin) paroli — kamida 12 belgi, kompaniya sozlamasidan qatʼi nazar. */
    public static final int PLATFORM_MIN = 12;

    /** Sizdirilgan parollar roʻyxatlarining boshi (kichik harfda) + mahalliy oson parollar. */
    static final Set<String> COMMON = Set.of(
            "123456", "1234567", "12345678", "123456789", "1234567890", "12345678910", "0123456789", "0987654321",
            "987654321", "9876543210", "111111", "11111111", "1111111111", "000000", "00000000", "0000000000",
            "123123", "123123123", "123321", "112233", "121212", "654321", "666666", "777777", "888888", "999999",
            "password", "password1", "password12", "password123", "password1234", "passw0rd", "p@ssw0rd", "p@ssword",
            "qwerty", "qwerty1", "qwerty12", "qwerty123", "qwerty1234", "qwertyuiop", "qwerty123456", "1q2w3e4r",
            "1q2w3e4r5t", "1qaz2wsx", "1qaz2wsx3edc", "zaq12wsx", "asdfghjkl", "asdf1234", "zxcvbnm", "zxcvbnm123",
            "abc123", "abc12345", "abcd1234", "abcdef123", "a1b2c3d4", "aa123456", "iloveyou", "iloveyou1",
            "admin", "admin123", "admin1234", "administrator", "root1234", "welcome", "welcome1", "welcome123",
            "letmein", "letmein123", "monkey123", "dragon123", "football", "baseball", "sunshine", "princess",
            "1234qwer", "q1w2e3r4", "q1w2e3r4t5", "qazwsxedc", "changeme", "changeme123", "default123",
            "parol", "parol123", "parol1234", "parol12345", "parolim", "parolim123", "yangiparol", "yangiparol123",
            "toshkent", "tashkent", "toshkent123", "tashkent123", "uzbekistan", "uzbekiston", "ozbekiston",
            "apteka", "apteka123", "dorixona", "dorixona123", "yuzplus", "yuzplus123", "100plus", "100plus123",
            "пароль", "пароль123", "йцукен", "йцукен123");

    private final SystemSettings settings;

    PasswordPolicy(SystemSettings settings) {
        this.settings = settings;
    }

    public void check(String password) {
        check(password, null);
    }

    /** {@code login} — parol shu loginga teng boʻlmasin (yoʻq boʻlsa tekshirilmaydi). */
    public void check(String password, String login) {
        int min = settings.intValue(SettingKey.pwMin);
        if (password == null || password.length() < min) {
            throw YuzplusException.badRequest("validation.password.min", String.valueOf(min));
        }
        if (isWeak(password, login)) {
            throw YuzplusException.badRequest("validation.password.common");
        }
    }

    /** Oson topiladigan parol: roʻyxatda, bitta belgi takrori yoki login bilan bir xil (katta-kichik harf farqsiz). */
    static boolean isWeak(String password, String login) {
        String p = password.strip().toLowerCase(Locale.ROOT);
        if (COMMON.contains(p)) {
            return true;
        }
        if (!p.isEmpty() && p.chars().allMatch(c -> c == p.charAt(0))) {
            return true;
        }
        return login != null && !login.isBlank() && p.equals(login.strip().toLowerCase(Locale.ROOT));
    }
}
