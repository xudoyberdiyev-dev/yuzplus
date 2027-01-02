package uz.yuzplus.catalog.counterparty;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.ManagerAssignRequest;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * V2-M2 «Masʼul menejer»: mijozdagi bitta «masʼul» maydoni (yangi rol emas). Masʼul — istalgan faol xodim (operator ham), lekin
 * faqat biriktirayotgan xodim koʻra oladigan filial doirasidan (xodimlar tanlovi {@code /api/employee-lookup} bilan bir xil qoida).
 * Har oʻzgarish auditga ({@code counterparty.manager}) yoziladi; xodim ruxsatlari oʻzgarmaydi.
 */
@Service
class CounterpartyManagers {

    private final JdbcClient jdbc;
    private final AuditLog audit;

    CounterpartyManagers(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /**
     * Masʼul boʻla oladigan xodim: shu kompaniyada (sxemada), faol va biriktiruvchining filial doirasida yoki «barcha filiallar»
     * xodimi (belgi, rol doirasi «all», Direktor / Bosh administrator — {@code Employees.ALL_BRANCHES_SQL} bilan bir xil).
     */
    void requireAssignable(Actor actor, Long employeeId) {
        if (employeeId == null) {
            return;
        }
        // FOR SHARE: tranzaksiya tugaguncha xodim holati oʻzgarmaydi (parallel bloklash bilan kelishilgan)
        boolean ok = jdbc.sql("""
                SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e AND e.status = 'ACTIVE'
                  AND (:all OR e.branch_id = :b OR e.all_branches OR r.scope = 'all' OR r.code IN ('DIRECTOR', 'ADMIN'))
                FOR SHARE OF e""")
                .param("e", employeeId)
                .param("all", actor.allBranches())
                .param("b", actor.branchId() == null ? -1L : actor.branchId())
                .query(Long.class)
                .optional()
                .isPresent();
        if (!ok) {
            throw YuzplusException.badRequest("counterparty.managerInvalid");
        }
    }

    /** Bitta mijoz (karta): ruxsat va koʻrinish controllerda tekshirilgan. */
    @Transactional
    void setOne(Actor actor, long counterpartyId, Long employeeId) {
        // Qiymat NULL boʻlishi mumkin — optional() uni «topilmadi» deb oladi, shuning uchun oʻram ichida
        record Current(Long manager) {}
        // Barcha filiallarni koʻrmaydigan xodim — faqat oʻz filialida sharti bor mijoz (ommaviy biriktirish bilan bir xil doira);
        // aks holda 404: mijoz mavjudligi oshkor qilinmaydi
        Long before = jdbc.sql("SELECT c.manager_employee_id FROM counterparty c WHERE c.id = :id"
                        + " AND (:all OR EXISTS (SELECT 1 FROM counterparty_branch_terms ab WHERE ab.counterparty_id = c.id"
                        + " AND ab.branch_id = :ab)) FOR NO KEY UPDATE")
                .param("id", counterpartyId)
                .param("all", actor.allBranches())
                .param("ab", actor.branchId() == null ? -1L : actor.branchId())
                .query((rs, n) -> new Current(rs.getObject("manager_employee_id", Long.class)))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"))
                .manager();
        requireAssignable(actor, employeeId);
        if (java.util.Objects.equals(before, employeeId)) {
            return;
        }
        jdbc.sql("UPDATE counterparty SET manager_employee_id = :m, updated_at = now() WHERE id = :id")
                .param("m", employeeId)
                .param("id", counterpartyId)
                .update();
        record(counterpartyId, before, employeeId, "CARD");
    }

    /**
     * Ommaviy biriktirish / oʻtkazish. Doira har doim xodimning filial doirasi bilan toraytiriladi: barcha filiallarni
     * koʻrmaydigan xodim — faqat oʻz filialida sharti bor mijozlar; zonaga cheklangan operator — faqat oʻz zonalari mijozlari.
     * {@code dryRun} — faqat soni (tasdiqlashdan oldin koʻrsatish uchun).
     */
    @Transactional
    int assign(Actor actor, ManagerAssignRequest r, Long zoneOperator) {
        requireAssignable(actor, r.employeeId());
        StringBuilder where = new StringBuilder(" WHERE c.is_customer");
        Map<String, Object> p = new HashMap<>();
        if (!actor.allBranches()) {
            where.append(" AND EXISTS (SELECT 1 FROM counterparty_branch_terms ab WHERE ab.counterparty_id = c.id AND ab.branch_id = :ab)");
            p.put("ab", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (zoneOperator != null) {
            where.append(" AND ").append(ClientZoneScope.predicate("c.id"));
            p.put(ClientZoneScope.PARAM, zoneOperator);
        }
        switch (r.scope()) {
            case ALL -> { }
            case BRANCH -> {
                if (r.branchId() == null) {
                    throw YuzplusException.badRequest("counterparty.managerScope");
                }
                if (!actor.canAccessBranch(r.branchId())) {
                    throw YuzplusException.forbidden("auth.forbidden");
                }
                where.append(" AND EXISTS (SELECT 1 FROM counterparty_branch_terms sb WHERE sb.counterparty_id = c.id AND sb.branch_id = :sb)");
                p.put("sb", r.branchId());
            }
            case ZONE -> {
                if (r.zoneId() == null) {
                    throw YuzplusException.badRequest("counterparty.managerScope");
                }
                long zoneBranch = jdbc.sql("SELECT branch_id FROM sales_zone WHERE id = :z")
                        .param("z", r.zoneId())
                        .query(Long.class)
                        .optional()
                        .filter(actor::canAccessBranch)
                        .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
                where.append(" AND EXISTS (SELECT 1 FROM counterparty_branch_terms sz WHERE sz.counterparty_id = c.id AND sz.branch_id = :zb"
                        + " AND sz.sales_zone_id = :z)");
                p.put("z", r.zoneId());
                p.put("zb", zoneBranch);
            }
            case SELECTED -> {
                List<Long> ids = r.ids() == null ? List.of() : r.ids().stream().filter(java.util.Objects::nonNull).distinct().toList();
                if (ids.isEmpty()) {
                    throw YuzplusException.badRequest("counterparty.managerScope");
                }
                where.append(" AND c.id IN (:ids)");
                p.put("ids", ids);
            }
            case FROM_EMPLOYEE -> {
                if (r.fromEmployeeId() == null) {
                    throw YuzplusException.badRequest("counterparty.managerScope");
                }
                where.append(" AND c.manager_employee_id = :from");
                p.put("from", r.fromEmployeeId());
            }
        }
        if (Boolean.TRUE.equals(r.onlyUnassigned()) && r.scope() != CounterpartyModels.ManagerScope.FROM_EMPLOYEE) {
            where.append(" AND c.manager_employee_id IS NULL");
        }
        where.append(" AND c.manager_employee_id IS DISTINCT FROM CAST(:to AS BIGINT)");
        p.put("to", r.employeeId());
        if (Boolean.TRUE.equals(r.dryRun())) {
            // Oldindan koʻrish: xuddi shu doira va ruxsat, hech narsa yozilmaydi
            return jdbc.sql("SELECT count(*) FROM counterparty c" + where).params(p).query(Long.class).single().intValue();
        }
        record Changed(long id, Long before) {}
        List<Changed> changed = jdbc.sql("""
                WITH sel AS (SELECT c.id, c.manager_employee_id AS before FROM counterparty c""" + where + """
                 ORDER BY c.id FOR NO KEY UPDATE OF c)
                UPDATE counterparty u SET manager_employee_id = CAST(:to AS BIGINT), updated_at = now()
                FROM sel WHERE u.id = sel.id
                RETURNING u.id, sel.before""")
                .params(p)
                .query((rs, n) -> new Changed(rs.getLong("id"), rs.getObject("before", Long.class)))
                .list();
        for (Changed c : changed) {
            record(c.id(), c.before(), r.employeeId(), r.scope().name());
        }
        return changed.size();
    }

    private void record(long counterpartyId, Long before, Long after, String scope) {
        Map<String, Object> was = new LinkedHashMap<>();
        was.put("managerId", before);
        Map<String, Object> now = new LinkedHashMap<>();
        now.put("managerId", after);
        now.put("scope", scope);
        audit.record(AuditEntry.of("counterparty.manager", "counterparty", counterpartyId).change(was, now));
    }
}
