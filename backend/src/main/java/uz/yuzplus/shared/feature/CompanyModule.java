package uz.yuzplus.shared.feature;

import java.util.Arrays;
import java.util.Optional;

/**
 * KS1: kompaniya modullari (koʻp sohalilik). Qiymat — kompaniya sxemasidagi {@code company_feature} jadvalida {@code mod_*} kaliti
 * bilan (V179). Modulni yoqish/oʻchirish — faqat super admin (kompaniya kartasi → «Modullar»). Oʻchirilgan modulning
 * maʼlumoti oʻchmaydi — faqat yashiriladi. Umumiy yadro (ombor, buyurtma, yetkazish, kassa, qarz, hisobotlar) — modul emas, doim bor.
 *
 * <p>{@code available = false} — «tez orada»: hali qurilmagan, yoqib boʻlmaydi.
 */
public enum CompanyModule {

    /** Partiya va yaroqlilik muddati (FEFO, muddat nazorati). */
    BATCH_EXPIRY("mod_batch_expiry", true),
    /** Markirovka (markirovkachi paneli, kodlar). */
    MARKING("mod_marking", true),
    /** Haydovchi ilovasi (Android, oflayn). */
    DRIVER_APP("mod_driver_app", true),
    /** Nazoratdagi tovar · MNN · retsept — faqat farmatsevtika. */
    PHARMA("mod_pharma", true),
    /** Kasr miqdor (kg, litr) — KS5 da quriladi. */
    FRACTIONAL_QTY("mod_fractional_qty", false),
    /** Tara hisobi (ichimliklar) — KS6, haqiqiy mijoz chiqqanda. */
    TARA("mod_tara", false);

    private final String key;
    private final boolean available;

    CompanyModule(String key, boolean available) {
        this.key = key;
        this.available = available;
    }

    public String key() {
        return key;
    }

    public boolean available() {
        return available;
    }

    public static Optional<CompanyModule> byKey(String key) {
        return Arrays.stream(values()).filter(m -> m.key.equals(key)).findFirst();
    }
}
