package uz.yuzplus.inventory.recall;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.inventory.recall.RecallModels.RecallBatch;
import uz.yuzplus.inventory.recall.RecallModels.RecallCustomer;
import uz.yuzplus.inventory.recall.RecallModels.RecallReservation;
import uz.yuzplus.inventory.recall.RecallModels.RecallStock;
import uz.yuzplus.inventory.recall.RecallModels.RecallTotals;
import uz.yuzplus.inventory.recall.RecallModels.RecallTrace;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/**
 * TK-4/1 — seriya izi (faqat oʻqish): seriya qayerda turibdi, qaysi buyurtmalarga zahiralangan, qaysi mijozlarga ketgan.
 * Seriya = {@code batch.number} (har kirim qatori — alohida partiya; bonus partiya «-B» bilan tugaydi — u ham kiradi).
 * Filial filtri: filial xodimi faqat oʻz filiali qoldigʻi, zahirasi va sotuvlarini koʻradi.
 */
@Service
class Recalls {

    private final JdbcClient jdbc;

    Recalls(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    RecallTrace trace(Actor actor, long productId, String rawSeries) {
        String series = rawSeries == null ? "" : rawSeries.trim();
        if (series.isEmpty()) throw YuzplusException.badRequest("recall.seriesRequired");
        String product = jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", productId).query(String.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Map<String, Object> params = new HashMap<>();
        params.put("p", productId);
        params.put("s", series.toUpperCase(java.util.Locale.ROOT));
        params.put("all", actor.allBranches());
        params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        // boʻsh joylar bilan — matn bloklari chekkadagi boʻsh joyni olib tashlaydi
        String batchFilter = " b.product_id = :p AND (upper(b.number) = :s OR upper(b.number) = :s || '-B') ";

        List<RecallBatch> batches = jdbc.sql("SELECT b.id, b.number, b.expiry_date, b.produced_on, b.bonus FROM batch b WHERE "
                        + batchFilter + " ORDER BY b.expiry_date, b.id")
                .params(params)
                .query((rs, n) -> new RecallBatch(rs.getLong("id"), rs.getString("number"), rs.getDate("expiry_date").toLocalDate(),
                        rs.getDate("produced_on") == null ? null : rs.getDate("produced_on").toLocalDate(), rs.getBoolean("bonus")))
                .list();

        List<RecallStock> stock = jdbc.sql("""
                SELECT w.id AS wid, w.name AS warehouse, z.id AS zid, z.name AS zone, z.type, z.sellable, b.id AS bid, b.number, s.qty,
                       coalesce((SELECT sum(r.qty) FROM stock_reservation r
                                 WHERE r.zone_id = s.zone_id AND r.batch_id = s.batch_id AND r.status = 'ACTIVE'), 0)::int AS reserved
                FROM stock_balance s JOIN batch b ON b.id = s.batch_id JOIN zone z ON z.id = s.zone_id JOIN warehouse w ON w.id = s.warehouse_id
                WHERE s.qty > 0 AND (:all OR s.branch_id = :own) AND""" + batchFilter + """
                 ORDER BY w.name, z.sellable DESC, z.name, b.expiry_date, b.id""")
                .params(params)
                .query((rs, n) -> new RecallStock(rs.getLong("wid"), rs.getString("warehouse"), rs.getLong("zid"), rs.getString("zone"),
                        rs.getString("type"), rs.getBoolean("sellable"), rs.getLong("bid"), rs.getString("number"), rs.getInt("qty"),
                        rs.getInt("reserved")))
                .list();

        List<RecallReservation> reservations = jdbc.sql("""
                SELECT r.doc_type, r.doc_id, r.doc_number, w.name AS warehouse, b.number, sum(r.qty)::int AS qty
                FROM stock_reservation r JOIN batch b ON b.id = r.batch_id JOIN warehouse w ON w.id = r.warehouse_id
                WHERE r.status = 'ACTIVE' AND r.product_id = :p AND (:all OR w.branch_id = :own) AND""" + batchFilter + """
                 GROUP BY r.doc_type, r.doc_id, r.doc_number, w.name, b.number ORDER BY r.doc_number, b.number""")
                .params(params)
                .query((rs, n) -> new RecallReservation(rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        rs.getString("warehouse"), rs.getString("number"), rs.getInt("qty")))
                .list();

        List<RecallCustomer> customers = jdbc.sql("""
                SELECT c.id AS cid, c.name AS customer, c.phone, sa.id AS sid, sa.number, sa.invoice_number, sa.sale_date, b.number AS series,
                       sum(l.qty)::int AS sold,
                       coalesce(sum((SELECT sum(rl.qty) FROM customer_return_line rl JOIN customer_return cr ON cr.id = rl.customer_return_id
                                     WHERE rl.sale_line_id = l.id AND cr.status = 'POSTED')), 0)::int AS returned
                FROM sale_line l JOIN sale sa ON sa.id = l.sale_id JOIN batch b ON b.id = l.batch_id JOIN counterparty c ON c.id = sa.customer_id
                WHERE sa.status = 'POSTED' AND l.product_id = :p AND (:all OR sa.branch_id = :own) AND""" + batchFilter + """
                 GROUP BY c.id, c.name, c.phone, sa.id, sa.number, sa.invoice_number, sa.sale_date, b.number
                ORDER BY sa.sale_date DESC, sa.id DESC, b.number""")
                .params(params)
                .query((rs, n) -> {
                    int sold = rs.getInt("sold");
                    int returned = rs.getInt("returned");
                    return new RecallCustomer(rs.getLong("cid"), rs.getString("customer"), rs.getString("phone"), rs.getLong("sid"),
                            rs.getString("number"), rs.getString("invoice_number"), rs.getDate("sale_date").toLocalDate(),
                            rs.getString("series"), sold, returned, Math.max(0, sold - returned));
                })
                .list();

        int total = stock.stream().mapToInt(RecallStock::qty).sum();
        int sellable = stock.stream().filter(RecallStock::sellable).mapToInt(RecallStock::qty).sum();
        int quarantine = stock.stream().filter(s -> "QUARANTINE".equals(s.zoneType())).mapToInt(RecallStock::qty).sum();
        int sold = customers.stream().mapToInt(RecallCustomer::sold).sum();
        int returned = customers.stream().mapToInt(RecallCustomer::returned).sum();
        int at = customers.stream().mapToInt(RecallCustomer::remaining).sum();
        int buyers = (int) customers.stream().filter(c -> c.remaining() > 0).map(RecallCustomer::customerId).distinct().count();
        return new RecallTrace(productId, product, series, batches, stock, reservations, customers,
                new RecallTotals(total, sellable, quarantine, sold, returned, at, buyers));
    }
}
