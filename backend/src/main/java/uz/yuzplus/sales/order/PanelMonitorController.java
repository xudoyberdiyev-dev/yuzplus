package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.sales.order.MarkingModels.MarkQueueItem;
import uz.yuzplus.sales.order.OrderModels.OrderStatus;
import uz.yuzplus.sales.order.OrderModels.PickQueueItem;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * V1Y-3 (K3): rahbar uchun Markirovka va Yigʻish panellari kuzatuvi — faqat koʻrish (panels.monitor). Maʼlumot panellarning oʻzidagi
 * navbat soʻrovlaridan (filial doirasi — {@link Actor#scopedTo}); kechikish — mavjud chegaralar: berilgan vaqt (taymer) va filialning
 * kutish chegaralari (NQ). Hech qanday amal yoʻq, tannarx yoʻq.
 */
@RestController
@Tag(name = "panel-monitor", description = "Panellar kuzatuvi (rahbar)")
class PanelMonitorController {

    /** Panel xodimi: hozirgi faol ishi (boʻlsa) va bugun yakunlaganlari. */
    record PanelStaff(long id, String name, @Schema(nullable = true) String branch,
            @Schema(nullable = true, description = "Hozir ishlayotgan buyurtma") Long orderId,
            @Schema(nullable = true) String orderNumber,
            @Schema(nullable = true, description = "Faol ish boshlangan payt") Instant since,
            @Schema(description = "Bugun yakunlaganlari (Toshkent vaqti)") int doneToday) {}

    record MarkingMonitor(List<PanelStaff> staff,
            @Schema(description = "Boshlanmagan — eng uzoq kutayotgani birinchi") List<MarkQueueItem> waiting,
            @Schema(description = "Jarayonda — eng uzoq davom etayotgani birinchi") List<MarkQueueItem> inProgress) {}

    record PickingMonitor(List<PanelStaff> staff,
            @Schema(description = "Navbatda (vaqt berilgan) — eng uzoq kutayotgani birinchi") List<PickQueueItem> waiting,
            @Schema(description = "Yigʻilmoqda — eng uzoq davom etayotgani birinchi") List<PickQueueItem> inProgress) {}

    private final OrderMarking marking;
    private final OrderPicking picking;
    private final JdbcClient jdbc;
    private final CurrentActor currentActor;

    PanelMonitorController(OrderMarking marking, OrderPicking picking, JdbcClient jdbc, CurrentActor currentActor) {
        this.marking = marking;
        this.picking = picking;
        this.jdbc = jdbc;
        this.currentActor = currentActor;
    }

    private Actor actor(Long branchId) {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).scopedTo(branchId);
    }

    @GetMapping("/api/marking/monitor")
    @PreAuthorize("hasAuthority('panels.monitor')")
    @Transactional(readOnly = true)
    @Operation(summary = "V1Y-3: markirovka paneli kuzatuvi (faqat koʻrish)", description = "Markirovkachilar, navbat va jarayondagi buyurtmalar. "
            + "branchId — tepada tanlangan filial (barcha filiallarni koʻradiganlar uchun); boshqalar faqat oʻz filiali.")
    MarkingMonitor marking(@RequestParam(required = false) Long branchId) {
        Actor a = actor(branchId);
        List<MarkQueueItem> all = marking.queue(a);
        return new MarkingMonitor(staff(a, "marking.scan", "marker_id", "mark_started_at", "mark_finished_at", OrderStatus.MARKING),
                all.stream().filter(o -> o.markerId() == null).sorted(Comparator.comparing(PanelMonitorController::waitingSince)).toList(),
                all.stream().filter(o -> o.markerId() != null)
                        .sorted(Comparator.comparing(MarkQueueItem::markStartedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                        .toList());
    }

    @GetMapping("/api/orders/pick-monitor")
    @PreAuthorize("hasAuthority('panels.monitor')")
    @Transactional(readOnly = true)
    @Operation(summary = "V1Y-3: yigʻish paneli kuzatuvi (faqat koʻrish)", description = "Yigʻuvchilar, navbat va yigʻilayotgan buyurtmalar. "
            + "branchId — tepada tanlangan filial (barcha filiallarni koʻradiganlar uchun); boshqalar faqat oʻz filiali.")
    PickingMonitor picking(@RequestParam(required = false) Long branchId) {
        Actor a = actor(branchId);
        List<PickQueueItem> all = picking.queue(a);
        return new PickingMonitor(staff(a, "picking.do", "picker_id", "pick_started_at", "pick_finished_at", OrderStatus.PICKING),
                all.stream().filter(o -> o.status() == OrderStatus.QUEUED).sorted(Comparator.comparing(PanelMonitorController::waitingSince))
                        .toList(),
                all.stream().filter(o -> o.status() == OrderStatus.PICKING)
                        .sorted(Comparator.comparing(PickQueueItem::pickStartedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                        .toList());
    }

    private static Instant waitingSince(MarkQueueItem o) {
        return o.queue() != null ? o.queue().waitingSince() : o.statusChangedAt();
    }

    private static Instant waitingSince(PickQueueItem o) {
        return o.queue() != null ? o.queue().waitingSince() : o.queuedAt();
    }

    /** Panel xodimlari: ruxsat kaliti boʻyicha faol xodimlar (filial doirasida), faol ishi va bugungi yakunlanganlari. */
    private List<PanelStaff> staff(Actor a, String permission, String who, String started, String finished, OrderStatus active) {
        if (!a.allBranches() && a.branchId() == null) {
            return List.of();
        }
        // ustun nomlari — shu sinfdagi doimiylar (foydalanuvchi kiritmaydi)
        return jdbc.sql("""
                SELECT e.id, e.full_name, b.name AS branch, w.id AS order_id, w.number AS order_number, w.started AS since,
                       (SELECT count(*) FROM sales_order d WHERE d.%1$s = e.id AND d.%3$s IS NOT NULL
                          AND (d.%3$s AT TIME ZONE 'Asia/Tashkent')::date = (now() AT TIME ZONE 'Asia/Tashkent')::date) AS done
                FROM employee e JOIN role_permission rp ON rp.role_id = e.role_id AND rp.permission_key = :perm
                LEFT JOIN branch b ON b.id = e.branch_id
                LEFT JOIN LATERAL (SELECT o.id, o.number, o.%2$s AS started FROM sales_order o
                                   WHERE o.%1$s = e.id AND o.status = :st ORDER BY o.id LIMIT 1) w ON true
                WHERE e.status = 'ACTIVE' AND (CAST(:b AS BIGINT) IS NULL OR e.branch_id = :b OR e.all_branches)
                ORDER BY (w.id IS NULL), w.started, e.full_name, e.id""".formatted(who, started, finished))
                .param("perm", permission)
                .param("st", active.name())
                .param("b", a.allBranches() ? null : a.branchId())
                .query((rs, n) -> new PanelStaff(rs.getLong("id"), rs.getString("full_name"), rs.getString("branch"),
                        (Long) rs.getObject("order_id"), rs.getString("order_number"),
                        rs.getTimestamp("since") == null ? null : rs.getTimestamp("since").toInstant(), rs.getInt("done")))
                .list();
    }
}
