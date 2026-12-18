package uz.yuzplus.integration.opening;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileDoc;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileGroup;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFilePreview;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileSection;
import uz.yuzplus.integration.opening.OpeningImportModels.Section;

/** KOʻCH (koʻchish ustasi) — API modellari. Pul — satr. */
final class MigrationModels {

    private MigrationModels() {}

    /** Bitta ishga tushirishda koʻpi bilan shuncha fayl. */
    static final int MAX_FILES = 10;

    enum Source { SMARTUP, ONE_C, TEMPLATE }

    enum Status { CHECKED, APPLIED, POSTED, FAILED }

    /** Shu fayl (SHA-256) bilan avvalgi qoʻllangan yoki oʻtkazilgan koʻchirish — «allaqachon koʻchirilgan» ogohlantirishi. */
    record MigrationPrior(long runId, Status status, OffsetDateTime at, String by) {}

    record MigrationFile(String name, long size, String sha256, @Schema(nullable = true) MigrationPrior prior) {}

    record MigrationSheet(@Schema(description = "Fayl tartib raqami (0 dan)") int file, String sheet, SheetKind kind,
            @Schema(description = "Sarlavha qatori (1 dan); 0 — aniqlanmadi") int headerRow,
            @Schema(description = "false — tur taxminiy (masalan, mijozmi yoki taʼminotchimi — aniq emas): foydalanuvchi tekshirsin")
                    boolean confident,
            int rows) {}

    /** Bazada saqlanadigan jami (fayl matni emas). {@code groups} — ombor / filial boʻyicha (solishtirish uchun; eski runlarda yoʻq). */
    record MigrationSummary(List<MigrationSheet> sheets, List<OpeningFileSection> opening,
            @Schema(nullable = true) List<OpeningFileGroup> groups) {}

    record MigrationRun(
            long id,
            Source source,
            LocalDate openingDate,
            Status status,
            OffsetDateTime createdAt,
            String createdBy,
            List<MigrationFile> files,
            List<MigrationSheet> sheets,
            @Schema(description = "Qoldiq, qarz va kassa varaqlari bor har fayl uchun BQ1 tekshiruvi (hech narsa yozilmaydi)")
                    List<OpeningFilePreview> opening,
            @Schema(description = "Qoldiq/qarz/kassada xato yoʻq va kamida bitta varaq tanildi") boolean canApply,
            @Schema(description = "Qoldiq faylida boʻlib katalogda (va shu koʻchirishda) yoʻq mahsulotlar soni — «Yetishmayotgan mahsulotlar» fayli")
                    int missingProducts) {}

    record MigrationRunRow(long id, Source source, LocalDate openingDate, Status status, OffsetDateTime createdAt, String createdBy,
            List<String> files, MigrationSummary summary) {}

    // ===== KOʻCH-3: qoʻllash =====

    /** Izohlar roʻyxati chegarasi (javobda). */
    static final int MAX_ISSUES = 500;

    enum Mode { DRAFT, POST }

    /**
     * Mahsulot / mijoz / taʼminotchi varagʻi: ustun moslash ustada (frontend) qilinadi va shu yerda yuboriladi. Qoldiq, qarz va kassa
     * varaqlari koʻrsatilmaydi — ular BQ1 qoidasi bilan fayldan oʻqiladi.
     */
    record SheetPlan(@Schema(description = "Fayl tartib raqami (0 dan)") int file, @NotNull @Size(max = 100) String sheet,
            @NotNull SheetKind kind, @Schema(description = "Sarlavha qatori (1 dan)") int headerRow,
            @NotNull @Schema(description = "Maydon kaliti → ustun raqami (0 dan); kalitlar — import ustasi maydonlari") Map<String, Integer> mapping) {}

    record MigrationErrorRow(@Schema(description = "Fayl tartib raqami (0 dan)") int file, @Size(max = 100) String sheet,
            @Schema(nullable = true, description = "Excel qator raqami (1 dan); null — varaq yoki umumiy xato") Integer row,
            @NotNull @Size(max = 1000) String message) {}

    record MigrationErrorsRequest(@NotNull @Size(max = 20_000) List<@Valid MigrationErrorRow> errors) {}

    record MigrationApplyRequest(@NotNull @Size(max = 100) List<@Valid SheetPlan> sheets) {}

    record MigrationIssue(int file, String sheet, SheetKind kind, @Schema(description = "Excel qator raqami (1 dan)") int row, String tone,
            @Schema(description = "Frontend tarjima kaliti (mahsulot / kontragent import ustasi)") String key, Map<String, String> params) {}

    record CatalogSection(SheetKind kind, int rows, int created,
            @Schema(description = "Xato qatorlar (mavjud karta, majburiy maydon yoʻq…) — oʻtkazib yuborildi") int skipped, int warn) {}

    record MigrationApplyResult(long runId, Status status, List<CatalogSection> catalog, List<OpeningFileDoc> documents,
            List<MigrationIssue> issues, @Schema(description = "Izohlar chegarada kesilgan") boolean issuesTruncated) {}

    // ===== KOʻCH-5: solishtirish =====

    record ReconcileRow(Section section, long branchId, String branch, @Schema(nullable = true) Long warehouseId,
            @Schema(nullable = true) String warehouse, int sourceRows, long sourceQty,
            @Schema(nullable = true, description = "Tovar — tannarx jami (faqat prices.cost bilan); boshqalar — summa") String sourceAmount,
            int programRows, long programQty, @Schema(nullable = true) String programAmount,
            @Schema(nullable = true, description = "BQ hujjati raqami; null — hujjat topilmadi (almashtirilgan yoki yaratilmagan)") String document,
            @Schema(nullable = true) String documentStatus, boolean match) {}

    record MigrationReconcile(long runId, Status status, List<ReconcileRow> rows,
            @Schema(description = "Hamma qatorlarda manba = dastur") boolean match) {}
}
