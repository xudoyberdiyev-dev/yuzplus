package uz.yuzplus.inventory.certificate;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** SERT: «Sertifikatlar» sahifasi javoblari. Narx va tannarx yoʻq. */
final class CertificateModels {

    private CertificateModels() {}

    enum CertificateTab { ALL, NONE, EXPIRING, EXPIRED, OK }

    enum CertificateStatus { NONE, EXPIRING, EXPIRED, OK }

    record CertificateInfo(long id, String number, String issuer, LocalDate issuedOn, LocalDate validUntil,
            @Schema(description = "Amal qilish muddatigacha qolgan kun (manfiy — oʻtgan)") long daysLeft,
            String fileName, String contentType, int sizeBytes, String uploadedBy, Instant uploadedAt) {}

    record CertificateRow(long batchId, long productId, String productCode, String productName, String batchNumber,
            @Schema(description = "Bonus partiya («-B») — asl seriya sertifikatini oladi") boolean bonus,
            @Schema(description = "9999-12-31 — muddatsiz") LocalDate expiryDate,
            @Schema(description = "Partiyani yaratgan hujjat: KR — kirim, BQ — boshlangʻich qoldiq") String docType,
            @Schema(nullable = true) Long docId,
            @Schema(nullable = true) String docNumber,
            @Schema(nullable = true) LocalDate docDate,
            @Schema(nullable = true) String supplier,
            @Schema(description = "Ombordagi soni — xodim filiali (va tanlangan ombor) doirasida") long qty,
            CertificateStatus status,
            @Schema(nullable = true) CertificateInfo certificate) {}

    record CertificateCounts(long all, long none, long expiring, long expired, long ok) {}

    record CertificatePage(List<CertificateRow> items, @Schema(description = "Tanlangan tab boʻyicha jami") long total, int page, int size,
            @Schema(description = "Tablar soni — filtr va qidiruv bilan") CertificateCounts counts) {}

    record CertificateOption(long id, String name) {}

    record CertificateOptions(List<CertificateOption> warehouses, List<CertificateOption> suppliers) {}

    record CertificateProduct(long id, String code, String name) {}

    record CertificateBatchOption(long batchId, String number, boolean bonus, LocalDate expiryDate, long qty, CertificateStatus status,
            @Schema(nullable = true) String certificateNumber) {}

    record CertificateHistoryRow(CertificateInfo certificate, Instant replacedAt, String replacedBy) {}

    record CertificateBatchCard(CertificateRow row,
            @Schema(description = "Amaldagi sertifikat biriktirilgan partiyalar raqami") List<String> batches,
            @Schema(description = "Almashtirilgan (oldingi) sertifikatlar, yangisi birinchi") List<CertificateHistoryRow> history) {}

    record CertificateCreated(long id) {}
}
