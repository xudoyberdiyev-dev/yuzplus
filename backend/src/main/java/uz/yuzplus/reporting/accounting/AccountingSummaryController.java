package uz.yuzplus.reporting.accounting;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.CurrentActor;

/** V2-M3: Buxgalteriya paneli — faktura navbati ruxsati (invoices.view: Direktor, Admin, Filial rahbari, Buxgalter). */
@RestController
@Tag(name = "accounting", description = "Buxgalteriya paneli")
class AccountingSummaryController {

    /** Oy yili: 2000 ≤ yil ≤ joriy + 1 (juda katta/kichik yil — 400). */
    static final int MIN_YEAR = 2000;

    private final AccountingSummary summary;
    private final CurrentActor currentActor;
    private final Clock clock;
    private final Features features;

    AccountingSummaryController(AccountingSummary summary, CurrentActor currentActor, Clock clock, Features features) {
        this.summary = summary;
        this.currentActor = currentActor;
        this.clock = clock;
        this.features = features;
    }

    @GetMapping("/api/accounting/summary")
    @PreAuthorize("hasAuthority('invoices.view')")
    @Operation(summary = "Buxgalteriya paneli: oy boʻyicha kirim, sotuv, qaytarishlar va faktura navbati",
            description = "Faqat oʻqish. branchId boʻlmasa — barcha filiallar (ruxsati borlarga) yoki oʻz filiali. Kirim va YB qaytarishi summasi — "
                    + "faqat prices.cost bilan; sotuv, QQS, sof sotuv va qaytarish summasi — faqat reports.all / reports.view bilan. Yil: 2000…joriy+1.")
    AccountingSummary.AccountingSummaryView get(
            @RequestParam(required = false) @Schema(description = "YYYY-MM; boʻlmasa joriy oy (Asia/Tashkent)") String month,
            @RequestParam(required = false) Long branchId, Authentication auth) {
        // V2: faqat «Yangi imkoniyatlar» kaliti yoqilganda (kalit oʻchiq — 403 feature.off)
        features.require(Feature.NEW_FEATURES);
        YearMonth m;
        try {
            m = month == null || month.isBlank()
                    ? YearMonth.from(LocalDate.now(clock.withZone(AccountingSummary.TASHKENT)))
                    : YearMonth.parse(month.strip());
        } catch (DateTimeParseException e) {
            throw YuzplusException.badRequest("accounting.monthInvalid");
        }
        int maxYear = LocalDate.now(clock.withZone(AccountingSummary.TASHKENT)).getYear() + 1;
        if (m.getYear() < MIN_YEAR || m.getYear() > maxYear) {
            throw YuzplusException.badRequest("accounting.monthInvalid");
        }
        boolean cost = has(auth, "prices.cost");
        boolean sales = has(auth, "reports.all") || has(auth, "reports.view");
        return summary.summary(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), m, branchId, cost, sales);
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }
}
