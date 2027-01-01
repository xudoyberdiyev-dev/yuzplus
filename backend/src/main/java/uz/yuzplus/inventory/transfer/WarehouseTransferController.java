package uz.yuzplus.inventory.transfer;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.ReceiveRequest;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.Status;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.WarehouseTransferDetail;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.WarehouseTransferPage;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.WarehouseTransferRequest;
import uz.yuzplus.inventory.transfer.ZoneTransferModels.ZoneStockRow;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * OK — ombor ko'chirishi. Ruxsatlar (T12): ko'rish — transfer.view / transfer.ok / transfer.send / transfer.receive, qoralama —
 * transfer.ok, jo'natish — transfer.send, qabul qilish — transfer.receive, bekor qilish — transfer.cancel. Filial doirasi serverda.
 */
@RestController
@RequestMapping("/api/warehouse-transfers")
@Tag(name = "warehouse-transfer", description = "Ombor ko'chirishi (OK)")
class WarehouseTransferController {

    private static final String VIEW = "hasAnyAuthority('transfer.view', 'transfer.ok', 'transfer.send', 'transfer.receive')";

    private final WarehouseTransfers transfers;
    private final ZoneTransfers zones;
    private final CurrentActor currentActor;

    WarehouseTransferController(WarehouseTransfers transfers, ZoneTransfers zones, CurrentActor currentActor) {
        this.transfers = transfers;
        this.zones = zones;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private WarehouseTransferDetail detail(long id) {
        return transfers.find(id, actor()).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @GetMapping
    @PreAuthorize(VIEW)
    @Operation(summary = "OK hujjatlari", description = "warehouseId — jo'natuvchi yoki qabul qiluvchi ombor.")
    WarehouseTransferPage list(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return transfers.list(actor(), branchId, warehouseId, status, Math.max(page, 0), Math.clamp(size, 1, 200));
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    @Operation(summary = "OK hujjati")
    WarehouseTransferDetail get(@PathVariable long id) {
        return detail(id);
    }

    @GetMapping("/zone-stock")
    @PreAuthorize("hasAuthority('transfer.ok')")
    @Operation(summary = "Manba zonadagi partiyalar", description = "Ko'chirish uchun: qoldiq, faol zahira va bo'sh miqdor (tannarxsiz).")
    List<ZoneStockRow> zoneStock(@RequestParam long zoneId) {
        return zones.zoneStock(actor(), zoneId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('transfer.ok')")
    @Operation(summary = "Ombor ko'chirishi (qoralama)", description = "Bitta filial ichida. Tovar joʻnatilguncha joyida qoladi.")
    WarehouseTransferDetail create(@Valid @RequestBody WarehouseTransferRequest r) {
        return detail(transfers.create(actor(), r));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('transfer.ok')")
    @Operation(summary = "Qoralamani tahrirlash", description = "Manba zona, qabul qiluvchi ombor, izoh va qatorlar almashtiriladi. Faqat qoralama.")
    WarehouseTransferDetail update(@PathVariable long id, @Valid @RequestBody WarehouseTransferRequest r) {
        transfers.update(actor(), id, r);
        return detail(id);
    }

    @PostMapping("/{id}/send")
    @PreAuthorize("hasAuthority('transfer.send')")
    @Operation(summary = "Jo'natish", description = "Tovar manba zonadan chiqadi, hujjat «Yo'lda».")
    WarehouseTransferDetail send(@PathVariable long id,
            @Parameter(description = "Qoralamaning oʻqilgan versiyasi — orada oʻzgargan boʻlsa 409; boʻsh — solishtirilmaydi") @RequestParam(required = false) Long expectedVersion) {
        transfers.send(actor(), id, expectedVersion);
        return detail(id);
    }

    @PostMapping("/{id}/receive")
    @PreAuthorize("hasAuthority('transfer.receive')")
    @Operation(summary = "Qabul qilish", description = "Kelgan miqdor qabul zonasiga kiradi; kamomad bo'lsa izoh majburiy.")
    WarehouseTransferDetail receive(@PathVariable long id, @Valid @RequestBody ReceiveRequest r) {
        transfers.receive(actor(), id, r);
        return detail(id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('transfer.cancel')")
    @Operation(summary = "Bekor qilish", description = "Faqat qoralama.")
    WarehouseTransferDetail cancel(@PathVariable long id) {
        transfers.cancel(actor(), id);
        return detail(id);
    }
}
