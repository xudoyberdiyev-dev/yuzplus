package uz.yuzplus.sales.order;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.sales.order.OrderModels.CodesOwner;
import uz.yuzplus.sales.order.OrderModels.OrderStatus;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/**
 * O10b (egasi 13.11.2026): buyurtma markirovka kodlarining egasi — «Mijoz nomiga» yoki «Zaxira kodlarga».
 * Standart to'lov turidan: Perechisleniye (TRANSFER) → mijoz nomiga; Naqd / Terminal / Online → zaxira kodlarga.
 * Ombor mudiri, Filial rahbari, Direktor ({@code marking.owner}) buyurtma yopilguncha o'zgartira oladi.
 * Yetkazilganda «Zaxira kodlarga» bo'lsa — kodlar «Zaxira kodlar» ga tushadi ({@link #onDelivered}).
 */
@Service
class CodesOwners {

    /** Buyurtma darajasidagi samarali egasi (SQL ifoda, {@code o} — sales_order): qo'lda tanlov yoki to'lov turidan. */
    static final String EFFECTIVE = "coalesce(o.codes_owner, CASE WHEN o.payment_type = 'TRANSFER' THEN 'CUSTOMER' ELSE 'RESERVE' END)";

    /**
     * O26: dori qatori egasi (SQL ifoda, {@code l} — sales_order_line, {@code o} — uning buyurtmasi): qator tanlovi → buyurtma tanlovi →
     * to'lov turi. Kodlar (quti va donalar) qatorga bog'langan — qator tomoniga birga o'tadi.
     */
    static final String LINE_EFFECTIVE = "coalesce((SELECT lo.owner FROM sales_order_line_owner lo WHERE lo.line_id = l.id), " + EFFECTIVE + ")";

    /** O26: buyurtma zaxira holati — markirovkali qatorlar bo'yicha. */
    enum CodesMode {
        /** Hech bir qator zaxiraga emas */
        NONE,
        /** Ayrim qatorlar zaxiraga */
        PARTIAL,
        /** Barcha markirovkali qatorlar zaxiraga */
        FULL
    }

    /** O26: markirovkali qator egasi; manual — qatorning o'zida tanlangan. */
    record LineOwner(long lineId, CodesOwner owner, boolean manual) {}

    /** Yopilgan buyurtmada egasi o'zgarmaydi. */
    private static final Set<OrderStatus> CLOSED = Set.of(OrderStatus.DELIVERED, OrderStatus.UNDELIVERED, OrderStatus.REJECTED,
            OrderStatus.CANCELLED);

    private final JdbcClient jdbc;
    private final AuditLog audit;

    CodesOwners(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    record Info(CodesOwner owner, boolean manual) {}

    static Info info(JdbcClient jdbc, long orderId) {
        return jdbc.sql("SELECT " + EFFECTIVE + " AS owner, o.codes_owner IS NOT NULL AS manual FROM sales_order o WHERE o.id = :id")
                .param("id", orderId)
                .query((rs, n) -> new Info(CodesOwner.valueOf(rs.getString("owner")), rs.getBoolean("manual")))
                .single();
    }

    /** Markirovkali (p.marked) qatorlar egasi, qator tartibida. */
    static List<LineOwner> lineOwners(JdbcClient jdbc, long orderId) {
        return jdbc.sql("SELECT l.id, " + LINE_EFFECTIVE + """
                 AS owner, EXISTS (SELECT 1 FROM sales_order_line_owner lo WHERE lo.line_id = l.id) AS manual
                FROM sales_order_line l JOIN sales_order o ON o.id = l.order_id JOIN product p ON p.id = l.product_id
                WHERE l.order_id = :o AND p.marked ORDER BY l.line_no""")
                .param("o", orderId)
                .query((rs, n) -> new LineOwner(rs.getLong("id"), CodesOwner.valueOf(rs.getString("owner")), rs.getBoolean("manual")))
                .list();
    }

    /** Zaxira holati: markirovkali qator yo'q bo'lsa — buyurtma egasidan (zaxira → FULL). */
    static CodesMode mode(List<LineOwner> lines, CodesOwner orderOwner) {
        if (lines.isEmpty()) {
            return orderOwner == CodesOwner.RESERVE ? CodesMode.FULL : CodesMode.NONE;
        }
        long reserve = lines.stream().filter(l -> l.owner() == CodesOwner.RESERVE).count();
        return reserve == 0 ? CodesMode.NONE : reserve == lines.size() ? CodesMode.FULL : CodesMode.PARTIAL;
    }

    /**
     * O26: bitta dori qatori egasi. Markirovkachi ({@code manager = false}) — faqat «Markirovkada» holatida; rahbar ({@code marking.owner})
     * — yetkazilguncha. Har o'zgarish auditga.
     */
    @Transactional
    List<LineOwner> setLine(Actor actor, long orderId, long lineId, CodesOwner owner, boolean manager) {
        record Head(long branchId, OrderStatus status) {}
        Head h = jdbc.sql("SELECT o.branch_id, o.status FROM sales_order o WHERE o.id = :id FOR UPDATE")
                .param("id", orderId)
                .query((rs, n) -> new Head(rs.getLong("branch_id"), OrderStatus.valueOf(rs.getString("status"))))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (CLOSED.contains(h.status())) {
            throw YuzplusException.conflict("order.codesOwnerClosed");
        }
        if (!manager && h.status() != OrderStatus.MARKING) {
            throw YuzplusException.conflict("order.codesOwnerMarkingOnly");
        }
        LineOwner current = lineOwners(jdbc, orderId).stream().filter(l -> l.lineId() == lineId).findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        jdbc.sql("""
                INSERT INTO sales_order_line_owner (line_id, order_id, owner, set_by) VALUES (:l, :o, :w, :by)
                ON CONFLICT (line_id) DO UPDATE SET owner = EXCLUDED.owner, set_by = EXCLUDED.set_by, set_at = now()""")
                .param("l", lineId).param("o", orderId).param("w", owner.name()).param("by", actor.employeeId())
                .update();
        InvoiceTasks.openIfNeeded(jdbc, orderId);
        if (current.owner() != owner) {
            audit.record(AuditEntry.of("order.lineCodesOwner", "sales_order", orderId)
                    .change(Map.of("lineId", lineId, "codesOwner", current.owner().name()), Map.of("lineId", lineId, "codesOwner", owner.name())));
        }
        return lineOwners(jdbc, orderId);
    }

    @Transactional
    void set(Actor actor, long orderId, CodesOwner owner) {
        record Head(long branchId, OrderStatus status, CodesOwner current) {}
        Head h = jdbc.sql("SELECT o.branch_id, o.status, " + EFFECTIVE + " AS owner FROM sales_order o WHERE o.id = :id FOR UPDATE")
                .param("id", orderId)
                .query((rs, n) -> new Head(rs.getLong("branch_id"), OrderStatus.valueOf(rs.getString("status")),
                        CodesOwner.valueOf(rs.getString("owner"))))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (CLOSED.contains(h.status())) {
            throw YuzplusException.conflict("order.codesOwnerClosed");
        }
        jdbc.sql("UPDATE sales_order SET codes_owner = :w, updated_at = now() WHERE id = :id")
                .param("w", owner.name())
                .param("id", orderId)
                .update();
        // O26: buyurtma bo'yicha tanlov — barcha qatorlar shu tomonga (qator tanlovlari bekor)
        int clearedLines = jdbc.sql("DELETE FROM sales_order_line_owner WHERE order_id = :id").param("id", orderId).update();
        // O10d: «Yuklanmoqda» / «Yo'lda» da «Mijoz nomiga» ga o'tsa — faktura vazifasi ochiladi
        InvoiceTasks.openIfNeeded(jdbc, orderId);
        if (h.current() != owner || clearedLines > 0) {
            audit.record(AuditEntry.of("order.codesOwner", "sales_order", orderId)
                    .change(Map.of("codesOwner", h.current().name()), Map.of("codesOwner", owner.name())));
        }
    }

    /**
     * Buyurtma yetkazildi (to'liq yoki qisman): «Zaxira kodlarga» bo'lsa — sotilgan kodlar «Zaxira kodlar» ga «Zaxirada» holatida tushadi.
     * Yetkazish bilan bitta tranzaksiyada chaqiriladi.
     */
    static void onDelivered(JdbcClient jdbc, long orderId) {
        CodesMode mode = mode(lineOwners(jdbc, orderId), info(jdbc, orderId).owner());
        jdbc.sql("""
                INSERT INTO reserve_code (mark_id, branch_id, coverage)
                SELECT m.id, o.branch_id, :cov FROM sales_order_mark m JOIN sales_order o ON o.id = m.order_id JOIN sales_order_line l ON l.id = m.line_id
                WHERE m.order_id = :o AND m.status = 'SOLD' AND\s""" + LINE_EFFECTIVE + " = 'RESERVE' ON CONFLICT (mark_id) DO NOTHING")
                .param("o", orderId)
                .param("cov", mode == CodesMode.PARTIAL ? "PARTIAL" : "FULL")
                .update();
    }

    /**
     * Qisman yetkazish: to'liq qaytgan (qator, partiya) kodlari «Qaytarilgan» ga o'tadi (qaysi dona qaytgani noma'lum bo'lsa — qisman
     * qaytgan partiya kodlari sotilgan holatda qoladi). {@link #onDelivered} dan oldin chaqiriladi.
     */
    static void onPartialReturn(JdbcClient jdbc, long orderId, long returnId, long by, String reason) {
        jdbc.sql("""
                UPDATE sales_order_mark m SET status = 'RETURNED', closed_by = :by, closed_at = now(), close_reason = :r
                FROM (SELECT sl.order_line_id, sl.batch_id FROM sale_line sl JOIN sales_return_line rl ON rl.sale_line_id = sl.id
                      WHERE rl.return_id = :ret GROUP BY sl.id, sl.order_line_id, sl.batch_id, sl.qty HAVING sum(rl.qty) >= sl.qty) full_ret
                WHERE m.order_id = :o AND m.status = 'SOLD' AND m.line_id = full_ret.order_line_id AND m.batch_id = full_ret.batch_id""")
                .param("by", by)
                .param("r", reason)
                .param("ret", returnId)
                .param("o", orderId)
                .update();
    }
}
