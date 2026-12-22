package uz.yuzplus.finance.custody;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CustodyJournal;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * V2-M4-2: javobgarlik jurnali ({@code custody_entry}, faqat qoʻshiladi — bazada trigger). Qoldiq — kirgan − chiqqan, faqat jurnaldan
 * (alohida qoldiq jadvali yoʻq, shuning uchun jurnal bilan ajrab qolmaydi). Yozuv chaqiruvchi hujjat tranzaksiyasida.
 */
@Service
class Custody implements CustodyJournal {

    record CustodyBalance(Holder type, long id, String name, long branchId, String balance, Instant lastAt) {}

    record CustodyEntry(long id, long branchId, Event event, Holder fromType, long fromId, String fromName, Holder toType, long toId, String toName,
            String amount, @Schema(nullable = true) Long tripId, @Schema(nullable = true) String tripNumber, @Schema(nullable = true) Long stopId,
            @Schema(nullable = true) Long orderId, @Schema(nullable = true) String orderNumber, @Schema(nullable = true) String note,
            @Schema(nullable = true) String createdBy, Instant createdAt) {}

    private final JdbcClient jdbc;

    Custody(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public Money driverBalance(long driverId) {
        return new Money(jdbc.sql("""
                SELECT coalesce(sum(CASE WHEN to_type = 'DRIVER' AND to_id = :d THEN amount ELSE 0 END), 0)
                     - coalesce(sum(CASE WHEN from_type = 'DRIVER' AND from_id = :d THEN amount ELSE 0 END), 0)
                FROM custody_entry WHERE (to_type = 'DRIVER' AND to_id = :d) OR (from_type = 'DRIVER' AND from_id = :d)""")
                .param("d", driverId)
                .query(java.math.BigDecimal.class)
                .single());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void move(Actor actor, long branchId, Event event, Party from, Party to, Money amount, Ref ref, String note) {
        Objects.requireNonNull(event);
        Objects.requireNonNull(from);
        Objects.requireNonNull(to);
        if (amount == null || amount.isZero()) {
            return;
        }
        if (amount.isNegative()) {
            throw new IllegalArgumentException("Javobgarlik harakati musbat boʻlishi kerak");
        }
        if (from.equals(to)) {
            return;
        }
        Ref r = ref == null ? Ref.NONE : ref;
        String n = note == null || note.isBlank() ? null : note.strip();
        jdbc.sql("""
                INSERT INTO custody_entry (branch_id, event, from_type, from_id, to_type, to_id, amount, trip_id, stop_id, order_id, note, created_by)
                VALUES (:b, :e, :ft, :fi, :tt, :ti, :a, :trip, :stop, :ord, :n, :by)""")
                .param("b", branchId).param("e", event.name())
                .param("ft", from.type().name()).param("fi", from.id())
                .param("tt", to.type().name()).param("ti", to.id())
                .param("a", amount.amount())
                .param("trip", r.tripId()).param("stop", r.stopId()).param("ord", r.orderId())
                .param("n", n == null ? null : n.length() > 300 ? n.substring(0, 300) : n)
                .param("by", actor == null ? null : actor.employeeId())
                .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void returnsToDriver(Actor actor, long orderId, long tripId, long driverId, boolean fromCustomer) {
        jdbc.sql("""
                INSERT INTO custody_goods_entry (branch_id, event, from_type, from_id, to_type, to_id, pending_id, product_id, batch_id, qty, value,
                                                 trip_id, order_id, created_by)
                SELECT o.branch_id, 'RETURN_TO_CARRY', :ft, CASE WHEN :ft = 'CUSTOMER' THEN o.customer_id ELSE r.warehouse_id END, 'DRIVER', :d,
                       r.id, r.product_id, r.batch_id, r.qty,
                       coalesce((SELECT sum(l.amount) FROM sales_return_line l WHERE l.return_id = r.return_id AND l.batch_id = r.batch_id),
                                      (SELECT sum(l.amount) FROM sale_line l WHERE l.sale_id = r.sale_id AND l.batch_id = r.batch_id), 0),
                       :t, r.order_id, :by
                FROM sales_return_pending r JOIN sales_order o ON o.id = r.order_id
                WHERE r.order_id = :o AND r.received_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM custody_goods_entry g WHERE g.pending_id = r.id AND g.to_type = 'DRIVER')""")
                .param("ft", fromCustomer ? "CUSTOMER" : "WAREHOUSE")
                .param("d", driverId).param("t", tripId).param("o", orderId)
                .param("by", actor == null ? null : actor.employeeId())
                .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void returnReceived(Actor actor, long pendingId, int receivedQty) {
        if (receivedQty < 0) {
            throw new IllegalArgumentException("Qabul miqdori manfiy boʻlmaydi");
        }
        if (receivedQty == 0) {
            return;
        }
        // Haydovchiga oʻtgan yozuv boʻlmasa (reyssiz vozvrat) — jurnal yuritilmaydi
        int n = jdbc.sql("""
                INSERT INTO custody_goods_entry (branch_id, event, from_type, from_id, to_type, to_id, pending_id, product_id, batch_id, qty, value,
                                                 trip_id, order_id, created_by)
                SELECT g.branch_id, 'RETURN_RECEIVED', 'DRIVER', g.to_id, 'WAREHOUSE', r.warehouse_id, g.pending_id, g.product_id, g.batch_id, :q,
                       round(g.value * :q / g.qty, 2), g.trip_id, g.order_id, :by
                FROM custody_goods_entry g JOIN sales_return_pending r ON r.id = g.pending_id
                WHERE g.pending_id = :p AND g.to_type = 'DRIVER' AND :q <= g.qty""")
                .param("p", pendingId).param("q", receivedQty)
                .param("by", actor == null ? null : actor.employeeId())
                .update();
        if (n > 1) {
            throw new IllegalStateException("Vozvrat qatori bir nechta haydovchida: " + pendingId);
        }
    }

    record CustodyGoods(long pendingId, long branchId, long driverId, String driver, long orderId, String orderNumber, long productId, String product,
            String batch, int qty, @Schema(description = "Omborga kelgan (qabul qilinmagan boʻlsa — yoʻq)", nullable = true) Integer received, int openQty,
            @Schema(description = "Haydovchidagi qismning sotuv narxidagi qiymati") String openValue, Instant since,
            @Schema(nullable = true) Instant receivedAt) {}

    /** Haydovchilardagi qaytgan tovar: qabul qilinmagan yoki kam kelgan qatorlar, eskisi avval. */
    @Transactional(readOnly = true)
    List<CustodyGoods> goods(Actor actor, Long branchId, Long driverId) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        // Filial filtri SQL’da (LIMIT dan oldin): bitta filialli xodim uchun — oʻz filiali
        Long scope = branchId != null || actor.allBranches() ? branchId : actor.branchId();
        return jdbc.sql("""
                SELECT g.pending_id, g.branch_id, g.to_id AS driver_id, e.full_name AS driver, g.order_id, o.number AS order_number, g.product_id, p.name AS product,
                       b.number AS batch, g.qty, g.value - coalesce(rc.value, 0) AS open_value, g.created_at, r.received_qty AS received,
                       r.received_at
                FROM custody_goods_entry g JOIN employee e ON e.id = g.to_id JOIN sales_order o ON o.id = g.order_id
                JOIN product p ON p.id = g.product_id JOIN batch b ON b.id = g.batch_id JOIN sales_return_pending r ON r.id = g.pending_id
                LEFT JOIN custody_goods_entry rc ON rc.pending_id = g.pending_id AND rc.event = 'RETURN_RECEIVED'
                -- Qabul qilingani — jurnaldagi RETURN_RECEIVED bilan bir xil (0 ta kelsa yozuv yoʻq — hammasi haydovchida qoladi)
                WHERE g.to_type = 'DRIVER' AND g.qty > coalesce(r.received_qty, 0)
                  AND (CAST(:b AS BIGINT) IS NULL OR g.branch_id = :b) AND (CAST(:d AS BIGINT) IS NULL OR g.to_id = :d)
                ORDER BY g.created_at, g.id LIMIT 500""")
                .param("b", scope).param("d", driverId)
                .query((rs, n) -> {
                    if (!actor.canAccessBranch(rs.getLong("branch_id"))) {
                        return null;
                    }
                    int qty = rs.getInt("qty");
                    Integer received = Rows.intOrNull(rs, "received");
                    int open = qty - (received == null ? 0 : received);
                    Money value = new Money(rs.getBigDecimal("open_value"));
                    return new CustodyGoods(rs.getLong("pending_id"), rs.getLong("branch_id"), rs.getLong("driver_id"), rs.getString("driver"),
                            rs.getLong("order_id"), rs.getString("order_number"), rs.getLong("product_id"), rs.getString("product"),
                            rs.getString("batch"), qty, received, open,
                            value.toString(), rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("received_at") == null ? null : rs.getTimestamp("received_at").toInstant());
                })
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    /** Egasi nomi (koʻrsatish uchun). */
    private static final String NAME = """
            CASE %1$s_type
                WHEN 'DRIVER' THEN (SELECT e.full_name FROM employee e WHERE e.id = %1$s_id)
                WHEN 'CUSTOMER' THEN (SELECT c.name FROM counterparty c WHERE c.id = %1$s_id)
                WHEN 'CASHBOX' THEN (SELECT a.name FROM money_account a WHERE a.id = %1$s_id)
                WHEN 'LOSS' THEN (SELECT b.name FROM branch b WHERE b.id = %1$s_id)
                WHEN 'OPENING' THEN (SELECT b.name FROM branch b WHERE b.id = %1$s_id)
                ELSE '#' || %1$s_id
            END""";

    /** Tur boʻyicha qoʻlidagi summa (0 dan farqlilari), kattasi avval. */
    @Transactional(readOnly = true)
    List<CustodyBalance> balances(Actor actor, Holder type, Long branchId) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        // Filial filtri SQL’da (LIMIT dan oldin): bitta filialli xodim uchun — oʻz filiali
        Long scope = branchId != null || actor.allBranches() ? branchId : actor.branchId();
        String sql = """
                WITH m AS (
                    SELECT branch_id, to_id AS holder_id, amount, created_at FROM custody_entry
                    WHERE to_type = :t AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                    UNION ALL
                    SELECT branch_id, from_id, -amount, created_at FROM custody_entry
                    WHERE from_type = :t AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                ), g AS (
                    SELECT branch_id, holder_id, sum(amount) AS balance, max(created_at) AS last_at FROM m GROUP BY branch_id, holder_id
                    HAVING sum(amount) <> 0
                )
                SELECT g.branch_id, g.holder_id, g.balance, g.last_at, %s AS name
                FROM (SELECT g.*, CAST(:t AS VARCHAR) AS h_type, g.holder_id AS h_id FROM g) g
                ORDER BY g.balance DESC, g.holder_id""".formatted(NAME.formatted("g.h"));
        return jdbc.sql(sql)
                .param("t", type.name())
                .param("b", scope)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new CustodyBalance(type, rs.getLong("holder_id"), rs.getString("name"), rs.getLong("branch_id"),
                                new Money(rs.getBigDecimal("balance")).toString(), rs.getTimestamp("last_at").toInstant())
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    /** Jurnal: egasi (ixtiyoriy) yoki reys boʻyicha, yangilari avval, 500 tagacha. */
    @Transactional(readOnly = true)
    List<CustodyEntry> entries(Actor actor, Holder type, Long holderId, Long branchId, Long tripId) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        // Filial filtri SQL’da (LIMIT dan oldin): bitta filialli xodim uchun — oʻz filiali
        Long scope = branchId != null || actor.allBranches() ? branchId : actor.branchId();
        if (holderId != null && type == null) {
            throw YuzplusException.badRequest("validation.required");
        }
        String sql = """
                SELECT x.id, x.branch_id, x.event, x.from_type, x.from_id, %s AS from_name, x.to_type, x.to_id, %s AS to_name, x.amount,
                       x.trip_id, t.number AS trip_number, x.stop_id, x.order_id, o.number AS order_number, x.note, e.full_name AS created_by,
                       x.created_at
                FROM custody_entry x LEFT JOIN trip t ON t.id = x.trip_id LEFT JOIN sales_order o ON o.id = x.order_id
                LEFT JOIN employee e ON e.id = x.created_by
                WHERE (CAST(:b AS BIGINT) IS NULL OR x.branch_id = :b)
                  AND (CAST(:trip AS BIGINT) IS NULL OR x.trip_id = :trip)
                  AND (CAST(:t AS VARCHAR) IS NULL OR (x.from_type = :t AND (CAST(:h AS BIGINT) IS NULL OR x.from_id = :h))
                                                   OR (x.to_type = :t AND (CAST(:h AS BIGINT) IS NULL OR x.to_id = :h)))
                ORDER BY x.id DESC LIMIT 500""".formatted(NAME.formatted("x.from"), NAME.formatted("x.to"));
        return jdbc.sql(sql)
                .param("b", scope)
                .param("trip", tripId)
                .param("t", type == null ? null : type.name())
                .param("h", holderId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new CustodyEntry(rs.getLong("id"), rs.getLong("branch_id"), Event.valueOf(rs.getString("event")),
                                Holder.valueOf(rs.getString("from_type")), rs.getLong("from_id"), rs.getString("from_name"),
                                Holder.valueOf(rs.getString("to_type")), rs.getLong("to_id"), rs.getString("to_name"),
                                new Money(rs.getBigDecimal("amount")).toString(), rs.getObject("trip_id", Long.class), rs.getString("trip_number"),
                                rs.getObject("stop_id", Long.class), rs.getObject("order_id", Long.class), rs.getString("order_number"),
                                rs.getString("note"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant())
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }
}
