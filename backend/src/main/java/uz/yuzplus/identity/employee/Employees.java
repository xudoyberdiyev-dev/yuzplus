package uz.yuzplus.identity.employee;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CashierAssignments;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantRoles;
import uz.yuzplus.shared.text.Phones;
import uz.yuzplus.identity.role.PrivilegedPermissions;
import uz.yuzplus.identity.security.PasswordPolicy;
import uz.yuzplus.inventory.Warehouses;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.EmployeeSessionsEnded;

/** Xodimlar. Loginni administrator yaratadi; vaqtinchalik parol birinchi kirishda almashtiriladi (SPEC 2, 13). */
@Service
public class Employees {

    public record Employee(long id, String login, String fullName,
            @Schema(nullable = true, description = "Familiya (eski yozuvlarda boʻsh)") String lastName,
            @Schema(nullable = true) String firstName, @Schema(nullable = true) String middleName,
            @Schema(nullable = true) String phone,
            @Schema(nullable = true) String position, String roleCode, String roleName, @Schema(nullable = true) Long branchId,
            String status, boolean mustChangePassword,
            @Schema(description = "Buxgalterga Direktor bergan «barcha filiallar» doirasi (E3)") boolean allBranches,
            @Schema(nullable = true, description = "Oxirgi kirish; boʻsh — hali kirmagan («Yangi»)") OffsetDateTime lastLoginAt,
            @Schema(nullable = true) String blockedReason,
            @Schema(description = "Omborchi boʻlgan omborlar (special.whs)") List<Long> warehouseIds,
            @Schema(description = "Kassir boʻlgan kassalar (special.till)") List<Long> cashAccountIds,
            @Schema(nullable = true) String email,
            @Schema(nullable = true, description = "Tugʻilgan sana") LocalDate birthDate) {}

    /** Yangi xodim. {@code fullName} boʻsh boʻlsa — «Ism Familiya» qismlardan quriladi. */
    public record NewEmployee(String login, String fullName, String lastName, String firstName, String middleName, String phone,
            String position, String roleCode, Long branchId, String temporaryPassword, List<Long> warehouseIds,
            List<Long> cashAccountIds) {}

    public record EmployeeChange(String login, String lastName, String firstName, String middleName, String phone, String position,
            String roleCode, Long branchId, List<Long> warehouseIds, List<Long> cashAccountIds, String email, LocalDate birthDate) {}

    /** Oʻz maʼlumotlari (Profil): rol, filial va joylar bu yerda oʻzgarmaydi. */
    public record SelfChange(String login, String lastName, String firstName, String middleName, String phone, String email,
            String position, LocalDate birthDate) {}

    public record LoginCheck(@Schema(description = "Ism va familiyadan taklif (boʻsh joyi bilan raqam qoʻshiladi)") String suggested,
            @Schema(nullable = true, description = "Berilgan login boʻshmi; login berilmasa — null") Boolean available,
            @Schema(nullable = true, description = "XB4: login band boʻlsa — egasining filiali (null — «Barcha filiallar» yoki boʻsh)")
            String takenBranch,
            @Schema(nullable = true, description = "XB4: band login egasining ismi — faqat soʻrovchining filial doirasida") String takenBy,
            @Schema(description = "XB4: band boʻlsa — boʻsh variantlar (raqam bilan, filial kodi bilan)") List<String> alternatives) {}

    /** XB4: band login egasi (filial nomi, ismi, filial id). */
    private record LoginHolder(Long branchId, String branchName, String fullName, boolean allBranches) {}

    public record Seats(@Schema(description = "Bloklanmagan xodimlar (kompaniya boʻyicha, barcha filiallar)") long used,
            @Schema(nullable = true, description = "Litsenziya (tarif) chegarasi; null — cheklanmagan") Integer limit,
            @Schema(nullable = true, description = "XB5: branchId berilsa — shu filialdagi bloklanmagan xodimlar («Barcha filiallar» xodimlari bilan)")
            Long branchUsed) {}

    private static final String SELECT = """
            SELECT e.id, e.login, e.full_name, e.last_name, e.first_name, e.middle_name, e.phone, e.position,
                   r.code AS role_code, r.name AS role_name, e.branch_id, e.status, e.must_change_password, e.all_branches,
                   e.last_login_at, e.blocked_reason, e.email, e.birth_date,
                   ARRAY(SELECT w.id FROM warehouse w WHERE w.keeper_id = e.id ORDER BY w.id) AS warehouse_ids,
                   ARRAY(SELECT a.id FROM money_account a WHERE a.cashier_id = e.id ORDER BY a.id) AS cash_ids
            FROM employee e JOIN role r ON r.id = e.role_id""";

    /** SA5-2: yordam seansida ruxsat bergan xodimning telefon, email, tugʻilgan sana va oxirgi kirish vaqti berilmaydi. */
    private static Employee map(ResultSet rs, int n) throws SQLException {
        long id = rs.getLong("id");
        boolean hide = AuditLog.hidesPersonalOf(id);
        return new Employee(id, rs.getString("login"), rs.getString("full_name"), rs.getString("last_name"),
                rs.getString("first_name"), rs.getString("middle_name"), hide ? null : rs.getString("phone"), rs.getString("position"),
                rs.getString("role_code"), rs.getString("role_name"), (Long) rs.getObject("branch_id"), rs.getString("status"),
                rs.getBoolean("must_change_password"), rs.getBoolean("all_branches"),
                hide ? null : rs.getObject("last_login_at", OffsetDateTime.class), rs.getString("blocked_reason"), ids(rs.getArray("warehouse_ids")),
                ids(rs.getArray("cash_ids")), hide ? null : rs.getString("email"), hide ? null : rs.getObject("birth_date", LocalDate.class));
    }

    private static List<Long> ids(Array a) throws SQLException {
        if (a == null) {
            return List.of();
        }
        return Arrays.stream((Object[]) a.getArray()).map(o -> ((Number) o).longValue()).toList();
    }

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final Warehouses warehouses;
    private final CashierAssignments cashiers;
    /** Litsenziya chegarasi (E13); testda oʻzgartiriladi, shuning uchun final emas. */
    private int limit;

    private final PasswordPolicy passwords;

    /** Sozlamadagi platforma Egasi logini — kompaniya ichida unga tegishli kirish maʼlumotlari oʻzgartirilmaydi. */
    private final String ownerLogin;

    private final TenantRoles roles;

    private final ApplicationEventPublisher events;

    Employees(JdbcClient jdbc, PasswordEncoder encoder, AuditLog audit, Warehouses warehouses, CashierAssignments cashiers,
            @Value("${yuzplus.employees.limit:40}") int limit, PasswordPolicy passwords,
            @Value("${yuzplus.platform.owner-login:}") String ownerLogin, TenantRoles roles, ApplicationEventPublisher events) {
        this.roles = roles;
        this.events = events;
        this.ownerLogin = ownerLogin == null ? "" : ownerLogin.strip().toLowerCase(Locale.ROOT);
        this.passwords = passwords;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.audit = audit;
        this.warehouses = warehouses;
        this.cashiers = cashiers;
        this.limit = limit;
    }

    @Transactional(readOnly = true)
    public List<Employee> list() {
        // XB2 (egasi 01.12): qoʻshilish tartibida — birinchi qoʻshilgan eng tepada
        return jdbc.sql(SELECT + " ORDER BY e.id").query(Employees::map).list();
    }

    /** Filial doirasi bilan (SPEC 13): barcha filiallar huquqi bo'lmasa — faqat o'z filiali xodimlari. */
    @Transactional(readOnly = true)
    public List<Employee> list(Actor actor) {
        return list(actor, null);
    }

    /** F1: {@code branchId} berilsa — faqat shu filial xodimlari (ruxsat bo'lmasa bo'sh ro'yxat). */
    public List<Employee> list(Actor actor, Long branchId) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            return List.of();
        }
        if (branchId == null && actor.allBranches()) {
            return list();
        }
        long b = branchId != null ? branchId : actor.branchId() == null ? -1L : actor.branchId();
        // BG1 X1: «Barcha filiallar» xodimlari har filial roʻyxatida ham
        return jdbc.sql(SELECT + " WHERE (e.branch_id = :b OR e.all_branches) ORDER BY e.id")
                .param("b", b)
                .query(Employees::map)
                .list();
    }

    /**
     * «Barcha filiallar» xodimi: Direktor bergan belgi, rol doirasi «all» yoki Direktor / Bosh administrator — kirishdagi
     * {@code YuzplusPrincipal.allBranches} bilan bir xil shart ({@code e} — employee, {@code r} — role).
     */
    public static final String ALL_BRANCHES_SQL = "(e.all_branches OR r.scope = 'all' OR r.code IN ('DIRECTOR', 'ADMIN'))";

    /**
     * Tanlash roʻyxati ({@code /api/employee-lookup}): faqat faol xodimlar. Filial doirasi {@link #list(Actor, Long)} kabi, lekin
     * «barcha filiallar» xodimi ({@link #ALL_BRANCHES_SQL}, rol doirasi boʻyicha ham) har filialda tanlanadi — bir kompaniyada bir
     * nechta firma (filial) boʻlganda ularning umumiy xodimlari. Boshqa filialga bogʻlangan xodim chiqmaydi.
     */
    @Transactional(readOnly = true)
    public List<Employee> options(Actor actor, Long branchId) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            return List.of();
        }
        if (branchId == null && actor.allBranches()) {
            return jdbc.sql(SELECT + " WHERE e.status = 'ACTIVE' ORDER BY e.id").query(Employees::map).list();
        }
        long b = branchId != null ? branchId : actor.branchId() == null ? -1L : actor.branchId();
        return jdbc.sql(SELECT + " WHERE e.status = 'ACTIVE' AND (e.branch_id = :b OR " + ALL_BRANCHES_SQL + ") ORDER BY e.id")
                .param("b", b)
                .query(Employees::map)
                .list();
    }

    @Transactional
    public Employee block(Actor actor, long id, String reason, Grantor grantor) {
        Employee e = manageable(actor, id, grantor);
        String before = lockRow(id);
        checkNotPlatformAccount(id, grantor);
        if (e.id() == actor.employeeId()) {
            throw YuzplusException.badRequest("employee.cannotBlockSelf");
        }
        if ("DIRECTOR".equals(e.roleCode())) {
            checkNotLastDirector(id);
        }
        jdbc.sql("UPDATE employee SET status = 'BLOCKED', blocked_reason = :r, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("r", reason.strip())
                .param("id", id)
                .update();
        // Bloklangan xodimning ochiq sessiyalari darhol tugatiladi.
        endCompanySessions(e.login(), e.id());
        revokeMobileTokens(e.id());
        Map<String, Object> after = unlinkTelegram(id) ? Map.of("status", "BLOCKED", "telegramUnlinked", true) : Map.of("status", "BLOCKED");
        audit.record(AuditEntry.of("employee.block", "employee", id)
                .change(Map.of("status", before), after)
                .withReason(reason.strip()));
        return get(id);
    }

    @Transactional
    public Employee unblock(Actor actor, long id, Grantor grantor) {
        manageable(actor, id, grantor);
        checkNotPlatformAccount(id, grantor);
        String before = lockRow(id);
        boolean wasBlocked = "BLOCKED".equals(before);
        if (wasBlocked && limit > 0) {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('employee.limit')::bigint # yuzplus_lock_salt())").query(Object.class).single();
            if (seats().used() >= limit) {
                throw YuzplusException.conflict("employee.limit", limit);
            }
        }
        jdbc.sql("UPDATE employee SET status = 'ACTIVE', blocked_reason = NULL, failed_login_count = 0, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("id", id)
                .update();
        // blokdan oldingi Telegram bogʻlanishi yoki kodlari qayta kuchga kirmaydi — xodim qayta bogʻlaydi
        boolean telegramUnlinked = wasBlocked && unlinkTelegram(id);
        Map<String, Object> after = telegramUnlinked ? Map.of("status", "ACTIVE", "telegramUnlinked", true) : Map.of("status", "ACTIVE");
        // «oldingi holat» — qulf ostida oʻqilgan qiymat (manageable() dagi qulfsiz oʻqish parallel oʻzgarishda eskirgan boʻlishi mumkin)
        audit.record(AuditEntry.of("employee.unblock", "employee", id)
                .change(Map.of("status", before), after));
        return get(id);
    }

    /** Vaqtinchalik parol beradi; xodim keyingi kirishda almashtiradi. Ochiq sessiyalar tugatiladi. */
    @Transactional
    public Employee resetPassword(Actor actor, long id, String temporaryPassword, Grantor grantor) {
        Employee e = manageable(actor, id, grantor);
        checkNotPlatformAccount(id, grantor);
        checkCredentialsManageable(actor, e, grantor);
        if (e.id() == actor.employeeId()) {
            // oʻz paroli — faqat joriy parol bilan (/api/auth/password)
            throw YuzplusException.badRequest("employee.cannotResetOwnPassword");
        }
        passwords.check(temporaryPassword, e.login());
        jdbc.sql("UPDATE employee SET password_hash = :h, must_change_password = true, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("h", encoder.encode(temporaryPassword))
                .param("id", id)
                .update();
        // Parol hisob darajasida (hamma kompaniyada bitta): eski parol bilan ochilgan barcha seanslar va mobil tokenlar —
        // hamma kompaniyada tugaydi (platforma darajasida, baza rollari sozlamasidan qatʼi nazar; bloklash/seans tugatish esa —
        // faqat shu kompaniyada).
        revokeMobileTokens(e.id());
        unlinkTelegram(e.id());
        Optional<Long> account = jdbc.sql("SELECT account_id FROM employee WHERE id = :id AND account_id IS NOT NULL")
                .param("id", id).query(Long.class).optional();
        roles.platform(() -> {
            jdbc.sql("DELETE FROM platform.spring_session WHERE principal_name = :l").param("l", e.login()).update();
            account.ifPresent(a -> jdbc.sql("SELECT platform.revoke_account_tokens(:a, 'ADMIN')").param("a", a)
                    .query(Integer.class).single());
            return null;
        });
        events.publishEvent(new EmployeeSessionsEnded(TenantContext.effective().companyId(), e.id()));
        audit.record(AuditEntry.of("employee.resetPassword", "employee", id));
        return get(id);
    }

    /**
     * Barcha filiallar doirasini berish / olish — faqat Direktor (E3, 07.11.2026); BG1 X1 (26.11.2026): istalgan rolga.
     * Xodimning ochiq sessiyalari tugatiladi (yangi doira keyingi kirishda kuchga kiradi).
     */
    @Transactional
    public Employee setAllBranches(Actor actor, long id, boolean enabled) {
        Employee e = accessible(actor, id);
        if (e.allBranches() == enabled) {
            return e;
        }
        jdbc.sql("UPDATE employee SET all_branches = :v, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("v", enabled)
                .param("id", id)
                .update();
        endCompanySessions(e.login(), e.id());
        revokeMobileTokens(e.id());
        audit.record(AuditEntry.of("employee.allBranches", "employee", id)
                .change(Map.of("allBranches", e.allBranches()), Map.of("allBranches", enabled)));
        return get(id);
    }

    /** Oxirgi faol Direktorni bloklash yoki rolini almashtirish mumkin emas (tizim egasiz qolmasin). */
    private void checkNotLastDirector(long id) {
        long others = jdbc.sql("""
                SELECT count(*) FROM employee e JOIN role r ON r.id = e.role_id
                WHERE r.code = 'DIRECTOR' AND e.status <> 'BLOCKED' AND e.id <> :id""")
                .param("id", id)
                .query(Long.class)
                .single();
        if (others == 0) {
            throw YuzplusException.badRequest("employee.lastDirector");
        }
    }

    public record LoginEvent(
            OffsetDateTime at,
            @Schema(description = "OK — kirdi, FAILED — notoʻgʻri parol, BLOCKED — bloklangan") String result,
            @Schema(nullable = true) String device,
            @Schema(nullable = true) String ip) {}

    public record ActionEvent(
            OffsetDateTime at,
            String action,
            String entityType,
            @Schema(nullable = true) String entityId,
            @Schema(nullable = true) String reason) {}

    public record Journal(
            List<LoginEvent> logins,
            List<ActionEvent> actions,
            @Schema(description = "Ochiq sessiyalar soni") int sessions,
            boolean pinSet,
            @Schema(nullable = true) OffsetDateTime pinSetAt) {}

    /** Xodim kartasi (prototip AdminStaff): oxirgi 20 kirish, oxirgi 50 harakat, ochiq sessiyalar, PIN holati. */
    @Transactional(readOnly = true)
    public Journal journal(Actor actor, long id) {
        Employee e = accessible(actor, id);
        // SA5-2: yordam seansida hech kimning kirish IP manzili va qurilmasi koʻrsatilmaydi; ruxsat beruvchining PIN sanasi ham
        boolean support = uz.yuzplus.shared.audit.AuditLog.inSupportSession();
        boolean hidePersonal = uz.yuzplus.shared.audit.AuditLog.hidesPersonalOf(id);
        List<LoginEvent> logins = jdbc.sql("""
                SELECT occurred_at, action, new_value ->> 'device' AS device, host(ip_address) AS ip FROM audit_log
                WHERE entity_type = 'employee' AND entity_id = :id AND action IN ('auth.login', 'auth.loginFailed', 'auth.loginBlocked')
                ORDER BY occurred_at DESC, id DESC LIMIT 20""")
                .param("id", String.valueOf(id))
                .query((rs, n) -> new LoginEvent(rs.getObject("occurred_at", OffsetDateTime.class),
                        switch (rs.getString("action")) {
                            case "auth.login" -> "OK";
                            case "auth.loginBlocked" -> "BLOCKED";
                            default -> "FAILED";
                        },
                        support ? null : rs.getString("device"), support ? null : rs.getString("ip")))
                .list();
        List<ActionEvent> actions = jdbc.sql("""
                SELECT occurred_at, action, entity_type, entity_id, reason FROM audit_log
                WHERE employee_id = :id AND action NOT IN ('auth.login', 'auth.loginFailed', 'auth.loginBlocked')
                ORDER BY occurred_at DESC, id DESC LIMIT 50""")
                .param("id", id)
                .query((rs, n) -> new ActionEvent(rs.getObject("occurred_at", OffsetDateTime.class), rs.getString("action"),
                        rs.getString("entity_type"), rs.getString("entity_id"), rs.getString("reason")))
                .list();
        int sessions = companySessions(e.login(), false);
        return jdbc.sql("SELECT pin_hash IS NOT NULL AS pin_set, pin_set_at FROM employee WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Journal(logins, actions, sessions, rs.getBoolean("pin_set"),
                        hidePersonal ? null : rs.getObject("pin_set_at", OffsetDateTime.class)))
                .single();
    }

    /** Xodimning barcha ochiq sessiyalarini tugatadi; tugatilganlar sonini qaytaradi. */
    @Transactional
    public int endSessions(Actor actor, long id, Grantor grantor) {
        Employee e = manageable(actor, id, grantor);
        checkNotPlatformAccount(id, grantor);
        lockForRevoke(id);
        // faqat shu kompaniyadagi veb-seanslar va mobil tokenlar (hisob boshqa kompaniyada ham boʻlishi mumkin)
        int n = endCompanySessions(e.login(), e.id());
        n += revokeMobileTokens(id);
        unlinkTelegram(id);
        audit.record(AuditEntry.of("employee.endSessions", "employee", id).change(null, Map.of("sessions", n)));
        return n;
    }

    /**
     * Profil → «Boshqalarini tugatish»: xodimning oʻzi — shu kompaniyadagi mobil tokenlar va Telegram bogʻlanishi ham bekor
     * qilinadi ({@link #endSessions} dagi kabi). Bekor qilingan tokenlar sonini qaytaradi.
     */
    @Transactional
    public int endOwnDevices(long employeeId) {
        lockForRevoke(employeeId);
        int n = revokeMobileTokens(employeeId);
        unlinkTelegram(employeeId);
        return n;
    }

    /** PIN-kodni bekor qiladi — xodim keyingi kirishda yangisini oʻrnatadi. */
    @Transactional
    public Employee resetPin(Actor actor, long id, Grantor grantor) {
        Employee e = manageable(actor, id, grantor);
        checkNotPlatformAccount(id, grantor);
        checkCredentialsManageable(actor, e, grantor);
        jdbc.sql("""
                UPDATE employee SET pin_hash = NULL, pin_set_at = NULL, pin_failed_count = 0, pin_locked_until = NULL,
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("employee.resetPin", "employee", id));
        return get(id);
    }

    /**
     * Shu kompaniyadagi veb-seanslarni tugatadi va {@link EmployeeSessionsEnded} eʼlon qiladi — bildirishnomalar oqimi
     * (SSE) ham tranzaksiya yakunlangach yopiladi (eski doira bilan signal olishda davom etmasin).
     */
    private int endCompanySessions(String login, long employeeId) {
        int n = companySessions(login, true);
        events.publishEvent(new EmployeeSessionsEnded(TenantContext.effective().companyId(), employeeId));
        return n;
    }

    /** Xodimning shu kompaniyadagi veb-seanslari: sanash yoki tugatish (P14 — boshqa kompaniya seanslariga tegmaydi). */
    private int companySessions(String login, boolean delete) {
        return jdbc.sql("SELECT platform.company_sessions(:l, :c, CAST(NULL AS text), :d)")
                .param("l", login)
                .param("c", TenantContext.effective().companyId())
                .param("d", delete)
                .query(Integer.class)
                .single();
    }

    /** Telegram bogʻlanishi (tasdiqlar, xabarlar) va kutilayotgan bogʻlash kodlari bekor qilinadi — xodim qayta bogʻlaydi. */
    private boolean unlinkTelegram(long employeeId) {
        int linked = jdbc.sql("DELETE FROM employee_telegram WHERE employee_id = :id").param("id", employeeId).update();
        jdbc.sql("DELETE FROM telegram_link_code WHERE employee_id = :id").param("id", employeeId).update();
        return linked > 0;
    }

    /** Xodim qatorini qulflaydi (Telegram bogʻlash bilan bir tartibda: avval xodim qatori); joriy holatni qaytaradi. */
    private String lockRow(long id) {
        return jdbc.sql("SELECT status FROM employee WHERE id = :id FOR UPDATE").param("id", id).query(String.class).single();
    }

    /** {@link #lockRow} kabi tartib, lekin xodimga havola qiluvchi yozuvlarni (FK) toʻxtatmaydi — holat oʻzgarmaydigan amallar uchun. */
    private void lockForRevoke(long id) {
        jdbc.sql("SELECT id FROM employee WHERE id = :id FOR NO KEY UPDATE").param("id", id).query(Long.class).single();
    }

    /** Haydovchi ilovasi qurilma tokenlari ham sessiya bilan birga bekor qilinadi (M2). */
    private int revokeMobileTokens(long employeeId) {
        int n = jdbc.sql("""
                UPDATE mobile_device_token SET revoked_at = now(), revoke_reason = 'ADMIN'
                WHERE employee_id = :id AND revoked_at IS NULL""")
                .param("id", employeeId)
                .update();
        // push bildirishnoma qurilmalari ham (qayta kirganda ilova tokenni yana yuboradi)
        jdbc.sql("UPDATE device_token SET active = false WHERE employee_id = :id AND active").param("id", employeeId).update();
        return n;
    }

    private Employee get(long id) {
        return jdbc.sql(SELECT + " WHERE e.id = :id").param("id", id).query(Employees::map).single();
    }

    /** Topilmasa yoki boshqa filialniki bo'lsa — 404 (boshqa filial xodimi borligini ham bildirmaymiz). */
    private Employee accessible(Actor actor, long id) {
        Employee e = jdbc.sql(SELECT + " WHERE e.id = :id")
                .param("id", id)
                .query(Employees::map)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!actor.allBranches() && (e.branchId() == null || !actor.canAccessBranch(e.branchId()))) {
            throw YuzplusException.notFound("error.notFound");
        }
        return e;
    }

    /**
     * Xodimni boshqarish (tahrir, parol, PIN, blok, sessiyalar): nishon rolini beruvchi berishi mumkin boʻlishi kerak
     * ({@link #checkAssignable}); «Barcha filiallar» doirali xodimni — faqat Direktor. Oʻzini — cheklovsiz (rolini oʻzgartirish alohida taqiq).
     */
    private Employee manageable(Actor actor, long id, Grantor g) {
        Employee e = accessible(actor, id);
        if (g == null || g.director() || e.id() == actor.employeeId()) {
            return e;
        }
        if (e.allBranches()) {
            throw YuzplusException.forbidden("employee.manageForbidden");
        }
        try {
            checkAssignable(e.roleCode(), g);
        } catch (YuzplusException ex) {
            throw YuzplusException.forbidden("employee.manageForbidden");
        }
        return e;
    }

    /** Hisob platforma administratoriga tegishli boʻlsa — kirish maʼlumotlari faqat platformada tiklanadi. */
    private void checkNotPlatformAccount(long id, Grantor g) {
        if (g == null) {
            return;
        }
        checkNotPlatformAccount(id);
    }

    private void checkNotPlatformAccount(long id) {
        boolean platform = jdbc.sql("""
                SELECT e.login = :owner OR COALESCE(yuzplus_account_is_platform(e.account_id, e.login), false) FROM employee e WHERE e.id = :id""")
                .param("id", id).param("owner", ownerLogin).query(Boolean.class).optional().orElse(false);
        if (platform) {
            throw YuzplusException.forbidden("employee.platformAccount");
        }
    }

    /**
     * Kirish maʼlumotlari (parol, PIN, login, telefon): Direktor boʻlmagan beruvchida nishon rolining barcha imtiyozli
     * ruxsatlari (pul va boshqaruv guruhlari, Direktor/yuqori tasdiq, nozik kalitlar) boʻlishi shart; xodimlarni tahrirlash
     * huquqli (teng huquqli) xodimni — faqat Direktor. Oʻzini — alohida qoidalar.
     */
    private void checkCredentialsManageable(Actor actor, Employee e, Grantor g) {
        if (g == null || e.id() == actor.employeeId()) {
            return;
        }
        // hisob boshqa kompaniyada ham ishlatiladi — kirish maʼlumotlari u yerga ham taʼsir qiladi: faqat xodimning oʻzi
        boolean shared = jdbc.sql("SELECT COALESCE(yuzplus_account_shared(account_id), false) FROM employee WHERE id = :id")
                .param("id", e.id()).query(Boolean.class).optional().orElse(false);
        if (shared) {
            throw YuzplusException.forbidden("employee.sharedAccount");
        }
        checkPrivilegesCovered(actor, e, g);
    }

    /** Direktor boʻlmagan beruvchida nishon rolining barcha imtiyozli ruxsatlari bor va nishon unga teng huquqli emas. */
    private void checkPrivilegesCovered(Actor actor, Employee e, Grantor g) {
        if (g == null || g.director() || e.id() == actor.employeeId()) {
            return;
        }
        List<String> keys = jdbc.sql("""
                SELECT rp.permission_key FROM role_permission rp JOIN role r ON r.id = rp.role_id
                JOIN permission p ON p.key = rp.permission_key
                WHERE r.code = :c""" + " AND " + PrivilegedPermissions.CONDITION + " ORDER BY 1")
                .param("c", e.roleCode()).param("sensitive", PrivilegedPermissions.SENSITIVE).query(String.class).list();
        if (keys.contains("staff.edit") || !g.permissions().containsAll(keys)) {
            throw YuzplusException.forbidden("employee.credentialsDirectorOnly");
        }
    }

    /** Login shu kompaniyada boʻsh, lekin ishlatib boʻlmaydi (boshqa joyda band yoki platformaga ajratilgan) — sababi aytilmaydi. */
    private boolean loginUnavailable(String login, Grantor g) {
        return loginReserved(login) || (g != null && login.equals(ownerLogin));
    }

    /** XV-2: kim rol beryapti — Direktormi va oʻz ruxsatlari. {@code null} — tekshiruvsiz (ichki: birinchi sozlash). */
    public record Grantor(boolean director, Set<String> permissions) {}

    /**
     * XV-2: Direktor / Bosh administrator rolini — faqat Direktor; «Barcha filiallar» doirali rolni — faqat Direktor;
     * nozik ruxsatli (rollar, xodimlar tahriri, sozlamalar, tannarx, «faqat Direktor») rolni — beruvchida shu ruxsat boʻlsagina.
     */
    void checkAssignable(String roleCode, Grantor g) {
        if (g == null || g.director()) {
            return;
        }
        if ("DIRECTOR".equals(roleCode) || "ADMIN".equals(roleCode)) {
            throw YuzplusException.forbidden("employee.roleDirectorOnly");
        }
        boolean all = jdbc.sql("SELECT scope = 'all' FROM role WHERE code = :c").param("c", roleCode).query(Boolean.class).optional().orElse(false);
        if (all) {
            throw YuzplusException.forbidden("employee.roleDirectorOnly");
        }
        List<String> keys = jdbc.sql("""
                SELECT rp.permission_key FROM role_permission rp JOIN role r ON r.id = rp.role_id
                JOIN permission p ON p.key = rp.permission_key
                WHERE r.code = :c""" + " AND " + PrivilegedPermissions.CONDITION + " ORDER BY 1")
                .param("c", roleCode).param("sensitive", PrivilegedPermissions.SENSITIVE).query(String.class).list();
        for (String k : keys) {
            if (!g.permissions().contains(k)) {
                throw YuzplusException.forbidden("employee.roleExceedsOwn", k);
            }
        }
    }

    /** Birinchi sozlash (ustoz) — beruvchi tekshiruvisiz; boshqa joydan chaqirilmaydi. */
    @Transactional
    public Employee createDuringSetup(NewEmployee n) {
        return create(n, null);
    }

    @Transactional
    public Employee create(NewEmployee n, Grantor grantor) {
        passwords.check(n.temporaryPassword(), n.login());
        Long roleId = roleId(n.roleCode());
        checkAssignable(n.roleCode(), grantor);
        checkBranch(n.branchId());
        String fullName = fullName(n.fullName(), n.firstName(), n.lastName());
        if (limit > 0) {
            // Parallel qoʻshishda chegaradan oshmasin
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('employee.limit')::bigint # yuzplus_lock_salt())").query(Object.class).single();
            if (seats().used() >= limit) {
                throw YuzplusException.conflict("employee.limit", limit);
            }
        }
        String login = n.login().strip().toLowerCase(Locale.ROOT);
        if (loginTaken(login, null)) {
            throw YuzplusException.conflict("employee.loginTaken", login);
        }
        if (loginUnavailable(login, grantor)) {
            throw YuzplusException.conflict("employee.loginUnavailable");
        }
        long id;
        try {
            id = jdbc.sql("""
                    INSERT INTO employee (login, full_name, last_name, first_name, middle_name, phone, position, role_id, branch_id,
                                          password_hash, must_change_password)
                    VALUES (:login, :name, :last, :first, :mid, :phone, :position, :role, :branch, :hash, true) RETURNING id""")
                    .param("login", login)
                    .param("name", fullName)
                    .param("last", blankToNull(n.lastName()))
                    .param("first", blankToNull(n.firstName()))
                    .param("mid", blankToNull(n.middleName()))
                    .param("phone", Phones.normalize(n.phone()))
                    .param("position", blankToNull(n.position()))
                    .param("role", roleId)
                    .param("branch", n.branchId())
                    .param("hash", encoder.encode(n.temporaryPassword()))
                    .query(Long.class)
                    .single();
        } catch (DuplicateKeyException e) {
            // oldindan tekshirilgan — bu yerda faqat parallel yozuv yoki baza himoyasi (tranzaksiya endi yaroqsiz)
            throw YuzplusException.conflict("employee.loginUnavailable");
        }
        assignPlaces(id, n.roleCode(), n.branchId(), n.warehouseIds(), n.cashAccountIds());
        Map<String, Object> snapshot = new HashMap<>();
        snapshot.put("login", login);
        snapshot.put("fullName", fullName);
        snapshot.put("role", n.roleCode());
        snapshot.put("branchId", n.branchId());
        audit.record(AuditEntry.of("employee.create", "employee", id).change(null, snapshot));
        return get(id);
    }

    /**
     * Xodim maʼlumotlarini tahrirlash (prototip WizStaff/AdminStaff paneli). Login oʻzgarsa ochiq sessiyalari tugatiladi.
     * Oʻz rolini oʻzgartirib boʻlmaydi (oʻzini qulflab qoʻymasin).
     */
    @Transactional
    public Employee update(Actor actor, long id, EmployeeChange c, Grantor grantor) {
        Employee before = manageable(actor, id, grantor);
        Long roleId = roleId(c.roleCode());
        if (!before.roleCode().equals(c.roleCode())) {
            // rolni almashtirish — kirish maʼlumotlari darajasidagi imtiyoz talab qilinadi (eski rol boʻyicha ham)
            checkPrivilegesCovered(actor, before, grantor);
            checkAssignable(c.roleCode(), grantor);
        }
        if (id == actor.employeeId() && !before.roleCode().equals(c.roleCode())) {
            throw YuzplusException.badRequest("employee.cannotChangeOwnRole");
        }
        if ("DIRECTOR".equals(before.roleCode()) && !"DIRECTOR".equals(c.roleCode())) {
            checkNotLastDirector(id);
        }
        checkBranch(c.branchId());
        String login = c.login().strip().toLowerCase(Locale.ROOT);
        if (!before.login().equals(login)
                || !java.util.Objects.equals(Phones.normalizeChanged(c.phone(), before.phone()), before.phone())) {
            checkNotPlatformAccount(id, grantor);
            checkCredentialsManageable(actor, before, grantor);
        }
        if (loginTaken(login, id)) {
            throw YuzplusException.conflict("employee.loginTaken", login);
        }
        if (!before.login().equals(login) && (login.equals(ownerLogin) || loginUnavailable(login, grantor))) {
            throw YuzplusException.conflict("employee.loginUnavailable");
        }
        String fullName = fullName(null, c.firstName(), c.lastName());
        try {
            jdbc.sql("""
                    UPDATE employee SET login = :login, full_name = :name, last_name = :last, first_name = :first, middle_name = :mid,
                           phone = :phone, position = :position, role_id = :role, branch_id = :branch, email = :email,
                           birth_date = :birth, updated_at = now(), version = version + 1
                    WHERE id = :id""")
                    .param("login", login)
                    .param("name", fullName)
                    .param("last", blankToNull(c.lastName()))
                    .param("first", blankToNull(c.firstName()))
                    .param("mid", blankToNull(c.middleName()))
                    .param("phone", Phones.normalizeChanged(c.phone(), before.phone()))
                    .param("position", blankToNull(c.position()))
                    .param("email", email(c.email()))
                    .param("birth", c.birthDate())
                    .param("role", roleId)
                    .param("branch", c.branchId())
                    .param("id", id)
                    .update();
        } catch (DuplicateKeyException e) {
            // oldindan tekshirilgan — bu yerda faqat parallel yozuv yoki baza himoyasi (tranzaksiya endi yaroqsiz)
            throw YuzplusException.conflict("employee.loginUnavailable");
        }
        assignPlaces(id, c.roleCode(), c.branchId(), c.warehouseIds(), c.cashAccountIds());
        boolean access = !before.login().equals(login) || !before.roleCode().equals(c.roleCode())
                || !java.util.Objects.equals(before.branchId(), c.branchId());
        if (access) {
            // Yangi login / rol / filial keyingi kirishda kuchga kiradi
            endCompanySessions(before.login(), before.id());
            revokeMobileTokens(before.id());
        }
        Employee after = get(id);
        audit.record(AuditEntry.of("employee.update", "employee", id).change(snapshot(before), snapshot(after)));
        return after;
    }

    /**
     * Oʻz maʼlumotlarini tahrirlash (Profil, egasi 13.11 O0): F.I.Sh., login (unikal), telefon, email, lavozim, tugʻilgan sana.
     * Rol va filial doirasi oʻzgarmaydi. Sessiyani yangilash — chaqiruvchida (login va ism darhol koʻrinsin).
     */
    @Transactional
    public Employee updateSelf(long id, SelfChange c) {
        return updateSelf(id, c, null);
    }

    /** {@code keepSessionId} — joriy seans; login oʻzgarsa undan boshqa barcha veb-seanslar tugatiladi. */
    @Transactional
    public Employee updateSelf(long id, SelfChange c, String keepSessionId) {
        Employee before = get(id);
        String login = c.login().strip().toLowerCase(Locale.ROOT);
        if (!before.login().equals(login)) {
            // platforma hisobining logini faqat platformada oʻzgaradi
            checkNotPlatformAccount(id);
        }
        if (loginTaken(login, id)) {
            throw YuzplusException.conflict("employee.loginTaken", login);
        }
        if (!before.login().equals(login) && (login.equals(ownerLogin) || loginReserved(login))) {
            throw YuzplusException.conflict("employee.loginUnavailable");
        }
        String fullName = fullName(null, c.firstName(), c.lastName());
        try {
            jdbc.sql("""
                    UPDATE employee SET login = :login, full_name = :name, last_name = :last, first_name = :first, middle_name = :mid,
                           phone = :phone, email = :email, position = :position, birth_date = :birth, updated_at = now(),
                           version = version + 1
                    WHERE id = :id""")
                    .param("login", login)
                    .param("name", fullName)
                    .param("last", blankToNull(c.lastName()))
                    .param("first", blankToNull(c.firstName()))
                    .param("mid", blankToNull(c.middleName()))
                    .param("phone", Phones.normalizeChanged(c.phone(), before.phone()))
                    .param("email", email(c.email()))
                    .param("position", blankToNull(c.position()))
                    .param("birth", c.birthDate())
                    .param("id", id)
                    .update();
        } catch (DuplicateKeyException e) {
            // oldindan tekshirilgan — bu yerda faqat parallel yozuv yoki baza himoyasi (tranzaksiya endi yaroqsiz)
            throw YuzplusException.conflict("employee.loginUnavailable");
        }
        if (!before.login().equals(login)) {
            // Login hisobda (hamma kompaniyada bitta): joriydan boshqa barcha seanslar tugaydi — yangi login bilan qayta kiriladi
            // (seanslar jadvali — platformada: kompaniya rolisiz; kompaniya roliga jadval ruxsati yoʻq)
            roles.platform(() -> jdbc.sql("""
                    DELETE FROM platform.spring_session
                    WHERE principal_name = :o AND (CAST(:keep AS text) IS NULL OR session_id <> :keep)""")
                    .param("o", before.login())
                    .param("keep", keepSessionId)
                    .update());
        }
        Employee after = get(id);
        audit.record(AuditEntry.of("profile.update", "employee", id).change(snapshot(before), snapshot(after)));
        return after;
    }

    /** Login taklifi (ism bosh harfi + «.» + familiya, lotinda) va berilgan login boʻshligi. */
    @Transactional(readOnly = true)
    public LoginCheck checkLogin(String firstName, String lastName, String login, Long exceptId) {
        return checkLogin(null, firstName, lastName, login, exceptId, null);
    }

    /**
     * XB4 (egasi 01.12): login kompaniya boʻyicha yagona. Band boʻlsa — egasining filiali, (ruxsat doirasida) ismi va boʻsh
     * variantlar: raqam bilan ({@code m.sharipova2}) va xodim filiali kodi bilan ({@code m.sharipova.shf}).
     */
    @Transactional(readOnly = true)
    public LoginCheck checkLogin(Actor actor, String firstName, String lastName, String login, Long exceptId, Long branchId) {
        String base = latin(firstName).isEmpty() && latin(lastName).isEmpty() ? ""
                : (latin(firstName).isEmpty() ? "" : latin(firstName).substring(0, 1)) + "." + latin(lastName);
        String suggested = "";
        if (base.length() >= 3) {
            suggested = freeWithNumber(base, exceptId);
        }
        if (login == null || login.isBlank()) {
            return new LoginCheck(suggested, null, null, null, List.of());
        }
        String l = login.strip().toLowerCase(Locale.ROOT);
        Optional<LoginHolder> holder = jdbc.sql("""
                SELECT e.branch_id, b.name, e.full_name, e.all_branches FROM employee e LEFT JOIN branch b ON b.id = e.branch_id
                WHERE e.login = :l AND e.id <> :x""")
                .param("l", l)
                .param("x", exceptId == null ? -1L : exceptId)
                .query((rs, n) -> new LoginHolder(rs.getObject(1, Long.class), rs.getString(2), rs.getString(3), rs.getBoolean(4)))
                .optional();
        if (holder.isEmpty()) {
            if (loginUnavailableFor(l, exceptId)) {
                // boshqa joyda band yoki platformaga ajratilgan — sababi va egasi aytilmaydi (create/update dagidek)
                return new LoginCheck(suggested, false, null, null, List.of(freeWithNumber(l, exceptId)));
            }
            return new LoginCheck(suggested, true, null, null, List.of());
        }
        LoginHolder h = holder.get();
        boolean visible = actor != null && (actor.allBranches() || (h.branchId() != null && actor.canAccessBranch(h.branchId())));
        java.util.LinkedHashSet<String> alts = new java.util.LinkedHashSet<>();
        alts.add(freeWithNumber(l, exceptId));
        if (branchId != null) {
            jdbc.sql("SELECT lower(code) FROM branch WHERE id = :b").param("b", branchId).query(String.class).optional()
                    .map(c -> l + "." + latin(c))
                    .filter(c -> c.length() <= 64 && !loginTaken(c, exceptId) && !loginUnavailableFor(c, exceptId))
                    .ifPresent(alts::add);
        }
        return new LoginCheck(suggested, false, h.allBranches() ? null : h.branchName(), visible ? h.fullName() : null, List.copyOf(alts));
    }

    /** Shu kompaniyada boʻsh login ishlatib boʻlmaydimi ({@code exceptId} xodimning hozirgi logini — boʻsh). */
    private boolean loginUnavailableFor(String login, Long exceptId) {
        if (exceptId != null && jdbc.sql("SELECT EXISTS (SELECT 1 FROM employee WHERE id = :x AND login = :l)")
                .param("x", exceptId).param("l", login).query(Boolean.class).single()) {
            return false;
        }
        return login.equals(ownerLogin) || loginReserved(login);
    }

    private String freeWithNumber(String base, Long exceptId) {
        String candidate = base;
        for (int i = 2; loginTaken(candidate, exceptId) || loginUnavailableFor(candidate, exceptId); i++) {
            candidate = base + i;
        }
        return candidate;
    }

    @Transactional(readOnly = true)
    public Seats seats() {
        return seats(null);
    }

    /** XB5: kompaniya boʻyicha jami (tarif chegarasi) va {@code branchId} berilsa — shu filialdagisi. Bloklangan oʻrin egallamaydi. */
    @Transactional(readOnly = true)
    public Seats seats(Long branchId) {
        long used = jdbc.sql("SELECT count(*) FROM employee WHERE status <> 'BLOCKED'").query(Long.class).single();
        Long branchUsed = branchId == null ? null
                : jdbc.sql("SELECT count(*) FROM employee WHERE status <> 'BLOCKED' AND (branch_id = :b OR all_branches)")
                        .param("b", branchId).query(Long.class).single();
        return new Seats(used, limit > 0 ? limit : null, branchUsed);
    }

    private void assignPlaces(long id, String roleCode, Long branchId, List<Long> warehouseIds, List<Long> cashIds) {
        warehouses.assignKeeper(id, branchId, rolePermits(roleCode, "special.whs") && branchId != null ? warehouseIds : List.of());
        cashiers.assign(id, branchId, rolePermits(roleCode, "special.till") && branchId != null ? cashIds : List.of());
    }

    private boolean rolePermits(String roleCode, String permission) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM role_permission rp JOIN role r ON r.id = rp.role_id
                               WHERE r.code = :c AND rp.permission_key = :p)""")
                .param("c", roleCode)
                .param("p", permission)
                .query(Boolean.class)
                .single();
    }

    private Long roleId(String code) {
        return jdbc.sql("SELECT id FROM role WHERE code = :c AND active")
                .param("c", code)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.badRequest("employee.roleUnknown"));
    }

    private void checkBranch(Long branchId) {
        if (branchId == null) {
            return;
        }
        boolean branchExists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM branch WHERE id = :b)")
                .param("b", branchId)
                .query(Boolean.class)
                .single();
        if (!branchExists) {
            throw YuzplusException.badRequest("employee.branchUnknown");
        }
    }

    /** «100+ ID» hisobi shu kompaniyaga ulanib boʻlmaydigan login (bazadagi funksiya; platforma yoʻq boʻlsa — false). */
    private boolean loginReserved(String login) {
        return jdbc.sql("SELECT yuzplus_account_login_reserved(:l)").param("l", login).query(Boolean.class).single();
    }

    private boolean loginTaken(String login, Long exceptId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM employee WHERE login = :l AND id <> :x)")
                .param("l", login)
                .param("x", exceptId == null ? -1L : exceptId)
                .query(Boolean.class)
                .single();
    }

    private static String fullName(String fullName, String first, String last) {
        if (fullName != null && !fullName.isBlank()) {
            return fullName.strip();
        }
        String f = first == null ? "" : first.strip();
        String l = last == null ? "" : last.strip();
        if (f.isEmpty() || l.isEmpty()) {
            throw YuzplusException.badRequest("employee.nameRequired");
        }
        return f + " " + l;
    }

    private static Map<String, Object> snapshot(Employee e) {
        Map<String, Object> m = new HashMap<>();
        m.put("login", e.login());
        m.put("fullName", e.fullName());
        m.put("middleName", e.middleName());
        m.put("phone", e.phone());
        m.put("email", e.email());
        m.put("position", e.position());
        m.put("birthDate", e.birthDate() == null ? null : e.birthDate().toString());
        m.put("role", e.roleCode());
        m.put("branchId", e.branchId());
        m.put("warehouseIds", e.warehouseIds());
        m.put("cashAccountIds", e.cashAccountIds());
        return m;
    }

    private static final String[][] CYR = {
        {"ё", "yo"}, {"ж", "j"}, {"ц", "ts"}, {"ч", "ch"}, {"ш", "sh"}, {"щ", "sh"}, {"ю", "yu"}, {"я", "ya"}, {"ў", "o"},
        {"қ", "q"}, {"ғ", "g"}, {"ҳ", "h"}, {"а", "a"}, {"б", "b"}, {"в", "v"}, {"г", "g"}, {"д", "d"}, {"е", "e"}, {"з", "z"},
        {"и", "i"}, {"й", "y"}, {"к", "k"}, {"л", "l"}, {"м", "m"}, {"н", "n"}, {"о", "o"}, {"п", "p"}, {"р", "r"}, {"с", "s"},
        {"т", "t"}, {"у", "u"}, {"ф", "f"}, {"х", "x"}, {"ы", "i"}, {"э", "e"}
    };

    /** Login uchun lotin harflari: kirill → lotin, faqat a–z va raqamlar. */
    static String latin(String s) {
        String x = Optional.ofNullable(s).orElse("").strip().toLowerCase(Locale.ROOT);
        for (String[] p : CYR) {
            x = x.replace(p[0], p[1]);
        }
        return x.replaceAll("[^a-z0-9]", "");
    }

    @Transactional(readOnly = true)
    public long count() {
        return jdbc.sql("SELECT count(*) FROM employee").query(Long.class).single();
    }

    private static String email(String s) {
        String v = blankToNull(s);
        return v == null ? null : v.toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
