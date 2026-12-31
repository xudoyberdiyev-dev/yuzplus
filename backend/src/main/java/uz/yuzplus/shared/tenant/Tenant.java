package uz.yuzplus.shared.tenant;

import java.util.regex.Pattern;

/**
 * Kompaniya (SA0): identifikator va uning bazadagi «xonasi» — PostgreSQL sxemasi.
 *
 * <p>1-kompaniya (hozirgi production) — {@code public} sxemasi, joyida qoladi. Keyingilar — {@code c_0002}, {@code c_0003} …
 * Sxema nomi faqat shu shaklda boʻlishi mumkin: u SQL ga matn sifatida qoʻyiladi ({@code SET search_path}), shuning uchun
 * har qanday boshqa qiymat konstruktorda rad etiladi.
 */
public record Tenant(long companyId, String schema) {

    // Birinchi boʻlishi shart: quyidagi DEFAULT/NONE konstruktori shu naqshni ishlatadi (statik ishga tushirish tartibi)
    private static final Pattern SCHEMA = Pattern.compile("public|sa0_none|c_[0-9]{4,9}");

    /** 1-kompaniya: hozirgi maʼlumot ({@code public}). */
    public static final Tenant DEFAULT = new Tenant(1, "public");

    /** Kompaniya aniqlanmagan ulanish: boʻsh (mavjud boʻlmagan) sxema — har qanday jadvalga murojaat xato beradi (fail-closed). */
    public static final Tenant NONE = new Tenant(0, "sa0_none");

    /** Kengaytmalar sxemasi (pg_trgm, SA0-2 P1). Hali yaratilmagan boʻlsa PostgreSQL uni search_path da jim oʻtkazib yuboradi. */
    public static final String EXT_SCHEMA = "ext";

    public Tenant {
        if (schema == null || !SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException("Notoʻgʻri kompaniya sxemasi: " + schema);
        }
        if (companyId < 0) {
            throw new IllegalArgumentException("Notoʻgʻri kompaniya: " + companyId);
        }
    }

    /** {@code c_0002} shaklidagi sxema nomi (2-kompaniyadan boshlab). */
    public static String schemaFor(long companyId) {
        return companyId == 1 ? DEFAULT.schema() : "c_%04d".formatted(companyId);
    }

    /**
     * Ikkinchi qavat (SA0-4, reja 7a-11): kompaniya baza roli — {@code yz_public}, {@code yz_c_0002} …; faqat oʻz sxemasi va
     * {@code ext} ga ruxsat. Boʻsh sxemada ({@link #NONE}) rol yoʻq.
     */
    public String dbRole() {
        return "sa0_none".equals(schema) ? null : "yz_" + schema;
    }

    /** Ulanishga oʻrnatiladigan {@code search_path} qiymati: kompaniya sxemasi + kengaytmalar. */
    public String searchPath() {
        return schema + ", " + EXT_SCHEMA;
    }
}
