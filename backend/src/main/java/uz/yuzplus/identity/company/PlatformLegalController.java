package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SA6-6: «Sozlamalar → Hujjatlar versiyalari» (super admin). Ruxsat — {@code settings.manage} (Qoidalar: «Sozlamalar — faqat Egasi»).
 * Eʼlon platforma auditiga (SA6-1 zanjiri) yoziladi; eʼlon qilingan versiya oʻzgarmaydi (bazada trigger).
 */
@RestController
@RequestMapping("/api/platform/legal")
@Tag(name = "platform", description = "Super admin")
class PlatformLegalController {

    record LegalPublished(long id) {}

    private final PlatformLegal legal;
    private final PlatformAdmins admins;

    PlatformLegalController(PlatformLegal legal, PlatformAdmins admins) {
        this.legal = legal;
        this.admins = admins;
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: hujjat versiyalari", description = "Har tur: amaldagi, rejalashtirilgan, arxiv versiyalar va qabul qilganlar soni.")
    PlatformLegal.LegalOverview overview() {
        return legal.overview();
    }

    @GetMapping("/{id}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: versiya matni")
    PlatformLegal.LegalDocumentText text(@PathVariable long id) {
        return legal.text(id);
    }

    @GetMapping("/{id}/not-accepted")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: qabul qilmagan kompaniyalar", description = "Ishlayotgan (Faol + Sinov) kompaniyalar, ≤ 1000.")
    List<PlatformLegal.NotAccepted> notAccepted(@PathVariable long id) {
        return legal.notAccepted(id);
    }

    @PostMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-6: yangi versiyani eʼlon qilish", description = "Kuchga kirish ≥ bugun + 30 kun (400); versiya va sana shu "
            + "turdagi oxirgisidan katta (409). Eʼlon qilingan versiya oʻzgarmaydi. Auditga yoziladi.")
    LegalPublished publish(@RequestBody PlatformLegal.NewLegalVersion body, HttpServletRequest request) {
        return new LegalPublished(legal.publish(body, admins.currentAccountId(), request.getRemoteAddr()));
    }
}
