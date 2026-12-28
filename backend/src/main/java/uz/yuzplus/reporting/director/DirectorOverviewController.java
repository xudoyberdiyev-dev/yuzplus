package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TZ5-3: «Direktor analitikasi» bosh sahifasi uchun oltita hisobot bitta soʻrovda (avval 6 ta alohida {@code /api/reports/director/*}).
 * Har qism oʻz endpointi bilan bir xil ruxsat qoidasi bilan: ruxsat yoʻq boʻlsa — null (tannarxli qismlar — foyda/zarar, ombor holati —
 * faqat {@code prices.cost} bilan). Hisoblar parallel (har biri oʻz tranzaksiyasida, avvalgi alohida soʻrovlar kabi). Eski endpointlar
 * qoladi (alohida hisobot sahifalari va Excel uchun).
 */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class DirectorOverviewController {

    record DirectorOverview(
            PlanFactReport.PlanFactView planFact,
            @Schema(nullable = true, description = "null — prices.cost yoʻq") ProfitLossReport.ProfitLossView profitLoss,
            @Schema(nullable = true, description = "null — cdebt.view, sdebt.view yoki cash.view yoʻq") CashFlowReport.CashFlowView cashFlow,
            @Schema(nullable = true, description = "null — cdebt.view yoʻq") DebtCollectionReport.DebtCollectionView debtCollection,
            @Schema(nullable = true, description = "null — prices.cost yoʻq") StockHealthReport.StockHealthView stockHealth,
            @Schema(nullable = true, description = "null — cdebt.view yoʻq") DirectorSummaryReport.DirectorSummaryView summary) {}

    private static final ExecutorService POOL = Executors.newVirtualThreadPerTaskExecutor();

    private final PlanFactReport planFact;
    private final ProfitLossReport profitLoss;
    private final CashFlowReport cashFlow;
    private final DebtCollectionReport debtCollection;
    private final StockHealthReport stockHealth;
    private final DirectorSummaryReport summary;
    private final CurrentActor currentActor;

    DirectorOverviewController(PlanFactReport planFact, ProfitLossReport profitLoss, CashFlowReport cashFlow,
            DebtCollectionReport debtCollection, StockHealthReport stockHealth, DirectorSummaryReport summary, CurrentActor currentActor) {
        this.planFact = planFact;
        this.profitLoss = profitLoss;
        this.cashFlow = cashFlow;
        this.debtCollection = debtCollection;
        this.stockHealth = stockHealth;
        this.summary = summary;
        this.currentActor = currentActor;
    }

    @GetMapping("/api/reports/director/overview")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view')")
    @Operation(summary = "Direktor analitikasi bosh sahifasi bitta soʻrovda (TZ5-3)",
            description = "Reja-fakt (filial tanlanmasa — filiallar, aks holda operatorlar kesimi), 6 oylik foyda-zarar, 30 kunlik pul oqimi, "
                    + "qarz va undirish, ombor holati, umumiy koʻrsatkichlar. Ruxsat yoʻq qism — null.")
    DirectorOverview directorOverview(@RequestParam(required = false) Long branchId, @Parameter(hidden = true) Authentication auth) {
        Actor actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        Set<String> a = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        boolean cost = a.contains("prices.cost");
        boolean debt = a.contains("cdebt.view");
        boolean cash = debt && a.contains("sdebt.view") && a.contains("cash.view");
        PlanFactReport.By by = branchId == null ? PlanFactReport.By.BRANCH : PlanFactReport.By.OPERATOR;

        var pf = async(() -> planFact.report(actor, branchId, by));
        var pl = cost ? async(() -> profitLoss.report(actor, branchId, 6)) : CompletableFuture.<ProfitLossReport.ProfitLossView>completedFuture(null);
        var cf = cash ? async(() -> cashFlow.report(actor, branchId, 30)) : CompletableFuture.<CashFlowReport.CashFlowView>completedFuture(null);
        var dc = debt ? async(() -> debtCollection.report(actor, branchId, null))
                : CompletableFuture.<DebtCollectionReport.DebtCollectionView>completedFuture(null);
        var sh = cost ? async(() -> stockHealth.report(actor, branchId, null))
                : CompletableFuture.<StockHealthReport.StockHealthView>completedFuture(null);
        var su = debt ? async(() -> summary.summary(actor, branchId))
                : CompletableFuture.<DirectorSummaryReport.DirectorSummaryView>completedFuture(null);
        try {
            return new DirectorOverview(pf.join(), pl.join(), cf.join(), dc.join(), sh.join(), su.join());
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw e;
        }
    }

    /** Parallel hisob: soʻrov tili, xavfsizlik konteksti va soʻrov atributlari ishchi oqimga uzatiladi. */
    private static <T> CompletableFuture<T> async(Supplier<T> task) {
        SecurityContext security = SecurityContextHolder.getContext();
        LocaleContext locale = LocaleContextHolder.getLocaleContext();
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        // SA0-1 (7a-5): kompaniya konteksti ham uzatiladi
        return CompletableFuture.supplyAsync(TenantContext.wrap(() -> {
            SecurityContextHolder.setContext(security);
            LocaleContextHolder.setLocaleContext(locale);
            RequestContextHolder.setRequestAttributes(request);
            try {
                return task.get();
            } finally {
                RequestContextHolder.resetRequestAttributes();
                LocaleContextHolder.resetLocaleContext();
                SecurityContextHolder.clearContext();
            }
        }), POOL);
    }
}
