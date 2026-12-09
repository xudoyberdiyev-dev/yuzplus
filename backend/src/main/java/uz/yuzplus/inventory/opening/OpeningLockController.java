package uz.yuzplus.inventory.opening;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * V5-3 (K2, egasi 09.12.2026): boshlangʻich qoldiqni filial boʻyicha «Yakunlash» — faqat Direktor (opening.lock). Yakunlangandan keyin
 * tovar va pul boshlangʻich qoldigʻi hujjatlari yaratilmaydi/oʻzgarmaydi (API — opening.locked, bazada — trigger V141). Tuzatish —
 * inventarizatsiya hujjati bilan.
 */
@RestController
@Tag(name = "opening", description = "Boshlangʻich qoldiq")
class OpeningLockController {

    public record OpeningLockStatus(long branchId, boolean locked, @Schema(nullable = true) Instant lockedAt,
            @Schema(nullable = true) String lockedBy, @Schema(description = "Yakunlanmagan qoralamalar (tovar + pul)") int drafts) {}

    public record OpeningLockRequest(@NotNull Long branchId) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final CurrentActor currentActor;

    OpeningLockController(JdbcClient jdbc, AuditLog audit, CurrentActor currentActor) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private long branch(Actor actor, Long requested) {
        Long b = requested != null ? requested : actor.branchId();
        if (b == null) {
            throw YuzplusException.badRequest("opening.branchRequired");
        }
        if (!actor.canAccessBranch(b)) {
            throw YuzplusException.notFound("error.notFound");
        }
        return b;
    }

    private OpeningLockStatus status(long b) {
        record Row(Instant lockedAt, String lockedBy) {}
        var row = jdbc.sql("""
                SELECT l.locked_at, e.full_name FROM opening_lock l JOIN employee e ON e.id = l.locked_by WHERE l.branch_id = :b""")
                .param("b", b)
                .query((rs, n) -> new Row(rs.getTimestamp(1).toInstant(), rs.getString(2)))
                .optional();
        int drafts = jdbc.sql("""
                SELECT (SELECT count(*) FROM opening_balance WHERE branch_id = :b AND status = 'DRAFT')
                     + (SELECT count(*) FROM opening_finance WHERE branch_id = :b AND status = 'DRAFT')""")
                .param("b", b)
                .query(Integer.class)
                .single();
        return new OpeningLockStatus(b, row.isPresent(), row.map(Row::lockedAt).orElse(null), row.map(Row::lockedBy).orElse(null), drafts);
    }

    @GetMapping("/api/opening-lock")
    @PreAuthorize("hasAnyAuthority('opening.list', 'opening.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Boshlangʻich qoldiq yakunlanganmi (filial boʻyicha)")
    OpeningLockStatus openingLockStatus(@RequestParam(required = false) Long branchId) {
        return status(branch(actor(), branchId));
    }

    @PostMapping("/api/opening-lock")
    @PreAuthorize("hasAuthority('opening.lock')")
    @Transactional
    @Operation(summary = "Boshlangʻich qoldiqni yakunlash (qulflash)",
            description = "Faqat Direktor. Qoralamalar boʻlsa — 409 opening.lockHasDrafts; allaqachon yakunlangan — 409 opening.locked.")
    OpeningLockStatus lockOpening(@Valid @RequestBody OpeningLockRequest r) {
        Actor actor = actor();
        long b = branch(actor, r.branchId());
        jdbc.sql("SELECT id FROM branch WHERE id = :b FOR UPDATE").param("b", b).query(Long.class).single();
        OpeningLockStatus st = status(b);
        if (st.locked()) {
            throw YuzplusException.conflict("opening.locked");
        }
        if (st.drafts() > 0) {
            throw YuzplusException.conflict("opening.lockHasDrafts", st.drafts());
        }
        jdbc.sql("INSERT INTO opening_lock (branch_id, locked_by) VALUES (:b, :e)").param("b", b).param("e", actor.employeeId()).update();
        audit.record(AuditEntry.of("opening.lock", "branch", b).change(null, Map.of("locked", true)));
        return status(b);
    }
}
