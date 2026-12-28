package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * XV-4: sessiyadagi rol ruxsatlari versiyasi ({@code role.perm_version}). Kirishda yoziladi — keyingi parallel soʻrovlar
 * atributni faqat yangilaydi (Spring Session JDBC da bir vaqtda yangi atribut qoʻshish to'qnashuvi boʻlmasin).
 */
@Component
public class SessionPermStamp {

    static final String ATTR = "yuzplus.permStamp";
    /** Kirish paytidagi parol izi (xesh ustidan SHA-256) — parol almashgan boʻlsa seans yaroqsiz. */
    static final String PASSWORD_ATTR = "yuzplus.pwStamp";

    /**
     * Xodimning joriy holati — ochiq seans har soʻrovda shu bilan solishtiriladi (bitta soʻrov, kalit boʻyicha).
     *
     * @param justChanged yozuv hozirgina oʻzgargan: oʻz logini/parolini almashtirgan seansning parallel soʻrovi hali eski
     *     qiymatlarni koʻrishi mumkin
     */
    record State(String login, String status, String passwordHash, Long branchId, boolean allBranches, String roleCode,
            long permVersion, boolean justChanged) {

        boolean matches(YuzplusPrincipal p, Object passwordStamp) {
            // parol izi yoʻq — iz joriy qilinishidan oldin ochilgan seans (mutlaq muddati tugaguncha)
            return login.equals(p.login()) && (passwordStamp == null || passwordStamp.equals(passwordStamp(passwordHash)));
        }

        boolean sameScope(YuzplusPrincipal p) {
            return roleCode.equals(p.roleCode()) && Objects.equals(branchId, p.branchId()) && allBranches == p.allBranchesGrant();
        }
    }

    private final JdbcClient jdbc;

    SessionPermStamp(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Long> current(String roleCode) {
        return jdbc.sql("SELECT perm_version FROM role WHERE code = :c").param("c", roleCode).query(Long.class).optional();
    }

    Optional<State> state(long employeeId) {
        return jdbc.sql("""
                SELECT e.login, e.status, e.password_hash, e.branch_id, (e.all_branches OR r.scope = 'all') AS all_branches,
                       r.code AS role_code, r.perm_version, e.updated_at > now() - interval '10 seconds' AS just_changed
                FROM employee e JOIN role r ON r.id = e.role_id
                WHERE e.id = :id""")
                .param("id", employeeId)
                .query((rs, n) -> new State(rs.getString("login"), rs.getString("status"), rs.getString("password_hash"),
                        rs.getObject("branch_id", Long.class), rs.getBoolean("all_branches"), rs.getString("role_code"),
                        rs.getLong("perm_version"), rs.getBoolean("just_changed")))
                .optional();
    }

    /** Kirish paytida: joriy versiyani va tekshirilgan parol izini ({@link AuthService} bergan) sessiyaga yozadi. */
    public void mark(HttpSession session, String roleCode, Authentication authentication) {
        current(roleCode).ifPresent(v -> session.setAttribute(ATTR, v));
        if (authentication.getDetails() instanceof String stamp) {
            session.setAttribute(PASSWORD_ATTR, stamp);
        } else {
            session.removeAttribute(PASSWORD_ATTR);
        }
    }

    /** Parolni oʻzi almashtirgan seans — yangi parol izi bilan davom etadi. */
    public void markPassword(HttpSession session, long employeeId) {
        state(employeeId).ifPresent(s -> session.setAttribute(PASSWORD_ATTR, passwordStamp(s.passwordHash())));
    }

    /**
     * Seans ochilgandagi login va parol hozir ham oʻzgarmaganmi — yangi seans eskisidan faqat shunda ochiladi. Filtr tekshiruvi bilan
     * yangi seans ochilishi orasida login yoki parol almashgan boʻlishi mumkin.
     */
    public boolean sameCredentials(HttpSession old, String sessionLogin, Authentication reloaded) {
        Object stamp = old == null ? null : old.getAttribute(PASSWORD_ATTR);
        return sessionLogin.equals(reloaded.getName()) && (stamp == null || stamp.equals(reloaded.getDetails()));
    }

    static String passwordStamp(String passwordHash) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(String.valueOf(passwordHash).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
