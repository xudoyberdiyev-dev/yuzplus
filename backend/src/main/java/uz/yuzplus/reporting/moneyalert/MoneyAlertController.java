package uz.yuzplus.reporting.moneyalert;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** AI2-1: Pul nazorati ogohlantirishlari — faqat Direktor va Bosh administrator (alerts.money), «Yangi imkoniyatlar» kaliti ortida. */
@RestController
@Tag(name = "money-alerts", description = "Qarz va pul nazorati (AI2)")
class MoneyAlertController {

    private final MoneyAlerts alerts;
    private final CurrentActor currentActor;
    private final Features features;

    MoneyAlertController(MoneyAlerts alerts, CurrentActor currentActor, Features features) {
        this.alerts = alerts;
        this.currentActor = currentActor;
        this.features = features;
    }

    @GetMapping("/api/money-alerts")
    @PreAuthorize("hasAuthority('alerts.money')")
    @Operation(summary = "Qarz va pul nazorati ogohlantirishlari",
            description = "Faqat koʻrsatadi. branchId boʻlmasa — barcha filiallar (ruxsati borlarga) yoki oʻz filiali; boshqa filial — 404.")
    MoneyAlerts.AlertList list(@RequestParam(required = false) MoneyAlerts.Kind kind,
            @RequestParam(required = false, defaultValue = "NEW") @Schema(allowableValues = {"NEW", "ALL"}) String status,
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false, defaultValue = "false")
            @Schema(description = "true — faqat sonlar (items boʻsh; bosh sahifa nishoni uchun yengil soʻrov)") boolean countOnly) {
        features.require(Feature.NEW_FEATURES);
        if (!"NEW".equals(status) && !"ALL".equals(status)) {
            throw YuzplusException.badRequest("error.request");
        }
        return alerts.list(actor(), kind, "NEW".equals(status), branchId, countOnly);
    }

    @PostMapping("/api/money-alerts/{id}/seen")
    @PreAuthorize("hasAuthority('alerts.money')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Ogohlantirishni «Koʻrildi» deb belgilash", description = "Faqat belgi — boshqa hech narsa oʻzgarmaydi; qayta bosilsa oʻzgarmaydi.")
    void seen(@PathVariable long id) {
        features.require(Feature.NEW_FEATURES);
        alerts.seen(actor(), id);
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
