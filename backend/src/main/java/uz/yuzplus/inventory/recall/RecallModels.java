package uz.yuzplus.inventory.recall;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** TK-4 — seriyani qaytarib olish (rekolkatsiya). */
final class RecallModels {

    private RecallModels() {}

    record RecallBatch(long batchId, String series, LocalDate expiryDate, @Schema(nullable = true) LocalDate producedOn,
            @Schema(description = "Bonus partiya («-B»)") boolean bonus) {}

    record RecallStock(long warehouseId, String warehouse, long zoneId, String zone,
            @Schema(description = "RECEIVING, MAIN, QUARANTINE, SHIPPING, COLD, SAFE") String zoneType,
            @Schema(description = "Sotuvga ochiq zona") boolean sellable, long batchId, String series, int qty,
            @Schema(description = "Shundan faol zahirada (buyurtmalar)") int reserved) {}

    record RecallReservation(String docType, long docId, String docNumber, String warehouse, String series, int qty) {}

    record RecallCustomer(long customerId, String customer, @Schema(nullable = true) String phone, long saleId, String saleNumber,
            String invoiceNumber, LocalDate saleDate, String series, int sold,
            @Schema(description = "Mijozdan qaytgan (tasdiqlangan QM)") int returned,
            @Schema(description = "Mijozda qolgan = sotilgan − qaytgan") int remaining,
            @Schema(description = "TK-4/3: shundan qaytarish hujjatida (QM «Qabul kutilmoqda»)") int pending) {}

    record RecallTotals(@Schema(description = "Omborlardagi qoldiq (barcha zonalar)") int stock,
            @Schema(description = "Shundan sotuvga ochiq zonalarda") int sellable,
            @Schema(description = "Shundan Karantinda") int quarantine, int sold, int returned,
            @Schema(description = "Mijozlarda qolgan") int atCustomers, int customers) {}

    record RecallTrace(long productId, String product, String series, List<RecallBatch> batches, List<RecallStock> stock,
            List<RecallReservation> reservations, List<RecallCustomer> customers, RecallTotals totals,
            @Schema(nullable = true, description = "TK-4/2: shu seriya boʻyicha faol rekolkatsiya") RecallSummary activeRecall) {}

    // ===== TK-4/2 — rekolkatsiya hujjati (RQ) =====

    record RecallCreateRequest(
            @NotNull(message = "{validation.required}") Long productId,
            @NotBlank(message = "{validation.required}") @Size(max = 64) String series,
            @NotBlank(message = "{validation.required}") @Size(max = 500) String reason) {}

    record RecallSummary(long id, String number, long productId, String product, String series, String reason,
            @Schema(description = "ACTIVE, CLOSED") String status, String createdBy, Instant createdAt,
            @Schema(nullable = true) Instant closedAt) {}

    record RecallTransferRef(long id, String number, String warehouse, String fromZone, String toZone, int qty) {}

    record RecallReleased(String docType, long docId, String docNumber, String warehouse, String series, int qty) {}

    record RecallOutflow(String docType, long docId, String docNumber, String warehouse, String series, int qty, Instant at) {}

    /** TK-4/4 — hisobot (xodim filiali doirasida; yopish shartlari — butun kompaniya boʻyicha). */
    record RecallReport(@Schema(description = "Mijozlarga sotilgan (seriya)") int sold,
            @Schema(description = "Mijozlardan qaytgan (tasdiqlangan QM)") int customerReturned,
            @Schema(description = "Aptekalarda qolgan = sotilgan − qaytgan") int atCustomers,
            @Schema(description = "Qabul kutilayotgan QM (rekolkatsiya)") int pendingReturns,
            @Schema(description = "Omborlarda qolgan qoldiq (butun kompaniya) — yopish uchun 0 boʻlishi kerak") int stockLeft,
            @Schema(description = "Rekolkatsiyadan keyin ombordan chiqishlar (QY — taʼminotchiga qaytarish, hisobdan chiqarish …)")
            List<RecallOutflow> outflows,
            @Schema(description = "Yopish mumkin: kutilayotgan QM yoʻq va qoldiq 0") boolean canClose) {}

    record RecallCloseRequest(@Size(max = 500) String note) {}

    record RecallDetail(RecallSummary recall, List<RecallBatch> batches, List<RecallTransferRef> transfers, List<RecallReleased> released,
            @Schema(description = "Karantinga koʻchirilgan jami miqdor") int quarantined, RecallReport report,
            @Schema(nullable = true) String closedBy, @Schema(nullable = true) String closeNote) {}
}
