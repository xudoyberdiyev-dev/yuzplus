package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SA6-5: «Sozlamalar → Texnik ishlar rejimi» (super admin). Ruxsat — {@code settings.manage} (Qoidalar: «Sozlamalar — faqat Egasi»).
 * Har amal platforma auditiga (SA6-1 yaxlitlik zanjiri) yoziladi. Rejim davomida bu panel ishlayveradi (kirish filtri /api/platform/** ga
 * tegmaydi).
 */
@RestController
@RequestMapping("/api/platform/maintenance")
@Tag(name = "platform", description = "Super admin")
class PlatformMaintenanceController {

    record MaintenanceCreated(long id) {}

    private final PlatformMaintenance maintenance;
    private final PlatformAdmins admins;

    PlatformMaintenanceController(PlatformMaintenance maintenance, PlatformAdmins admins) {
        this.maintenance = maintenance;
        this.admins = admins;
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-5: texnik ishlar", description = "Yoqilgan, rejalashtirilganlar va oxirgi tugaganlar; kira olmaydigan kompaniyalar soni.")
    PlatformMaintenance.MaintenanceList list() {
        return maintenance.list();
    }

    @PostMapping
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-5: texnik ishlarni rejalashtirish", description = "Boshlanish kelajakda, davr ≤ 72 soat, boshqa davr bilan "
            + "kesishmaydi (409). 24 soat oldin ERP’da banner. Auditga yoziladi.")
    MaintenanceCreated plan(@RequestBody PlatformMaintenance.NewMaintenance body, HttpServletRequest request) {
        return new MaintenanceCreated(maintenance.plan(body, admins.currentAccountId(), request.getRemoteAddr()));
    }

    @PostMapping("/now")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-5: texnik ishlar rejimini hozir yoqish", description = "Favqulodda: tasdiq soʻzi «Texnik ishlar» (400). "
            + "Boshqa yoqilgan davr boʻlsa — 409. ERP va haydovchi ilovasiga kirish darhol yopiladi. Auditga yoziladi.")
    MaintenanceCreated now(@RequestBody PlatformMaintenance.MaintenanceNow body, HttpServletRequest request) {
        return new MaintenanceCreated(maintenance.startNow(body, admins.currentAccountId(), request.getRemoteAddr()));
    }

    @PostMapping("/{id}/end")
    @PreAuthorize("@platformAdmins.can('settings.manage')")
    @Operation(summary = "SA6-5: bekor qilish / rejimni oʻchirish", description = "Rejalashtirilgan — bekor qilinadi, yoqilgan — oʻchiriladi "
            + "(kirish darhol ochiladi). Tugagan — 409. Auditga yoziladi.")
    void end(@PathVariable long id, HttpServletRequest request) {
        maintenance.end(id, admins.currentAccountId(), request.getRemoteAddr());
    }
}
