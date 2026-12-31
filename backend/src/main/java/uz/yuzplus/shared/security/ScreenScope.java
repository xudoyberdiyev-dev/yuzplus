package uz.yuzplus.shared.security;

import java.io.Serializable;
import java.util.Set;

/**
 * TVM: televizor ekrani («ekran kaliti» bilan kirgan) — xodim emas, faqat koʻrish. Faqat {@code /api/screen/**} ga kiradi;
 * boshqa hech bir API'da ruxsati yoʻq (ruxsat kalitlari — faqat {@link #WAREHOUSE} yoki {@link #MANAGER}).
 *
 * @param keyId    ekran kaliti
 * @param kind     {@code WAREHOUSE} (ombor) yoki {@code MANAGER} (rahbar)
 * @param branchId filial; {@code null} — butun kompaniya
 * @param creatorPermissions kalitni yaratgan xodimning hozirgi ruxsatlari (rahbar ekranidagi «Tasdigʻingizni kutmoqda» shu ruxsatlar
 *                           boʻyicha sanaladi); ekranning oʻz ruxsati emas
 */
public record ScreenScope(long keyId, String kind, Long branchId, String name, Set<String> creatorPermissions) implements Serializable {

    public ScreenScope {
        creatorPermissions = creatorPermissions == null ? Set.of() : Set.copyOf(creatorPermissions);
    }

    /** Ombor ekrani ruxsati (rol ruxsatlari jadvalida yoʻq — xodimga berilmaydi). */
    public static final String WAREHOUSE = "SCREEN_WAREHOUSE";
    /** Rahbar ekrani ruxsati. */
    public static final String MANAGER = "SCREEN_MANAGER";

    public String authority() {
        return "MANAGER".equals(kind) ? MANAGER : WAREHOUSE;
    }

    /** Hisobot manbalari uchun doira: filial yoki butun kompaniya (xodim emas — {@code employeeId = 0}). */
    public Actor scope() {
        return new Actor(0L, branchId, branchId == null);
    }
}
