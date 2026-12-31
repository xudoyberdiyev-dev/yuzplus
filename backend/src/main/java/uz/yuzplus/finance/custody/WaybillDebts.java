package uz.yuzplus.finance.custody;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * V2-M4-5 (2-qism): javobgarlik paneli — ochiq qarzi bor har sotuv (yuk xati) alohida qator: mijoz turi · mijoz · menejer · kassir ·
 * haydovchi · toʻlov turi · qarz. Qarz faqat qarz jurnalidan (PartyLedger qoidasi: hujjatning oʻz yozuvlari + unga yopilganlar).
 * Menejer — sotuv paytida qotirilgan operator (yoʻq boʻlsa buyurtmani yaratgan); kassir — shu hujjatga oxirgi toʻlovni oʻtkazgan;
 * haydovchi — sotuv reysining haydovchisi. Faqat oʻqish.
 */
@Service
class WaybillDebts {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    record WaybillDebt(long branchId, long saleId,
            @Schema(description = "Sotuv (SV) raqami") String docNumber,
            @Schema(nullable = true, description = "Yuk xati (nakladnoy) raqami") String waybillNumber,
            LocalDate date,
            @Schema(nullable = true) LocalDate dueDate,
            @Schema(description = "Muddatidan oshgan kunlar (0 — muddati oʻtmagan)") int overdueDays,
            long customerId, String customer,
            @Schema(nullable = true, description = "PHARMACY | CLINIC | HOSPITAL | DISTRIBUTOR | MAKER") String customerKind,
            @Schema(nullable = true) Long managerId, @Schema(nullable = true) String manager,
            @Schema(nullable = true) Long cashierId, @Schema(nullable = true) String cashier,
            @Schema(nullable = true) Long driverId, @Schema(nullable = true) String driver,
            @Schema(nullable = true, description = "CASH | TRANSFER | ONLINE") String paymentType,
            @Schema(description = "Hujjat summasi") String total,
            @Schema(description = "Ochiq qarz (musbat)") String debt) {}

    private final JdbcClient jdbc;
    private final ClientZoneScope zoneScope;

    WaybillDebts(JdbcClient jdbc, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.zoneScope = zoneScope;
    }

    /** Muddati eng koʻp oʻtgani avval; overdueOnly — faqat muddati oʻtganlar; 500 tagacha. */
    @Transactional(readOnly = true)
    List<WaybillDebt> list(Actor actor, Long branchId, boolean overdueOnly) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        Long scope = branchId != null || actor.allBranches() ? branchId : actor.branchId();
        LocalDate today = LocalDate.now(TASHKENT);
        // OK2: operator (clients.zoneOnly) — faqat oʻz zonasi mijozlari (Direktor, Kassir, Buxgalter — oʻzgarishsiz)
        Optional<Long> zoneOp = zoneScope.restrictedOperator();
        String zone = zoneOp.isPresent() ? " AND " + ClientZoneScope.predicate("d.counterparty_id") : "";
        Map<String, Object> zoneParams = zoneOp.isPresent() ? Map.of(ClientZoneScope.PARAM, zoneOp.get()) : Map.of();
        return jdbc.sql("""
                WITH own AS (
                    SELECT branch_id, counterparty_id, doc_id, min(doc_number) AS doc_number, min(occurred_at) AS at,
                           max(due_date) AS due, sum(amount) FILTER (WHERE amount > 0) AS total, sum(amount) AS amt
                    FROM party_ledger
                    WHERE side = 'CUSTOMER' AND doc_type = 'SV' AND applies_doc_type IS NULL AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                    GROUP BY branch_id, counterparty_id, doc_id
                ), app AS (
                    SELECT branch_id, counterparty_id, applies_doc_id AS i, sum(amount) AS amt,
                           (array_agg(doc_id ORDER BY occurred_at DESC, id DESC) FILTER (WHERE doc_type = 'MT'))[1] AS last_mt
                    FROM party_ledger
                    WHERE side = 'CUSTOMER' AND applies_doc_type = 'SV' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                    GROUP BY branch_id, counterparty_id, applies_doc_id
                ), docs AS (
                    SELECT own.*, own.amt + coalesce(app.amt, 0) AS open, app.last_mt
                    FROM own LEFT JOIN app ON app.branch_id = own.branch_id AND app.counterparty_id = own.counterparty_id AND app.i = own.doc_id
                )
                SELECT d.branch_id, d.doc_id, d.doc_number, o.waybill_number,
                       coalesce(s.sale_date, (d.at AT TIME ZONE 'Asia/Tashkent')::date) AS day, coalesce(s.due_date, d.due) AS due,
                       d.counterparty_id, c.name AS customer, c.kind,
                       coalesce(oa.operator_id, o.created_by) AS manager_id, m.full_name AS manager,
                       cp.posted_by AS cashier_id, k.full_name AS cashier,
                       t.driver_id, dr.full_name AS driver, o.payment_type,
                       coalesce(s.total, d.total, d.amt) AS total, d.open
                FROM docs d JOIN counterparty c ON c.id = d.counterparty_id
                LEFT JOIN sale s ON s.id = d.doc_id
                LEFT JOIN sales_order o ON o.id = s.order_id
                LEFT JOIN sale_operator_attr oa ON oa.sale_id = s.id
                LEFT JOIN employee m ON m.id = coalesce(oa.operator_id, o.created_by)
                LEFT JOIN customer_payment cp ON cp.id = d.last_mt
                LEFT JOIN employee k ON k.id = cp.posted_by
                LEFT JOIN trip t ON t.id = s.trip_id
                LEFT JOIN employee dr ON dr.id = t.driver_id
                WHERE d.open > 0 AND (s.id IS NULL OR s.status = 'POSTED') /*ZONE*/
                ORDER BY coalesce(s.due_date, d.due) NULLS LAST, d.at, d.doc_id
                LIMIT 500""".replace("/*ZONE*/", zone))
                .params(zoneParams)
                .param("b", scope)
                .query((rs, n) -> {
                    long branch = rs.getLong("branch_id");
                    if (!actor.canAccessBranch(branch)) {
                        return null;
                    }
                    java.sql.Date dueSql = rs.getDate("due");
                    LocalDate due = dueSql == null ? null : dueSql.toLocalDate();
                    int overdue = due == null ? 0 : (int) Math.max(0, ChronoUnit.DAYS.between(due, today));
                    if (overdueOnly && overdue == 0) {
                        return null;
                    }
                    return new WaybillDebt(branch, rs.getLong("doc_id"), rs.getString("doc_number"), rs.getString("waybill_number"),
                            rs.getDate("day").toLocalDate(), due, overdue, rs.getLong("counterparty_id"), rs.getString("customer"),
                            rs.getString("kind"), rs.getObject("manager_id", Long.class), rs.getString("manager"),
                            rs.getObject("cashier_id", Long.class), rs.getString("cashier"), rs.getObject("driver_id", Long.class),
                            rs.getString("driver"), rs.getString("payment_type"), new Money(rs.getBigDecimal("total")).toString(),
                            new Money(rs.getBigDecimal("open")).toString());
                })
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }
}
