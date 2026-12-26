package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SA6-4: «Sozlamalar → Eʼlonlar» (super admin). Ruxsat — {@code settings.manage} (Qoidalar: «Sozlamalar — faqat Egasi»). Har oʻzgarish
 * platforma auditiga (SA6-1 yaxlitlik zanjiri) yoziladi.
 */
@RestController
@RequestMapping("/api/platform/announcements")
@Tag(name = "platform", description = "Super admin")
class PlatformAnnouncementController {

    record AnnouncementCreated(long id) {}

    private final PlatformAnnouncements announcements;
    private final PlatformAdmins admins;

    PlatformAnnouncementController(PlatformAnnouncements announcements, PlatformAdmins admins) {
        this.announcements = announcements;
        this.admins = admins;
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-4: eʼlonlar", description = "Oʻchirilmaganlari: faol, rejalashtirilgan, qoralama, yakunlangan; qabul qiluvchilar soni.")
    PlatformAnnouncements.AnnouncementList list() {
        return announcements.list();
    }

    @PostMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-4: eʼlon yaratish", description = "Oʻzbekcha matn majburiy, ruscha ixtiyoriy (sarlavha va matn birga). "
            + "draft=true — qoralama; aks holda eʼlon qilinadi (boshlanish boʻsh yoki oʻtgan — hozirdan). Auditga yoziladi.")
    AnnouncementCreated create(@RequestBody PlatformAnnouncements.NewAnnouncement body, HttpServletRequest request) {
        return new AnnouncementCreated(announcements.create(body, admins.currentAccountId(), request.getRemoteAddr()));
    }

    @PostMapping("/{id}/publish")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-4: qoralamani eʼlon qilish", description = "Qoralama emas — 409. Auditga yoziladi.")
    void publish(@PathVariable long id, HttpServletRequest request) {
        announcements.publish(id, admins.currentAccountId(), request.getRemoteAddr());
    }

    @PostMapping("/{id}/end")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-4: eʼlonni hozir yakunlash", description = "Faol yoki rejalashtirilgan; boshqasi — 409. Auditga yoziladi.")
    void end(@PathVariable long id, HttpServletRequest request) {
        announcements.end(id, admins.currentAccountId(), request.getRemoteAddr());
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-4: eʼlonni oʻchirish", description = "Roʻyxatdan va ERP’dan olib tashlanadi (yozuv tarix uchun qoladi). Auditga yoziladi.")
    void remove(@PathVariable long id, HttpServletRequest request) {
        announcements.remove(id, admins.currentAccountId(), request.getRemoteAddr());
    }
}
