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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * DH1 · R1 Foyda va zarar (direktor hisobotlari, dizayn {@code design/direktor-hisobotlari/Foyda-zarar.html}). Oylar kesimida:
 * savdo QQSsiz (o'tkazilgan sotuv) − qaytarish QQSsiz − tannarx (qaytgan tovar tannarxi ayrilgan; QQS to'lovchi filialda tannarx ham QQSsiz,
 * HQ1 — {@code SalesReport} bilan bir xil) = yalpi foyda; − xarajatlar (o'tkazilgan KO/BO chiqim, kamomad/avans manbasiz — Xarajatlar
 * hisoboti bilan bir manba) = sof foyda. Xarajat moddalari guruhi — tizim moddasi nomi bo'yicha (nomi o'zgarmaydi): maosh, yetkazish,
 * ijara+kommunal; qolgani (foydalanuvchi qo'shgan moddalar ham) — «Boshqa». Joriy oy — hozirgacha + oy oxiri taxmini ({@link PnlMath}).
 */
@Service
class ProfitLossReport {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int DEFAULT_MONTHS = 6;
    static final int MAX_MONTHS = 12;

    public enum ExpenseGroup {
        SALARY,
        DELIVERY,
        RENT,
        OTHER
    }

    /** Tizim moddalari → guruh (nomlar V5/V114 dagidek, kichik harf bilan solishtiriladi). */
    static final Map<String, ExpenseGroup> SYSTEM_ITEMS = Map.of(
            "ish haqi", ExpenseGroup.SALARY,
            "transport va yoqilgʻi", ExpenseGroup.DELIVERY,
            "haydovchi ovqatlanishi", ExpenseGroup.DELIVERY,
            "yoʻl toʻlovi va parkovka", ExpenseGroup.DELIVERY,
            "transport taʼmiri", ExpenseGroup.DELIVERY,
            "ijara", ExpenseGroup.RENT,
            "kommunal", ExpenseGroup.RENT);

    /** Bir oy ustuni; pul — so'm, satr. */
    public record PnlMonth(@Schema(description = "YYYY-MM") String month, LocalDate from, LocalDate to,
            @Schema(description = "Joriy oy (hozirgacha)") boolean partial, String sales, String returns, String cost, String gross,
            @Schema(nullable = true, description = "Har 100 so'm savdodan qolgan yalpi foyda, 1 kasr") String grossPer100, String salary,
            String delivery, String rent, String other, String expenses, String net,
            @Schema(description = "CH2: shu oy tasdiqlangan taʼminotchi chegirmalari (bonus balansga) — maʼlumot, sof foydaga qoʻshilmaydi")
            String bonusReceived,
            @Schema(description = "CH2: bonus tovar (tannarx 0) sotuvidan foyda, QQSsiz — yalpi foyda ichida, maʼlumot") String bonusGoodsProfit) {}

    public record PnlRange(String low, String mid, String high) {}

    /** Joriy oy oxiri taxmini. */
    public record PnlForecast(PnlRange sales, PnlRange returns, PnlRange cost, PnlRange gross, @Schema(nullable = true) String grossPer100,
            PnlRange salary, PnlRange delivery, PnlRange rent, PnlRange other, PnlRange expenses, PnlRange net, int elapsedDays, int monthDays,
            @Schema(description = "Oraliq foizi (± %), 1 kasr") String spreadPct,
            @Schema(description = "Oraliq oxirgi 3 oy tarixidan (false — tarix yo'q, standart ±10 %)") boolean history) {}

    public enum InsightKind {
        /** from → to: har 100 so'mdan qolgan foyda kamaydi / oshdi */
        MARGIN_DOWN,
        MARGIN_UP,
        /** group, pct: xarajat guruhi o'tgan oyga nisbatan eng ko'p o'sdi */
        EXPENSE_UP,
        /** from–to: sof foyda oraligʻi; pct — o'tgan oyga nisbatan (null — o'tgan oy 0) */
        NET_FORECAST
    }

    public record PnlInsight(InsightKind kind, @Schema(nullable = true) ExpenseGroup group, @Schema(nullable = true) String from,
            @Schema(nullable = true) String to, @Schema(nullable = true) String pct) {}

    public record ProfitLossView(@Schema(nullable = true) Long branchId, LocalDate today, List<PnlMonth> months, PnlForecast forecast,
            List<PnlInsight> insights) {}

    private record Day(Money sales, Money returns, Money cost) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    ProfitLossReport(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ProfitLossView report(Actor actor, Long requestedBranch, Integer monthsParam) {
        Long branchId = requestedBranch == null && !actor.allBranches() ? actor.branchId() : requestedBranch;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        int n = monthsParam == null ? DEFAULT_MONTHS : Math.max(1, Math.min(MAX_MONTHS, monthsParam));
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        YearMonth cur = YearMonth.from(today);
        // Oylar + prognoz tarixi (3 oy) + hafta kuni vaznlari (13 hafta)
        LocalDate first = cur.minusMonths(Math.max(n - 1, 3)).atDay(1);
        LocalDate weightsFrom = today.minusDays(91);
        LocalDate from = first.isBefore(weightsFrom) ? first : weightsFrom;

        Map<LocalDate, Day> daily = daily(from, today, branchId);
        Map<YearMonth, Map<ExpenseGroup, Money>> expenses = expenses(from, today, branchId);
        Map<YearMonth, Money[]> bonus = bonus(from, today, branchId);

        Map<LocalDate, BigDecimal> dailySales = new HashMap<>();
        daily.forEach((d, v) -> dailySales.put(d, v.sales().amount()));
        Map<DayOfWeek, BigDecimal> weights = PnlMath.weekdayWeights(dailySales, weightsFrom, today.minusDays(1));

        List<PnlMonth> months = new ArrayList<>();
        Map<YearMonth, PnlMonth> byMonth = new HashMap<>();
        for (int i = n - 1; i >= 0; i--) {
            YearMonth m = cur.minusMonths(i);
            PnlMonth pm = month(m, today, daily, expenses, bonus);
            months.add(pm);
            byMonth.put(m, pm);
        }
        PnlMonth now = byMonth.get(cur);
        PnlMonth prev = month(cur.minusMonths(1), today, daily, expenses, bonus);

        // Oraliq: oxirgi 3 tugagan oyda shu kungacha × koeffitsiyent vs haqiqiy savdo
        int elapsed = today.getDayOfMonth();
        List<PnlMath.Backtest> history = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            YearMonth m = cur.minusMonths(i);
            int e = Math.min(elapsed, m.lengthOfMonth());
            Money toDate = sum(daily, m.atDay(1), m.atDay(e));
            Money actual = sum(daily, m.atDay(1), m.atEndOfMonth());
            history.add(new PnlMath.Backtest(toDate.amount(), actual.amount(), PnlMath.monthFactor(m, e, weights)));
        }
        boolean hasHistory = history.stream().anyMatch(b -> b.actual().signum() > 0);
        BigDecimal spread = PnlMath.spread(history);
        BigDecimal factor = PnlMath.monthFactor(cur, elapsed, weights);

        Money sales = PnlMath.scale(Money.ofStored(now.sales()), factor);
        Money returns = PnlMath.scale(Money.ofStored(now.returns()), factor);
        Money cost = PnlMath.scale(Money.ofStored(now.cost()), factor);
        Money gross = sales.minus(returns).minus(cost);
        // Doimiy xarajatlar (maosh, ijara, boshqa) — hozirgacha va oxirgi 3 oy o'rtachasining kattasi; yetkazish — savdo hajmiga mutanosib
        Money salary = fixedExpense(Money.ofStored(now.salary()), cur, expenses, ExpenseGroup.SALARY);
        Money rent = fixedExpense(Money.ofStored(now.rent()), cur, expenses, ExpenseGroup.RENT);
        Money other = fixedExpense(Money.ofStored(now.other()), cur, expenses, ExpenseGroup.OTHER);
        Money delivery = PnlMath.scale(Money.ofStored(now.delivery()), factor);
        Money exp = salary.plus(rent).plus(other).plus(delivery);
        BigDecimal lowF = BigDecimal.ONE.subtract(spread);
        BigDecimal highF = BigDecimal.ONE.add(spread);
        PnlRange grossR = range(gross, lowF, highF);
        Money netMid = gross.minus(exp);
        Money netA = Money.ofStored(grossR.low()).minus(exp);
        Money netB = Money.ofStored(grossR.high()).minus(exp);
        PnlRange netR = new PnlRange(min(netA, netB).toString(), netMid.toString(), max(netA, netB).toString());
        PnlForecast forecast = new PnlForecast(range(sales, lowF, highF), range(returns, lowF, highF), range(cost, lowF, highF), grossR,
                PnlMath.per100(gross, sales), point(salary), point(delivery), point(rent), point(other), point(exp), netR, elapsed,
                cur.lengthOfMonth(), spread.multiply(BigDecimal.valueOf(100)).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString(),
                hasHistory);

        return new ProfitLossView(branchId, today, months, forecast, insights(now, prev, forecast));
    }

    private static List<PnlInsight> insights(PnlMonth now, PnlMonth prev, PnlForecast f) {
        List<PnlInsight> out = new ArrayList<>();
        if (Money.ofStored(now.sales()).isZero() && Money.ofStored(prev.sales()).isZero()) {
            return out;
        }
        if (now.grossPer100() != null && prev.grossPer100() != null) {
            int c = new BigDecimal(now.grossPer100()).compareTo(new BigDecimal(prev.grossPer100()));
            if (c != 0) {
                out.add(new PnlInsight(c < 0 ? InsightKind.MARGIN_DOWN : InsightKind.MARGIN_UP, null, prev.grossPer100(), now.grossPer100(), null));
            }
        }
        // Eng ko'p o'sgan xarajat guruhi (oy oxiri taxmini vs o'tgan oy), ≥ 5 %
        ExpenseGroup best = null;
        BigDecimal bestPct = new BigDecimal("5");
        Map<ExpenseGroup, String[]> pairs = new EnumMap<>(ExpenseGroup.class);
        pairs.put(ExpenseGroup.SALARY, new String[] {f.salary().mid(), prev.salary()});
        pairs.put(ExpenseGroup.DELIVERY, new String[] {f.delivery().mid(), prev.delivery()});
        pairs.put(ExpenseGroup.RENT, new String[] {f.rent().mid(), prev.rent()});
        pairs.put(ExpenseGroup.OTHER, new String[] {f.other().mid(), prev.other()});
        String bestStr = null;
        for (var e : pairs.entrySet()) {
            String p = PnlMath.pct(Money.ofStored(e.getValue()[0]), Money.ofStored(e.getValue()[1]));
            if (p != null && new BigDecimal(p).compareTo(bestPct) >= 0) {
                best = e.getKey();
                bestPct = new BigDecimal(p);
                bestStr = p;
            }
        }
        if (best != null) {
            out.add(new PnlInsight(InsightKind.EXPENSE_UP, best, null, null, bestStr));
        }
        out.add(new PnlInsight(InsightKind.NET_FORECAST, null, f.net().low(), f.net().high(), PnlMath.pct(Money.ofStored(f.net().mid()), Money.ofStored(prev.net()))));
        return out;
    }

    private static Money fixedExpense(Money toDate, YearMonth cur, Map<YearMonth, Map<ExpenseGroup, Money>> expenses, ExpenseGroup g) {
        Money s = Money.ZERO;
        int k = 0;
        for (int i = 1; i <= 3; i++) {
            Map<ExpenseGroup, Money> m = expenses.get(cur.minusMonths(i));
            if (m != null) {
                s = s.plus(m.getOrDefault(g, Money.ZERO));
                k++;
            }
        }
        if (k == 0) {
            return toDate;
        }
        Money avg = new Money(s.amount().divide(BigDecimal.valueOf(k), PnlMath.MC));
        return max(toDate, avg);
    }

    private static PnlRange range(Money mid, BigDecimal lowF, BigDecimal highF) {
        Money a = PnlMath.scale(mid, lowF);
        Money b = PnlMath.scale(mid, highF);
        return new PnlRange(min(a, b).toString(), mid.toString(), max(a, b).toString());
    }

    private static PnlRange point(Money m) {
        return new PnlRange(m.toString(), m.toString(), m.toString());
    }

    private static Money min(Money a, Money b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static Money max(Money a, Money b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    private static Money sum(Map<LocalDate, Day> daily, LocalDate f, LocalDate t) {
        Money s = Money.ZERO;
        for (LocalDate d = f; !d.isAfter(t); d = d.plusDays(1)) {
            Day v = daily.get(d);
            if (v != null) {
                s = s.plus(v.sales());
            }
        }
        return s;
    }

    private static PnlMonth month(YearMonth m, LocalDate today, Map<LocalDate, Day> daily, Map<YearMonth, Map<ExpenseGroup, Money>> expenses,
            Map<YearMonth, Money[]> bonus) {
        LocalDate f = m.atDay(1);
        LocalDate end = m.atEndOfMonth();
        boolean partial = !end.isBefore(today);
        LocalDate t = partial ? today : end;
        Money sales = Money.ZERO;
        Money returns = Money.ZERO;
        Money cost = Money.ZERO;
        for (LocalDate d = f; !d.isAfter(t); d = d.plusDays(1)) {
            Day v = daily.get(d);
            if (v != null) {
                sales = sales.plus(v.sales());
                returns = returns.plus(v.returns());
                cost = cost.plus(v.cost());
            }
        }
        Money gross = sales.minus(returns).minus(cost);
        Map<ExpenseGroup, Money> e = expenses.getOrDefault(m, Map.of());
        Money salary = e.getOrDefault(ExpenseGroup.SALARY, Money.ZERO);
        Money delivery = e.getOrDefault(ExpenseGroup.DELIVERY, Money.ZERO);
        Money rent = e.getOrDefault(ExpenseGroup.RENT, Money.ZERO);
        Money other = e.getOrDefault(ExpenseGroup.OTHER, Money.ZERO);
        Money exp = salary.plus(delivery).plus(rent).plus(other);
        return new PnlMonth(m.toString(), f, t, partial, sales.toString(), returns.toString(), cost.toString(), gross.toString(),
                PnlMath.per100(gross, sales), salary.toString(), delivery.toString(), rent.toString(), other.toString(), exp.toString(),
                gross.minus(exp).toString(), bonus.getOrDefault(m, ZERO2)[0].toString(), bonus.getOrDefault(m, ZERO2)[1].toString());
    }

    private static final Money[] ZERO2 = {Money.ZERO, Money.ZERO};

    /**
     * CH2 (maʼlumot qatorlari, sof foydaga qoʻshilmaydi): [0] — oy davomida tasdiqlangan taʼminotchi chegirmalari (BNS, bonus balansga;
     * kirim bekor qilinsa — teskari yozuv oʻz sanasidagi oyda ayriladi, akt sverkadagi kabi);
     * [1] — bonus partiyalar (tannarx 0) sotuvidan foyda QQSsiz (qaytarishlar hisobga olinmaydi).
     */
    private Map<YearMonth, Money[]> bonus(LocalDate f, LocalDate t, Long branchId) {
        Map<YearMonth, Money[]> out = new HashMap<>();
        jdbc.sql("""
                SELECT to_char((occurred_at AT TIME ZONE 'Asia/Tashkent')::date, 'YYYY-MM') AS m, sum(amount) AS amount FROM supplier_bonus_ledger
                WHERE doc_type = 'BNS' AND (occurred_at AT TIME ZONE 'Asia/Tashkent')::date BETWEEN :f AND :t
                  AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                GROUP BY 1""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query((rs, i) -> out.computeIfAbsent(YearMonth.parse(rs.getString("m")), k -> new Money[] {Money.ZERO, Money.ZERO})[0] =
                        m(rs.getBigDecimal("amount")))
                .list();
        jdbc.sql("""
                SELECT to_char(s.sale_date, 'YYYY-MM') AS m, sum(sl.amount - sl.vat_amount - yuzplus_qty_amount(sl.cost, sl.qty, sl.product_id)) AS amount
                FROM sale_line sl JOIN sale s ON s.id = sl.sale_id JOIN batch bt ON bt.id = sl.batch_id
                WHERE bt.bonus AND s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                GROUP BY 1""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query((rs, i) -> out.computeIfAbsent(YearMonth.parse(rs.getString("m")), k -> new Money[] {Money.ZERO, Money.ZERO})[1] =
                        m(rs.getBigDecimal("amount")))
                .list();
        return out;
    }

    /** Kunlik savdo/qaytarish (QQSsiz) va sof tannarx — {@code SalesReport} bilan bir manba. */
    private Map<LocalDate, Day> daily(LocalDate f, LocalDate t, Long branchId) {
        Map<LocalDate, Day> out = new HashMap<>();
        jdbc.sql("""
                WITH x AS (
                    SELECT s.sale_date AS d, s.total - s.vat_total AS sales, 0 AS returns,
                           CASE WHEN br.vat_payer THEN (SELECT coalesce(sum(round(yuzplus_qty_amount(sl.cost, sl.qty, sl.product_id) * 100 / (100 + sl.vat_rate), 2)), 0) FROM sale_line sl
                                                         WHERE sl.sale_id = s.id) ELSE s.cost_total END AS cost
                    FROM sale s JOIN branch br ON br.id = s.branch_id
                    WHERE s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                    UNION ALL
                    SELECT r.return_date, 0, r.total - r.vat_total,
                           -(CASE WHEN br.vat_payer THEN (SELECT coalesce(sum(round(yuzplus_qty_amount(rl.cost, rl.qty, rl.product_id) * 100 / (100 + rl.vat_rate), 2)), 0) FROM sales_return_line rl
                                                          WHERE rl.return_id = r.id) ELSE r.cost_total END)
                    FROM sales_return r JOIN branch br ON br.id = r.branch_id
                    WHERE r.cancelled_at IS NULL AND r.return_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)
                )
                SELECT d, sum(sales) AS sales, sum(returns) AS returns, sum(cost) AS cost FROM x GROUP BY d""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query((rs, i) -> {
                    out.put(rs.getDate("d").toLocalDate(), new Day(m(rs.getBigDecimal("sales")), m(rs.getBigDecimal("returns")),
                            m(rs.getBigDecimal("cost"))));
                    return 0;
                })
                .list();
        return out;
    }

    /** O'tkazilgan chiqim KO/BO — oy va modda bo'yicha (Xarajatlar hisoboti bilan bir manba: kamomad va avans kirmaydi). */
    private Map<YearMonth, Map<ExpenseGroup, Money>> expenses(LocalDate f, LocalDate t, Long branchId) {
        Map<YearMonth, Map<ExpenseGroup, Money>> out = new HashMap<>();
        jdbc.sql("""
                SELECT to_char(c.op_date, 'YYYY-MM') AS m, i.system, lower(i.name) AS name, sum(c.amount) AS amount
                FROM cash_op c JOIN expense_item i ON i.id = c.expense_item_id
                WHERE c.direction = 'OUT' AND c.status = 'POSTED' AND c.source NOT IN ('SHORTAGE', 'ADVANCE') AND c.op_date BETWEEN :f AND :t
                  AND (CAST(:b AS BIGINT) IS NULL OR c.branch_id = :b)
                GROUP BY 1, 2, 3""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query((rs, i) -> {
                    ExpenseGroup g = rs.getBoolean("system") ? SYSTEM_ITEMS.getOrDefault(rs.getString("name"), ExpenseGroup.OTHER) : ExpenseGroup.OTHER;
                    out.computeIfAbsent(YearMonth.parse(rs.getString("m")), k -> new EnumMap<>(ExpenseGroup.class))
                            .merge(g, m(rs.getBigDecimal("amount")), Money::plus);
                    return 0;
                })
                .list();
        return out;
    }

    private static Money m(BigDecimal v) {
        return new Money(v == null ? BigDecimal.ZERO : v);
    }
}
