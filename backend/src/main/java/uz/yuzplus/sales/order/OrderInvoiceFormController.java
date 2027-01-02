package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** O18: 5 xil faktura (Excel) va chiqarishdan oldin qo'lda tuzatish (faqat faylga). */
@RestController
@Tag(name = "invoice-forms", description = "Buyurtma fakturalari: 5 tur, oldindan ko'rish va tuzatish (O18)")
class OrderInvoiceFormController {

    private final OrderInvoiceForms forms;
    private final OrderInvoiceFormPdf pdf;
    private final CurrentActor currentActor;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;

    OrderInvoiceFormController(OrderInvoiceForms forms, OrderInvoiceFormPdf pdf, CurrentActor currentActor,
            org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.forms = forms;
        this.pdf = pdf;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    /**
     * Q12-2: Yigʻuvchi (roʻyxat ruxsatisiz, picking.do) — faqat ombor fakturasi (WAREHOUSE / WAREHOUSE2) va faqat ombor bosqichidagi
     * buyurtma (oʻz paneli «Chop etish»); aks holda 404.
     */
    private void requirePickerScope(long id, OrderInvoiceForms.FormType type, Authentication auth) {
        if (has(auth, "orders.view")) {
            return;
        }
        boolean warehouseForm = type == OrderInvoiceForms.FormType.WAREHOUSE || type == OrderInvoiceForms.FormType.WAREHOUSE2;
        String status = jdbc.sql("SELECT status FROM sales_order WHERE id = :id").param("id", id).query(String.class).optional().orElse("");
        if (!warehouseForm || OrderController.WAREHOUSE_STAGES.stream().noneMatch(st -> st.name().equals(status))) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    @GetMapping("/api/orders/{id}/invoice-forms")
    @PreAuthorize("hasAuthority('orders.view')")
    @Operation(summary = "Faktura qatorlari (joriy va asl)", description = "Narx ko'rish ruxsatisiz (prices.view) — narx va summa null. fefo=true — O25: yig'ilmagan buyurtmada seriya/muddat zahira yoki FEFO taklifidan. type — FT5: tuzatilmagan fakturada mijozning shu turdagi shabloni qo'llanadi.")
    OrderInvoiceForms.InvoiceForms get(@PathVariable long id, @RequestParam(defaultValue = "false") boolean fefo,
            @RequestParam(required = false) OrderInvoiceForms.FormType type, Authentication auth) {
        return forms.get(actor(), id, has(auth, "prices.view"), has(auth, "invoices.edit"), fefo, type);
    }

    @PutMapping("/api/orders/{id}/invoice-forms")
    @PreAuthorize("hasAuthority('invoices.edit') and hasAuthority('prices.view')")
    @Operation(summary = "Tuzatilgan holatni saqlash (avtosaqlash)", description = "Faqat faylga — buyurtma, qoldiq va qarz o'zgarmaydi; audit.")
    OrderInvoiceForms.InvoiceForms save(@PathVariable long id, @Valid @RequestBody OrderInvoiceForms.InvoiceFormSave r,
            @RequestParam(required = false) OrderInvoiceForms.FormType type, Authentication auth) {
        return forms.save(actor(), id, r, has(auth, "prices.view"), type);
    }

    @DeleteMapping("/api/orders/{id}/invoice-forms")
    @PreAuthorize("hasAuthority('invoices.edit')")
    @Operation(summary = "Asl holatiga qaytarish")
    OrderInvoiceForms.InvoiceForms revert(@PathVariable long id, @RequestParam(required = false) OrderInvoiceForms.FormType type,
            Authentication auth) {
        return forms.revert(actor(), id, has(auth, "prices.view"), type);
    }

    @PutMapping("/api/orders/{id}/invoice-forms/template/{type}")
    @PreAuthorize("hasAuthority('invoices.edit') and hasAuthority('prices.view')")
    @Operation(summary = "FT5: shablon sifatida saqlash", description = "Joriy ko'rinish (yashirin ustunlar, qo'shilgan ustunlar, bo'limlar) — mijoz + faktura turi uchun.")
    OrderInvoiceForms.InvoiceForms saveTemplate(@PathVariable long id, @PathVariable OrderInvoiceForms.FormType type, Authentication auth) {
        return forms.saveTemplate(actor(), id, type, has(auth, "prices.view"));
    }

    @PostMapping("/api/orders/{id}/invoice-forms/template/{type}/apply")
    @PreAuthorize("hasAuthority('invoices.edit') and hasAuthority('prices.view')")
    @Operation(summary = "FT5: shablonni tiklash", description = "Mijoz shablonini joriy qatorlarga qo'llaydi (kataklardagi tuzatishlar saqlanadi).")
    OrderInvoiceForms.InvoiceForms applyTemplate(@PathVariable long id, @PathVariable OrderInvoiceForms.FormType type, Authentication auth) {
        return forms.restoreTemplate(actor(), id, type, has(auth, "prices.view"));
    }

    @DeleteMapping("/api/orders/{id}/invoice-forms/template/{type}")
    @PreAuthorize("hasAuthority('invoices.edit')")
    @Operation(summary = "FT5: shablonni o'chirish")
    OrderInvoiceForms.InvoiceForms deleteTemplate(@PathVariable long id, @PathVariable OrderInvoiceForms.FormType type, Authentication auth) {
        return forms.deleteTemplate(actor(), id, type, has(auth, "prices.view"));
    }

    @HeavyRequest
    @GetMapping("/api/orders/{id}/invoice-forms/{type}/xlsx")
    @PreAuthorize("hasAnyAuthority('orders.view', 'picking.do')")
    @Operation(summary = "Faktura .xlsx (5 tur)", description = "WAREHOUSE — «Фактура для склада», WAREHOUSE2 — narxsiz, CLIENT_SEND, CLIENT1, CLIENT2. "
            + "Narxli turlar — prices.view.")
    ResponseEntity<byte[]> xlsx(@PathVariable long id, @PathVariable OrderInvoiceForms.FormType type,
            @RequestParam(defaultValue = "false") boolean fefo, Authentication auth) {
        requirePickerScope(id, type, auth);
        byte[] body = forms.xlsx(actor(), id, type, has(auth, "prices.view"), fefo);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + forms.fileName(id, type) + "\"")
                .body(body);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/api/orders/invoice-forms/{type}/xlsx")
    @PreAuthorize("hasAuthority('orders.view')")
    @Operation(summary = "Faktura .xlsx — ommaviy (reys / ro'yxat)", description = "50 tagacha buyurtma; har buyurtma alohida varaqda. "
            + "Narxli turlar — prices.view.")
    ResponseEntity<byte[]> xlsxMany(@PathVariable OrderInvoiceForms.FormType type, @RequestParam List<Long> ids,
            @RequestParam(defaultValue = "false") boolean fefo, Authentication auth) {
        byte[] body = forms.xlsxMany(actor(), ids, type, has(auth, "prices.view"), fefo);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + forms.bulkFileName(ids, type) + "\"")
                .body(body);
    }

    @HeavyRequest
    @GetMapping(value = "/api/orders/{id}/invoice-forms/{type}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('orders.view')")
    @Operation(summary = "Faktura PDF (5 tur)", description = "Excel bilan bir xil ustunlar va tuzatishlar; narxli turlar — prices.view.")
    ResponseEntity<byte[]> pdf(@PathVariable long id, @PathVariable OrderInvoiceForms.FormType type,
            @RequestParam(defaultValue = "false") boolean fefo, Authentication auth) {
        return pdf.render(actor(), List.of(id), type, has(auth, "prices.view"), fefo).response();
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping(value = "/api/orders/invoice-forms/{type}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('orders.view')")
    @Operation(summary = "Faktura PDF — ommaviy (reys / ro'yxat)", description = "50 tagacha buyurtma; har buyurtma yangi sahifadan.")
    ResponseEntity<byte[]> pdfMany(@PathVariable OrderInvoiceForms.FormType type, @RequestParam List<Long> ids,
            @RequestParam(defaultValue = "false") boolean fefo, Authentication auth) {
        return pdf.render(actor(), ids, type, has(auth, "prices.view"), fefo).response();
    }
}
