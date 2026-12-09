package uz.yuzplus.shared.telegram;

/**
 * V5-5: Telegram tugmasi bosilganda buyurtmani tasdiqlash / rad etish (sotuv moduli amalga oshiradi). Chaqiruv bogʻlangan xodim
 * nomidan, joriy ruxsatlari bilan (SecurityContext) bajariladi — oddiy API bilan bir xil tekshiruvlar (holat, daraja, filial).
 */
public interface TelegramOrderActions {

    void approve(long orderId);

    void reject(long orderId, String reason);

    /** Buyurtma raqami (natija xabari uchun). */
    String number(long orderId);
}
