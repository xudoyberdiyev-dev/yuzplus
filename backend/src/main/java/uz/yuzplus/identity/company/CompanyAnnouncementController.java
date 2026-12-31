package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.Texts;

/**
 * SA6-4: ERP banneri — 100+ platforma eʼlonlari. Har qanday kirgan xodim; faqat oʻz kompaniyasiga tegishli faol eʼlonlar (kompaniya —
 * sessiyadan, soʻrovdan emas). «Yangi imkoniyatlar» kalitiga bogʻlanmagan: banner ish tartibini oʻzgartirmaydi va faqat eʼlon boʻlsa chiqadi.
 */
@RestController
@RequestMapping("/api/announcements")
@Tag(name = "announcements", description = "100+ platforma eʼlonlari")
class CompanyAnnouncementController {

    private final PlatformAnnouncements announcements;
    private final CurrentActor current;

    CompanyAnnouncementController(PlatformAnnouncements announcements, CurrentActor current) {
        this.announcements = announcements;
        this.current = current;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA6-4: faol eʼlonlar", description = "Joriy kompaniya va foydalanuvchi (yopilganlari — yoʻq); foydalanuvchi tilida.")
    List<PlatformAnnouncements.CompanyAnnouncement> list() {
        return announcements.live(company(), actor().employeeId(), Texts.requestLocale());
    }

    @PostMapping("/{id}/dismiss")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA6-4: bannerni yopish", description = "Faqat shu foydalanuvchiga. Boshqa kompaniya eʼloni — 404, yopilmaydigan — 409.")
    void dismiss(@PathVariable long id) {
        announcements.dismiss(company(), actor().employeeId(), id);
    }

    private Actor actor() {
        return current.current().orElseThrow(() -> YuzplusException.forbidden("auth.forbidden"));
    }

    private static long company() {
        return TenantContext.effective().companyId();
    }
}
