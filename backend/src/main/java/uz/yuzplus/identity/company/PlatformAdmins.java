package uz.yuzplus.identity.company;

import jakarta.servlet.http.HttpSession;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Super admin (SA0-5): kim platforma egasi, sessiya belgisi, TOTP sirini shifrlash, platforma auditi.
 *
 * <p>Egasi — {@code yuzplus.platform.owner-login} (env {@code YUZPLUS_PLATFORM_OWNER_LOGIN}) dagi «100+ ID»; birinchi
 * kirishda {@code platform.platform_admin} ga yoziladi. TOTP siri bazada AES-GCM bilan shifrlangan, kalit —
 * {@code YUZPLUS_PLATFORM_SECRET_KEY} (faqat env; berilmagan boʻlsa super admin kira olmaydi).
 */
@Component("platformAdmins")
public class PlatformAdmins {

    static final String SESSION_ATTR = "YUZPLUS_PLATFORM_ADMIN";
    static final String PENDING_ATTR = "YUZPLUS_PLATFORM_TOTP_PENDING";

    record Admin(long accountId, String login, String passwordHash, String totpSecret) {}

    private final JdbcClient jdbc;
    private final String ownerLogin;
    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    PlatformAdmins(JdbcClient jdbc, @Value("${yuzplus.platform.owner-login:}") String ownerLogin,
            @Value("${yuzplus.platform.secret-key:}") String secretKey) {
        this.jdbc = jdbc;
        this.ownerLogin = ownerLogin == null ? "" : ownerLogin.strip().toLowerCase(java.util.Locale.ROOT);
        this.key = secretKey == null || secretKey.isBlank() ? null : sha256(secretKey);
    }

    boolean configured() {
        return key != null;
    }

    /** {@code @PreAuthorize("@platformAdmins.inSession()")} — super admin sessiyasi (2FA dan oʻtgan). */
    public boolean inSession() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return false;
        }
        HttpSession s = attrs.getRequest().getSession(false);
        Object id = s == null ? null : s.getAttribute(SESSION_ATTR);
        return id instanceof Long accountId && isAdmin(accountId);
    }

    /** SA1-1: {@code @PreAuthorize("@platformAdmins.can('companies.create')")} — sessiya + rol ruxsati (har soʻrovda bazadan). */
    public boolean can(String permission) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return false;
        }
        HttpSession s = attrs.getRequest().getSession(false);
        Object id = s == null ? null : s.getAttribute(SESSION_ATTR);
        return id instanceof Long accountId && roleOf(accountId).map(r -> r.allows(permission)).orElse(false);
    }

    /** Faol platforma xodimining roli; xodim emas yoki bloklangan — boʻsh. */
    Optional<PlatformRole> roleOf(long accountId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                SELECT p.role FROM platform.platform_admin p JOIN platform.account a ON a.id = p.account_id
                WHERE p.account_id = :a AND a.status = 'ACTIVE'""").param("a", accountId).query(String.class).optional())
                .map(PlatformRole::valueOf);
    }

    long currentAccountId() {
        var attrs = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        return (Long) attrs.getRequest().getSession().getAttribute(SESSION_ATTR);
    }

    Optional<Admin> find(String login) {
        return TenantContext.callPlatform(() -> {
            if (!ownerLogin.isEmpty() && ownerLogin.equals(login)) {
                jdbc.sql("""
                        INSERT INTO platform.platform_admin (account_id) SELECT id FROM platform.account WHERE login = :l
                        ON CONFLICT (account_id) DO NOTHING""").param("l", login).update();
            }
            return jdbc.sql("""
                    SELECT a.id, a.login, a.password_hash, a.totp_secret FROM platform.account a
                    JOIN platform.platform_admin p ON p.account_id = a.id WHERE a.login = :l AND a.status = 'ACTIVE'""")
                    .param("l", login)
                    .query((rs, n) -> new Admin(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                    .optional();
        });
    }

    boolean isAdmin(long accountId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM platform.platform_admin p JOIN platform.account a ON a.id = p.account_id
                               WHERE p.account_id = :a AND a.status = 'ACTIVE')""").param("a", accountId).query(Boolean.class).single());
    }

    String newSecret() {
        return Totp.newSecret(random);
    }

    void saveSecret(long accountId, String secret) {
        TenantContext.runPlatform(() -> jdbc.sql("UPDATE platform.account SET totp_secret = :s WHERE id = :a")
                .param("s", encrypt(secret)).param("a", accountId).update());
    }

    String secretOf(Admin a) {
        return a.totpSecret() == null ? null : decrypt(a.totpSecret());
    }

    void audit(Long accountId, String action, Long companyId, Map<String, ?> details, String ip) {
        TenantContext.runPlatform(() -> jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, company_id, details, ip)
                VALUES (:a, :x, :c, CAST(:d AS jsonb), :ip)""")
                .param("a", accountId).param("x", action).param("c", companyId)
                .param("d", json(details)).param("ip", ip).update());
    }

    private static String json(Map<String, ?> m) {
        StringBuilder sb = new StringBuilder("{");
        m.forEach((k, v) -> {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append('"').append(k).append("\":\"").append(String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        });
        return sb.append('}').toString();
    }

    private String encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "v1:" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private String decrypt(String stored) {
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(3));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("TOTP siri ochilmadi (kalit oʻzgarganmi?)", e);
        }
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
