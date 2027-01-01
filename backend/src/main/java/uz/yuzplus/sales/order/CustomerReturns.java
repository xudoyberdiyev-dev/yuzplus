package uz.yuzplus.sales.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.pricing.PriceBook;
import uz.yuzplus.sales.order.CustomerReturnModels.CustomerReturnDetail;
import uz.yuzplus.sales.order.CustomerReturnModels.CustomerReturnLine;
import uz.yuzplus.sales.order.CustomerReturnModels.CustomerReturnLineRequest;
import uz.yuzplus.sales.order.CustomerReturnModels.CustomerReturnPage;
import uz.yuzplus.sales.order.CustomerReturnModels.CustomerReturnRequest;
import uz.yuzplus.sales.order.CustomerReturnModels.CustomerReturnSummary;
import uz.yuzplus.sales.order.CustomerReturnModels.Reason;
import uz.yuzplus.sales.order.CustomerReturnModels.ReturnableLine;
import uz.yuzplus.sales.order.CustomerReturnModels.ReturnableSale;
import uz.yuzplus.sales.order.CustomerReturnModels.Status;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.ClientRequests;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.QtyScales;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.SearchText;

/**
 * QM — mijozdan qaytarish (prototip StockDocs `qm`; ruxsatlar qm.view / qm.create / qm.approve). Yetkazilgan sotuv asosida:
 * har qatorda qaytarish mumkin = sotilgan − o'tkazilgan QM (qisman yetkazish ham) − kutilayotgan QM. Narx — sotuv narxi (chegirma
 * bilan). Yaratilganda «Qabul kutilmoqda»; yaratuvchida qm.approve bo'lsa darhol qabul qilinadi. Qabul — bitta tranzaksiya: sotuv
 * qulflanadi, qoldiq qayta tekshiriladi, `sales_return` (QQS va tannarx sotuv qatoridan), tovar Karantin zonasiga (StockLedger),
 * mijoz qarzi kamayadi (PartyLedger, SV ga qo'llanadi), hujjat holati + audit.
 */
@Service
class CustomerReturns {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final String VIEW_LINK = "/customer-returns?open=";

    private final JdbcClient jdbc;
    private final ClientRequests clientRequests;
    private final StockLedger stock;
    private final PartyLedger parties;
    private final DocumentSequenceService numbers;
    private final AuditLog audit;
    private final Notifications notifications;
    private final Clock clock;
    private final PriceBook prices;
    private final SystemSettings settings;
    private final QtyScales qtyScales;

    private final uz.yuzplus.shared.security.ClientZoneScope zoneScope;

    CustomerReturns(JdbcClient jdbc, StockLedger stock, PartyLedger parties, DocumentSequenceService numbers, AuditLog audit,
            Notifications notifications, Clock clock, PriceBook prices, SystemSettings settings, QtyScales qtyScales,
            uz.yuzplus.shared.security.ClientZoneScope zoneScope, ClientRequests clientRequests) {
        this.jdbc = jdbc;
        this.clientRequests = clientRequests;
        this.zoneScope = zoneScope;
        this.qtyScales = qtyScales;
        this.stock = stock;
        this.parties = parties;
        this.numbers = numbers;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = clock;
        this.prices = prices;
        this.settings = settings;
    }

    private static String money(BigDecimal v) {
        return v == null ? null : new Money(v).toString();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    // ===== O'qish =====

    @Transactional(readOnly = true)
    CustomerReturnPage list(Actor actor, Long branchId, Long customerId, Long saleId, Status status, String q, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE true");
        Map<String, Object> params = new HashMap<>();
        if (!actor.allBranches()) {
            where.append(" AND h.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            where.append(" AND h.branch_id = :b");
            params.put("b", branchId);
        }
        // OK2: zonaga cheklangan operator — faqat oʻz zonalari mijozlari (yoki oʻzi yaratgan) QM
        zoneScope.restrictedOperator().ifPresent(op -> {
            where.append(" AND ").append(uz.yuzplus.shared.security.ClientZoneScope.orderPredicate("h.customer_id", "h.created_by"));
            params.put(uz.yuzplus.shared.security.ClientZoneScope.PARAM, op);
        });
        if (customerId != null) {
            where.append(" AND h.customer_id = :c");
            params.put("c", customerId);
        }
        if (saleId != null) {
            where.append(" AND h.sale_id = :s");
            params.put("s", saleId);
        }
        if (status != null) {
            where.append(" AND h.status = :st");
            params.put("st", status.name());
        }
        if (q != null && !q.isBlank()) {
            // XV-13: % va _ — oddiy belgi (LIKE ekranlash)
            where.append(" AND (h.number ILIKE :q ESCAPE '\\' OR c.name ILIKE :q ESCAPE '\\' OR s.number ILIKE :q ESCAPE '\\')");
            params.put("q", "%" + SearchText.likeEscape(q.strip()) + "%");
        }
        String from = """
                 FROM customer_return h
                JOIN counterparty c ON c.id = h.customer_id
                JOIN sale s ON s.id = h.sale_id
                JOIN branch br ON br.id = h.branch_id
                JOIN warehouse w ON w.id = h.warehouse_id
                JOIN employee e ON e.id = h.created_by
                LEFT JOIN region rg ON rg.id = c.region_id""";
        long total = jdbc.sql("SELECT count(*)" + from + where).params(params).query(Long.class).single();
        List<CustomerReturnSummary> items = jdbc.sql("""
                SELECT h.id, h.number, h.branch_id, br.name AS branch, h.customer_id, c.name AS customer, rg.name AS region, h.sale_id,
                       s.number AS sale_number, h.warehouse_id, w.name AS warehouse, h.return_date, h.status, h.total,
                       e.full_name AS created_by, h.created_at, h.posted_at,
                       (SELECT count(*) FROM customer_return_line l WHERE l.customer_return_id = h.id) AS lines,
                       (SELECT coalesce(sum(l.qty), 0) FROM customer_return_line l WHERE l.customer_return_id = h.id) AS qty""" + from + where
                + " ORDER BY h.created_at DESC, h.id DESC LIMIT :l OFFSET :o")
                .params(params)
                .param("l", size)
                .param("o", (long) page * size)
                .query((rs, n) -> new CustomerReturnSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"),
                        rs.getString("branch"), rs.getLong("customer_id"), rs.getString("customer"), rs.getString("region"),
                        rs.getLong("sale_id"), rs.getString("sale_number"), rs.getLong("warehouse_id"), rs.getString("warehouse"),
                        rs.getDate("return_date").toLocalDate(), Status.valueOf(rs.getString("status")), rs.getInt("lines"), rs.getLong("qty"),
                        money(rs.getBigDecimal("total")), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("posted_at"))))
                .list();
        return new CustomerReturnPage(items, total, page, size);
    }

    @Transactional(readOnly = true)
    Optional<CustomerReturnDetail> find(long id, Actor actor) {
        record H(long id, String number, long branchId, String branch, long customerId, String customer, long saleId, String saleNumber,
                LocalDate saleDate, long orderId, String orderNumber, long warehouseId, String warehouse, String quarantine, LocalDate date,
                String status, String note, BigDecimal total, String createdBy, Timestamp createdAt, String postedBy, Timestamp postedAt,
                String rejectedBy, Timestamp rejectedAt, String rejectReason, String cancelledBy, Timestamp cancelledAt, String cancelReason,
                boolean late, long createdById) {}
        Optional<H> head = jdbc.sql("""
                SELECT h.id, h.number, h.branch_id, br.name AS branch, h.customer_id, c.name AS customer, h.sale_id, s.number AS sale_number,
                       s.sale_date, h.order_id, o.number AS order_number, h.warehouse_id, w.name AS warehouse,
                       (SELECT z.name FROM zone z WHERE z.warehouse_id = h.warehouse_id AND z.type = 'QUARANTINE' AND z.active
                        ORDER BY z.id LIMIT 1) AS quarantine,
                       h.return_date, h.status, h.note, h.total, cb.full_name AS created_by, h.created_by AS created_by_id, h.created_at, pb.full_name AS posted_by,
                       h.posted_at, rb.full_name AS rejected_by, h.rejected_at, h.reject_reason,
                       xb.full_name AS cancelled_by, h.cancelled_at, h.cancel_reason, h.late
                FROM customer_return h
                JOIN branch br ON br.id = h.branch_id
                JOIN counterparty c ON c.id = h.customer_id
                JOIN sale s ON s.id = h.sale_id
                JOIN sales_order o ON o.id = h.order_id
                JOIN warehouse w ON w.id = h.warehouse_id
                JOIN employee cb ON cb.id = h.created_by
                LEFT JOIN employee pb ON pb.id = h.posted_by
                LEFT JOIN employee rb ON rb.id = h.rejected_by
                LEFT JOIN employee xb ON xb.id = h.cancelled_by
                WHERE h.id = :id""")
                .param("id", id)
                .query((rs, n) -> new H(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("branch"),
                        rs.getLong("customer_id"), rs.getString("customer"), rs.getLong("sale_id"), rs.getString("sale_number"),
                        rs.getDate("sale_date").toLocalDate(), rs.getLong("order_id"), rs.getString("order_number"), rs.getLong("warehouse_id"),
                        rs.getString("warehouse"), rs.getString("quarantine"), rs.getDate("return_date").toLocalDate(), rs.getString("status"),
                        rs.getString("note"), rs.getBigDecimal("total"), rs.getString("created_by"), rs.getTimestamp("created_at"),
                        rs.getString("posted_by"), rs.getTimestamp("posted_at"), rs.getString("rejected_by"), rs.getTimestamp("rejected_at"),
                        rs.getString("reject_reason"), rs.getString("cancelled_by"), rs.getTimestamp("cancelled_at"),
                        rs.getString("cancel_reason"), rs.getBoolean("late"), rs.getLong("created_by_id")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .filter(h -> zoneScope.orderVisible(h.customerId(), h.createdById()));
        if (head.isEmpty()) {
            return Optional.empty();
        }
        H h = head.get();
        List<CustomerReturnLine> lines = jdbc.sql("""
                SELECT l.id, l.line_no, l.sale_line_id, l.product_id, p.code, p.name, l.batch_id, b.number AS batch_number, b.expiry_date,
                       l.qty, l.price, l.amount, l.reason
                FROM customer_return_line l JOIN product p ON p.id = l.product_id JOIN batch b ON b.id = l.batch_id
                WHERE l.customer_return_id = :id ORDER BY l.line_no""")
                .param("id", id)
                .query((rs, n) -> new CustomerReturnLine(rs.getLong("id"), rs.getInt("line_no"), rs.getLong("sale_line_id"),
                        rs.getLong("product_id"), rs.getString("code"), rs.getString("name"), rs.getLong("batch_id"),
                        rs.getString("batch_number"), rs.getDate("expiry_date").toLocalDate(), rs.getInt("qty"),
                        money(rs.getBigDecimal("price")), money(rs.getBigDecimal("amount")), Reason.valueOf(rs.getString("reason"))))
                .list();
        long qty = lines.stream().mapToLong(CustomerReturnLine::qty).sum();
        return Optional.of(new CustomerReturnDetail(h.id(), h.number(), h.branchId(), h.branch(), h.customerId(), h.customer(), h.saleId(),
                h.saleNumber(), h.saleDate(), h.orderId(), h.orderNumber(), h.warehouseId(), h.warehouse(), h.quarantine(), h.date(),
                Status.valueOf(h.status()), h.note(), money(h.total()), qty, h.createdBy(), h.createdAt().toInstant(), h.postedBy(),
                instant(h.postedAt()), h.rejectedBy(), instant(h.rejectedAt()), h.rejectReason(), h.cancelledBy(), instant(h.cancelledAt()),
                h.cancelReason(), h.late(), lines));
    }

    /** Qatorlar bo'yicha qaytarilgan: o'tkazilgan QM (sales_return_line) + kutilayotgan QM (customer_return PENDING). */
    private static final String RETURNED_SQL = """
            (SELECT coalesce(sum(r.qty), 0) FROM sales_return_line r JOIN sales_return rh ON rh.id = r.return_id WHERE r.sale_line_id = sl.id AND rh.cancelled_at IS NULL)
            + (SELECT coalesce(sum(cl.qty), 0) FROM customer_return_line cl JOIN customer_return ch ON ch.id = cl.customer_return_id
               WHERE cl.sale_line_id = sl.id AND ch.status = 'PENDING')""";

    /** Mijozning yetkazilgan sotuvlari (filial doirasida), qaytarsa bo'ladigan qatorlar soni bilan; yangilari birinchi. */
    @Transactional(readOnly = true)
    List<ReturnableSale> sales(Actor actor, long customerId, Long branchId) {
        StringBuilder where = new StringBuilder(" WHERE s.customer_id = :c AND s.status = 'POSTED' AND o.status = 'DELIVERED'");
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        int limit = returnDays();
        Map<String, Object> params = new HashMap<>();
        params.put("c", customerId);
        zoneScope.requireVisible(customerId);
        if (!actor.allBranches()) {
            where.append(" AND s.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            where.append(" AND s.branch_id = :b");
            params.put("b", branchId);
        }
        return jdbc.sql("""
                SELECT s.id, s.number, s.sale_date, s.total, s.warehouse_id, w.name AS warehouse,
                       (o.status_changed_at AT TIME ZONE 'Asia/Tashkent')::date AS delivered_on,
                       (SELECT count(*) FROM sale_line sl WHERE sl.sale_id = s.id AND sl.qty >\s""" + RETURNED_SQL + """
                       ) AS returnable
                FROM sale s JOIN sales_order o ON o.id = s.order_id JOIN warehouse w ON w.id = s.warehouse_id""" + where
                + " ORDER BY s.sale_date DESC, s.id DESC LIMIT 200")
                .params(params)
                .query((rs, n) -> {
                    LocalDate delivered = rs.getDate("delivered_on").toLocalDate();
                    int ago = (int) ChronoUnit.DAYS.between(delivered, today);
                    return new ReturnableSale(rs.getLong("id"), rs.getString("number"), rs.getDate("sale_date").toLocalDate(),
                            money(rs.getBigDecimal("total")), rs.getLong("warehouse_id"), rs.getString("warehouse"), rs.getInt("returnable"),
                            delivered, ago, limit > 0 && ago > limit);
                })
                .list();
    }

    /** Qaytarish muddati (kun), 0 — cheksiz (O8, Sozlamalar → Savdo). */
    int returnDays() {
        return settings.intValue(SettingKey.returnDays);
    }

    @Transactional(readOnly = true)
    List<ReturnableLine> saleLines(Actor actor, long saleId) {
        return lines(saleHead(actor, saleId, false));
    }

    /**
     * Qaytariladigan qatorlar; narx — «Vozvrat» narx turidan (SPEC 6, prototip qmLinesFor), yo'q bo'lsa — sotuv narxi.
     * Mijoz to'lagandan ko'p qaytarilmaydi: vozvrat narxi sotuv narxidan oshsa (masalan, E7 chegirmasi) — sotuv narxi.
     */
    private List<ReturnableLine> lines(SaleHead sale) {
        List<ReturnableLine> raw = rawLines(sale.id());
        Map<Long, Money> vz = prices.returnPrices(sale.branchId(), raw.stream().map(ReturnableLine::productId).distinct().toList(),
                LocalDate.now(clock.withZone(TASHKENT)));
        return raw.stream().map(l -> {
            Money v = vz.get(l.productId());
            Money sold = new Money(new BigDecimal(l.price()));
            return v != null && v.amount().compareTo(sold.amount()) < 0
                    ? new ReturnableLine(l.saleLineId(), l.productId(), l.productCode(), l.productName(), l.marked(), l.batchId(),
                            l.batchNumber(), l.expiryDate(), l.sold(), l.returned(), l.left(), money(v.amount()))
                    : l;
        }).toList();
    }

    private List<ReturnableLine> rawLines(long saleId) {
        return jdbc.sql("""
                SELECT sl.id, sl.product_id, p.code, p.name, p.marked, sl.batch_id, b.number AS batch_number, b.expiry_date, sl.qty, sl.price,
                """ + RETURNED_SQL + """
                 AS returned
                FROM sale_line sl JOIN product p ON p.id = sl.product_id JOIN batch b ON b.id = sl.batch_id
                JOIN sales_order_line ol ON ol.id = sl.order_line_id
                WHERE sl.sale_id = :s ORDER BY ol.line_no, sl.id""")
                .param("s", saleId)
                .query((rs, n) -> {
                    int sold = rs.getInt("qty");
                    int returned = rs.getInt("returned");
                    return new ReturnableLine(rs.getLong("id"), rs.getLong("product_id"), rs.getString("code"), rs.getString("name"),
                            rs.getBoolean("marked"), rs.getLong("batch_id"), rs.getString("batch_number"),
                            rs.getDate("expiry_date").toLocalDate(), sold, returned, Math.max(0, sold - returned),
                            money(rs.getBigDecimal("price")));
                })
                .list();
    }

    private record SaleHead(long id, String number, long orderId, long branchId, String branchCode, long customerId, String customer,
            long warehouseId, LocalDate deliveredOn) {}

    /** Yetkazilgan, o'tkazilgan sotuv (filial doirasida). lock — sotuv qatori qulflanadi (bir sotuvga parallel QM navbatlanadi). */
    private SaleHead saleHead(Actor actor, long saleId, boolean lock) {
        SaleHead s = jdbc.sql("""
                SELECT s.id, s.number, s.order_id, s.branch_id, br.code, s.customer_id, c.name AS customer, s.warehouse_id, s.status,
                       o.status AS order_status, (o.status_changed_at AT TIME ZONE 'Asia/Tashkent')::date AS delivered_on
                FROM sale s JOIN sales_order o ON o.id = s.order_id JOIN branch br ON br.id = s.branch_id
                JOIN counterparty c ON c.id = s.customer_id
                WHERE s.id = :id""" + (lock ? " FOR UPDATE OF s" : ""))
                .param("id", saleId)
                .query((rs, n) -> "POSTED".equals(rs.getString("status")) && "DELIVERED".equals(rs.getString("order_status"))
                        ? new SaleHead(rs.getLong("id"), rs.getString("number"), rs.getLong("order_id"), rs.getLong("branch_id"),
                                rs.getString("code"), rs.getLong("customer_id"), rs.getString("customer"), rs.getLong("warehouse_id"),
                                rs.getDate("delivered_on").toLocalDate())
                        : null)
                .optional()
                .orElse(null);
        if (s == null || !actor.canAccessBranch(s.branchId()) || !zoneScope.visible(s.customerId())) {
            throw YuzplusException.notFound("qm.saleNotFound");
        }
        return s;
    }

    // ===== Yozish =====

    @Transactional
    long create(Actor actor, CustomerReturnRequest r, boolean canApprove, boolean canLate) {
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        // Takror (javob yoʻqolgan) — oʻsha QM, ikkinchisi yaratilmaydi (qarz ikki marta kamaymaydi)
        Optional<Long> again = clientRequests.replay(ClientRequests.Doc.CUSTOMER_RETURN, r.clientRequestId(), actor.employeeId(),
                ClientRequests.fields("sale_id", r.saleId(), "note", ClientRequests.exact(note)));
        if (again.isPresent()) {
            // Qatorlar (sotuv qatori → miqdor, sabab) ham oʻsha boʻlishi shart — boshqasi jimgina qaytmaydi
            Map<Long, String> stored = new HashMap<>();
            jdbc.sql("SELECT sale_line_id, qty, reason FROM customer_return_line WHERE customer_return_id = :id")
                    .param("id", again.get())
                    .query((rs, i) -> stored.put(rs.getLong("sale_line_id"), rs.getLong("qty") + "|" + rs.getString("reason")))
                    .list();
            Map<Long, String> sent = new HashMap<>();
            for (CustomerReturnLineRequest l : r.lines()) {
                sent.merge(l.saleLineId(), l.qty() + "|" + l.reason().name(), (x, y) -> x + "," + y);
            }
            if (!stored.equals(sent)) {
                throw clientRequests.changed(ClientRequests.Doc.CUSTOMER_RETURN, again.get());
            }
            return again.get();
        }
        SaleHead sale = saleHead(actor, r.saleId(), true);
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        int limit = returnDays();
        boolean late = limit > 0 && ChronoUnit.DAYS.between(sale.deliveredOn(), today) > limit;
        if (late && !canLate) {
            throw YuzplusException.forbidden("qm.lateReturn", limit);
        }
        if (r.lines().stream().anyMatch(l -> l.reason() == Reason.RECALL)) {
            throw YuzplusException.badRequest("qm.recallReasonManual");
        }
        return insert(actor, sale, r.lines(), note, late, null, canApprove, r.clientRequestId());
    }

    /**
     * TK-4/3: rekolkatsiya boʻyicha QM loyihasi — sotuvning shu partiyalardagi qaytarilmagan hamma qatorlari (qolgan miqdor), sabab
     * RECALL, hujjat rekolkatsiyaga bogʻlanadi. Qaytarish muddati (O8) toʻsiq emas; darhol qabul qilinmaydi — ombor tovarni sanab
     * qabul qiladi («Qabul kutilmoqda»). Qaytariladigan qator qolmagan boʻlsa — boʻsh.
     */
    @Transactional
    Optional<Long> createForRecall(Actor actor, long saleId, long recallId, String note, Set<Long> batchIds) {
        SaleHead sale = saleHead(actor, saleId, true);
        List<CustomerReturnLineRequest> req = lines(sale).stream()
                .filter(l -> batchIds.contains(l.batchId()) && l.left() > 0)
                .map(l -> new CustomerReturnLineRequest(l.saleLineId(), l.left(), Reason.RECALL))
                .toList();
        if (req.isEmpty()) {
            return Optional.empty();
        }
        String n = note.length() > 500 ? note.substring(0, 500) : note;
        // rekolkatsiyada qaytarish muddati qoʻllanmaydi — «kech» belgisi qoʻyilmaydi
        return Optional.of(insert(actor, sale, req, n, false, recallId, false, null));
    }

    private long insert(Actor actor, SaleHead sale, List<CustomerReturnLineRequest> requested, String note, boolean late, Long recallId,
            boolean canApprove, UUID clientRequestId) {
        Map<Long, ReturnableLine> avail = lines(sale).stream()
                .collect(Collectors.toMap(ReturnableLine::saleLineId, l -> l, (a, b) -> a, LinkedHashMap::new));
        Set<Long> seen = new HashSet<>();
        Money total = Money.ZERO;
        record P(CustomerReturnLineRequest req, ReturnableLine line, Money amount) {}
        List<P> priced = new ArrayList<>();
        QtyScales.Scales sc = qtyScales.of(avail.values().stream().map(ReturnableLine::productId).toList());
        for (CustomerReturnLineRequest l : requested) {
            ReturnableLine a = avail.get(l.saleLineId());
            if (a == null || !seen.add(l.saleLineId())) {
                throw YuzplusException.badRequest("qm.lineInvalid");
            }
            if (l.qty() > a.left()) {
                throw YuzplusException.conflict("qm.qtyExceeds", a.productName(), a.left());
            }
            if (l.reason() == Reason.OTHER && note == null) {
                throw YuzplusException.badRequest("qm.noteRequired");
            }
            Money amount = sc.amount(new Money(new BigDecimal(a.price())), a.productId(), l.qty());
            total = total.plus(amount);
            priced.add(new P(l, a, amount));
        }
        String number = numbers.next(DocumentPrefix.QM, sale.branchCode()).toString();
        long id = jdbc.sql("""
                INSERT INTO customer_return (number, branch_id, sale_id, order_id, customer_id, warehouse_id, return_date, note, total, created_by,
                                             late, recall_id, client_request_id)
                VALUES (:n, :b, :s, :o, :c, :w, :d, :note, :t, :by, :late, :rq, :crid) RETURNING id""")
                .param("crid", clientRequestId)
                .param("late", late)
                .param("rq", recallId)
                .param("n", number)
                .param("b", sale.branchId())
                .param("s", sale.id())
                .param("o", sale.orderId())
                .param("c", sale.customerId())
                .param("w", sale.warehouseId())
                .param("d", Date.valueOf(LocalDate.now(clock.withZone(TASHKENT))))
                .param("note", note)
                .param("t", total.amount())
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        int no = 0;
        long qty = 0;
        for (P p : priced) {
            jdbc.sql("""
                    INSERT INTO customer_return_line (customer_return_id, line_no, sale_line_id, product_id, batch_id, qty, price, amount, reason)
                    VALUES (:h, :no, :sl, :p, :b, :q, :price, :a, :r)""")
                    .param("h", id)
                    .param("no", ++no)
                    .param("sl", p.line().saleLineId())
                    .param("p", p.line().productId())
                    .param("b", p.line().batchId())
                    .param("q", p.req().qty())
                    .param("price", new BigDecimal(p.line().price()))
                    .param("a", p.amount().amount())
                    .param("r", p.req().reason().name())
                    .update();
            qty += p.req().qty();
        }
        audit.record(AuditEntry.of("qm.create", "customer_return", id)
                .change(null, recallId == null
                        ? Map.of("number", number, "sale", sale.number(), "lines", priced.size(), "total", total.toString(), "late", late)
                        : Map.of("number", number, "sale", sale.number(), "lines", priced.size(), "total", total.toString(), "late", late,
                                "recall", recallId)),
                actor);
        if (canApprove) {
            doPost(actor, id);
        } else {
            notifications.notify("qm.approve", sale.branchId(), List.of(),
                    notifications.message("qm.accept", "qm.accept", VIEW_LINK + id, "qm.accept:" + id, number, sale.customer(),
                            String.valueOf(qty)));
        }
        return id;
    }

    @Transactional
    void approve(Actor actor, long id) {
        doPost(actor, id);
    }

    private record Head(long id, String number, long branchId, long saleId, long customerId, long warehouseId, String note, String status,
            long createdBy) {}

    private Head lockHead(Actor actor, long id) {
        Head h = jdbc.sql("""
                SELECT id, number, branch_id, sale_id, customer_id, warehouse_id, note, status, created_by FROM customer_return
                WHERE id = :id FOR UPDATE""")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("sale_id"),
                        rs.getLong("customer_id"), rs.getLong("warehouse_id"), rs.getString("note"), rs.getString("status"),
                        rs.getLong("created_by")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .filter(x -> zoneScope.orderVisible(x.customerId(), x.createdBy()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!"PENDING".equals(h.status())) {
            throw YuzplusException.conflict("qm.notPending");
        }
        return h;
    }

    private void doPost(Actor actor, long id) {
        Head h = lockHead(actor, id);
        SaleHead sale = saleHead(actor, h.saleId(), true);
        record L(long saleLineId, long productId, long batchId, int qty, BigDecimal price, BigDecimal amount, String reason,
                BigDecimal vatRate, BigDecimal cost, int sold, int posted) {}
        List<L> lines = jdbc.sql("""
                SELECT l.sale_line_id, l.product_id, l.batch_id, l.qty, l.price, l.amount, l.reason, sl.vat_rate, sl.cost, sl.qty AS sold,
                       (SELECT coalesce(sum(r.qty), 0) FROM sales_return_line r JOIN sales_return rh ON rh.id = r.return_id WHERE r.sale_line_id = sl.id AND rh.cancelled_at IS NULL) AS posted
                FROM customer_return_line l JOIN sale_line sl ON sl.id = l.sale_line_id
                WHERE l.customer_return_id = :id ORDER BY l.line_no""")
                .param("id", id)
                .query((rs, n) -> new L(rs.getLong("sale_line_id"), rs.getLong("product_id"), rs.getLong("batch_id"), rs.getInt("qty"),
                        rs.getBigDecimal("price"), rs.getBigDecimal("amount"), rs.getString("reason"), rs.getBigDecimal("vat_rate"),
                        rs.getBigDecimal("cost"), rs.getInt("sold"), rs.getInt("posted")))
                .list();
        // Sotuv qulflangan — o'tkazilgan QM (qisman yetkazish ham) bilan birga sotilgandan oshmasligi qayta tekshiriladi.
        for (L l : lines) {
            if (l.posted() + l.qty() > l.sold()) {
                String product = jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", l.productId()).query(String.class).single();
                throw YuzplusException.conflict("qm.qtyExceeds", product, Math.max(0, l.sold() - l.posted()));
            }
        }
        long quarantine = jdbc.sql("SELECT id FROM zone WHERE warehouse_id = :w AND type = 'QUARANTINE' AND active ORDER BY id LIMIT 1")
                .param("w", h.warehouseId())
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.conflict("receipt.zoneMissing", "Karantin"));
        Money total = Money.ZERO;
        Money vatTotal = Money.ZERO;
        Money costTotal = Money.ZERO;
        List<BigDecimal> vats = new ArrayList<>();
        QtyScales.Scales sc = qtyScales.of(lines.stream().map(L::productId).toList());
        for (L l : lines) {
            Money vat = new Money(l.amount().multiply(l.vatRate()).divide(BigDecimal.valueOf(100).add(l.vatRate()), Money.SCALE,
                    RoundingMode.HALF_UP));
            vats.add(vat.amount());
            total = total.plus(new Money(l.amount()));
            vatTotal = vatTotal.plus(vat);
            costTotal = costTotal.plus(sc.amount(new Money(l.cost()), l.productId(), l.qty()));
        }
        String reasons = lines.stream().map(L::reason).distinct().collect(Collectors.joining(", "));
        String why = h.note() == null ? reasons : reasons + ": " + h.note();
        long srId = jdbc.sql("""
                INSERT INTO sales_return (number, sale_id, order_id, branch_id, warehouse_id, customer_id, trip_id, return_date, total, vat_total,
                                          cost_total, reason, created_by)
                VALUES (:n, :s, :o, :b, :w, :c, NULL, :d, :total, :vat, :cost, :r, :by) RETURNING id""")
                .param("n", h.number())
                .param("s", sale.id())
                .param("o", sale.orderId())
                .param("b", h.branchId())
                .param("w", h.warehouseId())
                .param("c", h.customerId())
                .param("d", Date.valueOf(LocalDate.now(clock.withZone(TASHKENT))))
                .param("total", total.amount())
                .param("vat", vatTotal.amount())
                .param("cost", costTotal.amount())
                .param("r", why.length() > 300 ? why.substring(0, 300) : why)
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        List<StockLedger.Move> moves = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            L l = lines.get(i);
            jdbc.sql("""
                    INSERT INTO sales_return_line (return_id, sale_line_id, product_id, batch_id, qty, price, amount, vat_rate, vat_amount, cost)
                    VALUES (:r, :sl, :p, :b, :q, :price, :a, :vr, :va, :c)""")
                    .param("r", srId)
                    .param("sl", l.saleLineId())
                    .param("p", l.productId())
                    .param("b", l.batchId())
                    .param("q", l.qty())
                    .param("price", l.price())
                    .param("a", l.amount())
                    .param("vr", l.vatRate())
                    .param("va", vats.get(i))
                    .param("c", l.cost())
                    .update();
            moves.add(StockLedger.Move.in(quarantine, l.batchId(), l.qty()));
        }
        stock.post(new StockLedger.DocRef(OrderSales.RETURN_DOC_TYPE, srId, h.number()), moves);
        parties.record(new PartyLedger.DocRef(OrderSales.RETURN_DOC_TYPE, srId, h.number()), h.branchId(), h.customerId(),
                PartyLedger.Side.CUSTOMER, new Money(total.amount().negate()), null, "Mijozdan qaytarish (" + sale.number() + ")",
                new PartyLedger.DocRef(OrderSales.DOC_TYPE, sale.id(), sale.number()));
        jdbc.sql("""
                UPDATE customer_return SET status = 'POSTED', posted_by = :by, posted_at = now(), sales_return_id = :sr, version = version + 1
                WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("sr", srId)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("qm.post", "customer_return", id)
                .change(Map.of("status", "PENDING"), Map.of("status", "POSTED", "total", total.toString(), "zone", "QUARANTINE")), actor);
    }

    @Transactional
    void reject(Actor actor, long id, String reason) {
        Head h = lockHead(actor, id);
        String why = reason.strip();
        jdbc.sql("""
                UPDATE customer_return SET status = 'REJECTED', rejected_by = :by, rejected_at = now(), reject_reason = :r, version = version + 1
                WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("id", h.id())
                .update();
        audit.record(AuditEntry.of("qm.reject", "customer_return", id).change(Map.of("status", "PENDING"), Map.of("status", "REJECTED"))
                .withReason(why), actor);
    }

    /**
     * O'tkazilgan QM ni bekor qilish (prototip tryCancel/qmBlock): Karantindan tovar chiqadi, mijoz qarzi qaytadi (storno),
     * sales_return bekor qilingan deb belgilanadi (hisobotlardan chiqadi), qaytarish miqdori bo'shaydi. Karantindagi partiya
     * keyingi hujjat bilan chiqarilgan bo'lsa — rad etiladi ({@code qm.cancelBlocked}, hujjat raqamlari bilan).
     */
    @Transactional
    void cancel(Actor actor, long id, String reason) {
        record C(String number, long branchId, long saleId, long customerId, long warehouseId, String status, Long srId, Timestamp postedAt,
                BigDecimal total, long createdBy) {}
        C h = jdbc.sql("""
                SELECT number, branch_id, sale_id, customer_id, warehouse_id, status, sales_return_id, posted_at, total, created_by
                FROM customer_return WHERE id = :id FOR UPDATE""")
                .param("id", id)
                .query((rs, n) -> new C(rs.getString("number"), rs.getLong("branch_id"), rs.getLong("sale_id"), rs.getLong("customer_id"),
                        rs.getLong("warehouse_id"), rs.getString("status"), (Long) rs.getObject("sales_return_id"), rs.getTimestamp("posted_at"),
                        rs.getBigDecimal("total"), rs.getLong("created_by")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .filter(x -> zoneScope.orderVisible(x.customerId(), x.createdBy()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!"POSTED".equals(h.status()) || h.srId() == null) {
            throw YuzplusException.conflict("qm.notPosted");
        }
        String saleNumber = jdbc.sql("SELECT number FROM sale WHERE id = :s").param("s", h.saleId()).query(String.class).single();
        // Karantinga kirgan harakatlar (o'tkazishda yozilgan) — shu zona va partiyalardan qaytarib chiqariladi
        record In(long zoneId, long batchId, long productId, int qty) {}
        List<In> ins = jdbc.sql("""
                SELECT zone_id, batch_id, product_id, sum(qty) AS qty FROM stock_move
                WHERE doc_type = :t AND doc_id = :sr AND qty > 0 GROUP BY zone_id, batch_id, product_id ORDER BY batch_id""")
                .param("t", OrderSales.RETURN_DOC_TYPE)
                .param("sr", h.srId())
                .query((rs, n) -> new In(rs.getLong("zone_id"), rs.getLong("batch_id"), rs.getLong("product_id"), rs.getInt("qty")))
                .list();
        for (In in : ins) {
            int have = jdbc.sql("SELECT qty FROM stock_balance WHERE zone_id = :z AND batch_id = :b FOR UPDATE")
                    .param("z", in.zoneId())
                    .param("b", in.batchId())
                    .query(Integer.class)
                    .optional()
                    .orElse(0);
            if (have < in.qty()) {
                String product = jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", in.productId()).query(String.class).single();
                List<String> docs = jdbc.sql("""
                        SELECT doc_number FROM stock_move WHERE zone_id = :z AND batch_id = :b AND qty < 0 AND occurred_at >= :at
                        GROUP BY doc_number ORDER BY min(id)""")
                        .param("z", in.zoneId())
                        .param("b", in.batchId())
                        .param("at", h.postedAt())
                        .query(String.class)
                        .list();
                throw YuzplusException.conflict("qm.cancelBlocked", product, in.qty() - have, docs.isEmpty() ? "—" : String.join(", ", docs));
            }
        }
        String why = reason.strip();
        stock.post(new StockLedger.DocRef(OrderSales.RETURN_DOC_TYPE, h.srId(), h.number()),
                ins.stream().map(in -> StockLedger.Move.out(in.zoneId(), in.batchId(), in.qty())).toList());
        parties.record(new PartyLedger.DocRef(OrderSales.RETURN_DOC_TYPE, h.srId(), h.number()), h.branchId(), h.customerId(),
                PartyLedger.Side.CUSTOMER, new Money(h.total()), null, "Mijozdan qaytarish bekor qilindi (" + saleNumber + "): " + why,
                new PartyLedger.DocRef(OrderSales.DOC_TYPE, h.saleId(), saleNumber));
        jdbc.sql("UPDATE sales_return SET cancelled_by = :by, cancelled_at = now(), cancel_reason = :r WHERE id = :sr")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("sr", h.srId())
                .update();
        jdbc.sql("""
                UPDATE customer_return SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r, version = version + 1
                WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", why)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("qm.cancel", "customer_return", id)
                .change(Map.of("status", "POSTED"), Map.of("status", "CANCELLED", "total", new Money(h.total()).toString()))
                .withReason(why), actor);
    }
}
