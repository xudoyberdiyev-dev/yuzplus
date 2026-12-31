package uz.yuzplus.identity.profile;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.session.FindByIndexNameSessionRepository;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantFilter;
import org.springframework.session.Session;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.company.SupportAccess;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * Profil (prototip Profile): «Faol sessiyalar» — o'z ochiq sessiyalari (qurilma, IP, oxirgi faollik), boshqalarini tugatish;
 * «Mening harakatlarim» — {@code /api/audit/mine}. Sessiya identifikatori javobda berilmaydi.
 */
@RestController
@RequestMapping("/api/profile")
@Tag(name = "profile", description = "Profil")
class ProfileSessionsController {

    /** AuthController kirishda yozadigan sessiya atributlari. */
    static final String SESSION_DEVICE = "yuzplus.device";
    static final String SESSION_IP = "yuzplus.ip";

    record SessionInfo(boolean current, @Schema(nullable = true) String device, @Schema(nullable = true) String ip, Instant createdAt,
            Instant lastAccessAt,
            @Schema(description = "SA5-2: platforma xodimining «kompaniya nomidan kirish» (yordam) seansi — siz bergan ruxsat bilan")
            boolean support) {}

    record EndSessionsResult(int ended) {}

    /** Kirish yozuvi (audit auth.login): qurilma va IP — sessiya atributi bo'lmasa, yaratilish vaqti bo'yicha moslanadi. */
    private record LoginEvent(Instant at, String device, String ip) {}

    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    private final JdbcClient jdbc;
    private final CurrentActor currentActor;
    private final AuditLog audit;
    private final uz.yuzplus.identity.employee.Employees employees;
    private final SupportAccess access;

    ProfileSessionsController(FindByIndexNameSessionRepository<? extends Session> sessions, JdbcClient jdbc, CurrentActor currentActor,
            AuditLog audit, uz.yuzplus.identity.employee.Employees employees, SupportAccess access) {
        this.access = access;
        this.employees = employees;
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.currentActor = currentActor;
        this.audit = audit;
    }

    private long me() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).employeeId();
    }

    private static String currentId(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        return s == null ? null : s.getId();
    }

    @GetMapping("/sessions")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Faol sessiyalarim (joriysi birinchi)")
    @Transactional(readOnly = true)
    List<SessionInfo> sessions(Authentication auth, HttpServletRequest request) {
        if (AuditLog.inSupportSession(request)) {
            // SA5-2: ruxsat bergan xodimning qurilmalari / IP manzillari yordam seansida berilmaydi
            throw YuzplusException.forbidden("supportAccess.readOnly");
        }
        long id = me();
        String current = currentId(request);
        List<LoginEvent> logins = jdbc.sql("""
                SELECT occurred_at, new_value ->> 'device' AS device, host(ip_address) AS ip FROM audit_log
                WHERE employee_id = :id AND action = 'auth.login' ORDER BY occurred_at DESC LIMIT 200""")
                .param("id", id)
                .query((rs, n) -> new LoginEvent(rs.getTimestamp("occurred_at").toInstant(), rs.getString("device"), rs.getString("ip")))
                .list();
        return sessions.findByPrincipalName(auth.getName()).values().stream()
                .filter(ProfileSessionsController::inCurrentCompany)
                .map(s -> {
                    String device = s.getAttribute(SESSION_DEVICE);
                    String ip = s.getAttribute(SESSION_IP);
                    if (device == null || ip == null) {
                        LoginEvent e = loginOf(logins, s.getCreationTime());
                        if (e != null) {
                            device = device == null ? e.device() : device;
                            ip = ip == null ? e.ip() : ip;
                        }
                    }
                    return new SessionInfo(s.getId().equals(current), device, ip, s.getCreationTime(), s.getLastAccessedTime(),
                            s.getAttribute(SupportAccess.SESSION_ATTR) instanceof Long);
                })
                .sorted(Comparator.comparing(SessionInfo::current).reversed().thenComparing(SessionInfo::lastAccessAt, Comparator.reverseOrder()))
                .toList();
    }

    /** Seans joriy kompaniyaniki (kirishda yoziladigan kompaniya atributi; atributsiz eski seans — 1-kompaniya). */
    private static boolean inCurrentCompany(Session s) {
        Object company = s.getAttribute(TenantFilter.SESSION_ATTR);
        long current = TenantContext.effective().companyId();
        return company == null ? current == Tenant.DEFAULT.companyId() : company.equals(current);
    }

    /** Sessiya yaratilishidan oldingi eng yaqin kirish (bir daqiqa ichida); kirish tranzaksiyasi sessiyadan oldin boshlanadi. */
    private static LoginEvent loginOf(List<LoginEvent> newestFirst, Instant created) {
        for (LoginEvent e : newestFirst) {
            if (!e.at().isAfter(created)) {
                return e.at().isBefore(created.minusSeconds(60)) ? null : e;
            }
        }
        return null;
    }

    @PostMapping("/sessions/end-others")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    @Operation(summary = "Boshqa qurilmalardagi sessiyalarni tugatish (joriysi qoladi)")
    EndSessionsResult endOthers(Authentication auth, HttpServletRequest request) {
        long id = me();
        String current = currentId(request);
        Map<String, ? extends Session> mine = sessions.findByPrincipalName(auth.getName());
        int n = 0;
        for (Map.Entry<String, ? extends Session> en : mine.entrySet()) {
            String sid = en.getKey();
            if (!sid.equals(current) && inCurrentCompany(en.getValue())) {
                Object support = en.getValue().getAttribute(SupportAccess.SESSION_ATTR);
                sessions.deleteById(sid);
                if (support instanceof Long supportId) {
                    // SA5-2: yordam seansi — ruxsat bergan xodim tugatdi (ikkala auditga «supportAccess.end»)
                    access.end(supportId, "REVOKED", request.getRemoteAddr());
                }
                n++;
            }
        }
        // boshqa qurilmalar — mobil ilova tokenlari va Telegram bogʻlanishi ham
        n += employees.endOwnDevices(id);
        audit.record(AuditEntry.of("employee.endSessions", "employee", id).change(null, Map.of("sessions", n, "self", true)));
        return new EndSessionsResult(n);
    }
}
