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
import uz.yuzplus.identity.telegram.SecurityAlerts;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.PlatformDirectory;

/** Login va parol almashtirish. Xato matnlari i18n kalitlari bilan ({@code auth.*}). */
@Service
public class AuthService {

    /** XH-3: yangi qurilmadan kirsa direktorlarga xabar boriladigan rollar (barcha filiallar, toʻliq huquq). */
    private static final java.util.Set<String> PRIVILEGED = java.util.Set.of("DIRECTOR", "ADMIN");

    /** Login topilmasa ham parol tekshiruvi bajariladi — javob vaqti bo'yicha loginni taxmin qilib bo'lmasin. */
    private final String dummyHash;

    private final EmployeeAccounts accounts;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final AuditLog audit;
    private final LoginThrottle throttle;
    private final LoginIpThrottle ipThrottle;
    private final SecurityAlerts alerts;

    private final PasswordPolicy passwords;

    private final CurrentPasswordCheck currentPasswordCheck;

    /** «100+ ID» hisobi holati: hisob bloklangan boʻlsa — hech bir kompaniyaga kirilmaydi (veb ham, mobil token ham). */
    private final PlatformDirectory directory;

    AuthService(EmployeeAccounts accounts, PasswordEncoder encoder, Clock clock, AuditLog audit, LoginThrottle throttle,
            LoginIpThrottle ipThrottle, SecurityAlerts alerts, PasswordPolicy passwords, CurrentPasswordCheck currentPasswordCheck,
            PlatformDirectory directory) {
        this.directory = directory;
        this.currentPasswordCheck = currentPasswordCheck;
        this.passwords = passwords;
        this.alerts = alerts;
        this.ipThrottle = ipThrottle;
        this.accounts = accounts;
        this.throttle = throttle;
        this.encoder = encoder;
        this.clock = clock;
        this.audit = audit;
        this.dummyHash = encoder.encode("yuzplus-dummy-password");
    }

    /** Xodim logini formati (bazadagi {@code platform.account.login} cheklovi bilan bir xil). */
    static final java.util.regex.Pattern LOGIN_FORMAT = java.util.regex.Pattern.compile("^[a-z0-9._-]{3,64}$");

    public static String normalizeLogin(String login) {
        return login.strip().toLowerCase(Locale.ROOT);
    }

    /** Muvaffaqiyatsiz urinish ham hisoblanishi uchun xatoda ham commit qilinadi. */
    @Transactional(noRollbackFor = YuzplusException.class, propagation = Propagation.REQUIRED)
    public UsernamePasswordAuthenticationToken login(String rawLogin, String password) {
        String login = normalizeLogin(rawLogin);
        var now = clock.instant();
        String ip = LoginIpThrottle.currentIp();
        ipThrottle.checkNotLocked(ip);
        if (!LOGIN_FORMAT.matcher(login).matches()) {
            // bunday login boʻlishi mumkin emas — javob va vaqt notanish logindagidek, cheklov yozuvi yaratilmaydi
            encoder.matches(password, dummyHash);
            ipFailed(ip, login);
            throw YuzplusException.unauthorized("auth.badCredentialsLeft", LoginThrottle.MAX_ATTEMPTS - 1);
        }
        String key = ThrottleKeys.of("employee-login", login);
        throttle.acquire(key, now);
        var account = accounts.findByLogin(login);
        if (account.isEmpty()) {
            encoder.matches(password, dummyHash);
            ipFailed(ip, login);
            throw throttle.fail(key, now);
        }
        var a = account.get();
        var actor = new Actor(a.id(), a.branchId(), YuzplusPrincipal.allBranches(a.roleCode(), a.allBranches()));
        if (!encoder.matches(password, a.passwordHash())) {
            accounts.recordFailedLogin(a.id());
            audit.record(AuditEntry.of("auth.loginFailed", "employee", a.id()).change(null, device()), actor);
            ipFailed(ip, login);
            YuzplusException failure = throttle.fail(key, now);
            if ("auth.locked".equals(failure.getMessage())) {
                alerts.toDirectors("⚠️ 100+ xavfsizlik: «" + a.fullName() + "» (" + login + ") hisobiga " + LoginThrottle.MAX_ATTEMPTS
                        + " marta notoʻgʻri parol kiritildi — kirish " + LoginThrottle.LOCK.toMinutes() + " daqiqaga yopildi."
                        + where(ip), "/settings/employees/" + a.id());
            }
            throw failure;
        }
        throttle.reset(key);
        if (a.blocked() || directory.accountBlocked(a.login())) {
            audit.record(AuditEntry.of("auth.loginBlocked", "employee", a.id()).change(null, device()), actor);
            throw YuzplusException.forbidden("auth.blocked");
        }
        var dev = device();
        if (PRIVILEGED.contains(a.roleCode()) && dev != null && accounts.isNewDevice(a.id(), dev.get("device"))) {
            alerts.toDirectors("ℹ️ 100+ xavfsizlik: «" + a.fullName() + "» (" + login + ") yangi qurilmadan kirdi."
                    + " Agar bu u boʻlmasa — parolni almashtiring va seanslarni yoping." + where(ip), "/settings/employees/" + a.id());
        }
        accounts.recordSuccessfulLogin(a.id(), now);
        audit.record(AuditEntry.of("auth.login", "employee", a.id()).change(null, device()), actor);
        return authenticationFor(a);
    }

    /** IP boʻyicha xatoni yozadi; manzil shu urinish bilan yopilsa — direktorga xabar. */
    private void ipFailed(String ip, String login) {
        if (ipThrottle.fail(ip, login)) {
            alerts.toDirectors("⚠️ 100+ xavfsizlik: bitta tarmoqdan turli loginlarga koʻp notoʻgʻri kirish urinishi (parol terish)."
                    + " Bu manzildan kirish " + LoginIpThrottle.LOCK.toMinutes() + " daqiqaga yopildi." + where(ip), "/settings/employees");
        }
    }

    private static String where(String ip) {
        var d = device();
        return (ip == null ? "" : "\nIP: " + ip) + (d == null ? "" : "\nQurilma: " + d.get("device"));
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

    /** Xodimning joriy logini (bazadan) — seansdagi qiymatga tayanilmaydi. */
    @Transactional(readOnly = true)
    public String currentLogin(long employeeId) {
        return accounts.findById(employeeId).filter(a -> !a.blocked()).map(EmployeeAccounts.Account::login)
                .orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    /**
     * Sessiyani yangilash uchun (masalan, rol o'zgargandan keyin) — bazadan qayta o'qiydi. Faqat oʻqiydi; kutilgan rad
     * (bloklangan / topilmadi) tashqi tranzaksiyani «rollback-only» qilmaydi — masalan, {@code MobileTokens.login}
     * ({@code noRollbackFor}) 403 ni 500 ({@code UnexpectedRollbackException}) ga aylantirmasin va urinishlar hisobi saqlansin.
     */
    @Transactional(readOnly = true, noRollbackFor = YuzplusException.class)
    public UsernamePasswordAuthenticationToken reload(long employeeId) {
        var a = accounts.findById(employeeId).orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        if (a.blocked() || directory.accountBlocked(a.login())) {
            throw YuzplusException.forbidden("auth.blocked");
        }
        return authenticationFor(a);
    }

    /**
     * Kompaniya almashtirish — yangi kompaniya jurnaliga (qurilma; {@code auth.login} kabi); chaqiruvchi yangi kompaniya kontekstida.
     * Qaysi kompaniyadan kelgani yozilmaydi — kompaniyalar orasidagi devor: bir kompaniya jurnalida boshqa kompaniya identifikatori
     * boʻlmaydi.
     */
    @Transactional
    public void recordCompanySwitch(UsernamePasswordAuthenticationToken authentication) {
        var p = (YuzplusPrincipal) authentication.getPrincipal();
        audit.record(AuditEntry.of("auth.companySwitch", "employee", p.id()).change(null, device()),
                new Actor(p.id(), p.branchId(), YuzplusPrincipal.allBranches(p.roleCode(), p.allBranchesGrant())));
    }

    /** Brauzerdan chiqish (Spring Security LogoutFilter) — xodimning oʻz kompaniyasi jurnaliga. */
    @Transactional
    public void recordLogout(YuzplusPrincipal p) {
        audit.record(AuditEntry.of("auth.logout", "employee", p.id()).change(null, device()),
                new Actor(p.id(), p.branchId(), YuzplusPrincipal.allBranches(p.roleCode(), p.allBranchesGrant())));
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
        passwords.check(newPassword, a.login());
        // parallel almashtirish/tiklash: faqat tekshirilgan parol hali joriy boʻlsa yoziladi
        if (!accounts.changePassword(employeeId, a.passwordHash(), encoder.encode(newPassword), clock.instant())) {
            throw YuzplusException.badRequest("auth.currentPasswordWrong");
        }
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
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities);
        // aynan shu tekshirilgan parolning izi — seansga yoziladi (SessionPermStamp.mark)
        authentication.setDetails(SessionPermStamp.passwordStamp(a.passwordHash()));
        return authentication;
    }
}
