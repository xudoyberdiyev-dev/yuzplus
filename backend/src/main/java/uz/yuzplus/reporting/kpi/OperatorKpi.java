package uz.yuzplus.reporting.kpi;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.Authorities;

/**
 * OK3–OK6 (egasi 01.12.2026): savdo rejalari va operator KPI. Hammasi jurnaldan: sotuv ({@code sale} + {@code sale_operator_v}),
 * qaytarish va toʻlovlar ({@code party_ledger}: QM, MT/YT/AH — sotuvga taqsimlangan qismi). Pul — BigDecimal HALF_UP.
 * KPI — faqat hisoblash/koʻrsatish (kassadan avtomatik toʻlov yoʻq).
 */
@Service
class OperatorKpi {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    @Schema(name = "SalesPlanPeriod")
    enum PeriodKind { MONTH, WEEK, CUSTOM }

    @Schema(name = "SalesPlan")
    record Plan(long id, long operatorId, String operator, PeriodKind periodKind, LocalDate dateFrom, LocalDate dateTo, String planAmount,
            String kpiPct, String overPct, @Schema(nullable = true) String note, boolean active, boolean started) {}

    record PlanRequest(long operatorId, PeriodKind periodKind, LocalDate dateFrom, LocalDate dateTo, String planAmount, String kpiPct,
            String overPct, String note) {}

    /** Puli tushmagan sotuv: mijoz, hujjat, summa (ochiq qoldiq), muddat, necha kun oʻtgan (manfiy — hali muddati bor). */
    @Schema(name = "KpiOpenSale")
    record OpenSale(long saleId, String number, long customerId, String customer, LocalDate saleDate, String open,
            @Schema(nullable = true) LocalDate dueDate, int overdueDays) {}

    @Schema(name = "KpiTone")
    enum Tone { DONE, NEAR, BEHIND, NO_PLAN }

    @Schema(name = "OperatorKpiView")
    record Kpi(
            @Schema(description = "Davr (reja boʻlsa — reja davri)") LocalDate from, LocalDate to,
            @Schema(nullable = true) Plan plan,
            @Schema(description = "Savdo (QQS bilan) − qaytarishlar") String sales,
            String returns,
            @Schema(description = "Rejagacha qolgan (0 — bajarildi)") String remaining,
            int percent,
            Tone tone,
            @Schema(description = "Davr oxirigacha qolgan kun (bugun bilan)") long daysLeft,
            @Schema(description = "Kunlik kerakli temp") String dailyNeed,
            @Schema(description = "Shu davr savdosidan: puli tushgan") String paid,
            @Schema(description = "Shu davr savdosidan: qarzda, muddati oʻtmagan") String debtCurrent,
            @Schema(description = "Shu davr savdosidan: muddati oʻtgan qarz") String debtOverdue,
            @Schema(description = "Davrda tushgan pul (sotuvlarga taqsimlangan)") String cash,
            @Schema(description = "Hisoblangan KPI (shu davrda tushgan puldan, qaytarish tuzatishi bilan)") String kpi,
            @Schema(description = "Qaytarish tuzatishi (manfiy)") String kpiCorrection,
            @Schema(description = "Pul tushsa yana qoʻshiladigan KPI (ochiq sotuvlar)") String kpiPotential,
            List<OpenSale> unpaid) {}

    @Schema(name = "KpiOperatorRow")
    record OperatorRow(long operatorId, String operator, List<String> zones, @Schema(nullable = true) String plan, String sales, int percent,
            Tone tone, String cash, @Schema(description = "Operator sotuvlari boʻyicha jami ochiq qarz") String debt, String kpi) {}

    @Schema(name = "KpiOperatorsView")
    record OperatorsView(LocalDate from, LocalDate to, List<OperatorRow> rows, String totalSales, String totalCash, String totalKpi) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Clock clock;

    OperatorKpi(JdbcClient jdbc, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    // ===== Rejalar (OK3) =====

    private static final String PLAN_SELECT = """
            SELECT p.id, p.operator_id, e.full_name AS operator, p.period_kind, p.date_from, p.date_to, p.plan_amount, p.kpi_pct, p.over_pct,
                   p.note, p.active
            FROM sales_plan p JOIN employee e ON e.id = p.operator_id""";

    private Plan plan(java.sql.ResultSet rs) throws java.sql.SQLException {
        LocalDate from = rs.getDate("date_from").toLocalDate();
        return new Plan(rs.getLong("id"), rs.getLong("operator_id"), rs.getString("operator"), PeriodKind.valueOf(rs.getString("period_kind")),
                from, rs.getDate("date_to").toLocalDate(), money(rs.getBigDecimal("plan_amount")), pct(rs.getBigDecimal("kpi_pct")),
                pct(rs.getBigDecimal("over_pct")), rs.getString("note"), rs.getBoolean("active"), !from.isAfter(today()));
    }

    @Transactional(readOnly = true)
    List<Plan> plans(Actor actor, Long operatorId, LocalDate from, LocalDate to) {
        return jdbc.sql(PLAN_SELECT + """
                 WHERE p.active AND (CAST(:op AS BIGINT) IS NULL OR p.operator_id = :op)
                   AND (CAST(:f AS DATE) IS NULL OR p.date_to >= :f) AND (CAST(:t AS DATE) IS NULL OR p.date_from <= :t)
                   AND (:all OR e.branch_id = :own OR e.all_branches)
                ORDER BY p.date_from DESC, e.full_name LIMIT 500""")
                .param("op", operatorId)
                .param("f", from == null ? null : Date.valueOf(from))
                .param("t", to == null ? null : Date.valueOf(to))
                .param("all", actor.allBranches())
                .param("own", actor.branchId() == null ? -1L : actor.branchId())
                .query((rs, n) -> plan(rs))
                .list();
    }

    private Optional<Plan> findPlan(long id) {
        return jdbc.sql(PLAN_SELECT + " WHERE p.id = :id").param("id", id).query((rs, n) -> plan(rs)).optional();
    }

    @Transactional
    Plan createPlan(Actor actor, PlanRequest r) {
        Valid v = validate(actor, r, null);
        long id = jdbc.sql("""
                INSERT INTO sales_plan (operator_id, period_kind, date_from, date_to, plan_amount, kpi_pct, over_pct, note, created_by)
                VALUES (:op, :k, :f, :t, :a, :kp, :op2, :n, :by) RETURNING id""")
                .param("op", r.operatorId())
                .param("k", r.periodKind().name())
                .param("f", Date.valueOf(r.dateFrom()))
                .param("t", Date.valueOf(r.dateTo()))
                .param("a", v.amount())
                .param("kp", v.kpi())
                .param("op2", v.over())
                .param("n", blank(r.note()))
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        Plan p = findPlan(id).orElseThrow();
        audit.record(AuditEntry.of("salesPlan.create", "sales_plan", id).change(null, snapshot(p)));
        return p;
    }

    @Transactional
    Plan updatePlan(Actor actor, long id, PlanRequest r) {
        Plan before = scopedPlan(actor, id);
        jdbc.sql("SELECT id FROM sales_plan WHERE id = :id FOR UPDATE").param("id", id).query(Long.class).single();
        // OK3: davr boshlangach — faqat Direktor (audit bilan)
        if (before.started() && !Authorities.has("ROLE_DIRECTOR")) {
            throw YuzplusException.forbidden("salesPlan.startedDirectorOnly");
        }
        Valid v = validate(actor, r, id);
        jdbc.sql("""
                UPDATE sales_plan SET operator_id = :op, period_kind = :k, date_from = :f, date_to = :t, plan_amount = :a, kpi_pct = :kp,
                       over_pct = :op2, note = :n, updated_by = :by, updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("op", r.operatorId())
                .param("k", r.periodKind().name())
                .param("f", Date.valueOf(r.dateFrom()))
                .param("t", Date.valueOf(r.dateTo()))
                .param("a", v.amount())
                .param("kp", v.kpi())
                .param("op2", v.over())
                .param("n", blank(r.note()))
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        Plan after = findPlan(id).orElseThrow();
        audit.record(AuditEntry.of("salesPlan.update", "sales_plan", id).change(snapshot(before), snapshot(after)));
        return after;
    }

    @Transactional
    Plan deactivatePlan(Actor actor, long id, String reason) {
        Plan before = scopedPlan(actor, id);
        if (before.started() && !Authorities.has("ROLE_DIRECTOR")) {
            throw YuzplusException.forbidden("salesPlan.startedDirectorOnly");
        }
        jdbc.sql("UPDATE sales_plan SET active = false, updated_by = :by, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("salesPlan.deactivate", "sales_plan", id).change(snapshot(before), Map.of("active", false)).withReason(reason));
        return findPlan(id).orElseThrow();
    }

    private Plan scopedPlan(Actor actor, long id) {
        Plan p = findPlan(id).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!operatorInScope(actor, p.operatorId())) {
            throw YuzplusException.notFound("error.notFound");
        }
        return p;
    }

    boolean operatorInScope(Actor actor, long operatorId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e WHERE e.id = :e AND (:all OR e.branch_id = :own OR e.all_branches))""")
                .param("e", operatorId)
                .param("all", actor.allBranches())
                .param("own", actor.branchId() == null ? -1L : actor.branchId())
                .query(Boolean.class)
                .single();
    }

    private record Valid(BigDecimal amount, BigDecimal kpi, BigDecimal over) {}

    private Valid validate(Actor actor, PlanRequest r, Long selfId) {
        if (r.dateFrom() == null || r.dateTo() == null || r.periodKind() == null || r.dateTo().isBefore(r.dateFrom())) {
            throw YuzplusException.badRequest("salesPlan.badPeriod");
        }
        if (ChronoUnit.DAYS.between(r.dateFrom(), r.dateTo()) > 366) {
            throw YuzplusException.badRequest("salesPlan.badPeriod");
        }
        // Money.parseInput: NUMERIC(18,2) chegarasi (|summa| < 10^16) va koʻpi bilan 2 kasr xona — bazada overflow emas, 400
        BigDecimal amount = uz.yuzplus.shared.money.Money.parseInput(r.planAmount())
                .orElseThrow(() -> YuzplusException.badRequest("salesPlan.badAmount")).amount();
        if (amount.signum() <= 0) {
            throw YuzplusException.badRequest("salesPlan.badAmount");
        }
        // KPI foizi va rejadan oshgan qism foizi — har reja uchun majburiy (standart qiymat yoʻq — oshgan qism uchun)
        BigDecimal kpi = decimal(r.kpiPct(), "salesPlan.badPct");
        BigDecimal over = decimal(r.overPct(), "salesPlan.badPct");
        for (BigDecimal x : List.of(kpi, over)) {
            if (x.signum() < 0 || x.compareTo(BigDecimal.valueOf(100)) > 0 || x.stripTrailingZeros().scale() > 2) {
                throw YuzplusException.badRequest("salesPlan.badPct");
            }
        }
        if (!operatorInScope(actor, r.operatorId())) {
            throw YuzplusException.badRequest("salesZone.operatorInvalid");
        }
        boolean isOperator = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e JOIN role_permission rp ON rp.role_id = e.role_id AND rp.permission_key = 'orders.create'
                               WHERE e.id = :e AND e.status = 'ACTIVE')""")
                .param("e", r.operatorId()).query(Boolean.class).single();
        if (!isOperator) {
            throw YuzplusException.badRequest("salesZone.operatorInvalid");
        }
        // Bir operatorda kesishgan faol rejalar boʻlmaydi (xodim qatori qulflanadi — parallel yaratishda ham)
        jdbc.sql("SELECT id FROM employee WHERE id = :e FOR UPDATE").param("e", r.operatorId()).query(Long.class).single();
        jdbc.sql("""
                SELECT date_from, date_to FROM sales_plan WHERE operator_id = :op AND active AND id <> :self
                  AND date_from <= :t AND date_to >= :f LIMIT 1""")
                .param("op", r.operatorId())
                .param("self", selfId == null ? -1L : selfId)
                .param("f", Date.valueOf(r.dateFrom()))
                .param("t", Date.valueOf(r.dateTo()))
                .query((rs, n) -> rs.getDate(1).toLocalDate() + " – " + rs.getDate(2).toLocalDate())
                .optional()
                .ifPresent(x -> {
                    throw YuzplusException.conflict("salesPlan.overlap", x);
                });
        return new Valid(amount.setScale(2, RoundingMode.HALF_UP), kpi.setScale(2, RoundingMode.HALF_UP), over.setScale(2, RoundingMode.HALF_UP));
    }

    // ===== KPI hisobi (OK4) =====

    /** Operator sotuvlari [from, to]: jami (QQS bilan) va shu davrdagi qaytarishlar. */
    private BigDecimal[] salesAndReturns(long operatorId, LocalDate from, LocalDate to) {
        BigDecimal sales = jdbc.sql("""
                SELECT coalesce(sum(v.total), 0) FROM sale_operator_v v
                WHERE v.operator_id = :op AND v.status = 'POSTED' AND v.sale_date BETWEEN :f AND :t""")
                .param("op", operatorId).param("f", Date.valueOf(from)).param("t", Date.valueOf(to))
                .query(BigDecimal.class).single();
        BigDecimal returns = jdbc.sql("""
                SELECT coalesce(-sum(pl.amount), 0) FROM party_ledger pl JOIN sale_operator_v v ON v.sale_id = pl.applies_doc_id
                WHERE pl.doc_type = 'QM' AND pl.applies_doc_type = 'SV' AND pl.side = 'CUSTOMER' AND v.operator_id = :op AND v.status = 'POSTED'
                  AND (pl.occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t""")
                .param("op", operatorId).param("f", Date.valueOf(from)).param("t", Date.valueOf(to))
                .query(BigDecimal.class).single();
        return new BigDecimal[] {sales, returns};
    }

    /** Reja davri sof savdosi (rejagacha/oshgan nisbati uchun), keshlanadi. */
    private BigDecimal planNet(Map<Long, BigDecimal> cache, PlanRates p) {
        return cache.computeIfAbsent(p.id(), k -> {
            BigDecimal[] sr = salesAndReturns(p.operatorId(), p.from(), p.to());
            return sr[0].subtract(sr[1]);
        });
    }

    private record PlanRates(long id, long operatorId, LocalDate from, LocalDate to, BigDecimal amount, BigDecimal kpi, BigDecimal over) {}

    /** Sotuv sanasini qoplaydigan faol reja (shu operatorniki). */
    private Optional<PlanRates> planFor(long operatorId, LocalDate saleDate, Map<String, Optional<PlanRates>> cache) {
        return cache.computeIfAbsent(operatorId + ":" + saleDate, k -> jdbc.sql("""
                SELECT id, operator_id, date_from, date_to, plan_amount, kpi_pct, over_pct FROM sales_plan
                WHERE operator_id = :op AND active AND :d BETWEEN date_from AND date_to ORDER BY id DESC LIMIT 1""")
                .param("op", operatorId).param("d", Date.valueOf(saleDate))
                .query((rs, n) -> new PlanRates(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(), rs.getDate(4).toLocalDate(),
                        rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7)))
                .optional());
    }

    private record CashRow(long saleId, LocalDate saleDate, BigDecimal amount) {}

    /**
     * Davrda tushgan pul (sotuvga taqsimlangan MT/YT/AH) → KPI. Har sotuv oʻz davri rejasining nisbati va foizlari bilan;
     * sotuv sanasini qoplaydigan reja boʻlmasa — KPI yoʻq. Qaytarish tuzatishi: davrda qaytarilgan, oldingi davrlarda puli tushgan
     * sotuvlar — {@code −min(qaytarish, oldin tushgan)} shu sotuv rejasining stavkasi bilan.
     */
    private BigDecimal[] kpiForCash(long operatorId, LocalDate from, LocalDate to) {
        Map<Long, BigDecimal> netCache = new HashMap<>();
        Map<String, Optional<PlanRates>> planCache = new HashMap<>();
        List<CashRow> cash = jdbc.sql("""
                SELECT v.sale_id, v.sale_date, -sum(pl.amount) AS amt FROM party_ledger pl JOIN sale_operator_v v ON v.sale_id = pl.applies_doc_id
                WHERE pl.side = 'CUSTOMER' AND pl.doc_type IN ('MT', 'YT', 'AH')
                  AND pl.applies_doc_type = 'SV' AND v.operator_id = :op
                  AND (pl.occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t
                GROUP BY v.sale_id, v.sale_date""")
                .param("op", operatorId).param("f", Date.valueOf(from)).param("t", Date.valueOf(to))
                .query((rs, n) -> new CashRow(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getBigDecimal(3)))
                .list();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal kpi = BigDecimal.ZERO;
        for (CashRow c : cash) {
            total = total.add(c.amount());
            Optional<PlanRates> p = planFor(operatorId, c.saleDate(), planCache);
            if (p.isPresent()) {
                kpi = kpi.add(KpiCalculator.kpi(c.amount(), p.get().amount(), planNet(netCache, p.get()), p.get().kpi(), p.get().over()));
            }
        }
        List<CashRow> late = jdbc.sql("""
                SELECT v.sale_id, v.sale_date,
                       least(-sum(pl.amount),
                             coalesce((SELECT -sum(p2.amount) FROM party_ledger p2 WHERE p2.applies_doc_type = 'SV' AND p2.applies_doc_id = v.sale_id
                                         AND p2.doc_type IN ('MT', 'YT', 'AH')
                  AND (p2.occurred_at AT TIME ZONE 'Asia/Tashkent')::date < :f), 0)) AS base
                FROM party_ledger pl JOIN sale_operator_v v ON v.sale_id = pl.applies_doc_id
                WHERE pl.doc_type = 'QM' AND pl.applies_doc_type = 'SV' AND pl.side = 'CUSTOMER' AND v.operator_id = :op
                  AND v.sale_date < :f AND (pl.occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t
                GROUP BY v.sale_id, v.sale_date""")
                .param("op", operatorId).param("f", Date.valueOf(from)).param("t", Date.valueOf(to))
                .query((rs, n) -> new CashRow(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getBigDecimal(3)))
                .list();
        BigDecimal correction = BigDecimal.ZERO;
        for (CashRow c : late) {
            if (c.amount().signum() <= 0) {
                continue;
            }
            Optional<PlanRates> p = planFor(operatorId, c.saleDate(), planCache);
            if (p.isPresent()) {
                correction = correction.add(
                        KpiCalculator.kpi(c.amount().negate(), p.get().amount(), planNet(netCache, p.get()), p.get().kpi(), p.get().over()));
            }
        }
        return new BigDecimal[] {total, kpi.add(correction), correction};
    }

    private static final String OPEN_SQL = """
            SELECT v.sale_id, v.number, v.customer_id, c.name AS customer, v.sale_date, v.due_date,
                   (SELECT coalesce(sum(pl.amount), 0) FROM party_ledger pl
                    WHERE (pl.doc_type = 'SV' AND pl.doc_id = v.sale_id AND pl.applies_doc_type IS NULL)
                       OR (pl.applies_doc_type = 'SV' AND pl.applies_doc_id = v.sale_id)) AS open,
                   (SELECT coalesce(-sum(pl.amount), 0) FROM party_ledger pl
                    WHERE pl.applies_doc_type = 'SV' AND pl.applies_doc_id = v.sale_id AND pl.doc_type IN ('MT', 'YT', 'AH')
                  ) AS paid
            FROM sale_operator_v v JOIN counterparty c ON c.id = v.customer_id
            WHERE v.operator_id = :op AND v.status = 'POSTED'""";

    private record OpenRow(long saleId, String number, long customerId, String customer, LocalDate saleDate, LocalDate due, BigDecimal open,
            BigDecimal paid) {}

    private List<OpenRow> openRows(long operatorId, String extra, Map<String, Object> params) {
        return jdbc.sql(OPEN_SQL + extra)
                .param("op", operatorId)
                .params(params)
                .query((rs, n) -> new OpenRow(rs.getLong("sale_id"), rs.getString("number"), rs.getLong("customer_id"), rs.getString("customer"),
                        rs.getDate("sale_date").toLocalDate(), rs.getDate("due_date") == null ? null : rs.getDate("due_date").toLocalDate(),
                        rs.getBigDecimal("open"), rs.getBigDecimal("paid")))
                .list();
    }

    /** Operator KPI kartasi: reja boʻlsa — reja davri, aks holda [from, to] (berilmasa — joriy oy). */
    @Transactional(readOnly = true)
    Kpi kpi(long operatorId, LocalDate from, LocalDate to) {
        LocalDate today = today();
        Optional<Plan> plan = from == null
                ? jdbc.sql(PLAN_SELECT + " WHERE p.operator_id = :op AND p.active AND :d BETWEEN p.date_from AND p.date_to ORDER BY p.id DESC LIMIT 1")
                        .param("op", operatorId).param("d", Date.valueOf(today)).query((rs, n) -> plan(rs)).optional()
                : Optional.empty();
        LocalDate f = plan.map(Plan::dateFrom).orElse(from != null ? from : today.withDayOfMonth(1));
        LocalDate t = plan.map(Plan::dateTo).orElse(to != null ? to : today.withDayOfMonth(today.lengthOfMonth()));
        if (from != null && plan.isEmpty()) {
            plan = jdbc.sql(PLAN_SELECT + " WHERE p.operator_id = :op AND p.active AND p.date_from <= :t AND p.date_to >= :f ORDER BY p.date_from LIMIT 1")
                    .param("op", operatorId).param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).query((rs, n) -> plan(rs)).optional();
        }
        BigDecimal[] sr = salesAndReturns(operatorId, f, t);
        BigDecimal net = sr[0].subtract(sr[1]);
        BigDecimal planAmount = plan.map(p -> new BigDecimal(p.planAmount())).orElse(BigDecimal.ZERO);
        BigDecimal remaining = planAmount.subtract(net).max(BigDecimal.ZERO);
        long daysLeft = today.isAfter(t) ? 0 : ChronoUnit.DAYS.between(today.isBefore(f) ? f : today, t) + 1;
        long totalDays = ChronoUnit.DAYS.between(f, t) + 1;
        BigDecimal elapsed = BigDecimal.valueOf(totalDays - daysLeft).divide(BigDecimal.valueOf(totalDays), 4, RoundingMode.HALF_UP);
        Tone tone = plan.isEmpty() ? Tone.NO_PLAN : Tone.valueOf(KpiCalculator.tone(net, planAmount, elapsed).name());

        // Shu davr savdosi: puli tushgan / qarzda (muddati oʻtmagan) / muddati oʻtgan
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal current = BigDecimal.ZERO;
        BigDecimal overdue = BigDecimal.ZERO;
        for (OpenRow r : openRows(operatorId, " AND v.sale_date BETWEEN :f AND :t", Map.of("f", Date.valueOf(f), "t", Date.valueOf(t)))) {
            paid = paid.add(r.paid());
            if (r.open().signum() > 0) {
                if (r.due() != null && r.due().isBefore(today)) {
                    overdue = overdue.add(r.open());
                } else {
                    current = current.add(r.open());
                }
            }
        }
        BigDecimal[] k = kpiForCash(operatorId, f, t);

        // Puli tushmagan sotuvlar (barcha davrlar) va pul tushsa qoʻshiladigan KPI
        Map<Long, BigDecimal> netCache = new HashMap<>();
        Map<String, Optional<PlanRates>> planCache = new HashMap<>();
        BigDecimal potential = BigDecimal.ZERO;
        List<OpenSale> unpaid = new ArrayList<>();
        for (OpenRow r : openRows(operatorId, " ORDER BY v.due_date NULLS LAST, v.sale_date, v.sale_id", Map.of())) {
            if (r.open().signum() <= 0) {
                continue;
            }
            Optional<PlanRates> p = planFor(operatorId, r.saleDate(), planCache);
            if (p.isPresent()) {
                potential = potential.add(KpiCalculator.kpi(r.open(), p.get().amount(), planNet(netCache, p.get()), p.get().kpi(), p.get().over()));
            }
            if (unpaid.size() < 200) {
                int days = r.due() == null ? 0 : (int) ChronoUnit.DAYS.between(r.due(), today);
                unpaid.add(new OpenSale(r.saleId(), r.number(), r.customerId(), r.customer(), r.saleDate(), money(r.open()), r.due(), days));
            }
        }
        unpaid.sort((a, b) -> Integer.compare(b.overdueDays(), a.overdueDays()));
        return new Kpi(f, t, plan.orElse(null), money(net), money(sr[1]), money(remaining), KpiCalculator.percent(net, planAmount), tone,
                daysLeft, money(KpiCalculator.dailyNeed(remaining, daysLeft)), money(paid), money(current), money(overdue), money(k[0]),
                money(k[1]), money(k[2]), money(potential), unpaid);
    }

    /** OK6: Direktor — har operator: zonalar, reja, savdo, %, tushum, qarz, KPI (davr filtri). */
    @Transactional(readOnly = true)
    OperatorsView operators(Actor actor, LocalDate from, LocalDate to) {
        LocalDate today = today();
        LocalDate f = from != null ? from : today.withDayOfMonth(1);
        LocalDate t = to != null ? to : today.withDayOfMonth(today.lengthOfMonth());
        if (t.isBefore(f)) {
            throw YuzplusException.badRequest("salesPlan.badPeriod");
        }
        record Op(long id, String name) {}
        List<Op> ops = jdbc.sql("""
                SELECT DISTINCT e.id, e.full_name FROM employee e
                WHERE (:all OR e.branch_id = :own OR e.all_branches)
                  AND (EXISTS (SELECT 1 FROM sales_zone_operator o WHERE o.employee_id = e.id AND o.kind IN ('OWNER', 'TEMP'))
                       OR EXISTS (SELECT 1 FROM sales_plan p WHERE p.operator_id = e.id AND p.active))
                ORDER BY e.full_name""")
                .param("all", actor.allBranches())
                .param("own", actor.branchId() == null ? -1L : actor.branchId())
                .query((rs, n) -> new Op(rs.getLong(1), rs.getString(2)))
                .list();
        List<OperatorRow> rows = new ArrayList<>();
        BigDecimal ts = BigDecimal.ZERO;
        BigDecimal tc = BigDecimal.ZERO;
        BigDecimal tk = BigDecimal.ZERO;
        for (Op op : ops) {
            List<String> zones = jdbc.sql("""
                    SELECT z.name FROM sales_zone z WHERE z.active AND sales_zone_operator_on(z.id, :d) = :op ORDER BY z.name""")
                    .param("op", op.id()).param("d", Date.valueOf(today.isAfter(t) ? t : today.isBefore(f) ? f : today))
                    .query(String.class).list();
            Optional<Plan> plan = jdbc.sql(PLAN_SELECT
                    + " WHERE p.operator_id = :op AND p.active AND p.date_from <= :t AND p.date_to >= :f ORDER BY p.date_from LIMIT 1")
                    .param("op", op.id()).param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).query((rs, n) -> plan(rs)).optional();
            BigDecimal[] sr = salesAndReturns(op.id(), f, t);
            BigDecimal net = sr[0].subtract(sr[1]);
            BigDecimal planAmount = plan.map(p -> new BigDecimal(p.planAmount())).orElse(BigDecimal.ZERO);
            BigDecimal[] k = kpiForCash(op.id(), f, t);
            BigDecimal debt = BigDecimal.ZERO;
            for (OpenRow r : openRows(op.id(), "", Map.of())) {
                if (r.open().signum() > 0) {
                    debt = debt.add(r.open());
                }
            }
            long daysLeft = today.isAfter(t) ? 0 : ChronoUnit.DAYS.between(today.isBefore(f) ? f : today, t) + 1;
            long totalDays = ChronoUnit.DAYS.between(f, t) + 1;
            BigDecimal elapsed = BigDecimal.valueOf(totalDays - daysLeft).divide(BigDecimal.valueOf(totalDays), 4, RoundingMode.HALF_UP);
            Tone tone = plan.isEmpty() ? Tone.NO_PLAN : Tone.valueOf(KpiCalculator.tone(net, planAmount, elapsed).name());
            rows.add(new OperatorRow(op.id(), op.name(), zones, plan.map(Plan::planAmount).orElse(null), money(net),
                    KpiCalculator.percent(net, planAmount), tone, money(k[0]), money(debt), money(k[1])));
            ts = ts.add(net);
            tc = tc.add(k[0]);
            tk = tk.add(k[1]);
        }
        return new OperatorsView(f, t, rows, money(ts), money(tc), money(tk));
    }

    private static Map<String, Object> snapshot(Plan p) {
        Map<String, Object> m = new HashMap<>();
        m.put("operatorId", p.operatorId());
        m.put("periodKind", p.periodKind().name());
        m.put("dateFrom", p.dateFrom().toString());
        m.put("dateTo", p.dateTo().toString());
        m.put("planAmount", p.planAmount());
        m.put("kpiPct", p.kpiPct());
        m.put("overPct", p.overPct());
        m.put("active", p.active());
        return m;
    }

    private static BigDecimal decimal(String s, String code) {
        if (s == null || s.isBlank()) {
            throw YuzplusException.badRequest(code);
        }
        try {
            return new BigDecimal(s.strip().replaceAll("[\\s\\u00A0]", "").replace(",", "."));
        } catch (NumberFormatException e) {
            throw YuzplusException.badRequest(code);
        }
    }

    private static String money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String pct(BigDecimal v) {
        return v.stripTrailingZeros().scale() <= 0 ? v.setScale(0, RoundingMode.HALF_UP).toPlainString() : v.stripTrailingZeros().toPlainString();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
