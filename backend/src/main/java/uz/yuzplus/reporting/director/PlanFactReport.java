package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * DH5 · R3 Reja va fakt (dizayn `design/direktor-hisobotlari/Reja-fakt.html`). Joriy oy: reja — operator savdo rejalari (OK3,
 * {@code sales_plan}, QQS bilan; oyga tushgan ulushi), fakt — oʻtkazilgan sotuvlar QQS bilan minus oʻtkazilgan qaytarishlar (sana boʻyicha),
 * prognoz — DH1 usuli (hafta kuni vaznlari, oraliq — oxirgi 3 oy xatosi). Kesimlar: filiallar (reja — filial operatorlari rejalari
 * yigʻindisi), operatorlar (sotuv operatori — OK, {@code sale_operator_v}), zonalar va ishlab chiqaruvchilar (rejasi yoʻq — fakt va
 * prognoz, oʻtgan oyning shu kuni bilan).
 */
@Service
class PlanFactReport {

    enum By { BRANCH, OPERATOR, ZONE, MANUFACTURER }

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final int MAX_ROWS = 300;

    @Schema(description = "Kesim qatori; key null — «biriktirilmagan» (operator/zona/ishlab chiqaruvchi yoʻq)")
    record PlanFactRow(@Schema(nullable = true) Long key, @Schema(nullable = true) String name, @Schema(nullable = true) String code,
            @Schema(nullable = true, description = "Oy rejasi (QQS bilan); rejasi yoʻq — null") String plan, String fact,
            @Schema(description = "Oy oxiri prognozi") String forecast, @Schema(nullable = true) Integer factPct,
            @Schema(nullable = true) Integer forecastPct, @Schema(nullable = true, description = "Kerakli temp (soʻm/kun)") String neededPerDay,
            @Schema(description = "Oʻtgan oyning shu kunigacha fakt") String prevToDate, PlanMath.Status status,
            @Schema(description = "Filial kesimida: ortda qolgan operatorlar soni") int behindOperators) {}

    record PlanFactTotal(@Schema(nullable = true) String plan, String fact, @Schema(nullable = true) Integer factPct,
            @Schema(description = "Vaqt oʻtdi, %") int timePct, String forecast, String forecastLow, String forecastHigh,
            @Schema(nullable = true) Integer forecastPct, @Schema(nullable = true, description = "Rejagacha qoldi") String left,
            @Schema(nullable = true) String neededPerDay, @Schema(nullable = true) String currentPerDay, PlanMath.Status status) {}

    record PlanFactView(@Schema(nullable = true) Long branchId, LocalDate today, String month, int elapsed, int days, By by, PlanFactTotal total,
            @Schema(description = "Joriy oy yigʻma fakt, 1-kundan bugungacha") List<String> factCum,
            @Schema(description = "Oʻtgan oy yigʻma fakt, butun oy") List<String> prevCum, String prevMonth, List<PlanFactRow> rows,
            @Schema(description = "Oraliq bor-yoʻqligi (oxirgi 3 oyda savdo boʻlgan)") boolean hasHistory) {}

    private record Move(LocalDate d, Long branch, Long operator, Long zone, Long maker, BigDecimal amount) {}

    private record Plan(long operatorId, long branchId, Money month) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    PlanFactReport(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PlanFactView report(Actor actor, Long requestedBranch, By byParam) {
        Long branchId = requestedBranch == null && !actor.allBranches() ? actor.branchId() : requestedBranch;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        By by = byParam == null ? (branchId == null ? By.BRANCH : By.OPERATOR) : byParam;
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        YearMonth cur = YearMonth.from(today);
        YearMonth prev = cur.minusMonths(1);
        int elapsed = today.getDayOfMonth();
        int len = cur.lengthOfMonth();
        LocalDate weightsFrom = today.minusDays(91);
        LocalDate historyFrom = cur.minusMonths(3).atDay(1);
        LocalDate from = historyFrom.isBefore(weightsFrom) ? historyFrom : weightsFrom;

        List<Move> moves = moves(from, today, branchId);
        // Umumiy kunlik savdo — vaznlar va oraliq uchun
        Map<LocalDate, BigDecimal> daily = new HashMap<>();
        for (Move m : moves) {
            daily.merge(m.d(), m.amount(), BigDecimal::add);
        }
        Map<DayOfWeek, BigDecimal> weights = PnlMath.weekdayWeights(daily, weightsFrom, today.minusDays(1));
        BigDecimal factor = PnlMath.monthFactor(cur, elapsed, weights);
        List<PnlMath.Backtest> history = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            YearMonth m = cur.minusMonths(i);
            int e = Math.min(elapsed, m.lengthOfMonth());
            history.add(new PnlMath.Backtest(sum(daily, m.atDay(1), m.atDay(e)), sum(daily, m.atDay(1), m.atEndOfMonth()),
                    PnlMath.monthFactor(m, e, weights)));
        }
        boolean hasHistory = history.stream().anyMatch(b -> b.actual().signum() > 0);
        BigDecimal spread = PnlMath.spread(history);

        List<Plan> plans = plans(cur, branchId);
        Money planTotal = plans.isEmpty() ? null : plans.stream().map(Plan::month).reduce(Money.ZERO, Money::plus);
        Money fact = new Money(sum(daily, cur.atDay(1), today));
        Money forecast = PnlMath.scale(fact, factor);
        PlanMath.Status status = PlanMath.status(planTotal, fact, forecast);
        PlanFactTotal total = new PlanFactTotal(s(planTotal), fact.toString(), PlanMath.pct(fact, planTotal),
                (elapsed * 100 + len / 2) / len, forecast.toString(), PnlMath.scale(forecast, BigDecimal.ONE.subtract(spread)).toString(),
                PnlMath.scale(forecast, BigDecimal.ONE.add(spread)).toString(), PlanMath.pct(forecast, planTotal),
                planTotal == null ? null : (fact.compareTo(planTotal) >= 0 ? Money.ZERO : planTotal.minus(fact)).toString(),
                s(PlanMath.needed(planTotal, fact, len - elapsed)), s(PlanMath.perDay(fact, elapsed)), status);

        List<String> factCum = new ArrayList<>();
        BigDecimal run = BigDecimal.ZERO;
        for (int d = 1; d <= elapsed; d++) {
            run = run.add(daily.getOrDefault(cur.atDay(d), BigDecimal.ZERO));
            factCum.add(new Money(run).toString());
        }
        List<String> prevCum = new ArrayList<>();
        run = BigDecimal.ZERO;
        for (int d = 1; d <= prev.lengthOfMonth(); d++) {
            run = run.add(daily.getOrDefault(prev.atDay(d), BigDecimal.ZERO));
            prevCum.add(new Money(run).toString());
        }

        LocalDate prevTo = prev.atDay(Math.min(elapsed, prev.lengthOfMonth()));
        List<PlanFactRow> rows = rows(by, moves, plans, cur.atDay(1), today, prev.atDay(1), prevTo, factor, len - elapsed, branchId);
        return new PlanFactView(branchId, today, cur.toString(), elapsed, len, by, total, factCum, prevCum, prev.toString(), rows, hasHistory);
    }

    private List<PlanFactRow> rows(By by, List<Move> moves, List<Plan> plans, LocalDate f, LocalDate t, LocalDate pf, LocalDate pt,
            BigDecimal factor, int remaining, Long branchId) {
        Map<Long, BigDecimal> factBy = new HashMap<>();
        Map<Long, BigDecimal> prevBy = new HashMap<>();
        Map<Long, BigDecimal> opFact = new HashMap<>();
        for (Move m : moves) {
            Long k = switch (by) {
                case BRANCH -> m.branch();
                case OPERATOR -> m.operator();
                case ZONE -> m.zone();
                case MANUFACTURER -> m.maker();
            };
            if (!m.d().isBefore(f) && !m.d().isAfter(t)) {
                factBy.merge(key(k), m.amount(), BigDecimal::add);
                if (m.operator() != null) {
                    opFact.merge(m.operator(), m.amount(), BigDecimal::add);
                }
            } else if (!m.d().isBefore(pf) && !m.d().isAfter(pt)) {
                prevBy.merge(key(k), m.amount(), BigDecimal::add);
            }
        }
        Map<Long, Money> planBy = new HashMap<>();
        Map<Long, Integer> behind = new HashMap<>();
        for (Plan p : plans) {
            if (by == By.BRANCH) {
                planBy.merge(p.branchId(), p.month(), Money::plus);
            } else if (by == By.OPERATOR) {
                planBy.merge(p.operatorId(), p.month(), Money::plus);
            }
        }
        // Filial kesimida: ortda qolgan operatorlar (operator rejasi boʻyicha)
        Map<Long, Money> opPlan = new HashMap<>();
        Map<Long, Long> opBranch = new HashMap<>();
        for (Plan p : plans) {
            opPlan.merge(p.operatorId(), p.month(), Money::plus);
            opBranch.put(p.operatorId(), p.branchId());
        }
        opPlan.forEach((op, plan) -> {
            Money fact = new Money(opFact.getOrDefault(op, BigDecimal.ZERO));
            if (PlanMath.status(plan, fact, PnlMath.scale(fact, factor)) == PlanMath.Status.BEHIND) {
                behind.merge(opBranch.get(op), 1, Integer::sum);
            }
        });
        // Qatorlar: fakt, oʻtgan oy yoki rejasi bor kalitlar
        java.util.Set<Long> keys = new java.util.LinkedHashSet<>();
        keys.addAll(planBy.keySet());
        keys.addAll(factBy.keySet());
        keys.addAll(prevBy.keySet());
        if (by == By.BRANCH) {
            keys.addAll(jdbc.sql("SELECT id FROM branch WHERE active AND (CAST(:b AS BIGINT) IS NULL OR id = :b)").param("b", branchId)
                    .query(Long.class).list());
        }
        Map<Long, String[]> names = names(by, keys);
        List<PlanFactRow> out = new ArrayList<>();
        for (Long k : keys) {
            Long real = NONE.equals(k) ? null : k;
            Money plan = planBy.get(k);
            Money fact = new Money(factBy.getOrDefault(k, BigDecimal.ZERO));
            Money fc = PnlMath.scale(fact, factor);
            String[] n = names.getOrDefault(k, new String[] {null, null});
            out.add(new PlanFactRow(real, n[0], n[1], s(plan), fact.toString(), fc.toString(), PlanMath.pct(fact, plan), PlanMath.pct(fc, plan),
                    s(PlanMath.needed(plan, fact, remaining)), new Money(prevBy.getOrDefault(k, BigDecimal.ZERO)).toString(),
                    PlanMath.status(plan, fact, fc), by == By.BRANCH ? behind.getOrDefault(k, 0) : 0));
        }
        // Eng yomon bajarilish yuqorida (rejasizlar — faktga koʻra pastda), «biriktirilmagan» — oxirida
        out.sort(Comparator.<PlanFactRow, Boolean>comparing(r -> r.key() == null)
                .thenComparing(r -> r.plan() == null)
                .thenComparing(r -> r.forecastPct() == null ? 0 : r.forecastPct())
                .thenComparing(r -> new BigDecimal(r.fact()), Comparator.reverseOrder()));
        return out.size() > MAX_ROWS ? List.copyOf(out.subList(0, MAX_ROWS)) : out;
    }

    /** «Biriktirilmagan» kaliti (Map da null oʻrniga). */
    private static final Long NONE = Long.MIN_VALUE;

    private static Long key(Long k) {
        return k == null ? NONE : k;
    }

    private Map<Long, String[]> names(By by, java.util.Set<Long> keys) {
        Map<Long, String[]> out = new LinkedHashMap<>();
        List<Long> ids = keys.stream().filter(k -> !NONE.equals(k)).toList();
        if (!ids.isEmpty()) {
            String sql = switch (by) {
                case BRANCH -> "SELECT id, name, code FROM branch WHERE id IN (:ids)";
                case OPERATOR -> "SELECT id, full_name AS name, NULL AS code FROM employee WHERE id IN (:ids)";
                case ZONE -> "SELECT z.id, z.name, b.code FROM sales_zone z JOIN branch b ON b.id = z.branch_id WHERE z.id IN (:ids)";
                case MANUFACTURER -> "SELECT id, name, NULL AS code FROM manufacturer WHERE id IN (:ids)";
            };
            jdbc.sql(sql).param("ids", ids).query((rs, n) -> out.put(rs.getLong("id"), new String[] {rs.getString("name"), rs.getString("code")}))
                    .list();
        }
        return out;
    }

    /** Sotuv qatorlari (+, QQS bilan) va oʻtkazilgan qaytarish qatorlari (−) kesim kalitlari bilan. */
    private List<Move> moves(LocalDate f, LocalDate t, Long branchId) {
        return jdbc.sql("""
                WITH mv AS (
                    SELECT s.sale_date AS d, sl.sale_id, sl.product_id, sl.amount
                    FROM sale_line sl JOIN sale s ON s.id = sl.sale_id
                    WHERE s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                    UNION ALL
                    SELECT r.return_date, r.sale_id, rl.product_id, -rl.amount
                    FROM sales_return_line rl JOIN sales_return r ON r.id = rl.return_id
                    WHERE r.return_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b))
                SELECT mv.d, sa.branch_id, v.operator_id, coalesce(a.zone_id, ct.sales_zone_id) AS zone_id, p.manufacturer_id,
                       sum(mv.amount) AS amount
                FROM mv JOIN sale sa ON sa.id = mv.sale_id JOIN sale_operator_v v ON v.sale_id = sa.id JOIN product p ON p.id = mv.product_id
                     LEFT JOIN sale_operator_attr a ON a.sale_id = sa.id
                     LEFT JOIN counterparty_branch_terms ct ON ct.counterparty_id = sa.customer_id AND ct.branch_id = sa.branch_id
                GROUP BY 1, 2, 3, 4, 5""")
                .param("f", Date.valueOf(f))
                .param("t", Date.valueOf(t))
                .param("b", branchId)
                .query((rs, n) -> new Move(rs.getDate("d").toLocalDate(), rs.getLong("branch_id"), rs.getObject("operator_id", Long.class),
                        rs.getObject("zone_id", Long.class), rs.getObject("manufacturer_id", Long.class), rs.getBigDecimal("amount")))
                .list();
    }

    /** Oyga kesishgan faol rejalar (operator filiali — xodim filiali). */
    private List<Plan> plans(YearMonth m, Long branchId) {
        LocalDate f = m.atDay(1);
        LocalDate t = m.atEndOfMonth();
        return jdbc.sql("""
                SELECT p.operator_id, e.branch_id, p.plan_amount, p.date_from, p.date_to FROM sales_plan p JOIN employee e ON e.id = p.operator_id
                WHERE p.active AND p.date_from <= :t AND p.date_to >= :f AND e.branch_id IS NOT NULL
                  AND (CAST(:b AS BIGINT) IS NULL OR e.branch_id = :b)""")
                .param("f", Date.valueOf(f))
                .param("t", Date.valueOf(t))
                .param("b", branchId)
                .query((rs, n) -> new Plan(rs.getLong("operator_id"), rs.getLong("branch_id"), PlanMath.monthShare(rs.getBigDecimal("plan_amount"),
                        rs.getDate("date_from").toLocalDate(), rs.getDate("date_to").toLocalDate(), f, t)))
                .list()
                .stream()
                .filter(p -> p.month().isPositive())
                .toList();
    }

    private static BigDecimal sum(Map<LocalDate, BigDecimal> daily, LocalDate f, LocalDate t) {
        BigDecimal s = BigDecimal.ZERO;
        for (LocalDate d = f; !d.isAfter(t); d = d.plusDays(1)) {
            s = s.add(daily.getOrDefault(d, BigDecimal.ZERO));
        }
        return s;
    }

    private static String s(Money m) {
        return m == null ? null : m.toString();
    }
}
