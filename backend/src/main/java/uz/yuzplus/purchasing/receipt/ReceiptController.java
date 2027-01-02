package uz.yuzplus.purchasing.receipt;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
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
import uz.yuzplus.purchasing.receipt.ReceiptModels.AcceptRequest;
import uz.yuzplus.purchasing.receipt.ReceiptModels.PostRequest;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptCancelRequest;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptDetail;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptFilter;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptHistoryEvent;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptPage;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptRequest;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptSort;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptStatus;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptSummary;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * Kirim (KR). Ruxsatlar (T12): yaratish — receipt.create, qabul — receipt.accept, o'tkazish — receipt.post, bekor qilish —
 * receipt.cancel (qoralama / qabul qilingan), receipt.cancelPosted (o'tkazilgan). Narx va summalar Ombor mudiriga yuborilmaydi
 * (SPEC 5.1-2): ko'radi — faqat prices.cost (XV-3).
 */
@RestController
@RequestMapping("/api/receipts")
@Tag(name = "receipts", description = "Kirim")
class ReceiptController {

    private final Receipts receipts;
    private final CurrentActor currentActor;
    private final ReceiptCatalog catalog;

    ReceiptController(Receipts receipts, ReceiptCatalog catalog, CurrentActor currentActor) {
        this.receipts = receipts;
        this.catalog = catalog;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    /** Narxni ko'rish — faqat tannarx huquqi (prices.cost) bilan (XV-3: «qabul qilmaydigan har kim» teskari qoidasi olib tashlandi). */
    static boolean pricesVisible(Authentication auth) {
        return has(auth, "prices.cost");
    }

    private ReceiptDetail detail(long id, Authentication auth) {
        return receipts.find(id, actor(), pricesVisible(auth)).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('receipt.view')")
    @Operation(summary = "Kirimlar", description = "Yorliqlar soni (holat filtrisiz), filtr variantlari va kartalar bilan.")
    ReceiptPage list(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) ReceiptStatus status,
            @RequestParam(required = false) List<Long> supplierId,
            @RequestParam(required = false) List<Long> warehouseId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) ReceiptSort sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication auth) {
        ReceiptFilter f = new ReceiptFilter(branchId, status, supplierId, warehouseId, from, to, q, sort, desc);
        return receipts.list(actor(), f, Math.max(page, 0), Math.clamp(size, 1, 200), pricesVisible(auth));
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/export")
    @PreAuthorize("hasAuthority('receipt.view')")
    @Operation(summary = "Kirimlar .xlsx", description = "Ro'yxat filtrlari bilan, 10 000 qatorgacha; summa — faqat narx ko'rish ruxsati bilan.")
    void receiptsExport(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) ReceiptStatus status,
            @RequestParam(required = false) List<Long> supplierId,
            @RequestParam(required = false) List<Long> warehouseId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) ReceiptSort sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @RequestParam(required = false) List<Long> id,
            Authentication auth,
            HttpServletResponse response) throws IOException {
        boolean prices = pricesVisible(auth);
        ReceiptFilter f = new ReceiptFilter(branchId, status, supplierId, warehouseId, from, to, q, sort, desc);
        ReceiptPage p = receipts.list(actor(), f, 0, ReceiptExcel.MAX_ROWS, prices);
        // Tanlangan qatorlar (ro'yxatdagi belgilash → «Excel»)
        List<ReceiptSummary> rows = id == null || id.isEmpty() ? p.items() : p.items().stream().filter(r -> id.contains(r.id())).toList();
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"kirimlar.xlsx\"");
        ReceiptExcel.write(rows, id == null || id.isEmpty() ? p.total() : rows.size(), prices, response.getOutputStream());
    }

    @GetMapping("/catalog")
    @PreAuthorize("hasAuthority('receipt.create')")
    @Operation(summary = "«Mahsulot qo'shish» katalogi (kirim)",
            description = "Ombordagi qoldiq va shu YB dan oxirgi kirim (narx — faqat narx ko'rinadiganlarga). supplierOnly — oldin shu YB dan kelganlar.")
    ReceiptCatalog.ReceiptCatalogPage catalog(
            @RequestParam long warehouseId,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean supplierOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            Authentication auth) {
        return catalog.find(actor(), warehouseId, supplierId, q, supplierOnly, Math.max(page, 0), Math.clamp(size, 1, 200), pricesVisible(auth));
    }

    @GetMapping("/duplicate-invoices")
    @PreAuthorize("hasAnyAuthority('receipt.post', 'approvals.director')")
    @Operation(summary = "KR1: mavjud takror hisob-faktura / yuk xati raqamli kirimlar (bekor qilinmaganlar)",
            description = "Faqat koʻrish — hech narsa oʻzgarmaydi. Filial doirasida.")
    List<Receipts.DuplicateInvoiceGroup> duplicateInvoices() {
        return receipts.duplicateInvoices(actor());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('receipt.view')")
    @Operation(summary = "Kirim hujjati")
    ReceiptDetail get(@PathVariable long id, Authentication auth) {
        return detail(id, auth);
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAuthority('receipt.view')")
    @Operation(summary = "Kirim hujjati tarixi", description = "Audit jurnalidan: yaratildi, tahrirlandi, qabul qilindi, o'tkazildi, bonus, bekor qilindi.")
    List<ReceiptHistoryEvent> history(@PathVariable long id, Authentication auth) {
        detail(id, auth);
        return receipts.history(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('receipt.create')")
    @Operation(summary = "Kirim qoralamasi", description = "Raqam darhol beriladi (KR-TSH-000001). Qoralama qoldiq va qarzga ta'sir qilmaydi.")
    ReceiptDetail create(@Valid @RequestBody ReceiptRequest r, Authentication auth) {
        return detail(receipts.create(actor(), r, pricesVisible(auth)), auth);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('receipt.create')")
    @Operation(summary = "Qoralamani tahrirlash", description = "Qatorlar to'liq almashtiriladi.")
    ReceiptDetail update(@PathVariable long id, @Valid @RequestBody ReceiptRequest r, Authentication auth) {
        receipts.update(actor(), id, r, pricesVisible(auth));
        return detail(id, auth);
    }

    @PostMapping("/{id}/accept")
    @PreAuthorize("hasAuthority('receipt.accept')")
    @Operation(summary = "Qabul qilish (sanash)", description = "Har qatorga haqiqiy soni; farq bo'lsa sababi. Tovar Qabul zonasiga tushadi.")
    ReceiptDetail accept(@PathVariable long id, @Valid @RequestBody AcceptRequest r, Authentication auth) {
        receipts.accept(actor(), id, r.lines());
        return detail(id, auth);
    }

    @PostMapping("/{id}/post")
    @PreAuthorize("hasAuthority('receipt.post')")
    @Operation(summary = "O'tkazish", description = "Saqlash zonalariga, qarz va to'lov kuni yoziladi. Farq bo'lsa — qaror majburiy.")
    ReceiptDetail post(@PathVariable long id, @Valid @RequestBody PostRequest r, Authentication auth) {
        receipts.post(actor(), id, r.resolution());
        return detail(id, auth);
    }

    @PostMapping("/{id}/bonus")
    @PreAuthorize("hasAuthority('supplierBonus.confirm')")
    @Operation(summary = "Bonus tasdiqlandi (BNS)", description = "Chegirma YB bonus balansiga qo'shiladi. Faqat o'tkazilgan kirim, bir marta.")
    ReceiptDetail confirmBonus(@PathVariable long id, Authentication auth) {
        receipts.confirmBonus(actor(), id);
        return detail(id, auth);
    }

    @PostMapping("/{id}/bonus/decline")
    @PreAuthorize("hasAuthority('supplierBonus.confirm')")
    @Operation(summary = "Bonus berilmadi", description = "YB chegirmani bermadi — sabab bilan; balansga ta'sir yo'q. Faqat o'tkazilgan, tasdiqlanmagan kirim, bir marta.")
    ReceiptDetail declineBonus(@PathVariable long id, @Valid @RequestBody ReceiptCancelRequest r, Authentication auth) {
        receipts.declineBonus(actor(), id, r.reason());
        return detail(id, auth);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAnyAuthority('receipt.cancel', 'receipt.cancelPosted')")
    @Operation(summary = "Bekor qilish", description = "O'tkazilgan kirim — faqat receipt.cancelPosted va tovar ishlatilmagan bo'lsa.")
    ReceiptDetail cancel(@PathVariable long id, @Valid @RequestBody ReceiptCancelRequest r, Authentication auth) {
        receipts.cancel(actor(), id, r.reason(), has(auth, "receipt.cancel"), has(auth, "receipt.cancelPosted"));
        return detail(id, auth);
    }
}
