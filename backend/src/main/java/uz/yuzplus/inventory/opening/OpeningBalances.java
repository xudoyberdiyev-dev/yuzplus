package uz.yuzplus.inventory.opening;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.StockReservations;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.inventory.opening.OpeningModels.OpeningLine;
import uz.yuzplus.inventory.opening.OpeningModels.OpeningLineRequest;
import uz.yuzplus.inventory.opening.OpeningModels.OpeningDetail;
import uz.yuzplus.inventory.opening.OpeningModels.OpeningPage;
import uz.yuzplus.inventory.opening.OpeningModels.OpeningRequest;
import uz.yuzplus.inventory.opening.OpeningModels.OpeningSummary;
import uz.yuzplus.inventory.opening.OpeningModels.Source;
import uz.yuzplus.inventory.opening.OpeningModels.Status;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Expiry;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.NumberList;
import uz.yuzplus.shared.text.Texts;

/**
 * BQ — boshlang'ich qoldiq (tovar). Qoralama → O'tkazildi (qoldiqqa kiradi) → [Bekor qilingan]. O'tkazish — bitta tranzaksiya:
 * partiyalar + jurnal + qoldiq + hujjat holati + audit. O'tkazilgan BQ ni faqat Direktor bekor qiladi — sababi bilan va
 * partiyalaridan hech narsa sotilmagan / ko'chirilmagan bo'lsa (SPEC 5.1-4 dagi kirim qoidasiga o'xshash).
 */
@Service
class OpeningBalances {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final String DOC_TYPE = "BQ";

    private final JdbcClient jdbc;
    private final StockLedger ledger;
    private final StockReservations reservations;
    private final AuditLog audit;
    private final DocumentSequenceService numbers;
    private final Clock clock;

    private final Features features;
    private final Texts texts;

    OpeningBalances(JdbcClient jdbc, StockLedger ledger, AuditLog audit, DocumentSequenceService numbers, Clock clock, Features features,
            Texts texts, StockReservations reservations) {
        this.reservations = reservations;
        this.features = features;
        this.texts = texts;
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.audit = audit;
        this.numbers = numbers;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    // ===== O'qish =====

    @Transactional(readOnly = true)
    OpeningPage list(Actor actor, Long branchId, Status status, int page, int size, boolean showCost) {
        StringBuilder where = new StringBuilder(" WHERE true");
        Map<String, Object> params = new HashMap<>();
        if (!actor.allBranches()) {
            where.append(" AND o.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            where.append(" AND o.branch_id = :b");
            params.put("b", branchId);
        }
        if (status != null) {
            where.append(" AND o.status = :s");
            params.put("s", status.name());
        }
        long total = jdbc.sql("SELECT count(*) FROM opening_balance o" + where).params(params).query(Long.class).single();
        List<OpeningSummary> items = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, o.warehouse_id, w.name AS warehouse, o.cutoff_date, o.status, o.source,
                       coalesce(t.lines, 0) AS lines, coalesce(t.qty, 0) AS qty, coalesce(t.cost, 0) AS cost,
                       e.full_name AS created_by, o.created_at, o.posted_at
                FROM opening_balance o
                JOIN warehouse w ON w.id = o.warehouse_id
                JOIN employee e ON e.id = o.created_by
                LEFT JOIN (SELECT ol.opening_id, count(*) AS lines, sum(ol.qty) AS qty, sum(yuzplus_scaled_amount(ol.cost, ol.qty, u.scale)) AS cost
                           FROM opening_balance_line ol JOIN product p ON p.id = ol.product_id JOIN unit u ON u.id = p.unit_id
                           GROUP BY ol.opening_id) t ON t.opening_id = o.id""" + where
                        + " ORDER BY o.created_at DESC, o.id DESC LIMIT :l OFFSET :o")
                .params(params)
                .param("l", size)
                .param("o", (long) page * size)
                .query((rs, n) -> new OpeningSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"),
                        rs.getLong("warehouse_id"), rs.getString("warehouse"), rs.getDate("cutoff_date").toLocalDate(),
                        Status.valueOf(rs.getString("status")), Source.valueOf(rs.getString("source")), rs.getInt("lines"),
                        rs.getLong("qty"), showCost ? new Money(rs.getBigDecimal("cost")).toString() : null,
                        rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(), instant(rs.getTimestamp("posted_at"))))
                .list();
        return new OpeningPage(items, total, page, size);
    }

    @Transactional(readOnly = true)
    Optional<OpeningDetail> find(long id, Actor actor, boolean showCost) {
        record HeadRow(long id, String number, long branchId, long warehouseId, String warehouse, Date cutoffDate, String status,
                String source, String fileName, String note, String createdBy, Timestamp createdAt, String postedBy, Timestamp postedAt,
                String cancelledBy, Timestamp cancelledAt, String cancelReason) {}
        Optional<HeadRow> head = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, o.warehouse_id, w.name AS warehouse, o.cutoff_date, o.status, o.source, o.file_name,
                       o.note, cb.full_name AS created_by, o.created_at, pb.full_name AS posted_by, o.posted_at,
                       xb.full_name AS cancelled_by, o.cancelled_at, o.cancel_reason
                FROM opening_balance o
                JOIN warehouse w ON w.id = o.warehouse_id
                JOIN employee cb ON cb.id = o.created_by
                LEFT JOIN employee pb ON pb.id = o.posted_by
                LEFT JOIN employee xb ON xb.id = o.cancelled_by
                WHERE o.id = :id""")
                .param("id", id)
                .query(HeadRow.class)
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()));
        if (head.isEmpty()) {
            return Optional.empty();
        }
        HeadRow h = head.get();
        LocalDate cutoff = h.cutoffDate().toLocalDate();
        Money[] totalCost = {Money.ZERO};
        long[] totalQty = {0};
        List<OpeningLine> lines = jdbc.sql("""
                SELECT l.id, l.line_no, l.product_id, p.code, p.name, l.zone_id, z.name AS zone, z.type, l.batch_number, l.produced_on,
                       l.expiry_date, l.cost, l.bonus, l.qty, l.batch_id, (SELECT u.scale FROM unit u WHERE u.id = p.unit_id) AS qty_scale
                FROM opening_balance_line l JOIN product p ON p.id = l.product_id JOIN zone z ON z.id = l.zone_id
                WHERE l.opening_id = :id ORDER BY l.line_no""")
                .param("id", id)
                .query((rs, n) -> {
                    Money cost = new Money(rs.getBigDecimal("cost"));
                    int qty = rs.getInt("qty");
                    totalCost[0] = totalCost[0].plus(cost.times(qty, rs.getInt("qty_scale")));
                    totalQty[0] += qty;
                    LocalDate expiry = rs.getDate("expiry_date").toLocalDate();
                    Date produced = rs.getDate("produced_on");
                    long batchId = rs.getLong("batch_id");
                    Long batch = rs.wasNull() ? null : batchId;
                    return new OpeningLine(rs.getLong("id"), rs.getInt("line_no"), rs.getLong("product_id"), rs.getString("code"),
                            rs.getString("name"), rs.getLong("zone_id"), rs.getString("zone"), ZoneType.valueOf(rs.getString("type")),
                            rs.getString("batch_number"), produced == null ? null : produced.toLocalDate(), expiry,
                            showCost ? cost.toString() : null, rs.getBoolean("bonus"), qty, batch, expiry.isBefore(cutoff));
                })
                .list();
        int expired = (int) lines.stream().filter(OpeningLine::expired).count();
        return Optional.of(new OpeningDetail(h.id(), h.number(), h.branchId(), h.warehouseId(), h.warehouse(), cutoff,
                Status.valueOf(h.status()), Source.valueOf(h.source()), h.fileName(), h.note(), h.createdBy(), h.createdAt().toInstant(),
                h.postedBy(), instant(h.postedAt()), h.cancelledBy(), instant(h.cancelledAt()), h.cancelReason(), totalQty[0],
                showCost ? totalCost[0].toString() : null, expired, lines));
    }

    // ===== Yozish =====

    @Transactional
    long create(Actor actor, OpeningRequest r) {
        String branchCode = branchCode(actor, r.branchId());
        requireUnlocked(r.branchId());
        checkWarehouse(r.branchId(), r.warehouseId());
        checkCutoff(r.cutoffDate());
        String number = numbers.next(DocumentPrefix.BQ, branchCode).toString();
        long id = jdbc.sql("""
                INSERT INTO opening_balance (number, branch_id, warehouse_id, cutoff_date, note, created_by)
                VALUES (:n, :b, :w, :d, :note, :by) RETURNING id""")
                .param("n", number)
                .param("b", r.branchId())
                .param("w", r.warehouseId())
                .param("d", Date.valueOf(r.cutoffDate()))
                .param("note", blankToNull(r.note()))
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        insertLines(id, r.warehouseId(), r.lines());
        audit.record(AuditEntry.of("opening.create", "opening_balance", id).change(null, Map.of("number", number, "lines", r.lines().size())));
        return id;
    }

    @Transactional
    void update(Actor actor, long id, OpeningRequest r) {
        update(actor, id, r, true);
    }

    /** {@code seesCost} = false: xodim tannarxni koʻrmaydi, shuning uchun mavjud qatorni tannarxsiz yuboradi — saqlangani qoladi. */
    @Transactional
    void update(Actor actor, long id, OpeningRequest r, boolean seesCost) {
        Head h = lock(id, actor);
        requireStatus(h, Status.DRAFT);
        if (h.branchId() != r.branchId()) {
            branchCode(actor, r.branchId());
            // Qoralama qulflangan filialga koʻchirilmasin (yaratishdagi kabi; XH 27.12)
            requireUnlocked(r.branchId());
        }
        checkWarehouse(r.branchId(), r.warehouseId());
        checkCutoff(r.cutoffDate());
        jdbc.sql("""
                UPDATE opening_balance SET branch_id = :b, warehouse_id = :w, cutoff_date = :d, note = :note, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("b", r.branchId())
                .param("w", r.warehouseId())
                .param("d", Date.valueOf(r.cutoffDate()))
                .param("note", blankToNull(r.note()))
                .param("id", id)
                .update();
        replaceLines(id, r.warehouseId(), seesCost ? r.lines() : keepCosts(id, r.lines()), null);
        audit.record(AuditEntry.of("opening.update", "opening_balance", id).change(null, Map.of("lines", r.lines().size())));
    }

    /** Import natijasida qoralama qatorlari to'liq almashtiriladi (hammasi yoki hech narsa — chaqiruvchi tekshiradi). */
    @Transactional
    void replaceFromImport(Actor actor, long id, List<OpeningLineRequest> lines, String fileName) {
        Head h = lock(id, actor);
        requireStatus(h, Status.DRAFT);
        replaceLines(id, h.warehouseId(), lines, fileName == null ? "" : fileName);
        audit.record(AuditEntry.of("opening.import", "opening_balance", id).change(null, Map.of("lines", lines.size())));
    }

    /** O'tkazish: partiyalar yaratiladi va qoldiqqa kirim yoziladi — hammasi bitta tranzaksiyada. */
    @Transactional
    void post(Actor actor, long id) {
        // Qulf tartibi: avval ombor navbati, keyin hujjat qatori — fayldan import ham shu tartibda oladi ({@link #lockWarehouse}),
        // aks holda qoʻlda oʻtkazish (qator → ombor) va import (ombor → qator) bir-birini kutib qolardi.
        Long queued = jdbc.sql("SELECT warehouse_id FROM opening_balance WHERE id = :id").param("id", id).query(Long.class).optional().orElse(null);
        if (queued != null) {
            lockWarehouse(queued);
        }
        Head h = lock(id, actor);
        requireStatus(h, Status.DRAFT);
        checkCutoff(h.cutoffDate());
        // Bir omborda bir partiya (mahsulot + raqam + bonus) faqat bitta oʻtkazilgan tovar BQ da boʻladi — aks holda shu fayl ikkinchi
        // hujjat bilan oʻtkazilsa qoldiq ikki baravar, partiyalar takror (sinovchi 13-ssenariy). Bir omborga turli mahsulotlar alohida
        // hujjatlar bilan kiritilishi mumkin (first-run, roles-chain). Parallel oʻtkazishlar shu ombor uchun navbatga turadi —
        // ikkinchisi birinchisining natijasini koʻradi (pul BQ dagi advisory lock naqshi). Qoralama shu orada boshqa omborga
        // oʻtkazilgan boʻlsa — yangi ombor navbati ham (qulf tranzaksiya oxirigacha; bir xil qulfni qayta olish kutmaydi).
        if (queued == null || queued != h.warehouseId()) {
            lockWarehouse(h.warehouseId());
        }
        boolean warehouseActive = jdbc.sql("SELECT active FROM warehouse WHERE id = :w").param("w", h.warehouseId()).query(Boolean.class).single();
        if (!warehouseActive) {
            throw YuzplusException.conflict("opening.warehouseInactive");
        }
        record LineRow(long id, int lineNo, long productId, long zoneId, String batchNumber, Date producedOn, Date expiryDate,
                java.math.BigDecimal cost, boolean bonus, int qty, boolean zoneActive, boolean productActive) {}
        List<LineRow> lines = jdbc.sql("""
                SELECT l.id, l.line_no, l.product_id, l.zone_id, l.batch_number, l.produced_on, l.expiry_date, l.cost, l.bonus, l.qty,
                       z.active AS zone_active, p.active AS product_active
                FROM opening_balance_line l JOIN zone z ON z.id = l.zone_id JOIN product p ON p.id = l.product_id
                WHERE l.opening_id = :id ORDER BY l.line_no""")
                .param("id", id)
                .query(LineRow.class)
                .list();
        if (lines.isEmpty()) {
            throw YuzplusException.badRequest("opening.noLines");
        }
        // Saqlashdagi qoidalar oʻtkazishda qayta tekshiriladi (qoralama qoidalar kuchaytirilishidan oldin saqlangan boʻlishi mumkin):
        // partiya raqami oq roʻyxatda, «-B» faqat bonusda, bir partiya — bitta yaroqlilik / sana / tannarx / bonus (imzo). Aks holda bir
        // partiyaga turli imzoli qatorlar birinchi qator imzosi bilan jimgina qoʻshilib ketardi.
        Map<String, String> signatures = new HashMap<>();
        for (LineRow l : lines) {
            String bad = problemText(l.lineNo(), BatchNumbers.problem(l.batchNumber(), l.bonus()));
            if (bad != null) {
                throw YuzplusException.badRequest("opening.lineInvalid", bad);
            }
            String sig = signature(l.expiryDate().toLocalDate(), l.producedOn() == null ? null : l.producedOn().toLocalDate(),
                    new Money(l.cost()), l.bonus());
            String batch = BatchNumbers.effectiveKey(l.batchNumber(), l.bonus());
            String prev = signatures.putIfAbsent(l.productId() + "|" + batch, sig);
            if (prev != null && !prev.equals(sig)) {
                throw YuzplusException.badRequest("opening.lineInvalid", texts.getIn(Texts.requestLocale(), "opening.batch.signature", String.valueOf(l.lineNo()), l.batchNumber()));
            }
        }
        // Takror partiya: solishtirish SQL da emas, Java'da bitta kalit bilan ({@link BatchNumbers#effectiveKey}) — koʻrinmas belgilar,
        // boʻsh joy turlari, tirelar, harf katta-kichikligi, kirill/yunon oʻxshash harflar va «-B» qoʻshimchasi himoyani chetlab oʻtmasin.
        // Kalit — omborda yaratiladigan partiya nomi: bonus «X» va bonus «X-B» (ikkalasi «X-B» partiya) — bitta partiya.
        // Oʻtkazilgan hujjatda ikki kalit band: hujjat qatoridagi (eski) raqam va ombor partiyasining hozirgi raqami («Partiya tahriri»
        // uni oʻzgartirgan boʻlishi mumkin) — V207 dagi yuzplus_opening_goods_unique bilan bir xil.
        Map<String, String> postedBatches = new HashMap<>();
        jdbc.sql("""
                SELECT p.product_id, p.bonus, n.batch_number, o.number
                FROM opening_balance_line p JOIN opening_balance o ON o.id = p.opening_id
                LEFT JOIN batch b ON b.id = p.batch_id
                CROSS JOIN LATERAL (VALUES (p.batch_number), (b.number)) AS n (batch_number)
                WHERE o.warehouse_id = :w AND o.status = 'POSTED' AND o.id <> :id AND p.product_id IN (:ids)
                  AND n.batch_number IS NOT NULL
                ORDER BY o.id""")
                .param("w", h.warehouseId())
                .param("id", id)
                .param("ids", lines.stream().map(LineRow::productId).distinct().toList())
                .query((rs, n) -> List.of(rs.getLong("product_id") + "|" + BatchNumbers.effectiveKey(rs.getString("batch_number"),
                        rs.getBoolean("bonus")), rs.getString("number")))
                .list()
                .forEach(r -> postedBatches.putIfAbsent(r.get(0), r.get(1)));
        for (LineRow l : lines) {
            String number = postedBatches.get(l.productId() + "|" + BatchNumbers.effectiveKey(l.batchNumber(), l.bonus()));
            if (number != null) {
                throw YuzplusException.conflict("opening.batchAlreadyPosted", String.valueOf(l.lineNo()), l.batchNumber(), number);
            }
        }
        for (LineRow l : lines) {
            if (!l.zoneActive()) {
                throw YuzplusException.conflict("opening.zoneInactive", l.lineNo());
            }
            if (!l.productActive()) {
                throw YuzplusException.conflict("opening.productInactive", l.lineNo());
            }
        }
        // Bir partiya (mahsulot + raqam) bir necha zonada bo'lsa — bitta partiya yozuvi.
        Map<String, Long> batches = new LinkedHashMap<>();
        List<Move> moves = new ArrayList<>();
        for (LineRow l : lines) {
            String key = l.productId() + "|" + BatchNumbers.effectiveKey(l.batchNumber(), l.bonus());
            Long batchId = batches.get(key);
            if (batchId == null) {
                // Ombor partiyasi — yozilgan raqam (asl seriya): bonus — «<asl seriya>-B» (createBatch qoʻshadi). Sertifikat / chaqirib
                // olish / kirim takrori uni kalit bilan topadi (BatchKeys, batch.number_key).
                batchId = ledger.createBatch(l.productId(), BatchNumbers.seriesDisplay(l.batchNumber(), l.bonus()), l.producedOn() == null ? null : l.producedOn().toLocalDate(),
                        l.expiryDate().toLocalDate(), new Money(l.cost()), l.bonus(), DOC_TYPE, id);
                batches.put(key, batchId);
            }
            jdbc.sql("UPDATE opening_balance_line SET batch_id = :b WHERE id = :id").param("b", batchId).param("id", l.id()).update();
            moves.add(Move.in(l.zoneId(), batchId, l.qty()));
        }
        // Qoldiq jurnalida harakat — kesish kuni boshida (Asia/Tashkent), oʻtkazilgan vaqtda emas: «sanaga qoldiq» va harakat
        // hisobotlari BQ ni kesish sanasidan koʻrsatadi.
        ledger.post(new DocRef(DOC_TYPE, id, h.number()), moves, h.cutoffDate().atStartOfDay(TASHKENT).toInstant());
        jdbc.sql("""
                UPDATE opening_balance SET status = 'POSTED', posted_by = :by, posted_at = now(), updated_at = now(), version = version + 1
                WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("opening.post", "opening_balance", id)
                .change(Map.of("status", Status.DRAFT.name()), Map.of("status", Status.POSTED.name(), "batches", batches.size(), "lines", lines.size())));
    }

    /**
     * Tovar BQ ombor navbati (tranzaksiya oxirigacha): oʻtkazish va fayldan import shu ombor uchun ketma-ket — ikkinchisi birinchisining
     * natijasini koʻradi. Qulf tartibi: ombor navbati hujjat qatoridan ({@link #lock}) OLDIN.
     */
    void lockWarehouse(long warehouseId) {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(CAST(:k AS INTEGER) # CAST(yuzplus_lock_salt() % 2147483647 AS INTEGER), CAST(:w AS INTEGER))) x")
                .param("k", "opening_balance:goods".hashCode())
                .param("w", warehouseId)
                .query(Integer.class)
                .single();
    }

    /**
     * Bekor qilish. Qoralama — yaratuvchi ruxsati bilan. O'tkazilgan — faqat Direktor (opening.cancel), sababi bilan va
     * partiyalarda boshqa harakat bo'lmasa (sotilmagan, ko'chirilmagan): qoldiqdan chiqim harakatlari yoziladi.
     */
    @Transactional
    void cancel(Actor actor, long id, String reason, boolean canCancelPosted) {
        Head h = lock(id, actor);
        String why = reason.strip();
        if (h.status() == Status.CANCELLED) {
            throw YuzplusException.conflict("opening.badStatus", h.status().name());
        }
        if (h.status() == Status.POSTED) {
            if (!canCancelPosted) {
                throw YuzplusException.forbidden("opening.cancelPostedForbidden");
            }
            // Qoldiq qulfi tekshiruvlardan OLDIN: parallel buyurtma yoki harakat tekshiruv bilan yozuv orasiga tushmaydi
            List<String> reserving = reservations.lockAndFindReserving(
                    jdbc.sql("SELECT DISTINCT batch_id FROM opening_balance_line WHERE opening_id = :id AND batch_id IS NOT NULL")
                            .param("id", id)
                            .query(Long.class)
                            .list());
            boolean used = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM stock_move m
                                   WHERE m.batch_id IN (SELECT batch_id FROM opening_balance_line WHERE opening_id = :id)
                                     AND NOT (m.doc_type = :t AND m.doc_id = :id))""")
                    .param("id", id)
                    .param("t", DOC_TYPE)
                    .query(Boolean.class)
                    .single();
            if (used) {
                throw YuzplusException.conflict("opening.batchUsed");
            }
            if (!reserving.isEmpty()) {
                throw YuzplusException.conflict("opening.batchReserved", NumberList.of(reserving));
            }
            List<Move> out = jdbc.sql("SELECT zone_id, batch_id, qty FROM opening_balance_line WHERE opening_id = :id ORDER BY line_no")
                    .param("id", id)
                    .query((rs, n) -> new Move(rs.getLong("zone_id"), rs.getLong("batch_id"), -rs.getInt("qty"), "Bekor qilindi"))
                    .list();
            // Teskari harakat — oʻtkazish bilan bir xil sana (kesish kuni boshi): «sanaga qoldiq» va davr hisobotlarida kirim va uning
            // bekor qilinishi bitta kunda, kesishdan keyingi kunlarda qoldiq 0 (oʻtkazilgan kunda yozilsa — oraliqda soxta qoldiq qolardi).
            ledger.post(new DocRef(DOC_TYPE, id, h.number()), out, h.cutoffDate().atStartOfDay(TASHKENT).toInstant());
        }
        jdbc.sql("""
                UPDATE opening_balance SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r,
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("opening.cancel", "opening_balance", id)
                .change(Map.of("status", h.status().name()), Map.of("status", Status.CANCELLED.name()))
                .withReason(why));
    }

    // ===== Ichki =====

    record Head(long id, String number, long branchId, long warehouseId, Status status, LocalDate cutoffDate) {}

    Head lock(long id, Actor actor) {
        return jdbc.sql("SELECT id, number, branch_id, warehouse_id, status, cutoff_date FROM opening_balance WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("warehouse_id"),
                        Status.valueOf(rs.getString("status")), rs.getDate("cutoff_date").toLocalDate()))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .map(h -> {
                    requireUnlocked(h.branchId());
                    return h;
                })
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** V5-3 (K2): yakunlangan filial boshlangʻich qoldigʻi oʻzgarmaydi (bazada trigger ham bor). */
    private void requireUnlocked(long branchId) {
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM opening_lock WHERE branch_id = :b)").param("b", branchId).query(Boolean.class).single()) {
            throw YuzplusException.conflict("opening.locked");
        }
    }

    private static void requireStatus(Head h, Status expected) {
        if (h.status() != expected) {
            throw YuzplusException.conflict(expected == Status.DRAFT ? "opening.notDraft" : "opening.badStatus", h.status().name());
        }
    }

    private void checkCutoff(LocalDate cutoff) {
        if (cutoff.isAfter(today())) {
            throw YuzplusException.badRequest("opening.futureDate");
        }
    }

    private void checkWarehouse(long branchId, long warehouseId) {
        boolean ok = jdbc.sql("SELECT EXISTS (SELECT 1 FROM warehouse WHERE id = :w AND branch_id = :b AND active)")
                .param("w", warehouseId)
                .param("b", branchId)
                .query(Boolean.class)
                .single();
        if (!ok) {
            throw YuzplusException.badRequest("opening.warehouseUnknown");
        }
    }

    /**
     * Tannarxsiz yuborilgan qatorlarga qoralamadagi tannarx qaytariladi: avval qator id si boʻyicha (partiya, zona yoki miqdor oʻzgargan
     * boʻlsa ham), keyin mahsulot + partiya + bonus boʻyicha (bir partiya — bitta tannarx). Mos qator topilmasa yoki moslik noaniq
     * boʻlsa tannarx boʻsh qoladi va {@link #validate} rad etadi — 0 yozilmaydi.
     */
    private List<OpeningLineRequest> keepCosts(long docId, List<OpeningLineRequest> lines) {
        if (lines.stream().noneMatch(OpeningBalances::costHidden)) {
            return lines;
        }
        record Saved(long id, long productId, String batchNumber, boolean bonus, String cost) {}
        List<Saved> saved = jdbc.sql("SELECT id, product_id, batch_number, bonus, cost FROM opening_balance_line WHERE opening_id = :id")
                .param("id", docId)
                .query((rs, n) -> new Saved(rs.getLong("id"), rs.getLong("product_id"), rs.getString("batch_number"), rs.getBoolean("bonus"),
                        new Money(rs.getBigDecimal("cost")).toString()))
                .list();
        Map<Long, Saved> byId = new HashMap<>();
        Map<String, Set<String>> byBatch = new HashMap<>();
        for (Saved s : saved) {
            byId.put(s.id(), s);
            if (!s.bonus()) {
                byBatch.computeIfAbsent(s.productId() + "|" + BatchNumbers.effectiveKey(s.batchNumber(), false), k -> new HashSet<>()).add(s.cost());
            }
        }
        Map<Long, Integer> idUses = new HashMap<>();
        lines.stream().map(OpeningLineRequest::id).filter(Objects::nonNull).forEach(i -> idUses.merge(i, 1, Integer::sum));
        return lines.stream().map(l -> {
            if (!costHidden(l)) {
                return l;
            }
            Saved own = l.id() == null || idUses.get(l.id()) > 1 ? null : byId.get(l.id());
            if (own != null && !own.bonus() && own.productId() == l.productId()) {
                return l.withCost(own.cost());
            }
            Set<String> costs = byBatch.getOrDefault(l.productId() + "|" + BatchNumbers.effectiveKey(l.batchNumber(), false), Set.of());
            return costs.size() == 1 ? l.withCost(costs.iterator().next()) : l;
        }).toList();
    }

    /** Tannarx yuborilmagan; yangilanishdan oldin ochilgan sahifa esa yashirin tannarx oʻrniga «0» yuboradi — u ham shu. */
    private static boolean costHidden(OpeningLineRequest l) {
        return !l.bonus() && (l.cost() == null || new java.math.BigDecimal(l.cost()).signum() == 0);
    }

    private void replaceLines(long docId, long warehouseId, List<OpeningLineRequest> lines, String fileName) {
        jdbc.sql("DELETE FROM opening_balance_line WHERE opening_id = :id").param("id", docId).update();
        insertLines(docId, warehouseId, lines);
        if (fileName != null) {
            jdbc.sql("UPDATE opening_balance SET source = 'IMPORT', file_name = :f, updated_at = now(), version = version + 1 WHERE id = :id")
                    .param("f", fileName.isBlank() ? null : fileName.strip())
                    .param("id", docId)
                    .update();
        }
    }

    record ProductRef(long id, String code, String name, boolean controlled) {}

    record ZoneRef(long id, String name, ZoneType type, boolean sellable, boolean controlled) {}

    /** Ombordagi faol zonalar. */
    List<ZoneRef> zones(long warehouseId) {
        return jdbc.sql("SELECT id, name, type, sellable, controlled FROM zone WHERE warehouse_id = :w AND active ORDER BY id")
                .param("w", warehouseId)
                .query((rs, n) -> new ZoneRef(rs.getLong("id"), rs.getString("name"), ZoneType.valueOf(rs.getString("type")),
                        rs.getBoolean("sellable"), rs.getBoolean("controlled")))
                .list();
    }

    /**
     * Qatorlarni tekshirish va yozish. Xato bo'lsa — {@link YuzplusException} (qator raqami bilan); chaqiruvchi tranzaksiyasi
     * qaytariladi. Import ham shu tekshiruvdan o'tadi.
     */
    private void insertLines(long docId, long warehouseId, List<OpeningLineRequest> requested) {
        List<OpeningLineRequest> lines = withExpiry(requested);
        List<String> errors = validate(warehouseId, lines);
        if (!errors.isEmpty()) {
            throw YuzplusException.badRequest("opening.lineInvalid", errors.getFirst());
        }
        int no = 0;
        for (OpeningLineRequest l : lines) {
            no++;
            jdbc.sql("""
                    INSERT INTO opening_balance_line (opening_id, line_no, product_id, zone_id, batch_number, produced_on, expiry_date, cost,
                                                      bonus, qty)
                    VALUES (:doc, :no, :p, :z, :bn, :prod, :exp, :cost, :bonus, :q)""")
                    .param("doc", docId)
                    .param("no", no)
                    .param("p", l.productId())
                    .param("z", l.zoneId())
                    .param("bn", BatchNumbers.display(l.batchNumber()).orElseThrow())
                    .param("prod", l.producedOn() == null ? null : Date.valueOf(l.producedOn()))
                    .param("exp", Date.valueOf(l.expiryDate()))
                    .param("cost", l.bonus() ? Money.ZERO.amount() : Money.of(l.cost()).amount())
                    .param("bonus", l.bonus())
                    .param("q", l.qty())
                    .update();
        }
    }

    /** KS4: «Partiya va muddat» moduli oʻchiq kompaniyada muddatsiz qator — {@link Expiry#NONE}; yoqiq boʻlsa muddat majburiy. */
    private List<OpeningLineRequest> withExpiry(List<OpeningLineRequest> lines) {
        if (lines.stream().allMatch(l -> l.expiryDate() != null) || features.isOn(CompanyModule.BATCH_EXPIRY)) {
            return lines;
        }
        return lines.stream().map(l -> l.expiryDate() != null ? l : new OpeningLineRequest(l.productId(), l.zoneId(), l.batchNumber(),
                l.producedOn(), Expiry.NONE, l.cost(), l.bonus(), l.qty(), l.id())).toList();
    }

    /**
     * Qatorlar qoidalari. Qaytaradi: «N-qator: sabab» ko'rinishidagi xatolar (bo'sh — hammasi to'g'ri).
     * <ul>
     *   <li>mahsulot faol, zona shu omborning faol zonasi;</li>
     *   <li>nazoratdagi mahsulot sotuvga ochiq zonada bo'lsa — faqat Seyf (SPEC 6-8);</li>
     *   <li>ishlab chiqarilgan sana ≤ yaroqlilik;</li>
     *   <li>bir hujjatda (mahsulot, partiya, zona) takrorlanmaydi; bir partiya — bitta yaroqlilik, tannarx va bonus belgisi.</li>
     * </ul>
     */
    List<String> validate(long warehouseId, List<OpeningLineRequest> requested) {
        return validate(warehouseId, requested, Map.of());
    }

    /**
     * {@code pending} — hali bazada yoʻq (shu koʻchirishda yaratiladigan, vaqtinchalik manfiy id) mahsulotlar: qolgan qoidalar ular uchun
     * ham xuddi qoʻllashdagidek ishlaydi (takror, bir partiya — bitta yaroqlilik, nazoratdagi — faqat Seyf).
     */
    List<String> validate(long warehouseId, List<OpeningLineRequest> requested, Map<Long, ProductRef> pending) {
        List<OpeningLineRequest> lines = withExpiry(requested);
        List<String> errors = new ArrayList<>();
        if (lines.size() > OpeningModels.MAX_LINES) {
            errors.add("qatorlar soni " + OpeningModels.MAX_LINES + " dan oshmasin");
            return errors;
        }
        Map<Long, ProductRef> products = products(lines.stream().map(OpeningLineRequest::productId).filter(Objects::nonNull)
                .filter(id -> id > 0).distinct().toList());
        pending.forEach((id, ref) -> {
            if (id < 0) {
                products.put(id, ref);
            }
        });
        Map<Long, ZoneRef> zones = new HashMap<>();
        zones(warehouseId).forEach(z -> zones.put(z.id(), z));
        Set<String> seen = new HashSet<>();
        Map<String, String> batchSignature = new HashMap<>();
        int no = 0;
        for (OpeningLineRequest l : lines) {
            no++;
            ProductRef p = products.get(l.productId());
            if (p == null) {
                errors.add(no + "-qator: mahsulot topilmadi yoki nofaol");
                continue;
            }
            ZoneRef z = zones.get(l.zoneId());
            if (z == null) {
                errors.add(no + "-qator: zona bu omborda yo'q yoki nofaol");
                continue;
            }
            if (p.controlled() && z.sellable() && !z.controlled()) {
                errors.add(no + "-qator: " + p.name() + " nazoratdagi — faqat Seyf zonasiga");
            }
            if (l.expiryDate() == null) {
                errors.add(no + "-qator: yaroqlilik sanasi kiritilmagan");
                continue;
            }
            if (l.producedOn() != null && l.producedOn().isAfter(l.expiryDate())) {
                errors.add(no + "-qator: ishlab chiqarilgan sana yaroqlilikdan keyin");
            }
            if (l.qty() == null || l.qty() < 1 || l.qty() > OpeningModels.MAX_QTY) {
                errors.add(no + "-qator: soni 1 dan " + OpeningModels.MAX_QTY + " gacha");
            }
            if (l.cost() == null && !l.bonus()) {
                errors.add(texts.getIn(Texts.requestLocale(), "opening.costRequired", String.valueOf(no)));
                continue;
            }
            Money cost;
            try {
                cost = l.bonus() ? Money.ZERO : Money.of(l.cost());
            } catch (RuntimeException e) {
                errors.add(no + "-qator: tannarx noto'g'ri");
                continue;
            }
            if (cost.isNegative()) {
                errors.add(no + "-qator: tannarx manfiy bo'lmaydi");
            }
            String bad = problemText(no, BatchNumbers.problem(l.batchNumber(), l.bonus()));
            if (bad != null) {
                errors.add(bad);
                continue;
            }
            // Kalit — omborda yaratiladigan partiya nomi (bonus: «X» va «X-B» — bitta «X-B»), solishtirish kaliti (BatchKeys) bilan
            String batch = BatchNumbers.effectiveKey(l.batchNumber(), l.bonus());
            if (!seen.add(p.id() + "|" + batch + "|" + z.id())) {
                errors.add(texts.getIn(Texts.requestLocale(), "opening.batch.twice", String.valueOf(no), p.code(), BatchNumbers.display(l.batchNumber()).orElseThrow(), z.name()));
            }
            String prev = batchSignature.putIfAbsent(p.id() + "|" + batch, signature(l.expiryDate(), l.producedOn(), cost, l.bonus()));
            if (prev != null && !prev.equals(signature(l.expiryDate(), l.producedOn(), cost, l.bonus()))) {
                errors.add(texts.getIn(Texts.requestLocale(), "opening.batch.signature", String.valueOf(no), BatchNumbers.display(l.batchNumber()).orElseThrow()));
            }
        }
        return errors;
    }

    /** Partiya raqami muammosi — foydalanuvchi tilida («N-qator: sabab»); muammo boʻlmasa null. */
    private String problemText(int lineNo, BatchNumbers.Problem p) {
        if (p == null) {
            return null;
        }
        Object[] args = new Object[p.args().length + 1];
        args[0] = String.valueOf(lineNo);
        System.arraycopy(p.args(), 0, args, 1, p.args().length);
        return texts.getIn(Texts.requestLocale(), p.key(), args);
    }

    /** Bir partiya — bitta yaroqlilik, ishlab chiqarilgan sana, tannarx va bonus belgisi (saqlashda ham, oʻtkazishda ham). */
    private static String signature(LocalDate expiry, LocalDate produced, Money cost, boolean bonus) {
        return expiry + "|" + produced + "|" + cost.amount().stripTrailingZeros().toPlainString() + "|" + bonus;
    }

    Map<Long, ProductRef> products(List<Long> ids) {
        Map<Long, ProductRef> m = new HashMap<>();
        if (ids.isEmpty()) {
            return m;
        }
        jdbc.sql("SELECT id, code, name, controlled FROM product WHERE id IN (:ids) AND active")
                .param("ids", ids)
                .query((rs, n) -> m.put(rs.getLong("id"), new ProductRef(rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                        rs.getBoolean("controlled"))))
                .list();
        return m;
    }

    private String branchCode(Actor actor, long branchId) {
        return jdbc.sql("SELECT code FROM branch WHERE id = :b AND active")
                .param("b", branchId)
                .query(String.class)
                .optional()
                .filter(c -> actor.canAccessBranch(branchId))
                .orElseThrow(() -> YuzplusException.badRequest("employee.branchUnknown"));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** BQ tarixi — audit jurnalidan (eng eskisi birinchi). Kirish huquqi — controllerda {@code find} bilan tekshiriladi. */
    @Transactional(readOnly = true)
    List<OpeningModels.OpeningHistoryEvent> history(long id) {
        return jdbc.sql("""
                SELECT a.occurred_at, e.full_name AS employee, a.action, a.reason
                FROM audit_log a LEFT JOIN employee e ON e.id = a.employee_id
                WHERE a.entity_type = 'opening_balance' AND a.entity_id = :id
                ORDER BY a.occurred_at, a.id""")
                .param("id", String.valueOf(id))
                .query((rs, n) -> new OpeningModels.OpeningHistoryEvent(rs.getTimestamp("occurred_at").toInstant(), rs.getString("employee"),
                        rs.getString("action"), rs.getString("reason")))
                .list();
    }
}
