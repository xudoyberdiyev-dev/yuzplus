package uz.yuzplus.purchasing.receipt;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.finance.ReceiptAdvances;
import uz.yuzplus.inventory.BatchKeys;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockLedger.DocRef;
import uz.yuzplus.inventory.StockLedger.Move;
import uz.yuzplus.inventory.StockReservations;
import uz.yuzplus.inventory.ZoneType;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.purchasing.receipt.ReceiptModels.AcceptLine;
import uz.yuzplus.purchasing.receipt.ReceiptModels.DiffReason;
import uz.yuzplus.purchasing.receipt.ReceiptModels.DiscountKind;
import uz.yuzplus.purchasing.receipt.ReceiptModels.PaymentType;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptDetail;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptLine;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptLineRequest;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptFacet;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptFilter;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptKpi;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptPage;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptRequest;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptStatus;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptStatusCount;
import uz.yuzplus.purchasing.receipt.ReceiptModels.ReceiptSummary;
import uz.yuzplus.purchasing.receipt.ReceiptModels.Resolution;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.ClientRequests;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Expiry;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.QtyScales;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.text.NumberList;
import uz.yuzplus.shared.text.SearchText;

/**
 * KR — kirim (SPEC 5.1). Qoralama (qoldiq va qarzga ta'sir qilmaydi) → Qabul qilindi (Ombor mudiri sanaydi; tovar Qabul
 * zonasida, sotuvga yopiq) → O'tkazildi (saqlash zonalariga, shikastlangani Karantinga; qarz va to'lov kuni yoziladi).
 * Har o'tish — bitta tranzaksiya: hujjat + partiyalar + ombor jurnali + qarz jurnali + audit.
 */
@Service
class Receipts {

    static final String DOC_TYPE = "KR";
    static final String BNS_TYPE = "BNS";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final SystemSettings settings;
    private final StockLedger stock;
    private final StockReservations reservations;
    private final PartyLedger parties;
    private final ReceiptAdvances advances;
    private final AuditLog audit;
    private final DocumentSequenceService numbers;
    private final Clock clock;
    private final ExpectedReceiptLinks kkLinks;
    private final SupplierBonuses bonuses;
    private final Notifications notifications;

    private final Features features;
    private final QtyScales qtyScales;

    /** MK1: kirim bekor qilinsa — uning markirovka kodlari ham bekor qilinadi. */
    private final uz.yuzplus.inventory.MarkingCodes markingCodes;
    private final ClientRequests clientRequests;

    Receipts(JdbcClient jdbc, StockLedger stock, PartyLedger parties, AuditLog audit, DocumentSequenceService numbers, Clock clock,
            SupplierBonuses bonuses, Notifications notifications, ExpectedReceiptLinks kkLinks, SystemSettings settings, Features features,
            QtyScales qtyScales, uz.yuzplus.inventory.MarkingCodes markingCodes, ClientRequests clientRequests,
            StockReservations reservations, ReceiptAdvances advances) {
        this.advances = advances;
        this.reservations = reservations;
        this.clientRequests = clientRequests;
        this.markingCodes = markingCodes;
        this.features = features;
        this.qtyScales = qtyScales;
        this.settings = settings;
        this.kkLinks = kkLinks;
        this.bonuses = bonuses;
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.stock = stock;
        this.parties = parties;
        this.audit = audit;
        this.numbers = numbers;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    // ===== O'qish =====

    /** Chegirma (bonus) summasi: SUM — qiymat, PERCENT — qarzdan (o'tkazilmagan bo'lsa qatorlar summasidan) foiz, HALF_UP. */
    private static final String BONUS_SQL = " CASE r.discount_kind WHEN 'SUM' THEN r.discount_value"
            + " WHEN 'PERCENT' THEN round(coalesce(r.debt_amount, t.amount, 0) * r.discount_value / 100, 2) END ";
    private static final String LINES_SQL = " LEFT JOIN (SELECT rl.receipt_id, count(*) AS lines, sum(rl.qty + rl.bonus_qty) AS qty,"
            + " sum(rl.bonus_qty) AS bonus_qty, sum(yuzplus_scaled_amount(rl.price, rl.qty, u.scale)) AS amount FROM receipt_line rl"
            + " JOIN product p ON p.id = rl.product_id JOIN unit u ON u.id = p.unit_id GROUP BY rl.receipt_id) t ON t.receipt_id = r.id";

    @Transactional(readOnly = true)
    ReceiptPage list(Actor actor, ReceiptFilter f, int page, int size, boolean prices) {
        // Doira: filial (va tanlangan filial) — kartalar va filtr variantlari shu doirada
        StringBuilder scope = new StringBuilder(" WHERE true");
        Map<String, Object> params = new HashMap<>();
        if (!actor.allBranches()) {
            scope.append(" AND r.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (f.branchId() != null) {
            scope.append(" AND r.branch_id = :b");
            params.put("b", f.branchId());
        }
        StringBuilder where = new StringBuilder(scope);
        if (!f.supplierIds().isEmpty()) {
            where.append(" AND r.supplier_id IN (:sups)");
            params.put("sups", f.supplierIds());
        }
        if (!f.warehouseIds().isEmpty()) {
            where.append(" AND r.warehouse_id IN (:whs)");
            params.put("whs", f.warehouseIds());
        }
        if (f.from() != null) {
            where.append(" AND r.receipt_date >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null || f.from() != null) {
            where.append(" AND r.receipt_date <= :to");
            params.put("to", f.to() != null ? f.to() : f.from());
        }
        String nq = SearchText.normalize(f.q());
        if (!nq.isEmpty()) {
            // Raqam, yuk xati, kim nomiga yoki YB nomi — lotin/kirill farqsiz (counterparty.search_text)
            where.append(" AND (r.number ILIKE :q ESCAPE '\\' OR r.invoice_number ILIKE :q ESCAPE '\\' OR r.factura_number ILIKE :q ESCAPE '\\' OR ow.full_name ILIKE :q ESCAPE '\\' OR (true");
            String[] parts = nq.split(" ");
            for (int i = 0; i < parts.length && i < 8; i++) {
                where.append(" AND c.search_text LIKE :w").append(i).append(" ESCAPE '\\'");
                params.put("w" + i, "%" + SearchText.likeEscape(parts[i]) + "%");
            }
            where.append("))");
            params.put("q", "%" + SearchText.likeEscape(f.q().strip()) + "%");
        }
        String from = " FROM receipt r JOIN counterparty c ON c.id = r.supplier_id LEFT JOIN employee ow ON ow.id = r.owner_id";
        List<ReceiptStatusCount> statuses = new ArrayList<>();
        Map<String, Long> byStatus = new HashMap<>();
        record Cnt(String status, long cnt) {}
        jdbc.sql("SELECT r.status, count(*) AS cnt" + from + where + " GROUP BY r.status").params(params).query(Cnt.class).list()
                .forEach(c -> byStatus.put(c.status(), c.cnt()));
        statuses.add(new ReceiptStatusCount(null, byStatus.values().stream().mapToLong(Long::longValue).sum()));
        for (ReceiptStatus st : ReceiptStatus.values()) {
            statuses.add(new ReceiptStatusCount(st, byStatus.getOrDefault(st.name(), 0L)));
        }
        StringBuilder listWhere = new StringBuilder(where);
        if (f.status() != null) {
            listWhere.append(" AND r.status = :s");
            params.put("s", f.status().name());
        }
        long total = f.status() == null ? statuses.getFirst().count() : byStatus.getOrDefault(f.status().name(), 0L);
        String dir = f.desc() ? " DESC" : " ASC";
        String order = switch (f.sort()) {
            case CREATED -> " ORDER BY r.created_at DESC, r.id DESC";
            case NUMBER -> " ORDER BY r.number" + dir + ", r.id" + dir;
            case DATE -> " ORDER BY r.receipt_date" + dir + ", r.number" + dir + ", r.id" + dir;
            case AMOUNT -> " ORDER BY coalesce(r.debt_amount, t.amount, 0)" + dir + ", r.id" + dir;
            case DUE -> " ORDER BY r.due_date" + dir + " NULLS LAST, r.id" + dir;
        };
        String cols = """
                SELECT r.id, r.number, r.branch_id, w.name AS warehouse, r.supplier_id, c.name AS supplier, r.receipt_date, r.invoice_number,
                       r.status, coalesce(t.lines, 0) AS lines, coalesce(t.qty, 0) AS qty, coalesce(t.bonus_qty, 0) AS bonus_qty, t.amount,
                       r.due_date, r.prepaid, r.debt_amount, e.full_name AS created_by, r.created_at, r.payment_type, ow.full_name AS owner,
                       r.from_bonus, r.discount_date, r.cancel_reason,
                       (r.status = 'POSTED' AND coalesce(r.debt_amount, 0) > 0 AND (SELECT coalesce(sum(pl.amount), 0) FROM party_ledger pl
                            WHERE (pl.doc_type = 'KR' AND pl.doc_id = r.id AND pl.applies_doc_type IS NULL)
                               OR (pl.applies_doc_type = 'KR' AND pl.applies_doc_id = r.id)) <= 0) AS paid,
                       EXISTS (SELECT 1 FROM supplier_bonus sb WHERE sb.receipt_id = r.id) AS bonus_confirmed,""";
        List<ReceiptSummary> items = jdbc.sql(cols + BONUS_SQL + "AS bonus_amount" + from
                        + " JOIN warehouse w ON w.id = r.warehouse_id JOIN employee e ON e.id = r.created_by" + LINES_SQL + listWhere + order
                        + " LIMIT :l OFFSET :o")
                .params(params)
                .param("l", size)
                .param("o", (long) page * size)
                .query((rs, n) -> {
                    BigDecimal debt = rs.getBigDecimal("debt_amount");
                    BigDecimal amount = debt != null ? debt : rs.getBigDecimal("amount");
                    BigDecimal bonus = rs.getBigDecimal("bonus_amount");
                    return new ReceiptSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("warehouse"),
                            rs.getLong("supplier_id"), rs.getString("supplier"), rs.getDate("receipt_date").toLocalDate(),
                            rs.getString("invoice_number"), ReceiptStatus.valueOf(rs.getString("status")), rs.getInt("lines"), rs.getLong("qty"),
                            prices && amount != null ? new Money(amount).toString() : null, localDate(rs.getDate("due_date")),
                            rs.getBoolean("prepaid"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                            PaymentType.valueOf(rs.getString("payment_type")), rs.getString("owner"), rs.getBoolean("from_bonus"),
                            rs.getLong("bonus_qty"), prices && bonus != null ? new Money(bonus).toString() : null,
                            localDate(rs.getDate("discount_date")), rs.getBoolean("bonus_confirmed"), rs.getString("cancel_reason"),
                            rs.getBoolean("paid"));
                })
                .list();
        boolean manyBranches = actor.allBranches() && f.branchId() == null;
        List<ReceiptFacet> suppliers = jdbc.sql("SELECT c.id, c.name, count(*) AS cnt FROM receipt r JOIN counterparty c ON c.id = r.supplier_id"
                        + scope + " GROUP BY c.id, c.name ORDER BY c.name")
                .params(params)
                .query((rs, n) -> new ReceiptFacet(rs.getLong("id"), rs.getString("name"), rs.getLong("cnt")))
                .list();
        List<ReceiptFacet> warehouses = jdbc.sql("""
                        SELECT w.id, w.name, b.code, count(*) AS cnt FROM receipt r JOIN warehouse w ON w.id = r.warehouse_id
                        JOIN branch b ON b.id = r.branch_id""" + scope + " GROUP BY w.id, w.name, b.code ORDER BY w.name, b.code")
                .params(params)
                .query((rs, n) -> new ReceiptFacet(rs.getLong("id"),
                        manyBranches ? rs.getString("name") + " · " + rs.getString("code") : rs.getString("name"), rs.getLong("cnt")))
                .list();
        LocalDate today = today();
        record KpiRow(long drafts, long oldDrafts, long accepted, BigDecimal expectedBonus, long expectedBonusDocs, long bonusGoodsMonth) {}
        String posted = " FILTER (WHERE r.status = 'POSTED' AND sb.id IS NULL AND r.discount_kind IS NOT NULL)";
        KpiRow k = jdbc.sql("SELECT count(*) FILTER (WHERE r.status = 'DRAFT') AS drafts,"
                        + " count(*) FILTER (WHERE r.status = 'DRAFT' AND r.receipt_date < :old) AS old_drafts,"
                        + " count(*) FILTER (WHERE r.status = 'ACCEPTED') AS accepted,"
                        + " coalesce(sum(" + BONUS_SQL + ")" + posted + ", 0) AS expected_bonus,"
                        + " count(*)" + posted + " AS expected_bonus_docs,"
                        + " coalesce(sum(t.bonus_qty) FILTER (WHERE r.status = 'POSTED' AND r.receipt_date >= :month), 0) AS bonus_goods_month"
                        + " FROM receipt r LEFT JOIN supplier_bonus sb ON sb.receipt_id = r.id" + LINES_SQL + scope)
                .params(params)
                .param("old", today.minusDays(3))
                .param("month", today.withDayOfMonth(1))
                .query(KpiRow.class)
                .single();
        ReceiptKpi kpi = new ReceiptKpi(k.drafts(), k.oldDrafts(), k.accepted(), prices ? new Money(k.expectedBonus()).toString() : null,
                k.expectedBonusDocs(), k.bonusGoodsMonth());
        return new ReceiptPage(items, total, page, size, statuses, suppliers, warehouses, kpi);
    }

    /** Hujjat tarixi — audit jurnalidan (eng eskisi birinchi). Kirish huquqi — {@link #find} bilan tekshiriladi. */
    @Transactional(readOnly = true)
    List<ReceiptModels.ReceiptHistoryEvent> history(long id) {
        return jdbc.sql("""
                SELECT a.occurred_at, e.full_name AS employee, a.action, a.reason
                FROM audit_log a LEFT JOIN employee e ON e.id = a.employee_id
                WHERE a.entity_type = 'receipt' AND a.entity_id = :id
                ORDER BY a.occurred_at, a.id""")
                .param("id", String.valueOf(id))
                .query((rs, n) -> new ReceiptModels.ReceiptHistoryEvent(rs.getTimestamp("occurred_at").toInstant(), rs.getString("employee"),
                        rs.getString("action"), rs.getString("reason")))
                .list();
    }

    @Transactional(readOnly = true)
    Optional<ReceiptDetail> find(long id, Actor actor, boolean prices) {
        record HeadRow(long id, String number, long branchId, long warehouseId, String warehouse, long supplierId, String supplier,
                Date receiptDate, String invoiceNumber, Date invoiceDate, String paymentType, Date dueDate, boolean dueManual, Long ownerId,
                String owner, boolean prepaid, boolean fromBonus, String discountKind, BigDecimal discountValue, Date discountDate, String note, String status,
                String resolution, BigDecimal debtAmount, String createdBy, Timestamp createdAt, String acceptedBy, Timestamp acceptedAt,
                String postedBy, Timestamp postedAt, String cancelledBy, Timestamp cancelledAt, String cancelReason, String facturaNumber) {}
        Optional<HeadRow> head = jdbc.sql("""
                SELECT r.id, r.number, r.branch_id, r.warehouse_id, w.name AS warehouse, r.supplier_id, c.name AS supplier, r.receipt_date,
                       r.invoice_number, r.invoice_date, r.payment_type, r.due_date, r.due_manual, r.owner_id, ow.full_name AS owner, r.prepaid, r.from_bonus,
                       r.discount_kind, r.discount_value, r.discount_date, r.note, r.status, r.resolution, r.debt_amount,
                       cb.full_name AS created_by, r.created_at, ab.full_name AS accepted_by, r.accepted_at, pb.full_name AS posted_by,
                       r.posted_at, xb.full_name AS cancelled_by, r.cancelled_at, r.cancel_reason, r.factura_number
                FROM receipt r
                JOIN warehouse w ON w.id = r.warehouse_id
                JOIN counterparty c ON c.id = r.supplier_id
                JOIN employee cb ON cb.id = r.created_by
                LEFT JOIN employee ow ON ow.id = r.owner_id
                LEFT JOIN employee ab ON ab.id = r.accepted_by
                LEFT JOIN employee pb ON pb.id = r.posted_by
                LEFT JOIN employee xb ON xb.id = r.cancelled_by
                WHERE r.id = :id""")
                .param("id", id)
                .query(HeadRow.class)
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()));
        if (head.isEmpty()) {
            return Optional.empty();
        }
        HeadRow h = head.get();
        List<LineRow> rows = lines(id);
        Money amount = Money.ZERO;
        Money actual = Money.ZERO;
        boolean priced = true;
        boolean anyPriced = false;
        long qty = 0;
        long bonus = 0;
        boolean diff = false;
        List<ReceiptLine> out = new ArrayList<>();
        Money damaged = Money.ZERO;
        QtyScales.Scales sc = qtyScales.of(rows.stream().map(LineRow::productId).toList());
        for (LineRow l : rows) {
            qty += l.qty();
            bonus += l.bonusQty();
            if (l.price() == null) {
                priced = false;
            } else {
                anyPriced = true;
                Money p = new Money(l.price());
                amount = amount.plus(sc.amount(p, l.productId(), l.qty()));
                if (l.receivedQty() != null) {
                    actual = actual.plus(sc.amount(p, l.productId(), l.receivedQty() + l.damagedQty()));
                    damaged = damaged.plus(sc.amount(p, l.productId(), l.damagedQty()));
                }
            }
            diff |= l.hasDiff();
            out.add(new ReceiptLine(l.id(), l.lineNo(), l.productId(), l.code(), l.name(), l.manufacturer(), l.controlled(), l.marked(),
                    l.vatRate().stripTrailingZeros().toPlainString(), l.batchNumber(), localDate(l.producedOn()),
                    l.expiryDate().toLocalDate(), l.zoneId(), l.zone(), ZoneType.valueOf(l.zoneType()), l.qty(), l.bonusQty(),
                    prices && l.price() != null ? new Money(l.price()).toString() : null, l.receivedQty(), l.damagedQty(),
                    l.diffReason() == null ? null : DiffReason.valueOf(l.diffReason()), l.batch(), l.bonusBatch()));
        }
        boolean accepted = !rows.isEmpty() && rows.getFirst().receivedQty() != null;
        String balance = prices ? parties.balance(h.branchId(), h.supplierId(), Side.SUPPLIER).toString() : null;
        String bonusBalance = prices ? bonuses.balance(h.branchId(), h.supplierId()).toString() : null;
        record Bns(String number, BigDecimal amount, Timestamp createdAt) {}
        Optional<Bns> bns = jdbc.sql("SELECT number, amount, created_at FROM supplier_bonus WHERE receipt_id = :id").param("id", id).query(Bns.class).optional();
        Optional<KkRef> kk = jdbc.sql("SELECT k.id, k.number FROM receipt r JOIN expected_receipt k ON k.id = r.expected_receipt_id WHERE r.id = :id")
                .param("id", id).query(KkRef.class).optional();
        return Optional.of(new ReceiptDetail(h.id(), h.number(), h.branchId(), h.warehouseId(), h.warehouse(), h.supplierId(), h.supplier(),
                h.receiptDate().toLocalDate(), h.invoiceNumber(), localDate(h.invoiceDate()), PaymentType.valueOf(h.paymentType()),
                localDate(h.dueDate()), h.dueManual(), h.ownerId(), h.owner(), h.prepaid(), h.fromBonus(),
                h.discountKind() == null ? null : DiscountKind.valueOf(h.discountKind()),
                h.discountValue() == null ? null : new Money(h.discountValue()).toString(), localDate(h.discountDate()), h.note(),
                ReceiptStatus.valueOf(h.status()), h.resolution() == null ? null : Resolution.valueOf(h.resolution()), prices, anyPriced,
                prices && priced && !rows.isEmpty() ? amount.toString() : null, prices && priced && accepted ? actual.toString() : null,
                prices && h.debtAmount() != null ? new Money(h.debtAmount()).toString() : null,
                prices && h.debtAmount() != null && "POSTED".equals(h.status()) ? parties.docOpen(DOC_TYPE, id).toString() : null,
                balance, bonusBalance,
                bns.map(Bns::number).orElse(null), prices ? bns.map(b -> new Money(b.amount()).toString()).orElse(null) : null,
                bns.map(b -> b.createdAt().toInstant()).orElse(null),
                jdbc.sql("SELECT reason FROM supplier_bonus_decline WHERE receipt_id = :id").param("id", id).query(String.class).optional()
                        .orElse(null),
                qty, bonus, diff, h.createdBy(),
                h.createdAt().toInstant(), h.acceptedBy(), instant(h.acceptedAt()), h.postedBy(), instant(h.postedAt()), h.cancelledBy(),
                instant(h.cancelledAt()), h.cancelReason(), out, h.facturaNumber(), kk.map(KkRef::id).orElse(null),
                kk.map(KkRef::number).orElse(null), prices && damaged.isPositive() ? damaged.toString() : null,
                prices ? advances.openAdvance(h.branchId(), h.supplierId()).toString() : null));
    }

    private record KkRef(long id, String number) {}

    record LineRow(long id, int lineNo, long productId, String code, String name, boolean controlled, boolean marked, String manufacturer,
            BigDecimal vatRate, String batchNumber, Date producedOn,
            Date expiryDate, long zoneId, String zone, String zoneType, int qty, int bonusQty, BigDecimal price, Integer receivedQty,
            Integer damagedQty, String diffReason, Long batchId, String batch, Long bonusBatchId, String bonusBatch) {

        boolean hasDiff() {
            return receivedQty != null && (receivedQty + damagedQty != qty || damagedQty > 0);
        }
    }

    private List<LineRow> lines(long receiptId) {
        return jdbc.sql("""
                SELECT l.id, l.line_no, l.product_id, p.code, p.name, p.controlled, p.marked, m.name AS manufacturer, p.vat_rate, l.batch_number, l.produced_on, l.expiry_date, l.zone_id,
                       z.name AS zone, z.type AS zone_type, l.qty, l.bonus_qty, l.price, l.received_qty, l.damaged_qty, l.diff_reason,
                       l.batch_id, b.number AS batch, l.bonus_batch_id, bb.number AS bonus_batch
                FROM receipt_line l JOIN product p ON p.id = l.product_id JOIN zone z ON z.id = l.zone_id
                LEFT JOIN manufacturer m ON m.id = p.manufacturer_id
                LEFT JOIN batch b ON b.id = l.batch_id LEFT JOIN batch bb ON bb.id = l.bonus_batch_id
                WHERE l.receipt_id = :id ORDER BY l.line_no""")
                .param("id", receiptId)
                .query(LineRow.class)
                .list();
    }

    // ===== Qoralama =====

    /** Partiya raqami eng uzun — «-B» qoʻshimchasiga joy bilan (batch.number VARCHAR(64)). */
    private static final int BATCH_MAX = 60;

    /** Saqlanadigan raqam ({@link BatchKeys#written}); faqat koʻrinmas belgilar, boshqaruv belgisi yoki juda uzun — xato. */
    private static String batchNumber(int lineNo, String raw) {
        return BatchKeys.written(raw).filter(n -> n.length() <= BATCH_MAX)
                .orElseThrow(() -> YuzplusException.badRequest("receipt.batchInvalid", lineNo, BATCH_MAX));
    }

    /** Qatorlar partiya raqamining saqlanadigan shakli bilan — takror tekshiruvi ham, bazaga yozish ham shu shakldan. */
    private static List<ReceiptLineRequest> normalized(List<ReceiptLineRequest> lines) {
        List<ReceiptLineRequest> out = new ArrayList<>();
        for (ReceiptLineRequest l : lines) {
            out.add(new ReceiptLineRequest(l.productId(), batchNumber(out.size() + 1, l.batchNumber()), l.producedOn(), l.expiryDate(), l.zoneId(),
                    l.qty(), l.bonusQty(), l.price()));
        }
        return out;
    }

    /**
     * Bir kirimda bir mahsulotning bir partiyasi ikki qatorda boʻlmasin — kalit ({@link BatchKeys}) boʻyicha, qator yaratadigan
     * partiyalar nomi bilan: asosiy «X» va bonus soni boʻlsa «X-B» (bonus balansdan kirimda faqat «X-B»).
     */
    private static void checkBatchOnce(Set<String> seen, int lineNo, long productId, String number, boolean hasBonus, boolean fromBonus) {
        Set<String> own = new HashSet<>();
        if (!fromBonus) {
            own.add(productId + "|" + BatchKeys.key(number));
        }
        if (fromBonus || hasBonus) {
            own.add(productId + "|" + BatchKeys.bonusKey(number));
        }
        for (String k : own) {
            if (!seen.add(k)) {
                throw YuzplusException.badRequest("receipt.duplicateBatch", lineNo);
            }
        }
    }

    @Transactional
    long create(Actor actor, ReceiptRequest r, boolean pricesVisible) {
        return create(actor, r, pricesVisible, true, null);
    }

    /** {@code softCheck=false} — kutilgan kirimdan (KK): faqat qattiq taqiq (KR1.1), ogohlantirishsiz. */
    @Transactional
    long create(Actor actor, ReceiptRequest r, boolean pricesVisible, boolean softCheck, Long expectedReceiptId) {
        Place place = place(actor, r.warehouseId());
        Optional<Long> again = replay(actor, r, pricesVisible, expectedReceiptId);
        if (again.isPresent()) {
            return again.get();
        }
        checkSupplier(r.supplierId(), place.branchId());
        checkHeader(r);
        checkDuplicateInvoice(null, place.branchId(), r.supplierId(), r.facturaNumber(), r.invoiceNumber(), expectedReceiptId);
        List<ReceiptLineRequest> lines = normalized(r.lines());
        List<String> similar = softCheck ? similarReceipts(null, place.branchId(), r.supplierId(), lines) : List.of();
        String number = numbers.next(DocumentPrefix.KR, place.branchCode()).toString();
        long id = jdbc.sql("""
                INSERT INTO receipt (number, branch_id, warehouse_id, supplier_id, receipt_date, payment_type, prepaid, from_bonus, due_date,
                                     created_by, client_request_id)
                VALUES (:n, :b, :w, :s, :d, :pt, :pp, :fb, :due, :by, :crid) RETURNING id""")
                .param("crid", r.clientRequestId())
                .param("n", number)
                .param("b", place.branchId())
                .param("w", r.warehouseId())
                .param("s", r.supplierId())
                .param("d", Date.valueOf(r.receiptDate()))
                .param("pt", r.paymentType().name())
                .param("pp", r.prepaid())
                .param("fb", fromBonus(r))
                .param("due", r.prepaid() || fromBonus(r) ? null : Date.valueOf(r.dueDate() == null ? dueBase(r) : r.dueDate()))
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        writeHeader(id, place.branchId(), r);
        insertLines(id, r.warehouseId(), lines, fromBonus(r), pricesVisible);
        audit.record(AuditEntry.of("receipt.create", "receipt", id).change(null, Map.of("number", number, "lines", r.lines().size())));
        ackSimilar(id, similar, r.duplicateReason());
        return id;
    }

    /**
     * Takror (javob yoʻqolgan) — oʻsha kirim: ikkinchi qoralama yaratilmaydi va xodimga oʻzining birinchi urinishi haqida «oʻxshash
     * kirim bor» deyilmaydi. Pulga yoki tovarga taʼsir qiladigan maydon yoki qator farq qilsa — 409 (zona — faqat qoralamada: qabulda
     * oʻzgartirilishi mumkin; narx — faqat koʻradigan xodimda).
     */
    private Optional<Long> replay(Actor actor, ReceiptRequest r, boolean pricesVisible, Long expectedReceiptId) {
        if (r.clientRequestId() == null) {
            return Optional.empty();
        }
        Map<String, Object> head = ClientRequests.fields("warehouse_id", r.warehouseId(), "supplier_id", r.supplierId(), "receipt_date",
                r.receiptDate(), "invoice_number", ClientRequests.exact(blankToNull(r.invoiceNumber())), "factura_number",
                ClientRequests.exact(blankToNull(r.facturaNumber())), "invoice_date", ClientRequests.exact(r.invoiceDate()), "payment_type",
                r.paymentType(), "prepaid", r.prepaid(), "from_bonus", fromBonus(r), "discount_kind", ClientRequests.exact(r.discountKind()),
                "discount_value", blankToNull(r.discountValue()) == null ? ClientRequests.exact(null) : ClientRequests.amount(r.discountValue()),
                "discount_date", ClientRequests.exact(r.discountDate()), "note", ClientRequests.exact(blankToNull(r.note())),
                "expected_receipt_id", ClientRequests.exact(expectedReceiptId));
        if (!r.prepaid() && !fromBonus(r)) {
            // Toʻlov kuni: kiritilgani — aynan; kiritilmagan — saqlangani ham qoʻlda kiritilmagan
            head.put(r.dueDate() == null ? "due_manual" : "due_date", r.dueDate() == null ? Boolean.FALSE : r.dueDate());
        }
        Optional<Long> found = clientRequests.replay(ClientRequests.Doc.RECEIPT, r.clientRequestId(), actor.employeeId(), head);
        found.ifPresent(id -> {
            // Holat va qatorlar — BITTA soʻrovda (bitta koʻrinish): alohida oʻqilsa, parallel qabul ikki oʻqish orasida tugasa, «qoralama»
            // holati bilan qabulda oʻzgargan zona solishtirilib yolgʻon 409 chiqardi
            List<ReplayLine> rows = jdbc.sql("""
                    SELECT r.status = 'DRAFT' AS draft, l.line_no, l.product_id, l.batch_number, l.produced_on, l.expiry_date, l.qty, l.bonus_qty,
                           l.price, l.zone_id
                    FROM receipt r LEFT JOIN receipt_line l ON l.receipt_id = r.id WHERE r.id = :id ORDER BY l.line_no""")
                    .param("id", id)
                    .query((rs, n) -> {
                        boolean d = rs.getBoolean("draft");
                        if (rs.getObject("line_no") == null) {
                            return new ReplayLine(d, null);
                        }
                        return new ReplayLine(d, lineKey(rs.getLong("product_id"), rs.getString("batch_number"),
                                rs.getDate("produced_on") == null ? null : rs.getDate("produced_on").toLocalDate(), rs.getDate("expiry_date").toLocalDate(),
                                rs.getInt("qty"), rs.getInt("bonus_qty"), pricesVisible ? rs.getBigDecimal("price") : null)
                                + "|" + (d ? rs.getLong("zone_id") : ""));
                    })
                    .list();
            boolean draft = rows.getFirst().draft();
            List<String> stored = rows.stream().map(ReplayLine::key).filter(Objects::nonNull).toList();
            List<String> sent = normalized(r.lines()).stream()
                    .map(l -> lineKey(l.productId(), l.batchNumber(), l.producedOn(), l.expiryDate() == null ? Expiry.NONE : l.expiryDate(), l.qty(),
                            l.bonusQty(), pricesVisible && l.price() != null ? Money.of(l.price()).amount() : null)
                            + "|" + (draft ? l.zoneId() : ""))
                    .toList();
            if (!sent.equals(stored)) {
                throw clientRequests.changed(ClientRequests.Doc.RECEIPT, id);
            }
        });
        return found;
    }

    /** Takror solishtirish qatori: hujjat holati (shu soʻrovdagi) va qator kaliti ({@code null} — qatorsiz hujjat). */
    record ReplayLine(boolean draft, String key) {}

    private static String lineKey(long productId, String batch, LocalDate produced, LocalDate expiry, int qty, int bonusQty, BigDecimal price) {
        return productId + "|" + batch + "|" + produced + "|" + expiry + "|" + qty + "|" + bonusQty + "|" + (price == null ? "" : new Money(price));
    }

    @Transactional
    void update(Actor actor, long id, ReceiptRequest r, boolean pricesVisible) {
        Head h = lock(id, actor);
        requireStatus(h, ReceiptStatus.DRAFT);
        if (kkLinks.linked(id)) {
            throw YuzplusException.conflict("receipt.kkLinkedEdit");
        }
        if (!pricesVisible) {
            boolean priced = jdbc.sql("SELECT EXISTS (SELECT 1 FROM receipt_line WHERE receipt_id = :id AND price IS NOT NULL)")
                    .param("id", id).query(Boolean.class).single();
            if (priced) {
                // Narxni ko'rmaydigan xodim qatorlarni almashtirsa, kiritilgan narxlar yo'qoladi.
                throw YuzplusException.forbidden("receipt.pricesHidden");
            }
        }
        Place place = place(actor, r.warehouseId());
        checkSupplier(r.supplierId(), place.branchId());
        checkHeader(r);
        checkDuplicateInvoice(id, place.branchId(), r.supplierId(), r.facturaNumber(), r.invoiceNumber(), null);
        List<ReceiptLineRequest> lines = normalized(r.lines());
        List<String> similar = similarReceipts(id, place.branchId(), r.supplierId(), lines);
        ackSimilar(id, similar, r.duplicateReason());
        jdbc.sql("""
                UPDATE receipt SET branch_id = :b, warehouse_id = :w, supplier_id = :s, receipt_date = :d, payment_type = :pt, prepaid = :pp,
                       from_bonus = :fb, due_date = coalesce(due_date, :d), updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("b", place.branchId())
                .param("w", r.warehouseId())
                .param("s", r.supplierId())
                .param("d", Date.valueOf(r.receiptDate()))
                .param("pt", r.paymentType().name())
                .param("pp", r.prepaid())
                .param("fb", fromBonus(r))
                .param("id", id)
                .update();
        writeHeader(id, place.branchId(), r);
        jdbc.sql("DELETE FROM receipt_line WHERE receipt_id = :id").param("id", id).update();
        insertLines(id, r.warehouseId(), lines, fromBonus(r), pricesVisible);
        audit.record(AuditEntry.of("receipt.update", "receipt", id).change(null, Map.of("lines", r.lines().size())));
    }

    private void checkHeader(ReceiptRequest r) {
        if (r.receiptDate().isAfter(today())) {
            throw YuzplusException.badRequest("receipt.futureDate");
        }
        if (r.invoiceDate() != null && r.invoiceDate().isAfter(today())) {
            throw YuzplusException.badRequest("receipt.futureDate");
        }
        if ((r.discountKind() == null) != (r.discountValue() == null || r.discountValue().isBlank())) {
            throw YuzplusException.badRequest("receipt.discountIncomplete");
        }
        if (r.discountKind() != null) {
            Money v = Money.of(r.discountValue());
            if (v.isZero() || (r.discountKind() == DiscountKind.PERCENT && v.compareTo(Money.of(100)) > 0)) {
                throw YuzplusException.badRequest("receipt.discountInvalid");
            }
        }
        if (fromBonus(r) && (r.prepaid() || r.discountKind() != null)) {
            throw YuzplusException.badRequest("receipt.bonusConflict");
        }
        if (r.invoiceDate() != null && r.invoiceDate().isAfter(r.receiptDate())) {
            throw YuzplusException.badRequest("receipt.invoiceAfterReceipt");
        }
        if (r.dueDate() != null && r.dueDate().isBefore(dueBase(r))) {
            throw YuzplusException.badRequest("receipt.dueBeforeDate");
        }
    }

    /** To'lov kuni hisoblanadigan sana: hisob-faktura sanasi, yo'q bo'lsa kirim sanasi (egasi qarori 13.11.2026, SPEC 5.1). */
    static LocalDate dueBase(ReceiptRequest r) {
        return r.invoiceDate() != null ? r.invoiceDate() : r.receiptDate();
    }

    /** To'lov kuni: 100% oldindan to'langan — yo'q; aks holda kiritilgani yoki hisob-faktura sanasi + YB sharti (SPEC 5.1). */
    private void writeHeader(long id, long branchId, ReceiptRequest r) {
        LocalDate standard = dueBase(r).plusDays(supplierDays(r.supplierId(), branchId));
        boolean noDebt = r.prepaid() || fromBonus(r);
        LocalDate due = noDebt ? null : (r.dueDate() == null ? standard : r.dueDate());
        boolean manual = !noDebt && r.dueDate() != null && !r.dueDate().equals(standard);
        if (r.ownerId() != null) {
            boolean ok = jdbc.sql("SELECT EXISTS (SELECT 1 FROM employee WHERE id = :e AND status <> 'BLOCKED')")
                    .param("e", r.ownerId()).query(Boolean.class).single();
            if (!ok) {
                throw YuzplusException.badRequest("receipt.ownerUnknown");
            }
        }
        jdbc.sql("""
                UPDATE receipt SET invoice_number = :inv, invoice_date = :invd, due_date = :due, due_manual = :dm, owner_id = :o,
                       discount_kind = :dk, discount_value = :dv, discount_date = :dd, note = :note, factura_number = :fn WHERE id = :id""")
                .param("inv", blankToNull(r.invoiceNumber()))
                .param("fn", blankToNull(r.facturaNumber()))
                .param("invd", r.invoiceDate() == null ? null : Date.valueOf(r.invoiceDate()))
                .param("due", due == null ? null : Date.valueOf(due))
                .param("dm", manual)
                .param("o", r.ownerId())
                .param("dk", r.discountKind() == null ? null : r.discountKind().name())
                .param("dv", r.discountKind() == null ? null : Money.of(r.discountValue()).amount())
                .param("dd", r.discountDate() == null ? null : Date.valueOf(r.discountDate()))
                .param("note", blankToNull(r.note()))
                .param("id", id)
                .update();
    }

    private int supplierDays(long supplierId, long branchId) {
        return jdbc.sql("SELECT supplier_payment_days FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", supplierId)
                .param("b", branchId)
                .query(Integer.class)
                .optional()
                .orElse(0);
    }

    private record ZoneRef(long id, String name, ZoneType type, boolean controlled) {}

    private Map<Long, ZoneRef> zones(long warehouseId) {
        Map<Long, ZoneRef> m = new HashMap<>();
        jdbc.sql("SELECT id, name, type, controlled FROM zone WHERE warehouse_id = :w AND active")
                .param("w", warehouseId)
                .query((rs, n) -> m.put(rs.getLong("id"), new ZoneRef(rs.getLong("id"), rs.getString("name"),
                        ZoneType.valueOf(rs.getString("type")), rs.getBoolean("controlled"))))
                .list();
        return m;
    }

    /** Saqlash zonasi (kirim qatorining manzili): Asosiy, Sovuq, Seyf yoki Karantin. Nazoratdagi mahsulot — faqat Seyf yoki Karantin. */
    private static void checkTargetZone(ZoneRef z, boolean controlled, int lineNo) {
        if (z == null || z.type() == ZoneType.RECEIVING || z.type() == ZoneType.SHIPPING) {
            throw YuzplusException.badRequest("receipt.zoneInvalid", lineNo);
        }
        if (controlled && z.type() != ZoneType.SAFE && z.type() != ZoneType.QUARANTINE) {
            throw YuzplusException.badRequest("receipt.controlledZone", lineNo);
        }
    }

    private void insertLines(long id, long warehouseId, List<ReceiptLineRequest> lines, boolean fromBonus, boolean pricesVisible) {
        boolean batchExpiry = features.isOn(CompanyModule.BATCH_EXPIRY);
        Map<Long, ZoneRef> zones = zones(warehouseId);
        Map<Long, Boolean> products = new HashMap<>();
        List<Long> ids = lines.stream().map(ReceiptLineRequest::productId).distinct().toList();
        if (!ids.isEmpty()) {
            jdbc.sql("SELECT id, controlled FROM product WHERE id IN (:ids) AND active")
                    .param("ids", ids)
                    .query((rs, n) -> products.put(rs.getLong("id"), rs.getBoolean("controlled")))
                    .list();
        }
        Set<String> seen = new HashSet<>();
        int no = 0;
        for (ReceiptLineRequest l : lines) {
            no++;
            Boolean controlled = products.get(l.productId());
            if (controlled == null) {
                throw YuzplusException.badRequest("receipt.productUnknown", no);
            }
            checkTargetZone(zones.get(l.zoneId()), controlled, no);
            // KS4: muddat majburiy; «Partiya va muddat» moduli oʻchiq kompaniyada — muddatsiz partiya (Expiry.NONE)
            LocalDate expiry = l.expiryDate();
            if (expiry == null) {
                if (batchExpiry) {
                    throw YuzplusException.badRequest("receipt.expiryRequired", no);
                }
                expiry = Expiry.NONE;
            }
            if (l.producedOn() != null && l.producedOn().isAfter(expiry)) {
                throw YuzplusException.badRequest("receipt.producedAfterExpiry", no);
            }
            checkBatchOnce(seen, no, l.productId(), l.batchNumber(), l.bonusQty() > 0, fromBonus);
            String price = pricesVisible ? l.price() : null;
            jdbc.sql("""
                    INSERT INTO receipt_line (receipt_id, line_no, product_id, batch_number, produced_on, expiry_date, zone_id, qty, bonus_qty,
                                              price)
                    VALUES (:r, :no, :p, :bn, :prod, :exp, :z, :q, :bq, :price)""")
                    .param("r", id)
                    .param("no", no)
                    .param("p", l.productId())
                    .param("bn", l.batchNumber())
                    .param("prod", l.producedOn() == null ? null : Date.valueOf(l.producedOn()))
                    .param("exp", Date.valueOf(expiry))
                    .param("z", l.zoneId())
                    .param("q", l.qty())
                    .param("bq", l.bonusQty())
                    .param("price", price == null ? null : Money.of(price).amount())
                    .update();
        }
    }

    // ===== Qabul (Ombor mudiri) =====

    /** Haqiqiy soni kiritiladi; farq bo'lsa sababi majburiy. Partiyalar yaratiladi, tovar Qabul zonasiga tushadi (sotuvga yopiq). */
    @Transactional
    void accept(Actor actor, long id, List<AcceptLine> request) {
        Head h = lock(id, actor);
        checkStoredDuplicate(h);
        requireStatus(h, ReceiptStatus.DRAFT);
        List<LineRow> rows = lines(id);
        if (rows.isEmpty()) {
            throw YuzplusException.badRequest("receipt.noLines");
        }
        Map<Long, AcceptLine> byLine = new HashMap<>();
        for (AcceptLine a : request) {
            byLine.put(a.lineId(), a);
        }
        if (byLine.size() != rows.size() || rows.stream().anyMatch(r -> !byLine.containsKey(r.id()))) {
            throw YuzplusException.badRequest("receipt.acceptAllLines");
        }
        Map<Long, ZoneRef> zones = zones(h.warehouseId());
        long receiving = zoneOf(zones, ZoneType.RECEIVING);
        List<Move> moves = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (LineRow l : rows) {
            // Qoralama avvalgi (kalitsiz) qoida bilan saqlangan boʻlishi mumkin — partiya yaratishdan oldin qayta tekshiriladi
            String number = batchNumber(l.lineNo(), l.batchNumber());
            checkBatchOnce(seen, l.lineNo(), l.productId(), number, l.bonusQty() > 0, h.fromBonus());
            if (l.price() == null) {
                throw YuzplusException.conflict("receipt.priceMissing", l.lineNo());
            }
            AcceptLine a = byLine.get(l.id());
            long zone = a.zoneId() == null ? l.zoneId() : a.zoneId();
            checkTargetZone(zones.get(zone), l.controlled(), l.lineNo());
            int arrived = a.receivedQty() + a.damagedQty();
            DiffReason expected = a.damagedQty() > 0 ? DiffReason.DAMAGED
                    : arrived < l.qty() ? DiffReason.SHORT : arrived > l.qty() ? DiffReason.EXCESS : null;
            if (expected != null && a.diffReason() == null) {
                throw YuzplusException.badRequest("receipt.diffReasonRequired", l.lineNo());
            }
            if (a.diffReason() != expected) {
                throw YuzplusException.badRequest(expected == null ? "receipt.diffReasonWithoutDiff" : "receipt.diffReasonMismatch", l.lineNo());
            }
            LocalDate produced = localDate(l.producedOn());
            Long batch = null;
            // Bonus balans hisobidan kirim: butun tovar (aksiya bonusi ham) — bitta «Bonus» partiya, tannarx 0.
            int extra = h.fromBonus() ? l.bonusQty() : 0;
            if (arrived + extra > 0) {
                batch = stock.createBatch(l.productId(), number, produced, l.expiryDate().toLocalDate(), new Money(l.price()),
                        h.fromBonus(), DOC_TYPE, l.id());
                moves.add(Move.in(receiving, batch, arrived + extra));
            }
            Long bonusBatch = null;
            if (l.bonusQty() > 0 && !h.fromBonus()) {
                bonusBatch = stock.createBatch(l.productId(), number, produced, l.expiryDate().toLocalDate(), Money.ZERO, true,
                        DOC_TYPE, l.id());
                moves.add(Move.in(receiving, bonusBatch, l.bonusQty()));
            }
            jdbc.sql("""
                    UPDATE receipt_line SET received_qty = :rq, damaged_qty = :dq, diff_reason = :dr, zone_id = :z, batch_id = :b,
                           bonus_batch_id = :bb WHERE id = :id""")
                    .param("rq", a.receivedQty())
                    .param("dq", a.damagedQty())
                    .param("dr", a.diffReason() == null ? null : a.diffReason().name())
                    .param("z", zone)
                    .param("b", batch)
                    .param("bb", bonusBatch)
                    .param("id", l.id())
                    .update();
        }
        stock.post(new DocRef(DOC_TYPE, id, h.number()), moves);
        jdbc.sql("""
                UPDATE receipt SET status = 'ACCEPTED', accepted_by = :by, accepted_at = now(), updated_at = now(), version = version + 1
                WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("receipt.accept", "receipt", id)
                .change(Map.of("status", ReceiptStatus.DRAFT.name()), Map.of("status", ReceiptStatus.ACCEPTED.name())));
        // O'tkazishga tayyor: receipt.post egalari va kirim muallifi (Xarid)
        long author = jdbc.sql("SELECT created_by FROM receipt WHERE id = :id").param("id", id).query(Long.class).single();
        notifications.notify("receipt.post", h.branchId(), author == actor.employeeId() ? List.of() : List.of(author),
                notifications.message("receipt.accepted", "receipt.accepted", "/receipts?status=ACCEPTED&open=" + id,
                        "receipt.accepted:" + id, h.number()));
    }

    // ===== O'tkazish =====

    /**
     * Tovar saqlash zonalariga (shikastlangani Karantinga), qarz va to'lov kuni yoziladi. Farq bo'lsa qaror: haqiqiy soni
     * (kelgan = yaroqli + shikastlangan) yoki hujjat bo'yicha. Chegirma qarzdan ayrilmaydi (bonus balans — BNS).
     */
    @Transactional
    void post(Actor actor, long id, Resolution resolution) {
        Head h = lock(id, actor);
        checkStoredDuplicate(h);
        requireStatus(h, ReceiptStatus.ACCEPTED);
        List<LineRow> rows = lines(id);
        QtyScales.Scales sc = qtyScales.of(rows.stream().map(LineRow::productId).toList());
        boolean diff = rows.stream().anyMatch(LineRow::hasDiff);
        if (diff && resolution == null) {
            throw YuzplusException.badRequest("receipt.resolutionRequired");
        }
        Resolution applied = diff ? resolution : null;
        Map<Long, ZoneRef> zones = zones(h.warehouseId());
        long receiving = zoneOf(zones, ZoneType.RECEIVING);
        long quarantine = zoneOf(zones, ZoneType.QUARANTINE);
        List<Move> moves = new ArrayList<>();
        Money debt = Money.ZERO;
        Money planned = Money.ZERO;
        for (LineRow l : rows) {
            if (!zones.containsKey(l.zoneId())) {
                throw YuzplusException.conflict("receipt.zoneInvalid", l.lineNo());
            }
            int arrived = l.receivedQty() + l.damagedQty();
            int extra = h.fromBonus() ? l.bonusQty() : 0;
            if (l.batchId() != null) {
                moves.add(Move.out(receiving, l.batchId(), arrived + extra));
                if (l.receivedQty() + extra > 0) {
                    moves.add(Move.in(l.zoneId(), l.batchId(), l.receivedQty() + extra));
                }
                if (l.damagedQty() > 0) {
                    moves.add(Move.in(quarantine, l.batchId(), l.damagedQty()));
                }
            }
            if (l.bonusBatchId() != null) {
                moves.add(Move.out(receiving, l.bonusBatchId(), l.bonusQty()));
                moves.add(Move.in(l.zoneId(), l.bonusBatchId(), l.bonusQty()));
            }
            int paid = applied == Resolution.DOCUMENT ? l.qty() : arrived;
            debt = debt.plus(sc.amount(new Money(l.price()), l.productId(), paid));
            planned = planned.plus(sc.amount(new Money(l.price()), l.productId(), l.qty()));
        }
        // O15: KK dan tuzilgan kirim — «qarzga» KK da qarz allaqachon yozilgan, faqat farq (KK ga qo'llanadi).
        Optional<ExpectedReceiptLinks.Link> kk = kkLinks.lockForReceipt(id);
        stock.post(new DocRef(DOC_TYPE, id, h.number()), moves);
        if (h.fromBonus()) {
            // Qarz yo'q — summa bonus balansdan ayriladi (yetmasa o'tkazilmaydi; balans bilan qarz yopilmaydi).
            bonuses.lock(h.branchId(), h.supplierId());
            Money available = bonuses.balance(h.branchId(), h.supplierId());
            if (available.compareTo(debt) < 0) {
                throw YuzplusException.conflict("receipt.bonusInsufficient", available.format(), debt.format());
            }
            bonuses.record(h.branchId(), h.supplierId(), Money.ZERO.minus(debt), DOC_TYPE, id, h.number(), null);
            debt = Money.ZERO;
        } else if (kk.isPresent() && kk.get().credit()) {
            kkLinks.adjustDebt(kk.get(), DOC_TYPE, id, h.number(), h.branchId(), h.supplierId(), debt.minus(planned));
            debt = Money.ZERO;
        } else {
            Date due = jdbc.sql("SELECT due_date FROM receipt WHERE id = :id").param("id", id).query(Date.class).optional().orElse(null);
            parties.record(new PartyLedger.DocRef(DOC_TYPE, id, h.number()), h.branchId(), h.supplierId(), Side.SUPPLIER, debt,
                    localDate(due), null);
            if (h.prepaid()) {
                // SPEC 5.1: summa avansdan yopiladi, yetmagan qismi — qarz
                advances.settle(actor, new PartyLedger.DocRef(DOC_TYPE, id, h.number()), h.branchId(), h.supplierId());
            }
        }
        kk.ifPresent(k -> kkLinks.applyReceived(k, id, applied != Resolution.DOCUMENT));
        jdbc.sql("""
                UPDATE receipt SET status = 'POSTED', resolution = :res, debt_amount = :debt, posted_by = :by, posted_at = now(),
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("res", applied == null ? null : applied.name())
                .param("debt", debt.amount())
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        Map<String, Object> after = new HashMap<>();
        after.put("status", ReceiptStatus.POSTED.name());
        after.put("debt", debt.toString());
        after.put("resolution", applied == null ? "" : applied.name());
        audit.record(AuditEntry.of("receipt.post", "receipt", id).change(Map.of("status", ReceiptStatus.ACCEPTED.name()), after));
    }

    // ===== Bonus (BNS) =====

    /**
     * «Bonus tasdiqlandi»: o'tkazilgan kirimdagi chegirma YB bonus balansiga qo'shiladi (BNS hujjati). Foiz — yozilgan qarzdan
     * (HALF_UP). Bir kirim — bitta BNS. Chegirma qarzdan ayrilmaydi (SPEC 5.1).
     */
    @Transactional
    void confirmBonus(Actor actor, long id) {
        Head h = lock(id, actor);
        requireStatus(h, ReceiptStatus.POSTED);
        record Disc(String discountKind, BigDecimal discountValue, BigDecimal debtAmount) {}
        Disc d = jdbc.sql("SELECT discount_kind, discount_value, debt_amount FROM receipt WHERE id = :id").param("id", id).query(Disc.class)
                .single();
        if (d.discountKind() == null) {
            throw YuzplusException.conflict("receipt.noDiscount");
        }
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bonus WHERE receipt_id = :id)").param("id", id).query(Boolean.class)
                .single();
        if (exists) {
            throw YuzplusException.conflict("receipt.bonusConfirmed");
        }
        if (bonusDeclined(id)) {
            throw YuzplusException.conflict("receipt.bonusDeclined");
        }
        Money amount = DiscountKind.valueOf(d.discountKind()) == DiscountKind.SUM ? new Money(d.discountValue())
                : new Money(d.debtAmount().multiply(d.discountValue()).movePointLeft(2));
        if (amount.isZero()) {
            throw YuzplusException.conflict("receipt.noDiscount");
        }
        String branchCode = jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", h.branchId()).query(String.class).single();
        String number = numbers.next(DocumentPrefix.BNS, branchCode).toString();
        long bnsId = jdbc.sql("""
                INSERT INTO supplier_bonus (number, branch_id, supplier_id, receipt_id, amount, created_by)
                VALUES (:n, :b, :s, :r, :a, :by) RETURNING id""")
                .param("n", number)
                .param("b", h.branchId())
                .param("s", h.supplierId())
                .param("r", id)
                .param("a", amount.amount())
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        bonuses.lock(h.branchId(), h.supplierId());
        bonuses.record(h.branchId(), h.supplierId(), amount, BNS_TYPE, bnsId, number, h.number());
        audit.record(AuditEntry.of("receipt.bonusConfirm", "receipt", id).change(null, Map.of("bns", number, "amount", amount.toString())));
    }

    private boolean bonusDeclined(long id) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bonus_decline WHERE receipt_id = :id)").param("id", id).query(Boolean.class).single();
    }

    /**
     * «Bonus berilmadi» (prototip Payables): YB kirimdagi chegirmani bermadi — sabab bilan qayd qilinadi, balansga ta'sir yo'q, kirim
     * kutilayotgan bonuslardan chiqadi. Faqat o'tkazilgan, chegirmali, hali tasdiqlanmagan kirim; bir marta.
     */
    @Transactional
    void declineBonus(Actor actor, long id, String reason) {
        Head h = lock(id, actor);
        requireStatus(h, ReceiptStatus.POSTED);
        String kind = jdbc.sql("SELECT discount_kind FROM receipt WHERE id = :id").param("id", id).query(String.class).optional().orElse(null);
        if (kind == null) {
            throw YuzplusException.conflict("receipt.noDiscount");
        }
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bonus WHERE receipt_id = :id)").param("id", id).query(Boolean.class).single()) {
            throw YuzplusException.conflict("receipt.bonusConfirmed");
        }
        if (bonusDeclined(id)) {
            throw YuzplusException.conflict("receipt.bonusDeclined");
        }
        String why = reason.strip();
        jdbc.sql("INSERT INTO supplier_bonus_decline (receipt_id, reason, created_by) VALUES (:r, :why, :by)")
                .param("r", id)
                .param("why", why)
                .param("by", actor.employeeId())
                .update();
        audit.record(AuditEntry.of("receipt.bonusDecline", "receipt", id).change(null, Map.of("reason", why)));
    }

    // ===== Bekor qilish =====

    /**
     * Qoralama — o'zgarishsiz; qabul qilingan — tovar Qabul zonasidan chiqariladi; o'tkazilgan (faqat receipt.cancelPosted) —
     * tovar sotilmagan / ko'chirilmagan bo'lsa saqlash zonalaridan chiqariladi va qarz teskari yoziladi (SPEC 5.1-4).
     */
    @Transactional
    void cancel(Actor actor, long id, String reason, boolean canCancel, boolean canCancelPosted) {
        Head h = lock(id, actor);
        String why = reason.strip();
        if (h.status() == ReceiptStatus.CANCELLED) {
            throw YuzplusException.conflict("receipt.badStatus", h.status().name());
        }
        if (h.status() == ReceiptStatus.POSTED && !canCancelPosted) {
            throw YuzplusException.forbidden("receipt.cancelPostedForbidden");
        }
        if (h.status() == ReceiptStatus.POSTED && kkLinks.linked(id)) {
            // KK qatorlari va qarz tuzatishi bilan bog'langan — farq QY (qaytarish) bilan rasmiylashtiriladi.
            throw YuzplusException.conflict("receipt.kkLinkedPosted");
        }
        if (h.status() != ReceiptStatus.POSTED && !canCancel) {
            throw YuzplusException.forbidden("receipt.cancelForbidden");
        }
        // MK2: qoldiq va kodlar oʻzgaradi — markirovkadagi «kodsiz qoldiq» qulfi (qoldiq qulflaridan oldin)
        markingCodes.lockUncodedForReceipt(id);
        if (h.status() != ReceiptStatus.DRAFT) {
            // Qoldiq qulfi tekshiruvlardan OLDIN: parallel buyurtma yoki harakat tekshiruv bilan yozuv orasiga tushmaydi
            List<String> reserving = reservations.lockAndFindReserving(jdbc.sql("""
                    SELECT batch_id FROM receipt_line WHERE receipt_id = :id AND batch_id IS NOT NULL
                    UNION SELECT bonus_batch_id FROM receipt_line WHERE receipt_id = :id AND bonus_batch_id IS NOT NULL""")
                    .param("id", id)
                    .query(Long.class)
                    .list());
            boolean used = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM stock_move m
                                   WHERE m.batch_id IN (SELECT batch_id FROM receipt_line WHERE receipt_id = :id AND batch_id IS NOT NULL
                                                        UNION SELECT bonus_batch_id FROM receipt_line WHERE receipt_id = :id
                                                                                                        AND bonus_batch_id IS NOT NULL)
                                     AND NOT (m.doc_type = :t AND m.doc_id = :id))""")
                    .param("id", id)
                    .param("t", DOC_TYPE)
                    .query(Boolean.class)
                    .single();
            if (used) {
                throw YuzplusException.conflict("receipt.batchUsed");
            }
            if (!reserving.isEmpty()) {
                throw YuzplusException.conflict("receipt.batchReserved", NumberList.of(reserving));
            }
            // Partiyalarning joriy qoldig'i (shu hujjat harakatlari yig'indisi) — teskari harakatlar bilan nolga tushiriladi.
            List<Move> reverse = jdbc.sql("""
                    SELECT zone_id, batch_id, sum(qty) AS qty FROM stock_move WHERE doc_type = :t AND doc_id = :id
                    GROUP BY zone_id, batch_id HAVING sum(qty) <> 0 ORDER BY zone_id, batch_id""")
                    .param("t", DOC_TYPE)
                    .param("id", id)
                    .query((rs, n) -> new Move(rs.getLong("zone_id"), rs.getLong("batch_id"), -rs.getInt("qty"), "Bekor qilindi"))
                    .list();
            stock.post(new DocRef(DOC_TYPE, id, h.number()), reverse);
            if (h.status() == ReceiptStatus.POSTED) {
                advances.release(actor, new PartyLedger.DocRef(DOC_TYPE, id, h.number()), h.branchId(), h.supplierId());
                Money total = parties.docTotal(DOC_TYPE, id);
                parties.record(new PartyLedger.DocRef(DOC_TYPE, id, h.number()), h.branchId(), h.supplierId(), Side.SUPPLIER,
                        Money.ZERO.minus(total), null, "Bekor qilindi");
                bonuses.lock(h.branchId(), h.supplierId());
                // Bonus balansdan olingan summa qaytariladi; tasdiqlangan bonus (BNS) — balansdan ayriladi (ishlatilgan bo'lsa — yo'q).
                bonuses.record(h.branchId(), h.supplierId(), Money.ZERO.minus(bonuses.docTotal(DOC_TYPE, id)), DOC_TYPE, id, h.number(),
                        "Bekor qilindi");
                record Bns(long id, String number, BigDecimal amount) {}
                Optional<Bns> bns = jdbc.sql("SELECT id, number, amount FROM supplier_bonus WHERE receipt_id = :id").param("id", id)
                        .query(Bns.class).optional();
                if (bns.isPresent()) {
                    Money amount = new Money(bns.get().amount());
                    if (bonuses.balance(h.branchId(), h.supplierId()).compareTo(amount) < 0) {
                        throw YuzplusException.conflict("receipt.bonusUsed", bns.get().number());
                    }
                    bonuses.record(h.branchId(), h.supplierId(), Money.ZERO.minus(amount), BNS_TYPE, bns.get().id(), bns.get().number(),
                            "Kirim bekor qilindi");
                }
            }
        }
        jdbc.sql("""
                UPDATE receipt SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("id", id)
                .update();
        markingCodes.voidReceipt(id, h.number(), actor.employeeId(), why);
        audit.record(AuditEntry.of("receipt.cancel", "receipt", id)
                .change(Map.of("status", h.status().name()), Map.of("status", ReceiptStatus.CANCELLED.name()))
                .withReason(why));
    }

    // ===== Ichki =====

    private record Head(long id, String number, long branchId, long warehouseId, long supplierId, ReceiptStatus status, boolean fromBonus,
            boolean prepaid) {}

    private Head lock(long id, Actor actor) {
        return jdbc.sql("SELECT id, number, branch_id, warehouse_id, supplier_id, status, from_bonus, prepaid FROM receipt WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("warehouse_id"),
                        rs.getLong("supplier_id"), ReceiptStatus.valueOf(rs.getString("status")), rs.getBoolean("from_bonus"),
                        rs.getBoolean("prepaid")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private static void requireStatus(Head h, ReceiptStatus expected) {
        if (h.status() != expected) {
            throw YuzplusException.conflict(expected == ReceiptStatus.DRAFT ? "receipt.notDraft" : "receipt.badStatus", h.status().name());
        }
    }

    private static long zoneOf(Map<Long, ZoneRef> zones, ZoneType type) {
        return zones.values().stream().filter(z -> z.type() == type).map(ZoneRef::id).findFirst()
                .orElseThrow(() -> YuzplusException.conflict("receipt.zoneMissing", type.defaultName()));
    }

    private record Place(long branchId, String branchCode) {}

    private Place place(Actor actor, long warehouseId) {
        return jdbc.sql("""
                SELECT w.branch_id, b.code FROM warehouse w JOIN branch b ON b.id = w.branch_id
                WHERE w.id = :w AND w.active AND b.active""")
                .param("w", warehouseId)
                .query((rs, n) -> new Place(rs.getLong("branch_id"), rs.getString("code")))
                .optional()
                .filter(p -> actor.canAccessBranch(p.branchId()))
                .orElseThrow(() -> YuzplusException.badRequest("receipt.warehouseUnknown"));
    }

    private void checkSupplier(long supplierId, long branchId) {
        record Party(boolean supplier, boolean active, boolean blocked) {}
        Party p = jdbc.sql("SELECT is_supplier AS supplier, active, blocked FROM counterparty WHERE id = :id")
                .param("id", supplierId)
                .query(Party.class)
                .optional()
                .orElseThrow(() -> YuzplusException.badRequest("receipt.supplierUnknown"));
        if (!p.supplier() || !p.active()) {
            throw YuzplusException.badRequest("receipt.supplierUnknown");
        }
        if (p.blocked()) {
            throw YuzplusException.conflict("receipt.supplierBlocked");
        }
    }

    private static boolean fromBonus(ReceiptRequest r) {
        return Boolean.TRUE.equals(r.fromBonus());
    }

    private static LocalDate localDate(Date d) {
        return d == null ? null : d.toLocalDate();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    // ===== KR1: takror kirimning oldini olish (egasi 01.12.2026) =====

    /** Faktura/yuk xati raqami normallashtiriladi: boʻsh joylarsiz, katta harf (bazadagi indeks bilan bir xil). */
    static String normInvoice(String s) {
        if (s == null) {
            return null;
        }
        String x = s.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        return x.isEmpty() ? null : x;
    }

    private record DupHit(long id, String number, String invoice, LocalDate date, String by) {}

    /**
     * KR1.1 QATTIQ TAQIQ: shu filialda shu taʼminotchidan shu hisob-faktura (yoki yuk xati) raqami bilan bekor qilinmagan
     * boshqa kirim boʻlsa — rad. Parallel saqlashda ham: filial+taʼminotchi boʻyicha tranzaksiya qulfi (+ bazada qisman UNIQUE indeks).
     */
    void checkDuplicateInvoice(Long selfId, long branchId, long supplierId, String factura, String invoice, Long expectedReceiptId) {
        String fn = normInvoice(factura);
        String inv = normInvoice(invoice);
        if (fn == null && inv == null) {
            return;
        }
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('receipt-invoice:' || :b || ':' || :s)::bigint # yuzplus_lock_salt())")
                .param("b", branchId).param("s", supplierId).query((rs, n) -> 1).list();
        jdbc.sql("""
                SELECT r.id, r.number, coalesce(r.factura_number, r.invoice_number) AS invoice, r.receipt_date, e.full_name
                FROM receipt r JOIN employee e ON e.id = r.created_by
                WHERE r.branch_id = :b AND r.supplier_id = :s AND r.status <> 'CANCELLED' AND r.id <> :self
                  AND (r.expected_receipt_id IS NULL OR r.expected_receipt_id <> :kk)
                  AND ((CAST(:fn AS text) IS NOT NULL AND upper(regexp_replace(r.factura_number, '\\s', '', 'g')) = :fn)
                    OR (CAST(:inv AS text) IS NOT NULL AND upper(regexp_replace(r.invoice_number, '\\s', '', 'g')) = :inv))
                ORDER BY r.id LIMIT 1""")
                .param("b", branchId)
                .param("s", supplierId)
                .param("self", selfId == null ? -1L : selfId)
                .param("kk", expectedReceiptId == null ? -1L : expectedReceiptId)
                .param("fn", fn)
                .param("inv", inv)
                .query((rs, n) -> new DupHit(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getDate(4).toLocalDate(), rs.getString(5)))
                .optional()
                .ifPresent(d -> {
                    throw YuzplusException.conflict("receipt.duplicateInvoice", d.invoice(),
                            d.date().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")), d.by(), d.number())
                            .withRef("receipt", d.id());
                });
    }

    private void checkStoredDuplicate(Head h) {
        record Nums(String factura, String invoice, Long kk) {}
        Nums n = jdbc.sql("SELECT factura_number, invoice_number, expected_receipt_id FROM receipt WHERE id = :id").param("id", h.id())
                .query((rs, i) -> new Nums(rs.getString(1), rs.getString(2), rs.getObject(3, Long.class))).single();
        checkDuplicateInvoice(h.id(), h.branchId(), h.supplierId(), n.factura(), n.invoice(), n.kk());
    }

    /**
     * KR1.2 OGOHLANTIRISH: shu taʼminotchidan shu mahsulot + partiya oxirgi N kunda (sozlama {@code receiptDupDays}, standart 30)
     * kirim qilingan boʻlsa — oʻsha kirimlar raqamlari (faktura raqami boshqacha yoki boʻsh boʻlsa ham).
     */
    List<String> similarReceipts(Long selfId, long branchId, long supplierId, List<ReceiptLineRequest> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<Long> products = lines.stream().map(ReceiptLineRequest::productId).toList();
        List<String> keys = lines.stream().map(l -> l.productId() + "|" + BatchKeys.key(l.batchNumber())).distinct().toList();
        int days = settings.intValue(SettingKey.receiptDupDays);
        return jdbc.sql("""
                SELECT DISTINCT r.number FROM receipt r JOIN receipt_line l ON l.receipt_id = r.id
                WHERE r.branch_id = :b AND r.supplier_id = :s AND r.status <> 'CANCELLED' AND r.id <> :self
                  AND r.receipt_date >= :from AND l.product_id IN (:p)
                  AND (l.product_id || '|' || yuzplus_batch_key(l.batch_number)) IN (:k)
                ORDER BY r.number""")
                .param("b", branchId)
                .param("s", supplierId)
                .param("self", selfId == null ? -1L : selfId)
                .param("from", Date.valueOf(today().minusDays(days)))
                .param("p", products)
                .param("k", keys)
                .query(String.class)
                .list();
    }

    /** O'xshash kirim bor — izoh MAJBURIY («Rostdan yana kiritasizmi?»); izoh bilan — audit. */
    private void ackSimilar(long id, List<String> similar, String reason) {
        if (similar.isEmpty()) {
            return;
        }
        if (reason == null || reason.isBlank()) {
            throw YuzplusException.conflict("receipt.possibleDuplicate", String.join(", ", similar), settings.intValue(SettingKey.receiptDupDays));
        }
        audit.record(AuditEntry.of("receipt.duplicateAck", "receipt", id)
                .change(null, Map.of("similar", String.join(", ", similar), "reason", reason.strip())));
    }

    public record DuplicateInvoiceGroup(String branch, String supplier, String invoice, List<String> receipts) {}

    /** KR1: mavjud takrorlar roʻyxati (indeks yaratilmagan boʻlsa — shu sabab). Faqat oʻqish. */
    @Transactional(readOnly = true)
    List<DuplicateInvoiceGroup> duplicateInvoices(Actor actor) {
        return jdbc.sql("""
                SELECT x.branch_id, b.name AS branch, c.name AS supplier, x.inv, x.numbers
                FROM (SELECT r.branch_id, r.supplier_id, upper(regexp_replace(n.v, '\\s', '', 'g')) AS inv,
                             array_agg(DISTINCT r.number ORDER BY r.number) AS numbers
                      FROM receipt r CROSS JOIN LATERAL (VALUES (r.factura_number), (r.invoice_number)) n(v)
                      WHERE r.status <> 'CANCELLED' AND n.v IS NOT NULL AND btrim(n.v) <> ''
                      GROUP BY 1, 2, 3 HAVING count(DISTINCT r.id) > 1) x
                JOIN branch b ON b.id = x.branch_id JOIN counterparty c ON c.id = x.supplier_id
                ORDER BY b.name, c.name, x.inv""")
                .query((rs, n) -> actor.canAccessBranch(rs.getLong(1))
                        ? new DuplicateInvoiceGroup(rs.getString(2), rs.getString(3), rs.getString(4), List.of((String[]) rs.getArray(5).getArray()))
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }
}
