package uz.yuzplus.reporting.home;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.DebtSummaries;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.reporting.director.DirectorHomeKpis;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.ScreenScope;

/**
 * TVM-1: televizor ekranlari maʼlumoti (faqat oʻqish, yangi hisob qoidasi va pul harakati yoʻq).
 * <ul>
 *   <li>Ombor ekrani — navbat, yigʻilayotgan, kechikkan buyurtmalar, keyingi bosqichlar, kun yetakchilari (faqat top 3).
 *       <b>Pul va tannarx yoʻq</b> — javob tiplarida bunday maydon umuman yoʻq.</li>
 *   <li>Rahbar ekrani — bugungi sotuv (Direktor bosh sahifasi manbasi: sof savdo), kelgan pul (mijoz toʻlovlari MT — Direktor
 *       analitikasi manbasi), oylik reja (Reja va fakt), eʼtibor talab qiladigan narsalar (kechikkan buyurtmalar, muddati oʻtgan qarz).</li>
 * </ul>
 * Doira — ekran kalitidagi filial yoki butun kompaniya.
 */
@Service
public class TvScreens {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final int LIST = 8;
    private static final int LEADERS = 3;

    @Schema(name = "TvQueueRow")
    public record QueueRow(String number, String customer, int lines, Instant since, boolean late) {}

    @Schema(name = "TvPickRow")
    public record PickRow(String number, String customer, @Schema(nullable = true) String picker, int lines, int picked,
            @Schema(nullable = true) Instant startedAt, @Schema(nullable = true, description = "Berilgan vaqt (daqiqa)") Integer minutes) {}

    @Schema(name = "TvLeader")
    public record Leader(int place, String name, int orders) {}

    @Schema(name = "TvWarehouse")
    public record Warehouse(LocalDate today, Instant now, @Schema(nullable = true) String branchName, int queued, int late,
            @Schema(description = "Kechikish chegarasi (kun) — Sozlamalar → Savdo") int lateDays, int picking, int pickers, int pickedToday,
            int marking, int checking, int documenting, int loading, List<QueueRow> queue, List<PickRow> pickingNow, List<Leader> leaders) {}

    @Schema(name = "TvSales")
    public record Sales(String today, @Schema(description = "Kecha shu vaqtgacha") String yesterdaySameTime) {}

    @Schema(name = "TvMonthPlan")
    public record MonthPlan(@Schema(description = "YYYY-MM") String month, int elapsedDays, int monthDays, String sales,
            @Schema(nullable = true, description = "Reja yoʻq — null") String plan, String forecast) {}

    @Schema(name = "TvAttention")
    public record Attention(int lateOrders, @Schema(description = "Kechikish chegarasi (kun)") int lateDays, String overdueDebt) {}

    @Schema(name = "TvBestBranch")
    public record BestBranch(String name, String sales) {}

    @Schema(name = "TvManager")
    public record Manager(LocalDate today, Instant now, @Schema(nullable = true) String branchName, Sales sales, String collectedToday,
            MonthPlan month, Attention attention, @Schema(nullable = true, description = "Faqat butun kompaniya ekranida") BestBranch bestBranch) {}

    @Schema(name = "TvInfo")
    public record Info(@Schema(allowableValues = {"WAREHOUSE", "MANAGER"}) String kind, String name, @Schema(nullable = true) String branchName,
            @Schema(description = "Yangilash oraligʻi (soniya)") int refreshSeconds) {}

    static final int REFRESH_SECONDS = 30;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final DirectorHome home;
    private final DirectorHomeKpis kpis;
    private final DebtSummaries debts;

    TvScreens(JdbcClient jdbc, Clock clock, DirectorHome home, DirectorHomeKpis kpis, DebtSummaries debts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.home = home;
        this.kpis = kpis;
        this.debts = debts;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    private String branchName(Long branchId) {
        return branchId == null ? null : jdbc.sql("SELECT name FROM branch WHERE id = :b").param("b", branchId).query(String.class).optional().orElse(null);
    }

    @Transactional(readOnly = true)
    public Info info(ScreenScope screen) {
        return new Info(screen.kind(), screen.name(), branchName(screen.branchId()), REFRESH_SECONDS);
    }

    @Transactional(readOnly = true)
    public Warehouse warehouse(ScreenScope screen) {
        Long b = screen.branchId();
        LocalDate today = today();
        Instant now = clock.instant();
        int lateDays = home.staleDays();
        Timestamp lateBefore = Timestamp.from(now.minus(Duration.ofDays(lateDays)));
        Timestamp dayStart = Timestamp.from(today.atStartOfDay(TASHKENT).toInstant());

        record StatusCount(String status, int cnt) {}
        Map<String, Integer> by = new HashMap<>();
        jdbc.sql("""
                SELECT status, count(*) AS cnt FROM sales_order
                WHERE status IN ('QUEUED', 'PICKING', 'MARKING', 'CHECKING', 'DOCUMENTING', 'LOADING') AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                GROUP BY status""")
                .param("b", b)
                .query((rs, n) -> new StatusCount(rs.getString(1), rs.getInt(2)))
                .list()
                .forEach(c -> by.put(c.status(), c.cnt()));
        int late = jdbc.sql("""
                SELECT count(*) FROM sales_order
                WHERE status = 'QUEUED' AND status_changed_at < :late AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("late", lateBefore).param("b", b).query(Integer.class).single();
        int pickers = jdbc.sql("""
                SELECT count(DISTINCT picker_id) FROM sales_order
                WHERE status = 'PICKING' AND picker_id IS NOT NULL AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("b", b).query(Integer.class).single();
        int pickedToday = jdbc.sql("""
                SELECT count(*) FROM sales_order
                WHERE pick_finished_at >= :d AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", dayStart).param("b", b).query(Integer.class).single();

        List<QueueRow> queue = jdbc.sql("""
                SELECT o.number, c.name, o.status_changed_at,
                       (SELECT count(*) FROM sales_order_line l WHERE l.order_id = o.id) AS lines
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id
                WHERE o.status = 'QUEUED' AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                ORDER BY o.status_changed_at, o.id LIMIT :n""")
                .param("b", b).param("n", LIST)
                .query((rs, n) -> {
                    Timestamp since = rs.getTimestamp(3);
                    return new QueueRow(rs.getString(1), rs.getString(2), rs.getInt(4), since.toInstant(), since.before(lateBefore));
                })
                .list();
        List<PickRow> pickingNow = jdbc.sql("""
                SELECT o.number, c.name, e.full_name, o.pick_started_at, o.pick_minutes,
                       (SELECT count(*) FROM sales_order_line l WHERE l.order_id = o.id) AS lines,
                       (SELECT count(DISTINCT p.line_id) FROM sales_order_pick p WHERE p.order_id = o.id) AS picked
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id LEFT JOIN employee e ON e.id = o.picker_id
                WHERE o.status = 'PICKING' AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                ORDER BY o.pick_started_at NULLS LAST, o.id LIMIT :n""")
                .param("b", b).param("n", LIST)
                .query((rs, n) -> {
                    Timestamp started = rs.getTimestamp(4);
                    String picker = rs.getString(3);
                    return new PickRow(rs.getString(1), rs.getString(2), picker == null ? null : shortName(picker), rs.getInt(6), rs.getInt(7),
                            started == null ? null : started.toInstant(), rs.getObject(5, Integer.class));
                })
                .list();
        // Kun yetakchilari: bugun eng koʻp buyurtma yigʻgan 3 kishi (qolganlar koʻrsatilmaydi)
        record Count(String name, int cnt) {}
        List<Count> top = jdbc.sql("""
                SELECT e.full_name, count(*) AS cnt FROM sales_order o JOIN employee e ON e.id = o.picker_id
                WHERE o.pick_finished_at >= :d AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                GROUP BY e.id, e.full_name ORDER BY count(*) DESC, e.full_name, e.id LIMIT :n""")
                .param("d", dayStart).param("b", b).param("n", LEADERS)
                .query((rs, n) -> new Count(rs.getString(1), rs.getInt(2)))
                .list();
        List<Leader> leaders = java.util.stream.IntStream.range(0, top.size())
                .mapToObj(i -> new Leader(i + 1, shortName(top.get(i).name()), top.get(i).cnt()))
                .toList();

        return new Warehouse(today, now, branchName(b), by.getOrDefault("QUEUED", 0), late, lateDays, by.getOrDefault("PICKING", 0), pickers,
                pickedToday, by.getOrDefault("MARKING", 0), by.getOrDefault("CHECKING", 0), by.getOrDefault("DOCUMENTING", 0),
                by.getOrDefault("LOADING", 0), queue, pickingNow, leaders);
    }

    @Transactional(readOnly = true)
    public Manager manager(ScreenScope screen) {
        Long b = screen.branchId();
        LocalDate today = today();
        Instant now = clock.instant();

        List<DirectorHome.Amount> todaySales = home.salesByPayment(today, today, b);
        Money salesToday = DirectorHome.byPaymentTotal(todaySales);
        Money yesterday = salesUntil(today.minusDays(1), now.minus(Duration.ofDays(1)), b);

        YearMonth month = YearMonth.from(today);
        Money monthSales = DirectorHome.byPaymentTotal(home.salesByPayment(month.atDay(1), today, b));
        Money plan = kpis.monthPlan(month, b);
        Money forecast = DirectorKpiMath.forecast(monthSales, today.getDayOfMonth(), month.lengthOfMonth());

        int lateDays = home.staleDays();
        int lateOrders = jdbc.sql("""
                SELECT count(*) FROM sales_order
                WHERE status NOT IN ('DRAFT', 'DELIVERED', 'UNDELIVERED', 'REJECTED', 'CANCELLED') AND status_changed_at < :late
                  AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("late", Timestamp.from(now.minus(Duration.ofDays(lateDays)))).param("b", b)
                .query(Integer.class).single();
        String overdue = debts.summary(screen.scope(), Side.CUSTOMER, b, 0).overdue();

        BestBranch best = null;
        if (b == null) {
            Map<Long, Money> per = new HashMap<>();
            for (DirectorHome.Amount a : todaySales) {
                per.merge(a.branchId(), DirectorHome.m(a.amount()), Money::plus);
            }
            var top = per.entrySet().stream().filter(e -> e.getValue().isPositive())
                    .max(Comparator.comparing((Map.Entry<Long, Money> e) -> e.getValue().amount()));
            if (top.isPresent()) {
                best = new BestBranch(branchName(top.get().getKey()), top.get().getValue().toString());
            }
        }

        return new Manager(today, now, branchName(b), new Sales(salesToday.toString(), yesterday.toString()), collected(today, b).toString(),
                new MonthPlan(month.toString(), today.getDayOfMonth(), month.lengthOfMonth(), monthSales.toString(),
                        plan == null ? null : plan.toString(), forecast.toString()),
                new Attention(lateOrders, lateDays, overdue), best);
    }

    /** Sof savdo (Direktor bosh sahifasi manbasi) — kun ichida berilgan paytgacha kiritilgan hujjatlar. */
    private Money salesUntil(LocalDate day, Instant until, Long b) {
        BigDecimal v = jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM (
                    SELECT s.total AS amount FROM sale s
                    WHERE s.status = 'POSTED' AND s.sale_date = :d AND s.created_at <= :u AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                    UNION ALL
                    SELECT -r.total FROM sales_return r
                    WHERE r.cancelled_at IS NULL AND r.return_date = :d AND r.created_at <= :u AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)
                ) x""")
                .param("d", Date.valueOf(day)).param("u", Timestamp.from(until)).param("b", b)
                .query(BigDecimal.class).single();
        return DirectorHome.m(v);
    }

    /** Bugun mijozlardan tushgan pul (mijoz toʻlovi MT) — Direktor analitikasi bilan bir manba. */
    private Money collected(LocalDate day, Long b) {
        BigDecimal v = jdbc.sql("""
                SELECT coalesce(-sum(amount), 0) FROM party_ledger
                WHERE side = 'CUSTOMER' AND doc_type = 'MT' AND occurred_at >= :f AND occurred_at < :t
                  AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("f", Timestamp.from(day.atStartOfDay(TASHKENT).toInstant()))
                .param("t", Timestamp.from(day.plusDays(1).atStartOfDay(TASHKENT).toInstant()))
                .param("b", b)
                .query(BigDecimal.class).single();
        return DirectorHome.m(v);
    }

    /** «Sardor Aliyev» → «Sardor A.» (televizorda qisqa). */
    static String shortName(String full) {
        String[] p = full.strip().split("\\s+");
        return p.length < 2 || p[1].isEmpty() ? p[0] : p[0] + " " + p[1].substring(0, 1) + ".";
    }
}
