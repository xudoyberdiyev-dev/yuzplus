package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.web.RateLimits;

/**
 * SA5-1: kompaniya ichidan «Yordam» — 100+ qoʻllab-quvvatlashga murojaat yuborish va javobni koʻrish («Yangi imkoniyatlar» kaliti ortida).
 * Har qanday kirgan xodim yubora oladi; faqat oʻz kompaniyasining murojaatlari (kompaniya — sessiyadan, soʻrovdan emas). Koʻrish va yozish:
 * murojaatni yozgan xodim, Direktor va Bosh administrator (egasi qarori 27.12.2026; rol — bazadagi joriy holat). Ichki eslatmalar va ichki
 * tizim hodisalari berilmaydi.
 */
@RestController
@RequestMapping("/api/support")
@Tag(name = "support", description = "100+ qoʻllab-quvvatlash")
class CompanySupportController {

    record NewCompanyTicket(@NotBlank @Size(max = 200) String subject, @NotBlank @Size(max = 4000) String body) {}

    record CompanyTicketMessage(@NotBlank @Size(max = 4000) String body) {}

    private final PlatformSupport support;
    private final Features features;
    private final CurrentActor current;
    private final JdbcClient jdbc;
    private final RateLimits limits;

    /** Xodim boʻyicha daqiqalik chegaralar. */
    static final int CREATE_PER_MINUTE = 5;
    static final int MESSAGE_PER_MINUTE = 30;

    CompanySupportController(PlatformSupport support, Features features, CurrentActor current, JdbcClient jdbc, RateLimits limits) {
        this.limits = limits;
        this.support = support;
        this.features = features;
        this.current = current;
        this.jdbc = jdbc;
    }

    @GetMapping("/tickets")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-1: kompaniya murojaatlari", description = "Faqat joriy kompaniya; ochiqlari birinchi.")
    List<PlatformSupport.CompanyTicketRow> list() {
        return support.companyList(company(), requester(actor()));
    }

    @GetMapping("/tickets/{id}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-1: murojaat suhbati", description = "Boshqa kompaniya murojaati — 404.")
    PlatformSupport.CompanyTicketDetail detail(@PathVariable long id) {
        return support.companyDetail(company(), id, requester(actor()));
    }

    @PostMapping("/tickets")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-1: murojaat yuborish", description = "Kanal — ERP, ustuvorlik — Oʻrta (qoʻllab-quvvatlash xodimi oʻzgartiradi).")
    PlatformSupportController.SupportCreated create(@Valid @RequestBody NewCompanyTicket body) {
        Actor a = actor();
        limit("support-create", a, CREATE_PER_MINUTE, false);
        return new PlatformSupportController.SupportCreated(
                support.companyCreate(company(), a.employeeId(), name(a), body.subject(), body.body()));
    }

    @PostMapping("/tickets/{id}/messages")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-1: murojaatga yozish", description = "Kutish yoki hal qilingan murojaat — «Jarayonda»ga qaytadi; yopilgan — 409.")
    void message(@PathVariable long id, @Valid @RequestBody CompanyTicketMessage body) {
        Actor a = actor();
        limit("support-message", a, MESSAGE_PER_MINUTE, true);
        support.companyMessage(company(), id, requester(a), a.employeeId(), name(a), body.body());
    }

    /** Daqiqalik (xodim) va kunlik (kompaniya) chegara — oshsa 429. */
    private void limit(String bucket, Actor a, int perMinute, boolean messages) {
        // xodim id lari kompaniyalar orasida takrorlanadi — kalitda kompaniya ham
        if (!limits.tryAcquire(bucket, company() + ":" + a.employeeId(), perMinute) || support.companyDailyExceeded(company(), messages)) {
            throw new YuzplusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "support.tooMany");
        }
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return current.current().orElseThrow(() -> YuzplusException.forbidden("auth.forbidden"));
    }

    /** Barcha murojaatlarni koʻradigan rollar — Direktor va Bosh administrator. */
    static final Set<String> SEE_ALL_ROLES = Set.of("DIRECTOR", "ADMIN");

    /** Murojaatchi doirasi: {@code null} — kompaniyaning barcha murojaatlari; aks holda faqat shu xodim yozganlari. */
    private Long requester(Actor a) {
        boolean all = jdbc.sql("SELECT r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e AND e.status = 'ACTIVE'")
                .param("e", a.employeeId()).query(String.class).optional().filter(SEE_ALL_ROLES::contains).isPresent();
        return all ? null : a.employeeId();
    }

    private static long company() {
        return TenantContext.effective().companyId();
    }

    private String name(Actor a) {
        return jdbc.sql("SELECT full_name FROM employee WHERE id = :e").param("e", a.employeeId()).query(String.class).optional()
                .filter(n -> !n.isBlank()).orElse("—");
    }
}
