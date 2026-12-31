package uz.yuzplus.shared.feature;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import uz.yuzplus.shared.error.YuzplusException;

/** Kompaniya kalitlarini oʻqish (barcha modullar uchun). Yozish — Sozlamalar → «Yangi imkoniyatlar» (identity). */
@Service
public class Features {

    private final JdbcClient jdbc;

    public Features(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isOn(Feature f) {
        return jdbc.sql("SELECT enabled FROM company_feature WHERE key = :k").param("k", f.key()).query(Boolean.class).optional()
                .orElse(false);
    }

    /** Kalit oʻchiq boʻlsa — ruxsat xatosi (kalit ortidagi API ishlamaydi). */
    public void require(Feature f) {
        if (!isOn(f)) {
            throw YuzplusException.forbidden("feature.off");
        }
    }

    /** KS1: modul yoqilganmi (yozuv yoʻq boʻlsa — oʻchiq). */
    public boolean isOn(CompanyModule m) {
        return jdbc.sql("SELECT enabled FROM company_feature WHERE key = :k").param("k", m.key()).query(Boolean.class).optional()
                .orElse(false);
    }

    /** KS1: modul oʻchiq boʻlsa — ruxsat xatosi (modul API’si ishlamaydi, maʼlumot oʻchmaydi). */
    public void require(CompanyModule m) {
        if (!isOn(m)) {
            throw YuzplusException.forbidden("module.off");
        }
    }

    /** KS1: yoqilgan modullar ({@code /api/auth/me} → {@code modules} → frontend {@code useModule()}); faqat maʼlum kalitlar. */
    public List<String> enabledModules() {
        Set<String> known = Arrays.stream(CompanyModule.values()).map(CompanyModule::key).collect(Collectors.toSet());
        return jdbc.sql("SELECT key FROM company_feature WHERE enabled ORDER BY key").query(String.class).list().stream()
                .filter(known::contains).toList();
    }

    /** KS3: atamalar. */
    public static final List<String> TERMS = List.of("dori", "tovar", "mahsulot");

    /**
     * KS3: kompaniya atamasi ({@code /api/auth/me} → {@code term}): oʻrnatilgan boʻlsa — shu, aks holda farmatsevtika moduli yoqiq
     * boʻlsa «dori», oʻchiq boʻlsa «tovar».
     */
    public String term() {
        String set = jdbc.sql("SELECT term FROM company").query(String.class).optional().orElse(null);
        return set != null ? set : isOn(CompanyModule.PHARMA) ? "dori" : "tovar";
    }

    /** Yoqilgan kalitlar ({@code /api/auth/me} → frontend {@code useFeature()}); faqat maʼlum kalitlar. */
    public List<String> enabledKeys() {
        Set<String> known = Arrays.stream(Feature.values()).map(Feature::key).collect(Collectors.toSet());
        return jdbc.sql("SELECT key FROM company_feature WHERE enabled ORDER BY key").query(String.class).list().stream()
                .filter(known::contains).toList();
    }
}
