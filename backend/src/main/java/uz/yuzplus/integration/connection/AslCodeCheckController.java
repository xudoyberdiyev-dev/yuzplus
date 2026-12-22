package uz.yuzplus.integration.connection;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.integration.connection.CodeCheckModels.CodeCheckView;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * INT-1: buyurtma markirovka kodlarini Asl Belgisida tekshirish. Tekshirish (tashqi soʻrov, Asl Belgisi limitini sarflaydi) —
 * {@code marking.scan} yoki {@code integrations.manage}; natijani koʻrish — {@code marking.view} ham. Filial doirasi serverda. «Yangi imkoniyatlar» kaliti va «Markirovka» moduli ortida.
 */
@RestController
@RequestMapping("/api/integrations/asl-belgisi/orders/{orderId}/codes-check")
@Tag(name = "integrations", description = "Integratsiyalar (Asl Belgisi, Didox)")
class AslCodeCheckController {

    private final AslCodeChecks checks;
    private final CurrentActor currentActor;
    private final Features features;

    AslCodeCheckController(AslCodeChecks checks, CurrentActor currentActor, Features features) {
        this.checks = checks;
        this.currentActor = currentActor;
        this.features = features;
    }

    @Schema(description = "Oxirgi tekshiruv (boʻlmasa — null) va qatʼiy rejim holati")
    record CodeCheckLatest(
            @Schema(nullable = true) CodeCheckView last,
            @Schema(description = "Filialda qatʼiy rejim yoqilgan: yakunlash uchun joriy kodlar boʻyicha tekshiruv kerak") boolean strict) {}

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        features.require(CompanyModule.MARKING);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @PostMapping
    @PreAuthorize("hasAnyAuthority('marking.scan', 'integrations.manage')")
    @Operation(summary = "Kodlarni Asl Belgisida tekshirish",
            description = "POST /public/api/cod/public/codes — 1 000 tadan, soniyasiga koʻpi bilan 10 soʻrov. Xizmat ishlamasa kodlar "
                    + "«tekshirib boʻlmadi» va buyurtma toʻxtamaydi (ogohlantirish rejimi).")
    CodeCheckView check(@PathVariable long orderId) {
        return checks.check(actor(), orderId);
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('marking.scan', 'marking.view', 'integrations.manage')")
    @Operation(summary = "Oxirgi tekshiruv natijasi")
    CodeCheckLatest latest(@PathVariable long orderId) {
        AslCodeChecks.Latest l = checks.latest(actor(), orderId);
        return new CodeCheckLatest(l.last().orElse(null), l.strict());
    }
}
