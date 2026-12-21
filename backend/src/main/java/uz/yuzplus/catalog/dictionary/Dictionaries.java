package uz.yuzplus.catalog.dictionary;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.catalog.product.Products;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Features;

/** Oddiy ma'lumotnomalar: ro'yxat, qo'shish, tahrirlash, nofaol qilish (o'chirilmaydi). */
@Service
class Dictionaries {

    record Entry(long id, String name, @Schema(nullable = true) String shortName,
            @Schema(nullable = true, description = "Faqat birlik — soliq klassifikatori kodi (hisob-faktura)") String code, boolean active,
            @Schema(description = "KS5: faqat birlik — kasr xonalari soni (0 — butun, 3 — kg/l). Boshqa turlarda 0") int scale) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Products products;
    private final Features features;

    Dictionaries(JdbcClient jdbc, AuditLog audit, Products products, Features features) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.products = products;
        this.features = features;
    }

    @Transactional(readOnly = true)
    List<Entry> list(DictionaryKind kind) {
        return jdbc.sql("SELECT id, name, short_name, " + codeCol(kind) + " AS code, active, " + scaleCol(kind) + " AS scale FROM "
                        + kind.table() + " ORDER BY active DESC, lower(name)")
                .query(Entry.class)
                .list();
    }

    @Transactional
    Entry create(DictionaryKind kind, String name, String shortName, String code, Integer scale) {
        String sn = normalizeShort(kind, shortName);
        String c = normalizeCode(kind, code);
        int sc = normalizeScale(kind, scale == null ? 0 : scale);
        ensureUnique(kind, name, 0L);
        long id = jdbc.sql("INSERT INTO " + kind.table() + " (name, short_name) VALUES (:n, :s) RETURNING id")
                .param("n", name.strip())
                .param("s", sn)
                .query(Long.class)
                .single();
        writeCode(kind, id, c);
        writeScale(kind, id, sc);
        audit.record(AuditEntry.of(kind.table() + ".create", kind.table(), id).change(null, snapshot(name.strip(), sn, c, sc)));
        return find(kind, id);
    }

    @Transactional
    Entry update(DictionaryKind kind, long id, String name, String shortName, String code, Integer scale) {
        Entry before = lock(kind, id);
        String sn = normalizeShort(kind, shortName);
        String c = normalizeCode(kind, code);
        // KS5: scale yuborilmasa — oʻzgarmaydi; yuborilsa va oʻzgarsa — modul + birlik hali mahsulotda ishlatilmagan boʻlishi shart
        int sc = scale == null || kind != DictionaryKind.UNIT ? before.scale() : scale;
        if (sc != before.scale()) {
            normalizeScale(kind, sc);
            if (unitUsed(id)) {
                throw YuzplusException.conflict("dictionary.unitScaleUsed");
            }
        }
        ensureUnique(kind, name, id);
        jdbc.sql("UPDATE " + kind.table() + " SET name = :n, short_name = :s, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("n", name.strip())
                .param("s", sn)
                .param("id", id)
                .update();
        writeCode(kind, id, c);
        writeScale(kind, id, sc);
        audit.record(AuditEntry.of(kind.table() + ".update", kind.table(), id)
                .change(snapshot(before.name(), before.shortName(), before.code(), before.scale()), snapshot(name.strip(), sn, c, sc)));
        if (kind == DictionaryKind.MANUFACTURER) {
            products.refreshByManufacturer(id);
        }
        return find(kind, id);
    }

    @Transactional
    Entry setActive(DictionaryKind kind, long id, boolean active) {
        Entry before = lock(kind, id);
        if (before.active() == active) {
            return before;
        }
        jdbc.sql("UPDATE " + kind.table() + " SET active = :a, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("a", active)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of(kind.table() + (active ? ".activate" : ".deactivate"), kind.table(), id)
                .change(Map.of("active", before.active()), Map.of("active", active)));
        return find(kind, id);
    }

    private Entry find(DictionaryKind kind, long id) {
        return jdbc.sql("SELECT id, name, short_name, " + codeCol(kind) + " AS code, active, " + scaleCol(kind) + " AS scale FROM "
                        + kind.table() + " WHERE id = :id")
                .param("id", id)
                .query(Entry.class)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private Entry lock(DictionaryKind kind, long id) {
        jdbc.sql("SELECT id FROM " + kind.table() + " WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        return find(kind, id);
    }

    private void ensureUnique(DictionaryKind kind, String name, long exceptId) {
        boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM " + kind.table() + " WHERE lower(name) = lower(:n) AND id <> :id)")
                .param("n", name.strip())
                .param("id", exceptId)
                .query(Boolean.class)
                .single();
        if (taken) {
            throw YuzplusException.conflict("dictionary.duplicate", name.strip());
        }
    }

    private static String normalizeShort(DictionaryKind kind, String shortName) {
        if (!kind.shortNameUsed() || shortName == null || shortName.isBlank()) {
            return null;
        }
        String s = shortName.strip();
        if (kind == DictionaryKind.COUNTRY) {
            s = s.toUpperCase(Locale.ROOT);
            if (!s.matches("^[A-Z]{2}$")) {
                throw YuzplusException.badRequest("dictionary.countryCode");
            }
        }
        return s;
    }

    private static Map<String, Object> snapshot(String name, String shortName, String code, int scale) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("shortName", shortName);
        if (code != null) {
            m.put("code", code);
        }
        if (scale != 0) {
            m.put("scale", scale);
        }
        return m;
    }

    /** KS5: aniqlik ustuni faqat birlikda (V181); boshqa jadvallarda — 0. */
    private static String scaleCol(DictionaryKind kind) {
        return kind == DictionaryKind.UNIT ? "scale" : "CAST(0 AS SMALLINT)";
    }

    /** KS5: 0..3; noldan katta — faqat «Kasr miqdor» moduli yoqiq boʻlsa. Boshqa turlarda har doim 0. */
    private int normalizeScale(DictionaryKind kind, int scale) {
        if (kind != DictionaryKind.UNIT) {
            return 0;
        }
        if (scale < 0 || scale > 3) {
            throw YuzplusException.badRequest("dictionary.unitScale");
        }
        if (scale > 0 && !features.isOn(CompanyModule.FRACTIONAL_QTY)) {
            throw YuzplusException.conflict("dictionary.unitScaleModule");
        }
        return scale;
    }

    private boolean unitUsed(long unitId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM product WHERE unit_id = :id)").param("id", unitId).query(Boolean.class).single();
    }

    private void writeScale(DictionaryKind kind, long id, int scale) {
        if (kind == DictionaryKind.UNIT) {
            jdbc.sql("UPDATE unit SET scale = :s WHERE id = :id AND scale <> :s").param("s", scale).param("id", id).update();
        }
    }

    /** Kod ustuni faqat birlikda (V91); boshqa jadvallarda — NULL. */
    private static String codeCol(DictionaryKind kind) {
        return kind == DictionaryKind.UNIT ? "code" : "CAST(NULL AS VARCHAR)";
    }

    private static String normalizeCode(DictionaryKind kind, String code) {
        if (kind != DictionaryKind.UNIT || code == null || code.isBlank()) {
            return null;
        }
        String c = code.strip();
        if (!c.matches("^[0-9]{1,10}$")) {
            throw YuzplusException.badRequest("dictionary.unitCode");
        }
        return c;
    }

    private void writeCode(DictionaryKind kind, long id, String code) {
        if (kind == DictionaryKind.UNIT) {
            jdbc.sql("UPDATE unit SET code = :c WHERE id = :id").param("c", code).param("id", id).update();
        }
    }
}
