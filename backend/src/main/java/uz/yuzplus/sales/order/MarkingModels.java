package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Markirovkachi paneli (SPEC 5.4): navbat, faol ish, skanerlash natijasi, kodlar jurnali. */
final class MarkingModels {

    private MarkingModels() {}

    /**
     * Kod turi: UNIT — dona kodi (01+21), AGGREGATE — agregatsiya (quti) kodi SSCC (AI 00, O16), BOX — eski «Q» kodlar (AI 91,
     * O16 gacha qabul qilingan).
     */
    enum MarkKind {
        BOX, UNIT, AGGREGATE;

        /** Bazadagi {@code sales_order_mark.kind}: Q, D, A. */
        static MarkKind ofDb(String k) {
            return switch (k == null ? "D" : k.strip()) {
                case "Q" -> BOX;
                case "A" -> AGGREGATE;
                default -> UNIT;
            };
        }

        /** Excel'dagi qisqa belgisi. */
        String label() {
            return switch (this) {
                case BOX -> "Q";
                case UNIT -> "D";
                case AGGREGATE -> "SSCC";
            };
        }
    }

    enum MarkStatus { ACTIVE, REMOVED, RELEASED, SOLD, RETURNED }

    record MarkQueueItem(
            long id,
            String number,
            String customer,
            @Schema(description = "Markirovkali qatorlar soni") int lines,
            @Schema(description = "Skanerlanadigan kodlar soni") long totalQty,
            @Schema(description = "Markirovkasiz (tasdiqlanadigan) qatorlar soni (E1)") int unmarkedLines,
            @Schema(nullable = true) Integer markMinutes,
            @Schema(nullable = true) String marker,
            @Schema(nullable = true) Long markerId,
            @Schema(nullable = true) Instant markStartedAt,
            @Schema(nullable = true, description = "Berilgan vaqt tugash payti") Instant deadline,
            Instant statusChangedAt,
            @Schema(description = "Skanerlanadigan qutilar (o'lchov birligi «dona» emas)") long boxesNeeded,
            @Schema(description = "Skanerlanadigan donalar (o'lchov birligi «dona»)") long unitsNeeded,
            @Schema(nullable = true, description = "Yig'uvchi") String picker,
            @Schema(nullable = true, description = "Hisob-faktura raqami — sotuv hujjatlashtirilgan bo'lsa") String invoice,
            OrderModels.DeliveryType deliveryType,
            @Schema(nullable = true) LocalDate deliveryDate,
            @Schema(nullable = true, description = "Buyurtma izohi") String note,
            @Schema(nullable = true, description = "NQ: kutish holati") OrderQueue.QueueInfo queue,
            @Schema(nullable = true, description = "Q12-1: navbatsiz berilgan markirovkachi") Long assignedMarkerId,
            @Schema(nullable = true) String assignedMarker) {

        MarkQueueItem withQueue(OrderQueue.QueueInfo q) {
            return new MarkQueueItem(id, number, customer, lines, totalQty, unmarkedLines, markMinutes, marker, markerId, markStartedAt, deadline,
                    statusChangedAt, boxesNeeded, unitsNeeded, picker, invoice, deliveryType, deliveryDate, note, q, assignedMarkerId,
                    assignedMarker);
        }
    }

    /** Q12-1: markirovkachi paneli rejimi — qatʼiy navbat yoqilganmi va sonlar. */
    record MarkMode(@Schema(description = "Qatʼiy navbat (sozlama markerStrictQueue)") boolean strict,
            @Schema(description = "Shu markirovkachi olishi mumkin boʻlgan boshlanmagan buyurtmalar") int waiting,
            @Schema(description = "Shulardan shoshilinch") int urgent,
            @Schema(description = "Shulardan unga navbatsiz berilgan") int assignedToMe) {}

    /** TZ5-3: markirovkachi bosh sahifasi bitta soʻrovda — faol ish (yoʻq boʻlsa null), navbat va rejim (avval 3 ta soʻrov). */
    record MarkPanel(@Schema(nullable = true, description = "Faol ish yoʻq — null") MarkWork mine, List<MarkQueueItem> queue,
            MarkMode mode) {}

    record AssignMarkerRequest(@jakarta.validation.constraints.NotNull(message = "{validation.required}") Long markerId,
            @jakarta.validation.constraints.Size(max = 300) String reason) {}

    record MarkerOption(long id, String name, @Schema(nullable = true) String busyWith, int assigned) {}

    record MarkBatch(long batchId, String batch, LocalDate expiryDate, int qty, int scanned) {}

    record MarkLine(
            long lineId,
            int lineNo,
            String productCode,
            String productName,
            MarkKind kind,
            int qty,
            int scanned,
            List<MarkBatch> batches,
            @Schema(description = "O26: qator kodlari egasi — «Mijozga» / «Zaxiraga» (markirovkachi tanlaydi; boshlang'ich — to'lov turidan)")
            OrderModels.CodesOwner owner,
            @Schema(description = "O26: egasi shu qatorda qo'lda tanlangan") boolean ownerManual) {}

    /** Markirovkasiz qator — Markirovkachi «Tasdiqlash» bilan o'tkazadi (E1). */
    record UnmarkedLine(
            long lineId,
            int lineNo,
            String productCode,
            String productName,
            String unit,
            int qty,
            boolean confirmed) {}

    record ConfirmRequest(@NotEmpty(message = "{validation.required}") @Size(max = 1000) List<Long> lineIds) {}

    record MarkCode(
            long id,
            long orderId,
            String orderNumber,
            long lineId,
            String productName,
            String code,
            String gtin,
            String serial,
            String batch,
            MarkKind kind,
            @Schema(description = "Kod qamraydigan birliklar: dona kodi — 1, quti (SSCC) — qutidagi dona soni") int units,
            MarkStatus status,
            String scannedBy,
            Instant scannedAt,
            @Schema(nullable = true) String closeReason) {}

    record MarkWork(
            long id,
            String number,
            String customer,
            String status,
            @Schema(nullable = true) Integer markMinutes,
            @Schema(nullable = true) String marker,
            @Schema(nullable = true) Long markerId,
            @Schema(nullable = true) Instant markStartedAt,
            @Schema(nullable = true) Instant deadline,
            @Schema(description = "Markirovkali qatorlar (skanerlanadi)") List<MarkLine> lines,
            @Schema(description = "Markirovkasiz qatorlar (tasdiqlanadi, E1)") List<UnmarkedLine> unmarkedLines,
            @Schema(description = "Faol (olib tashlanmagan) kodlar") List<MarkCode> codes,
            @Schema(description = "Skanerlangan quti (agregatsiya, SSCC) kodlari soni") int boxCodes,
            @Schema(description = "Qutilar qamragan birliklar") int boxUnits,
            @Schema(description = "Skanerlangan dona kodlari soni") int unitCodes,
            @Schema(description = "Jami skanerlangan birliklar (qutilar + donalar)") int scannedQty,
            @Schema(description = "Jami kerak birliklar") int neededQty,
            @Schema(description = "Barcha kodlar skanerlangan va markirovkasiz qatorlar tasdiqlangan — yakunlash mumkin") boolean complete,
            @Schema(description = "Buyurtmada markirovkali qator yo'q — «Markirovkasiz — tasdiqlash»") boolean unmarkedOnly,
            @Schema(nullable = true, description = "O10a: Saplayn tekshiruvi fayli yuklab olingan payt (yangi kod qabul qilinsa — null)")
            Instant exportedAt,
            @Schema(description = "O26: zaxira holati (NONE / PARTIAL / FULL)") CodesOwners.CodesMode codesMode) {}

    /** O26: dori qatori kodlari egasi. */
    record LineOwnerRequest(@NotNull(message = "{validation.required}") OrderModels.CodesOwner owner) {}

    /** O10a: «Saplayn'da tekshirildi — yakunlash». Kodlar bo'lsa verified=true majburiy. */
    record FinishRequest(@Schema(description = "«Kodlar firmamiz nomida va takrorlanmagan — Saplayn'da tekshirdim»") boolean verified) {}

    record ScanRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 300) String code,
            @Schema(nullable = true, description = "O16: quti (SSCC) kodi qaysi qatorga — bir nechta markirovkali qator bo'lsa qo'lda tanlanadi")
            Long lineId,
            @Schema(nullable = true, description = "O16: quti (SSCC) kodi mahsulotining GTIN/shtrix-kodi (Excel ustuni)") @Size(max = 14) String gtin) {}

    record ScanResult(
            MarkCode accepted,
            MarkWork work,
            @Schema(description = "MK1 ogohlantirish (i18n kalit): marking.notInRegistry — kod kirimda roʻyxatga olinmagan; "
                    + "marking.registryMismatch — kod boshqa filialniki yoki omborda emas. Buyurtma toʻxtamaydi; boʻsh — ogohlantirish yoʻq")
            String warning) {}

    /** Excel'dan yuklash natijasi (O5): har qator — qabul qilinadi yoki sababi. */
    record MarkImportRow(
            @Schema(description = "Fayldagi qator raqami (1 dan)") int row,
            String code,
            boolean ok,
            @Schema(nullable = true) String productName,
            @Schema(nullable = true, description = "Xato kaliti (marking.*)") String errorCode,
            @Schema(nullable = true, description = "Xato matni (so'rov tilida)") String error,
            @Schema(nullable = true, description = "MK1 ogohlantirish (i18n kalit: marking.notInRegistry, marking.registryMismatch) — "
                    + "kod qabul qilindi, buyurtma toʻxtamaydi") String warning) {}

    record MarkImportResult(
            @Schema(description = "true — mos kelganlari saqlandi; false — faqat oldindan ko'rish") boolean applied,
            int total,
            int accepted,
            int rejected,
            List<MarkImportRow> rows,
            @Schema(nullable = true, description = "Saqlangandan keyingi holat (faqat applied=true)") MarkWork work) {}

    record MarkCodePage(List<MarkCode> items, long total, int page, int size) {}
}
