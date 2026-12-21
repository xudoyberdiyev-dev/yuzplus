package uz.yuzplus.inventory.recall;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.inventory.recall.RecallModels.RecallCloseRequest;
import uz.yuzplus.inventory.recall.RecallModels.RecallCreateRequest;
import uz.yuzplus.inventory.recall.RecallModels.RecallDetail;
import uz.yuzplus.inventory.recall.RecallModels.RecallSummary;
import uz.yuzplus.inventory.recall.RecallModels.RecallTrace;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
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
        return recalls.trace(actor(), productId, series);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Rekolkatsiyalar", description = "TK-4/2: faol (hamma filiallar) va oʻz filialining yopilganlari, yangisi birinchi.")
    List<RecallSummary> list() {
        return recalls.list(actor());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Rekolkatsiya", description = "TK-4/2: partiyalar, Karantinga koʻchirish hujjatlari (ZK), boʻshatilgan zahiralar.")
    RecallDetail detail(@PathVariable long id) {
        return recalls.detail(actor(), id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Seriyani qaytarib olish", description = "TK-4/2: seriya sotuvdan bloklanadi, faol zahiralar boʻshatiladi "
            + "(buyurtmalarga «Muammo»), sotuv zonalaridagi qoldiq Karantinga ZK bilan koʻchiriladi — bitta tranzaksiya.")
    RecallDetail create(@Valid @RequestBody RecallCreateRequest request) {
        return recalls.create(actor(), request);
    }

    @PostMapping("/{id}/close")
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Rekolkatsiyani yopish", description = "TK-4/4: kutilayotgan QM yoʻq va seriyadan omborlarda qoldiq qolmagan "
            + "(QY bilan taʼminotchiga qaytarilgan yoki hisobdan chiqarilgan) boʻlsa — «Yopildi», seriya bloki olinadi.")
    RecallDetail close(@PathVariable long id, @Valid @RequestBody RecallCloseRequest request) {
        return recalls.close(actor(), id, request.note());
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
