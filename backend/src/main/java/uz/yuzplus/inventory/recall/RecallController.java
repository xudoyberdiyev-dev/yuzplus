package uz.yuzplus.inventory.recall;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.inventory.recall.RecallModels.RecallTrace;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.CurrentActor;

/** TK-4 — seriyani qaytarib olish. Ruxsat {@code recall.manage}; «Yangi imkoniyatlar» kaliti ortida. */
@RestController
@RequestMapping("/api/recalls")
@Tag(name = "recalls", description = "Seriyani qaytarib olish (rekolkatsiya)")
class RecallController {

    private final Recalls recalls;
    private final CurrentActor currentActor;
    private final Features features;

    RecallController(Recalls recalls, CurrentActor currentActor, Features features) {
        this.recalls = recalls;
        this.currentActor = currentActor;
        this.features = features;
    }

    @GetMapping("/trace")
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Seriya izi", description = "TK-4/1: seriya qoldigʻi (ombor, zona), faol zahiralar va mijozlarga ketgani "
            + "(sotilgan − qaytgan). Filial xodimi — faqat oʻz filiali.")
    RecallTrace trace(@RequestParam long productId, @RequestParam String series) {
        features.require(Feature.NEW_FEATURES);
        var actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        return recalls.trace(actor, productId, series);
    }
}
