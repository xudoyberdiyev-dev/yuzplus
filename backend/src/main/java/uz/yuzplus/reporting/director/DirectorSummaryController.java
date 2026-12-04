package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/** DH6 · Direktor analitikasi: reports.all / reports.view (filial doirasida) + cdebt.view. */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class DirectorSummaryController {

    private final DirectorSummaryReport report;
    private final CurrentActor currentActor;

    DirectorSummaryController(DirectorSummaryReport report, CurrentActor currentActor) {
        this.report = report;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/reports/director/summary")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view') and hasAuthority('cdebt.view')")
    @Operation(summary = "Direktor analitikasi (DH6): shu oyda mijozlardan tushgan pul va o'tgan oyning shu kunigacha tushgani")
    DirectorSummaryReport.DirectorSummaryView directorSummary(@RequestParam(required = false) Long branchId) {
        return report.summary(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), branchId);
    }
}
