package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.company.PlatformSupport.Channel;
import uz.yuzplus.identity.company.PlatformSupport.Segment;
import uz.yuzplus.identity.company.SupportRules.Priority;
import uz.yuzplus.identity.company.SupportRules.Status;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * SA5-1: super admin «Qoʻllab-quvvatlash» — murojaatlar va SLA (Qoidalar «Murojaatlar va SLA»): koʻrish, javob, ichki eslatma, murojaat yaratish
 * va «Jarayonda»/«Mijoz javobi kutilmoqda» — {@code support.work} (barcha rollar); masʼul tayinlash, ustuvorlik, «Hal qilindi» va yopish —
 * {@code support.assign} (Egasi, Qoʻllab-quvvatlash). Kompaniya nomidan kirish — keyingi qism (SA5-2).
 */
@RestController
@RequestMapping("/api/platform/support")
@Tag(name = "platform", description = "Super admin")
class PlatformSupportController {

    record NewSupportTicket(@NotNull Long companyId,
            @NotNull @Schema(description = "PHONE, EMAIL, TELEGRAM, OTHER (ERP — faqat kompaniya ichidan)") Channel channel,
            @NotBlank @Size(max = 200) String requesterName, @Size(max = 64) @Schema(nullable = true) String requesterContact,
            @NotBlank @Size(max = 200) String subject, @NotBlank @Size(max = 4000) String body, @NotNull Priority priority,
            @Schema(nullable = true, description = "Masʼul (platforma xodimi hisobi); faqat support.assign bilan") Long assigneeId) {}

    record SupportReply(@NotBlank @Size(max = 4000) String body,
            @Schema(description = "true — ichki eslatma (mijoz koʻrmaydi)") boolean note,
            @Schema(nullable = true, description = "Javobdan keyingi holat: IN_PROGRESS, WAITING, RESOLVED (support.assign); berilmasa — "
                    + "yangi murojaat «Jarayonda»ga, boshqasi oʻzgarmaydi") Status next) {}

    record SupportStatusChange(@NotNull Status status, long version) {}

    record SupportAssign(@Schema(nullable = true, description = "null — masʼulsiz") Long assigneeId, long version) {}

    record SupportPriorityChange(@NotNull Priority priority, long version) {}

    record SupportCreated(long id) {}

    private final PlatformSupport support;
    private final PlatformAdmins admins;

    PlatformSupportController(PlatformSupport support, PlatformAdmins admins) {
        this.support = support;
        this.admins = admins;
    }

    @GetMapping("/tickets")
    @PreAuthorize("@platformAdmins.can('support.work')")
    @Operation(summary = "SA5-1: murojaatlar", description = "Ochiq murojaatlar (birinchi javob muddati boʻyicha) va oxirgi 7 kunda hal "
            + "qilingan/yopilganlar; segment MINE / UNASSIGNED / ALL, filtr holat, ustuvorlik, kanal, qidiruv (raqam, kompaniya, mavzu). "
            + "Son belgilari — faqat ochiq murojaatlar.")
    PlatformSupport.SupportTicketList list(@RequestParam(defaultValue = "ALL") Segment segment, @RequestParam(required = false) Status status,
            @RequestParam(required = false) Priority priority, @RequestParam(required = false) Channel channel,
            @RequestParam(required = false) String q) {
        return support.list(segment, status, priority, channel, q, admins.currentAccountId(), Instant.now());
    }

    @GetMapping("/tickets/{id}")
    @PreAuthorize("@platformAdmins.can('support.work')")
    @Operation(summary = "SA5-1: murojaat kartasi", description = "Suhbat (mijoz xabarlari, javoblar, ichki eslatmalar, tizim hodisalari), SLA.")
    PlatformSupport.SupportTicketDetail detail(@PathVariable long id) {
        return support.detail(id, Instant.now());
    }

    @GetMapping("/staff")
    @PreAuthorize("@platformAdmins.can('support.work')")
    @Operation(summary = "SA5-1: masʼul tanlash roʻyxati", description = "Faol platforma xodimlari.")
    List<PlatformSupport.SupportStaff> staff() {
        return support.staff();
    }

    @PostMapping("/tickets")
    @PreAuthorize("@platformAdmins.can('support.work')")
    @Operation(summary = "SA5-1: murojaat yaratish", description = "Telefon yoki boshqa kanaldan kelgan soʻrov; tavsif — mijoz xabari sifatida. "
            + "Birinchi javob muddati ustuvorlikdan hisoblanadi. Masʼul — faqat support.assign bilan.")
    SupportCreated create(@Valid @RequestBody NewSupportTicket body, HttpServletRequest request) {
        if (body.assigneeId() != null && !admins.can("support.assign")) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return new SupportCreated(support.create(body.companyId(), body.channel(), body.requesterName(), body.requesterContact(),
                body.subject(), body.body(), body.priority(), body.assigneeId(), admins.currentAccountId(), request.getRemoteAddr()));
    }

    @PostMapping("/tickets/{id}/messages")
    @PreAuthorize("@platformAdmins.can('support.work')")
    @Operation(summary = "SA5-1: javob yoki ichki eslatma", description = "Javob — birinchi javob vaqti yoziladi, murojaatchiga xabar "
            + "(«Murojaatga javob» shabloni, avto-yuborish yoqilgan boʻlsa). Yopilgan murojaatga — 409.")
    SupportCreated reply(@PathVariable long id, @Valid @RequestBody SupportReply body, HttpServletRequest request) {
        if (body.next() != null && SupportRules.needsAssign(body.next()) && !admins.can("support.assign")) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return new SupportCreated(support.reply(id, body.note(), body.body(), body.next(), admins.currentAccountId(), request.getRemoteAddr()));
    }

    @PutMapping("/tickets/{id}/status")
    @PreAuthorize("@platformAdmins.can('support.work')")
    @Operation(summary = "SA5-1: holat", description = "Ochiq holatlar orasida — support.work; «Hal qilindi» va «Yopilgan» — support.assign. "
            + "Yopilgan — oxirgi; ochiqdan toʻgʻridan-toʻgʻri yopib boʻlmaydi. Eski versiya — 409.")
    void status(@PathVariable long id, @Valid @RequestBody SupportStatusChange body, HttpServletRequest request) {
        if (SupportRules.needsAssign(body.status()) && !admins.can("support.assign")) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        support.setStatus(id, body.status(), body.version(), admins.currentAccountId(), request.getRemoteAddr());
    }

    @PutMapping("/tickets/{id}/assignee")
    @PreAuthorize("@platformAdmins.can('support.assign')")
    @Operation(summary = "SA5-1: masʼul tayinlash", description = "Faol platforma xodimi yoki null. Eski versiya — 409.")
    void assign(@PathVariable long id, @RequestBody SupportAssign body, HttpServletRequest request) {
        support.assign(id, body.assigneeId(), body.version(), admins.currentAccountId(), request.getRemoteAddr());
    }

    @PutMapping("/tickets/{id}/priority")
    @PreAuthorize("@platformAdmins.can('support.assign')")
    @Operation(summary = "SA5-1: ustuvorlik", description = "Javob berilmagan boʻlsa — birinchi javob muddati qayta hisoblanadi.")
    void priority(@PathVariable long id, @Valid @RequestBody SupportPriorityChange body, HttpServletRequest request) {
        support.setPriority(id, body.priority(), body.version(), admins.currentAccountId(), request.getRemoteAddr());
    }
}
