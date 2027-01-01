package uz.yuzplus.shared.telegram;

import java.util.List;

/** V5-5: tasdiq soʻrovi — Telegram bogʻlagan, shu filialda tasdiqlash ruxsati bor xodimlarga (identity moduli amalga oshiradi). */
public interface TelegramNotifier {

    /**
     * @param submission  yuborilish belgisi — har yuborishda boshqa qiymat; tugmada ketadi va bosilganda solishtiriladi
     * @param permissions shulardan biri bor xodimlarga (masalan, approvals.director)
     * @param text        xabar matni (oddiy matn)
     */
    void approvalRequest(long orderId, long branchId, long submission, List<String> permissions, String text);

    /**
     * Tasdiq soʻrovi kuchini yoʻqotdi (qaytarildi / bekor qilindi): shu paytgacha yuborilgan xabarlar tranzaksiya yakunlangach
     * {@code text} bilan tahrirlanadi, tugmalar olib tashlanadi.
     */
    default void approvalClosed(long orderId, String text) {}

    /**
     * CHT-5: bitta xodimga shaxsiy eslatma (chat). Telegram bogʻlanmagan yoki bot sozlanmagan boʻlsa — {@code false}.
     *
     * @param path       dasturdagi manzil («Dasturda ochish» tugmasi), masalan {@code /messages?thread=5}
     * @param taskId     topshiriq boʻlsa — «✓ Bajarildi» tugmasi; aks holda {@code null}
     */
    default boolean personal(long employeeId, String text, String path, Long taskId) {
        return false;
    }

    /** SA4: shaxsiy xabar + havolali tugma (platforma xabarlari, masalan «Toʻlash»); bogʻlanmagan/sozlanmagan — {@code false}. */
    default boolean personalLink(long employeeId, String text, String buttonText, String url) {
        return false;
    }

    /**
     * Q12-3: kassa kunini yopish tasdigʻi — Telegram bogʻlagan, shu filialda {@code cash.closeApprove} ruxsati bor xodimlarga (Direktor,
     * Bosh administrator) inline «✓ Tasdiqlash / ✕ Rad etish» tugmalari bilan (tranzaksiya yakunlangach).
     */
    default void cashCloseRequest(long closeId, long branchId, String text) {}
}
