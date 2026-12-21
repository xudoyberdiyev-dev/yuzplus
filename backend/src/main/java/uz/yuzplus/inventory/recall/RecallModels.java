package uz.yuzplus.inventory.recall;

import io.swagger.v3.oas.annotations.media.Schema;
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
            @Schema(description = "Mijozda qolgan = sotilgan − qaytgan") int remaining) {}

    record RecallTotals(@Schema(description = "Omborlardagi qoldiq (barcha zonalar)") int stock,
            @Schema(description = "Shundan sotuvga ochiq zonalarda") int sellable,
            @Schema(description = "Shundan Karantinda") int quarantine, int sold, int returned,
            @Schema(description = "Mijozlarda qolgan") int atCustomers, int customers) {}

    record RecallTrace(long productId, String product, String series, List<RecallBatch> batches, List<RecallStock> stock,
            List<RecallReservation> reservations, List<RecallCustomer> customers, RecallTotals totals) {}
}
