package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;

/** DH3 · Pul oqimi prognozi: reports.all / reports.view (filial doirasida) + mijozlar va ta'minotchilar qarzi + kassani ko'rish. */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class CashFlowReportController {

    private final CashFlowReport report;
    private final CurrentActor currentActor;

    CashFlowReportController(CashFlowReport report, CurrentActor currentActor) {
        this.report = report;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/reports/director/cash-flow")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view') and hasAuthority('cdebt.view') and hasAuthority('sdebt.view') "
            + "and hasAuthority('cash.view')")
    @Operation(summary = "Pul oqimi prognozi (DH3): hozirgi pul (kassa/bank/terminal), keyingi 30/60/90 kun kunma-kun qoldiq (oraliq bilan), "
            + "mijozlardan tushum (muddat × to'lov intizomi), ta'minotchilarga to'lov, doimiy xarajatlar, pul yetmaydigan kun va katta harakatlar")
    CashFlowReport.CashFlowView cashFlow(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer days) {
        return report.report(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), branchId, days);
    }
}
