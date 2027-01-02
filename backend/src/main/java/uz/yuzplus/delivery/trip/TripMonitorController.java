package uz.yuzplus.delivery.trip;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.delivery.trip.TripModels.TripStatus;
import uz.yuzplus.sales.OrderDispatch;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.BranchStaff;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * V1Y-3 (K3): rahbar uchun Haydovchi paneli kuzatuvi — faqat koʻrish (panels.monitor): haydovchilar, joʻnatishni kutayotgan buyurtmalar
 * va faol reyslar. Kechikish — mavjud chegara: «Qaytish kutilmoqda»da {@code yuzplus.trips.return-wait-hours} soatdan oshgani
 * (TripReminders bilan bir xil); boshqa holatlarda faqat «qachondan beri». Pul summalari yoʻq.
 */
@RestController
@Tag(name = "panel-monitor", description = "Panellar kuzatuvi (rahbar)")
class TripMonitorController {

    record PanelDriver(long id, String name, @Schema(nullable = true) String branch,
            @Schema(nullable = true, description = "Faol reys") Long tripId,
            @Schema(nullable = true) String tripNumber,
            @Schema(nullable = true) TripStatus tripStatus,
            @Schema(nullable = true, description = "Faol reys holati boshlangan payt") Instant since,
            @Schema(description = "Bugun yakunlagan reyslari (Toshkent vaqti)") int doneToday) {}

    record PanelReady(long id, String number, String customer, @Schema(nullable = true) String region, int places,
            @Schema(nullable = true) LocalDate deliveryDate,
            @Schema(description = "«Hujjatlashtirilmoqda»ga oʻtgan payt") Instant readyAt) {}

    record PanelTrip(long id, String number, TripStatus status, LocalDate tripDate, String driver, String plateNumber,
            @Schema(description = "Faol bekatlar") int stops,
            @Schema(description = "Yetkazilgan (toʻliq yoki qisman)") int delivered,
            @Schema(description = "Natijasi belgilangan") int marked,
            @Schema(description = "Shu holat boshlangan payt: Rejalashtirilgan — tuzilgan, Yoʻlda — joʻnagan, Qaytish kutilmoqda — yakunlangan")
            Instant since,
            @Schema(description = "Chegaradan oshgan (faqat «Qaytish kutilmoqda»)") boolean late) {}

    record DeliveryMonitor(List<PanelDriver> staff,
            @Schema(description = "Joʻnatishni kutayotganlar — eng eskisi birinchi") List<PanelReady> waiting,
            @Schema(description = "Faol reyslar — eng uzoq davom etayotgani birinchi") List<PanelTrip> trips,
            @Schema(description = "«Qaytish kutilmoqda» chegarasi, soat") int returnWaitHours) {}

    private final JdbcClient jdbc;
    private final OrderDispatch dispatch;
    private final CurrentActor currentActor;
    private final Clock clock;
    private final int returnWaitHours;

    TripMonitorController(JdbcClient jdbc, OrderDispatch dispatch, CurrentActor currentActor, Clock clock,
            @Value("${yuzplus.trips.return-wait-hours:4}") int returnWaitHours) {
        this.jdbc = jdbc;
        this.dispatch = dispatch;
        this.currentActor = currentActor;
        this.clock = clock;
        this.returnWaitHours = returnWaitHours;
    }

    @GetMapping("/api/trips/monitor")
    @PreAuthorize("hasAuthority('panels.monitor')")
    @Transactional(readOnly = true)
    @Operation(summary = "V1Y-3: haydovchi paneli kuzatuvi (faqat koʻrish)", description = "Haydovchilar, joʻnatishni kutayotganlar va faol reyslar. "
            + "branchId — tepada tanlangan filial (barcha filiallarni koʻradiganlar uchun); boshqalar faqat oʻz filiali.")
    DeliveryMonitor monitor(@RequestParam(required = false) Long branchId) {
        Actor a = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).scopedTo(branchId);
        if (!a.allBranches() && a.branchId() == null) {
            return new DeliveryMonitor(List.of(), List.of(), List.of(), returnWaitHours);
        }
        Long b = a.allBranches() ? null : a.branchId();
        Instant lateBefore = clock.instant().minus(Duration.ofHours(returnWaitHours));
        List<PanelTrip> trips = jdbc.sql("""
                SELECT t.id, t.number, t.status, t.trip_date, d.full_name AS driver, v.plate_number,
                       CASE t.status WHEN 'IN_TRANSIT' THEN coalesce(t.started_at, t.created_at)
                                     WHEN 'RETURN_WAIT' THEN coalesce(t.finished_at, t.started_at, t.created_at)
                                     ELSE t.created_at END AS since,
                       (SELECT count(*) FROM trip_stop s WHERE s.trip_id = t.id AND s.active) AS stops,
                       (SELECT count(*) FROM trip_stop s WHERE s.trip_id = t.id AND s.active AND s.outcome IN ('DELIVERED', 'PARTIAL')) AS delivered,
                       (SELECT count(*) FROM trip_stop s WHERE s.trip_id = t.id AND s.active AND s.outcome IS NOT NULL) AS marked
                FROM trip t JOIN employee d ON d.id = t.driver_id JOIN vehicle v ON v.id = t.vehicle_id
                WHERE t.status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT') AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)
                LIMIT 500""")
                .param("b", b)
                .query((rs, n) -> {
                    TripStatus st = TripStatus.valueOf(rs.getString("status"));
                    Instant since = rs.getTimestamp("since").toInstant();
                    return new PanelTrip(rs.getLong("id"), rs.getString("number"), st, rs.getObject("trip_date", LocalDate.class),
                            rs.getString("driver"), rs.getString("plate_number"), rs.getInt("stops"), rs.getInt("delivered"), rs.getInt("marked"),
                            since, st == TripStatus.RETURN_WAIT && !since.isAfter(lateBefore));
                })
                .list()
                .stream()
                .sorted(Comparator.comparing(PanelTrip::late).reversed().thenComparing(PanelTrip::since).thenComparing(PanelTrip::id))
                .toList();
        List<OrderDispatch.DispatchOrder> ready = dispatch.ready(a, b).stream()
                .filter(o -> o.delivery() == OrderDispatch.Delivery.DELIVERY)
                .toList();
        java.util.Map<Long, OrderDispatch.DispatchOrder> byId = new java.util.HashMap<>();
        ready.forEach(o -> byId.put(o.id(), o));
        List<PanelReady> waiting = ready.isEmpty() ? List.of() : jdbc.sql("""
                SELECT o.id, r.name AS region, o.delivery_date, o.status_changed_at
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id LEFT JOIN region r ON r.id = c.region_id
                WHERE o.id IN (:ids)""")
                .param("ids", ready.stream().map(OrderDispatch.DispatchOrder::id).toList())
                .query((rs, n) -> {
                    OrderDispatch.DispatchOrder o = byId.get(rs.getLong("id"));
                    return new PanelReady(o.id(), o.number(), o.customer(), rs.getString("region"), o.places(),
                            rs.getObject("delivery_date", LocalDate.class), rs.getTimestamp("status_changed_at").toInstant());
                })
                .list()
                .stream()
                .sorted(Comparator.comparing(PanelReady::readyAt).thenComparing(PanelReady::id))
                .toList();
        List<PanelDriver> staff = jdbc.sql(BranchStaff.sql("""
                SELECT e.id, e.full_name, br.name AS branch, w.id AS trip_id, w.number AS trip_number, w.status AS trip_status, w.since,
                       (SELECT count(*) FROM trip x WHERE x.driver_id = e.id AND x.finished_at IS NOT NULL
                          AND (x.finished_at AT TIME ZONE 'Asia/Tashkent')::date = (now() AT TIME ZONE 'Asia/Tashkent')::date) AS done
                FROM employee e JOIN role r ON r.id = e.role_id
                LEFT JOIN branch br ON br.id = e.branch_id
                LEFT JOIN LATERAL (SELECT t.id, t.number, t.status,
                                          CASE t.status WHEN 'IN_TRANSIT' THEN coalesce(t.started_at, t.created_at)
                                                        WHEN 'RETURN_WAIT' THEN coalesce(t.finished_at, t.started_at, t.created_at)
                                                        ELSE t.created_at END AS since
                                   FROM trip t WHERE t.driver_id = e.id AND t.status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT')
                                   ORDER BY t.id LIMIT 1) w ON true
                WHERE e.status = 'ACTIVE' AND r.home_kind = 'driver' AND (CAST(:b AS BIGINT) IS NULL OR e.branch_id = :b OR {ALL_BRANCHES})
                ORDER BY (w.id IS NULL), w.since, e.full_name, e.id"""))
                .param("b", b)
                .query((rs, n) -> {
                    Timestamp since = rs.getTimestamp("since");
                    String st = rs.getString("trip_status");
                    return new PanelDriver(rs.getLong("id"), rs.getString("full_name"), rs.getString("branch"), (Long) rs.getObject("trip_id"),
                            rs.getString("trip_number"), st == null ? null : TripStatus.valueOf(st), since == null ? null : since.toInstant(),
                            rs.getInt("done"));
                })
                .list();
        return new DeliveryMonitor(staff, waiting, trips, returnWaitHours);
    }
}
