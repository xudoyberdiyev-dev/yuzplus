package uz.yuzplus.shared.telegram;

/**
 * V5-5: Telegram tugmasi bosilganda buyurtmani tasdiqlash / rad etish (sotuv moduli amalga oshiradi). Chaqiruv bogʻlangan xodim
 * nomidan, joriy ruxsatlari bilan (SecurityContext) bajariladi — oddiy API bilan bir xil tekshiruvlar (holat, daraja, filial).
 */
public interface TelegramOrderActions {

    /** @param submission tugmadagi yuborilish belgisi ({@link TelegramNotifier#approvalRequest}); joriysiga teng boʻlmasa — {@code telegram.orderChanged} */
    void approve(long orderId, long submission);

    /** @param submission {@link #approve} dagi kabi */
    void reject(long orderId, String reason, long submission);

    /** Buyurtma raqami (natija xabari uchun). */
    String number(long orderId);
}
