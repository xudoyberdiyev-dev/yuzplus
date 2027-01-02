package uz.yuzplus.catalog.saleszone;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.BranchStaff;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * OK1 (egasi 01.12.2026): zona → operator biriktirish. 1 zona = 1 operator (bir operatorda bir nechta zona mumkin).
 * Faqat Direktor ({@code salesZones.assign}). Muddatli vaqtincha oʻtkazish (dan–gacha) — oʻsha davr savdosi vaqtincha egaga
 * yoziladi. Tarix faqat qoʻshiladi ({@code sales_zone_operator}), audit.
 */
@RestController
@RequestMapping("/api/sales-zones")
@Tag(name = "sales-zones", description = "Savdo zonalari")
class SalesZoneOperatorController {

    private static final String ASSIGN = "hasAuthority('salesZones.assign')";
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    record ZoneOperatorRow(long id, String kind, @Schema(nullable = true) Long employeeId, @Schema(nullable = true) String employee,
            LocalDate validFrom, @Schema(nullable = true) LocalDate validTo, @Schema(nullable = true) String note, boolean cancelled,
            String createdBy, java.time.Instant createdAt) {}

    record OwnerRequest(@Schema(nullable = true, description = "null — operator olib tashlanadi") Long employeeId,
            @Schema(nullable = true, description = "Bo'sh — bugundan") LocalDate validFrom,
            @Schema(nullable = true) @Size(max = 300) String note) {}

    record TempRequest(@NotNull(message = "{validation.required}") Long employeeId,
            @NotNull(message = "{validation.required}") LocalDate validFrom,
            @NotNull(message = "{validation.required}") LocalDate validTo,
            @Schema(nullable = true) @Size(max = 300) String note) {}

    record ZoneOperatorOption(long id, String name, @Schema(nullable = true) String branch) {}

    @Schema(description = "Zonasiz yoki operatorsiz mijozlar soni (Direktor ogohlantirishi)")
    record UnassignedInfo(long withoutZone, long zoneWithoutOperator) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final CurrentActor currentActor;

    SalesZoneOperatorController(JdbcClient jdbc, AuditLog audit, CurrentActor currentActor) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static LocalDate today() {
        return LocalDate.now(TASHKENT);
    }

    @GetMapping("/{id}/operators")
    @PreAuthorize("hasAnyAuthority('salesZones.view', 'salesZones.edit', 'salesZones.assign')")
    @Transactional(readOnly = true)
    @Operation(summary = "Zona operatorlari tarixi (yangilari birinchi)")
    List<ZoneOperatorRow> history(@PathVariable long id) {
        zone(id);
        return jdbc.sql("""
                SELECT o.id, o.kind, o.employee_id, e.full_name AS employee, o.valid_from, o.valid_to, o.note,
                       EXISTS (SELECT 1 FROM sales_zone_operator c WHERE c.kind = 'CANCEL' AND c.cancels_id = o.id) AS cancelled,
                       cb.full_name AS created_by, o.created_at
                FROM sales_zone_operator o LEFT JOIN employee e ON e.id = o.employee_id JOIN employee cb ON cb.id = o.created_by
                WHERE o.zone_id = :z AND o.kind <> 'CANCEL' ORDER BY o.id DESC LIMIT 200""")
                .param("z", id)
                .query((rs, n) -> new ZoneOperatorRow(rs.getLong("id"), rs.getString("kind"), rs.getObject("employee_id", Long.class),
                        rs.getString("employee"), rs.getDate("valid_from").toLocalDate(),
                        rs.getDate("valid_to") == null ? null : rs.getDate("valid_to").toLocalDate(), rs.getString("note"),
                        rs.getBoolean("cancelled"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @GetMapping("/operator-options")
    @PreAuthorize(ASSIGN)
    @Transactional(readOnly = true)
    @Operation(summary = "Biriktirish uchun operatorlar", description = "Faol, rolida orders.create bor xodimlar (Direktor doirasida).")
    List<ZoneOperatorOption> options() {
        Actor a = actor();
        return jdbc.sql(BranchStaff.sql("""
                SELECT e.id, e.full_name, b.name FROM employee e JOIN role r ON r.id = e.role_id LEFT JOIN branch b ON b.id = e.branch_id
                WHERE e.status = 'ACTIVE' AND r.code <> 'DIRECTOR'
                  AND EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = r.id AND rp.permission_key = 'orders.create')
                  AND (:all OR e.branch_id = :own OR {ALL_BRANCHES})
                ORDER BY e.full_name"""))
                .param("all", a.allBranches())
                .param("own", a.branchId() == null ? -1L : a.branchId())
                .query((rs, n) -> new ZoneOperatorOption(rs.getLong(1), rs.getString(2), rs.getString(3)))
                .list();
    }

    @PostMapping("/{id}/owner")
    @PreAuthorize(ASSIGN)
    @Transactional
    @Operation(summary = "Zonaga doimiy operator biriktirish", description = "Tarixga yoziladi; employeeId null — olib tashlash.")
    List<ZoneOperatorRow> owner(@PathVariable long id, @Valid @RequestBody OwnerRequest r) {
        long branch = zoneForUpdate(id);
        LocalDate from = r.validFrom() == null ? today() : r.validFrom();
        if (r.employeeId() != null) {
            checkOperator(r.employeeId(), branch);
        }
        Long before = jdbc.sql("SELECT sales_zone_operator_on(:z, :d)").param("z", id).param("d", java.sql.Date.valueOf(from))
                .query(Long.class).optional().orElse(null);
        insert(id, "OWNER", r.employeeId(), from, null, null, r.note());
        Map<String, Object> after = new HashMap<>();
        after.put("employeeId", r.employeeId());
        after.put("validFrom", from.toString());
        Map<String, Object> was = new HashMap<>();
        was.put("employeeId", before);
        audit.record(AuditEntry.of("salesZone.owner", "sales_zone", id).change(was, after).withReason(r.note()));
        return history(id);
    }

    @PostMapping("/{id}/temp")
    @PreAuthorize(ASSIGN)
    @Transactional
    @Operation(summary = "Zonani muddatli vaqtincha boshqa operatorga oʻtkazish", description = "Masalan taʼtil: dan–gacha savdo shu operatorga yoziladi.")
    List<ZoneOperatorRow> temp(@PathVariable long id, @Valid @RequestBody TempRequest r) {
        long branch = zoneForUpdate(id);
        if (r.validTo().isBefore(r.validFrom())) {
            throw YuzplusException.badRequest("salesZone.tempRange");
        }
        checkOperator(r.employeeId(), branch);
        insert(id, "TEMP", r.employeeId(), r.validFrom(), r.validTo(), null, r.note());
        Map<String, Object> after = new HashMap<>();
        after.put("employeeId", r.employeeId());
        after.put("validFrom", r.validFrom().toString());
        after.put("validTo", r.validTo().toString());
        audit.record(AuditEntry.of("salesZone.temp", "sales_zone", id).change(null, after).withReason(r.note()));
        return history(id);
    }

    @PostMapping("/{id}/operators/{rowId}/cancel")
    @PreAuthorize(ASSIGN)
    @Transactional
    @Operation(summary = "Vaqtincha oʻtkazishni bekor qilish")
    List<ZoneOperatorRow> cancel(@PathVariable long id, @PathVariable long rowId) {
        zoneForUpdate(id);
        boolean ok = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM sales_zone_operator o WHERE o.id = :r AND o.zone_id = :z AND o.kind = 'TEMP'
                               AND NOT EXISTS (SELECT 1 FROM sales_zone_operator c WHERE c.kind = 'CANCEL' AND c.cancels_id = o.id))""")
                .param("r", rowId).param("z", id).query(Boolean.class).single();
        if (!ok) {
            throw YuzplusException.notFound("error.notFound");
        }
        insert(id, "CANCEL", null, today(), null, rowId, null);
        audit.record(AuditEntry.of("salesZone.tempCancel", "sales_zone", id).change(Map.of("tempId", rowId), null));
        return history(id);
    }

    @GetMapping("/unassigned")
    @PreAuthorize("hasAnyAuthority('salesZones.assign', 'kpi.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Zonasiz mijozlar (Direktor ogohlantirishi)", description = "Faol mijozlar: hech bir filialda zona yoʻq / zonasi bor, lekin bugun operatori yoʻq.")
    UnassignedInfo unassigned() {
        Actor a = actor();
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE NOT EXISTS (SELECT 1 FROM counterparty_branch_terms t WHERE t.counterparty_id = c.id
                                                           AND t.sales_zone_id IS NOT NULL AND (:all OR t.branch_id = :own))) AS no_zone,
                       count(*) FILTER (WHERE EXISTS (SELECT 1 FROM counterparty_branch_terms t WHERE t.counterparty_id = c.id
                                                       AND t.sales_zone_id IS NOT NULL AND (:all OR t.branch_id = :own))
                                          AND NOT EXISTS (SELECT 1 FROM counterparty_branch_terms t WHERE t.counterparty_id = c.id
                                                          AND t.sales_zone_id IS NOT NULL
                                                          AND sales_zone_operator_on(t.sales_zone_id, (now() AT TIME ZONE 'Asia/Tashkent')::date) IS NOT NULL)) AS no_op
                FROM counterparty c WHERE c.is_customer AND c.active AND NOT c.blocked""")
                .param("all", a.allBranches())
                .param("own", a.branchId() == null ? -1L : a.branchId())
                .query((rs, n) -> new UnassignedInfo(rs.getLong(1), rs.getLong(2)))
                .single();
    }

    private long insert(long zone, String kind, Long employee, LocalDate from, LocalDate to, Long cancels, String note) {
        return jdbc.sql("""
                INSERT INTO sales_zone_operator (zone_id, kind, employee_id, valid_from, valid_to, cancels_id, note, created_by)
                VALUES (:z, :k, :e, :f, :t, :c, :n, :by) RETURNING id""")
                .param("z", zone)
                .param("k", kind)
                .param("e", employee)
                .param("f", java.sql.Date.valueOf(from))
                .param("t", to == null ? null : java.sql.Date.valueOf(to))
                .param("c", cancels)
                .param("n", note == null || note.isBlank() ? null : note.strip())
                .param("by", actor().employeeId())
                .query(Long.class)
                .single();
    }

    /** Operator: faol, rolida orders.create bor, zona filialiga tegishli (yoki «Barcha filiallar»). */
    private void checkOperator(long employeeId, long branchId) {
        boolean ok = jdbc.sql(BranchStaff.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e JOIN role r ON r.id = e.role_id
                               WHERE e.id = :e AND e.status = 'ACTIVE' AND (e.branch_id = :b OR {ALL_BRANCHES})
                                 AND EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = r.id AND rp.permission_key = 'orders.create'))"""))
                .param("e", employeeId)
                .param("b", branchId)
                .query(Boolean.class)
                .single();
        if (!ok) {
            throw YuzplusException.badRequest("salesZone.operatorInvalid");
        }
    }

    private long zone(long id) {
        long branch = jdbc.sql("SELECT branch_id FROM sales_zone WHERE id = :id").param("id", id).query(Long.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!actor().canAccessBranch(branch)) {
            throw YuzplusException.notFound("error.notFound");
        }
        return branch;
    }

    /** Zona qatori qulflanadi (parallel biriktirishlar ketma-ket). */
    private long zoneForUpdate(long id) {
        long branch = zone(id);
        jdbc.sql("SELECT id FROM sales_zone WHERE id = :id FOR UPDATE").param("id", id).query(Long.class).single();
        return branch;
    }
}
