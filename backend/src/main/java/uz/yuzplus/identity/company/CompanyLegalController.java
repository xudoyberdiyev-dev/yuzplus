package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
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
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * SA6-6: ERP — yangi hujjat versiyasini qabul qilish oynasi. Faqat administrator ({@code settings.security}: Direktor va Bosh
 * administrator) koʻradi va qabul qiladi; boshqa xodimlarga roʻyxat boʻsh (ular ishlayveradi). Kompaniya — sessiyadan, soʻrovdan emas.
 * Standartda hech qanday versiya yoʻq — oyna chiqmaydi.
 */
@RestController
@RequestMapping("/api/legal")
@Tag(name = "legal", description = "Hujjat versiyalari (oferta, maxfiylik siyosati)")
class CompanyLegalController {

    static final String ADMIN = "settings.security";

    private final PlatformLegal legal;
    private final CurrentActor current;
    private final JdbcClient jdbc;

    CompanyLegalController(PlatformLegal legal, CurrentActor current, JdbcClient jdbc) {
        this.legal = legal;
        this.current = current;
        this.jdbc = jdbc;
    }

    @GetMapping("/pending")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA6-6: qabul kutilayotgan versiyalar", description = "Administrator uchun: amaldagi (kuchga kirgan — blocking) va "
            + "rejalashtirilgan, kompaniya hali qabul qilmagan versiyalar; foydalanuvchi tilida. Boshqa xodimlarga — boʻsh.")
    List<PlatformLegal.PendingLegal> pending() {
        actor();
        if (!isAdmin()) {
            return List.of();
        }
        return legal.pending(company(), Texts.requestLocale());
    }

    @PostMapping("/{id}/accept")
    @PreAuthorize("hasAuthority('" + ADMIN + "')")
    @Operation(summary = "SA6-6: versiyani qabul qilish", description = "Joriy kompaniya nomidan (sessiyadan). Arxiv versiya — 409, "
            + "yoʻq — 404, takror — jim. Qabul yozuvi oʻzgarmaydi. Auditga yoziladi.")
    void accept(@PathVariable long id, HttpServletRequest request) {
        Actor a = actor();
        String name = jdbc.sql("SELECT full_name FROM employee WHERE id = :id").param("id", a.employeeId()).query(String.class)
                .optional().orElse("—");
        legal.accept(company(), a.employeeId(), name, id, request.getRemoteAddr(), request.getHeader("User-Agent"));
    }

    @HeavyRequest
    @GetMapping(value = "/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA6-6b: versiya PDF", description = "Eʼlon qilingan versiya toʻliq matni foydalanuvchi tilida (ommaviy hujjat). "
            + "Qoralama — yoʻq (404).")
    ResponseEntity<byte[]> legalPdf(@PathVariable long id) {
        actor();
        return legal.pdf(id, Texts.requestLocale()).response();
    }

    private static boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(g -> ADMIN.equals(g.getAuthority()));
    }

    private Actor actor() {
        return current.current().orElseThrow(() -> YuzplusException.forbidden("auth.forbidden"));
    }

    private static long company() {
        return TenantContext.effective().companyId();
    }
}
