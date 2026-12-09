package uz.yuzplus.catalog.product;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * V5-1 (DP2, egasi 09.12.2026): dublikat mahsulot kartalarini birlashtirish. Bitta tranzaksiya: product ga FK bilan bogʻlangan barcha
 * jadvallar (roʻyxat sxemadan — pg_constraint, yangi jadval qoʻshilsa ham qolib ketmaydi) asosiy kartaga koʻchiriladi; kunlik sotuv
 * yigʻmasi qoʻshib birlashtiriladi, joylashuv takrorlanmaydi. Hujjatlar oʻchmaydi; qulf triggerlari faqat shu amalda (V143)
 * oʻtkazib yuboriladi va oʻrniga «faqat product_id» qoʻriqchisi ishlaydi. Qoʻshilgan karta arxivlanadi (merged_into), unga yangi
 * yozuv bogʻlanmaydi (trigger). Parallel sotuv: kartalar FOR UPDATE bilan qulflanadi — FK/trigger FOR KEY SHARE kutadi.
 */
@Service
class ProductMerge {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    public record MergeCard(long id, String code, String name, @Schema(nullable = true) String manufacturer, List<String> barcodes,
            long stock, @Schema(description = "Oxirgi 30 kun sof sotuvi") long monthlySales, long receiptLines, long saleLines,
            boolean active) {}

    public record MergeConflict(String table, String document) {}

    public record MergePreview(MergeCard main, List<MergeCard> merged, @Schema(description = "Natija: qoldiq") long stock,
            @Schema(description = "Natija: oxirgi 30 kun sotuvi") long monthlySales, long receiptLines, long saleLines,
            @Schema(description = "Bitta hujjatda ikkala karta — birlashtirib boʻlmaydi") List<MergeConflict> conflicts) {}

    public record MergeResult(long mainId, List<Long> mergedIds, @Schema(description = "Jadval → koʻchirilgan qatorlar") Map<String, Integer> moved) {}

    private record Fk(String table, String column) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Products products;
    private final Clock clock;

    ProductMerge(JdbcClient jdbc, AuditLog audit, Products products, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.products = products;
        this.clock = clock;
    }

    /** product ga FK bilan bogʻlangan barcha (jadval, ustun) — product.merged_into dan tashqari. */
    List<Fk> references() {
        return jdbc.sql("""
                SELECT c.conrelid::regclass::text AS tbl, a.attname AS col
                FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY (c.conkey)
                WHERE c.contype = 'f' AND c.confrelid = 'product'::regclass AND c.conrelid <> 'product'::regclass
                ORDER BY 1, 2""")
                .query((rs, n) -> new Fk(rs.getString("tbl"), rs.getString("col"))).list();
    }

    private void validate(long mainId, List<Long> dupIds) {
        if (dupIds == null || dupIds.isEmpty() || dupIds.size() > 10 || dupIds.contains(mainId) || dupIds.stream().distinct().count() != dupIds.size()) {
            throw YuzplusException.badRequest("product.mergeInvalid");
        }
    }

    private MergeCard card(long id, LocalDate today) {
        return jdbc.sql("""
                SELECT p.id, p.code, p.name, m.name AS manufacturer, p.active, p.merged_into,
                       (SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = p.id) AS stock,
                       (SELECT coalesce(sum(sold - returned), 0) FROM product_daily_sales WHERE product_id = p.id AND day > :f) AS monthly,
                       (SELECT count(*) FROM receipt_line WHERE product_id = p.id) AS receipts,
                       (SELECT count(*) FROM sale_line WHERE product_id = p.id) AS sales
                FROM product p LEFT JOIN manufacturer m ON m.id = p.manufacturer_id WHERE p.id = :id""")
                .param("id", id).param("f", Date.valueOf(today.minusDays(31)))
                .query((rs, n) -> {
                    if (rs.getObject("merged_into") != null) {
                        throw YuzplusException.conflict("product.alreadyMerged");
                    }
                    return new MergeCard(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("manufacturer"),
                            jdbc.sql("SELECT barcode FROM product_barcode WHERE product_id = :id ORDER BY barcode").param("id", id)
                                    .query(String.class).list(),
                            rs.getLong("stock"), rs.getLong("monthly"), rs.getLong("receipts"), rs.getLong("sales"), rs.getBoolean("active"));
                })
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Bitta hujjatda ikkala karta boʻlsa (UNIQUE: buyurtma qatori, narx oʻzgarishi qatori, inventarizatsiya doirasi) — birlashtirilmaydi. */
    private List<MergeConflict> conflicts(long mainId, List<Long> dupIds) {
        List<MergeConflict> out = new ArrayList<>();
        out.addAll(jdbc.sql("""
                SELECT DISTINCT o.number FROM sales_order_line a JOIN sales_order_line b ON b.order_id = a.order_id
                JOIN sales_order o ON o.id = a.order_id WHERE a.product_id = :m AND b.product_id IN (:d) ORDER BY 1 LIMIT 20""")
                .param("m", mainId).param("d", dupIds).query(String.class).list().stream().map(n -> new MergeConflict("sales_order", n)).toList());
        out.addAll(jdbc.sql("""
                SELECT DISTINCT pc.number FROM price_change_line a JOIN price_change_line b ON b.price_change_id = a.price_change_id
                     AND b.price_type_id = a.price_type_id AND coalesce(b.batch_id, 0) = coalesce(a.batch_id, 0)
                JOIN price_change pc ON pc.id = a.price_change_id WHERE a.product_id = :m AND b.product_id IN (:d) ORDER BY 1 LIMIT 20""")
                .param("m", mainId).param("d", dupIds).query(String.class).list().stream().map(n -> new MergeConflict("price_change", n)).toList());
        out.addAll(jdbc.sql("""
                SELECT DISTINCT ic.number FROM inventory_count_product a JOIN inventory_count_product b ON b.count_id = a.count_id
                JOIN inventory_count ic ON ic.id = a.count_id WHERE a.product_id = :m AND b.product_id IN (:d) ORDER BY 1 LIMIT 20""")
                .param("m", mainId).param("d", dupIds).query(String.class).list().stream().map(n -> new MergeConflict("inventory_count", n)).toList());
        return out;
    }

    @Transactional(readOnly = true)
    MergePreview preview(long mainId, List<Long> dupIds) {
        validate(mainId, dupIds);
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        MergeCard main = card(mainId, today);
        List<MergeCard> merged = dupIds.stream().map(id -> card(id, today)).toList();
        long stock = main.stock();
        long monthly = main.monthlySales();
        long receipts = main.receiptLines();
        long sales = main.saleLines();
        for (MergeCard c : merged) {
            stock += c.stock();
            monthly += c.monthlySales();
            receipts += c.receiptLines();
            sales += c.saleLines();
        }
        return new MergePreview(main, merged, stock, monthly, receipts, sales, conflicts(mainId, dupIds));
    }

    @Transactional
    MergeResult merge(long mainId, List<Long> dupIds) {
        validate(mainId, dupIds);
        List<Long> all = new ArrayList<>(dupIds);
        all.add(mainId);
        // Qulf — id tartibida (deadlock boʻlmasin); FOR UPDATE yangi FK/trigger FOR KEY SHARE larini ham kutdiradi
        List<Long> locked = jdbc.sql("SELECT id FROM product WHERE id IN (:ids) AND merged_into IS NULL ORDER BY id FOR UPDATE")
                .param("ids", all).query(Long.class).list();
        if (locked.size() != all.size()) {
            boolean exists = jdbc.sql("SELECT count(*) FROM product WHERE id IN (:ids)").param("ids", all).query(Long.class).single() == all.size();
            throw exists ? YuzplusException.conflict("product.alreadyMerged") : YuzplusException.notFound("error.notFound");
        }
        if (!conflicts(mainId, dupIds).isEmpty()) {
            throw YuzplusException.conflict("product.mergeConflict");
        }
        jdbc.sql("SELECT set_config('yuzplus.product_merge', 'on', true)").query(String.class).single();
        Map<String, Integer> moved = new LinkedHashMap<>();
        // Kunlik sotuv yigʻmasi: (mahsulot, filial, kun) boʻyicha qoʻshiladi
        int pds = jdbc.sql("""
                WITH d AS (DELETE FROM product_daily_sales WHERE product_id IN (:d) RETURNING branch_id, day, sold, returned, closing_stock)
                INSERT INTO product_daily_sales (product_id, branch_id, day, sold, returned, closing_stock)
                SELECT :m, branch_id, day, sum(sold), sum(returned),
                       CASE WHEN count(closing_stock) = 0 THEN NULL ELSE sum(coalesce(closing_stock, 0)) END FROM d GROUP BY branch_id, day
                ON CONFLICT (product_id, branch_id, day) DO UPDATE SET sold = product_daily_sales.sold + EXCLUDED.sold,
                    returned = product_daily_sales.returned + EXCLUDED.returned,
                    closing_stock = CASE WHEN product_daily_sales.closing_stock IS NULL AND EXCLUDED.closing_stock IS NULL THEN NULL
                                         ELSE coalesce(product_daily_sales.closing_stock, 0) + coalesce(EXCLUDED.closing_stock, 0) END""")
                .param("m", mainId).param("d", dupIds).update();
        moved.put("product_daily_sales", pds);
        // Joylashuv: asosiy kartada shu omborda boʻlsa — dublikatniki tashlanadi
        jdbc.sql("""
                DELETE FROM product_location l WHERE l.product_id IN (:d)
                  AND EXISTS (SELECT 1 FROM product_location x WHERE x.product_id = :m AND x.warehouse_id = l.warehouse_id)""")
                .param("m", mainId).param("d", dupIds).update();
        jdbc.sql("""
                DELETE FROM product_location l WHERE l.product_id IN (:d)
                  AND EXISTS (SELECT 1 FROM product_location x WHERE x.product_id IN (:d) AND x.warehouse_id = l.warehouse_id
                              AND x.product_id < l.product_id)""")
                .param("d", dupIds).update();
        for (Fk fk : references()) {
            if (fk.table().equals("product_daily_sales")) {
                continue;
            }
            int n = jdbc.sql("UPDATE " + ident(fk.table()) + " SET " + ident(fk.column()) + " = :m WHERE " + ident(fk.column()) + " IN (:d)")
                    .param("m", mainId).param("d", dupIds).update();
            if (n > 0) {
                moved.merge(fk.table(), n, Integer::sum);
            }
        }
        jdbc.sql("SELECT set_config('yuzplus.product_merge', 'off', true)").query(String.class).single();
        jdbc.sql("""
                UPDATE product SET active = false, merged_into = :m, merged_at = now(), updated_at = now(), version = version + 1
                WHERE id IN (:d)""")
                .param("m", mainId).param("d", dupIds).update();
        products.refreshSearchText(mainId);
        audit.record(AuditEntry.of("product.merge", "product", mainId).change(null,
                Map.of("merged", dupIds, "moved", moved)));
        for (long d : dupIds) {
            audit.record(AuditEntry.of("product.mergedInto", "product", d).change(null, Map.of("mergedInto", mainId)));
        }
        return new MergeResult(mainId, List.copyOf(dupIds), moved);
    }

    private static String ident(String name) {
        if (!name.matches("[a-z_][a-z0-9_]*")) {
            throw new IllegalStateException("Kutilmagan jadval/ustun nomi: " + name);
        }
        return name;
    }
}
