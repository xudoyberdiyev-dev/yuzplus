package uz.yuzplus.integration.connection;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** INT-0: «Integratsiyalar» API modellari. Kalitning oʻzi hech bir javobda yoʻq — faqat oxirgi 4 belgisi. */
final class IntegrationModels {

    private IntegrationModels() {}

    /** Tashqi xizmat. Didox hozircha «tez kunda» — ulab boʻlmaydi. */
    enum Provider {
        ASL_BELGISI(true),
        DIDOX(false);

        private final boolean available;

        Provider(boolean available) {
            this.available = available;
        }

        boolean available() {
            return available;
        }
    }

    enum Status {
        NOT_CONNECTED,
        CONNECTED,
        ERROR
    }

    @Schema(description = "Bitta filialning bitta xizmatga ulanishi")
    record ConnectionView(
            Provider provider,
            @Schema(description = "false — «Tez kunda», ulab boʻlmaydi") boolean available,
            Status status,
            @Schema(nullable = true, description = "Kalitning oxirgi 4 belgisi («•••• 1234» uchun); kalitning oʻzi hech qachon qaytmaydi")
            String keyLast4,
            @Schema(nullable = true) Instant keyExpiresAt,
            @Schema(nullable = true) Instant lastCheckedAt,
            @Schema(nullable = true, description = "Oxirgi xato — foydalanuvchi tilida") String lastError,
            @Schema(nullable = true) String lastErrorCode,
            @Schema(nullable = true) String connectedBy,
            @Schema(nullable = true) Instant connectedAt,
            @Schema(description = "INT-1: qatʼiy rejim — aniq muammoli kod boʻlsa markirovkani yakunlab boʻlmaydi") boolean strictCodes,
            @Schema(nullable = true, description = "INT-1: kalit muddati tugashiga necha kalendar kun qoldi (Toshkent vaqti; manfiy — tugagan)")
            Integer keyDaysLeft,
            @Schema(description = "INT-1: muddat tugashiga 14 kun yoki kamroq qoldi (hali tugamagan) — kalitni yangilash kerak")
            boolean keyExpiringSoon) {}

    record BranchIntegrations(long branchId, String branchName, String tin, List<ConnectionView> connections) {}

    record IntegrationsView(
            @Schema(description = "Serverda master-kalit sozlanganmi; false — kalit kiritib boʻlmaydi") boolean masterKeyConfigured,
            List<BranchIntegrations> branches,
            @Schema(description = "INT-1: qatʼiy rejimni yoqish mumkinmi (Asl Belgisi rasmiy hujjati tasdiqlanguncha — yoʻq)")
            boolean strictCodesAvailable) {}

    record StrictCodesRequest(@NotNull Long branchId, @NotNull Boolean enabled) {}

    record ConnectRequest(@NotNull Long branchId, @NotBlank @Size(min = 8, max = 512) String apiKey) {

        /** Kalit logga/xato matniga tushmasin. */
        @Override
        public String toString() {
            return "ConnectRequest[branchId=" + branchId + ", apiKey=••••]";
        }
    }
}
