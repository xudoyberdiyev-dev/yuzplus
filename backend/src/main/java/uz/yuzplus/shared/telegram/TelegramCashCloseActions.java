package uz.yuzplus.shared.telegram;

/**
 * Q12-3: Telegramdagi «✓ Tasdiqlash / ✕ Rad etish» — kassa kunini yopish (finance moduli amalga oshiradi). Chaqiruv bogʻlangan xodim
 * nomidan (SecurityContext, joriy ruxsatlari bilan), oddiy API bilan bir xil tekshiruvlar.
 */
public interface TelegramCashCloseActions {

    void approve(long closeId);

    void reject(long closeId, String reason);

    /** Natija xabari sarlavhasi, masalan «Kassa 1 · 12.12.2026». */
    String label(long closeId);
}
