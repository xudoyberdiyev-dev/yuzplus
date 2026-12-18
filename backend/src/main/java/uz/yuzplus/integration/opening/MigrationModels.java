package uz.yuzplus.integration.opening;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFilePreview;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileSection;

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

    /** Bazada saqlanadigan jami (fayl matni emas). */
    record MigrationSummary(List<MigrationSheet> sheets, List<OpeningFileSection> opening) {}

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
            @Schema(description = "Qoldiq/qarz/kassada xato yoʻq va kamida bitta varaq tanildi") boolean canApply) {}

    record MigrationRunRow(long id, Source source, LocalDate openingDate, Status status, OffsetDateTime createdAt, String createdBy,
            List<String> files, MigrationSummary summary) {}
}
