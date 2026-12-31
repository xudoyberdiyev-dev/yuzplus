package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.text.Texts;

/**
 * SA3-1: kompaniya billingi API (docs/v2/SA3-reja.md, Qoidalar «Ruxsatlar»): koʻrish — {@code billing.view} (Egasi, Sotuv, Buxgalter;
 * Qoʻllab-quvvatlash rolida summalar yoʻq), hisob-faktura yaratish/bekor qilish va qoʻlda toʻlov — {@code billing.manage} (Egasi, Buxgalter).
 * Click/Payme/Uzum va e-faktura operatori — shartnomadan keyin (hozir faqat qoʻlda).
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformBillingController {

    record NewBillingInvoice(@NotNull @Schema(description = "Davr boshi (bir oy)") LocalDate periodStart,
            @NotNull @Schema(description = "Toʻlov muddati") LocalDate dueDate,
            @Size(max = 500) @Schema(nullable = true) String note) {}

    record NewBillingPayment(@NotBlank @Schema(description = "Summa, soʻm («1200000.00»); koʻpi bilan 2 xona tiyin") String amount,
            @NotNull PlatformBilling.PaymentMethod method,
            @NotNull @Schema(description = "Pul tushgan kun (kelajakda emas)") LocalDate paidOn,
            @Size(max = 64) @Schema(nullable = true, description = "Bank hujjati / kvitansiya raqami") String reference,
            @Size(max = 500) @Schema(nullable = true) String note,
            @Schema(nullable = true, description = "Birinchi navbatda shu hisob-fakturaga; boʻlmasa — eng eski ochiq hisob-faktura") Long invoiceId) {}

    record CancelBillingInvoice(@NotBlank @Size(max = 500) String reason) {}

    record NewBillingRefund(@NotBlank @Schema(description = "Qaytariladigan summa, soʻm («300000.00»); koʻpi bilan 2 xona tiyin") String amount,
            @NotBlank @Size(max = 500) String reason) {}

    record BillingRefundResult(PlatformBilling.BillingPayment payment,
            @Schema(description = "Qaytarish natijasida qayta ochilgan (avval toʻliq toʻlangan) hisob-fakturalar; boʻsh — ogohlantirish yoʻq")
            List<PlatformBilling.ReopenedInvoice> reopenedInvoices,
            @Schema(nullable = true, description = "Qayta ochilgan boʻlsa: avto-toʻxtatish shu sanadan oldin emas (bugun + 14)") LocalDate suspendNotBefore,
            @Schema(nullable = true, description = "Ogohlantirish matni (soʻrov tilida); qayta ochilmagan — null") String warning) {}

    record BillingDebtorList(@Schema(description = "Hisob sanasi (Toshkent)") LocalDate today, List<BillingDebtors.BillingDebtor> debtors) {}

    private final PlatformBilling billing;
    private final PlatformAdmins admins;
    private final BillingDebtors debtors;
    private final Texts texts;
    private final BillingAutoInvoices autoInvoices;

    PlatformBillingController(PlatformBilling billing, PlatformAdmins admins, BillingDebtors debtors, Texts texts,
            BillingAutoInvoices autoInvoices) {
        this.texts = texts;
        this.autoInvoices = autoInvoices;
        this.billing = billing;
        this.admins = admins;
        this.debtors = debtors;
    }

    @GetMapping("/billing/debtors")
    @PreAuthorize("@platformAdmins.can('billing.view')")
    @Operation(summary = "SA3-2: qarzdorlar", description = "Muddati oʻtgan ochiq hisob-fakturasi bor kompaniyalar: qarz, eng eski muddati oʻtgan "
            + "hisob-faktura, kechikish kuni, avto-toʻxtatish sanasi (muddat + 14 kun) va bosqich (Toʻlov kutilmoqda → 2 kun oldin ogohlantirish → "
            + "toʻxtatish). Eng uzoq kechikkan birinchi.")
    BillingDebtorList debtors() {
        LocalDate today = billing.today();
        return new BillingDebtorList(today, debtors.debtors(today));
    }

    @GetMapping("/billing/overview")
    @PreAuthorize("@platformAdmins.can('billing.view')")
    @Operation(summary = "SA3-3: toʻlovlar va hisob-fakturalar (barcha kompaniyalar)", description = "KPI: davrda tushgan, kutilayotgan, qarz, avans; "
            + "davr boshi oraliqdagi hisob-fakturalar va toʻlov sanasi oraliqdagi toʻlovlar (har biri ≤ 500, eng yangisi birinchi). "
            + "Oraliq koʻpi bilan 366 kun; berilmasa — joriy oy (Toshkent). Asosiy kompaniya kirmaydi.")
    PlatformBilling.BillingOverview overview(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        LocalDate today = billing.today();
        LocalDate f = from == null ? today.withDayOfMonth(1) : from;
        LocalDate t = to == null ? (from == null ? today.withDayOfMonth(today.lengthOfMonth()) : f.plusMonths(1).minusDays(1)) : to;
        return billing.overview(f, t);
    }

    @GetMapping("/companies/{id}/billing")
    @PreAuthorize("@platformAdmins.can('billing.view')")
    @Operation(summary = "SA3: kompaniya balansi, hisob-fakturalar va toʻlovlar",
            description = "Balans — jurnal yigʻindisi (musbat — qarz, manfiy — avans); holat (toʻlangan, qisman, muddati oʻtgan) hisoblanadi.")
    PlatformBilling.BillingSummary summary(@PathVariable long id) {
        return billing.summary(id);
    }

    @GetMapping("/companies/{id}/billing/auto-invoice")
    @PreAuthorize("@platformAdmins.can('billing.view')")
    @Operation(summary = "SA3-2: avto-faktura holati", description = "Keyingi davr (langar — birinchi qoʻlda hisob-faktura kuni), chiqarish sanasi va "
            + "holat: WAITING, DUE, STALLED (kech qoldi — davrni qoʻlda chiqaring, aks holda avto-faktura toʻxtab turadi), NOT_ELIGIBLE.")
    BillingAutoInvoices.AutoInvoiceStatus autoInvoice(@PathVariable long id) {
        billing.summary(id); // 404 — kompaniya yoʻq
        return autoInvoices.status(id, billing.today());
    }

    @PostMapping("/companies/{id}/invoices")
    @PreAuthorize("@platformAdmins.can('billing.manage')")
    @Operation(summary = "SA3: hisob-faktura yaratish", description = "Raqam HF-YYYY-NNNN. Summa — joriy tarif + limitdan oshish (filial, "
            + "foydalanuvchi). Shu davrga bekor qilinmagan hisob-faktura bor boʻlsa — 409. Avans boʻlsa — darhol ayriladi. Platforma auditiga yoziladi.")
    PlatformBilling.BillingInvoice createInvoice(@PathVariable long id, @Valid @RequestBody NewBillingInvoice body, HttpServletRequest request) {
        return billing.createInvoice(id, body.periodStart(), body.dueDate(), body.note(), admins.currentAccountId(), request.getRemoteAddr());
    }

    @PostMapping("/invoices/{id}/cancel")
    @PreAuthorize("@platformAdmins.can('billing.manage')")
    @Operation(summary = "SA3: hisob-fakturani bekor qilish", description = "Sabab majburiy; alohida yozuv (hisob-faktura oʻzgarmaydi). "
            + "Toʻlangan qism avansga qaytadi va boshqa ochiq hisob-fakturalarga yoziladi.")
    PlatformBilling.BillingInvoice cancelInvoice(@PathVariable long id, @Valid @RequestBody CancelBillingInvoice body, HttpServletRequest request) {
        return billing.cancelInvoice(id, body.reason(), admins.currentAccountId(), request.getRemoteAddr());
    }

    @PostMapping("/companies/{id}/payments")
    @PreAuthorize("@platformAdmins.can('billing.manage')")
    @Operation(summary = "SA3: toʻlovni qoʻlda kiritish", description = "Shu tranzaksiyada ochiq hisob-fakturalarga taqsimlanadi; ortgani — avans. "
            + "Kim, qachon, usul va izoh platforma auditiga yoziladi.")
    PlatformBilling.BillingPayment pay(@PathVariable long id, @Valid @RequestBody NewBillingPayment body, HttpServletRequest request) {
        return billing.pay(id, body.amount(), body.method(), body.paidOn(), body.reference(), body.note(), body.invoiceId(),
                admins.currentAccountId(), request.getRemoteAddr());
    }

    @PostMapping("/payments/{id}/refund")
    @PreAuthorize("@platformAdmins.can('billing.manage')")
    @Operation(summary = "SA3-2: toʻlovni qaytarish", description = "Qisman yoki toʻliq; sabab majburiy; alohida yozuv (toʻlov oʻzgarmaydi). "
            + "Avans yetmasa — toʻlov taqsimoti teskari yozuv bilan qaytariladi (hisob-faktura qayta ochiladi). Toʻlovdan ortiq — 409. "
            + "Toʻliq toʻlangan hisob-faktura qayta ochilsa — `reopenedInvoices`, `warning` va 14 kunlik avto-toʻxtatish imtiyozi.")
    BillingRefundResult refund(@PathVariable long id, @Valid @RequestBody NewBillingRefund body, HttpServletRequest request) {
        PlatformBilling.RefundOutcome r = billing.refund(id, body.amount(), body.reason(), admins.currentAccountId(), request.getRemoteAddr());
        String warning = null;
        if (!r.reopened().isEmpty()) {
            String numbers = String.join(", ", r.reopened().stream().map(PlatformBilling.ReopenedInvoice::number).toList());
            warning = texts.getIn(Texts.requestLocale(), "billing.refundReopened", numbers,
                    r.suspendNotBefore().format(DateTimeFormatter.ofPattern("dd.MM.yyyy")));
        }
        return new BillingRefundResult(r.payment(), r.reopened(), r.suspendNotBefore(), warning);
    }
}
