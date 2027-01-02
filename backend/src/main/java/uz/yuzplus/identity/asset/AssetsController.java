package uz.yuzplus.identity.asset;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.asset.Assets.AssetCard;
import uz.yuzplus.identity.asset.Assets.AssetExport;
import uz.yuzplus.identity.asset.Assets.AssetHolderOption;
import uz.yuzplus.identity.asset.Assets.AssetIssueRequest;
import uz.yuzplus.identity.asset.Assets.AssetListView;
import uz.yuzplus.identity.asset.Assets.AssetRequest;
import uz.yuzplus.identity.asset.Assets.AssetReturnRequest;
import uz.yuzplus.identity.asset.Assets.AssetRow;
import uz.yuzplus.identity.asset.Assets.AssetStatusRequest;
import uz.yuzplus.identity.asset.Assets.AssetWriteOffRequest;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.HeavyRequest;

/** V2-M1 Inventar (korxona mol-mulki). Ruxsatlar {@code assets.view}, {@code assets.manage}; «Yangi imkoniyatlar» kaliti ortida. */
@RestController
@RequestMapping("/api/assets")
@Tag(name = "assets", description = "Inventar — korxona mol-mulki")
class AssetsController {

    private final Assets assets;
    private final CurrentActor currentActor;
    private final Features features;
    private final AssetsExcel excel;
    private final Clock clock;

    AssetsController(Assets assets, CurrentActor currentActor, Features features, AssetsExcel excel, Clock clock) {
        this.assets = assets;
        this.currentActor = currentActor;
        this.features = features;
        this.excel = excel;
        this.clock = clock;
    }

    /** Tarix fayli nomi: inventar raqamidan faqat {@code A-Za-z0-9-}; hech narsa qolmasa — buyum {@code id}. */
    static String historyFileName(long id, String invNumber) {
        String safe = invNumber == null ? "" : invNumber.replaceAll("[^A-Za-z0-9-]", "");
        return "inventar-tarix-" + (safe.isEmpty() ? String.valueOf(id) : safe) + ".xlsx";
    }

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @GetMapping
    @PreAuthorize("hasAnyAuthority('assets.view', 'assets.manage')")
    @Operation(summary = "Inventar roʻyxati", description = "V2-M1: qidiruv (nom, inventar raqami, xona, masʼul), holat, toifa, filial va "
            + "masʼul boʻyicha filtr; filial doirasi serverda. ≤ 1000 qator.")
    AssetListView assetList(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
            @RequestParam(required = false) String category, @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) Long holderId) {
        return assets.list(actor(), q, status, category, branchId, holderId);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/export")
    @PreAuthorize("hasAnyAuthority('assets.view', 'assets.manage')")
    @Operation(summary = "Inventar roʻyxati .xlsx", description = "V2-M1: roʻyxat bilan bir xil filtrlar va filial doirasi; matnlar "
            + "foydalanuvchi tilida; qiymati — raqamli katak. ≤ 50 000 qator.")
    void assetListExport(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
            @RequestParam(required = false) String category, @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) Long holderId, HttpServletResponse response) throws IOException {
        AssetExport export = assets.exportRows(actor(), q, status, category, branchId, holderId);
        response.setContentType(XLSX);
        response.setHeader("Content-Disposition",
                "attachment; filename=\"inventar-" + LocalDate.now(clock.withZone(Assets.TASHKENT)) + ".xlsx\"");
        excel.list(export, Texts.requestLocale(), response.getOutputStream());
    }

    @HeavyRequest
    @GetMapping("/{id}/history/export")
    @PreAuthorize("hasAnyAuthority('assets.view', 'assets.manage')")
    @Operation(summary = "Buyum tarixi .xlsx", description = "V2-M1: topshirish, qaytarish, holat va hisobdan chiqarish jurnali.")
    void assetHistoryExport(@PathVariable long id, HttpServletResponse response) throws IOException {
        AssetCard card = assets.card(actor(), id);
        response.setContentType(XLSX);
        response.setHeader("Content-Disposition", "attachment; filename=\"" + historyFileName(id, card.asset().invNumber()) + "\"");
        excel.history(card, Texts.requestLocale(), response.getOutputStream());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('assets.view', 'assets.manage')")
    @Operation(summary = "Buyum kartasi va tarixi")
    AssetCard assetCard(@PathVariable long id) {
        return assets.card(actor(), id);
    }

    @GetMapping("/by-employee/{employeeId}")
    @PreAuthorize("hasAnyAuthority('assets.view', 'assets.manage')")
    @Operation(summary = "Xodimdagi buyumlar", description = "V2-M1: xodim kartasi va ishdan ketishda — undagi buyumlar.")
    List<AssetRow> assetsByEmployee(@PathVariable long employeeId) {
        return assets.byEmployee(actor(), employeeId);
    }

    @GetMapping("/holders")
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Topshirish uchun faol xodimlar")
    List<AssetHolderOption> assetHolders() {
        return assets.holders(actor());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Buyum qoʻshish", description = "V2-M1: inventar raqami kompaniyada takrorlanmaydi; qiymati ≥ 0.")
    AssetCard assetCreate(@Valid @RequestBody AssetRequest request) {
        return assets.create(actor(), request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Buyumni tahrirlash", description = "V2-M1: version majburiy (boshqa xodim oʻzgartirgan boʻlsa — 409).")
    AssetCard assetUpdate(@PathVariable long id, @Valid @RequestBody AssetRequest request) {
        return assets.update(actor(), id, request);
    }

    @PostMapping("/{id}/issue")
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Xodimga topshirish", description = "V2-M1: jurnalga yozuv va joriy masʼul — bitta tranzaksiyada.")
    AssetCard assetIssue(@PathVariable long id, @Valid @RequestBody AssetIssueRequest request) {
        return assets.issue(actor(), id, request);
    }

    @PostMapping("/{id}/return")
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Xodimdan qaytarish")
    AssetCard assetReturn(@PathVariable long id, @Valid @RequestBody AssetReturnRequest request) {
        return assets.giveBack(actor(), id, request);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Holat: ishlayapti / taʼmirda")
    AssetCard assetStatus(@PathVariable long id, @Valid @RequestBody AssetStatusRequest request) {
        return assets.status(actor(), id, request);
    }

    @PostMapping("/{id}/write-off")
    @PreAuthorize("hasAuthority('assets.manage')")
    @Operation(summary = "Hisobdan chiqarish", description = "V2-M1: sabab majburiy; shundan keyin buyum oʻzgartirilmaydi.")
    AssetCard assetWriteOff(@PathVariable long id, @Valid @RequestBody AssetWriteOffRequest request) {
        return assets.writeOff(actor(), id, request);
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
