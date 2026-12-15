package uz.yuzplus.reporting.prefs;

import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * V1Y-5 K6: hisobotlar sozlamasi — «Sevimlilar» (yulduzcha) va saqlangan filtrlar. Har doim faqat joriy foydalanuvchiniki
 * (employeeId — sessiyadan, soʻrovdan emas); boshqa foydalanuvchi yozuvi koʻrinmaydi va oʻchirilmaydi.
 */
@Service
public class ReportPrefs {

    /** Hisobot kaliti: katalog kaliti («sales») yoki hisobot yoʻli («director/profit-loss»). */
    static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9-]{0,39}(/[a-z][a-z0-9-]{0,39})?$");
    private static final Pattern PARAM = Pattern.compile("^[A-Za-z][A-Za-z0-9_.-]{0,39}$");
    public static final int MAX_FILTERS_PER_REPORT = 20;
    public static final int MAX_FAVORITES = 60;
    public static final int MAX_NAME = 60;
    public static final int MAX_PARAMS = 30;
    public static final int MAX_PARAMS_BYTES = 4096;
    private static final TypeReference<LinkedHashMap<String, String>> PARAMS_TYPE = new TypeReference<>() {};

    @Schema(description = "Saqlangan filtr: hisobot URL soʻrov parametrlari nom bilan")
    public record SavedFilter(long id, String reportKey, String name,
            @Schema(description = "URL soʻrov parametrlari (kalit → qiymat)") Map<String, String> params, OffsetDateTime updatedAt) {}

    public record PrefsView(@Schema(description = "Sevimli hisobotlar kalitlari (qoʻshilgan tartibda)") List<String> favorites,
            List<SavedFilter> filters) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    ReportPrefs(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public PrefsView get(long employeeId) {
        return new PrefsView(favorites(employeeId), jdbc.sql("""
                        SELECT id, report_key, name, params::text AS params, updated_at FROM user_report_filter
                        WHERE employee_id = :e ORDER BY report_key, updated_at DESC, id DESC""")
                .param("e", employeeId)
                .query((rs, n) -> new SavedFilter(rs.getLong("id"), rs.getString("report_key"), rs.getString("name"),
                        params(rs.getString("params")), rs.getObject("updated_at", OffsetDateTime.class)))
                .list());
    }

    /** Yulduzcha: qoʻshish / olib tashlash; javob — yangilangan sevimlilar roʻyxati. */
    @Transactional
    public List<String> setFavorite(long employeeId, String reportKey, boolean favorite) {
        String key = key(reportKey);
        lockOwner(employeeId);
        if (favorite) {
            Integer count = jdbc.sql("SELECT count(*) FROM user_report_favorite WHERE employee_id = :e AND report_key <> :k")
                    .param("e", employeeId).param("k", key).query(Integer.class).single();
            if (count >= MAX_FAVORITES) throw YuzplusException.badRequest("reportPrefs.favoritesLimit", MAX_FAVORITES);
            jdbc.sql("INSERT INTO user_report_favorite (employee_id, report_key) VALUES (:e, :k) ON CONFLICT DO NOTHING")
                    .param("e", employeeId).param("k", key).update();
        } else {
            jdbc.sql("DELETE FROM user_report_favorite WHERE employee_id = :e AND report_key = :k")
                    .param("e", employeeId).param("k", key).update();
        }
        return favorites(employeeId);
    }

    /** Filtrni saqlash: bir hisobotda bir xil nom (katta-kichik harfsiz) — yangilanadi; hisobotga {@value #MAX_FILTERS_PER_REPORT} tagacha. */
    @Transactional
    public SavedFilter saveFilter(long employeeId, String reportKey, String rawName, Map<String, String> rawParams) {
        String key = key(reportKey);
        String name = rawName == null ? "" : rawName.strip().replaceAll("\\s+", " ");
        if (name.isEmpty()) throw YuzplusException.badRequest("reportPrefs.nameEmpty");
        if (name.length() > MAX_NAME) throw YuzplusException.badRequest("reportPrefs.nameTooLong", MAX_NAME);
        Map<String, String> params = rawParams == null ? Map.of() : rawParams;
        if (params.size() > MAX_PARAMS) throw YuzplusException.badRequest("reportPrefs.tooLarge", MAX_PARAMS_BYTES);
        for (var e : params.entrySet()) {
            if (e.getKey() == null || !PARAM.matcher(e.getKey()).matches() || e.getValue() == null) {
                throw YuzplusException.badRequest("reportPrefs.badParams");
            }
        }
        String body = json.writeValueAsString(new LinkedHashMap<>(params));
        if (body.getBytes(StandardCharsets.UTF_8).length > MAX_PARAMS_BYTES) {
            throw YuzplusException.badRequest("reportPrefs.tooLarge", MAX_PARAMS_BYTES);
        }
        lockOwner(employeeId);
        Integer others = jdbc.sql("""
                        SELECT count(*) FROM user_report_filter
                        WHERE employee_id = :e AND report_key = :k AND lower(name) <> lower(:n)""")
                .param("e", employeeId).param("k", key).param("n", name).query(Integer.class).single();
        if (others >= MAX_FILTERS_PER_REPORT) throw YuzplusException.badRequest("reportPrefs.filtersLimit", MAX_FILTERS_PER_REPORT);
        return jdbc.sql("""
                        INSERT INTO user_report_filter (employee_id, report_key, name, params) VALUES (:e, :k, :n, CAST(:p AS jsonb))
                        ON CONFLICT (employee_id, report_key, lower(name))
                        DO UPDATE SET name = EXCLUDED.name, params = EXCLUDED.params, updated_at = now()
                        RETURNING id, report_key, name, params::text AS params, updated_at""")
                .param("e", employeeId).param("k", key).param("n", name).param("p", body)
                .query((rs, n) -> new SavedFilter(rs.getLong("id"), rs.getString("report_key"), rs.getString("name"),
                        params(rs.getString("params")), rs.getObject("updated_at", OffsetDateTime.class)))
                .single();
    }

    /** Faqat oʻz filtri; boshqaniki yoki yoʻq — 404 (borligi ham oshkor qilinmaydi). */
    @Transactional
    public void deleteFilter(long employeeId, long id) {
        int n = jdbc.sql("DELETE FROM user_report_filter WHERE id = :id AND employee_id = :e")
                .param("id", id).param("e", employeeId).update();
        if (n == 0) throw YuzplusException.notFound("reportPrefs.notFound");
    }

    private List<String> favorites(long employeeId) {
        return jdbc.sql("SELECT report_key FROM user_report_favorite WHERE employee_id = :e ORDER BY created_at, report_key")
                .param("e", employeeId).query(String.class).list();
    }

    /** Bir foydalanuvchining parallel soʻrovlari cheklovni chetlab oʻtmasin. */
    private void lockOwner(long employeeId) {
        jdbc.sql("SELECT id FROM employee WHERE id = :e FOR UPDATE").param("e", employeeId).query(Long.class).optional();
    }

    private static String key(String reportKey) {
        if (reportKey == null || !KEY.matcher(reportKey).matches()) throw YuzplusException.badRequest("reportPrefs.badKey");
        return reportKey;
    }

    private Map<String, String> params(String s) {
        return s == null || s.isBlank() ? Map.of() : json.readValue(s, PARAMS_TYPE);
    }
}
