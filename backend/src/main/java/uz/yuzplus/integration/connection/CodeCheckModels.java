package uz.yuzplus.integration.connection;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import uz.yuzplus.integration.connection.CodeVerdicts.Issue;

/** INT-1: Asl Belgisi kod tekshiruvi API modellari. Kalit hech bir javobda yoʻq. */
final class CodeCheckModels {

    private CodeCheckModels() {}

    @Schema(description = "Muammoli yoki tekshirib boʻlmagan bitta kod")
    record CodeProblem(
            long markId,
            String code,
            String productName,
            Issue issue,
            @Schema(nullable = true, description = "Asl Belgisidagi holat (BAD_STATUS uchun)") String status,
            @Schema(description = "Nima boʻldi — foydalanuvchi tilida") String reason,
            @Schema(description = "Nima qilish kerak — foydalanuvchi tilida") String action) {}

    @Schema(description = "Buyurtma kodlarini Asl Belgisida tekshirish natijasi")
    record CodeCheckView(
            long orderId,
            String orderNumber,
            Instant checkedAt,
            @Schema(nullable = true) String checkedBy,
            int total,
            int ok,
            @Schema(description = "Aniq muammoli kodlar (takror, topilmadi, egasi boshqa, holati, GTIN)") int problems,
            @Schema(description = "Tekshirib boʻlmagan kodlar (xizmat ishlamadi yoki javob noaniq) — buyurtmani toʻxtatmaydi") int unverified,
            @Schema(description = "Tekshiruvdan keyin kodlar oʻzgargan — qayta tekshiring") boolean stale,
            @Schema(description = "Filialda qatʼiy rejim yoqilgan") boolean strict,
            @Schema(nullable = true) String serviceErrorCode,
            @Schema(nullable = true, description = "Xizmat xatosi — foydalanuvchi tilida") String serviceError,
            @Schema(description = "Xulosa: «3 ta kod muammoli»") String summary,
            @Schema(description = "Muammoli va tekshirib boʻlmagan kodlar (koʻpi bilan 2 000 ta)") List<CodeProblem> items,
            @Schema(description = "Roʻyxat qisqartirilgan (koʻp kod)") boolean truncated) {}

    /** Bazada saqlanadigan qator ({@code integration_code_check.items}). */
    record StoredItem(long markId, String code, String product, Issue issue, String status) {}
}
