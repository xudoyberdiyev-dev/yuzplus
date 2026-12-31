package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA5-2: kompaniya tomoni — «Yordam xizmatiga kirish ruxsati» (Sozlamalar / Yordam sahifasi, «Yangi imkoniyatlar» kaliti ortida). Ruxsatni
 * faqat Direktor va Bosh administrator beradi, bekor qiladi va tarixini koʻradi (rol — bazadagi joriy holat). Kompaniya — sessiyadan.
 */
@RestController
@RequestMapping("/api/support/access")
@Tag(name = "support", description = "100+ qoʻllab-quvvatlash")
class CompanySupportAccessController {

    record SupportAccessState(@io.swagger.v3.oas.annotations.media.Schema(nullable = true) SupportAccess.SupportGrant active, List<SupportAccess.SupportGrantRow> grants, List<SupportAccess.SupportSessionRow> sessions) {}

    static final int HISTORY = 30;

    private final SupportAccess access;
    private final Features features;
    private final CurrentActor current;
    private final JdbcClient jdbc;

    CompanySupportAccessController(SupportAccess access, Features features, CurrentActor current, JdbcClient jdbc) {
        this.access = access;
        this.features = features;
        this.current = current;
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-2: yordam xizmatiga kirish ruxsati", description = "Faol ruxsat, oxirgi ruxsatlar va kirishlar tarixi. "
            + "Faqat Direktor va Bosh administrator.")
    SupportAccessState state() {
        allowed();
        long c = company();
        return new SupportAccessState(access.active(c).orElse(null), access.grants(c, HISTORY), access.sessions(c, HISTORY));
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "SA5-2: ruxsat berish (1 soat)", description = "«Yangi imkoniyatlar» kaliti oʻchiq — 403. Faol ruxsat bor — 409. Audit — kompaniya va platforma jurnallarida.")
    SupportAccess.SupportGrant grant(HttpServletRequest request) {
        features.require(Feature.NEW_FEATURES);
        Actor a = allowed();
        return access.grant(a, name(a), request.getRemoteAddr());
    }

    @PostMapping("/revoke")
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "SA5-2: ruxsatni bekor qilish", description = "Ochiq kirish seanslari darhol yopiladi. Faol ruxsat yoʻq — 404.")
    void revoke(HttpServletRequest request) {
        Actor a = allowed();
        access.revoke(a, name(a), request.getRemoteAddr());
    }

    /** Rol tekshiruvi. «Yangi imkoniyatlar» kaliti faqat yangi ruxsat berishda talab qilinadi — kalit oʻchirilgandan keyin ham Direktor
     * eski ruxsatni bekor qila oladi va tarixni koʻradi (kalit oʻchiq boʻlsa ochiq seanslar baribir yopiladi, {@code SupportAccess.check}). */
    private Actor allowed() {
        Actor a = current.current().orElseThrow(() -> YuzplusException.forbidden("auth.forbidden"));
        boolean ok = jdbc.sql("SELECT r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e AND e.status = 'ACTIVE'")
                .param("e", a.employeeId()).query(String.class).optional().filter(SupportAccess.GRANT_ROLES::contains).isPresent();
        if (!ok) {
            throw YuzplusException.forbidden("supportAccess.role");
        }
        return a;
    }

    private String name(Actor a) {
        return jdbc.sql("SELECT full_name FROM employee WHERE id = :e").param("e", a.employeeId()).query(String.class).optional()
                .filter(n -> !n.isBlank()).orElse("—");
    }

    private static long company() {
        return TenantContext.effective().companyId();
    }
}
