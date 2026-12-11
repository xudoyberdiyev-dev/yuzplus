package uz.yuzplus.shared.telegram;

/**
 * CHT-5: Telegram eslatmasidagi «✓ Bajarildi» tugmasi — topshiriqni bajarildi deb belgilash (notification moduli amalga oshiradi).
 * Chaqiruv bogʻlangan xodim nomidan (SecurityContext), oddiy API bilan bir xil tekshiruvlar.
 */
public interface TelegramTaskActions {

    /** Qaytaradi: topshiriq sarlavhasi (natija xabari uchun). */
    String done(long messageId);
}
