package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.sales.order.RecallReturns.RecallCustomerReturn;
import uz.yuzplus.sales.order.RecallReturns.RecallReturnsResult;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** TK-4/3 — rekolkatsiya boʻyicha mijozlardan qaytarish (QM loyihalari). Ruxsat {@code recall.manage}; «Yangi imkoniyatlar» kaliti. */
@RestController
@RequestMapping("/api/recalls/{id}/customer-returns")
@Tag(name = "recalls", description = "Seriyani qaytarib olish (rekolkatsiya)")
class RecallReturnController {

    private final RecallReturns returns;
    private final CurrentActor currentActor;
    private final Features features;

    RecallReturnController(RecallReturns returns, CurrentActor currentActor, Features features) {
        this.returns = returns;
        this.currentActor = currentActor;
        this.features = features;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Rekolkatsiya QM hujjatlari", description = "TK-4/3: mijozlardan qaytarish hujjatlari va holati (POSTED — qaytdi).")
    List<RecallCustomerReturn> list(@PathVariable long id) {
        return returns.list(actor(), id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('recall.manage')")
    @Operation(summary = "Mijozlardan qaytarish", description = "TK-4/3: har yetkazilgan sotuv uchun QM loyihasi (sabab RECALL, qolgan "
            + "miqdor, «Qabul kutilmoqda») — ombor tovarni sanab qabul qiladi. Qayta bosilsa faqat yangi qolganlar uchun.")
    RecallReturnsResult create(@PathVariable long id) {
        return returns.create(actor(), id);
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
