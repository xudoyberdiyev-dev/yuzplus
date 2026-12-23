package uz.yuzplus.integration.connection;

import java.util.Optional;
import java.util.Set;

/**
 * INT-1: bitta kod boʻyicha xulosa (sof mantiq, Spring’siz). Tartib: takror → topilmadi → egasi boshqa → holati mos emas →
 * GTIN mos emas → tekshirib boʻlmadi → toʻgʻri. Noaniq javob hech qachon «toʻgʻri» emas — «tekshirib boʻlmadi».
 */
final class CodeVerdicts {

    private CodeVerdicts() {}

    enum Issue {
        OK,
        DUPLICATE,
        NOT_FOUND,
        FOREIGN_OWNER,
        BAD_STATUS,
        GTIN_MISMATCH,
        UNVERIFIED;

        /** Aniq muammo (qatʼiy rejimda yakunlashni toʻxtatadi). UNVERIFIED — toʻxtatmaydi: xizmat ishlamasa buyurtma davom etadi. */
        boolean problem() {
            return this != OK && this != UNVERIFIED;
        }
    }

    /**
     * Sotishga yaroqli holat. TODO(PDF): rasmiy holatlar roʻyxati (10-boʻlim) bilan tasdiqlash; roʻyxatda yoʻq holat —
     * «tekshirib boʻlmadi».
     */
    static final Set<String> OK_STATUSES = Set.of("INTRODUCED", "IN_CIRCULATION");

    /** Aniq yaroqsiz holatlar (chiqarilgan, sotilgan, hisobdan chiqarilgan, muomalaga kiritilmagan …). TODO(PDF). */
    static final Set<String> BAD_STATUSES = Set.of("EMITTED", "APPLIED", "RETIRED", "WITHDRAWN", "WRITTEN_OFF", "WRITTENOFF", "DISAGGREGATED",
            "DISAGGREGATION", "SOLD", "OUT_OF_CIRCULATION", "EXPORTED", "DESTROYED", "BLOCKED", "CANCELLED");

    /**
     * @param info javobdagi maʼlumot (boʻsh — javobda yoʻq yoki bir kod uchun bir nechta qarama-qarshi javob)
     * @param branchTin filial STIR’i (faqat raqamlar)
     * @param productGtins kutilgan GTIN’lar ({@link #expectedGtins})
     * @param aggregate quti (SSCC) kodi — GTIN solishtirilmaydi (kodda GTIN yoʻq)
     * @param duplicate buyurtma ichida takror
     */
    static Issue classify(Optional<AslBelgisiClient.CodeInfo> info, String branchTin, Set<String> productGtins, boolean aggregate,
            boolean duplicate) {
        if (duplicate) {
            return Issue.DUPLICATE;
        }
        if (info.isEmpty()) {
            return Issue.UNVERIFIED;
        }
        AslBelgisiClient.CodeInfo i = info.get();
        if (i.found().isPresent() && !i.found().get()) {
            return Issue.NOT_FOUND;
        }
        Optional<String> owner = i.ownerTin().map(CodeVerdicts::digits).filter(s -> !s.isEmpty());
        if (owner.isPresent() && !branchTin.isEmpty() && !owner.get().equals(branchTin)) {
            return Issue.FOREIGN_OWNER;
        }
        Optional<String> status = i.status();
        if (status.isPresent() && BAD_STATUSES.contains(status.get())) {
            return Issue.BAD_STATUS;
        }
        if (!aggregate) {
            Optional<String> gtin = i.gtin().map(CodeVerdicts::digits).map(CodeVerdicts::gtin14).filter(s -> !s.isEmpty());
            if (gtin.isPresent() && !productGtins.isEmpty() && !productGtins.contains(gtin.get())) {
                return Issue.GTIN_MISMATCH;
            }
            if (gtin.isEmpty() || productGtins.isEmpty()) {
                return Issue.UNVERIFIED;
            }
        }
        // egasi bizmi va holat yaroqlimi — ikkalasi ham aniq boʻlishi shart
        if (owner.isEmpty() || branchTin.isEmpty() || status.isEmpty() || !OK_STATUSES.contains(status.get())) {
            return Issue.UNVERIFIED;
        }
        return Issue.OK;
    }

    /**
     * Kod solishtiriladigan GTIN’lar: mahsulot kartasidagilar; kartada shtrix-kod boʻlmasa — kodning oʻzidagi GTIN (01-maydon).
     * Ikkalasi ham boʻlmasa — boʻsh (GTIN tekshirilmaydi → «tekshirib boʻlmadi»).
     */
    static Set<String> expectedGtins(Set<String> productGtins, String codeGtin) {
        if (!productGtins.isEmpty()) {
            return productGtins;
        }
        String g = gtin14(digits(codeGtin));
        return g.isEmpty() ? Set.of() : Set.of(g);
    }

    /** Faqat raqamlar (STIR/GTIN solishtirish uchun). */
    static String digits(String s) {
        return s == null ? "" : s.replaceAll("[^0-9]", "");
    }

    /** GTIN-13/12/8 → GTIN-14 (oldiga nol); 14 dan uzun — boʻsh (notanish). */
    static String gtin14(String digits) {
        if (digits.length() > 14 || digits.length() < 8) {
            return "";
        }
        return "0".repeat(14 - digits.length()) + digits;
    }

    /** Tashqi holat matni xabarga faqat xavfsiz koʻrinishda tushadi: A–Z, 0–9, «_», 40 belgigacha. */
    static String safeStatus(String status) {
        String s = status == null ? "" : status.replaceAll("[^A-Z0-9_]", "");
        return s.length() > 40 ? s.substring(0, 40) : s;
    }
}
