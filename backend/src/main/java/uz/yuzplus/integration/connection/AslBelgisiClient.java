package uz.yuzplus.integration.connection;

import java.time.Instant;
import java.util.Optional;

/**
 * INT-0: Asl Belgisi (xTrace Open API) mijozi — faqat oʻqish. Bu bosqichda bitta usul: kalitni tekshirish
 * ({@code GET /public/api/v1/party/parties/tin/api-keys/check}). Davlat tizimida maʼlumot oʻzgartiradigan usullar YOʻQ.
 */
interface AslBelgisiClient {

    /**
     * Kalit kimniki va qachon tugaydi. Xato boʻlsa — {@link ProviderException} (sababi i18n kaliti); kalit xato matniga kirmaydi.
     */
    KeyCheck check(String apiKey);

    /** @param tin kalit egasining STIR’i (javobda boʻlmasa — boʻsh) */
    record KeyCheck(Optional<String> tin, Optional<Instant> expiresAt) {}

    /** Tashqi xizmat xatosi: {@code code} — foydalanuvchiga koʻrsatiladigan i18n kaliti. */
    final class ProviderException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        ProviderException(String code, String detail) {
            super(code + (detail == null ? "" : " (" + detail + ")"), null, false, false);
            this.code = code;
        }

        String code() {
            return code;
        }
    }
}
