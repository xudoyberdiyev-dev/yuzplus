package uz.yuzplus.identity.security;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * TVM-1: televizor ekranlari uchun «ekran kaliti» — yaratish (token bir marta koʻrsatiladi), roʻyxat, bekor qilish.
 * Faqat tizim xavfsizligi ruxsati ({@code settings.security}) va «Yangi imkoniyatlar» kaliti yoqilgan boʻlsa.
 */
@RestController
@RequestMapping("/api/screen-keys")
@Tag(name = "screen-keys", description = "Televizor ekrani kalitlari")
class ScreenKeyController {

    record ScreenKeyRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 100) String name,
            @NotBlank(message = "{validation.required}") @Pattern(regexp = "WAREHOUSE|MANAGER", message = "{validation.screenKind}") @Schema(allowableValues = {"WAREHOUSE", "MANAGER"})
                    String kind,
            @Schema(nullable = true, description = "null — butun kompaniya") Long branchId) {}

    private final ScreenKeys keys;
    private final CurrentActor currentActor;
    private final Features features;

    ScreenKeyController(ScreenKeys keys, CurrentActor currentActor, Features features) {
        this.keys = keys;
        this.currentActor = currentActor;
        this.features = features;
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('settings.security')")
    @Operation(summary = "Ekran kalitlari roʻyxati (tokenning oʻzi qaytarilmaydi)")
    List<ScreenKeys.Row> list() {
        return keys.list(actor());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('settings.security')")
    @Operation(summary = "Yangi ekran kaliti: token faqat shu javobda bir marta koʻrsatiladi")
    ScreenKeys.Issued create(@Valid @RequestBody ScreenKeyRequest body, Authentication auth) {
        Actor actor = actor();
        // Rahbar ekrani pul va qarz raqamlarini koʻrsatadi — yaratuvchida oʻsha maʼlumotni koʻrish ruxsati boʻlishi shart
        boolean seesMoney = (has(auth, "reports.all") || has(auth, "reports.view")) && has(auth, "cdebt.view");
        if ("MANAGER".equals(body.kind()) && !seesMoney) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return keys.create(actor, body.name(), body.kind(), body.branchId());
    }

    @PostMapping("/{id}/revoke")
    @PreAuthorize("hasAuthority('settings.security')")
    @Operation(summary = "Ekran kalitini bekor qilish — darhol ishlamaydi")
    ScreenKeys.Row revoke(@PathVariable long id) {
        return keys.revoke(actor(), id);
    }
}
