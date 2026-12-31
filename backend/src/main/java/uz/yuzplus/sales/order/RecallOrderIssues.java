package uz.yuzplus.sales.order;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.inventory.BatchRecalled;
import uz.yuzplus.notification.Notifications;

/**
 * TK-4/2: seriya qaytarib olinganda zahirasi boʻshagan buyurtmalarga «Muammo» (sabab — «Partiya mos emas») yoziladi va navbat
 * egalariga ({@code orders.queue}) xabar boradi: operator/ombor mudiri boshqa seriyani tanlaydi (yigʻishda «Boshqa partiyadan
 * oldim» yoki qayta zahira). Rekolkatsiya tranzaksiyasi ichida (sinxron) — muammo yozilmasa rekolkatsiya ham yozilmaydi.
 */
@Component
class RecallOrderIssues {

    private final JdbcClient jdbc;
    private final Notifications notifications;

    RecallOrderIssues(JdbcClient jdbc, Notifications notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    /** Yigʻilgan, hali joʻnatilmagan buyurtma holatlari (tovar Joʻnatish zonasida). */
    private static final List<String> PICKED = List.of("PICKING", "MARKING", "CHECKING", "DOCUMENTING", "LOADING");

    /** Qulf tartibi: bogʻliq buyurtmalar id boʻyicha — yigʻish/tahrir kabi «buyurtma → qoldiq». */
    @EventListener
    void on(BatchRecalled.Starting e) {
        jdbc.sql("""
                SELECT id FROM sales_order WHERE id IN (
                    SELECT doc_id FROM stock_reservation WHERE doc_type = :t AND status = 'ACTIVE' AND batch_id IN (:b)
                    UNION SELECT p.order_id FROM sales_order_pick p JOIN sales_order o ON o.id = p.order_id
                          WHERE p.batch_id IN (:b) AND o.status IN (:st))
                ORDER BY id FOR UPDATE""")
                .param("t", Orders.DOC_TYPE)
                .param("b", e.batchIds())
                .param("st", PICKED)
                .query(Long.class)
                .list();
    }

    private record Order(long id, String number, long branchId, String status) {}

    @EventListener
    void on(BatchRecalled e) {
        Set<Long> done = new HashSet<>();
        for (BatchRecalled.ReleasedDoc d : e.released()) {
            if (!Orders.DOC_TYPE.equals(d.docType())) {
                continue;
            }
            Order o = jdbc.sql("SELECT id, number, branch_id, status FROM sales_order WHERE id = :id")
                    .param("id", d.docId())
                    .query((rs, n) -> new Order(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("status")))
                    .optional()
                    .orElse(null);
            if (o != null && done.add(o.id())) {
                issue(e, o, d.qty());
            }
        }
        // Yigʻib boʻlingan (zahira isteʼmol qilingan), hali joʻnatilmagan buyurtmalar — tovarni Joʻnatish zonasidan qaytarish kerak
        record Picked(Order order, int qty) {}
        List<Picked> picked = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, o.status, sum(p.qty)::int AS qty
                FROM sales_order_pick p JOIN sales_order o ON o.id = p.order_id
                WHERE p.batch_id IN (:b) AND o.status IN (:st)
                GROUP BY o.id, o.number, o.branch_id, o.status ORDER BY o.id""")
                .param("b", e.batchIds())
                .param("st", PICKED)
                .query((rs, n) -> new Picked(new Order(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"),
                        rs.getString("status")), rs.getInt("qty")))
                .list();
        for (Picked p : picked) {
            if (done.add(p.order().id())) {
                issue(e, p.order(), p.qty());
            }
        }
    }

    private void issue(BatchRecalled e, Order o, int qty) {
        String note = e.number() + " · " + e.series() + " · " + qty;
        long issue = jdbc.sql("""
                INSERT INTO sales_order_issue (order_id, stage, reason, note, created_by)
                VALUES (:o, :s, 'WRONG_BATCH', :n, :by) RETURNING id""")
                .param("o", o.id())
                .param("s", o.status())
                .param("n", note)
                .param("by", e.employeeId())
                .query(Long.class)
                .single();
        notifications.notify("orders.queue", o.branchId(), List.of(), notifications.message("order.issue", "order.recalled",
                "/warehouse?tab=issues&issue=" + issue, "order.issue:" + issue, o.number(), e.product(), e.series(), qty));
    }
}
