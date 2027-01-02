package uz.yuzplus.identity.security;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import uz.yuzplus.shared.tenant.TenantRoles;

/** Kirish uchun xodim hisoblari (identity moduli ichki). */
@Repository
class EmployeeAccounts {

    record Account(
            long id,
            String login,
            String fullName,
            String passwordHash,
            String status,
            boolean mustChangePassword,
            Long branchId,
            long roleId,
            String roleCode,
            String roleName,
            boolean allBranches) {

        boolean blocked() {
            return "BLOCKED".equals(status);
        }
    }

    private final JdbcClient jdbc;
    private final TenantRoles roles;

    EmployeeAccounts(JdbcClient jdbc, TenantRoles roles) {
        this.roles = roles;
        this.jdbc = jdbc;
    }

    Optional<Account> findByLogin(String login) {
        return jdbc.sql("""
                SELECT e.id, e.login, e.full_name, e.password_hash, e.status, e.must_change_password, e.branch_id,
                       r.id AS role_id, r.code AS role_code, r.name AS role_name, (e.all_branches OR r.scope = 'all') AS all_branches
                FROM employee e JOIN role r ON r.id = e.role_id
                WHERE e.login = :login""")
                .param("login", login)
                .query(Account.class)
                .optional();
    }

    Optional<Account> findById(long id) {
        return jdbc.sql("""
                SELECT e.id, e.login, e.full_name, e.password_hash, e.status, e.must_change_password, e.branch_id,
                       r.id AS role_id, r.code AS role_code, r.name AS role_name, (e.all_branches OR r.scope = 'all') AS all_branches
                FROM employee e JOIN role r ON r.id = e.role_id
                WHERE e.id = :id""")
                .param("id", id)
                .query(Account.class)
                .optional();
    }

    List<String> permissionsOf(long roleId) {
        return jdbc.sql("SELECT permission_key FROM role_permission WHERE role_id = :r ORDER BY permission_key")
                .param("r", roleId)
                .query(String.class)
                .list();
    }

    /**
     * XH-3: shu qurilmadan (User-Agent, versiya raqamlarisiz — brauzer yangilanishi «yangi qurilma» boʻlmasin) oxirgi 180 kunda
     * kirilmaganmi. Oldin umuman kirmagan boʻlsa (birinchi kirish) — {@code false}.
     */
    boolean isNewDevice(long id, String device) {
        if (device == null || device.isBlank()) {
            return false;
        }
        return jdbc.sql("""
                SELECT count(*) > 0 AND count(*) FILTER (WHERE regexp_replace(coalesce(new_value->>'device', ''), '[0-9._]+', '', 'g')
                                                            = regexp_replace(:d, '[0-9._]+', '', 'g')) = 0
                FROM audit_log
                WHERE entity_type = 'employee' AND entity_id = :id AND action = 'auth.login'
                  AND occurred_at > now() - interval '180 days'""")
                .param("id", String.valueOf(id))
                .param("d", device)
                .query(Boolean.class)
                .single();
    }

    void recordSuccessfulLogin(long id, Instant at) {
        jdbc.sql("UPDATE employee SET failed_login_count = 0, last_login_at = :at WHERE id = :id")
                .param("at", java.sql.Timestamp.from(at))
                .param("id", id)
                .update();
    }

    void recordFailedLogin(long id) {
        jdbc.sql("UPDATE employee SET failed_login_count = failed_login_count + 1 WHERE id = :id")
                .param("id", id)
                .update();
    }

    /** Xesh {@code oldHash} dan oʻzgargan boʻlsa — yozilmaydi, {@code false}. */
    boolean changePassword(long id, String oldHash, String newHash, Instant at) {
        return jdbc.sql("""
                UPDATE employee SET password_hash = :h, must_change_password = false, updated_at = :at, version = version + 1
                WHERE id = :id AND password_hash = :old""")
                .param("h", newHash)
                .param("old", oldHash)
                .param("at", java.sql.Timestamp.from(at))
                .param("id", id)
                .update() == 1;
    }

    /** Parol almashganda: joriy seansdan ({@code keepSessionId}) boshqa barcha seanslar, mobil tokenlar va Telegram bogʻlanishi bekor qilinadi. */
    void endOtherSessions(long id, String login, String keepSessionId) {
        // parol hisobda — barcha kompaniyadagi seanslar (platforma darajasida, kompaniya rolisiz)
        roles.platform(() -> jdbc.sql(
                        "DELETE FROM platform.spring_session WHERE principal_name = :l AND (CAST(:keep AS text) IS NULL OR session_id <> :keep)")
                .param("l", login)
                .param("keep", keepSessionId)
                .update());
        jdbc.sql("""
                UPDATE mobile_device_token SET revoked_at = now(), revoke_reason = 'REPLACED'
                WHERE employee_id = :id AND revoked_at IS NULL""")
                .param("id", id)
                .update();
        jdbc.sql("UPDATE device_token SET active = false WHERE employee_id = :id AND active").param("id", id).update();
        jdbc.sql("DELETE FROM employee_telegram WHERE employee_id = :id").param("id", id).update();
        jdbc.sql("DELETE FROM telegram_link_code WHERE employee_id = :id").param("id", id).update();
        // parol hamma kompaniyada bitta — boshqa kompaniyalardagi tokenlar ham (xodimning oʻzi: platforma darajasida)
        Optional<Long> account = jdbc.sql("SELECT account_id FROM employee WHERE id = :id AND account_id IS NOT NULL")
                .param("id", id)
                .query(Long.class)
                .optional();
        account.ifPresent(a -> roles.platform(() -> jdbc.sql("SELECT platform.revoke_account_tokens(:a, 'REPLACED')")
                .param("a", a)
                .query(Integer.class)
                .single()));
    }

    long count() {
        return jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single();
    }

    long roleId(String code) {
        return jdbc.sql("SELECT id FROM role WHERE code = :c").param("c", code).query(Long.class).single();
    }

    long create(String login, String fullName, long roleId, String passwordHash) {
        return jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                VALUES (:login, :name, :role, :hash, true) RETURNING id""")
                .param("login", login)
                .param("name", fullName)
                .param("role", roleId)
                .param("hash", passwordHash)
                .query(Long.class)
                .single();
    }
}
