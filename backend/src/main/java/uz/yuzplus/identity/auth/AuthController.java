package uz.yuzplus.identity.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.role.Roles;
import uz.yuzplus.identity.security.AuthService;
import uz.yuzplus.identity.security.SessionAge;
import uz.yuzplus.identity.security.YuzplusPrincipal;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantFilter;

/** Kirish, chiqish ({@code POST /api/auth/logout} — Spring Security), joriy foydalanuvchi, parol almashtirish. */
@RestController
@RequestMapping("/api/auth")
@Tag(name = "auth", description = "Tizimga kirish va sessiya")
class AuthController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AuthController.class);

    private final AuthService auth;
    private final SecurityContextRepository contextRepository;
    private final SessionAuthenticationStrategy sessionStrategy;
    private final Roles roles;
    private final SystemSettings settings;
    private final uz.yuzplus.identity.security.SessionPermStamp permStamp;

    private final PlatformDirectory directory;

    private final MeFactory meFactory;

    private final java.time.Clock clock;

    private final uz.yuzplus.identity.company.PlatformAdmins platformAdmins;

    private final uz.yuzplus.identity.company.SupportAccess supportAccess;

    AuthController(AuthService auth, SecurityContextRepository contextRepository, SessionAuthenticationStrategy sessionStrategy, Roles roles,
            SystemSettings settings, uz.yuzplus.identity.security.SessionPermStamp permStamp, PlatformDirectory directory, MeFactory meFactory,
            java.time.Clock clock, uz.yuzplus.identity.company.PlatformAdmins platformAdmins,
            uz.yuzplus.identity.company.SupportAccess supportAccess) {
        this.supportAccess = supportAccess;
        this.platformAdmins = platformAdmins;
        this.clock = clock;
        this.meFactory = meFactory;
        this.directory = directory;
        this.settings = settings;
        this.permStamp = permStamp;
        this.auth = auth;
        this.roles = roles;
        this.contextRepository = contextRepository;
        this.sessionStrategy = sessionStrategy;
    }

    @GetMapping("/csrf")
    @Operation(summary = "CSRF tokenini olish", description = "XSRF-TOKEN cookie'sini o'rnatadi. Ilova ochilganda bir marta chaqiriladi.")
    CsrfResponse csrf(@Parameter(hidden = true) CsrfToken token) {
        return new CsrfResponse(token.getHeaderName(), token.getToken());
    }

    @PostMapping("/login")
    @Operation(summary = "Tizimga kirish")
    MeResponse login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        // SA0-3: «100+ ID» login → kompaniya (aʼzolik); butun kirish shu kompaniya «xonasi»da
        String login = AuthService.normalizeLogin(body.login());
        Tenant company = directory.forLogin(login);
        return TenantContext.callAs(company, () -> {
            UsernamePasswordAuthenticationToken authentication = auth.login(body.login(), body.password());
            // shu brauzerdagi oldingi seans (boshqa xodim, boshqa kompaniya) atributlari yangi kirishga oʻtmasin — yangi seans
            discardSession(request);
            establish(authentication, request, response);
            request.getSession().setAttribute(TenantFilter.SESSION_ATTR, company.companyId());
            directory.touch(login, company.companyId());
            YuzplusPrincipal p = (YuzplusPrincipal) authentication.getPrincipal();
            return meFactory.of(p);
        });
    }

    /** SA0-3: «100+ ID» kompaniyalari (kompaniya tanlash sahifasi va yuqori paneldagi almashtirish). */
    record CompanyOption(long id, String name, boolean current) {}

    record CompanySwitch(@jakarta.validation.constraints.NotNull Long companyId) {}

    @GetMapping("/companies")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Mening kompaniyalarim", description = "«100+ ID» faol aʼzoliklari; oxirgi foydalanilgani birinchi.")
    java.util.List<CompanyOption> companies(@Parameter(hidden = true) @AuthenticationPrincipal YuzplusPrincipal principal) {
        long current = TenantContext.effective().companyId();
        return directory.memberships(principal.login()).stream()
                .map(m -> new CompanyOption(m.tenant().companyId(), m.companyName(), m.tenant().companyId() == current))
                .toList();
    }

    @PostMapping("/company")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Kompaniyani almashtirish", description = "Faqat oʻz aʼzoligi boʻlgan faol kompaniyaga. Eski sessiya bekor, yangisi ochiladi.")
    MeResponse switchCompany(@Parameter(hidden = true) @AuthenticationPrincipal YuzplusPrincipal principal,
            @Valid @RequestBody CompanySwitch body, HttpServletRequest request, HttpServletResponse response) {
        String login = auth.currentLogin(principal.id());
        var target = directory.memberships(login).stream().filter(m -> m.tenant().companyId() == body.companyId()).findFirst()
                .orElseThrow(() -> uz.yuzplus.shared.error.YuzplusException.forbidden("auth.companyDenied"));
        long from = TenantContext.effective().companyId();
        if (target.tenant().companyId() == from) {
            // joriy kompaniyaning oʻzi — seans oʻzgarmaydi
            return meFactory.of(principal);
        }
        return TenantContext.callAs(target.tenant(), () -> {
            UsernamePasswordAuthenticationToken authentication = auth.reload(target.employeeId());
            var old = request.getSession(false);
            if (!permStamp.sameCredentials(old, principal.login(), authentication)) {
                if (old != null) {
                    endSupportSession(old, request);
                    platformAdmins.detach(old);
                    old.invalidate();
                }
                SecurityContextHolder.clearContext();
                throw uz.yuzplus.shared.error.YuzplusException.unauthorized("auth.unauthorized");
            }
            // XV-4: mutlaq muddat dastlabki kirishdan — yangi seansga oldingi seans yoshi oʻtadi
            long age = old == null ? 0L : SessionAge.ageMs(old, clock.millis());
            if (old != null) {
                endSupportSession(old, request);
                platformAdmins.detach(old); // platforma seansi qatori ham yopilsin (sessiya bekor qilinishidan oldin)
                old.invalidate();
            }
            SecurityContextHolder.clearContext();
            establish(authentication, request, response);
            request.getSession().setAttribute(TenantFilter.SESSION_ATTR, target.tenant().companyId());
            SessionAge.inherit(request.getSession(), age);
            rememberDevice(request);
            // audit — yangi seans oʻrnatilgandan KEYIN (oʻrnatish yiqilsa «almashtirildi» yozuvi qolmaydi); yozilmasa — yangi seans ham
            // yopiladi: auditsiz almashtirish boʻlmaydi
            try {
                auth.recordCompanySwitch(authentication);
            } catch (RuntimeException e) {
                var fresh = request.getSession(false);
                if (fresh != null) {
                    try {
                        fresh.invalidate();
                    } catch (IllegalStateException ignored) {
                        // allaqachon bekor qilingan
                    }
                }
                SecurityContextHolder.clearContext();
                throw e;
            }
            directory.touch(login, target.tenant().companyId());
            return meFactory.of((YuzplusPrincipal) authentication.getPrincipal());
        });
    }

    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Joriy foydalanuvchi")
    MeResponse me(@Parameter(hidden = true) @AuthenticationPrincipal YuzplusPrincipal principal) {
        return meFactory.of(principal);
    }

    @PostMapping("/password")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Parolni almashtirish", description = "Birinchi kirishda majburiy.")
    void changePassword(
            @Parameter(hidden = true) @AuthenticationPrincipal YuzplusPrincipal principal,
            @Valid @RequestBody ChangePasswordRequest body,
            HttpServletRequest request,
            HttpServletResponse response) {
        var existing = request.getSession(false);
        auth.changePassword(principal.id(), body.currentPassword(), body.newPassword(), existing == null ? null : existing.getId());
        // parol almashgach seans identifikatori yangilanadi (atributlar va yosh saqlanadi)
        if (existing != null) {
            request.changeSessionId();
            permStamp.markPassword(existing, principal.id());
        }
        var current = SecurityContextHolder.getContext().getAuthentication();
        var updated = UsernamePasswordAuthenticationToken.authenticated(
                principal.withPasswordChanged(), null, current.getAuthorities());
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(updated);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        rememberDevice(request);
    }

    /** Profil → «Faol sessiyalar»: qurilma va IP sessiya atributida (sessiya identifikatori foydalanuvchiga berilmaydi). */
    private static void rememberDevice(HttpServletRequest request) {
        var session = request.getSession();
        String ua = request.getHeader("User-Agent");
        if (ua != null && !ua.isBlank()) {
            session.setAttribute(SESSION_DEVICE, ua.strip().length() > 160 ? ua.strip().substring(0, 160) : ua.strip());
        }
        session.setAttribute(SESSION_IP, request.getRemoteAddr());
    }

    /** Mavjud seans butunlay yopiladi (identifikatorini almashtirish emas — atributlari bilan birga). */
    private void discardSession(HttpServletRequest request) {
        var old = request.getSession(false);
        if (old == null) {
            return;
        }
        endSupportSession(old, request);
        platformAdmins.detach(old);
        try {
            old.invalidate();
        } catch (IllegalStateException ignored) {
            // allaqachon bekor qilingan
        }
        SecurityContextHolder.clearContext();
    }

    /**
     * SA5-2: seansda ochiq «Kompaniya nomidan kirish» boʻlsa — «REPLACED» sababi bilan yopiladi (ikkala auditga {@code supportAccess.end},
     * yangi token bilan almashtirishdagidek). Xatosi kirishni toʻxtatmaydi — eski sessiya baribir bekor qilinadi.
     */
    private void endSupportSession(jakarta.servlet.http.HttpSession session, HttpServletRequest request) {
        Object id;
        try {
            id = session.getAttribute(uz.yuzplus.identity.company.SupportAccess.SESSION_ATTR);
        } catch (IllegalStateException ignored) {
            return; // allaqachon bekor qilingan
        }
        if (id instanceof Long supportId) {
            try {
                supportAccess.end(supportId, "REPLACED", request.getRemoteAddr());
            } catch (RuntimeException e) {
                log.warn("Yordam seansi {} yopilishi auditga yozilmadi: {}", supportId, e.getClass().getSimpleName());
            }
        }
    }

    /** Sessiya atributlari (Profil → Faol sessiyalar). */
    static final String SESSION_DEVICE = "yuzplus.device";
    static final String SESSION_IP = "yuzplus.ip";

    private void establish(UsernamePasswordAuthenticationToken authentication, HttpServletRequest request, HttpServletResponse response) {
        // shu brauzerdagi platforma (super admin) seansi kompaniya kirishi bilan bitta sessiyada qolmaydi
        platformAdmins.detach(request.getSession(false));
        sessionStrategy.onAuthentication(authentication, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        // Harakatsizlikdan keyin sessiya tugashi — Sozlamalar → Xavfsizlik (sessionMin)
        var session = request.getSession(false);
        if (session != null) {
            session.setMaxInactiveInterval(settings.intValue(SettingKey.sessionMin) * 60);
            // XV-4: rol ruxsatlari versiyasi — oʻzgarsa ochiq sessiya keyingi soʻrovda yangilanadi
            if (authentication.getPrincipal() instanceof uz.yuzplus.identity.security.YuzplusPrincipal p) {
                permStamp.mark(session, p.roleCode(), authentication);
            }
        }
    }
}
