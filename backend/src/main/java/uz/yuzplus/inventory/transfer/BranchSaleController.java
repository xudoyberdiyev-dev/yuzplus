package uz.yuzplus.inventory.transfer;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.inventory.transfer.BranchSaleModels.BranchBalance;
import uz.yuzplus.inventory.transfer.BranchSaleModels.BranchSaleDetail;
import uz.yuzplus.inventory.transfer.BranchSaleModels.BranchSalePage;
import uz.yuzplus.inventory.transfer.BranchSaleModels.BranchSaleRequest;
import uz.yuzplus.inventory.transfer.BranchSaleModels.TargetWarehouse;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.ReceiveRequest;
import uz.yuzplus.inventory.transfer.WarehouseTransferModels.Status;
import uz.yuzplus.inventory.transfer.ZoneTransferModels.ZoneStockRow;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * FS — filiallararo savdo. Ruxsatlar (T12): ko'rish — transfer.view / transfer.fs / transfer.send / transfer.receive, qoralama —
 * transfer.fs, jo'natish — transfer.send (sotuvchi filial), qabul — transfer.receive (xaridor filial), bekor qilish — transfer.cancel.
 * Hujjatni sotuvchi va xaridor filial xodimlari ko'radi; summalar — faqat prices.cost bilan.
 */
@RestController
@RequestMapping("/api/branch-sales")
@Tag(name = "branch-sale", description = "Filiallararo savdo (FS)")
class BranchSaleController {

    private static final String VIEW = "hasAnyAuthority('transfer.view', 'transfer.fs', 'transfer.send', 'transfer.receive')";

    private final BranchSales sales;
    private final BranchSalePdf pdf;
    private final ZoneTransfers zones;
    private final CurrentActor currentActor;

    BranchSaleController(BranchSales sales, BranchSalePdf pdf, ZoneTransfers zones, CurrentActor currentActor) {
        this.sales = sales;
        this.pdf = pdf;
        this.zones = zones;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean canSeeCost(Authentication auth) {
        return auth.getAuthorities().stream().anyMatch(a -> "prices.cost".equals(a.getAuthority()));
    }

    private BranchSaleDetail detail(long id, Authentication auth) {
        return sales.find(id, actor(), canSeeCost(auth)).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @GetMapping
    @PreAuthorize(VIEW)
    @Operation(summary = "FS hujjatlari", description = "branchId — sotuvchi yoki xaridor filial.")
    BranchSalePage list(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication auth) {
        return sales.list(actor(), branchId, status, Math.max(page, 0), Math.clamp(size, 1, 200), canSeeCost(auth));
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    @Operation(summary = "FS hujjati")
    BranchSaleDetail get(@PathVariable long id, Authentication auth) {
        return detail(id, auth);
    }

    @HeavyRequest
    @GetMapping(value = "/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize(VIEW)
    @Operation(summary = "FS va hisob-faktura — PDF (chop etish)", description = "Narx, summa va QQS — faqat prices.cost.")
    ResponseEntity<byte[]> pdf(@PathVariable long id, Authentication auth) {
        BranchSalePdf.Rendered r = pdf.render(actor(), id, canSeeCost(auth));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(r.number() + ".pdf").build().toString())
                .body(r.body());
    }

    @GetMapping("/balances")
    @PreAuthorize(VIEW + " and hasAuthority('prices.cost')")
    @Operation(summary = "Filiallararo qarz", description = "Guruh ichidagi qarz qoldiqlari (mijoz / YB qarzi jamiga kirmaydi).")
    List<BranchBalance> balances() {
        return sales.balances(actor());
    }

    @GetMapping("/zone-stock")
    @PreAuthorize("hasAuthority('transfer.fs')")
    @Operation(summary = "Sotuvchi zonadagi partiyalar", description = "Qoldiq, faol zahira va bo'sh miqdor (tannarxsiz).")
    List<ZoneStockRow> zoneStock(@RequestParam long zoneId) {
        return zones.zoneStock(actor(), zoneId);
    }

    @GetMapping("/targets")
    @PreAuthorize("hasAuthority('transfer.fs')")
    @Operation(summary = "Xaridor omborlari", description = "Boshqa filiallarning faol omborlari.")
    List<TargetWarehouse> targets(@RequestParam long sellerBranchId) {
        return sales.targets(actor(), sellerBranchId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('transfer.fs')")
    @Operation(summary = "Filiallararo savdo (qoralama)", description = "Tovar joʻnatilguncha joyida qoladi.")
    BranchSaleDetail create(@Valid @RequestBody BranchSaleRequest r, Authentication auth) {
        return detail(sales.create(actor(), r), auth);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('transfer.fs')")
    @Operation(summary = "Qoralamani tahrirlash", description = "Sotuvchi zona, xaridor ombori, izoh va qatorlar almashtiriladi. Faqat qoralama.")
    BranchSaleDetail update(@PathVariable long id, @Valid @RequestBody BranchSaleRequest r, Authentication auth) {
        sales.update(actor(), id, r);
        return detail(id, auth);
    }

    @PostMapping("/{id}/send")
    @PreAuthorize("hasAuthority('transfer.send')")
    @Operation(summary = "Jo'natish", description = "Tovar chiqadi, HF raqami beriladi, xaridor filial qarzi oshadi; hujjat «Yo'lda».")
    BranchSaleDetail send(@PathVariable long id,
            @Parameter(description = "Qoralamaning oʻqilgan versiyasi — orada oʻzgargan boʻlsa 409; boʻsh — solishtirilmaydi") @RequestParam(required = false) Long expectedVersion,
            Authentication auth) {
        sales.send(actor(), id, expectedVersion);
        return detail(id, auth);
    }

    @PostMapping("/{id}/receive")
    @PreAuthorize("hasAuthority('transfer.receive')")
    @Operation(summary = "Qabul qilish", description = "Xaridor filial. Kelgan miqdor qabul zonasiga kiradi; kamomad bo'lsa izoh majburiy.")
    BranchSaleDetail receive(@PathVariable long id, @Valid @RequestBody ReceiveRequest r, Authentication auth) {
        sales.receive(actor(), id, r);
        return detail(id, auth);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('transfer.cancel')")
    @Operation(summary = "Bekor qilish", description = "Faqat qoralama.")
    BranchSaleDetail cancel(@PathVariable long id, Authentication auth) {
        sales.cancel(actor(), id);
        return detail(id, auth);
    }
}
