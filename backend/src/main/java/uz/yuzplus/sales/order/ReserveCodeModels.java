package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** O10c «Zaxira kodlar» modellari. */
final class ReserveCodeModels {

    private ReserveCodeModels() {}

    /** Zaxirada / Ishlatildi / Hisobdan chiqarildi. */
    enum ReserveStatus { IN_RESERVE, USED, WRITTEN_OFF }

    /** O26: buyurtma zaxiraga qisman (ayrim qatorlari) yoki to'liq ketgan. */
    enum ReserveCoverage { PARTIAL, FULL }

    record ReserveCode(
            long id,
            ReserveStatus status,
            @Schema(description = "To'liq skanerlangan kod (kripto-qismi bilan)") String scanned,
            @Schema(description = "Qavsli kod") String code,
            String gtin,
            String serial,
            long productId,
            String productName,
            String batch,
            @Schema(nullable = true) LocalDate expiryDate,
            MarkingModels.MarkKind kind,
            long orderId,
            String orderNumber,
            String customer,
            String branch,
            @Schema(description = "Zaxiraga tushgan payt (yetkazilgan)") Instant createdAt,
            @Schema(nullable = true) Instant changedAt,
            @Schema(nullable = true) String changedBy,
            @Schema(nullable = true) String note,
            @Schema(description = "O26: buyurtma zaxiraga qisman yoki to'liq ketgan") ReserveCoverage coverage) {}

    record ReserveCodePage(List<ReserveCode> items, long total, int page, int size,
            @Schema(description = "Holat bo'yicha sonlar (boshqa filtrlar bilan)") long inReserve, long used, long writtenOff) {}

    record ReserveCodeFilter(Long branchId, Long productId, ReserveStatus status, LocalDate from, LocalDate to, String q, ReserveCoverage coverage) {}

    record ReserveCloseRequest(@NotBlank(message = "{validation.required}") @Size(max = 300) String note) {}

    /** T8-3: dori + seriya (partiya) + buyurtma bo'yicha guruh. */
    record ReserveGroup(
            long productId,
            String productName,
            @Schema(description = "Partiya (seriya); bo'lmasa bo'sh satr") String batch,
            long orderId,
            String orderNumber,
            String customer,
            String branch,
            @Schema(description = "Guruhdagi kodlar (filtr bo'yicha)") long total,
            long inReserve,
            long used,
            long writtenOff,
            @Schema(description = "Oxirgi kod zaxiraga tushgan payt") Instant createdAt) {}

    record ReserveGroupPage(List<ReserveGroup> items, long total, int page, int size,
            @Schema(description = "Kodlar soni holat bo'yicha (boshqa filtrlar bilan)") long inReserve, long used, long writtenOff) {}

    /** Guruh ichidagi kod (tanlash uchun yengil). */
    record ReserveGroupCode(long id, ReserveStatus status, String gtin, String serial,
            @Schema(description = "To'liq skanerlangan kod") String scanned) {}

    record ReserveGroupKey(@NotNull Long orderId, @NotNull Long productId, @NotNull @Size(max = 100) String batch) {}

    /** T8-3: tanlov — alohida kodlar va/yoki butun guruhlar («Zaxirada» dagi barcha kodlari). */
    record ReserveSelection(
            @Size(max = MAX_BULK) List<@NotNull Long> ids,
            @Size(max = 500) List<@Valid ReserveGroupKey> groups) {}

    record ReserveBulkRequest(
            @Size(max = MAX_BULK) List<@NotNull Long> ids,
            @Size(max = 500) List<@Valid ReserveGroupKey> groups,
            @NotBlank(message = "{validation.required}") @Size(max = 300) String note) {}

    record ReserveBulkResult(@Schema(description = "Yopilgan kodlar soni") int count) {}

    /** Bitta ommaviy amalda eng ko'p kod. */
    static final int MAX_BULK = 5_000;
}
