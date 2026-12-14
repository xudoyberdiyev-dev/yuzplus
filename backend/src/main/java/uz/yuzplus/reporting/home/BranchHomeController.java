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

/** Filial rahbari bosh sahifasi (prototip): reports.view yoki reports.all; branchId bo'lmasa — xodimning o'z filiali. */
@RestController
@Tag(name = "home", description = "Bosh sahifalar")
class BranchHomeController {

    /** TZ5-3: filial rahbari bosh sahifasi bitta soʻrovda — /api/home/branch + /api/home/director (avval 2 ta soʻrov). */
    record BranchHomeFull(BranchHome.BranchHomeView branch, DirectorHome.Home director) {}

    private final BranchHome home;
    private final DirectorHome director;
    private final CurrentActor currentActor;

    BranchHomeController(BranchHome home, DirectorHome director, CurrentActor currentActor) {
        this.home = home;
        this.director = director;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/home/branch")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view')")
    @Operation(summary = "Filial rahbari bosh sahifasi: tasdiqlarim, ko'rsatkichlar, bugungi reyslar, pul hisoblari")
    BranchHome.BranchHomeView get(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Authentication auth) {
        Set<String> perms = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        return home.home(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), perms, branchId, from, to);
    }

    @GetMapping("/api/home/branch/full")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view')")
    @Operation(summary = "TZ5-3: filial rahbari bosh sahifasi bitta soʻrovda",
            description = "/api/home/branch va /api/home/director javoblari (parametrlar, ruxsat va filial doirasi aynan bir xil).")
    BranchHomeFull full(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Authentication auth) {
        Set<String> perms = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        var actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        BranchHome.BranchHomeView branch = home.home(actor, perms, branchId, from, to);
        // Filial koʻrsatkichlari doimo bitta filial boʻyicha (branchId berilmasa — xodimning oʻz filiali, BranchHome hal qiladi)
        return new BranchHomeFull(branch, director.home(actor, perms, branch.branchId(), from, to));
    }
}
