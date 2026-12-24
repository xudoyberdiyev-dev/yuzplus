package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.QtyScales;
import uz.yuzplus.shared.security.Actor;

/**
 * DH4 · R5 Ombor salomatligi (dizayn {@code design/direktor-hisobotlari/Ombor.html}). Ombor qiymati — qoldiq × partiya tannarxi. Tezlik —
 * oxirgi 90 kunlik sotuv (o'tkazilgan sotuvlar) bo'yicha mahsulot qoldig'i necha kunda tugashi ({@link StockMath}); 90 kunda sotilmagan —
 * «o'lik». Aylanish = ombor qiymati / (90 kunlik sotilgan tannarx / 90). Muddatigacha sotilib ulgurmaydigan partiyalar — FEFO bo'yicha.
 */
@Service
class StockHealthReport {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int DAYS = 90;
    static final int RUNNING_OUT_DAYS = 7;
    static final int TOP = 50;

    public record SpeedGroup(StockMath.Speed speed, int products, String value) {}

    public record RiskBatch(long productId, String product, String batch, @Schema(nullable = true) LocalDate expiry, int daysLeft, long qty,
            @Schema(description = "Kunlik sotuv, 1 kasr") String daily, long sellable, int sellablePct, String atRisk, StockMath.Advice advice) {}

    public enum InsightKind {
        /** names (vergul bilan), count, pct: o'lik tovarning pct % i count ta ishlab chiqaruvchida */
        DEAD_MAKERS,
        /** count, amount: count ta partiya muddatigacha tugamaydi */
        AT_RISK,
        /** count, days: count ta tez sotiladigan dori days kun ichida tugaydi */
        RUNNING_OUT
    }

    public record StockInsight(InsightKind kind, @Schema(nullable = true) String names, @Schema(nullable = true) Integer count,
            @Schema(nullable = true) String pct, @Schema(nullable = true) Integer days, @Schema(nullable = true) String amount) {}

    public record StockHealthView(@Schema(nullable = true) Long branchId, LocalDate today, String value, int products, int batches,
            @Schema(nullable = true, description = "Aylanish, kun (90 kunda sotuv yo'q — null)") Integer turnoverDays, String deadValue, int deadProducts,
            @Schema(description = "O'lik tovar ulushi, %, 1 kasr") String deadPct, String atRiskValue, int atRiskBatches, List<SpeedGroup> groups,
            List<StockInsight> insights, List<RiskBatch> risks) {}

    private record Row(long productId, String product, Long makerId, String maker, long batchId, String batch, LocalDate expiry, long qty,
            BigDecimal cost) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final QtyScales qtyScales;

    StockHealthReport(JdbcClient jdbc, Clock clock, QtyScales qtyScales) {
        this.qtyScales = qtyScales;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public StockHealthView report(Actor actor, Long requestedBranch, Integer limit) {
        Long branchId = requestedBranch == null && !actor.allBranches() ? actor.branchId() : requestedBranch;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        int top = limit == null ? TOP : Math.max(1, Math.min(1000, limit));
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        LocalDate from = today.minusDays(DAYS - 1L);

        List<Row> rows = jdbc.sql("""
                SELECT p.id AS product_id, p.name AS product, m.id AS maker_id, coalesce(m.short_name, m.name) AS maker, b.id AS batch_id, b.number,
                       b.expiry_date, sum(sb.qty) AS qty, b.cost
                FROM stock_balance sb JOIN batch b ON b.id = sb.batch_id JOIN product p ON p.id = sb.product_id
                LEFT JOIN manufacturer m ON m.id = p.manufacturer_id
                WHERE sb.qty > 0 AND (CAST(:b AS BIGINT) IS NULL OR sb.branch_id = :b)
                GROUP BY p.id, p.name, m.id, m.short_name, m.name, b.id, b.number, b.expiry_date, b.cost
                ORDER BY p.id, b.expiry_date NULLS LAST, b.id""")
                .param("b", branchId)
                .query((rs, i) -> new Row(rs.getLong("product_id"), rs.getString("product"), rs.getObject("maker_id", Long.class), rs.getString("maker"),
                        rs.getLong("batch_id"), rs.getString("number"), rs.getDate("expiry_date") == null ? null : rs.getDate("expiry_date").toLocalDate(),
                        rs.getLong("qty"), rs.getBigDecimal("cost")))
                .list();

        // KS5-5: kasr birlikda qiymat = tannarx × miqdor / 10^aniqlik (sotuv tannarxi SQL’da shunday)
        QtyScales.Scales sc = qtyScales.of(rows.stream().map(Row::productId).toList());
        Map<Long, Long> sold = new HashMap<>();
        BigDecimal[] soldCost = {BigDecimal.ZERO};
        jdbc.sql("""
                SELECT sl.product_id, sum(sl.qty) AS qty, sum(yuzplus_qty_amount(sl.cost, sl.qty, sl.product_id)) AS cost
                FROM sale_line sl JOIN sale s ON s.id = sl.sale_id
                WHERE s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR s.branch_id = :b)
                GROUP BY sl.product_id""")
                .param("f", Date.valueOf(from)).param("t", Date.valueOf(today)).param("b", branchId)
                .query((rs, i) -> {
                    sold.put(rs.getLong("product_id"), rs.getLong("qty"));
                    soldCost[0] = soldCost[0].add(rs.getBigDecimal("cost"));
                    return 0;
                })
                .list();

        BigDecimal total = BigDecimal.ZERO;
        Map<StockMath.Speed, int[]> groupCount = new EnumMap<>(StockMath.Speed.class);
        Map<StockMath.Speed, BigDecimal> groupValue = new EnumMap<>(StockMath.Speed.class);
        for (StockMath.Speed s : StockMath.Speed.values()) {
            groupCount.put(s, new int[1]);
            groupValue.put(s, BigDecimal.ZERO);
        }
        Map<String, BigDecimal> deadByMaker = new HashMap<>();
        List<RiskBatch> risks = new ArrayList<>();
        int runningOut = 0;
        int products = 0;
        int i = 0;
        while (i < rows.size()) {
            Row first = rows.get(i);
            int j = i;
            long qty = 0;
            BigDecimal value = BigDecimal.ZERO;
            while (j < rows.size() && rows.get(j).productId() == first.productId()) {
                qty += rows.get(j).qty();
                value = value.add(rows.get(j).cost().multiply(BigDecimal.valueOf(rows.get(j).qty(), sc.scale(first.productId()))).setScale(2, RoundingMode.HALF_UP));
                j++;
            }
            products++;
            total = total.add(value);
            BigDecimal daily = StockMath.daily(sold.getOrDefault(first.productId(), 0L), DAYS);
            Integer cover = StockMath.coverDays(qty, daily);
            StockMath.Speed speed = StockMath.speed(cover);
            groupCount.get(speed)[0]++;
            groupValue.merge(speed, value, BigDecimal::add);
            if (speed == StockMath.Speed.DEAD) {
                deadByMaker.merge(first.maker() == null ? "" : first.maker(), value, BigDecimal::add);
            }
            if (speed == StockMath.Speed.FAST && cover != null && cover <= RUNNING_OUT_DAYS) {
                runningOut++;
            }
            // FEFO: muddatli partiyalar
            List<Row> dated = rows.subList(i, j).stream().filter(r -> r.expiry() != null).toList();
            List<StockMath.Lot> lots = dated.stream().map(r -> new StockMath.Lot((int) ChronoUnit.DAYS.between(today, r.expiry()), r.qty())).toList();
            List<Long> sellable = StockMath.sellable(lots, daily);
            for (int k = 0; k < dated.size(); k++) {
                Row r = dated.get(k);
                long s = sellable.get(k);
                long left = r.qty() - s;
                if (left <= 0) {
                    continue;
                }
                int daysLeft = lots.get(k).daysLeft();
                risks.add(new RiskBatch(r.productId(), r.product(), r.batch(), r.expiry(), daysLeft, r.qty(),
                        daily.setScale(1, RoundingMode.HALF_UP).toPlainString(), s, (int) (s * 100 / r.qty()),
                        money(r.cost().multiply(BigDecimal.valueOf(left, sc.scale(r.productId())))), StockMath.advice(daysLeft, r.qty(), s)));
            }
            i = j;
        }
        risks.sort(Comparator.comparing((RiskBatch r) -> Money.ofStored(r.atRisk())).reversed().thenComparing(RiskBatch::daysLeft));
        BigDecimal atRisk = risks.stream().map(r -> Money.ofStored(r.atRisk()).amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal dead = groupValue.get(StockMath.Speed.DEAD);
        Integer turnover = soldCost[0].signum() > 0
                ? total.multiply(BigDecimal.valueOf(DAYS)).divide(soldCost[0], 0, RoundingMode.HALF_UP).intValue()
                : null;

        List<SpeedGroup> groups = new ArrayList<>();
        for (StockMath.Speed s : StockMath.Speed.values()) {
            groups.add(new SpeedGroup(s, groupCount.get(s)[0], money(groupValue.get(s))));
        }
        List<StockInsight> insights = new ArrayList<>();
        if (dead.signum() > 0) {
            List<Map.Entry<String, BigDecimal>> makers = deadByMaker.entrySet().stream().filter(e -> !e.getKey().isEmpty())
                    .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed()).limit(3).toList();
            if (!makers.isEmpty()) {
                BigDecimal part = makers.stream().map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
                insights.add(new StockInsight(InsightKind.DEAD_MAKERS, String.join(", ", makers.stream().map(Map.Entry::getKey).toList()), makers.size(),
                        pct(part, dead), null, null));
            }
        }
        if (!risks.isEmpty()) {
            insights.add(new StockInsight(InsightKind.AT_RISK, null, risks.size(), null, null, money(atRisk)));
        }
        if (runningOut > 0) {
            insights.add(new StockInsight(InsightKind.RUNNING_OUT, null, runningOut, null, RUNNING_OUT_DAYS, null));
        }
        Map<Long, Boolean> batchIds = new LinkedHashMap<>();
        rows.forEach(r -> batchIds.put(r.batchId(), true));
        return new StockHealthView(branchId, today, money(total), products, batchIds.size(), turnover, money(dead),
                groupCount.get(StockMath.Speed.DEAD)[0], pct(dead, total), money(atRisk), risks.size(), groups, insights,
                risks.size() > top ? List.copyOf(risks.subList(0, top)) : risks);
    }

    private static String money(BigDecimal v) {
        return new Money(v.setScale(2, RoundingMode.HALF_UP)).toString();
    }

    private static String pct(BigDecimal part, BigDecimal whole) {
        if (whole.signum() <= 0) {
            return "0.0";
        }
        return part.multiply(BigDecimal.valueOf(100)).divide(whole, 1, RoundingMode.HALF_UP).toPlainString();
    }
}
