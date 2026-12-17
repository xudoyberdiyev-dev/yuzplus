package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * Super admin API (SA0-5, minimal): kirish (parol + telefon ilovasi kodi, birinchi marta — ilovaga ulash), kompaniyalar
 * roʻyxati (faqat umumiy holat — kompaniya ichidagi savdo, qarz, mijoz koʻrinmaydi), yangi kompaniya, toʻxtatish/yoqish.
 * Super admin sessiyasi kompaniya ichki API’siga kira olmaydi (u yerda kompaniya xodimi sifatida kirilmagan).
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformController {

    enum LoginStatus { OK, SETUP }

    record PlatformLogin(@NotBlank String login, @NotBlank String password, @Schema(nullable = true) String code) {}

    record PlatformLoginResult(LoginStatus status,
            @Schema(nullable = true, description = "Faqat SETUP: ilovaga qoʻshish havolasi (bir marta)") String otpauthUri,
            @Schema(nullable = true, description = "Faqat SETUP: qoʻlda kiritish uchun sir") String secret) {}

    record TotpConfirm(@NotBlank String code) {}

    record PlatformMe(String login) {}

    record CompanyRow(long id, String name, @Schema(nullable = true) String tin, String industry, String status, Instant createdAt,
            long employees, @Schema(nullable = true) Instant lastActivity) {}

    record CompanyList(List<CompanyRow> companies,
            @Schema(description = "Ikkinchi qavat himoyasi (cheklangan baza foydalanuvchisi) yoqilganmi — oʻchiq boʻlsa ogohlantirish") boolean secondLayer) {}

    record NewCompany(@NotBlank String name, @Schema(nullable = true) String tin, @NotNull CompanyProvisioner.Industry industry,
            @NotBlank String directorName) {}

    record CreatedCompany(long id, String directorLogin,
            @Schema(description = "Vaqtinchalik parol — faqat shu javobda, bir marta") String temporaryPassword) {}

    record StatusChange(@NotNull Status status) {
        enum Status { ACTIVE, SUSPENDED }
    }

    private final PlatformAdmins admins;
    private final PasswordEncoder encoder;
    private final CompanyProvisioner provisioner;
    private final JdbcClient jdbc;
    private final Tenants tenants;
    private final Clock clock;

    PlatformController(PlatformAdmins admins, PasswordEncoder encoder, CompanyProvisioner provisioner, JdbcClient jdbc, Tenants tenants,
            Clock clock) {
        this.admins = admins;
        this.encoder = encoder;
        this.provisioner = provisioner;
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.clock = clock;
    }

    @PostMapping("/login")
    @PreAuthorize("permitAll()")
    @Operation(summary = "Super admin kirishi", description = "Login + parol + telefon ilovasi kodi. Birinchi marta — SETUP: ilovaga ulash.")
    PlatformLoginResult login(@Valid @RequestBody PlatformLogin body, HttpServletRequest request) {
        if (!admins.configured()) {
            throw YuzplusException.conflict("platform.keyMissing");
        }
        String login = body.login().strip().toLowerCase(java.util.Locale.ROOT);
        var admin = admins.find(login).filter(a -> encoder.matches(body.password(), a.passwordHash()))
                .orElseThrow(() -> YuzplusException.unauthorized("auth.badCredentials"));
        String secret = admins.secretOf(admin);
        if (secret == null) {
            String fresh = admins.newSecret();
            request.getSession(true).setAttribute(PlatformAdmins.PENDING_ATTR, admin.accountId() + ":" + fresh);
            return new PlatformLoginResult(LoginStatus.SETUP, Totp.uri("100+", login, fresh), fresh);
        }
        if (!Totp.verify(secret, body.code(), clock.instant().getEpochSecond())) {
            admins.audit(admin.accountId(), "platform.loginCodeWrong", null, Map.of(), request.getRemoteAddr());
            throw YuzplusException.unauthorized("platform.codeWrong");
        }
        establish(request, admin.accountId());
        return new PlatformLoginResult(LoginStatus.OK, null, null);
    }

    @PostMapping("/totp/confirm")
    @PreAuthorize("permitAll()")
    @Operation(summary = "Telefon ilovasini ulashni tasdiqlash", description = "Kirishdagi SETUP dan keyin ilova koʻrsatgan kod bilan.")
    PlatformLoginResult confirm(@Valid @RequestBody TotpConfirm body, HttpServletRequest request) {
        var session = request.getSession(false);
        Object pending = session == null ? null : session.getAttribute(PlatformAdmins.PENDING_ATTR);
        if (!(pending instanceof String p) || !p.contains(":")) {
            throw YuzplusException.unauthorized("auth.unauthorized");
        }
        long accountId = Long.parseLong(p.substring(0, p.indexOf(':')));
        String secret = p.substring(p.indexOf(':') + 1);
        if (!Totp.verify(secret, body.code(), clock.instant().getEpochSecond())) {
            throw YuzplusException.unauthorized("platform.codeWrong");
        }
        admins.saveSecret(accountId, secret);
        session.removeAttribute(PlatformAdmins.PENDING_ATTR);
        admins.audit(accountId, "platform.totpEnrolled", null, Map.of(), request.getRemoteAddr());
        establish(request, accountId);
        return new PlatformLoginResult(LoginStatus.OK, null, null);
    }

    @GetMapping("/me")
    @PreAuthorize("@platformAdmins.inSession()")
    @Operation(summary = "Super admin")
    PlatformMe me() {
        long id = admins.currentAccountId();
        return new PlatformMe(TenantContext.callAs(Tenant.DEFAULT,
                () -> jdbc.sql("SELECT login FROM platform.account WHERE id = :a").param("a", id).query(String.class).single()));
    }

    @PostMapping("/logout")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Super admin chiqishi")
    void logout(HttpServletRequest request) {
        var s = request.getSession(false);
        if (s != null) {
            s.removeAttribute(PlatformAdmins.SESSION_ATTR);
        }
    }

    @GetMapping("/companies")
    @PreAuthorize("@platformAdmins.inSession()")
    @Operation(summary = "Kompaniyalar", description = "Faqat umumiy holat: xodimlar soni (faol aʼzoliklar), oxirgi faollik.")
    CompanyList companies() {
        List<CompanyRow> rows = TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("""
                        SELECT c.id, c.name, c.tin, c.industry, c.status, c.created_at,
                               count(m.id) FILTER (WHERE m.status = 'ACTIVE'), max(m.last_used_at)
                        FROM platform.company c LEFT JOIN platform.membership m ON m.company_id = c.id
                        GROUP BY c.id ORDER BY c.id""")
                .query((rs, n) -> new CompanyRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getTimestamp(6).toInstant(), rs.getLong(7), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()))
                .list());
        return new CompanyList(rows, false);
    }

    @PostMapping("/companies")
    @PreAuthorize("@platformAdmins.inSession()")
    @Operation(summary = "Yangi kompaniya", description = "Boʻsh «xona», Direktor logini va vaqtinchalik parol (bir marta koʻrsatiladi).")
    CreatedCompany create(@Valid @RequestBody NewCompany body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        var created = provisioner.create(body.name(), body.tin(), body.industry(), body.directorName(), me);
        admins.audit(me, "platform.companyCreate", created.companyId(), Map.of("name", body.name().strip()), request.getRemoteAddr());
        return new CreatedCompany(created.companyId(), created.directorLogin(), created.temporaryPassword());
    }

    @PostMapping("/companies/{id}/status")
    @PreAuthorize("@platformAdmins.inSession()")
    @Operation(summary = "Kompaniyani toʻxtatish yoki yoqish", description = "1-kompaniyani toʻxtatib boʻlmaydi.")
    CompanyList status(@PathVariable long id, @Valid @RequestBody StatusChange body, HttpServletRequest request) {
        if (id == Tenant.DEFAULT.companyId() && body.status() == StatusChange.Status.SUSPENDED) {
            throw YuzplusException.conflict("platform.mainCompany");
        }
        int n = TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql(
                        "UPDATE platform.company SET status = :s, updated_at = now(), version = version + 1 WHERE id = :c")
                .param("s", body.status().name()).param("c", id).update());
        if (n == 0) {
            throw YuzplusException.notFound("error.notFound");
        }
        tenants.invalidate();
        admins.audit(admins.currentAccountId(), "platform.companyStatus", id, Map.of("status", body.status().name()), request.getRemoteAddr());
        return companies();
    }

    private void establish(HttpServletRequest request, long accountId) {
        request.getSession(true);
        request.changeSessionId();
        request.getSession().setAttribute(PlatformAdmins.SESSION_ATTR, accountId);
        admins.audit(accountId, "platform.login", null, Map.of(), request.getRemoteAddr());
    }
}
