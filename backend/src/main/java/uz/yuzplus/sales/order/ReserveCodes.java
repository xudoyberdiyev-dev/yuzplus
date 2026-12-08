package uz.yuzplus.sales.order;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveCode;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveCodeFilter;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveCodePage;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveGroup;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveGroupCode;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveGroupKey;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveGroupPage;
import uz.yuzplus.sales.order.ReserveCodeModels.ReserveStatus;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/**
 * O10c «Zaxira kodlar»: «Zaxira kodlarga» egali buyurtmalar yetkazilganda tushgan markirovka kodlari.
 * Holat: Zaxirada → Ishlatildi / Hisobdan chiqarildi (izoh bilan, bir marta, audit). Filial filtri serverda.
 */
@Service
class ReserveCodes {

    private static final int MAX_BULK = ReserveCodeModels.MAX_BULK;
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final AuditLog audit;

    ReserveCodes(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    private static final String SELECT = """
            SELECT z.id, z.status, z.coverage, z.note, z.created_at, z.changed_at, ch.full_name AS changed_by, b.name AS branch,
                   coalesce(m.scanned_raw, m.raw) AS scanned, m.raw, m.gtin, m.serial, m.batch_no, coalesce(m.expiry_date, bt.expiry_date) AS expiry,
                   m.kind, p.id AS product_id, p.name AS product, o.id AS order_id, o.number AS order_number, c.name AS customer
            """;

    private static final String FROM = """
             FROM reserve_code z JOIN sales_order_mark m ON m.id = z.mark_id JOIN sales_order o ON o.id = m.order_id
            JOIN sales_order_line l ON l.id = m.line_id JOIN product p ON p.id = l.product_id JOIN batch bt ON bt.id = m.batch_id
            JOIN counterparty c ON c.id = o.customer_id JOIN branch b ON b.id = z.branch_id LEFT JOIN employee ch ON ch.id = z.changed_by
            """;

    private static String where(Actor actor, ReserveCodeFilter f, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(" WHERE true");
        if (!actor.allBranches()) {
            where.append(" AND z.branch_id = :branch");
            params.put("branch", actor.branchId());
        } else if (f.branchId() != null) {
            where.append(" AND z.branch_id = :branch");
            params.put("branch", f.branchId());
        }
        if (f.productId() != null) {
            where.append(" AND p.id = :product");
            params.put("product", f.productId());
        }
        if (f.status() != null) {
            where.append(" AND z.status = :status");
            params.put("status", f.status().name());
        }
        if (f.from() != null) {
            where.append(" AND z.created_at >= :from");
            params.put("from", Timestamp.from(f.from().atStartOfDay(TASHKENT).toInstant()));
        }
        if (f.to() != null) {
            where.append(" AND z.created_at < :to");
            params.put("to", Timestamp.from(f.to().plusDays(1).atStartOfDay(TASHKENT).toInstant()));
        }
        if (f.coverage() != null) {
            where.append(" AND z.coverage = :coverage");
            params.put("coverage", f.coverage().name());
        }
        if (f.q() != null && !f.q().isBlank()) {
            where.append(" AND (m.gtin LIKE :q OR upper(m.serial) LIKE :q OR upper(m.batch_no) LIKE :q OR o.number LIKE :q OR upper(p.name) LIKE :q)");
            params.put("q", "%" + f.q().strip().toUpperCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        return where.toString();
    }

    @Transactional(readOnly = true)
    ReserveCodePage list(Actor actor, ReserveCodeFilter f, int page, int size) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = where(actor, f, params);
        long total = jdbc.sql("SELECT count(*)" + FROM + where).params(params).query(Long.class).single();
        Map<String, Long> counts = statusCounts(actor, f);
        List<ReserveCode> items = jdbc.sql(SELECT + FROM + where + " ORDER BY z.created_at DESC, z.id DESC LIMIT :lim OFFSET :off")
                .params(params)
                .param("lim", size)
                .param("off", (long) page * size)
                .query((rs, n) -> code(rs)).list();
        return new ReserveCodePage(items, total, page, size, counts.getOrDefault("IN_RESERVE", 0L), counts.getOrDefault("USED", 0L),
                counts.getOrDefault("WRITTEN_OFF", 0L));
    }

    private Map<String, Long> statusCounts(Actor actor, ReserveCodeFilter f) {
        record Count(String status, long n) {}
        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, Object> p2 = new LinkedHashMap<>();
        String whereNoStatus = where(actor, new ReserveCodeFilter(f.branchId(), f.productId(), null, f.from(), f.to(), f.q(), f.coverage()), p2);
        jdbc.sql("SELECT z.status, count(*) AS n" + FROM + whereNoStatus + " GROUP BY z.status").params(p2)
                .query((rs, n) -> new Count(rs.getString("status"), rs.getLong("n"))).list()
                .forEach(c -> counts.put(c.status(), c.n()));
        return counts;
    }

    private static ReserveCode code(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ReserveCode(rs.getLong("id"), ReserveStatus.valueOf(rs.getString("status")), rs.getString("scanned"),
                        rs.getString("raw"), rs.getString("gtin"), rs.getString("serial"), rs.getLong("product_id"), rs.getString("product"),
                        rs.getString("batch_no"), rs.getDate("expiry") == null ? null : rs.getDate("expiry").toLocalDate(),
                        MarkingModels.MarkKind.ofDb(rs.getString("kind")), rs.getLong("order_id"),
                        rs.getString("order_number"), rs.getString("customer"), rs.getString("branch"), instant(rs.getTimestamp("created_at")),
                        instant(rs.getTimestamp("changed_at")), rs.getString("changed_by"), rs.getString("note"),
                        ReserveCodeModels.ReserveCoverage.valueOf(rs.getString("coverage")));
    }

    /** «Ishlatildi deb belgilash» / «Hisobdan chiqarish» — faqat «Zaxirada» dan, izoh bilan. */
    @Transactional
    void close(Actor actor, long id, ReserveStatus to, String note) {
        if (to == ReserveStatus.IN_RESERVE) {
            throw YuzplusException.badRequest("validation.failed");
        }
        record Head(long branchId, String status) {}
        Head h = jdbc.sql("SELECT branch_id, status FROM reserve_code WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("branch_id"), rs.getString("status")))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!ReserveStatus.IN_RESERVE.name().equals(h.status())) {
            throw YuzplusException.conflict("zcodes.closed");
        }
        jdbc.sql("UPDATE reserve_code SET status = :s, note = :n, changed_by = :by, changed_at = now() WHERE id = :id")
                .param("s", to.name())
                .param("n", note.strip())
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of(to == ReserveStatus.USED ? "zcode.used" : "zcode.writtenOff", "reserve_code", id)
                .change(Map.of("status", ReserveStatus.IN_RESERVE.name()), Map.of("status", to.name()))
                .withReason(note.strip()));
    }

    private static final String GROUP_COLS = "p.id, p.name, coalesce(m.batch_no, ''), o.id, o.number, c.name, b.name";

    /** T8-3: dori + seriya + buyurtma bo'yicha guruhlar (filtrlar kodlarga qo'llanadi). */
    @Transactional(readOnly = true)
    ReserveGroupPage groups(Actor actor, ReserveCodeFilter f, int page, int size) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = where(actor, f, params);
        long total = jdbc.sql("SELECT count(*) FROM (SELECT 1" + FROM + where + " GROUP BY " + GROUP_COLS + ") g")
                .params(params).query(Long.class).single();
        Map<String, Long> counts = statusCounts(actor, f);
        List<ReserveGroup> items = jdbc.sql("""
                        SELECT p.id AS product_id, p.name AS product, coalesce(m.batch_no, '') AS batch, o.id AS order_id, o.number AS order_number,
                               c.name AS customer, b.name AS branch, count(*) AS total,
                               count(*) FILTER (WHERE z.status = 'IN_RESERVE') AS in_reserve,
                               count(*) FILTER (WHERE z.status = 'USED') AS used,
                               count(*) FILTER (WHERE z.status = 'WRITTEN_OFF') AS written_off,
                               max(z.created_at) AS created_at
                        """ + FROM + where + " GROUP BY " + GROUP_COLS
                        + " ORDER BY max(z.created_at) DESC, o.id DESC, p.name, 3 LIMIT :lim OFFSET :off")
                .params(params)
                .param("lim", size)
                .param("off", (long) page * size)
                .query((rs, n) -> new ReserveGroup(rs.getLong("product_id"), rs.getString("product"), rs.getString("batch"),
                        rs.getLong("order_id"), rs.getString("order_number"), rs.getString("customer"), rs.getString("branch"),
                        rs.getLong("total"), rs.getLong("in_reserve"), rs.getLong("used"), rs.getLong("written_off"),
                        instant(rs.getTimestamp("created_at"))))
                .list();
        return new ReserveGroupPage(items, total, page, size, counts.getOrDefault("IN_RESERVE", 0L), counts.getOrDefault("USED", 0L),
                counts.getOrDefault("WRITTEN_OFF", 0L));
    }

    /** Guruh ichidagi kodlar (filial filtri bilan; holat ixtiyoriy). */
    @Transactional(readOnly = true)
    List<ReserveGroupCode> groupCodes(Actor actor, ReserveGroupKey key, ReserveStatus status) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = where(actor, new ReserveCodeFilter(null, key.productId(), status, null, null, null, null), params)
                + " AND o.id = :order AND coalesce(m.batch_no, '') = :batch";
        params.put("order", key.orderId());
        params.put("batch", key.batch());
        return jdbc.sql("SELECT z.id, z.status, m.gtin, m.serial, coalesce(m.scanned_raw, m.raw) AS scanned" + FROM + where
                        + " ORDER BY m.serial, z.id LIMIT " + MAX_BULK)
                .params(params)
                .query((rs, n) -> new ReserveGroupCode(rs.getLong("id"), ReserveStatus.valueOf(rs.getString("status")), rs.getString("gtin"),
                        rs.getString("serial"), rs.getString("scanned")))
                .list();
    }

    /**
     * Tanlovni kod id'lariga yoyadi: alohida kodlar (filialdan tashqarisi — 404) + guruhlarning «Zaxirada» dagi kodlari.
     * Natija — tartiblangan, takrorlarsiz.
     */
    private List<Long> resolve(Actor actor, List<Long> ids, List<ReserveGroupKey> groups) {
        java.util.TreeSet<Long> all = new java.util.TreeSet<>();
        if (ids != null && !ids.isEmpty()) {
            java.util.Set<Long> wanted = new java.util.TreeSet<>(ids);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("ids", wanted);
            if (!actor.allBranches()) {
                p.put("b", actor.branchId());
            }
            List<Long> visible = jdbc.sql("SELECT id FROM reserve_code WHERE id IN (:ids)" + (actor.allBranches() ? "" : " AND branch_id = :b"))
                    .params(p)
                    .query(Long.class).list();
            if (visible.size() != wanted.size()) {
                throw YuzplusException.notFound("error.notFound");
            }
            all.addAll(visible);
        }
        for (ReserveGroupKey g : groups == null ? List.<ReserveGroupKey>of() : groups) {
            groupCodes(actor, g, ReserveStatus.IN_RESERVE).forEach(c -> all.add(c.id()));
        }
        if (all.size() > MAX_BULK) {
            throw YuzplusException.badRequest("zcodes.tooMany");
        }
        return List.copyOf(all);
    }

    /** Tanlangan kodlar (Excel uchun). */
    @Transactional(readOnly = true)
    List<ReserveCode> selected(Actor actor, List<Long> ids, List<ReserveGroupKey> groups) {
        List<Long> resolved = resolve(actor, ids, groups);
        if (resolved.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(SELECT + FROM + " WHERE z.id IN (:ids) ORDER BY p.name, m.batch_no, o.id, m.serial, z.id")
                .param("ids", resolved)
                .query((rs, n) -> code(rs)).list();
    }

    /**
     * T8-3: ommaviy «Ishlatildi» / «Hisobdan chiqarish» — bitta tranzaksiya, hammasi yoki hech biri.
     * Kodlar id tartibida FOR UPDATE bilan qulflanadi (parallel so'rovlarda deadlock yo'q); bittasi ham «Zaxirada» bo'lmasa — 409.
     * Audit — har kod uchun alohida yozuv.
     */
    @Transactional
    int closeMany(Actor actor, List<Long> ids, List<ReserveGroupKey> groups, ReserveStatus to, String note) {
        if (to == ReserveStatus.IN_RESERVE) {
            throw YuzplusException.badRequest("validation.failed");
        }
        List<Long> resolved = resolve(actor, ids, groups);
        if (resolved.isEmpty()) {
            throw YuzplusException.conflict("zcodes.closed");
        }
        record Head(long id, long branchId, String status) {}
        List<Head> locked = jdbc.sql("SELECT id, branch_id, status FROM reserve_code WHERE id IN (:ids) ORDER BY id FOR UPDATE")
                .param("ids", resolved)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("status")))
                .list();
        if (locked.size() != resolved.size() || locked.stream().anyMatch(h -> !actor.canAccessBranch(h.branchId()))) {
            throw YuzplusException.notFound("error.notFound");
        }
        if (locked.stream().anyMatch(h -> !ReserveStatus.IN_RESERVE.name().equals(h.status()))) {
            throw YuzplusException.conflict("zcodes.closed");
        }
        String reason = note.strip();
        int n = jdbc.sql("UPDATE reserve_code SET status = :s, note = :n, changed_by = :by, changed_at = now() WHERE id IN (:ids)")
                .param("s", to.name())
                .param("n", reason)
                .param("by", actor.employeeId())
                .param("ids", resolved)
                .update();
        String action = to == ReserveStatus.USED ? "zcode.used" : "zcode.writtenOff";
        for (Long id : resolved) {
            audit.record(AuditEntry.of(action, "reserve_code", id)
                    .change(Map.of("status", ReserveStatus.IN_RESERVE.name()), Map.of("status", to.name()))
                    .withReason(reason));
        }
        return n;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
