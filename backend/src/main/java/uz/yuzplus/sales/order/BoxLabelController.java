package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** ET: quti etiketkalari (ombor mudiri). Ruxsat — labels.print. */
@RestController
@RequestMapping("/api/box-labels")
@Tag(name = "box-labels", description = "Quti etiketkalari")
class BoxLabelController {

    record SplitRequest(@NotNull(message = "{validation.required}") @Min(0) @Max(999) Integer original,
            @NotNull(message = "{validation.required}") @Min(0) @Max(999) Integer sbor,
            @NotNull(message = "{validation.required}") @Min(0) @Max(999) Integer bag) {}

    record PlacesRequest(@NotNull(message = "{validation.required}") @Min(1) @Max(999) Integer places) {}

    record PrintRequest(@Schema(nullable = true, description = "Qutilar raqamlari; bo'sh — hammasi") @Size(max = 999) List<Integer> boxes) {}

    private final BoxLabels labels;
    private final CurrentActor currentActor;

    BoxLabelController(BoxLabels labels, CurrentActor currentActor) {
        this.labels = labels;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('labels.print')")
    @Operation(summary = "Etiketka uchun buyurtmalar", description = "Joriy (Hujjatlashtirilmoqda / Yuklanmoqda) va berilgan sanada tekshirilganlar.")
    BoxLabels.LabelList list(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return labels.list(actor(), branchId, date);
    }

    @PutMapping("/{orderId}/split")
    @PreAuthorize("hasAuthority('labels.print')")
    @Operation(summary = "Joylar tarkibi", description = "Original + sbor + xalta = jami joylar.")
    BoxLabels.LabelOrder split(@PathVariable long orderId, @Valid @RequestBody SplitRequest r) {
        return labels.saveSplit(actor(), orderId, new BoxLabels.BoxSplit(r.original(), r.sbor(), r.bag()));
    }

    @PutMapping("/{orderId}/places")
    @PreAuthorize("hasAuthority('labels.print')")
    @Operation(summary = "Qutilar sonini tuzatish", description = "Haydovchi yuklamaguncha; reys bekatiga ham yoziladi.")
    BoxLabels.LabelOrder places(@PathVariable long orderId, @Valid @RequestBody PlacesRequest r) {
        return labels.savePlaces(actor(), orderId, r.places());
    }

    @PostMapping("/{orderId}/print")
    @PreAuthorize("hasAuthority('labels.print')")
    @Operation(summary = "Etiketkalarni chop etish", description = "Jurnalga yoziladi; etiketkalar ma'lumotini qaytaradi (57,5 × 60 mm).")
    BoxLabels.LabelSheet print(@PathVariable long orderId, @Valid @RequestBody PrintRequest r) {
        return labels.print(actor(), orderId, r.boxes());
    }
}
