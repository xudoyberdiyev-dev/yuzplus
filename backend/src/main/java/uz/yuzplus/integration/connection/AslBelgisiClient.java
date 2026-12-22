package uz.yuzplus.integration.connection;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * INT-0/INT-1: Asl Belgisi (xTrace Open API) mijozi — faqat oʻqish: kalitni tekshirish
 * ({@code GET /public/api/v1/party/parties/tin/api-keys/check}) va kodlar haqida umumiy maʼlumot
 * ({@code POST /public/api/cod/public/codes}). Davlat tizimida maʼlumot oʻzgartiradigan usullar YOʻQ.
 */
interface AslBelgisiClient {

    /** Rasmiy cheklov: bitta soʻrovda koʻpi bilan 1 000 kod (INT-reja 9-boʻlim). */
    int MAX_CODES_PER_REQUEST = 1000;

    /**
     * Kodlar haqida umumiy maʼlumot ({@code codes.size() <= MAX_CODES_PER_REQUEST}). Javobda boʻlmagan kod roʻyxatga kirmaydi —
     * chaqiruvchi uni «tekshirib boʻlmadi» deb hisoblaydi. Xato boʻlsa — {@link ProviderException}.
     */
    List<CodeInfo> codes(String apiKey, List<String> codes);

    /**
     * Bitta kod boʻyicha javob — barcha maydonlar ixtiyoriy (javobda boʻlmasa — boʻsh, hech qachon «toʻgʻri» deb toʻldirilmaydi).
     *
     * @param code javobdagi kod (kripto-dumsiz, qavslarsiz)
     * @param found aniq «topilmadi» belgisi boʻlsa — {@code false}
     * @param status kod holati (katta harflarda, masalan {@code INTRODUCED})
     * @param ownerTin hozirgi egasining STIR’i
     * @param gtin kod tegishli tovar GTIN’i
     */
    record CodeInfo(String code, Optional<Boolean> found, Optional<String> status, Optional<String> ownerTin, Optional<String> gtin) {}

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
