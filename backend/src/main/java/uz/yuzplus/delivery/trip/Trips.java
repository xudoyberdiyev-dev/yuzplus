package uz.yuzplus.delivery.trip;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.delivery.trip.TripModels.DriverOption;
import uz.yuzplus.delivery.trip.TripModels.HandedSale;
import uz.yuzplus.delivery.trip.TripModels.ReadyOrder;
import uz.yuzplus.delivery.trip.TripModels.TripDetail;
import uz.yuzplus.delivery.trip.TripModels.TripOptions;
import uz.yuzplus.delivery.trip.TripModels.TripRequest;
import uz.yuzplus.delivery.trip.TripModels.TripUpdate;
import uz.yuzplus.delivery.trip.TripModels.TripStatus;
import uz.yuzplus.delivery.trip.TripModels.TripStop;
import uz.yuzplus.delivery.trip.TripModels.TripSummary;
import uz.yuzplus.delivery.trip.TripModels.VehicleOption;
import uz.yuzplus.finance.CustodyJournal;
import uz.yuzplus.sales.OrderDispatch;
import uz.yuzplus.sales.OrderDispatch.DispatchOrder;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.BranchStaff;

/**
 * Hujjatlashtirish va reys (SPEC 5.2 №7). Reys tuzish: mashina (filial, faol), haydovchi (Haydovchi roli, filial, faol, boshqa faol
 * reysi yo'q), sig'im tekshiruvi — reysdagi joylar soni mashina sig'imidan oshmaydi. Har buyurtma nakladnoy raqami bilan
 * «Yuklanmoqda»ga o'tadi — barchasi bitta tranzaksiyada.
 */
@Service
class Trips {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final OrderDispatch dispatch;
    private final DocumentSequenceService numbers;
    private final AuditLog audit;
    private final uz.yuzplus.finance.CustomerPayments payments;
    private final TripOrderListener settle;
    private final uz.yuzplus.finance.DriverShortages shortages;
    private final uz.yuzplus.notification.Notifications notifications;
    private final TripExpenses expenses;
    private final TripPayments stopPayments;
    private final uz.yuzplus.catalog.CustomerLocations customerLocations;
    private final CustodyJournal custody;
    private final uz.yuzplus.shared.settings.SystemSettings settings;

    Trips(JdbcClient jdbc, OrderDispatch dispatch, DocumentSequenceService numbers, AuditLog audit, uz.yuzplus.finance.CustomerPayments payments,
            TripOrderListener settle, uz.yuzplus.finance.DriverShortages shortages, uz.yuzplus.notification.Notifications notifications,
            TripExpenses expenses, TripPayments stopPayments, uz.yuzplus.catalog.CustomerLocations customerLocations,
            CustodyJournal custody, uz.yuzplus.shared.settings.SystemSettings settings) {
        this.custody = custody;
        this.settings = settings;
        this.customerLocations = customerLocations;
        this.stopPayments = stopPayments;
        this.expenses = expenses;
        this.notifications = notifications;
        this.shortages = shortages;
        this.payments = payments;
        this.settle = settle;
        this.jdbc = jdbc;
        this.dispatch = dispatch;
        this.numbers = numbers;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    List<ReadyOrder> ready(Actor actor, Long branchId) {
        List<DispatchOrder> orders = dispatch.ready(actor, branchId);
        if (orders.isEmpty()) {
            return List.of();
        }
        Map<Long, ReadyExtra> extra = new java.util.HashMap<>();
        jdbc.sql("""
                SELECT o.id, c.phone, r.name AS region, o.delivery_date, o.status_changed_at,
                       (SELECT count(*) FROM sales_order_line l WHERE l.order_id = o.id)::int AS lines,
                       (SELECT coalesce(sum(l.qty), 0) FROM sales_order_line l WHERE l.order_id = o.id)::int AS qty,
                       EXISTS (SELECT 1 FROM sales_order_line l JOIN product p ON p.id = l.product_id
                               WHERE l.order_id = o.id AND p.controlled) AS controlled,
                       (SELECT coalesce(sum(qty), 0) FROM sales_order_pick WHERE order_id = o.id)::int AS picked,
                       (SELECT coalesce(sum(qty), 0) FROM sales_order_pick_return WHERE order_id = o.id)::int AS returned
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id LEFT JOIN region r ON r.id = c.region_id
                WHERE o.id IN (:ids)""")
                .param("ids", orders.stream().map(DispatchOrder::id).toList())
                .query((rs, n) -> extra.put(rs.getLong("id"), new ReadyExtra(rs.getString("phone"), rs.getString("region"),
                        rs.getDate("delivery_date") == null ? null : rs.getDate("delivery_date").toLocalDate(),
                        rs.getInt("lines"), rs.getInt("qty"), rs.getTimestamp("status_changed_at").toInstant(), rs.getBoolean("controlled"),
                        Math.max(0, rs.getInt("qty") - Math.max(0, rs.getInt("picked") - rs.getInt("returned"))))))
                .list();
        return orders.stream().map(o -> ready(o, extra.get(o.id()))).toList();
    }

    private record ReadyExtra(String phone, String region, LocalDate deliveryDate, int lines, int qty, java.time.Instant readyAt, boolean controlled,
            int shortQty) {}

    private static ReadyOrder ready(DispatchOrder o, ReadyExtra x) {
        return new ReadyOrder(o.id(), o.number(), o.branchId(), o.customer(), o.address(), o.delivery().name(), o.places(), o.total(),
                x.phone(), x.region(), x.deliveryDate(), x.lines(), x.qty(), x.readyAt(), x.controlled(), x.shortQty());
    }

    /** «Topshirilgan» (prototip Shipping): so'nggi 30 kundagi o'tkazilgan sotuvlar — o'zi olib ketdi yoki reys bilan. */
    @Transactional(readOnly = true)
    List<HandedSale> handed(Actor actor, Long branchId) {
        return jdbc.sql("""
                SELECT s.id, s.number, s.order_id, o.number AS order_number, s.customer_id, c.name AS customer, r.name AS region,
                       s.branch_id, t.number AS trip_number, s.created_at, s.total, e.full_name AS by_name
                FROM sale s JOIN sales_order o ON o.id = s.order_id JOIN counterparty c ON c.id = s.customer_id
                LEFT JOIN region r ON r.id = c.region_id LEFT JOIN trip t ON t.id = s.trip_id JOIN employee e ON e.id = s.created_by
                WHERE s.status = 'POSTED' AND s.created_at >= now() - INTERVAL '30 days'
                  AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                ORDER BY s.created_at DESC, s.id DESC LIMIT 500""")
                .param("b", branchId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new HandedSale(rs.getLong("id"), rs.getString("number"), rs.getLong("order_id"), rs.getString("order_number"),
                                rs.getLong("customer_id"), rs.getString("customer"), rs.getString("region"),
                                rs.getString("trip_number") == null ? "PICKUP" : "TRIP", rs.getString("trip_number"),
                                rs.getTimestamp("created_at").toInstant(), money(rs.getBigDecimal("total")), rs.getString("by_name"))
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    @Transactional(readOnly = true)
    TripOptions options(Actor actor, long branchId) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        List<VehicleOption> vehicles = jdbc.sql("""
                SELECT v.id, v.plate_number, v.model, v.has_refrigerator,
                       coalesce((SELECT sum(t.places) FROM trip t WHERE t.vehicle_id = v.id AND t.status IN ('PLANNED', 'IN_TRANSIT')), 0) AS busy
                FROM vehicle v WHERE v.branch_id = :b AND v.active ORDER BY v.plate_number""")
                .param("b", branchId)
                .query((rs, n) -> new VehicleOption(rs.getLong("id"), rs.getString("plate_number"), rs.getString("model"),
                        rs.getBoolean("has_refrigerator"), rs.getInt("busy")))
                .list();
        List<DriverOption> drivers = jdbc.sql(BranchStaff.sql("""
                SELECT e.id, e.full_name, e.phone,
                       (SELECT t.number FROM trip t WHERE t.driver_id = e.id AND t.status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT') LIMIT 1) AS active_trip
                FROM employee e JOIN role r ON r.id = e.role_id
                WHERE r.code = 'DRIVER' AND (e.branch_id = :b OR {ALL_BRANCHES}) AND e.status = 'ACTIVE' ORDER BY e.full_name"""))
                .param("b", branchId)
                .query((rs, n) -> new DriverOption(rs.getLong("id"), rs.getString("full_name"), rs.getString("phone"), rs.getString("active_trip")))
                .list();
        return new TripOptions(vehicles, drivers);
    }

    private record Vehicle(long id, long branchId, String plate, boolean active) {}

    /** V2-M4-7: javobgarlik limiti (Sozlamalar, 0 — oʻchiq): qoʻlidagi pul + tasdiqlanmagan qarzlar limitdan oshsa — yangi reys yoʻq. */
    private void driverLimitCheck(long driverId) {
        Money limit = settings.money(uz.yuzplus.shared.settings.SettingKey.driverLimit);
        if (limit.amount().signum() <= 0) {
            return;
        }
        Money unconfirmed = new Money(jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM debt_confirmation WHERE driver_id = :d AND status = 'UNCONFIRMED'""")
                .param("d", driverId)
                .query(java.math.BigDecimal.class)
                .single());
        Money total = custody.driverBalance(driverId).plus(unconfirmed);
        if (total.compareTo(limit) > 0) {
            throw YuzplusException.conflict("trip.driverLimit", total.format(), limit.format());
        }
    }

    @Transactional
    long create(Actor actor, TripRequest r) {
        List<DispatchOrder> orders = dispatch.lockDocumenting(actor, r.orderIds());
        long branchId = orders.getFirst().branchId();
        if (orders.stream().anyMatch(o -> o.delivery() == OrderDispatch.Delivery.PICKUP)) {
            throw YuzplusException.badRequest("trip.pickupInTrip");
        }
        Vehicle v = jdbc.sql("SELECT id, branch_id, plate_number, active FROM vehicle WHERE id = :id FOR UPDATE")
                .param("id", r.vehicleId())
                .query((rs, n) -> new Vehicle(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("plate_number"),
                        rs.getBoolean("active")))
                .optional()
                .filter(x -> x.active() && x.branchId() == branchId)
                .orElseThrow(() -> YuzplusException.badRequest("trip.vehicleUnknown"));
        boolean driverOk = jdbc.sql(BranchStaff.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e JOIN role r ON r.id = e.role_id
                               WHERE e.id = :d AND r.code = 'DRIVER' AND (e.branch_id = :b OR {ALL_BRANCHES}) AND e.status = 'ACTIVE')"""))
                .param("d", r.driverId())
                .param("b", branchId)
                .query(Boolean.class)
                .single();
        if (!driverOk) {
            throw YuzplusException.badRequest("trip.driverUnknown");
        }
        // Haydovchi bir vaqtda bitta faol reysda; mashina band bo'lsa — sig'im birga hisoblanadi
        jdbc.sql("SELECT id FROM employee WHERE id = :d FOR UPDATE").param("d", r.driverId()).query(Long.class).single();
        String busyTrip = jdbc.sql("SELECT number FROM trip WHERE driver_id = :d AND status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT') LIMIT 1")
                .param("d", r.driverId())
                .query(String.class)
                .optional()
                .orElse(null);
        if (busyTrip != null) {
            throw YuzplusException.conflict("trip.driverBusy", busyTrip);
        }
        driverLimitCheck(r.driverId());
        int places = orders.stream().mapToInt(DispatchOrder::places).sum();
        LocalDate today = LocalDate.now(TASHKENT);
        if (r.tripDate().isBefore(today)) {
            throw YuzplusException.badRequest("trip.datePast");
        }
        String branchCode = jdbc.sql("SELECT code FROM branch WHERE id = :b").param("b", branchId).query(String.class).single();
        String number = numbers.next(DocumentPrefix.RS, branchCode).toString();
        long id = jdbc.sql("""
                INSERT INTO trip (number, branch_id, vehicle_id, driver_id, trip_date, places, note, expeditor, created_by)
                VALUES (:n, :b, :v, :d, :date, :p, :note, :exp, :by) RETURNING id""")
                .param("n", number)
                .param("b", branchId)
                .param("v", v.id())
                .param("d", r.driverId())
                .param("date", java.sql.Date.valueOf(r.tripDate()))
                .param("p", places)
                .param("note", r.note() == null || r.note().isBlank() ? null : r.note().strip())
                .param("exp", r.expeditor() == null || r.expeditor().isBlank() ? null : r.expeditor().strip())
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        int seq = 1;
        for (DispatchOrder o : orders) {
            jdbc.sql("INSERT INTO trip_stop (trip_id, order_id, seq, places) VALUES (:t, :o, :s, :p)")
                    .param("t", id)
                    .param("o", o.id())
                    .param("s", seq++)
                    .param("p", o.places())
                    .update();
            dispatch.toLoading(actor, o.id());
        }
        audit.record(AuditEntry.of("trip.create", "trip", id).change(null, Map.of("number", number, "orders", orders.size(), "places", places)));
        driverNotice(id, "trip.assigned", String.valueOf(orders.size()));
        return id;
    }

    /** «O'zi olib ketadi»: reyssiz, nakladnoy bilan «Yuklanmoqda». */
    @Transactional
    String pickup(Actor actor, long orderId) {
        DispatchOrder o = dispatch.lockDocumenting(actor, List.of(orderId)).getFirst();
        if (o.delivery() != OrderDispatch.Delivery.PICKUP) {
            throw YuzplusException.badRequest("trip.notPickup");
        }
        return dispatch.toLoading(actor, orderId);
    }

    /** Bekor qilish — faqat «Rejalashtirilgan» (yuklash boshlanmagan); buyurtmalar «Hujjatlashtirilmoqda»ga qaytadi. */
    @Transactional
    void cancel(Actor actor, long id, String reason) {
        TripStatus st = jdbc.sql("SELECT status, branch_id FROM trip WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? TripStatus.valueOf(rs.getString("status")) : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (st != TripStatus.PLANNED) {
            throw YuzplusException.conflict("trip.cannotCancel");
        }
        List<Long> orders = jdbc.sql("SELECT order_id FROM trip_stop WHERE trip_id = :id AND active ORDER BY order_id")
                .param("id", id)
                .query(Long.class)
                .list();
        boolean loaded = jdbc.sql("SELECT EXISTS (SELECT 1 FROM trip_stop WHERE trip_id = :id AND active AND loaded_at IS NOT NULL)")
                .param("id", id).query(Boolean.class).single();
        if (loaded) {
            throw YuzplusException.conflict("trip.alreadyLoading");
        }
        for (long o : orders) {
            dispatch.backToDocumenting(actor, o, reason.strip());
        }
        jdbc.sql("UPDATE trip_stop SET active = false WHERE trip_id = :id").param("id", id).update();
        jdbc.sql("""
                UPDATE trip SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", reason.strip())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("trip.cancel", "trip", id).withReason(reason.strip()));
        driverNotice(id, "trip.cancelled", reason.strip());
    }

    private record Planned(long id, long branchId, long vehicleId) {}

    /** Reys «Rejalashtirilgan» va foydalanuvchi filialida bo'lishi shart (qulflanadi). */
    private Planned lockPlanned(Actor actor, long id) {
        record X(long id, long branchId, long vehicleId, TripStatus status) {}
        X t = jdbc.sql("SELECT id, branch_id, vehicle_id, status FROM trip WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new X(rs.getLong("id"), rs.getLong("branch_id"), rs.getLong("vehicle_id"), TripStatus.valueOf(rs.getString("status"))))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (t.status() != TripStatus.PLANNED) {
            throw YuzplusException.conflict("trip.notEditable");
        }
        return new Planned(t.id(), t.branchId(), t.vehicleId());
    }

    /**
     * Rejalashtirilgan reysga buyurtma qo'shish: «Hujjatlashtirilmoqda» buyurtmalar, reys filialidan, «O'zi olib ketadi» emas; sig'im
     * mashinaning barcha faol reyslari bilan birga tekshiriladi. Har buyurtma nakladnoy raqami bilan «Yuklanmoqda»ga.
     */
    @Transactional
    void addOrders(Actor actor, long tripId, List<Long> orderIds) {
        Planned t = lockPlanned(actor, tripId);
        List<DispatchOrder> orders = dispatch.lockDocumenting(actor, orderIds);
        if (orders.stream().anyMatch(o -> o.branchId() != t.branchId())) {
            throw YuzplusException.badRequest("trip.mixedBranches");
        }
        if (orders.stream().anyMatch(o -> o.delivery() == OrderDispatch.Delivery.PICKUP)) {
            throw YuzplusException.badRequest("trip.pickupInTrip");
        }
        Vehicle v = jdbc.sql("SELECT id, branch_id, plate_number, active FROM vehicle WHERE id = :id FOR UPDATE")
                .param("id", t.vehicleId())
                .query((rs, n) -> new Vehicle(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("plate_number"),
                        rs.getBoolean("active")))
                .single();
        int places = orders.stream().mapToInt(DispatchOrder::places).sum();
        int seq = jdbc.sql("SELECT coalesce(max(seq), 0) FROM trip_stop WHERE trip_id = :t").param("t", tripId).query(Integer.class).single();
        for (DispatchOrder o : orders) {
            jdbc.sql("INSERT INTO trip_stop (trip_id, order_id, seq, places) VALUES (:t, :o, :s, :p)")
                    .param("t", tripId)
                    .param("o", o.id())
                    .param("s", ++seq)
                    .param("p", o.places())
                    .update();
            dispatch.toLoading(actor, o.id());
        }
        jdbc.sql("UPDATE trip SET places = places + :p, updated_at = now(), version = version + 1 WHERE id = :t")
                .param("p", places).param("t", tripId).update();
        audit.record(AuditEntry.of("trip.addOrders", "trip", tripId)
                .change(null, Map.of("orders", orders.stream().map(DispatchOrder::number).toList(), "places", places)));
        driverNotice(tripId, "trip.changed", "+" + orderIds.size());
    }

    /**
     * Rejalashtirilgan reys sarlavhasi (prototip TripPage): sana, haydovchi, mashina, ekspeditor, izoh. Haydovchi biror bekatni
     * qabul qilgan (yuklangan) bo'lsa — o'zgartirilmaydi. Tekshiruvlar reys tuzishdagidek.
     */
    @Transactional
    void update(Actor actor, long tripId, TripUpdate r) {
        Planned t = lockPlanned(actor, tripId);
        boolean loaded = jdbc.sql("SELECT EXISTS (SELECT 1 FROM trip_stop WHERE trip_id = :t AND active AND loaded_at IS NOT NULL)")
                .param("t", tripId).query(Boolean.class).single();
        if (loaded) {
            throw YuzplusException.conflict("trip.stopLoaded");
        }
        boolean vehicleOk = jdbc.sql("SELECT EXISTS (SELECT 1 FROM vehicle WHERE id = :v AND branch_id = :b AND active)")
                .param("v", r.vehicleId()).param("b", t.branchId()).query(Boolean.class).single();
        if (!vehicleOk) {
            throw YuzplusException.badRequest("trip.vehicleUnknown");
        }
        boolean driverOk = jdbc.sql(BranchStaff.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e JOIN role r ON r.id = e.role_id
                               WHERE e.id = :d AND r.code = 'DRIVER' AND (e.branch_id = :b OR {ALL_BRANCHES}) AND e.status = 'ACTIVE')"""))
                .param("d", r.driverId())
                .param("b", t.branchId())
                .query(Boolean.class)
                .single();
        if (!driverOk) {
            throw YuzplusException.badRequest("trip.driverUnknown");
        }
        jdbc.sql("SELECT id FROM employee WHERE id = :d FOR UPDATE").param("d", r.driverId()).query(Long.class).single();
        String busyTrip = jdbc.sql("""
                SELECT number FROM trip WHERE driver_id = :d AND id <> :t AND status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT') LIMIT 1""")
                .param("d", r.driverId())
                .param("t", tripId)
                .query(String.class)
                .optional()
                .orElse(null);
        if (busyTrip != null) {
            throw YuzplusException.conflict("trip.driverBusy", busyTrip);
        }
        // V2-M4-7: yangi haydovchiga reys berishda ham javobgarlik limiti (oʻsha haydovchi qolsa — tekshirilmaydi)
        long currentDriver = jdbc.sql("SELECT driver_id FROM trip WHERE id = :t").param("t", tripId).query(Long.class).single();
        if (currentDriver != r.driverId()) {
            driverLimitCheck(r.driverId());
        }
        if (r.tripDate().isBefore(LocalDate.now(TASHKENT))) {
            throw YuzplusException.badRequest("trip.datePast");
        }
        jdbc.sql("""
                UPDATE trip SET vehicle_id = :v, driver_id = :d, trip_date = :date, expeditor = :exp, note = :note,
                       updated_at = now(), version = version + 1 WHERE id = :t""")
                .param("v", r.vehicleId())
                .param("d", r.driverId())
                .param("date", java.sql.Date.valueOf(r.tripDate()))
                .param("exp", r.expeditor() == null || r.expeditor().isBlank() ? null : r.expeditor().strip())
                .param("note", r.note() == null || r.note().isBlank() ? null : r.note().strip())
                .param("t", tripId)
                .update();
        audit.record(AuditEntry.of("trip.update", "trip", tripId)
                .change(null, Map.of("vehicleId", r.vehicleId(), "driverId", r.driverId(), "tripDate", r.tripDate().toString())));
        driverNotice(tripId, "trip.changed", "");
    }

    /** Bekatlar tartibi (prototip TripPage — sudrab): faqat «Rejalashtirilgan», ro'yxat reysning faol bekatlari bilan aynan mos. */
    @Transactional
    void reorder(Actor actor, long tripId, List<Long> stopIds) {
        lockPlanned(actor, tripId);
        List<Long> active = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND active ORDER BY seq")
                .param("t", tripId).query(Long.class).list();
        if (stopIds.size() != active.size() || !new HashSet<>(stopIds).equals(new HashSet<>(active))) {
            throw YuzplusException.badRequest("trip.stopsMismatch");
        }
        // UNIQUE (trip_id, seq): avval hammasini vaqtincha suramiz, keyin faollar 1..n, olib tashlanganlar ulardan keyin
        jdbc.sql("UPDATE trip_stop SET seq = seq + 100000 WHERE trip_id = :t").param("t", tripId).update();
        int seq = 0;
        for (long id : stopIds) {
            jdbc.sql("UPDATE trip_stop SET seq = :s WHERE id = :id").param("s", ++seq).param("id", id).update();
        }
        List<Long> inactive = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND NOT active ORDER BY seq")
                .param("t", tripId).query(Long.class).list();
        for (long id : inactive) {
            jdbc.sql("UPDATE trip_stop SET seq = :s WHERE id = :id").param("s", ++seq).param("id", id).update();
        }
        jdbc.sql("UPDATE trip SET updated_at = now(), version = version + 1 WHERE id = :t").param("t", tripId).update();
        audit.record(AuditEntry.of("trip.reorder", "trip", tripId).change(null, Map.of("stops", stopIds)));
        driverNotice(tripId, "trip.changed", "");
    }

    /**
     * Rejalashtirilgan reysdan buyurtmani olib tashlash (haydovchi hali qabul qilmagan): buyurtma «Hujjatlashtirilmoqda»ga qaytadi, NK
     * raqami saqlanadi. Oxirgi buyurtma olib tashlanmaydi — reysni bekor qilish kerak.
     */
    @Transactional
    void removeOrder(Actor actor, long tripId, long orderId, String reason) {
        lockPlanned(actor, tripId);
        record S(long id, int places, boolean loaded) {}
        S s = jdbc.sql("SELECT id, places, loaded_at IS NOT NULL AS loaded FROM trip_stop WHERE trip_id = :t AND order_id = :o AND active")
                .param("t", tripId)
                .param("o", orderId)
                .query((rs, n) -> new S(rs.getLong("id"), rs.getInt("places"), rs.getBoolean("loaded")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (s.loaded()) {
            throw YuzplusException.conflict("trip.stopLoaded");
        }
        int left = jdbc.sql("SELECT count(*) FROM trip_stop WHERE trip_id = :t AND active").param("t", tripId).query(Integer.class).single();
        if (left <= 1) {
            throw YuzplusException.conflict("trip.lastOrder");
        }
        jdbc.sql("UPDATE trip_stop SET active = false WHERE id = :id").param("id", s.id()).update();
        jdbc.sql("UPDATE trip SET places = places - :p, updated_at = now(), version = version + 1 WHERE id = :t")
                .param("p", s.places()).param("t", tripId).update();
        dispatch.backToDocumenting(actor, orderId, reason.strip());
        audit.record(AuditEntry.of("trip.removeOrder", "trip", tripId).change(Map.of("order", orderId), null).withReason(reason.strip()));
        driverNotice(tripId, "trip.changed", "−1");
    }

    // ===== Haydovchi (SPEC 5.2 №8–9) =====

    @Transactional(readOnly = true)
    java.util.Optional<TripDetail> mine(Actor actor) {
        return jdbc.sql("""
                SELECT id FROM trip WHERE driver_id = :d AND status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT') ORDER BY id LIMIT 1""")
                .param("d", actor.employeeId())
                .query(Long.class)
                .optional()
                .map(id -> find(actor, id));
    }

    private record Own(long id, String number, TripStatus status) {}

    private Own lockOwn(Actor actor, long id) {
        return lockOwn(actor, id, TripStatus.PLANNED);
    }

    private Own lockOwn(Actor actor, long id, TripStatus expected) {
        Own t = jdbc.sql("SELECT id, number, status, driver_id, branch_id FROM trip WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) && rs.getLong("driver_id") == actor.employeeId()
                        ? new Own(rs.getLong("id"), rs.getString("number"), TripStatus.valueOf(rs.getString("status")))
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> YuzplusException.forbidden("trip.notDriver"));
        if (t.status() != expected) {
            throw YuzplusException.conflict(expected == TripStatus.PLANNED ? "trip.notPlanned" : "trip.notInTransit");
        }
        return t;
    }

    /**
     * «Qabul qildim» (HD1 — ✓ belgi): joylar soni berilmasa — hujjatdagi son. Farq bo'lsa («Farq bor») — haqiqiy son va sabab
     * majburiy; yoziladi va reys tuzuvchilarga (shipments.trip) bildirishnoma ketadi.
     */
    @Transactional
    void load(Actor actor, long tripId, long stopId, Integer places, String reason) {
        lockOwn(actor, tripId);
        loadStop(actor, tripId, stopId, places, reason);
    }

    private void loadStop(Actor actor, long tripId, long stopId, Integer places, String reason) {
        record P(int places, String order, long branchId) {}
        P p = jdbc.sql("""
                SELECT s.places, o.number, t.branch_id FROM trip_stop s JOIN sales_order o ON o.id = s.order_id JOIN trip t ON t.id = s.trip_id
                WHERE s.id = :s AND s.trip_id = :t AND s.active AND s.loaded_at IS NULL""")
                .param("s", stopId)
                .param("t", tripId)
                .query((rs, n) -> new P(rs.getInt("places"), rs.getString("number"), rs.getLong("branch_id")))
                .optional()
                .orElse(null);
        if (p == null) {
            // Allaqachon belgilangan (takroriy bosish / oflayn navbat) — o'zgarishsiz
            jdbc.sql("SELECT id FROM trip_stop WHERE id = :s AND trip_id = :t AND active").param("s", stopId).param("t", tripId)
                    .query(Long.class).optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            return;
        }
        int actual = places == null ? p.places() : places;
        String why = reason == null || reason.isBlank() ? null : reason.strip();
        boolean diff = actual != p.places();
        if (diff && why == null) {
            throw YuzplusException.badRequest("trip.loadReasonRequired", p.places());
        }
        jdbc.sql("UPDATE trip_stop SET loaded_by = :by, loaded_at = now(), loaded_places = :lp, load_note = :ln WHERE id = :s")
                .param("by", actor.employeeId())
                .param("lp", diff ? actual : null)
                .param("ln", diff ? why : null)
                .param("s", stopId)
                .update();
        audit.record(AuditEntry.of("trip.load", "trip", tripId).change(null, Map.of("stop", stopId, "places", actual, "expected", p.places()))
                .withReason(diff ? why : null));
        if (diff) {
            String number = jdbc.sql("SELECT number FROM trip WHERE id = :t").param("t", tripId).query(String.class).single();
            notifications.notify("shipments.trip", p.branchId(), List.of(), notifications.message("trip.loadMismatch", "trip.loadMismatch",
                    "/shipments/trips/" + tripId, "trip.loadMismatch:" + stopId, number, p.order(), p.places(), actual, why));
        }
    }

    /** «Hammasi toʻgʻri» (HD1): belgilanmagan barcha buyurtmalar hujjatdagi joylar soni bilan qabul qilinadi. Qaytaradi: belgilanganlar soni. */
    @Transactional
    int loadAll(Actor actor, long tripId) {
        lockOwn(actor, tripId);
        List<Long> open = jdbc.sql("SELECT id FROM trip_stop WHERE trip_id = :t AND active AND loaded_at IS NULL ORDER BY seq")
                .param("t", tripId).query(Long.class).list();
        for (long s : open) {
            loadStop(actor, tripId, s, null, null);
        }
        return open.size();
    }

    /** «Yuklab bo'lindi — reysni boshlash»: barcha buyurtmalar qabul qilingan; har biriga sotuv va HF, «Yo'lda». */
    @Transactional
    List<String> start(Actor actor, long tripId) {
        Own t = lockOwn(actor, tripId);
        record S(long orderId, boolean loaded) {}
        List<S> stops = jdbc.sql("SELECT order_id, loaded_at IS NOT NULL AS loaded FROM trip_stop WHERE trip_id = :t AND active ORDER BY seq")
                .param("t", tripId)
                .query((rs, n) -> new S(rs.getLong("order_id"), rs.getBoolean("loaded")))
                .list();
        long notLoaded = stops.stream().filter(x -> !x.loaded()).count();
        if (notLoaded > 0) {
            throw YuzplusException.conflict("trip.notLoaded", notLoaded);
        }
        // Kredit qulflari — barcha buyurtma va qoldiq qulflaridan oldin, saralangan tartibda
        dispatch.lockCredit(stops.stream().map(S::orderId).toList());
        List<String> sales = new ArrayList<>();
        for (S x : stops) {
            sales.add(dispatch.ship(actor, x.orderId(), tripId));
        }
        jdbc.sql("UPDATE trip SET status = 'IN_TRANSIT', started_at = now(), updated_at = now(), version = version + 1 WHERE id = :id")
                .param("id", tripId)
                .update();
        audit.record(AuditEntry.of("trip.start", "trip", tripId).change(Map.of("status", "PLANNED"), Map.of("status", "IN_TRANSIT", "sales", sales)));
        return sales;
    }

    private record OpenStop(long id, long orderId) {}

    private OpenStop openStop(long tripId, long stopId) {
        record X(long id, long orderId, String outcome) {}
        X x = jdbc.sql("SELECT id, order_id, outcome FROM trip_stop WHERE id = :s AND trip_id = :t AND active FOR UPDATE")
                .param("s", stopId)
                .param("t", tripId)
                .query((rs, n) -> new X(rs.getLong("id"), rs.getLong("order_id"), rs.getString("outcome")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (x.outcome() != null) {
            throw YuzplusException.conflict("trip.stopDone");
        }
        return new OpenStop(x.id(), x.orderId());
    }

    private static final java.util.Set<String> IMAGE_TYPES = java.util.Set.of("image/jpeg", "image/png", "image/webp");

    /** Rasm turi mazmun boʻyicha (JPEG/PNG/WEBP, ≤ 5 MB); mos kelmasa — rad. */
    static String imageType(String contentType, byte[] data) {
        if (contentType == null || !IMAGE_TYPES.contains(contentType) || data == null || data.length == 0 || data.length > 5 * 1024 * 1024) {
            throw YuzplusException.badRequest("trip.photoInvalid");
        }
        return uz.yuzplus.shared.file.FileSignatures.image(data).orElseThrow(() -> YuzplusException.badRequest("trip.photoInvalid"));
    }

    /** Bitta manzilga eng koʻp rasm (yetkazish rasmi, imzo va chek birga). */
    static final int MAX_STOP_PHOTOS = 10;

    /** Yetkazish rasmi (yoki imzo) — manzil natijasi belgilanmaguncha. */
    @Transactional
    long addPhoto(Actor actor, long tripId, long stopId, String contentType, byte[] data, String kind) {
        lockOwn(actor, tripId, TripStatus.IN_TRANSIT);
        openStop(tripId, stopId);
        String type = imageType(contentType, data);
        // Bitta manzilga koʻpi bilan MAX_STOP_PHOTOS ta rasm (reys FOR UPDATE bilan qulflangan — parallel yuborishda ham)
        int count = jdbc.sql("SELECT count(*) FROM delivery_photo WHERE stop_id = :s").param("s", stopId).query(Integer.class).single();
        if (count >= MAX_STOP_PHOTOS) {
            throw YuzplusException.badRequest("trip.stopPhotoTooMany", MAX_STOP_PHOTOS);
        }
        return jdbc.sql("""
                INSERT INTO delivery_photo (stop_id, content_type, size_bytes, data, kind, created_by) VALUES (:s, :ct, :sz, :d, :k, :by) RETURNING id""")
                .param("s", stopId)
                .param("ct", type)
                .param("sz", data.length)
                .param("d", data)
                .param("k", kind)
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
    }

    /**
     * «Yetkazildi»: kamida 1 rasm; to'lov (HD2): naqd + online ≤ buyurtma summasi, qolgani mijoz qarzida (HD3); naqd buyurtma to'liq
     * qarzga — menejer ruxsati bilan (HD4); online — Kassir/Hisobchi tasdig'ini kutadi (HD5).
     */
    @Transactional
    void deliver(Actor actor, long tripId, long stopId, String cash, String online, TripPayments.OnlineMethod method) {
        lockOwn(actor, tripId, TripStatus.IN_TRANSIT);
        OpenStop s = openStop(tripId, stopId);
        requirePhoto(stopId);
        Money collected = positive(stopPayments.record(actor, tripId, stopId, Money.ofStored(dispatch.total(s.orderId())), cash, online, method).cash());
        dispatch.delivered(actor, s.orderId());
        jdbc.sql("""
                UPDATE trip_stop SET outcome = 'DELIVERED', outcome_by = :by, outcome_at = now(), cash_collected = :c WHERE id = :s""")
                .param("by", actor.employeeId())
                .param("c", collected == null ? null : collected.amount())
                .param("s", stopId)
                .update();
        audit.record(AuditEntry.of("trip.delivered", "trip", tripId).change(null, Map.of("stop", stopId, "cash", collected == null ? "0" : collected.toString())));
    }

    private void requirePhoto(long stopId) {
        boolean photo = jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery_photo WHERE stop_id = :s AND kind = 'PHOTO')")
                .param("s", stopId).query(Boolean.class).single();
        if (!photo) {
            throw YuzplusException.conflict("trip.photoRequired");
        }
    }

    /** Haydovchidagi naqd: 0 — yo'q (null). */
    private static Money positive(Money cash) {
        return cash.isPositive() ? cash : null;
    }

    /** Manzildagi sotuv qatorlari (qisman yetkazish uchun). */
    @Transactional(readOnly = true)
    List<OrderDispatch.SaleLine> stopLines(Actor actor, long tripId, long stopId) {
        long orderId = jdbc.sql("""
                SELECT s.order_id FROM trip_stop s JOIN trip t ON t.id = s.trip_id
                WHERE s.id = :s AND s.trip_id = :t AND s.active AND t.driver_id = :d""")
                .param("s", stopId)
                .param("t", tripId)
                .param("d", actor.employeeId())
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        return dispatch.saleLines(orderId);
    }

    /**
     * «Qisman» (SPEC 5.4): rasm majburiy, sabab majburiy; qabul qilinmagan qism QM bo'lib qaytadi (asl sotuv narxida), naqd —
     * qolgan summagacha.
     */
    @Transactional
    String partial(Actor actor, long tripId, long stopId, String reason, Map<Long, Integer> returned, String cash, String online,
            TripPayments.OnlineMethod method) {
        lockOwn(actor, tripId, TripStatus.IN_TRANSIT);
        OpenStop s = openStop(tripId, stopId);
        requirePhoto(stopId);
        OrderDispatch.PartialResult r = dispatch.partiallyDelivered(actor, s.orderId(), tripId, reason, returned);
        // V2-M4-3: qaytgan qism omborchi qabul qilguncha haydovchi javobgarligida (lockOwn — actor shu reys haydovchisi)
        custody.returnsToDriver(actor, s.orderId(), tripId, actor.employeeId(), true);
        Money collected = positive(stopPayments.record(actor, tripId, stopId, Money.ofStored(r.netTotal()), cash, online, method).cash());
        jdbc.sql("""
                UPDATE trip_stop SET outcome = 'PARTIAL', outcome_by = :by, outcome_at = now(), outcome_reason = :r, cash_collected = :c WHERE id = :s""")
                .param("by", actor.employeeId())
                .param("r", reason.strip())
                .param("c", collected == null ? null : collected.amount())
                .param("s", stopId)
                .update();
        audit.record(AuditEntry.of("trip.partial", "trip", tripId)
                .change(null, Map.of("stop", stopId, "return", r.returnNumber(), "cash", collected == null ? "0" : collected.toString()))
                .withReason(reason.strip()));
        return r.returnNumber();
    }

    /** «Yetkazilmadi» (sabab majburiy): sotuv va qarz bekor, tovar «Qaytmoqda». */
    @Transactional
    void undeliver(Actor actor, long tripId, long stopId, String reason) {
        lockOwn(actor, tripId, TripStatus.IN_TRANSIT);
        OpenStop s = openStop(tripId, stopId);
        dispatch.undelivered(actor, s.orderId(), reason.strip());
        custody.returnsToDriver(actor, s.orderId(), tripId, actor.employeeId(), false);
        jdbc.sql("""
                UPDATE trip_stop SET outcome = 'UNDELIVERED', outcome_by = :by, outcome_at = now(), outcome_reason = :r WHERE id = :s""")
                .param("by", actor.employeeId())
                .param("r", reason.strip())
                .param("s", stopId)
                .update();
        audit.record(AuditEntry.of("trip.undelivered", "trip", tripId).change(null, Map.of("stop", stopId)).withReason(reason.strip()));
    }

    /** «Reysni yakunlash»: barcha manzillarda natija; qaytgan tovar yoki naqd pul bo'lsa — «Qaytish kutilmoqda», aks holda yakunlangan. */
    @Transactional
    TripStatus finish(Actor actor, long tripId) {
        lockOwn(actor, tripId, TripStatus.IN_TRANSIT);
        record F(long open, long undelivered, BigDecimal cash) {}
        F f = jdbc.sql("""
                SELECT count(*) FILTER (WHERE outcome IS NULL) AS open, count(*) FILTER (WHERE outcome IN ('UNDELIVERED', 'PARTIAL') AND EXISTS (
                           SELECT 1 FROM sales_return_pending r WHERE r.order_id = trip_stop.order_id AND r.received_at IS NULL)) AS undelivered,
                       coalesce(sum(cash_collected) FILTER (WHERE cash_payment_id IS NULL AND cash_accept_id IS NULL), 0) AS cash
                FROM trip_stop WHERE trip_id = :t AND active""")
                .param("t", tripId)
                .query((rs, n) -> new F(rs.getLong("open"), rs.getLong("undelivered"), rs.getBigDecimal("cash")))
                .single();
        if (f.open() > 0) {
            throw YuzplusException.conflict("trip.stopsOpen", f.open());
        }
        // Qabul qilinmagan qaytgan tovar (yetkazilmadi / qisman) yoki naqd pul bo'lsa — topshirilguncha «Qaytish kutilmoqda»
        // HD2: hisob-kitob qilinmagan avans yoki yo'l xarajati bo'lsa ham — kassir qabul qilguncha
        TripStatus next = f.undelivered() > 0 || f.cash().signum() > 0 || expenses.hasOpen(tripId) ? TripStatus.RETURN_WAIT : TripStatus.DONE;
        jdbc.sql("UPDATE trip SET status = :s, finished_at = now(), updated_at = now(), version = version + 1 WHERE id = :id")
                .param("s", next.name())
                .param("id", tripId)
                .update();
        audit.record(AuditEntry.of("trip.finish", "trip", tripId).change(Map.of("status", "IN_TRANSIT"), Map.of("status", next.name())));
        return next;
    }

    // ===== Haydovchidagi pul → Kassir (SPEC 5.4) =====

    @Transactional(readOnly = true)
    List<TripModels.DriverCash> driverCash(Actor actor, Long branchId) {
        return jdbc.sql("""
                SELECT s.id, s.trip_id, t.number AS trip, d.full_name AS driver, o.number AS order_number, o.customer_id, c.name AS customer,
                       s.cash_collected, s.outcome_at, t.branch_id, t.status
                FROM trip_stop s JOIN trip t ON t.id = s.trip_id JOIN employee d ON d.id = t.driver_id
                JOIN sales_order o ON o.id = s.order_id JOIN counterparty c ON c.id = o.customer_id
                WHERE s.active AND s.cash_collected > 0 AND s.cash_payment_id IS NULL AND s.cash_accept_id IS NULL AND t.status IN ('IN_TRANSIT', 'RETURN_WAIT')
                  AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)
                ORDER BY d.full_name, t.id, s.seq""")
                .param("b", branchId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new TripModels.DriverCash(rs.getLong("id"), rs.getLong("trip_id"), rs.getString("trip"), rs.getString("driver"),
                                rs.getString("order_number"), rs.getLong("customer_id"), rs.getString("customer"), money(rs.getBigDecimal("cash_collected")),
                                rs.getTimestamp("outcome_at").toInstant(), TripStatus.valueOf(rs.getString("status")))
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    /** Kassir naqd pulni sanab qabul qiladi → MT o'tkaziladi (eng eski qarzdan), reys yakunlanishi tekshiriladi. */
    @Transactional
    String acceptCash(Actor actor, long stopId, long accountId) {
        // Qulf tartibi reys bo'yicha qabul bilan bir xil: avval reys, keyin bekat (o'zaro qulflanish bo'lmasin)
        jdbc.sql("SELECT t.id FROM trip t JOIN trip_stop s ON s.trip_id = t.id WHERE s.id = :s FOR UPDATE OF t").param("s", stopId)
                .query(Long.class).optional();
        record C(long tripId, String trip, long branchId, long customerId, BigDecimal cash, String order, long driverId, long orderId) {}
        C c = jdbc.sql("""
                SELECT s.trip_id, t.number AS trip, t.branch_id, o.customer_id, s.cash_collected, o.number AS order_number, t.driver_id, o.id AS order_id
                FROM trip_stop s JOIN trip t ON t.id = s.trip_id JOIN sales_order o ON o.id = s.order_id
                WHERE s.id = :s AND s.active AND s.cash_collected > 0 AND s.cash_payment_id IS NULL AND s.cash_accept_id IS NULL AND t.status IN ('IN_TRANSIT', 'RETURN_WAIT')
                FOR UPDATE OF s, t""")
                .param("s", stopId)
                .query((rs, n) -> new C(rs.getLong("trip_id"), rs.getString("trip"), rs.getLong("branch_id"), rs.getLong("customer_id"),
                        rs.getBigDecimal("cash_collected"), rs.getString("order_number"), rs.getLong("driver_id"), rs.getLong("order_id")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.conflict("trip.cashNotFound"));
        if (expenses.hasOpen(c.tripId())) {
            throw YuzplusException.conflict("trip.cashUseTrip");
        }
        uz.yuzplus.finance.CustomerPayments.Posted p = payments.acceptDriverCash(actor, c.branchId(), c.customerId(), accountId, new Money(c.cash()),
                c.trip(), "Haydovchidan: " + c.trip() + " · " + c.order());
        jdbc.sql("UPDATE trip_stop SET cash_payment_id = :p WHERE id = :s").param("p", p.id()).param("s", stopId).update();
        // V2-M4-2: naqd haydovchidan kassaga oʻtdi
        custody.move(actor, c.branchId(), CustodyJournal.Event.CASH_HANDOVER, CustodyJournal.Party.driver(c.driverId()),
                CustodyJournal.Party.cashbox(accountId), new Money(c.cash()), CustodyJournal.Ref.stop(c.tripId(), stopId, c.orderId()), p.number());
        audit.record(AuditEntry.of("trip.cashAccepted", "trip", c.tripId()).change(null, Map.of("stop", stopId, "payment", p.number())));
        settle.closeIfSettled(c.tripId());
        return p.number();
    }

    /** Kassir tanlagan «Mijoz to'lamagan» ulushi (KT1 (a)): bekat va summa. */
    record Unpaid(long stopId, Money amount) {}

    /**
     * Reys bo'yicha qabul (prototip `Cash`, KT1 — SPEC 5.4): Kassir HAQIQATDA sanagan summani qabul qiladi. Farq ≠ 0 bo'lsa izoh majburiy.
     * Kam bo'lsa farq sababi bo'yicha taqsimlanadi (yig'indisi = farq): (a) «Mijoz to'lamagan» — tanlangan bekat(lar) {@code cash_collected}
     * kamayadi, MT kam yoziladi, farq mijoz qarzida qoladi; (b) «Haydovchi kamomadi» — mijozlar MT to'liq, kassaga tushmagan farq — xodim
     * kamomadi (KO chiqim + jurnal, bildirishnoma). Ortiqcha — tanlangan bekat (standart — oxirgisi) mijoziga MT (qarz, ortig'i avans).
     * Hammasi bitta tranzaksiyada, bekatlar va reys FOR UPDATE.
     */
    @Transactional
    TripModels.TripCashAccepted acceptTripCash(Actor actor, long tripId, long accountId, Money received, String note, List<Unpaid> unpaid,
            Money shortage, Long overageStopId, List<TripExpenses.Decision> decisions) {
        // Reys qulfi birinchi (parallel qabul — bittasi o'tadi, ikkinchisi ochiq summa topmaydi)
        long tripBranch = jdbc.sql("SELECT branch_id FROM trip WHERE id = :t AND status IN ('IN_TRANSIT', 'RETURN_WAIT', 'CANCELLED') FOR UPDATE")
                .param("t", tripId).query(Long.class).optional()
                .filter(actor::canAccessBranch)
                .orElseThrow(() -> YuzplusException.conflict("trip.cashNotFound"));
        record S(long id, long branchId, long customerId, BigDecimal cash, String order, String trip, long driverId, long orderId) {}
        List<S> stops = jdbc.sql("""
                SELECT s.id, t.branch_id, o.customer_id, s.cash_collected, o.number AS order_number, t.number AS trip, t.driver_id, o.id AS order_id
                FROM trip_stop s JOIN trip t ON t.id = s.trip_id JOIN sales_order o ON o.id = s.order_id
                WHERE s.trip_id = :t AND s.active AND s.cash_collected > 0 AND s.cash_payment_id IS NULL AND s.cash_accept_id IS NULL
                  AND t.status IN ('IN_TRANSIT', 'RETURN_WAIT')
                ORDER BY s.seq, s.id
                FOR UPDATE OF s""")
                .param("t", tripId)
                .query((rs, n) -> new S(rs.getLong("id"), rs.getLong("branch_id"), rs.getLong("customer_id"), rs.getBigDecimal("cash_collected"),
                        rs.getString("order_number"), rs.getString("trip"), rs.getLong("driver_id"), rs.getLong("order_id")))
                .list();
        List<TripExpenses.Decision> ds = decisions == null ? List.of() : decisions;
        TripExpenses.Open open = expenses.prepare(tripId, ds);
        boolean extras = !open.advanceIds().isEmpty() || !open.approvedIds().isEmpty() || !open.rejectedIds().isEmpty();
        if (stops.isEmpty() && !extras) {
            throw YuzplusException.conflict("trip.cashNotFound");
        }
        Money collected = stops.stream().map(s -> new Money(s.cash())).reduce(Money.ZERO, Money::plus);
        // HD2: topshiriladigan = yig'ilgan naqd + avans − tasdiqlangan xarajatlar (manfiy — kassa haydovchiga to'laydi, aynan shu summa)
        Money expected = collected.plus(open.advance()).minus(open.approved());
        // Manfiy — kassa haydovchiga to'laydi: ortiqcha bo'lmaydi (sanalgan ≤ kutilgan); kam bo'lsa (a)/(b) taqsimoti pastda tekshiriladi
        // (tasdiqlangan xarajat bo'lmasa kassa haydovchiga to'lamaydi)
        if (received.isNegative() && (open.approved().isZero() || received.compareTo(expected) > 0)) {
            throw YuzplusException.badRequest("trip.cashReceivedInvalid");
        }
        Money diff = received.minus(expected);
        String n = note == null || note.isBlank() ? null : note.strip();
        if (!diff.isZero() && n == null) {
            throw YuzplusException.badRequest("trip.cashNoteRequired");
        }
        // Taqsimot tekshiruvi
        Map<Long, Money> unpaidByStop = new java.util.HashMap<>();
        Money unpaidTotal = Money.ZERO;
        for (Unpaid u : unpaid) {
            S st = stops.stream().filter(x -> x.id() == u.stopId()).findFirst().orElse(null);
            if (st == null || !u.amount().isPositive() || unpaidByStop.containsKey(u.stopId()) || u.amount().compareTo(new Money(st.cash())) > 0) {
                throw YuzplusException.badRequest("trip.cashUnpaidInvalid");
            }
            unpaidByStop.put(u.stopId(), u.amount());
            unpaidTotal = unpaidTotal.plus(u.amount());
        }
        Money driverShortage = shortage == null ? Money.ZERO : shortage;
        if (driverShortage.isNegative()) {
            throw YuzplusException.badRequest("trip.cashSplitMismatch", Money.ZERO.minus(diff).format());
        }
        if (diff.isNegative()) {
            if (unpaid.isEmpty() && driverShortage.isZero()) {
                throw YuzplusException.badRequest("trip.cashReasonRequired");
            }
            if (unpaidTotal.plus(driverShortage).compareTo(Money.ZERO.minus(diff)) != 0) {
                throw YuzplusException.badRequest("trip.cashSplitMismatch", Money.ZERO.minus(diff).format());
            }
        } else if (!unpaid.isEmpty() || !driverShortage.isZero()) {
            throw YuzplusException.badRequest("trip.cashSplitMismatch", Money.ZERO.format());
        }
        Money overage = diff.isPositive() ? diff : Money.ZERO;
        if (overage.isPositive() && stops.isEmpty()) {
            throw YuzplusException.badRequest("trip.cashOverageStopInvalid");
        }
        long overageStop = stops.isEmpty() ? 0 : stops.getLast().id();
        if (overage.isPositive() && overageStopId != null) {
            overageStop = stops.stream().filter(x -> x.id() == overageStopId).findFirst()
                    .orElseThrow(() -> YuzplusException.badRequest("trip.cashOverageStopInvalid")).id();
        }
        Long acceptId = jdbc.sql("""
                INSERT INTO trip_cash_accept (trip_id, account_id, expected, received, diff, note, accepted_by, unpaid, shortage, overage_stop_id,
                                              advance, expenses)
                VALUES (:t, :a, :e, :r, :d, :n, :by, :u, :sh, :os, :adv, :exp) RETURNING id""")
                .param("t", tripId).param("a", accountId).param("e", expected.amount()).param("r", received.amount())
                .param("d", diff.amount()).param("n", n).param("by", actor.employeeId())
                .param("u", unpaidTotal.amount()).param("sh", driverShortage.amount()).param("os", overage.isPositive() ? overageStop : null)
                .param("adv", open.advance().amount()).param("exp", open.approved().amount())
                .query(Long.class).single();
        record T(String number, long driverId) {}
        T head = jdbc.sql("SELECT number, driver_id FROM trip WHERE id = :t").param("t", tripId)
                .query((rs, x) -> new T(rs.getString("number"), rs.getLong("driver_id"))).single();
        String trip = head.number();
        List<String> numbers = new ArrayList<>();
        for (S s : stops) {
            Money own = new Money(s.cash());
            Money notPaid = unpaidByStop.getOrDefault(s.id(), Money.ZERO);
            Money share = own.minus(notPaid).plus(s.id() == overageStop ? overage : Money.ZERO);
            Long paymentId = null;
            if (share.isPositive()) {
                uz.yuzplus.finance.CustomerPayments.Posted p = payments.acceptDriverCash(actor, s.branchId(), s.customerId(), accountId, share, trip,
                        "Haydovchidan: " + trip + " · " + s.order());
                paymentId = p.id();
                numbers.add(p.number());
            }
            if (notPaid.isPositive()) {
                Money left = own.minus(notPaid);
                jdbc.sql("UPDATE trip_stop SET cash_collected = :c WHERE id = :s").param("c", left.amount()).param("s", s.id()).update();
                audit.record(AuditEntry.of("trip.cashUnpaid", "trip", tripId)
                        .change(Map.of("stop", s.id(), "cash", own.toString()), Map.of("stop", s.id(), "cash", left.toString()))
                        .withReason(n));
            }
            jdbc.sql("UPDATE trip_stop SET cash_payment_id = :p, cash_accept_id = :a WHERE id = :s")
                    .param("p", paymentId).param("a", acceptId).param("s", s.id()).update();
            // V2-M4-2: «mijoz toʻlamagan» — mijoz qarziga qaytdi; qolgani — kassaga; ortiqcha — haydovchidan kassaga (kamomad — Shortages’da)
            CustodyJournal.Ref ref = CustodyJournal.Ref.stop(tripId, s.id(), s.orderId());
            custody.move(actor, s.branchId(), CustodyJournal.Event.CASH_UNPAID, CustodyJournal.Party.driver(s.driverId()),
                    CustodyJournal.Party.customer(s.customerId()), notPaid, ref, n);
            custody.move(actor, s.branchId(), CustodyJournal.Event.CASH_HANDOVER, CustodyJournal.Party.driver(s.driverId()),
                    CustodyJournal.Party.cashbox(accountId), own.minus(notPaid), ref, null);
            if (s.id() == overageStop) {
                // Ortiqcha naqd jismonan haydovchidan keldi (masalan, «mijoz haydovchiga toʻladim dedi» summasi) — haydovchi qoldigʻi kamayadi
                custody.move(actor, s.branchId(), CustodyJournal.Event.CASH_OVERAGE, CustodyJournal.Party.driver(s.driverId()),
                        CustodyJournal.Party.cashbox(accountId), overage, ref, n);
            }
        }
        // Kirimlardan keyin: avans qaytdi (KO kirim), tasdiqlangan xarajatlar (KO chiqim); so'ng kamomad
        TripExpenses.Settled settled = expenses.settle(actor, tripId, acceptId, accountId, open, ds);
        if (driverShortage.isPositive()) {
            shortages.recordTrip(actor, tripBranch, head.driverId(), accountId, tripId, acceptId, trip, driverShortage, n);
        }
        audit.record(AuditEntry.of("trip.cashAccepted", "trip", tripId).change(null, Map.of("expected", expected.toString(),
                "received", received.toString(), "diff", diff.toString(), "unpaid", unpaidTotal.toString(), "shortage", driverShortage.toString(),
                "payments", String.join(", ", numbers), "advance", open.advance().toString(), "expenses", open.approved().toString())));
        settle.closeIfSettled(tripId);
        return new TripModels.TripCashAccepted(expected.toString(), received.toString(), diff.toString(), numbers, unpaidTotal.toString(),
                driverShortage.toString(), settled.advance().toString(), settled.expenses().toString(), settled.cashOps());
    }

    /** «O'zi olib ketadi»: mijoz tovarni olib chiqdi — sotuv va HF, so'ng «Yetkazildi» (SPEC 5.2; bir tranzaksiyada). */
    @Transactional
    String handover(Actor actor, long orderId) {
        return dispatch.pickedUp(actor, orderId);
    }

    private static final String SUMMARY = """
            SELECT t.id, t.number, t.branch_id, t.trip_date, t.status, v.plate_number || ' · ' || v.model AS vehicle,
                   v.plate_number, v.model AS vehicle_model, v.has_refrigerator, d.phone AS driver_phone,
                   (SELECT count(*) FROM trip_stop s WHERE s.trip_id = t.id AND s.active AND s.outcome IN ('DELIVERED', 'PARTIAL')) AS delivered,
                   (SELECT count(*) FROM trip_stop s WHERE s.trip_id = t.id AND s.active AND s.outcome IS NOT NULL) AS marked,
                   d.full_name AS driver, t.places, t.created_at, t.note, t.vehicle_id, t.driver_id, cb.full_name AS created_by, t.started_at,
                   t.cancel_reason, t.expeditor,
                   (SELECT count(*) FROM trip_stop s WHERE s.trip_id = t.id AND (s.active OR t.status = 'CANCELLED')) AS orders,
                   (SELECT coalesce(sum(o.total), 0) FROM trip_stop s JOIN sales_order o ON o.id = s.order_id
                    WHERE s.trip_id = t.id AND (s.active OR t.status = 'CANCELLED')) AS total
            FROM trip t JOIN vehicle v ON v.id = t.vehicle_id JOIN employee d ON d.id = t.driver_id JOIN employee cb ON cb.id = t.created_by""";

    @Transactional(readOnly = true)
    List<TripSummary> list(Actor actor, Long branchId, boolean activeOnly) {
        return jdbc.sql(SUMMARY + """
                 WHERE (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b) AND (NOT :active OR t.status IN ('PLANNED', 'IN_TRANSIT', 'RETURN_WAIT'))
                ORDER BY t.trip_date DESC, t.id DESC LIMIT 200""")
                .param("b", branchId)
                .param("active", activeOnly)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? summary(rs) : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    private static TripSummary summary(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new TripSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getDate("trip_date").toLocalDate(),
                TripStatus.valueOf(rs.getString("status")), rs.getString("vehicle"),
                rs.getString("driver"), rs.getInt("orders"), rs.getInt("places"), money(rs.getBigDecimal("total")),
                rs.getTimestamp("created_at").toInstant(), rs.getString("driver_phone"), rs.getString("plate_number"), rs.getString("vehicle_model"),
                rs.getBoolean("has_refrigerator"), rs.getInt("delivered"), rs.getInt("marked"));
    }

    /** Haydovchi paneli «Yakunlangan reyslar» (SPEC 5.4): o'z reyslari — yakunlangan yoki bekor qilingan, oxirgi 100 ta. */
    @Transactional(readOnly = true)
    List<TripSummary> mineHistory(Actor actor) {
        return jdbc.sql(SUMMARY + """
                 WHERE t.driver_id = :d AND t.status IN ('DONE', 'CANCELLED')
                ORDER BY t.trip_date DESC, t.id DESC LIMIT 100""")
                .param("d", actor.employeeId())
                .query((rs, n) -> summary(rs))
                .list();
    }

    @Transactional(readOnly = true)
    TripDetail find(Actor actor, long id) {
        TripDetail head = jdbc.sql(SUMMARY + " WHERE t.id = :id")
                .param("id", id)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new TripDetail(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getDate("trip_date").toLocalDate(),
                                TripStatus.valueOf(rs.getString("status")), rs.getLong("vehicle_id"), rs.getString("vehicle"),
                                rs.getLong("driver_id"), rs.getString("driver"), rs.getString("note"),
                                rs.getInt("places"), money(rs.getBigDecimal("total")), rs.getString("created_by"),
                                rs.getTimestamp("created_at").toInstant(),
                                rs.getTimestamp("started_at") == null ? null : rs.getTimestamp("started_at").toInstant(), rs.getString("cancel_reason"),
                                List.of(), rs.getString("expeditor"), rs.getString("driver_phone"), rs.getString("plate_number"),
                                rs.getString("vehicle_model"), rs.getBoolean("has_refrigerator"), List.of())
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Map<Long, TripPayments.StopOnline> online = stopPayments.onlineByStop(id);
        Map<Long, String> debtRequests = stopPayments.debtStatuses(id);
        Map<Long, List<TripModels.ReturnedQty>> returned = returnedByOrder(id);
        List<TripStop> stops = new ArrayList<>(jdbc.sql("""
                SELECT s.id, s.seq, s.order_id, o.number, o.waybill_number, c.name AS customer, o.address, c.phone, o.payment_type, s.places, o.total,
                       s.loaded_at, s.outcome, s.outcome_reason, s.cash_collected, s.loaded_places, s.load_note,
                       (SELECT count(*) FROM delivery_photo ph WHERE ph.stop_id = s.id AND ph.kind = 'PHOTO')::int AS photos,
                       EXISTS (SELECT 1 FROM delivery_photo ph WHERE ph.stop_id = s.id AND ph.kind = 'SIGNATURE') AS signed,
                       q.number AS return_number, q.total AS return_total, rg.name AS region, c.geo_lat, c.geo_lng,
                       (SELECT count(*) FROM sales_order_line l WHERE l.order_id = o.id)::int AS lines,
                       (SELECT coalesce(sum(l.qty), 0) FROM sales_order_line l WHERE l.order_id = o.id)::int AS qty
                FROM trip_stop s LEFT JOIN sales_return q ON q.order_id = s.order_id AND q.trip_id = s.trip_id JOIN sales_order o ON o.id = s.order_id JOIN counterparty c ON c.id = o.customer_id
                LEFT JOIN region rg ON rg.id = c.region_id
                WHERE s.trip_id = :id AND (s.active OR :cancelled) ORDER BY s.seq""")
                .param("id", id)
                .param("cancelled", head.status() == TripStatus.CANCELLED)
                .query((rs, n) -> new TripStop(rs.getLong("id"), rs.getInt("seq"), rs.getLong("order_id"), rs.getString("number"),
                        rs.getString("waybill_number"), rs.getString("customer"), rs.getString("address"), rs.getString("phone"),
                        rs.getString("payment_type"), rs.getInt("places"), money(rs.getBigDecimal("total")),
                        rs.getTimestamp("loaded_at") == null ? null : rs.getTimestamp("loaded_at").toInstant(), rs.getString("outcome"),
                        rs.getString("outcome_reason"), rs.getBigDecimal("cash_collected") == null ? null : money(rs.getBigDecimal("cash_collected")),
                        rs.getInt("photos"), rs.getString("return_number"),
                        rs.getBigDecimal("return_total") == null ? null : money(rs.getBigDecimal("return_total")), rs.getBoolean("signed"),
                        rs.getInt("lines"), rs.getInt("qty"), rs.getString("region"), Rows.intOrNull(rs, "loaded_places"),
                        rs.getString("load_note"), online.get(rs.getLong("id")), debtRequests.get(rs.getLong("id")),
                        rs.getBigDecimal("geo_lat") == null ? null : rs.getBigDecimal("geo_lat").toPlainString(),
                        rs.getBigDecimal("geo_lng") == null ? null : rs.getBigDecimal("geo_lng").toPlainString(),
                        returned.get(rs.getLong("order_id"))))
                .list());
        return new TripDetail(head.id(), head.number(), head.branchId(), head.tripDate(), head.status(), head.vehicleId(), head.vehicle(),
                head.driverId(), head.driver(), head.note(), head.places(), head.total(), head.createdBy(), head.createdAt(),
                head.startedAt(), head.cancelReason(), stops, head.expeditor(), head.driverPhone(), head.plateNumber(), head.vehicleModel(),
                head.refrigerator(), points(id));
    }

    /**
     * Reysdagi qisman yetkazishlar: buyurtma → qaytgan qatorlar (sotuv qatori boʻyicha jami, id tartibida). Buyurtmalar reys bekatlaridan
     * ({@code trip_stop (trip_id, seq)} indeksi) olinadi, QM {@code sales_return_order_idx} orqali — {@code sales_return.trip_id} da
     * indeks yoʻq. {@code IN} — bir buyurtma reysda (faolsiz bekat bilan) ikki marta boʻlsa ham yigʻindi takrorlanmaydi; bekor
     * qilingan QM ({@code cancelled_at}, V74) hisobga olinmaydi.
     */
    private Map<Long, List<TripModels.ReturnedQty>> returnedByOrder(long tripId) {
        record R(long orderId, TripModels.ReturnedQty line) {}
        Map<Long, List<TripModels.ReturnedQty>> out = new java.util.HashMap<>();
        for (R r : jdbc.sql("""
                SELECT q.order_id, l.sale_line_id, sum(l.qty)::int AS qty FROM sales_return q JOIN sales_return_line l ON l.return_id = q.id
                WHERE q.order_id IN (SELECT s.order_id FROM trip_stop s WHERE s.trip_id = :t) AND q.trip_id = :t AND q.cancelled_at IS NULL
                GROUP BY q.order_id, l.sale_line_id ORDER BY q.order_id, l.sale_line_id""")
                .param("t", tripId)
                .query((rs, n) -> new R(rs.getLong("order_id"), new TripModels.ReturnedQty(rs.getLong("sale_line_id"), rs.getInt("qty"))))
                .list()) {
            out.computeIfAbsent(r.orderId(), k -> new ArrayList<>()).add(r.line());
        }
        return out;
    }

    private List<TripModels.TripPoint> points(long tripId) {
        return jdbc.sql("SELECT stop_id, kind, lat, lng, accuracy_m, recorded_at FROM trip_point WHERE trip_id = :t ORDER BY recorded_at, id")
                .param("t", tripId)
                .query((rs, n) -> new TripModels.TripPoint(rs.getObject("stop_id", Long.class), TripModels.PointKind.valueOf(rs.getString("kind")),
                        rs.getBigDecimal("lat").toPlainString(), rs.getBigDecimal("lng").toPlainString(), Rows.intOrNull(rs, "accuracy_m"),
                        rs.getTimestamp("recorded_at").toInstant()))
                .list();
    }

    /**
     * HD1: bir martalik GPS nuqta (haydovchi o'z reysida; «Yetib keldim» yoki bekat natijasi). Oflayn navbatdan kech kelishi mumkin:
     * qurilma vaqti 7 kundan eski yoki kelajakda bo'lsa — server vaqti olinadi. Faqat «Yo'lda» (IN_TRANSIT) yoki «Qaytish kutilmoqda»
     * (RETURN_WAIT) reysga yoziladi; rejalashtirilgan, yakunlangan yoki bekor qilingan reysga — 409 {@code trip.notInTransit}.
     */
    @Transactional
    void addPoint(Actor actor, long tripId, Long stopId, TripModels.PointKind kind, BigDecimal lat, BigDecimal lng, Integer accuracy,
            java.time.Instant recordedAt) {
        record T(long branchId, long driverId, String status) {}
        T t = jdbc.sql("SELECT branch_id, driver_id, status FROM trip WHERE id = :id")
                .param("id", tripId)
                .query((rs, n) -> new T(rs.getLong("branch_id"), rs.getLong("driver_id"), rs.getString("status")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()) && x.driverId() == actor.employeeId())
                .orElseThrow(() -> YuzplusException.forbidden("trip.notDriver"));
        // Faqat faol reysga: yoʻlda yoki qaytish kutilmoqda (oxirgi bekat nuqtasi «Yakunlash»dan keyin yetib kelishi mumkin).
        // Yakunlangan, bekor qilingan va hali boshlanmagan reysga nuqta yozilmaydi (mobil navbat bu 409 ni jim tashlaydi).
        if (!TripStatus.IN_TRANSIT.name().equals(t.status()) && !TripStatus.RETURN_WAIT.name().equals(t.status())) {
            throw YuzplusException.conflict("trip.notInTransit");
        }
        if (stopId != null && jdbc.sql("SELECT count(*) FROM trip_stop WHERE id = :s AND trip_id = :t").param("s", stopId).param("t", tripId)
                .query(Long.class).single() == 0) {
            throw YuzplusException.notFound("error.notFound");
        }
        java.time.Instant now = java.time.Instant.now();
        java.time.Instant at = recordedAt == null || recordedAt.isAfter(now.plusSeconds(300)) || recordedAt.isBefore(now.minus(java.time.Duration.ofDays(7)))
                ? now : recordedAt;
        jdbc.sql("""
                INSERT INTO trip_point (trip_id, stop_id, kind, lat, lng, accuracy_m, recorded_at, created_by)
                VALUES (:t, :s, :k, :lat, :lng, :acc, :at, :by)""")
                .param("t", tripId).param("s", stopId).param("k", kind.name())
                .param("lat", lat.setScale(6, java.math.RoundingMode.HALF_UP)).param("lng", lng.setScale(6, java.math.RoundingMode.HALF_UP))
                .param("acc", accuracy).param("at", java.sql.Timestamp.from(at)).param("by", actor.employeeId())
                .update();
        // HT-3: yetkazilgan bekat nuqtasi — mijoz nuqtasi boʻsh boʻlsa toʻldiriladi (aniqlik ≤ 100 m yoki nomaʼlum)
        if (stopId != null && (kind == TripModels.PointKind.DELIVERED || kind == TripModels.PointKind.PARTIAL)
                && (accuracy == null || accuracy <= CUSTOMER_POINT_MAX_ACCURACY_M)) {
            jdbc.sql("SELECT o.customer_id FROM trip_stop s JOIN sales_order o ON o.id = s.order_id WHERE s.id = :s")
                    .param("s", stopId)
                    .query(Long.class)
                    .optional()
                    .ifPresent(c -> customerLocations.fillIfEmpty(c, lat, lng, uz.yuzplus.catalog.CustomerLocations.Source.DRIVER, at));
        }
    }

    /** HT-3: mijoz nuqtasi uchun GPS aniqligi chegarasi (metr). */
    static final int CUSTOMER_POINT_MAX_ACCURACY_M = 100;

    /** HD1: haydovchiga bildirishnoma (ilova ichida va push): yangi reys / reys o'zgardi / bekor qilindi. */
    private void driverNotice(long tripId, String text, String detail) {
        record D(long driverId, String number) {}
        D d = jdbc.sql("SELECT driver_id, number FROM trip WHERE id = :t").param("t", tripId)
                .query((rs, n) -> new D(rs.getLong("driver_id"), rs.getString("number"))).single();
        notifications.notifyEmployees(List.of(d.driverId()), notifications.message(text, text, "/driver",
                text + ":" + tripId + ":" + java.util.UUID.randomUUID(), d.number(), detail));
    }

    private static String money(BigDecimal v) {
        return new Money(v).toString();
    }
}
