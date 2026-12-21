package uz.yuzplus.finance.debt;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** V2-M4-6: akt sverka eʼtirozlari — ochiq ishlar (recon.view — koʻrish, recon.create — yopish). */
@RestController
@RequestMapping("/api/recon-cases")
@Tag(name = "recon-cases", description = "Akt sverka eʼtirozlari — ochiq ishlar (V2-M4)")
class ReconCaseController {

    record ReconCaseResolveRequest(@Schema(description = "Natija majburiy: nima aniqlandi, qanday hal qilindi") @Size(max = 500) String resolution) {}

    private final ReconCases cases;
    private final CurrentActor currentActor;

    ReconCaseController(ReconCases cases, CurrentActor currentActor) {
        this.cases = cases;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('recon.view')")
    @Operation(summary = "Akt sverka eʼtirozlari", description = "status boʻsh — hammasi; ochiqlari va eskisi avval, 500 tagacha.")
    List<ReconCases.ReconCase> list(@RequestParam(required = false) Long branchId, @RequestParam(required = false) ReconCases.Status status) {
        return cases.list(actor(), branchId, status);
    }

    @PostMapping("/{id}/resolve")
    @PreAuthorize("hasAuthority('recon.create')")
    @Operation(summary = "Ishni yopish", description = "Natija matni majburiy; bir marta. Akt imzolanganda ish avtomatik yopiladi.")
    ReconCases.ReconCase resolve(@PathVariable long id, @Valid @RequestBody ReconCaseResolveRequest r) {
        return cases.resolve(actor(), id, r.resolution());
    }
}
