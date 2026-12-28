package uz.yuzplus.inventory.recall;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.inventory.BatchKeys;
import uz.yuzplus.inventory.BatchRecalled;
import uz.yuzplus.inventory.recall.RecallModels.RecallBatch;
import uz.yuzplus.inventory.recall.RecallModels.RecallCreateRequest;
import uz.yuzplus.inventory.recall.RecallModels.RecallDetail;
import uz.yuzplus.inventory.recall.RecallModels.RecallOutflow;
import uz.yuzplus.inventory.recall.RecallModels.RecallReport;
import uz.yuzplus.inventory.recall.RecallModels.RecallReleased;
import uz.yuzplus.inventory.recall.RecallModels.RecallSummary;
import uz.yuzplus.inventory.recall.RecallModels.RecallTransferRef;
import uz.yuzplus.inventory.recall.RecallModels.RecallCustomer;
import uz.yuzplus.inventory.recall.RecallModels.RecallReservation;
import uz.yuzplus.inventory.recall.RecallModels.RecallStock;
import uz.yuzplus.inventory.recall.RecallModels.RecallTotals;
import uz.yuzplus.inventory.recall.RecallModels.RecallTrace;
import uz.yuzplus.inventory.transfer.ZoneTransfers;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;

/**
 * TK-4/1 — seriya izi (faqat oʻqish): seriya qayerda turibdi, qaysi buyurtmalarga zahiralangan, qaysi mijozlarga ketgan.
 * Seriya = {@code batch.number} (har kirim qatori — alohida partiya; bonus partiya «-B» bilan tugaydi — u ham kiradi).
 * Filial filtri: filial xodimi faqat oʻz filiali qoldigʻi, zahirasi va sotuvlarini koʻradi.
 */
@Service
class Recalls {

    /** Bir mahsulotga rekolkatsiyalar navbati; kalit kompaniya sxemasi bilan (V162) — boshqa kompaniya kutmaydi. */
    static final String RECALL_LOCK_KEY = "hashtextextended('batch_recall:' || :p, 0) # yuzplus_lock_salt()";

    private final JdbcClient jdbc;
    private final ZoneTransfers zoneTransfers;
    private final DocumentSequenceService numbers;
    private final Notifications notifications;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;

    Recalls(JdbcClient jdbc, ZoneTransfers zoneTransfers, DocumentSequenceService numbers, Notifications notifications, AuditLog audit,
            ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.zoneTransfers = zoneTransfers;
        this.numbers = numbers;
        this.notifications = notifications;
        this.audit = audit;
        this.events = events;
    }

    @Transactional(readOnly = true)
    RecallTrace trace(Actor actor, long productId, String rawSeries) {
        String series = rawSeries == null ? "" : rawSeries.trim();
        if (series.isEmpty()) throw YuzplusException.badRequest("recall.seriesRequired");
        String product = jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", productId).query(String.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Map<String, Object> params = new HashMap<>();
        params.put("p", productId);
        // Solishtirish — kalit bilan (BatchKeys): xatdagi «АВ 123» (kirill, boʻsh joy) BQ / kirimdagi «AB123» partiyasini topadi
        params.put("s", BatchKeys.key(series));
        params.put("all", actor.allBranches());
        params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        // boʻsh joylar bilan — matn bloklari chekkadagi boʻsh joyni olib tashlaydi
        String batchFilter = " b.product_id = :p AND b.number_key IN (:s, :s || '-B') ";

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
                       , coalesce(sum((SELECT sum(rl.qty) FROM customer_return_line rl JOIN customer_return cr ON cr.id = rl.customer_return_id
                                     WHERE rl.sale_line_id = l.id AND cr.status = 'PENDING')), 0)::int AS pending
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
                            rs.getString("series"), sold, returned, Math.max(0, sold - returned), rs.getInt("pending"));
                })
                .list();

        int total = stock.stream().mapToInt(RecallStock::qty).sum();
        int sellable = stock.stream().filter(RecallStock::sellable).mapToInt(RecallStock::qty).sum();
        int quarantine = stock.stream().filter(s -> "QUARANTINE".equals(s.zoneType())).mapToInt(RecallStock::qty).sum();
        int sold = customers.stream().mapToInt(RecallCustomer::sold).sum();
        int returned = customers.stream().mapToInt(RecallCustomer::returned).sum();
        int at = customers.stream().mapToInt(RecallCustomer::remaining).sum();
        int buyers = (int) customers.stream().filter(c -> c.remaining() > 0).map(RecallCustomer::customerId).distinct().count();
        RecallSummary active = summaries(" r.status = 'ACTIVE' AND r.product_id = :p AND r.series_key = :s ", params).stream()
                .findFirst().orElse(null);
        return new RecallTrace(productId, product, series, batches, stock, reservations, customers,
                new RecallTotals(total, sellable, quarantine, sold, returned, at, buyers), active);
    }

    // ===== TK-4/2 — rekolkatsiya hujjati (RQ) =====

    /**
     * Yaratish — bitta tranzaksiya: (1) mahsulotning qoldiq satrlari (zona, partiya) tartibida qulflanadi — {@code StockReservations}
     * bilan bir xil tartib: parallel zahira yo oldin tugaydi (uning zahirasi pastda boʻshatiladi), yo qulfdan keyin bloklangan partiyani
     * koʻrmaydi; (2) seriyaning barcha partiyalari sotuvdan bloklanadi ({@code batch_recall_batch.active}); (3) bu partiyalarning BARCHA
     * faol zahiralari boʻshatiladi (blok butun kompaniya boʻyicha — xavfsizlik); (4) xodim filiali omborlaridagi sotuvga ochiq zonalardagi
     * qoldiq har zona uchun ZK bilan Karantinga koʻchiriladi; (5) savdo moduli buyurtmalarga «Muammo» yozadi ({@link BatchRecalled});
     * (6) {@code recall.manage} egalariga bildirishnoma; audit.
     */
    @Transactional
    RecallDetail create(Actor actor, RecallCreateRequest r) {
        String input = r.series().trim();
        String reason = r.reason().trim();
        if (input.isEmpty()) throw YuzplusException.badRequest("recall.seriesRequired");
        if (reason.isEmpty()) throw YuzplusException.badRequest("recall.reasonRequired");
        long productId = r.productId();
        String product = jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", productId).query(String.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        // Bir mahsulotga parallel ikki rekolkatsiya — navbat bilan (takror 409 boʻlsin, unique xatosi emas)
        jdbc.sql("SELECT pg_advisory_xact_lock(" + RECALL_LOCK_KEY + ")").param("p", productId)
                .query((rs, n) -> 1).list();
        String typed = BatchKeys.key(input);
        record Found(long id, String number) {}
        List<Found> found = jdbc.sql("""
                SELECT b.id, b.number FROM batch b WHERE b.product_id = :p AND b.number_key IN (:s, :s || '-B')
                ORDER BY b.id""")
                .param("p", productId).param("s", typed)
                .query((rs, n) -> new Found(rs.getLong("id"), rs.getString("number"))).list();
        if (found.isEmpty()) throw YuzplusException.badRequest("recall.seriesUnknown", input);
        List<Long> batchIds = found.stream().map(Found::id).toList();
        // Hujjatda seriya — partiyadagi yozilishi (bonus «-B» siz)
        String series = found.stream().map(Found::number).filter(n -> BatchKeys.key(n).equals(typed)).findFirst()
                .orElseGet(() -> {
                    String n = found.getFirst().number().strip();
                    return n.endsWith(BatchKeys.BONUS_SUFFIX) ? n.substring(0, n.length() - BatchKeys.BONUS_SUFFIX.length()).strip() : input;
                });
        boolean already = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM batch_recall WHERE status = 'ACTIVE' AND product_id = :p AND series_key = :s)""")
                .param("p", productId).param("s", typed).query(Boolean.class).single();
        if (already) throw YuzplusException.conflict("recall.alreadyActive", series);
        // (1) qulf: avval bogʻliq buyurtmalar (savdo moduli, id tartibida), keyin qoldiq satrlari — zahira/yigʻish bilan bir xil
        // «buyurtma → qoldiq» va (zona, partiya) tartibi
        events.publishEvent(new BatchRecalled.Starting(batchIds));
        jdbc.sql("SELECT 1 FROM stock_balance WHERE product_id = :p ORDER BY zone_id, batch_id FOR UPDATE").param("p", productId)
                .query((rs, n) -> 1).list();

        long branchId = actor.branchId() != null ? actor.branchId()
                : jdbc.sql("SELECT id FROM branch ORDER BY id LIMIT 1").query(Long.class).single();
        String branchCode = jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", branchId).query(String.class).single();
        String number = numbers.next(DocumentPrefix.RQ, branchCode).toString();
        long id = jdbc.sql("""
                INSERT INTO batch_recall (number, branch_id, product_id, series, reason, created_by)
                VALUES (:n, :b, :p, :s, :r, :by) RETURNING id""")
                .param("n", number).param("b", branchId).param("p", productId).param("s", series).param("r", reason)
                .param("by", actor.employeeId()).query(Long.class).single();
        // (2) blok
        for (long b : batchIds) {
            jdbc.sql("INSERT INTO batch_recall_batch (recall_id, batch_id) VALUES (:r, :b)").param("r", id).param("b", b).update();
        }

        // (3) faol zahiralar
        record Res(String docType, long docId, long lineId, String docNumber, long batchId, long warehouseId, int qty) {}
        List<Res> res = jdbc.sql("""
                UPDATE stock_reservation SET status = 'RELEASED', closed_at = now()
                WHERE status = 'ACTIVE' AND batch_id IN (:b)
                RETURNING doc_type, doc_id, doc_line_id, doc_number, batch_id, warehouse_id, qty""")
                .param("b", batchIds)
                .query((rs, n) -> new Res(rs.getString("doc_type"), rs.getLong("doc_id"), rs.getLong("doc_line_id"),
                        rs.getString("doc_number"), rs.getLong("batch_id"), rs.getLong("warehouse_id"), rs.getInt("qty")))
                .list();
        Map<String, BatchRecalled.ReleasedDoc> docs = new LinkedHashMap<>();
        for (Res x : res) {
            jdbc.sql("""
                    INSERT INTO batch_recall_release (recall_id, doc_type, doc_id, doc_line_id, doc_number, batch_id, warehouse_id, qty)
                    VALUES (:r, :t, :d, :l, :n, :b, :w, :q)""")
                    .param("r", id).param("t", x.docType()).param("d", x.docId()).param("l", x.lineId()).param("n", x.docNumber())
                    .param("b", x.batchId()).param("w", x.warehouseId()).param("q", x.qty()).update();
            docs.merge(x.docType() + ":" + x.docId(), new BatchRecalled.ReleasedDoc(x.docType(), x.docId(), x.docNumber(), x.qty()),
                    (a, c) -> new BatchRecalled.ReleasedDoc(a.docType(), a.docId(), a.docNumber(), a.qty() + c.qty()));
        }

        // (4) sotuv zonalaridan Karantinga (xodim koʻra oladigan omborlar)
        record Cell(long warehouseId, String warehouse, long branchId, long zoneId, long batchId, int qty) {}
        List<Cell> cells = jdbc.sql("""
                SELECT w.id AS wid, w.name AS warehouse, w.branch_id, s.zone_id, s.batch_id, s.qty
                FROM stock_balance s JOIN zone z ON z.id = s.zone_id JOIN warehouse w ON w.id = s.warehouse_id
                WHERE s.batch_id IN (:b) AND s.qty > 0 AND z.sellable AND w.active AND (:all OR w.branch_id = :own)
                ORDER BY w.id, s.zone_id, s.batch_id""")
                .param("b", batchIds).param("all", actor.allBranches()).param("own", actor.branchId() == null ? -1L : actor.branchId())
                .query((rs, n) -> new Cell(rs.getLong("wid"), rs.getString("warehouse"), rs.getLong("branch_id"), rs.getLong("zone_id"),
                        rs.getLong("batch_id"), rs.getInt("qty")))
                .list();
        Map<Long, Map<Long, Map<Long, Integer>>> byWarehouse = new LinkedHashMap<>();
        Map<Long, String> warehouseNames = new HashMap<>();
        Set<Long> branches = new LinkedHashSet<>();
        branches.add(branchId);
        for (Cell c : cells) {
            warehouseNames.put(c.warehouseId(), c.warehouse());
            branches.add(c.branchId());
            byWarehouse.computeIfAbsent(c.warehouseId(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(c.zoneId(), k -> new LinkedHashMap<>())
                    .merge(c.batchId(), c.qty(), Integer::sum);
        }
        String note = clip(number + " · " + reason, 500);
        int moved = 0;
        for (var w : byWarehouse.entrySet()) {
            // Inventarizatsiya ketayotgan omborda harakat yoʻq — qoldiq joyida qoladi (sotuvdan bloklangan), sanoqdan keyin koʻchiriladi
            boolean counting = jdbc.sql("SELECT EXISTS (SELECT 1 FROM inventory_count WHERE warehouse_id = :w AND status IN ('COUNTING', 'CHECK'))")
                    .param("w", w.getKey()).query(Boolean.class).single();
            if (counting) continue;
            long quarantine = jdbc.sql("SELECT id FROM zone WHERE warehouse_id = :w AND type = 'QUARANTINE' AND active")
                    .param("w", w.getKey()).query(Long.class).optional()
                    .orElseThrow(() -> YuzplusException.conflict("recall.noQuarantine", warehouseNames.get(w.getKey())));
            for (var z : w.getValue().entrySet()) {
                long zk = zoneTransfers.postToQuarantine(actor, z.getKey(), quarantine, z.getValue(), note);
                jdbc.sql("INSERT INTO batch_recall_transfer (recall_id, zone_transfer_id) VALUES (:r, :z)").param("r", id).param("z", zk)
                        .update();
                moved += z.getValue().values().stream().mapToInt(Integer::intValue).sum();
            }
        }

        branches.addAll(jdbc.sql("""
                SELECT DISTINCT w.branch_id FROM stock_balance s JOIN warehouse w ON w.id = s.warehouse_id WHERE s.batch_id IN (:b) AND s.qty > 0
                UNION SELECT DISTINCT w.branch_id FROM batch_recall_release x JOIN warehouse w ON w.id = x.warehouse_id WHERE x.recall_id = :r""")
                .param("b", batchIds).param("r", id).query(Long.class).list());
        // (5) savdo moduli — buyurtmalarga «Muammo»
        events.publishEvent(new BatchRecalled(id, number, product, series, actor.employeeId(), batchIds, List.copyOf(docs.values())));
        // (6) bildirishnoma va audit
        for (long b : branches) {
            notifications.notify("recall.manage", b, List.of(), notifications.message("recall", "recall.created", "/recall?id=" + id,
                    "recall.created:" + id + ":" + b, number, product, series, moved, docs.size()));
        }
        audit.record(AuditEntry.of("recall.create", "batch_recall", id).change(null, Map.of("number", number, "series", series,
                "batches", batchIds.size(), "quarantined", moved, "released", res.size())).withReason(reason), actor);
        return detail(actor, id);
    }

    @Transactional(readOnly = true)
    List<RecallSummary> list(Actor actor) {
        Map<String, Object> params = new HashMap<>();
        params.put("all", actor.allBranches());
        params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        // Blok butun kompaniya boʻyicha — faol rekolkatsiyalarni hamma koʻradi; yopilganlari — oʻz filialiniki
        return summaries(" (r.status = 'ACTIVE' OR :all OR r.branch_id = :own) ", params);
    }

    @Transactional(readOnly = true)
    RecallDetail detail(Actor actor, long id) {
        RecallSummary s = summaries(" r.id = :id ", Map.of("id", id)).stream().findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        long own = actor.branchId() == null ? -1L : actor.branchId();
        // Faol rekolkatsiya — hamma filialga (blok umumiy); yopilgani — faqat oʻz filialiga (roʻyxat bilan bir xil)
        boolean visible = jdbc.sql("SELECT status = 'ACTIVE' OR :all OR branch_id = :own FROM batch_recall WHERE id = :id")
                .param("all", actor.allBranches()).param("own", own).param("id", id).query(Boolean.class).single();
        if (!visible) throw YuzplusException.notFound("error.notFound");
        List<RecallBatch> batches = jdbc.sql("""
                SELECT b.id, b.number, b.expiry_date, b.produced_on, b.bonus FROM batch_recall_batch rb JOIN batch b ON b.id = rb.batch_id
                WHERE rb.recall_id = :id ORDER BY b.expiry_date, b.id""")
                .param("id", id)
                .query((rs, n) -> new RecallBatch(rs.getLong("id"), rs.getString("number"), rs.getDate("expiry_date").toLocalDate(),
                        rs.getDate("produced_on") == null ? null : rs.getDate("produced_on").toLocalDate(), rs.getBoolean("bonus")))
                .list();
        List<RecallTransferRef> transfers = jdbc.sql("""
                SELECT t.id, t.number, w.name AS warehouse, zf.name AS from_zone, zt.name AS to_zone,
                       (SELECT coalesce(sum(l.qty), 0) FROM zone_transfer_line l WHERE l.transfer_id = t.id)::int AS qty
                FROM batch_recall_transfer rt JOIN zone_transfer t ON t.id = rt.zone_transfer_id JOIN warehouse w ON w.id = t.warehouse_id
                JOIN zone zf ON zf.id = t.from_zone_id JOIN zone zt ON zt.id = t.to_zone_id
                WHERE rt.recall_id = :id AND (:all OR t.branch_id = :own) ORDER BY t.id""")
                .param("id", id).param("all", actor.allBranches()).param("own", own)
                .query((rs, n) -> new RecallTransferRef(rs.getLong("id"), rs.getString("number"), rs.getString("warehouse"),
                        rs.getString("from_zone"), rs.getString("to_zone"), rs.getInt("qty")))
                .list();
        List<RecallReleased> released = jdbc.sql("""
                SELECT x.doc_type, x.doc_id, x.doc_number, w.name AS warehouse, b.number AS series, sum(x.qty)::int AS qty
                FROM batch_recall_release x JOIN warehouse w ON w.id = x.warehouse_id JOIN batch b ON b.id = x.batch_id
                WHERE x.recall_id = :id AND (:all OR w.branch_id = :own)
                GROUP BY x.doc_type, x.doc_id, x.doc_number, w.name, b.number ORDER BY x.doc_number, b.number""")
                .param("id", id).param("all", actor.allBranches()).param("own", own)
                .query((rs, n) -> new RecallReleased(rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        rs.getString("warehouse"), rs.getString("series"), rs.getInt("qty")))
                .list();
        int quarantined = transfers.stream().mapToInt(RecallTransferRef::qty).sum();
        record Closed(String by, String note) {}
        Closed closed = jdbc.sql("""
                SELECT e.full_name, r.close_note FROM batch_recall r LEFT JOIN employee e ON e.id = r.closed_by WHERE r.id = :id""")
                .param("id", id).query((rs, n) -> new Closed(rs.getString(1), rs.getString(2))).single();
        return new RecallDetail(s, batches, transfers, released, quarantined, report(actor, id), closed.by(), closed.note());
    }

    /**
     * Seriya partiyalari — blok bilan bir xil predikat ({@code StockAvailability.NOT_RECALLED}): rekolkatsiyadan keyin shu seriya
     * yana kirim qilingan boʻlsa ham hisobga olinadi (bonus «-B» bilan).
     */
    private static final String SERIES_BATCHES = """
             (SELECT b2.id FROM batch b2 JOIN batch_recall r2 ON r2.id = :id
              WHERE b2.product_id = r2.product_id AND b2.number_key IN (r2.series_key, r2.series_key || '-B'))\s""";

    private RecallReport report(Actor actor, long id) {
        return report(id, actor.allBranches(), actor.branchId() == null ? -1L : actor.branchId());
    }

    /** TK-4/4 hisobot: sotuv/qaytish/chiqim — filial doirasida; kutilayotgan QM va qoldiq — butun kompaniya (yopish sharti). */
    private RecallReport report(long id, boolean all, long own) {
        Map<String, Object> p = Map.of("id", id, "all", all, "own", own);
        record Sales(int sold, int returned) {}
        Sales sales = jdbc.sql("""
                SELECT coalesce(sum(l.qty), 0)::int AS sold,
                       coalesce(sum((SELECT sum(rl.qty) FROM customer_return_line rl JOIN customer_return cr ON cr.id = rl.customer_return_id
                                     WHERE rl.sale_line_id = l.id AND cr.status = 'POSTED')), 0)::int AS returned
                FROM sale_line l JOIN sale sa ON sa.id = l.sale_id
                WHERE sa.status = 'POSTED' AND (:all OR sa.branch_id = :own)
                  AND l.batch_id IN""" + SERIES_BATCHES)
                .params(p).query((rs, n) -> new Sales(rs.getInt("sold"), rs.getInt("returned"))).single();
        int customerReturned = jdbc.sql("""
                SELECT coalesce(sum(l.qty), 0)::int FROM customer_return h JOIN customer_return_line l ON l.customer_return_id = h.id
                WHERE h.recall_id = :id AND h.status = 'POSTED' AND (:all OR h.branch_id = :own)""")
                .params(p).query(Integer.class).single();
        int pending = jdbc.sql("""
                SELECT coalesce(sum(l.qty), 0)::int FROM customer_return h JOIN customer_return_line l ON l.customer_return_id = h.id
                WHERE h.status = 'PENDING' AND l.batch_id IN""" + SERIES_BATCHES)
                .params(p).query(Integer.class).single();
        int stockLeft = jdbc.sql("""
                SELECT coalesce(sum(s.qty), 0)::int FROM stock_balance s
                WHERE s.batch_id IN""" + SERIES_BATCHES)
                .params(p).query(Integer.class).single();
        List<RecallOutflow> outflows = jdbc.sql("""
                SELECT m.doc_type, m.doc_id, m.doc_number, w.name AS warehouse, b.number AS series, (-sum(m.qty))::int AS qty,
                       max(m.occurred_at) AS at
                FROM stock_move m JOIN batch b ON b.id = m.batch_id JOIN warehouse w ON w.id = m.warehouse_id
                JOIN batch_recall r ON r.id = :id
                WHERE m.batch_id IN""" + SERIES_BATCHES + """
                  AND m.occurred_at >= r.created_at AND m.doc_type NOT IN ('ZK', 'QM') AND (:all OR m.branch_id = :own)
                GROUP BY m.doc_type, m.doc_id, m.doc_number, w.name, b.number HAVING sum(m.qty) < 0
                ORDER BY max(m.occurred_at), m.doc_number""")
                .params(p)
                .query((rs, n) -> new RecallOutflow(rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        rs.getString("warehouse"), rs.getString("series"), rs.getInt("qty"), rs.getTimestamp("at").toInstant()))
                .list();
        return new RecallReport(sales.sold(), customerReturned, Math.max(0, sales.sold() - sales.returned()), pending, stockLeft, outflows,
                pending == 0 && stockLeft == 0);
    }

    /**
     * TK-4/4 — yopish (bitta tranzaksiya): rekolkatsiya qatori qulflanadi; shartlar — kutilayotgan QM yoʻq, seriya partiyalaridan
     * omborlarda qoldiq yoʻq (butun kompaniya). Yopilganda seriya bloki olinadi, {@code recall.manage} egalariga xabar, audit.
     * Yopadi — rekolkatsiya filiali xodimi yoki barcha filiallar huquqi borlar.
     */
    @Transactional
    RecallDetail close(Actor actor, long id, String rawNote) {
        record Head(String number, long branchId, String status, String series, String product) {}
        Head h = jdbc.sql("""
                SELECT r.number, r.branch_id, r.status, r.series, p.name FROM batch_recall r JOIN product p ON p.id = r.product_id
                WHERE r.id = :id FOR UPDATE OF r""")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5)))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!actor.allBranches() && !Long.valueOf(h.branchId()).equals(actor.branchId())) {
            throw YuzplusException.forbidden("recall.closeForeign", h.number());
        }
        if (!"ACTIVE".equals(h.status())) {
            throw YuzplusException.conflict("recall.closed");
        }
        // Seriya qoldiq satrlari qulflanadi (ZK/QM qabuli/chiqim bilan parallel holatda tekshiruv eskirmasin); tartib — (zona, partiya)
        jdbc.sql("SELECT 1 FROM stock_balance WHERE batch_id IN" + SERIES_BATCHES + "ORDER BY zone_id, batch_id FOR UPDATE")
                .param("id", id).query(Integer.class).list();
        // QM qabuli Karantinga kirim qiladi — seriya boʻyicha istalgan kutilayotgan QM boʻlsa yopilmaydi; qoldiq ham bloksiz qolmasin
        RecallReport r = report(id, true, -1L);
        if (r.pendingReturns() > 0) {
            throw YuzplusException.conflict("recall.pendingReturns", r.pendingReturns());
        }
        if (r.stockLeft() > 0) {
            throw YuzplusException.conflict("recall.stockLeft", r.stockLeft());
        }
        String note = rawNote == null || rawNote.isBlank() ? null : rawNote.strip();
        jdbc.sql("""
                UPDATE batch_recall SET status = 'CLOSED', closed_by = :by, closed_at = now(), close_note = :note, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId()).param("note", note).param("id", id).update();
        jdbc.sql("UPDATE batch_recall_batch SET active = false WHERE recall_id = :id").param("id", id).update();
        List<Long> branches = jdbc.sql("""
                SELECT branch_id FROM batch_recall WHERE id = :id
                UNION SELECT DISTINCT w.branch_id FROM batch_recall_release x JOIN warehouse w ON w.id = x.warehouse_id WHERE x.recall_id = :id
                UNION SELECT DISTINCT branch_id FROM customer_return WHERE recall_id = :id""")
                .param("id", id).query(Long.class).list();
        for (long b : branches) {
            notifications.notify("recall.manage", b, List.of(), notifications.message("recall", "recall.closedMsg", "/recall?id=" + id,
                    "recall.closed:" + id + ":" + b, h.number(), h.product(), h.series(), r.customerReturned(), r.atCustomers()));
        }
        AuditEntry entry = AuditEntry.of("recall.close", "batch_recall", id).change(Map.of("status", "ACTIVE"), Map.of("status", "CLOSED",
                "customerReturned", r.customerReturned(), "atCustomers", r.atCustomers(), "outflows", r.outflows().size()));
        audit.record(note == null ? entry : entry.withReason(note), actor);
        return detail(actor, id);
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private List<RecallSummary> summaries(String where, Map<String, ?> params) {
        return jdbc.sql("""
                SELECT r.id, r.number, r.product_id, p.name AS product, r.series, r.reason, r.status, e.full_name AS created_by,
                       r.created_at, r.closed_at
                FROM batch_recall r JOIN product p ON p.id = r.product_id JOIN employee e ON e.id = r.created_by
                WHERE""" + where + """
                 ORDER BY r.created_at DESC, r.id DESC LIMIT 200""")
                .params(params)
                .query((rs, n) -> new RecallSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("product_id"),
                        rs.getString("product"), rs.getString("series"), rs.getString("reason"), rs.getString("status"),
                        rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("closed_at") == null ? null : rs.getTimestamp("closed_at").toInstant()))
                .list();
    }
}
