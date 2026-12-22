package uz.yuzplus.integration.connection;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.integration.connection.IntegrationModels.ConnectRequest;
import uz.yuzplus.integration.connection.IntegrationModels.ConnectionView;
import uz.yuzplus.integration.connection.IntegrationModels.IntegrationsView;
import uz.yuzplus.integration.connection.IntegrationModels.Provider;
import uz.yuzplus.integration.connection.IntegrationModels.StrictCodesRequest;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * INT-0: Sozlamalar → «Integratsiyalar». Ruxsat — {@code integrations.manage} (standart: Direktor va Bosh administrator);
 * «Yangi imkoniyatlar» kaliti ortida. Kalit javobda hech qachon qaytmaydi — faqat oxirgi 4 belgisi.
 */
@RestController
@RequestMapping("/api/integrations")
@Tag(name = "integrations", description = "Integratsiyalar (Asl Belgisi, Didox)")
class IntegrationController {

    private final IntegrationConnections connections;
    private final CurrentActor currentActor;
    private final Features features;

    IntegrationController(IntegrationConnections connections, CurrentActor currentActor, Features features) {
        this.connections = connections;
        this.currentActor = currentActor;
        this.features = features;
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Operation(summary = "Integratsiyalar roʻyxati va holati",
            description = "branchId boʻsh: barcha filiallarni koʻradigan xodimga — barcha faol filiallar, qolganlarga — oʻz filiali.")
    IntegrationsView list(@RequestParam(required = false) Long branchId) {
        return connections.list(actor(), branchId);
    }

    @PutMapping("/{provider}")
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Operation(summary = "Kalitni kiritish (ulash) va darhol tekshirish",
            description = "Kalit AES-GCM bilan shifrlanib saqlanadi; master-kalit sozlanmagan boʻlsa — 409. Didox — «tez kunda» (409).")
    ConnectionView connect(@PathVariable Provider provider, @Valid @RequestBody ConnectRequest request) {
        return connections.connect(actor(), provider, request.branchId(), request.apiKey());
    }

    @DeleteMapping("/{provider}")
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Operation(summary = "Uzish — kalit bazadan oʻchiriladi")
    ConnectionView disconnect(@PathVariable Provider provider, @RequestParam long branchId) {
        return connections.disconnect(actor(), provider, branchId);
    }

    @PostMapping("/{provider}/check")
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Operation(summary = "Ulanishni tekshirish",
            description = "Asl Belgisi: GET /public/api/v1/party/parties/tin/api-keys/check — kalit shu filial STIR’igami va muddati. "
                    + "Xizmat ishlamasa holat ERROR + sabab; ERP ishlashda davom etadi.")
    ConnectionView check(@PathVariable Provider provider, @RequestParam long branchId) {
        return connections.check(actor(), provider, branchId);
    }

    @PutMapping("/{provider}/strict-codes")
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Operation(summary = "INT-1: qatʼiy rejimni yoqish/oʻchirish",
            description = "Yoqilsa — aniq muammoli kod boʻlsa markirovkani yakunlab boʻlmaydi; xizmat ishlamasa toʻxtatmaydi. Standart — oʻchiq.")
    ConnectionView strictCodes(@PathVariable Provider provider, @Valid @RequestBody StrictCodesRequest request) {
        return connections.setStrictCodes(actor(), provider, request.branchId(), request.enabled());
    }
}
