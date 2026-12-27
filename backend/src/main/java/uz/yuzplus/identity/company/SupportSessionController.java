package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.HashSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.security.AuthService;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantFilter;
import uz.yuzplus.shared.web.RateLimits;

/**
 * SA5-2: ERP tomoni — bir martalik tokenni «Kompaniya nomidan kirish» seansiga almashtirish va joriy seans holati (yuqori chiziq uchun).
 *
 * <p>Yangi seans — alohida sessiya: shu brauzerdagi oldingi sessiya (platforma yoki ERP kirishi) yopiladi va bekor qilinadi, yangi
 * identifikator bilan sessiya ochiladi. Ichida faqat kompaniya, seans id si va ruxsat bergan xodimning koʻrish ruxsatlari — platforma
 * xodimi atributlari yoʻq. Faqat koʻrish va har soʻrov tekshiruvi — {@code SupportSessionFilter}.
 */
@RestController
@RequestMapping("/api/auth/support-session")
@Tag(name = "auth", description = "Tizimga kirish va sessiya")
class SupportSessionController {

    static final int REDEEM_PER_MINUTE = 20;

    record Redeem(@NotBlank @Size(max = 128) String token) {}

    record SupportSessionInfo(boolean active, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String companyName,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String adminName,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant expiresAt) {}

    private final SupportAccess access;
    private final AuthService auth;
    private final PlatformAdmins admins;
    private final SecurityContextRepository contextRepository;
    private final JdbcClient jdbc;
    private final RateLimits limits;

    SupportSessionController(SupportAccess access, AuthService auth, PlatformAdmins admins, SecurityContextRepository contextRepository,
            JdbcClient jdbc, RateLimits limits) {
        this.access = access;
        this.auth = auth;
        this.admins = admins;
        this.contextRepository = contextRepository;
        this.jdbc = jdbc;
        this.limits = limits;
    }

    @PostMapping
    @PreAuthorize("permitAll()")
    @Operation(summary = "SA5-2: nomidan kirish seansini boshlash", description = "Bir martalik token (2 daqiqa) → alohida, faqat koʻrish uchun "
            + "kompaniya seansi. Shu brauzerdagi oldingi seans (platforma ham) yopiladi. Yaroqsiz token — 401.")
    SupportSessionInfo redeem(@Valid @RequestBody Redeem body, HttpServletRequest request, HttpServletResponse response) {
        String ip = request.getRemoteAddr();
        if (!limits.tryAcquire("support-redeem", ip == null ? "-" : ip, REDEEM_PER_MINUTE)) {
            throw new YuzplusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "supportAccess.tooMany");
        }
        SupportAccess.Redeemed r = access.redeem(body.token(), ip);
        UsernamePasswordAuthenticationToken base;
        try {
            base = TenantContext.callAs(r.tenant(), () -> auth.reload(r.grantedBy()));
        } catch (YuzplusException e) {
            access.end(r.sessionId(), "GRANTER", ip); // ruxsat bergan xodim bloklangan / oʻchirilgan
            throw YuzplusException.unauthorized("supportAccess.tokenInvalid");
        }
        YuzplusPrincipal p = (YuzplusPrincipal) base.getPrincipal();
        // ruxsat bergan xodimning koʻrish doirasi; ism — platforma xodimi (ERP yuqori panelida kim ekani koʻrinsin); parol almashtirish talabi yoʻq
        var principal = new YuzplusPrincipal(p.id(), p.login(), r.adminName() + " · 100+", p.roleCode(), p.roleName(), p.branchId(), false,
                new HashSet<>(p.permissions()), p.allBranchesGrant());
        var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, base.getAuthorities());

        HttpSession old = request.getSession(false);
        if (old != null) {
            admins.detach(old);
            if (old.getAttribute(SupportAccess.SESSION_ATTR) instanceof Long previous) {
                access.end(previous, "REPLACED", ip);
            }
            try {
                old.invalidate();
            } catch (IllegalStateException ignored) {
                // allaqachon bekor qilingan
            }
        }
        SecurityContextHolder.clearContext();
        HttpSession session = request.getSession(true);
        session.setAttribute(TenantFilter.SESSION_ATTR, r.tenant().companyId());
        session.setAttribute(SupportAccess.SESSION_ATTR, r.sessionId());
        session.setAttribute(uz.yuzplus.shared.audit.AuditLog.SUPPORT_GRANTER_ATTR, r.grantedBy());
        session.setMaxInactiveInterval(SupportAccess.IDLE_MINUTES * 60);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        return new SupportSessionInfo(true, companyName(r.tenant().companyId()), r.adminName(), r.expiresAt());
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-2: joriy nomidan kirish seansi", description = "Oddiy seansda {active:false}. Seans yaroqliligi har soʻrovda "
            + "tekshiriladi (tugagan boʻlsa — 401 supportAccess.ended).")
    SupportSessionInfo current(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null || !(s.getAttribute(SupportAccess.SESSION_ATTR) instanceof Long id)) {
            return new SupportSessionInfo(false, null, null, null);
        }
        long companyId = TenantContext.effective().companyId();
        return access.check(id, companyId, request.getRemoteAddr())
                .map(l -> new SupportSessionInfo(true, companyName(companyId), l.adminName(), l.expiresAt()))
                .orElseThrow(() -> YuzplusException.unauthorized("supportAccess.ended"));
    }

    private String companyName(long companyId) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT name FROM platform.company WHERE id = :c").param("c", companyId)
                .query(String.class).optional().orElse(""));
    }
}
