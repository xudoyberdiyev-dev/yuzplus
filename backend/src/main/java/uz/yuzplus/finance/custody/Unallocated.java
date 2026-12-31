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
 * V2-M4-4: «Taqsimlanmagan pullar» — mijozdan qabul qilingan, lekin hech bir qarz hujjatiga yopilmagan summa (qarz jurnalidagi ochiq qoldigʻi
 * manfiy hujjat: MT qoldigʻi, ortiqcha toʻlov va h.k.). Har hujjat alohida qator: qancha, necha kun turibdi, kim qabul qilgan, qaysi hisobga;
 * mijozning ochiq qarzi boʻlsa — avansni hisobga olish (AH) bilan yopish mumkin. Faqat oʻqish; maʼlumot qarz jurnalidan (PartyLedger qoidasi).
 */
@Service
class Unallocated {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    record UnallocatedMoney(long branchId, long customerId, String customer, String docType, long docId, String docNumber,
            @Schema(description = "Taqsimlanmagan summa (musbat)") String amount, LocalDate date, int days,
            @Schema(nullable = true, description = "Kim qabul qilgan (MT)") String acceptedBy,
            @Schema(nullable = true, description = "Qaysi hisobga (MT)") String account,
            @Schema(nullable = true, description = "MANUAL — kassada, DRIVER — haydovchidan (MT)") String source,
            @Schema(description = "Mijozning ochiq qarzi (0 — yoʻq); musbat boʻlsa avansni hisobga olish (AH) bilan yopish mumkin") String customerDebt) {}

    private final JdbcClient jdbc;
    private final ClientZoneScope zoneScope;

    Unallocated(JdbcClient jdbc, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.zoneScope = zoneScope;
    }

    /** Eng eskisi avval; minDays — shu kundan koʻp turganlari (boʻsh — hammasi); 500 tagacha. */
    @Transactional(readOnly = true)
    List<UnallocatedMoney> list(Actor actor, Long branchId, Integer minDays) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        // Filial filtri SQL’da (LIMIT dan oldin): bitta filialli xodim uchun — oʻz filiali
        Long scope = branchId != null || actor.allBranches() ? branchId : actor.branchId();
        LocalDate today = LocalDate.now(TASHKENT);
        // OK2: operator (clients.zoneOnly) — faqat oʻz zonasi mijozlari (Direktor, Kassir, Buxgalter — oʻzgarishsiz)
        Optional<Long> zoneOp = zoneScope.restrictedOperator();
        String zone = zoneOp.isPresent() ? " AND " + ClientZoneScope.predicate("d.counterparty_id") : "";
        Map<String, Object> zoneParams = zoneOp.isPresent() ? Map.of(ClientZoneScope.PARAM, zoneOp.get()) : Map.of();
        return jdbc.sql("""
                WITH own AS (
                    SELECT branch_id, counterparty_id, doc_type, doc_id, min(doc_number) AS doc_number, min(occurred_at) AS at, sum(amount) AS amt
                    FROM party_ledger
                    WHERE side = 'CUSTOMER' AND applies_doc_type IS NULL AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                    GROUP BY branch_id, counterparty_id, doc_type, doc_id
                ), app AS (
                    SELECT branch_id, counterparty_id, applies_doc_type AS t, applies_doc_id AS i, sum(amount) AS amt
                    FROM party_ledger
                    WHERE side = 'CUSTOMER' AND applies_doc_type IS NOT NULL AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                    GROUP BY branch_id, counterparty_id, applies_doc_type, applies_doc_id
                ), docs AS (
                    SELECT own.*, own.amt + coalesce(app.amt, 0) AS open
                    FROM own LEFT JOIN app ON app.branch_id = own.branch_id AND app.counterparty_id = own.counterparty_id
                                          AND app.t = own.doc_type AND app.i = own.doc_id
                ), debt AS (
                    SELECT branch_id, counterparty_id, sum(open) FILTER (WHERE open > 0) AS debt FROM docs GROUP BY branch_id, counterparty_id
                )
                SELECT d.branch_id, d.counterparty_id, c.name AS customer, d.doc_type, d.doc_id, d.doc_number, -d.open AS amount,
                       coalesce(cp.payment_date, (d.at AT TIME ZONE 'Asia/Tashkent')::date) AS day, coalesce(debt.debt, 0) AS customer_debt,
                       e.full_name AS accepted_by, a.name AS account, cp.source
                FROM docs d JOIN counterparty c ON c.id = d.counterparty_id
                LEFT JOIN debt ON debt.branch_id = d.branch_id AND debt.counterparty_id = d.counterparty_id
                LEFT JOIN customer_payment cp ON d.doc_type = 'MT' AND cp.id = d.doc_id
                LEFT JOIN employee e ON e.id = coalesce(cp.posted_by, cp.created_by)
                LEFT JOIN money_account a ON a.id = cp.account_id
                WHERE d.open < 0 /*ZONE*/
                ORDER BY d.at, d.doc_id
                LIMIT 500""".replace("/*ZONE*/", zone))
                .params(zoneParams)
                .param("b", scope)
                .query((rs, n) -> {
                    if (!actor.canAccessBranch(rs.getLong("branch_id"))) {
                        return null;
                    }
                    LocalDate day = rs.getDate("day").toLocalDate();
                    int days = (int) Math.max(0, ChronoUnit.DAYS.between(day, today));
                    if (minDays != null && days < minDays) {
                        return null;
                    }
                    return new UnallocatedMoney(rs.getLong("branch_id"), rs.getLong("counterparty_id"), rs.getString("customer"),
                            rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"), new Money(rs.getBigDecimal("amount")).toString(),
                            day, days, rs.getString("accepted_by"), rs.getString("account"), rs.getString("source"),
                            new Money(rs.getBigDecimal("customer_debt")).toString());
                })
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }
}
