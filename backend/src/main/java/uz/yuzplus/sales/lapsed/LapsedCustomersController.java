package uz.yuzplus.sales.lapsed;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.sales.lapsed.LapsedCustomers.CallRequest;
import uz.yuzplus.sales.lapsed.LapsedCustomers.LapsedCall;
import uz.yuzplus.sales.lapsed.LapsedCustomers.LapsedView;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** TK-1 — «Odatda oladi, lekin bu hafta olmadi» qoʻngʻiroq roʻyxati. Ruxsat {@code clients.lapsed}; «Yangi imkoniyatlar» kaliti ortida. */
@RestController
@RequestMapping("/api/lapsed-customers")
@Tag(name = "lapsed-customers", description = "Bu hafta olmagan mijozlar — qoʻngʻiroq roʻyxati")
class LapsedCustomersController {

    private final LapsedCustomers lapsed;
    private final CurrentActor currentActor;
    private final Features features;

    LapsedCustomersController(LapsedCustomers lapsed, CurrentActor currentActor, Features features) {
        this.lapsed = lapsed;
        this.currentActor = currentActor;
        this.features = features;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('clients.lapsed')")
    @Operation(summary = "Qoʻngʻiroq roʻyxati", description = "TK-1: odatiy buyurtma oraligʻidan oʻtgan mijozlar (oxirgi 180 kun, kamida 3 xil "
            + "buyurtma kuni, oraliq ≤ 45 kun; kechikish — oraliq + max(2, ⌈oraliq/2⌉) kundan koʻp). Avval bugun qoʻngʻiroq qilinishi "
            + "kerak boʻlganlar, oylik savdosi kattasi birinchi. Filial xodimi — oʻz filiali; zona cheklovli operator — oʻz zonasi.")
    LapsedView lapsedCustomers(@RequestParam(required = false) Long branchId) {
        return lapsed.list(actor(), branchId);
    }

    @PostMapping("/{customerId}/calls")
    @PreAuthorize("hasAuthority('clients.lapsed')")
    @Operation(summary = "Qoʻngʻiroq qildim", description = "TK-1: qoʻngʻiroq belgisi (gaplashdi / javob bermadi, izoh ixtiyoriy). "
            + "Javob bermagan mijoz ertaga yana roʻyxatda; gaplashilgani — odatiy oraliq oʻtgach (shu orada buyurtma bermasa).")
    LapsedCall lapsedCall(@PathVariable long customerId, @Valid @RequestBody CallRequest request) {
        return lapsed.call(actor(), customerId, request);
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
