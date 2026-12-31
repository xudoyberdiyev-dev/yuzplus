package uz.yuzplus.finance.payment;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.finance.payment.PaymentModels.PaymentCancelRequest;
import uz.yuzplus.finance.payment.PaymentModels.DocPayment;
import uz.yuzplus.finance.payment.PaymentModels.OpenDocs;
import uz.yuzplus.finance.payment.PaymentModels.PaymentDetail;
import uz.yuzplus.finance.payment.PaymentModels.PaymentRequest;
import uz.yuzplus.finance.payment.PaymentModels.PaymentStatus;
import uz.yuzplus.finance.payment.PaymentModels.PaymentSummary;
import uz.yuzplus.finance.payment.PaymentModels.PaymentPostRequest;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;
import uz.yuzplus.shared.security.CurrentActor;

/** Mijozdan to'lov (MT). Ruxsatlar (T12): ko'rish — payments.view, yaratish/o'tkazish — payments.mt, bekor qilish — payments.cancel. */
@RestController
@RequestMapping("/api/payments/customer")
@Tag(name = "payments", description = "Mijozdan to'lovlar (MT)")
class PaymentController {

    private final Payments payments;
    private final PaymentReceipts receipts;
    private final CurrentActor currentActor;
    private final ClientZoneScope zoneScope;

    PaymentController(Payments payments, PaymentReceipts receipts, CurrentActor currentActor, ClientZoneScope zoneScope) {
        this.payments = payments;
        this.receipts = receipts;
        this.currentActor = currentActor;
        this.zoneScope = zoneScope;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('payments.view')")
    @Operation(summary = "MT ro'yxati")
    List<PaymentSummary> list(@RequestParam(required = false) Long branchId, @RequestParam(required = false) PaymentStatus status,
            @RequestParam(required = false) Long customerId) {
        return payments.list(actor(), branchId, status, customerId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('payments.view')")
    @Operation(summary = "MT kartochkasi (taqsimot bilan)")
    PaymentDetail get(@PathVariable long id) {
        return payments.find(actor(), id);
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAuthority('payments.view')")
    @Operation(summary = "MT tarixi", description = "Audit jurnalidan: yaratildi, tahrirlandi, yuborildi, tasdiqlandi, qaytarildi, bekor qilindi.")
    List<PaymentModels.PaymentHistoryEvent> paymentHistory(@PathVariable long id) {
        payments.find(actor(), id);
        return payments.history(id);
    }

    @GetMapping("/doc")
    @PreAuthorize("hasAnyAuthority('payments.view', 'orders.view')")
    @Operation(summary = "Hujjat bo'yicha to'lov holati", description = "Buyurtma kartochkasidagi «To'lov» yorlig'i: SV summasi, to'langan, qoldi, muddat, MT lar.")
    DocPayment doc(@RequestParam String docType, @RequestParam long docId) {
        return payments.docPayment(actor(), docType, docId);
    }

    @GetMapping("/open-docs")
    @PreAuthorize("hasAuthority('payments.view')")
    @Operation(summary = "Mijozning ochiq qarzlari (eng eskisi birinchi) va avansi")
    OpenDocs openDocs(@RequestParam long branchId, @RequestParam long customerId) {
        zoneScope.requireVisible(customerId); // OK2
        return payments.openDocs(actor(), branchId, customerId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "MT qoralamasi")
    PaymentDetail create(@Valid @RequestBody PaymentRequest r) {
        Actor a = actor();
        return payments.find(a, payments.create(a, r));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "Qoralamani o'zgartirish")
    PaymentDetail update(@PathVariable long id, @Valid @RequestBody PaymentRequest r) {
        Actor a = actor();
        payments.update(a, id, r);
        return payments.find(a, id);
    }

    @PostMapping("/{id}/post")
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "O'tkazish", description = "Taqsimot: avtomatik (eng eski qarzdan) yoki qo'lda; ortig'i avans. Pul hisobga tushadi.")
    PaymentDetail post(@PathVariable long id, @Valid @RequestBody PaymentPostRequest r) {
        Actor a = actor();
        payments.post(a, id, r.allocations());
        return payments.find(a, id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('payments.cancel')")
    @Operation(summary = "Bekor qilish", description = "O'tkazilgan bo'lsa: qarz va hisob qoldig'i teskari yoziladi.")
    PaymentDetail cancel(@PathVariable long id, @Valid @RequestBody PaymentCancelRequest r) {
        Actor a = actor();
        payments.cancel(a, id, r.reason());
        return payments.find(a, id);
    }

    record PaymentReceiptAdded(long id) {}

    @GetMapping("/{id}/receipts")
    @PreAuthorize("hasAuthority('payments.view')")
    @Operation(summary = "V2-M4-8: MT cheklari (skrinshot / bank hujjati)")
    List<PaymentReceipts.Receipt> receiptList(@PathVariable long id) {
        return receipts.list(actor(), id);
    }

    @PostMapping(value = "/{id}/receipts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "V2-M4-8: chek qoʻshish", description = "JPEG/PNG/WEBP/PDF, ≤ 5 MB, bitta MT ga ≤ 5 ta; bekor qilingan MT ga — yoʻq.")
    PaymentReceiptAdded receiptAdd(@PathVariable long id, @RequestParam("file") MultipartFile file) throws IOException {
        return new PaymentReceiptAdded(receipts.add(actor(), id, file.getContentType(), file.getBytes()));
    }

    @GetMapping("/{id}/receipts/{receiptId}")
    @PreAuthorize("hasAuthority('payments.view')")
    @Operation(summary = "V2-M4-8: chek faylini koʻrish")
    ResponseEntity<byte[]> receiptFile(@PathVariable long id, @PathVariable long receiptId) {
        PaymentReceipts.ReceiptFile f = receipts.file(actor(), id, receiptId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "inline")
                .header("Content-Security-Policy", "sandbox; default-src 'none'; img-src 'self'; style-src 'unsafe-inline'")
                .body(f.data());
    }

    @DeleteMapping("/{id}/receipts/{receiptId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('payments.mt')")
    @Operation(summary = "V2-M4-8: chekni oʻchirish", description = "Faqat qoralama MT da.")
    void receiptDelete(@PathVariable long id, @PathVariable long receiptId) {
        receipts.delete(actor(), id, receiptId);
    }
}
