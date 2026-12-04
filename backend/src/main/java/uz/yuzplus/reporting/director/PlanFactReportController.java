package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/** DH5 · Reja va fakt: reports.all / reports.view (filial doirasida). */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class PlanFactReportController {

    private final PlanFactReport report;
    private final CurrentActor currentActor;

    PlanFactReportController(PlanFactReport report, CurrentActor currentActor) {
        this.report = report;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/reports/director/plan-fact")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view')")
    @Operation(summary = "Reja va fakt (DH5): joriy oy rejasi (operator savdo rejalari), fakt (QQS bilan, qaytarishlar ayirilgan), oy oxiri "
            + "prognozi, kerakli va hozirgi temp, yigʻma grafik; kesim — filiallar, operatorlar, zonalar, ishlab chiqaruvchilar")
    PlanFactReport.PlanFactView planFact(@RequestParam(required = false) Long branchId, @RequestParam(required = false) PlanFactReport.By by) {
        return report.report(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), branchId, by);
    }
}
