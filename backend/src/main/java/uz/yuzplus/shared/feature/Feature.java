package uz.yuzplus.shared.feature;

/**
 * Kompaniya kalitlari (SA0-1, reja 2.6). Qiymat — kompaniya sxemasidagi {@code company_feature} jadvali; standart — oʻchiq.
 *
 * <p>Katta foydalanuvchi oʻzgarishlari (menyu, yangi sahifa oqimi) shu kalit ortida chiqadi: kalit oʻchiq boʻlsa eski
 * koʻrinish toʻliq ishlaydi; egasi xodimlarni oʻqitgach Sozlamalarda yoqadi (CLAUDE.md 6a).
 */
public enum Feature {

    /** «Yangi imkoniyatlar» — V2 ning katta oʻzgarishlari. */
    NEW_FEATURES("new_features"),
    /** YAI: «AI yordamchi» — Yordam oynasida dastur boʻyicha savol-javob (faqat «Yangi imkoniyatlar» bilan birga ishlaydi). */
    AI_ASSISTANT("ai_assistant");

    private final String key;

    Feature(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
