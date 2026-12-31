package uz.yuzplus.delivery.trip;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CustodyJournal;
import uz.yuzplus.finance.CustomerPayments;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * HD2–HD5 (egasi 01.12.2026): bekatda to'lov. Haydovchi «Toʻliq toʻlov» / «Qisman toʻlov» / «Toʻliq qarzga»ni tanlaydi, usul — naqd,
 * online (karta, Click, Payme, bank) yoki aralash. Ortiqcha summa taqiqlanadi. Qolgan summa mijoz qarzida qoladi (sotuv jo'natishda
 * qarzni to'liq yozgan, muddati — mijoz shartnomasidan); limitdan oshsa — menejer va Direktorga darhol bildirishnoma. Naqd buyurtmada
 * «Toʻliq qarzga» — menejer ruxsati bilan. Online summa qarzni FAQAT Kassir/Hisobchi tasdig'idan keyin yopadi (MT); rad etilsa —
 * qarzda qoladi.
 */
@Service
class TripPayments {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    enum OnlineMethod { CARD, CLICK, PAYME, BANK }

    enum OnlineStatus { PENDING, CONFIRMED, REJECTED }

    enum DebtRequestStatus { PENDING, APPROVED, REJECTED }

    /** Bekat to'lovi natijasi: naqd (haydovchida), online (tasdiq kutadi), qarzga qolgan. */
    record StopPay(Money cash, Money online, Money debt) {}

    record OnlinePayment(long id, long stopId, long tripId, String tripNumber, String driver, long orderId, String orderNumber, long customerId,
            String customer, String amount, OnlineMethod method, OnlineStatus status, Instant createdAt,
            @Schema(description = "Chek rasmi bor") boolean receipt) {}

    record DebtRequest(long id, long stopId, long tripId, String tripNumber, String driver, long orderId, String orderNumber, String customer,
            String total, DebtRequestStatus status, @Schema(nullable = true) String note, Instant requestedAt,
            @Schema(nullable = true, description = "Mijozning hozirgi qarzi") String debt,
            @Schema(nullable = true, description = "Kredit limiti") String limit) {}

    private final JdbcClient jdbc;
    private final PartyLedger ledger;
    private final CustomerPayments payments;
    private final Notifications notifications;
    private final AuditLog audit;
    private final DebtConfirmations confirmations;
    private final CustodyJournal custody;

    TripPayments(JdbcClient jdbc, PartyLedger ledger, CustomerPayments payments, Notifications notifications, AuditLog audit,
            DebtConfirmations confirmations, CustodyJournal custody) {
        this.confirmations = confirmations;
        this.custody = custody;
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.payments = payments;
        this.notifications = notifications;
        this.audit = audit;
    }

    private record StopInfo(long branchId, String tripNumber, long driverId, long customerId, String customer, String paymentType, String orderNumber,
            long orderCreatedBy, long orderId) {}

    private StopInfo info(long stopId) {
        return jdbc.sql("""
                SELECT t.branch_id, t.number AS trip, t.driver_id, o.customer_id, c.name AS customer, o.payment_type, o.number AS order_number,
                       o.created_by, o.id AS order_id
                FROM trip_stop s JOIN trip t ON t.id = s.trip_id JOIN sales_order o ON o.id = s.order_id JOIN counterparty c ON c.id = o.customer_id
                WHERE s.id = :s""")
                .param("s", stopId)
                .query((rs, n) -> new StopInfo(rs.getLong("branch_id"), rs.getString("trip"), rs.getLong("driver_id"), rs.getLong("customer_id"),
                        rs.getString("customer"), rs.getString("payment_type"), rs.getString("order_number"), rs.getLong("created_by"),
                        rs.getLong("order_id")))
                .single();
    }

    /** Summa: bo'sh — 0; manfiy yoki noto'g'ri — xato (chegara bilan). */
    static Money amount(String value, Money limit) {
        if (value == null || value.isBlank()) {
            return Money.ZERO;
        }
        Money m;
        try {
            m = Money.of(value.strip().replaceAll("[\\s\\u00A0]", "").replace(',', '.'));
        } catch (RuntimeException e) {
            throw YuzplusException.badRequest("trip.cashInvalid", limit.format());
        }
        if (m.isNegative()) {
            throw YuzplusException.badRequest("trip.cashInvalid", limit.format());
        }
        return m;
    }

    /**
     * Bekat to'lovini tekshiradi va yozadi (chaqiruvchi tranzaksiyasida, bekat FOR UPDATE qulflangan, sotuv/QM allaqachon yozilgan).
     * payable — mijoz to'lashi kerak bo'lgan summa (to'liq yetkazishda buyurtma, qisman — QM dan keyingi qoldiq).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    StopPay record(Actor actor, long tripId, long stopId, Money payable, String cash, String online, OnlineMethod method) {
        Money c = amount(cash, payable);
        Money o = amount(online, payable);
        Money paid = c.plus(o);
        if (paid.compareTo(payable) > 0) {
            throw YuzplusException.badRequest("trip.payOver", payable.format());
        }
        if (o.isPositive() && method == null) {
            throw YuzplusException.badRequest("trip.onlineMethodRequired");
        }
        StopInfo s = info(stopId);
        Money debt = payable.minus(paid);
        CustodyJournal.Ref ref = CustodyJournal.Ref.stop(tripId, stopId, s.orderId());
        // HD4: naqd buyurtma to'liq qarzga — faqat menejer ruxsati bilan
        if (paid.isZero() && payable.isPositive() && "CASH".equals(s.paymentType()) && !debtApproved(stopId)) {
            throw YuzplusException.conflict("trip.debtApprovalRequired");
        }
        if (o.isPositive()) {
            long id = jdbc.sql("""
                    INSERT INTO trip_online_payment (stop_id, trip_id, branch_id, customer_id, amount, method, created_by)
                    VALUES (:s, :t, :b, :c, :a, :m, :by) RETURNING id""")
                    .param("s", stopId).param("t", tripId).param("b", s.branchId()).param("c", s.customerId())
                    .param("a", o.amount()).param("m", method.name()).param("by", actor.employeeId())
                    .query(Long.class).single();
            // V2-M4-2: online summa — kassir tasdigʻigacha «tasdiq kutmoqda» egasida
            custody.move(actor, s.branchId(), CustodyJournal.Event.ONLINE_PENDING, CustodyJournal.Party.customer(s.customerId()),
                    CustodyJournal.Party.online(id), o, ref, method.name());
            notifications.notify("payments.mt", s.branchId(), List.of(), notifications.message("trip.onlinePending", "trip.onlinePending",
                    "/cash/online", "trip.onlinePending:" + id, s.customer(), o.format(), method.name(), s.tripNumber()));
        }
        if (debt.isPositive() || o.isPositive()) {
            // Online summa tasdiqlanmaguncha qarzni kamaytirmaydi — limit faqat naqd bilan tekshiriladi
            checkLimit(s, c);
        }
        // V2-M4-2: olingan naqd — kassaga topshirilguncha haydovchi javobgarligida
        custody.move(actor, s.branchId(), CustodyJournal.Event.CASH_COLLECTED, CustodyJournal.Party.customer(s.customerId()),
                CustodyJournal.Party.driver(s.driverId()), c, ref, null);
        // V2-M4-1: qarzga qolgan summa — mijoz tasdigʻi (imzo bor/yoʻq)
        confirmations.record(s.branchId(), stopId, tripId, s.orderId(), s.customerId(), s.driverId(), debt);
        audit.record(AuditEntry.of("trip.payment", "trip", tripId).change(null, Map.of("stop", stopId, "cash", c.toString(), "online", o.toString(),
                "method", method == null ? "-" : method.name(), "debt", debt.toString())));
        return new StopPay(c, o, debt);
    }

    private boolean debtApproved(long stopId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM trip_debt_request WHERE stop_id = :s AND status = 'APPROVED')").param("s", stopId)
                .query(Boolean.class).single();
    }

    /** HD3: qarz limitdan oshsa — menejer (Filial rahbari) va Direktorga, buyurtma muallifiga ham. */
    private void checkLimit(StopInfo s, Money paidNow) {
        BigDecimal limit = limitOf(s.customerId(), s.branchId());
        if (limit == null) {
            return;
        }
        // Sotuv qarzi jo'natishda yozilgan; bekatdagi naqd/online hali o'tkazilmagan — ayiramiz
        Money debtAfter = ledger.creditState(s.branchId(), s.customerId(), PartyLedger.Side.CUSTOMER, LocalDate.now(TASHKENT)).debt().minus(paidNow);
        Money lim = new Money(limit);
        if (debtAfter.compareTo(lim) <= 0) {
            return;
        }
        Notifications.Message m = notifications.message("trip.debtOverLimit", "trip.debtOverLimit", "/debts",
                "trip.debtOverLimit:" + s.orderNumber() + ":" + System.nanoTime(), s.customer(), debtAfter.format(), lim.format(), s.orderNumber());
        notifications.notify("approvals.branch", s.branchId(), List.of(s.orderCreatedBy()), m);
        notifications.notify("approvals.director", s.branchId(), List.of(), m);
    }

    private BigDecimal limitOf(long customerId, long branchId) {
        return jdbc.sql("SELECT credit_limit FROM counterparty_branch_terms WHERE counterparty_id = :c AND branch_id = :b")
                .param("c", customerId).param("b", branchId)
                .query((rs, n) -> rs.getBigDecimal("credit_limit"))
                .optional()
                .orElse(null);
    }

    // ===== HD4: «Toʻliq qarzga» ruxsati =====

    /** Haydovchi so'rovi (o'z reysi «Yo'lda», bekat ochiq, buyurtma naqd). Qaytaradi: so'rov id. */
    @Transactional
    long requestDebt(Actor actor, long tripId, long stopId, String note) {
        record X(long branchId, long driverId, String status, String outcome, String paymentType) {}
        X x = jdbc.sql("""
                SELECT t.branch_id, t.driver_id, t.status, s.outcome, o.payment_type
                FROM trip_stop s JOIN trip t ON t.id = s.trip_id JOIN sales_order o ON o.id = s.order_id
                WHERE s.id = :s AND s.trip_id = :t AND s.active FOR UPDATE OF s""")
                .param("s", stopId).param("t", tripId)
                .query((rs, n) -> new X(rs.getLong("branch_id"), rs.getLong("driver_id"), rs.getString("status"), rs.getString("outcome"),
                        rs.getString("payment_type")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (x.driverId() != actor.employeeId() || !actor.canAccessBranch(x.branchId())) {
            throw YuzplusException.forbidden("trip.notDriver");
        }
        if (!"IN_TRANSIT".equals(x.status())) {
            throw YuzplusException.conflict("trip.notInTransit");
        }
        if (x.outcome() != null) {
            throw YuzplusException.conflict("trip.stopDone");
        }
        if (!"CASH".equals(x.paymentType())) {
            throw YuzplusException.badRequest("trip.debtRequestNotNeeded");
        }
        boolean open = jdbc.sql("SELECT EXISTS (SELECT 1 FROM trip_debt_request WHERE stop_id = :s AND status IN ('PENDING', 'APPROVED'))")
                .param("s", stopId).query(Boolean.class).single();
        if (open) {
            throw YuzplusException.conflict("trip.debtRequestExists");
        }
        String n = note == null || note.isBlank() ? null : note.strip();
        long id = jdbc.sql("""
                INSERT INTO trip_debt_request (stop_id, trip_id, branch_id, note, requested_by) VALUES (:s, :t, :b, :n, :by) RETURNING id""")
                .param("s", stopId).param("t", tripId).param("b", x.branchId()).param("n", n).param("by", actor.employeeId())
                .query(Long.class).single();
        StopInfo s = info(stopId);
        String driver = jdbc.sql("SELECT full_name FROM employee WHERE id = :e").param("e", actor.employeeId()).query(String.class).single();
        Notifications.Message m = notifications.message("trip.debtRequest", "trip.debtRequest", "/approvals?tab=debt", "trip.debtRequest:" + id,
                driver, s.customer(), s.orderNumber(), n == null ? "—" : n);
        notifications.notify("approvals.branch", x.branchId(), List.of(s.orderCreatedBy()), m);
        notifications.notify("approvals.director", x.branchId(), List.of(), m);
        audit.record(AuditEntry.of("trip.debtRequest", "trip", tripId).change(null, Map.of("stop", stopId, "request", id)));
        return id;
    }

    private static final String DEBT_REQUESTS = """
            SELECT r.id, r.stop_id, r.trip_id, t.number AS trip, d.full_name AS driver, s.order_id, o.number AS order_number, o.customer_id,
                   c.name AS customer, o.total, r.status, r.note, r.requested_at, r.branch_id
            FROM trip_debt_request r JOIN trip_stop s ON s.id = r.stop_id JOIN trip t ON t.id = r.trip_id JOIN employee d ON d.id = t.driver_id
            JOIN sales_order o ON o.id = s.order_id JOIN counterparty c ON c.id = o.customer_id""";

    @Transactional(readOnly = true)
    List<DebtRequest> debtRequests(Actor actor, Long branchId) {
        record R(long id, long stopId, long tripId, String trip, String driver, long orderId, String order, long customerId, String customer,
                BigDecimal total, String status, String note, Instant at, long branchId) {}
        return jdbc.sql(DEBT_REQUESTS + " WHERE r.status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b) ORDER BY r.requested_at")
                .param("b", branchId)
                .query((rs, n) -> new R(rs.getLong("id"), rs.getLong("stop_id"), rs.getLong("trip_id"), rs.getString("trip"), rs.getString("driver"),
                        rs.getLong("order_id"), rs.getString("order_number"), rs.getLong("customer_id"), rs.getString("customer"),
                        rs.getBigDecimal("total"), rs.getString("status"), rs.getString("note"), rs.getTimestamp("requested_at").toInstant(),
                        rs.getLong("branch_id")))
                .list()
                .stream()
                .filter(r -> actor.canAccessBranch(r.branchId()))
                .map(r -> {
                    BigDecimal limit = limitOf(r.customerId(), r.branchId());
                    Money debt = ledger.creditState(r.branchId(), r.customerId(), PartyLedger.Side.CUSTOMER, LocalDate.now(TASHKENT)).debt();
                    return new DebtRequest(r.id(), r.stopId(), r.tripId(), r.trip(), r.driver(), r.orderId(), r.order(), r.customer(),
                            new Money(r.total()).toString(), DebtRequestStatus.valueOf(r.status()), r.note(), r.at(), debt.toString(),
                            limit == null ? null : new Money(limit).toString());
                })
                .toList();
    }

    /** Menejer qarori: tasdiq — haydovchi «Toʻliq qarzga» bilan yakunlay oladi; rad — sabab majburiy. Haydovchiga bildirishnoma. */
    @Transactional
    void decideDebt(Actor actor, long requestId, boolean approve, String reason) {
        record R(long stopId, long tripId, long branchId, String status) {}
        R r = jdbc.sql("SELECT stop_id, trip_id, branch_id, status FROM trip_debt_request WHERE id = :id FOR UPDATE")
                .param("id", requestId)
                .query((rs, n) -> new R(rs.getLong("stop_id"), rs.getLong("trip_id"), rs.getLong("branch_id"), rs.getString("status")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!"PENDING".equals(r.status())) {
            throw YuzplusException.conflict("trip.debtRequestDecided");
        }
        String why = reason == null || reason.isBlank() ? null : reason.strip();
        if (!approve && why == null) {
            throw YuzplusException.badRequest("trip.rejectReasonRequired");
        }
        jdbc.sql("UPDATE trip_debt_request SET status = :st, decided_by = :by, decided_at = now(), reason = :r WHERE id = :id")
                .param("st", approve ? "APPROVED" : "REJECTED").param("by", actor.employeeId()).param("r", why).param("id", requestId)
                .update();
        StopInfo s = info(r.stopId());
        String text = approve ? "trip.debtApproved" : "trip.debtRejected";
        notifications.notifyEmployees(List.of(s.driverId()), notifications.message(text, text, "/driver", text + ":" + requestId, s.customer(),
                s.orderNumber(), why == null ? "—" : why));
        audit.record(AuditEntry.of(approve ? "trip.debtApproved" : "trip.debtRejected", "trip", r.tripId())
                .change(Map.of("request", requestId, "status", "PENDING"), Map.of("request", requestId, "status", approve ? "APPROVED" : "REJECTED"))
                .withReason(why));
    }

    /** Bekatdagi so'nggi so'rov holati (haydovchi kartasi uchun). */
    @Transactional(readOnly = true)
    Map<Long, String> debtStatuses(long tripId) {
        record R(long stopId, String status) {}
        Map<Long, String> out = new java.util.HashMap<>();
        jdbc.sql("SELECT DISTINCT ON (stop_id) stop_id, status FROM trip_debt_request WHERE trip_id = :t ORDER BY stop_id, id DESC")
                .param("t", tripId)
                .query((rs, n) -> new R(rs.getLong("stop_id"), rs.getString("status")))
                .list()
                .forEach(r -> out.put(r.stopId(), r.status()));
        return out;
    }

    record StopOnline(String amount, OnlineMethod method, OnlineStatus status) {}

    @Transactional(readOnly = true)
    Map<Long, StopOnline> onlineByStop(long tripId) {
        record R(long stopId, StopOnline online) {}
        Map<Long, StopOnline> out = new java.util.HashMap<>();
        jdbc.sql("SELECT stop_id, amount, method, status FROM trip_online_payment WHERE trip_id = :t")
                .param("t", tripId)
                .query((rs, n) -> new R(rs.getLong("stop_id"), new StopOnline(new Money(rs.getBigDecimal("amount")).toString(),
                        OnlineMethod.valueOf(rs.getString("method")), OnlineStatus.valueOf(rs.getString("status")))))
                .list()
                .forEach(r -> out.put(r.stopId(), r.online()));
        return out;
    }

    // ===== HD5: online to'lov nazorati (Kassir / Hisobchi) =====

    private static final String ONLINE = """
            SELECT p.id, p.stop_id, p.trip_id, t.number AS trip, d.full_name AS driver, s.order_id, o.number AS order_number, p.customer_id,
                   c.name AS customer, p.amount, p.method, p.status, p.created_at, p.branch_id,
                   EXISTS (SELECT 1 FROM delivery_photo ph WHERE ph.stop_id = p.stop_id AND ph.kind = 'RECEIPT') AS receipt
            FROM trip_online_payment p JOIN trip t ON t.id = p.trip_id JOIN employee d ON d.id = t.driver_id JOIN trip_stop s ON s.id = p.stop_id
            JOIN sales_order o ON o.id = s.order_id JOIN counterparty c ON c.id = p.customer_id""";

    @Transactional(readOnly = true)
    List<OnlinePayment> pendingOnline(Actor actor, Long branchId) {
        return jdbc.sql(ONLINE + " WHERE p.status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR p.branch_id = :b) ORDER BY p.created_at, p.id")
                .param("b", branchId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new OnlinePayment(rs.getLong("id"), rs.getLong("stop_id"), rs.getLong("trip_id"), rs.getString("trip"), rs.getString("driver"),
                                rs.getLong("order_id"), rs.getString("order_number"), rs.getLong("customer_id"), rs.getString("customer"),
                                new Money(rs.getBigDecimal("amount")).toString(), OnlineMethod.valueOf(rs.getString("method")),
                                OnlineStatus.valueOf(rs.getString("status")), rs.getTimestamp("created_at").toInstant(), rs.getBoolean("receipt"))
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    private record Locked(long stopId, long tripId, long branchId, long customerId, BigDecimal amount, String method, String status) {}

    private Locked lockOnline(Actor actor, long id) {
        Locked l = jdbc.sql("SELECT stop_id, trip_id, branch_id, customer_id, amount, method, status FROM trip_online_payment WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Locked(rs.getLong("stop_id"), rs.getLong("trip_id"), rs.getLong("branch_id"), rs.getLong("customer_id"),
                        rs.getBigDecimal("amount"), rs.getString("method"), rs.getString("status")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!"PENDING".equals(l.status())) {
            throw YuzplusException.conflict("trip.onlineDecided");
        }
        return l;
    }

    /** Pul hisobga tushdi: MT (terminal/bank hisobi) o'tkaziladi — mijoz qarzi kamayadi. Qaytaradi: MT raqami. */
    @Transactional
    String confirmOnline(Actor actor, long id, long accountId) {
        Locked l = lockOnline(actor, id);
        StopInfo s = info(l.stopId());
        CustomerPayments.Posted p = payments.acceptOnline(actor, l.branchId(), l.customerId(), accountId, new Money(l.amount()), s.tripNumber(),
                "Online (" + l.method() + "): " + s.tripNumber() + " · " + s.orderNumber());
        jdbc.sql("UPDATE trip_online_payment SET status = 'CONFIRMED', payment_id = :p, decided_by = :by, decided_at = now() WHERE id = :id")
                .param("p", p.id()).param("by", actor.employeeId()).param("id", id).update();
        custody.move(actor, l.branchId(), CustodyJournal.Event.ONLINE_CONFIRMED, CustodyJournal.Party.online(id), CustodyJournal.Party.cashbox(accountId),
                new Money(l.amount()), CustodyJournal.Ref.stop(l.tripId(), l.stopId(), s.orderId()), p.number());
        audit.record(AuditEntry.of("trip.onlineConfirmed", "trip", l.tripId())
                .change(Map.of("online", id, "status", "PENDING"), Map.of("online", id, "status", "CONFIRMED", "payment", p.number())));
        return p.number();
    }

    /** Pul tushmadi: sabab majburiy; summa mijoz qarzida qoladi. Haydovchi va buyurtma muallifiga bildirishnoma. */
    @Transactional
    void rejectOnline(Actor actor, long id, String reason) {
        if (reason == null || reason.isBlank()) {
            throw YuzplusException.badRequest("trip.rejectReasonRequired");
        }
        Locked l = lockOnline(actor, id);
        jdbc.sql("UPDATE trip_online_payment SET status = 'REJECTED', reason = :r, decided_by = :by, decided_at = now() WHERE id = :id")
                .param("r", reason.strip()).param("by", actor.employeeId()).param("id", id).update();
        StopInfo s = info(l.stopId());
        custody.move(actor, l.branchId(), CustodyJournal.Event.ONLINE_REJECTED, CustodyJournal.Party.online(id), CustodyJournal.Party.customer(l.customerId()),
                new Money(l.amount()), CustodyJournal.Ref.stop(l.tripId(), l.stopId(), s.orderId()), reason.strip());
        Notifications.Message m = notifications.message("trip.onlineRejected", "trip.onlineRejected",
                "/debts", "trip.onlineRejected:" + id, s.customer(), new Money(l.amount()).format(), reason.strip());
        // Haydovchi, buyurtma muallifi va menejer/Direktor: summa qarzga qaytdi (naqd buyurtmada ruxsatsiz qarz boʻlib qolishi mumkin)
        notifications.notify("approvals.branch", l.branchId(), List.of(s.driverId(), s.orderCreatedBy()), m);
        notifications.notify("approvals.director", l.branchId(), List.of(), m);
        audit.record(AuditEntry.of("trip.onlineRejected", "trip", l.tripId())
                .change(Map.of("online", id, "status", "PENDING"), Map.of("online", id, "status", "REJECTED")).withReason(reason.strip()));
    }

    record Receipt(String contentType, byte[] data) {}

    /** Online to'lov chek rasmi (oxirgisi). */
    @Transactional(readOnly = true)
    Receipt receipt(Actor actor, long id) {
        record P(long stopId, long branchId) {}
        P p = jdbc.sql("SELECT stop_id, branch_id FROM trip_online_payment WHERE id = :id").param("id", id)
                .query((rs, n) -> new P(rs.getLong("stop_id"), rs.getLong("branch_id")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        return jdbc.sql("SELECT content_type, data FROM delivery_photo WHERE stop_id = :s AND kind = 'RECEIPT' ORDER BY id DESC LIMIT 1")
                .param("s", p.stopId())
                .query((rs, n) -> new Receipt(rs.getString("content_type"), rs.getBytes("data")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }
}
