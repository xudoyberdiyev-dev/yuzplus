package uz.yuzplus.reporting.home;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * Bosh sahifa (SPEC 8): reports.all yoki reports.view (Filial rahbari). branchId bo'lmasa — barcha filiallar (faqat barcha filiallarni
 * ko'radiganlarga); Filial rahbari — faqat o'z filiali (filial doirasi serverda).
 */
@RestController
@Tag(name = "home", description = "Bosh sahifalar")
class DirectorHomeController {

    private final DirectorHome home;
    private final CurrentActor currentActor;

    DirectorHomeController(DirectorHome home, CurrentActor currentActor) {
        this.home = home;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/home/director")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view')")
    @Operation(summary = "Direktor bosh sahifasi: tasdigʻingizni kutmoqda (DB2-1), kartalar, kassada hozir, filiallar kesimi, «Diqqat talab qiladi», eng katta qarzdorlar")
    DirectorHome.Home get(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Authentication auth) {
        Set<String> perms = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        return home.home(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), perms, branchId, from, to);
    }
}
