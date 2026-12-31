package uz.yuzplus.inventory.marking;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.gs1.Gs1Code;
import uz.yuzplus.shared.security.Actor;

/**
 * MK2: inventarizatsiya kod boʻyicha. «Sanoq» holatida komissiya qadoqlarni skanerlaydi; har kod reyestr bilan solishtiriladi:
 * MATCH — shu omborda «Omborda»/«Zaxirada»; FOREIGN — reyestrda, lekin boshqa ombor/filial yoki holati boshqa (chiqib ketgan,
 * qaytgan; boshqa filial kodi — dorisiz, oʻsha filial maʼlumoti koʻrsatilmaydi);
 * UNKNOWN — reyestrda yoʻq (kodsiz qoldiq yoki kirimga kiritilmagan kod). Kutilgan kodlar — inventarizatsiya qatorlaridagi dorilarning
 * shu ombor kirimlaridan «Omborda»/«Zaxirada» kodlari; skanerlanmaganlari — «Topilmadi». Faqat solishtiruv: qoldiq, sanoq miqdori
 * va reyestr holati oʻzgarmaydi (farq sanoq miqdori orqali tasdiqlanadi).
 */
@Service
class CountMarkingCodes {

    /** Roʻyxatlarda eng koʻp kod. */
    static final int LIST_LIMIT = 200;

    enum Result { MATCH, FOREIGN, UNKNOWN }

    private final JdbcClient jdbc;
    private final AuditLog audit;

    CountMarkingCodes(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    record CountHead(long id, String number, long branchId, long warehouseId, String status, boolean blind) {}

    private Optional<CountHead> head(Actor actor, long countId, boolean lock) {
        // Filial ruxsati qulfdan OLDIN: begona filial hujjati qatoriga FOR UPDATE qoʻyilmaydi
        boolean allowed = jdbc.sql("SELECT branch_id FROM inventory_count WHERE id = :id").param("id", countId).query(Long.class).optional()
                .filter(actor::canAccessBranch).isPresent();
        if (!allowed) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT id, number, branch_id, warehouse_id, status, blind FROM inventory_count WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", countId)
                .query((rs, n) -> new CountHead(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("warehouse_id"),
                        rs.getString("status"), rs.getBoolean("blind")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()));
    }

    record CountCodeScanned(long id, String code, @Schema(nullable = true) String productName, Result result) {}

    /**
     * Bitta kod (skaner): faqat «Sanoq» holatida; GS1 dona kodi (quti SSCC — MK3); shu inventarizatsiyada takror — 409. Hujjat qatori
     * qulflanadi: parallel skanerlashda bitta kod bir marta yoziladi.
     */
    @Transactional
    CountCodeScanned scan(Actor actor, long countId, String raw) {
        CountHead h = head(actor, countId, true).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!"COUNTING".equals(h.status())) {
            throw YuzplusException.conflict("inventory.wrongStatus", h.status());
        }
        Gs1Code code = switch (Gs1Code.parse(raw)) {
            case Gs1Code.Ok ok -> ok.code();
            case Gs1Code.Error e -> throw YuzplusException.badRequest(e.key());
        };
        if (code.kind() == Gs1Code.Kind.AGGREGATE) {
            throw YuzplusException.badRequest("markingCodes.aggregate");
        }
        if (code.serial().length() > 64) {
            throw YuzplusException.badRequest("marking.format");
        }
        boolean twice = jdbc.sql("SELECT EXISTS (SELECT 1 FROM inventory_count_code WHERE count_id = :c AND gtin = :g AND serial = :s)")
                .param("c", countId).param("g", code.gtin()).param("s", code.serial()).query(Boolean.class).single();
        if (twice) {
            throw YuzplusException.conflict("inventory.codeTwice");
        }
        record Reg(long id, long productId, long branchId, Long warehouseId, String status) {}
        Optional<Reg> reg = jdbc.sql("""
                SELECT m.id, m.product_id, m.branch_id, r.warehouse_id, m.status FROM marking_code m LEFT JOIN receipt r ON r.id = m.receipt_id
                WHERE m.gtin = :g AND m.serial = :s AND m.status <> 'VOID'""")
                .param("g", code.gtin()).param("s", code.serial())
                .query((rs, n) -> new Reg(rs.getLong("id"), rs.getLong("product_id"), rs.getLong("branch_id"),
                        rs.getObject("warehouse_id", Long.class), rs.getString("status")))
                .optional();
        Result result;
        Long productId = null;
        Long codeId = null;
        if (reg.isPresent() && reg.get().branchId() != h.branchId()) {
            // Boshqa filial reyestri — faqat «boshqa joyniki»; uning maʼlumoti (dori, kod yozuvi) shu hujjatga olinmaydi
            result = Result.FOREIGN;
        } else if (reg.isPresent()) {
            Reg r = reg.get();
            codeId = r.id();
            productId = r.productId();
            // Shu filialning boshqa omboridagi kod — kutilganlar qatorida yoʻq, shuning uchun MATCH emas
            boolean here = Long.valueOf(h.warehouseId()).equals(r.warehouseId())
                    && ("IN_STOCK".equals(r.status()) || "RESERVED".equals(r.status()));
            result = here ? Result.MATCH : Result.FOREIGN;
        } else {
            result = Result.UNKNOWN;
            productId = jdbc.sql("""
                    SELECT p.id FROM product_barcode pb JOIN product p ON p.id = pb.product_id
                    WHERE lpad(pb.barcode, 14, '0') = :g AND p.merged_into IS NULL ORDER BY p.active DESC, p.id LIMIT 1""")
                    .param("g", code.gtin()).query(Long.class).optional().orElse(null);
        }
        String human = code.humanReadable();
        long id = jdbc.sql("""
                INSERT INTO inventory_count_code (count_id, gtin, serial, raw, product_id, code_id, result, scanned_by)
                VALUES (:c, :g, :s, :raw, :p, :code, :r, :by) RETURNING id""")
                .param("c", countId).param("g", code.gtin()).param("s", code.serial())
                .param("raw", human.length() > 300 ? human.substring(0, 300) : human).param("p", productId).param("code", codeId)
                .param("r", result.name()).param("by", actor.employeeId())
                .query(Long.class).single();
        audit.record(AuditEntry.of("inventory.codeScan", "inventory_count", countId).change(null, Map.of("code", human, "result", result.name())));
        String name = productId == null ? null
                : jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", productId).query(String.class).single();
        return new CountCodeScanned(id, human, name, result);
    }

    /** Dori boʻyicha: kutilgan (shu ombor kirimlaridan «Omborda»/«Zaxirada»), topildi, topilmadi, reyestrda yoʻq, boshqa joyniki. */
    record CountCodeProduct(long productId, String productName,
            @Schema(nullable = true, description = "Koʻr sanoqda (Sanoq, inventory.openCount yoʻq) — boʻsh") Long expected,
            @Schema(nullable = true, description = "Koʻr sanoqda — boʻsh") Long found,
            @Schema(nullable = true, description = "Koʻr sanoqda — boʻsh") Long missing, long unknown, long foreign) {}

    record CountCodeItem(long id, String code, @Schema(nullable = true) String productName,
            @Schema(nullable = true, description = "Skanerlangan kod natijasi; topilmagan kodda — boʻsh") Result result,
            @Schema(nullable = true) Instant scannedAt) {}

    record CountCodes(
            List<CountCodeProduct> products,
            @Schema(description = "Oxirgi skanerlangan kodlar (eng koʻpi 200)") List<CountCodeItem> scanned,
            @Schema(description = "Kutilgan, lekin skanerlanmagan kodlar (eng koʻpi 200)") List<CountCodeItem> missing,
            long scannedTotal, @Schema(nullable = true, description = "Koʻr sanoqda — boʻsh") Long missingTotal) {}

    private static final String EXPECTED = """
            SELECT m.id, m.product_id, m.raw FROM marking_code m JOIN receipt r ON r.id = m.receipt_id
            WHERE r.warehouse_id = :w AND m.branch_id = :b AND m.status IN ('IN_STOCK', 'RESERVED')
              AND m.product_id IN (SELECT product_id FROM inventory_count_line WHERE count_id = :c)""";

    @Transactional(readOnly = true)
    CountCodes view(Actor actor, long countId, boolean canSeeBook) {
        CountHead h = head(actor, countId, false).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        // Koʻr sanoq (inventarizatsiya hujjati va PDF bilan bir xil): kutilgan va topilmagan kodlar — hisob qoldigʻining oʻzi
        boolean hideBook = h.blind() && "COUNTING".equals(h.status()) && !canSeeBook;
        List<CountCodeProduct> products = jdbc.sql("""
                WITH exp AS (""" + EXPECTED + """
                     ),
                     sc AS (SELECT * FROM inventory_count_code WHERE count_id = :c),
                     keys AS (SELECT product_id FROM exp UNION SELECT product_id FROM sc WHERE product_id IS NOT NULL)
                SELECT p.id, p.name,
                       (SELECT count(*) FROM exp e WHERE e.product_id = k.product_id) AS expected,
                       (SELECT count(*) FROM exp e WHERE e.product_id = k.product_id
                            AND EXISTS (SELECT 1 FROM sc WHERE sc.code_id = e.id)) AS found,
                       (SELECT count(*) FROM sc WHERE sc.product_id = k.product_id AND sc.result = 'UNKNOWN') AS unknown,
                       (SELECT count(*) FROM sc WHERE sc.product_id = k.product_id AND sc.result = 'FOREIGN') AS foreign_
                FROM keys k JOIN product p ON p.id = k.product_id ORDER BY p.name, p.id""")
                .param("w", h.warehouseId()).param("b", h.branchId()).param("c", countId)
                .query((rs, n) -> new CountCodeProduct(rs.getLong("id"), rs.getString("name"), rs.getLong("expected"), rs.getLong("found"),
                        rs.getLong("expected") - rs.getLong("found"), rs.getLong("unknown"), rs.getLong("foreign_")))
                .list();
        List<CountCodeItem> scanned = jdbc.sql("""
                SELECT c.id, c.raw, p.name, c.result, c.scanned_at FROM inventory_count_code c LEFT JOIN product p ON p.id = c.product_id
                WHERE c.count_id = :c ORDER BY c.id DESC LIMIT :lim""")
                .param("c", countId).param("lim", LIST_LIMIT)
                .query((rs, n) -> new CountCodeItem(rs.getLong("id"), rs.getString("raw"), rs.getString("name"), Result.valueOf(rs.getString("result")),
                        rs.getTimestamp("scanned_at").toInstant()))
                .list();
        String missingSql = "WITH exp AS (" + EXPECTED + ") SELECT e.id, e.raw, p.name FROM exp e JOIN product p ON p.id = e.product_id "
                + "WHERE NOT EXISTS (SELECT 1 FROM inventory_count_code sc WHERE sc.count_id = :c AND sc.code_id = e.id)";
        List<CountCodeItem> missing = jdbc.sql(missingSql + " ORDER BY p.name, e.id LIMIT :lim")
                .param("w", h.warehouseId()).param("b", h.branchId()).param("c", countId).param("lim", LIST_LIMIT)
                .query((rs, n) -> new CountCodeItem(rs.getLong("id"), rs.getString("raw"), rs.getString("name"), null, null))
                .list();
        long scannedTotal = jdbc.sql("SELECT count(*) FROM inventory_count_code WHERE count_id = :c").param("c", countId).query(Long.class).single();
        if (hideBook) {
            List<CountCodeProduct> blind = products.stream().filter(p -> p.found() + p.unknown() + p.foreign() > 0)
                    .map(p -> new CountCodeProduct(p.productId(), p.productName(), null, null, null, p.unknown(), p.foreign())).toList();
            return new CountCodes(blind, scanned, List.of(), scannedTotal, null);
        }
        long missingTotal = products.stream().mapToLong(CountCodeProduct::missing).sum();
        return new CountCodes(products, scanned, missing, scannedTotal, missingTotal);
    }
}
