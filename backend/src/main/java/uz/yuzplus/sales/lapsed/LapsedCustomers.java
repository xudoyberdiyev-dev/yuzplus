package uz.yuzplus.sales.lapsed;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Array;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.sales.lapsed.LapsedMath.Outcome;
import uz.yuzplus.sales.lapsed.LapsedMath.Rhythm;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * TK-1 «Odatda oladi, lekin bu hafta olmadi»: buyurtmalaridan odatiy oraligʻi chiqadigan va shu oraliqdan oʻtib ketgan mijozlar —
 * operatorga qoʻngʻiroq roʻyxati. Filial filtri serverda; {@code clients.zoneOnly} operator — faqat oʻz zonasidagi mijozlar.
 */
@Service
class LapsedCustomers {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int MAX_ROWS = 300;

    record LapsedCall(OffsetDateTime at, Outcome outcome, @Schema(nullable = true) String note, String by) {}

    record LapsedRow(long branchId, String branchName, long customerId, String name, @Schema(nullable = true) String phone,
            @Schema(nullable = true) String contactPerson, @Schema(nullable = true) String zone,
            @Schema(description = "Odatiy oraliq, kun (buyurtma kunlari orasidagi mediana)") int intervalDays, LocalDate lastOrderDate,
            int daysSince, @Schema(description = "Odatiy oraliqdan necha kun oʻtdi") int overdueDays,
            @Schema(description = "Oxirgi 180 kundagi buyurtmalar soni") int orders,
            @Schema(description = "Oʻrtacha buyurtma summasi («1250000.00»)") String avgOrder,
            @Schema(description = "Bugun qoʻngʻiroq qilish kerak (belgi yoʻq, javob bermagan yoki gaplashilganiga oraliq oʻtgan)") boolean due,
            @Schema(nullable = true) LapsedCall lastCall) {}

    record LapsedView(@Schema(nullable = true) Long branchId, LocalDate today, int due, int calledToday, List<LapsedRow> rows,
            boolean truncated) {}

    record CallRequest(@Schema(nullable = true, description = "Boʻsh — xodimning oʻz filiali") Long branchId,
            @NotNull(message = "{validation.required}") Outcome outcome, @Size(max = 300) String note) {}

    private record Key(long branchId, long customerId) {}

    private record Stat(Key key, List<LocalDate> days, int orders, Money avg) {}

    private record Party(String name, String phone, String contact) {}

    private final JdbcClient jdbc;
    private final ClientZoneScope zones;
    private final AuditLog audit;
    private final Clock clock;

    LapsedCustomers(JdbcClient jdbc, ClientZoneScope zones, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.zones = zones;
        this.audit = audit;
        this.clock = clock;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    private static Long scope(Actor actor, Long requested) {
        Long branchId = requested == null && !actor.allBranches() ? actor.branchId() : requested;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return branchId;
    }

    @Transactional(readOnly = true)
    public LapsedView list(Actor actor, Long requestedBranch) {
        Long branchId = scope(actor, requestedBranch);
        LocalDate today = today();
        Optional<Long> op = zones.restrictedOperator();
        String zone = op.isPresent() ? " AND " + ClientZoneScope.predicate("o.customer_id") : "";
        var q = jdbc.sql("""
                SELECT o.branch_id, o.customer_id, array_agg(DISTINCT o.order_date ORDER BY o.order_date) AS days, count(*) AS n,
                       round(avg(o.total), 2) AS avg_total
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id
                WHERE o.status NOT IN ('DRAFT', 'REJECTED', 'CANCELLED') AND o.order_date BETWEEN :f AND :t
                  AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                  AND c.is_customer AND c.active AND NOT c.blocked""" + zone + """

                GROUP BY o.branch_id, o.customer_id
                HAVING count(DISTINCT o.order_date) >= :min""")
                .param("f", Date.valueOf(today.minusDays(LapsedMath.LOOKBACK_DAYS)))
                .param("t", Date.valueOf(today))
                .param("b", branchId)
                .param("min", LapsedMath.MIN_ORDER_DAYS);
        if (op.isPresent()) {
            q = q.param(ClientZoneScope.PARAM, op.get());
        }
        List<Stat> stats = q.query((rs, n) -> new Stat(new Key(rs.getLong(1), rs.getLong(2)), dates(rs.getArray(3)), rs.getInt(4),
                new Money(rs.getBigDecimal(5)))).list();

        Map<Key, Rhythm> lapsed = new HashMap<>();
        Map<Key, Stat> byKey = new HashMap<>();
        for (Stat s : stats) {
            LapsedMath.lapsed(s.days(), today).ifPresent(r -> {
                lapsed.put(s.key(), r);
                byKey.put(s.key(), s);
            });
        }
        if (lapsed.isEmpty()) {
            return new LapsedView(branchId, today, 0, 0, List.of(), false);
        }
        Set<Long> customers = lapsed.keySet().stream().map(Key::customerId).collect(Collectors.toSet());
        Set<Long> branches = lapsed.keySet().stream().map(Key::branchId).collect(Collectors.toSet());
        Map<Long, Party> parties = new HashMap<>();
        jdbc.sql("SELECT id, name, phone, contact_person FROM counterparty WHERE id IN (:ids)").param("ids", customers)
                .query(rs -> {
                    parties.put(rs.getLong(1), new Party(rs.getString(2), rs.getString(3), rs.getString(4)));
                });
        Map<Long, String> branchNames = new HashMap<>();
        jdbc.sql("SELECT id, name FROM branch WHERE id IN (:ids)").param("ids", branches)
                .query(rs -> {
                    branchNames.put(rs.getLong(1), rs.getString(2));
                });
        Map<Key, String> zoneNames = new HashMap<>();
        jdbc.sql("""
                SELECT t.branch_id, t.counterparty_id, z.name FROM counterparty_branch_terms t JOIN sales_zone z ON z.id = t.sales_zone_id
                WHERE t.counterparty_id IN (:ids) AND t.branch_id IN (:bs)""")
                .param("ids", customers).param("bs", branches)
                .query(rs -> {
                    zoneNames.put(new Key(rs.getLong(1), rs.getLong(2)), rs.getString(3));
                });
        Map<Key, LapsedCall> calls = new HashMap<>();
        jdbc.sql("""
                SELECT DISTINCT ON (cc.branch_id, cc.counterparty_id) cc.branch_id, cc.counterparty_id, cc.called_at, cc.outcome, cc.note,
                       e.full_name
                FROM customer_call cc JOIN employee e ON e.id = cc.employee_id
                WHERE cc.counterparty_id IN (:ids) AND cc.branch_id IN (:bs)
                ORDER BY cc.branch_id, cc.counterparty_id, cc.called_at DESC, cc.id DESC""")
                .param("ids", customers).param("bs", branches)
                .query(rs -> {
                    calls.put(new Key(rs.getLong(1), rs.getLong(2)), new LapsedCall(offset(rs.getTimestamp(3)),
                            Outcome.valueOf(rs.getString(4)), rs.getString(5), rs.getString(6)));
                });

        List<LapsedRow> rows = new ArrayList<>();
        int calledToday = 0;
        for (var e : lapsed.entrySet()) {
            Key k = e.getKey();
            Rhythm r = e.getValue();
            Stat s = byKey.get(k);
            Party p = parties.get(k.customerId());
            LapsedCall call = calls.get(k);
            LocalDate callDay = call == null ? null : call.at().atZoneSameInstant(TASHKENT).toLocalDate();
            if (callDay != null && callDay.equals(today)) {
                calledToday++;
            }
            boolean due = LapsedMath.due(callDay, call == null ? null : call.outcome(), r.lastOrder(), r.intervalDays(), today);
            rows.add(new LapsedRow(k.branchId(), branchNames.get(k.branchId()), k.customerId(), p.name(), p.phone(), p.contact(),
                    zoneNames.get(k), r.intervalDays(), r.lastOrder(), r.daysSince(), r.overdueDays(), s.orders(), s.avg().toString(), due,
                    call));
        }
        // Avval qoʻngʻiroq qilinishi kerak boʻlganlar; ichida — oylik savdosi kattasi (oʻrtacha buyurtma × 30 / oraliq), keyin eng uzoq kutgan
        Map<Key, BigDecimal> monthly = new HashMap<>();
        byKey.forEach((k, s) -> monthly.put(k, s.avg().amount().multiply(BigDecimal.valueOf(30))
                .divide(BigDecimal.valueOf(lapsed.get(k).intervalDays()), 2, RoundingMode.HALF_UP)));
        rows.sort(Comparator.comparing((LapsedRow x) -> !x.due())
                .thenComparing(x -> monthly.get(new Key(x.branchId(), x.customerId())), Comparator.reverseOrder())
                .thenComparing(LapsedRow::daysSince, Comparator.reverseOrder())
                .thenComparing(LapsedRow::customerId));
        int due = (int) rows.stream().filter(LapsedRow::due).count();
        boolean truncated = rows.size() > MAX_ROWS;
        return new LapsedView(branchId, today, due, calledToday, truncated ? List.copyOf(rows.subList(0, MAX_ROWS)) : rows, truncated);
    }

    @Transactional
    public LapsedCall call(Actor actor, long customerId, CallRequest req) {
        long branchId = req.branchId() != null ? req.branchId()
                : Optional.ofNullable(actor.branchId()).orElseThrow(() -> YuzplusException.badRequest("validation.required"));
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        // mijoz shu filialda xizmat koʻrsatiladigan, faol mijoz boʻlishi kerak
        boolean customer = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM counterparty c JOIN counterparty_branch_terms t ON t.counterparty_id = c.id AND t.branch_id = :b
                               WHERE c.id = :id AND c.is_customer AND c.active)""")
                .param("id", customerId).param("b", branchId).query(Boolean.class).single();
        if (!customer) {
            throw YuzplusException.notFound("error.notFound");
        }
        zones.requireVisible(customerId);
        String note = req.note() == null || req.note().isBlank() ? null : req.note().strip();
        record Saved(long id, OffsetDateTime at) {}
        Saved saved = jdbc.sql("""
                INSERT INTO customer_call (branch_id, counterparty_id, employee_id, outcome, note) VALUES (:b, :c, :e, :o, :n)
                RETURNING id, called_at""")
                .param("b", branchId).param("c", customerId).param("e", actor.employeeId()).param("o", req.outcome().name())
                .param("n", note)
                .query((rs, n) -> new Saved(rs.getLong(1), offset(rs.getTimestamp(2)))).single();
        String by = jdbc.sql("SELECT full_name FROM employee WHERE id = :id").param("id", actor.employeeId()).query(String.class).single();
        Map<String, Object> after = new HashMap<>();
        after.put("counterpartyId", customerId);
        after.put("branchId", branchId);
        after.put("outcome", req.outcome().name());
        audit.record(AuditEntry.of("client.call", "customer_call", saved.id()).change(null, after), actor);
        return new LapsedCall(saved.at(), req.outcome(), note, by);
    }

    private static List<LocalDate> dates(Array a) throws SQLException {
        Object[] raw = (Object[]) a.getArray();
        List<LocalDate> out = new ArrayList<>(raw.length);
        for (Object o : raw) {
            out.add(o instanceof Date d ? d.toLocalDate() : LocalDate.parse(o.toString()));
        }
        return out;
    }

    private static OffsetDateTime offset(Timestamp t) {
        return t.toInstant().atOffset(ZoneOffset.UTC);
    }
}
