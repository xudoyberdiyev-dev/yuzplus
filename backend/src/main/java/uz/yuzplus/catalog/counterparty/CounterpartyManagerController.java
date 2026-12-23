package uz.yuzplus.catalog.counterparty;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.CounterpartyDetail;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.ManagerAssignRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.ManagerAssignResult;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.ManagerRequest;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * V2-M2 «Masʼul menejer» («Yangi imkoniyatlar» kaliti ortida). Biriktirish — mavjud mijozni tahrirlash ruxsati
 * ({@code clients.create}) bilan; filial doirasi serverda.
 */
@RestController
@RequestMapping("/api/counterparties")
@Tag(name = "counterparties", description = "Kontragentlar")
class CounterpartyManagerController {

    private final Counterparties counterparties;
    private final CounterpartyManagers managers;
    private final CurrentActor currentActor;
    private final ClientZoneScope zoneScope;
    private final Features features;

    CounterpartyManagerController(Counterparties counterparties, CounterpartyManagers managers, CurrentActor currentActor,
            ClientZoneScope zoneScope, Features features) {
        this.counterparties = counterparties;
        this.managers = managers;
        this.currentActor = currentActor;
        this.zoneScope = zoneScope;
        this.features = features;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @PutMapping("/{id}/manager")
    @PreAuthorize("hasAuthority('clients.create')")
    @Operation(summary = "V2-M2: mijozning masʼul menejeri", description = "employeeId NULL — masʼulni olib tashlash. Auditga yoziladi.")
    CounterpartyDetail setManager(@PathVariable long id, @Valid @RequestBody ManagerRequest r) {
        features.require(Feature.NEW_FEATURES);
        Actor actor = actor();
        zoneScope.requireVisible(id);
        CounterpartyDetail current = counterparties.find(id, actor).filter(CounterpartyDetail::customer)
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        managers.setOne(actor, current.id(), r.employeeId());
        return counterparties.find(id, actor).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @PostMapping("/managers/assign")
    @PreAuthorize("hasAuthority('clients.create')")
    @Operation(summary = "V2-M2: ommaviy biriktirish / boshqa xodimga oʻtkazish",
            description = "Doira: hammasi / filial / savdo zonasi / tanlanganlar / bir xodimdan. Xodimning filial doirasi bilan toraytiriladi.")
    ManagerAssignResult assign(@Valid @RequestBody ManagerAssignRequest r) {
        features.require(Feature.NEW_FEATURES);
        return new ManagerAssignResult(managers.assign(actor(), r, zoneScope.restrictedOperator().orElse(null)));
    }
}
