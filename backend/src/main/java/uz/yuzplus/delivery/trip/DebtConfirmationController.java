package uz.yuzplus.delivery.trip;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** V2-M4-1: qarzga berilgan summalar — mijoz tasdigʻi. Koʻrish va qaror — Filial rahbari / Direktor. */
@RestController
@RequestMapping("/api/debt-confirmations")
@Tag(name = "debt-confirmations", description = "Qarz tasdigʻi (V2-M4)")
class DebtConfirmationController {

    record DebtConfirmDecideRequest(@NotNull(message = "{validation.required}") DebtConfirmations.Decision decision,
            @Schema(description = "Izoh majburiy: kim bilan gaplashildi, nima dedi") @Size(max = 300) String note) {}

    private final DebtConfirmations confirmations;
    private final CurrentActor currentActor;

    DebtConfirmationController(DebtConfirmations confirmations, CurrentActor currentActor) {
        this.confirmations = confirmations;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('approvals.branch') or hasAuthority('approvals.director')")
    @Operation(summary = "Qarzga berilgan summalar va mijoz tasdigʻi", description = "status boʻsh — hammasi; 500 tagacha, yangilari avval.")
    List<DebtConfirmations.DebtConfirmation> list(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) DebtConfirmations.Status status) {
        return confirmations.list(actor(), branchId, status);
    }

    @PostMapping("/{id}/decide")
    @PreAuthorize("hasAuthority('approvals.branch') or hasAuthority('approvals.director')")
    @Operation(summary = "Tasdiqlanmagan qarz boʻyicha qaror",
            description = "CONFIRMED — mijoz tasdiqladi; CUSTOMER_CLAIMS_PAID — «haydovchiga toʻladim» dedi (haydovchi javobgarligi). Bir marta.")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@PathVariable long id, @Valid @RequestBody DebtConfirmDecideRequest r) {
        confirmations.decide(actor(), id, r.decision(), r.note());
    }
}
