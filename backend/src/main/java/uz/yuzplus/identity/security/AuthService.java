package uz.yuzplus.identity.security;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/** Login va parol almashtirish. Xato matnlari i18n kalitlari bilan ({@code auth.*}). */
@Service
public class AuthService {

    /** Login topilmasa ham parol tekshiruvi bajariladi — javob vaqti bo'yicha loginni taxmin qilib bo'lmasin. */
    private final String dummyHash;

    private final EmployeeAccounts accounts;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final AuditLog audit;
    private final LoginThrottle throttle;

    private final PasswordPolicy passwords;

    private final CurrentPasswordCheck currentPasswordCheck;

    AuthService(EmployeeAccounts accounts, PasswordEncoder encoder, Clock clock, AuditLog audit, LoginThrottle throttle,
            PasswordPolicy passwords, CurrentPasswordCheck currentPasswordCheck) {
        this.currentPasswordCheck = currentPasswordCheck;
        this.passwords = passwords;
        this.accounts = accounts;
        this.throttle = throttle;
        this.encoder = encoder;
        this.clock = clock;
        this.audit = audit;
        this.dummyHash = encoder.encode("yuzplus-dummy-password");
    }

    /** Xodim logini formati (bazadagi {@code employee.login} cheklovi bilan bir xil). */
    private static final java.util.regex.Pattern LOGIN_FORMAT = java.util.regex.Pattern.compile("^[a-z0-9._-]{3,64}$");

    public static String normalizeLogin(String login) {
        return login.strip().toLowerCase(Locale.ROOT);
    }

    /** Muvaffaqiyatsiz urinish ham hisoblanishi uchun xatoda ham commit qilinadi. */
    @Transactional(noRollbackFor = YuzplusException.class, propagation = Propagation.REQUIRED)
    public UsernamePasswordAuthenticationToken login(String rawLogin, String password) {
        String login = normalizeLogin(rawLogin);
        var now = clock.instant();
        if (!LOGIN_FORMAT.matcher(login).matches()) {
            // bunday login boʻlishi mumkin emas — javob va vaqt notanish logindagidek, cheklov yozuvi yaratilmaydi
            encoder.matches(password, dummyHash);
            throw YuzplusException.unauthorized("auth.badCredentialsLeft", LoginThrottle.MAX_ATTEMPTS - 1);
        }
        String key = ThrottleKeys.of("employee-login", login);
        throttle.acquire(key, now);
        var account = accounts.findByLogin(login);
        if (account.isEmpty()) {
            encoder.matches(password, dummyHash);
            throw throttle.fail(key, now);
        }
        var a = account.get();
        var actor = new Actor(a.id(), a.branchId(), YuzplusPrincipal.allBranches(a.roleCode(), a.allBranches()));
        if (!encoder.matches(password, a.passwordHash())) {
            accounts.recordFailedLogin(a.id());
            audit.record(AuditEntry.of("auth.loginFailed", "employee", a.id()).change(null, device()), actor);
            throw throttle.fail(key, now);
        }
        throttle.reset(key);
        if (a.blocked()) {
            audit.record(AuditEntry.of("auth.loginBlocked", "employee", a.id()).change(null, device()), actor);
            throw YuzplusException.forbidden("auth.blocked");
        }
        accounts.recordSuccessfulLogin(a.id(), now);
        audit.record(AuditEntry.of("auth.login", "employee", a.id()).change(null, device()), actor);
        return authenticationFor(a);
    }

    /** Kirish qurilmasi (User-Agent, qisqartirilgan) — xodim kartasidagi «Kirishlar» uchun. */
    private static java.util.Map<String, String> device() {
        String ua = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                        instanceof org.springframework.web.context.request.ServletRequestAttributes attrs
                ? attrs.getRequest().getHeader("User-Agent")
                : null;
        if (ua == null || ua.isBlank()) {
            return null;
        }
        String v = ua.strip();
        return java.util.Map.of("device", v.length() > 160 ? v.substring(0, 160) : v);
    }

    /** Sessiyani yangilash uchun (masalan, rol o'zgargandan keyin) — bazadan qayta o'qiydi. */
    @Transactional(readOnly = true)
    public UsernamePasswordAuthenticationToken reload(long employeeId) {
        var a = accounts.findById(employeeId).orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        if (a.blocked()) {
            throw YuzplusException.forbidden("auth.blocked");
        }
        return authenticationFor(a);
    }

    /** Ichki chaqiruvda 4 argumentli metod sozlamasi ishlamaydi — shu yerda ham: notoʻgʻri urinishlar hisoblagichi saqlansin. */
    @Transactional(noRollbackFor = YuzplusException.class)
    public void changePassword(long employeeId, String currentPassword, String newPassword) {
        changePassword(employeeId, currentPassword, newPassword, null);
    }

    /** {@code keepSessionId} — joriy seans (qoladi); qolgan seanslar va mobil tokenlar bekor qilinadi. */
    @Transactional(noRollbackFor = YuzplusException.class)
    public void changePassword(long employeeId, String currentPassword, String newPassword, String keepSessionId) {
        var a = accounts.findById(employeeId).orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        currentPasswordCheck.verify(employeeId, () -> encoder.matches(currentPassword, a.passwordHash()));
        if (currentPassword.equals(newPassword)) {
            throw YuzplusException.badRequest("auth.passwordSame");
        }
        passwords.check(newPassword);
        accounts.changePassword(employeeId, encoder.encode(newPassword), clock.instant());
        accounts.endOtherSessions(employeeId, a.login(), keepSessionId);
        audit.record(AuditEntry.of("auth.passwordChanged", "employee", employeeId), new Actor(a.id(), a.branchId(), YuzplusPrincipal.allBranches(a.roleCode(), a.allBranches())));
    }

    private UsernamePasswordAuthenticationToken authenticationFor(EmployeeAccounts.Account a) {
        List<String> permissions = accounts.permissionsOf(a.roleId());
        var principal = new YuzplusPrincipal(a.id(), a.login(), a.fullName(), a.roleCode(), a.roleName(), a.branchId(),
                a.mustChangePassword(), new HashSet<>(permissions), a.allBranches());
        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_" + a.roleCode()));
        permissions.forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities);
    }
}
