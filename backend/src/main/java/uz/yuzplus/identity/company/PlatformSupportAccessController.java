package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.tenant.PlatformDirectory;

/**
 * SA5-2: platforma tomoni — kompaniya kartasida «Kompaniya nomidan kirish» ({@code impersonate.view}). Tugma faqat kompaniya bergan faol
 * ruxsat davomida; sabab majburiy, murojaat ixtiyoriy (shu kompaniyaniki). Javobda bir martalik token (2 daqiqa) — ERP’dagi
 * {@code /support-session#t=…} sahifasida alohida seansga almashtiriladi.
 */
@RestController
@RequestMapping("/api/platform/companies/{id}/support-access")
@Tag(name = "platform", description = "Super admin")
class PlatformSupportAccessController {

    record PlatformSupportAccess(boolean companyActive, boolean featureOn, @Schema(nullable = true) SupportAccess.SupportGrant grant, List<SupportAccess.SupportSessionRow> sessions) {}

    record StartSupportSession(@NotBlank @Size(max = 500) String reason, @Schema(nullable = true) Long ticketId) {}

    record SupportSessionTicket(@Schema(description = "Bir martalik token — faqat shu javobda") String token, Instant tokenExpiresAt,
            Instant accessExpiresAt) {}

    static final int ISSUE_PER_MINUTE = 10;

    private final SupportAccess access;
    private final PlatformAdmins admins;
    private final PlatformDirectory directory;
    private final TechnicalCompany technical;

    PlatformSupportAccessController(SupportAccess access, PlatformAdmins admins, PlatformDirectory directory, TechnicalCompany technical) {
        this.technical = technical;
        this.access = access;
        this.admins = admins;
        this.directory = directory;
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('impersonate.view')")
    @Operation(summary = "SA5-2: kompaniya bergan kirish ruxsati", description = "Faol ruxsat (boʻlmasa — null) va oxirgi kirishlar.")
    PlatformSupportAccess state(@PathVariable long id) {
        technical.requireVisible(id);
        var tenant = directory.activeById(id);
        boolean on = tenant.map(access::featureOn).orElse(false);
        return new PlatformSupportAccess(tenant.isPresent(), on, on ? access.active(id).orElse(null) : null, access.sessions(id, 20));
    }

    @PostMapping("/session")
    @PreAuthorize("@platformAdmins.can('impersonate.view')")
    @Operation(summary = "SA5-2: kompaniya nomidan kirish (token)", description = "Faol ruxsat yoʻq / kompaniya faol emas — 409. "
            + "Seans faqat koʻrish uchun, ruxsat muddati tugaguncha.")
    SupportSessionTicket start(@PathVariable long id, @Valid @RequestBody StartSupportSession body, HttpServletRequest request) {
        long account = admins.currentAccountId();
        admins.throttle("support-session", request.getRemoteAddr(), "id:" + account, 30, ISSUE_PER_MINUTE);
        SupportAccess.Issued i = access.issue(id, account, body.reason(), body.ticketId(), request.getRemoteAddr());
        return new SupportSessionTicket(i.token(), i.tokenExpiresAt(), i.accessExpiresAt());
    }
}
