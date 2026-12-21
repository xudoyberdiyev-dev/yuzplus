package uz.yuzplus.sales.order;

import java.util.List;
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

    @EventListener
    void on(BatchRecalled e) {
        record Order(long id, String number, long branchId, String status) {}
        for (BatchRecalled.ReleasedDoc d : e.released()) {
            if (!Orders.DOC_TYPE.equals(d.docType())) {
                continue;
            }
            Order o = jdbc.sql("SELECT id, number, branch_id, status FROM sales_order WHERE id = :id")
                    .param("id", d.docId())
                    .query((rs, n) -> new Order(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("status")))
                    .optional()
                    .orElse(null);
            if (o == null) {
                continue;
            }
            String note = e.number() + " · " + e.series() + " · " + d.qty();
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
                    "/warehouse?tab=issues&issue=" + issue, "order.issue:" + issue, o.number(), e.product(), e.series(), d.qty()));
        }
    }
}
