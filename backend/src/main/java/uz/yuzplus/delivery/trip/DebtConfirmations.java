package uz.yuzplus.delivery.trip;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CustodyJournal;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * V2-M4-1: bekatda qarzga berilgan summa — mijoz tasdigʻi. Bekat yopilganda qarz qolsa yoziladi (imzo bor — tasdiqlangan, faqat rasm —
 * tasdiqlanmagan). Filial rahbari / Direktor tasdiqlanmaganini koʻrib chiqadi: mijoz tasdiqladi yoki «mijoz haydovchiga toʻladim dedi» —
 * haydovchi javobgarligi (haydovchiga bildirishnoma). Mijoz qarzi bu yerda oʻzgarmaydi.
 */
@Service
class DebtConfirmations {

    enum Status { CONFIRMED, UNCONFIRMED, CUSTOMER_CLAIMS_PAID }

    enum Evidence { SIGNATURE, PHOTO, MANAGER }

    enum Decision { CONFIRMED, CUSTOMER_CLAIMS_PAID }

    record DebtConfirmation(long id, long stopId, long tripId, String tripNumber, long driverId, String driver, long orderId, String orderNumber,
            long customerId, String customer, String amount, Status status, Evidence evidence, @Schema(nullable = true) String note,
            Instant createdAt, @Schema(nullable = true) String decidedBy, @Schema(nullable = true) Instant decidedAt) {}

    private final JdbcClient jdbc;
    private final Notifications notifications;
    private final AuditLog audit;
    private final CustodyJournal custody;

    DebtConfirmations(JdbcClient jdbc, Notifications notifications, AuditLog audit, CustodyJournal custody) {
        this.custody = custody;
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.audit = audit;
    }

    /** Bekat to'lovi bilan bir tranzaksiyada (bekat qulflangan): qarz qolsa — tasdiq yozuvi. */
    @Transactional(propagation = Propagation.MANDATORY)
    void record(long branchId, long stopId, long tripId, long orderId, long customerId, long driverId, Money debt) {
        if (!debt.isPositive()) {
            return;
        }
        boolean signed = jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery_photo WHERE stop_id = :s AND kind = 'SIGNATURE')")
                .param("s", stopId).query(Boolean.class).single();
        Status status = signed ? Status.CONFIRMED : Status.UNCONFIRMED;
        Evidence evidence = signed ? Evidence.SIGNATURE : Evidence.PHOTO;
        jdbc.sql("""
                INSERT INTO debt_confirmation (branch_id, stop_id, trip_id, order_id, customer_id, driver_id, amount, status, evidence)
                VALUES (:b, :s, :t, :o, :c, :d, :a, :st, :e)""")
                .param("b", branchId).param("s", stopId).param("t", tripId).param("o", orderId).param("c", customerId).param("d", driverId)
                .param("a", debt.amount()).param("st", status.name()).param("e", evidence.name())
                .update();
    }

    private static final String LIST = """
            SELECT dc.id, dc.stop_id, dc.trip_id, t.number AS trip, dc.driver_id, d.full_name AS driver, dc.order_id, o.number AS order_number,
                   dc.customer_id, c.name AS customer, dc.amount, dc.status, dc.evidence, dc.note, dc.created_at, m.full_name AS decided_by,
                   dc.decided_at, dc.branch_id
            FROM debt_confirmation dc JOIN trip t ON t.id = dc.trip_id JOIN employee d ON d.id = dc.driver_id
            JOIN sales_order o ON o.id = dc.order_id JOIN counterparty c ON c.id = dc.customer_id LEFT JOIN employee m ON m.id = dc.decided_by""";

    /** Roʻyxat: holat boʻyicha (boʻsh — hammasi), yangilari avval, 500 tagacha. */
    @Transactional(readOnly = true)
    List<DebtConfirmation> list(Actor actor, Long branchId, Status status) {
        return jdbc.sql(LIST + """
                 WHERE (CAST(:b AS BIGINT) IS NULL OR dc.branch_id = :b) AND (CAST(:st AS VARCHAR) IS NULL OR dc.status = :st)
                ORDER BY dc.created_at DESC, dc.id DESC LIMIT 500""")
                .param("b", branchId)
                .param("st", status == null ? null : status.name())
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id"))
                        ? new DebtConfirmation(rs.getLong("id"), rs.getLong("stop_id"), rs.getLong("trip_id"), rs.getString("trip"),
                                rs.getLong("driver_id"), rs.getString("driver"), rs.getLong("order_id"), rs.getString("order_number"),
                                rs.getLong("customer_id"), rs.getString("customer"), new Money(rs.getBigDecimal("amount")).toString(),
                                Status.valueOf(rs.getString("status")), Evidence.valueOf(rs.getString("evidence")), rs.getString("note"),
                                rs.getTimestamp("created_at").toInstant(), rs.getString("decided_by"),
                                rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant())
                        : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    /** Tasdiqlanmagan qarz boʻyicha qaror (izoh majburiy, bir marta). «Toʻladim dedi» — haydovchiga bildirishnoma. */
    @Transactional
    void decide(Actor actor, long id, Decision decision, String note) {
        record R(long branchId, long tripId, long driverId, String status, String customer, String order, java.math.BigDecimal amount,
                long customerId, long stopId, long orderId) {}
        R r = jdbc.sql("""
                SELECT dc.branch_id, dc.trip_id, dc.driver_id, dc.status, c.name AS customer, o.number AS order_number, dc.amount,
                       dc.customer_id, dc.stop_id, dc.order_id
                FROM debt_confirmation dc JOIN counterparty c ON c.id = dc.customer_id JOIN sales_order o ON o.id = dc.order_id
                WHERE dc.id = :id FOR UPDATE OF dc""")
                .param("id", id)
                .query((rs, n) -> new R(rs.getLong("branch_id"), rs.getLong("trip_id"), rs.getLong("driver_id"), rs.getString("status"),
                        rs.getString("customer"), rs.getString("order_number"), rs.getBigDecimal("amount"), rs.getLong("customer_id"),
                        rs.getLong("stop_id"), rs.getLong("order_id")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (decision == null) {
            throw YuzplusException.badRequest("validation.required");
        }
        String why = note == null || note.isBlank() ? null : note.strip();
        if (why == null) {
            throw YuzplusException.badRequest("trip.debtConfirmNoteRequired");
        }
        if (!Status.UNCONFIRMED.name().equals(r.status())) {
            throw YuzplusException.conflict("trip.debtConfirmDecided");
        }
        jdbc.sql("""
                UPDATE debt_confirmation SET status = :st, evidence = :e, note = :n, decided_by = :by, decided_at = now() WHERE id = :id""")
                .param("st", decision.name())
                .param("e", decision == Decision.CONFIRMED ? Evidence.MANAGER.name() : Evidence.PHOTO.name())
                .param("n", why).param("by", actor.employeeId()).param("id", id)
                .update();
        if (decision == Decision.CUSTOMER_CLAIMS_PAID) {
            Money amount = new Money(r.amount());
            // V2-M4-2: summa mijozdan haydovchi javobgarligiga oʻtdi (mijoz qarzi buxgalteriyada oʻzgarmaydi)
            custody.move(actor, r.branchId(), CustodyJournal.Event.DEBT_CLAIMED_PAID, CustodyJournal.Party.customer(r.customerId()),
                    CustodyJournal.Party.driver(r.driverId()), amount, CustodyJournal.Ref.stop(r.tripId(), r.stopId(), r.orderId()), why);
            notifications.notifyEmployees(List.of(r.driverId()), notifications.message("trip.debtClaimPaid", "trip.debtClaimPaid", "/driver",
                    "trip.debtClaimPaid:" + id, r.customer(), r.order(), amount.format(), why));
        }
        audit.record(AuditEntry.of("trip.debtConfirmation", "trip", r.tripId())
                .change(Map.of("confirmation", id, "status", r.status()), Map.of("confirmation", id, "status", decision.name()))
                .withReason(why));
    }
}
