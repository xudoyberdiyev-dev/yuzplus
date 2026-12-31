package uz.yuzplus.finance.debt;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * V2-M4-6 (1-qism): akt sverka eʼtirozi → «ochiq ish». Mijoz bilan akt «Farq bor» boʻlganda ish ochiladi (kim, qachon, bizdagi va
 * mijozdagi qoldiq, daʼvo, dalil); ish qoʻlda (natija majburiy) yoki akt imzolanganda avtomatik yopiladi. Qarz bu yerda oʻzgarmaydi.
 */
@Service
class ReconCases {

    enum Status { OPEN, RESOLVED }

    enum ResolvedHow { MANUAL, SIGNED }

    record ReconCase(long id, long branchId, long actId, String actNumber, LocalDate actFrom, LocalDate actTo, long customerId, String customer,
            @Schema(description = "Bizdagi qoldiq (akt oxiri)") String ourBalance,
            @Schema(description = "Mijoz aytgan qoldiq") String theirBalance,
            @Schema(description = "Farq: bizdagi − mijozdagi") String difference,
            @Schema(description = "Mijoz daʼvosi") String claim,
            @Schema(nullable = true, description = "Dalil (hujjat, xat, qoʻngʻiroq)") String evidence,
            Status status, @Schema(nullable = true) ResolvedHow resolvedHow, @Schema(nullable = true) String resolution,
            String openedBy, Instant openedAt, @Schema(nullable = true) String resolvedBy, @Schema(nullable = true) Instant resolvedAt,
            @Schema(description = "Ochiq turgan (yoki yopilgunicha turgan) kunlar") int days) {}

    private static final String SELECT = """
            SELECT k.id, k.branch_id, k.act_id, a.number, a.period_from, a.period_to, k.counterparty_id, c.name AS customer, k.our_balance,
                   k.their_balance, k.claim, k.evidence, k.status, k.resolved_how, k.resolution, o.full_name AS opened_by, k.opened_at,
                   r.full_name AS resolved_by, k.resolved_at,
                   (coalesce(k.resolved_at, now()) AT TIME ZONE 'Asia/Tashkent')::date - (k.opened_at AT TIME ZONE 'Asia/Tashkent')::date AS days
            FROM recon_case k JOIN reconciliation_act a ON a.id = k.act_id JOIN counterparty c ON c.id = k.counterparty_id
                 JOIN employee o ON o.id = k.opened_by LEFT JOIN employee r ON r.id = k.resolved_by
            """;

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final ClientZoneScope zoneScope;

    ReconCases(JdbcClient jdbc, AuditLog audit, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.zoneScope = zoneScope;
    }

    /** Akt «Farq bor» boʻldi: ochiq ish boʻlmasa — ochiladi (akt holati bilan bitta tranzaksiyada). */
    @Transactional(propagation = Propagation.MANDATORY)
    void onDiff(Actor actor, long actId, long branchId, long customerId, BigDecimal ours, BigDecimal theirs, String claim, String evidence) {
        Long id = jdbc.sql("""
                INSERT INTO recon_case (branch_id, act_id, counterparty_id, our_balance, their_balance, claim, evidence, opened_by)
                SELECT :b, :a, :c, :o, :t, :cl, :ev, :by
                WHERE NOT EXISTS (SELECT 1 FROM recon_case WHERE act_id = :a AND status = 'OPEN')
                RETURNING id""")
                .param("b", branchId).param("a", actId).param("c", customerId).param("o", ours).param("t", theirs)
                .param("cl", claim).param("ev", evidence).param("by", actor.employeeId())
                .query(Long.class)
                .optional()
                .orElse(null);
        if (id != null) {
            audit.record(AuditEntry.of("recon.caseOpened", "reconciliation_act", actId)
                    .change(Map.of(), Map.of("case", id, "theirBalance", new Money(theirs).toString(), "claim", claim)), actor);
        }
    }

    /** Akt imzolandi: ochiq ish avtomatik yopiladi. */
    @Transactional(propagation = Propagation.MANDATORY)
    void onSigned(Actor actor, long actId) {
        jdbc.sql("""
                UPDATE recon_case SET status = 'RESOLVED', resolved_how = 'SIGNED', resolved_by = :by, resolved_at = now()
                WHERE act_id = :a AND status = 'OPEN'""")
                .param("by", actor.employeeId()).param("a", actId)
                .update();
    }

    /** Eng eskisi avval; status boʻsh — hammasi; 500 tagacha. */
    @Transactional(readOnly = true)
    List<ReconCase> list(Actor actor, Long branchId, Status status) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        Long scope = branchId != null || actor.allBranches() ? branchId : actor.branchId();
        // OK2: zona cheklovi — faqat oʻz zonasidagi mijozlar eʼtirozlari
        Long zoneOp = zoneScope.restrictedOperator().orElse(null);
        return jdbc.sql(SELECT + """
                WHERE (CAST(:b AS BIGINT) IS NULL OR k.branch_id = :b) AND (CAST(:s AS VARCHAR) IS NULL OR k.status = :s)%s
                ORDER BY k.status, k.opened_at, k.id
                LIMIT 500""".formatted(zoneOp == null ? "" : " AND " + ClientZoneScope.predicate("k.counterparty_id")))
                .param("b", scope)
                .param(ClientZoneScope.PARAM, zoneOp)
                .param("s", status == null ? null : status.name())
                .query((rs, n) -> row(rs))
                .list()
                .stream()
                .filter(k -> actor.canAccessBranch(k.branchId()))
                .toList();
    }

    /** Ishni qoʻlda yopish: natija majburiy (nima aniqlandi, qanday hal qilindi), bir marta. */
    @Transactional
    ReconCase resolve(Actor actor, long id, String resolution) {
        ReconCase k = jdbc.sql(SELECT + " WHERE k.id = :i FOR UPDATE OF k").param("i", id).query((rs, n) -> row(rs)).optional()
                .filter(x -> actor.canAccessBranch(x.branchId()) && zoneScope.visible(x.customerId())) // OK2
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        String text = resolution == null || resolution.isBlank() ? null : resolution.strip();
        if (text == null) {
            throw YuzplusException.badRequest("recon.caseResolutionRequired");
        }
        if (k.status() != Status.OPEN) {
            throw YuzplusException.conflict("recon.caseResolved");
        }
        jdbc.sql("""
                UPDATE recon_case SET status = 'RESOLVED', resolved_how = 'MANUAL', resolution = :r, resolved_by = :by, resolved_at = now()
                WHERE id = :i""")
                .param("r", text).param("by", actor.employeeId()).param("i", id)
                .update();
        audit.record(AuditEntry.of("recon.caseResolved", "reconciliation_act", k.actId())
                .change(Map.of("case", id, "status", Status.OPEN.name()), Map.of("case", id, "status", Status.RESOLVED.name()))
                .withReason(text), actor);
        return jdbc.sql(SELECT + " WHERE k.id = :i").param("i", id).query((rs, n) -> row(rs)).single();
    }

    private static ReconCase row(java.sql.ResultSet rs) throws java.sql.SQLException {
        BigDecimal ours = rs.getBigDecimal("our_balance");
        BigDecimal theirs = rs.getBigDecimal("their_balance");
        String how = rs.getString("resolved_how");
        java.sql.Timestamp resolvedAt = rs.getTimestamp("resolved_at");
        return new ReconCase(rs.getLong("id"), rs.getLong("branch_id"), rs.getLong("act_id"), rs.getString("number"),
                rs.getDate("period_from").toLocalDate(), rs.getDate("period_to").toLocalDate(), rs.getLong("counterparty_id"),
                rs.getString("customer"), new Money(ours).toString(), new Money(theirs).toString(), new Money(ours.subtract(theirs)).toString(),
                rs.getString("claim"), rs.getString("evidence"), Status.valueOf(rs.getString("status")),
                how == null ? null : ResolvedHow.valueOf(how), rs.getString("resolution"), rs.getString("opened_by"),
                rs.getTimestamp("opened_at").toInstant(), rs.getString("resolved_by"), resolvedAt == null ? null : resolvedAt.toInstant(),
                rs.getInt("days"));
    }
}
