package uz.yuzplus.reporting.avgsales;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * T8-4 «Oʻrtacha sotuv» va buyurtma tavsiyasi (egasi 08.12.2026). Hisob kunlik yigʻma jadvaldan (product_daily_sales, V138) —
 * sotuv jurnali qayta sanalmaydi. Filial filtri serverda (Filial rahbari — faqat oʻz filiali). Taxminiy summa (oxirgi kirim narxi)
 * faqat prices.cost bilan, aks holda API javobida ham yoʻq.
 */
@Service
class AvgSales {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int MAX_ROWS = 200;
    static final int WEEKS = 12;

    public enum Period {
        W4(28), M3(90), M6(180);

        final int days;

        Period(int days) {
            this.days = days;
        }
    }

    public record AvgSalesRow(long productId, String name, @Schema(nullable = true) String manufacturer,
            @Schema(nullable = true) Long supplierId, @Schema(nullable = true) String supplier,
            @Schema(nullable = true, description = "Qutidagi dona (mahsulotning «1 qadoqdagi dona»)") Integer boxQty,
            @Schema(description = "Kunlik oʻrtacha, 2 xona («42.00»)") String daily, int weekly, int monthly,
            @Schema(description = "Oxirgi 12 hafta sof sotuvi (eskidan yangiga, oxirgisi — joriy hafta)") List<Integer> weeks,
            @Schema(description = "Hafta dori tugagan holda oʻtgan (≥ 4 kun yoʻq edi)") List<Boolean> stockoutWeeks,
            @Schema(nullable = true, description = "Trend, %: oxirgi 6 hafta / oldingi 6 hafta") Integer trendPct, int onHand,
            int reserved, int usable, int inTransit, @Schema(nullable = true) Integer coverDays, @Schema(nullable = true) LocalDate coverUntil,
            AvgSalesMath.Level level, int leadDays, int need, int orderQty, @Schema(nullable = true) Integer orderBoxes, int surplus,
            int stockoutDays) {}

    public record AvgSalesView(long branchId, String branchName, Period period, LocalDate from, LocalDate to, int reserveDays,
            List<AvgSalesRow> rows, boolean truncated, boolean costVisible) {}

    public record AvgTopCustomer(@Schema(nullable = true) Long customerId, String name, int qty, int sharePct) {}

    public record AvgSalesDetail(AvgSalesRow row, @Schema(description = "Oʻtgan yil shu oy sof sotuvi") int lastYearMonth,
            @Schema(nullable = true, description = "Bu yil oylik oʻrtacha oʻtgan yil shu oyga nisbatan, %") Integer lastYearPct,
            List<LocalDate> weekStarts, List<AvgTopCustomer> topCustomers, int otherCustomers,
            @Schema(nullable = true, description = "Oxirgi kirim narxi (faqat prices.cost)") String lastPrice,
            @Schema(nullable = true, description = "Taxminiy summa: tavsiya × oxirgi kirim narxi (faqat prices.cost)") String estimate) {}

    private record Info(long id, String name, String manufacturer, Integer boxQty) {}

    private record Supply(Long supplierId, String supplier, int leadDays, BigDecimal price) {}

    private record Stock(int onHand, int reserved, int inTransit) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    AvgSales(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    long resolveBranch(Actor actor, Long requested) {
        Long b = requested != null ? requested : actor.branchId();
        if (b == null) {
            throw YuzplusException.badRequest("avgSales.branchRequired");
        }
        if (!actor.canAccessBranch(b)) {
            throw YuzplusException.notFound("error.notFound");
        }
        return b;
    }

    static int reserveDays(Integer reserveDays) {
        int r = reserveDays == null ? 30 : reserveDays;
        if (r < 0 || r > 365) {
            throw YuzplusException.badRequest("avgSales.reserveDaysInvalid");
        }
        return r;
    }

    @Transactional(readOnly = true)
    public AvgSalesView list(Actor actor, Long requestedBranch, Period period, Integer reserve, List<Long> productIds,
            List<Long> manufacturerIds, Long supplierId, boolean canSeeCost) {
        long b = resolveBranch(actor, requestedBranch);
        Period p = period == null ? Period.M3 : period;
        int reserveDays = reserveDays(reserve);
        LocalDate today = today();
        LocalDate to = today.minusDays(1);
        LocalDate from = today.minusDays(p.days);
        boolean hasP = productIds != null && !productIds.isEmpty();
        boolean hasM = manufacturerIds != null && !manufacturerIds.isEmpty();
        // Filtrsiz — filial yigʻmasidan boshlanadi (10 000 mahsulotni birma-bir aylanmaydi); filtr bilan — tanlangan mahsulotlardan.
        String sql = !hasP && !hasM && supplierId == null ? """
                WITH a AS (
                    SELECT d.product_id, sum(d.sold) AS s, sum(d.sold - d.returned) AS n FROM product_daily_sales d
                    WHERE d.branch_id = :b AND d.day BETWEEN :f AND :t GROUP BY d.product_id
                ), st AS (
                    SELECT DISTINCT sb.product_id FROM stock_balance sb WHERE sb.branch_id = :b AND sb.qty > 0
                ), c AS (
                    SELECT a.product_id, a.n FROM a WHERE a.s > 0
                    UNION ALL
                    SELECT st.product_id, 0 FROM st WHERE NOT EXISTS (SELECT 1 FROM a WHERE a.product_id = st.product_id AND a.s > 0)
                )
                SELECT c.product_id FROM c JOIN product p ON p.id = c.product_id
                WHERE p.active
                ORDER BY c.n DESC, c.product_id LIMIT :lim""" : """
                WITH c AS (
                    SELECT p.id FROM product p
                    WHERE p.active AND (NOT :hasP OR p.id IN (:pids)) AND (NOT :hasM OR p.manufacturer_id IN (:mids))
                      AND (CAST(:s AS BIGINT) IS NULL OR EXISTS (
                          SELECT 1 FROM receipt_line rl JOIN receipt r ON r.id = rl.receipt_id
                          WHERE rl.product_id = p.id AND r.branch_id = :b AND r.supplier_id = :s AND r.status = 'POSTED'))
                )
                SELECT c.id FROM c
                LEFT JOIN product_daily_sales d ON d.product_id = c.id AND d.branch_id = :b AND d.day BETWEEN :f AND :t
                GROUP BY c.id
                HAVING coalesce(sum(d.sold), 0) > 0
                    OR EXISTS (SELECT 1 FROM stock_balance sb WHERE sb.product_id = c.id AND sb.branch_id = :b AND sb.qty > 0)
                ORDER BY coalesce(sum(d.sold - d.returned), 0) DESC, c.id LIMIT :lim""";
        List<Long> ids = jdbc.sql(sql)
                .param("hasP", hasP).param("pids", hasP ? productIds : List.of(-1L))
                .param("hasM", hasM).param("mids", hasM ? manufacturerIds : List.of(-1L))
                .param("s", supplierId).param("b", b).param("f", Date.valueOf(from)).param("t", Date.valueOf(to))
                .param("lim", MAX_ROWS + 1)
                .query(Long.class).list();
        boolean truncated = ids.size() > MAX_ROWS;
        List<Long> shown = truncated ? ids.subList(0, MAX_ROWS) : ids;
        List<AvgSalesRow> rows = rows(b, shown, from, to, today, reserveDays);
        rows = new ArrayList<>(rows);
        rows.sort((x, y) -> {
            int lx = x.level().ordinal();
            int ly = y.level().ordinal();
            if (lx != ly) {
                return Integer.compare(lx, ly);
            }
            int cx = x.coverDays() == null ? Integer.MAX_VALUE : x.coverDays();
            int cy = y.coverDays() == null ? Integer.MAX_VALUE : y.coverDays();
            return cx != cy ? Integer.compare(cx, cy) : x.name().compareTo(y.name());
        });
        String branchName = jdbc.sql("SELECT name FROM branch WHERE id = :b").param("b", b).query(String.class).single();
        return new AvgSalesView(b, branchName, p, from, to, reserveDays, rows, truncated, canSeeCost);
    }

    @Transactional(readOnly = true)
    public AvgSalesDetail detail(Actor actor, Long requestedBranch, long productId, Period period, Integer reserve, boolean canSeeCost) {
        long b = resolveBranch(actor, requestedBranch);
        Period p = period == null ? Period.M3 : period;
        int reserveDays = reserveDays(reserve);
        LocalDate today = today();
        LocalDate to = today.minusDays(1);
        LocalDate from = today.minusDays(p.days);
        List<AvgSalesRow> rows = rows(b, List.of(productId), from, to, today, reserveDays);
        if (rows.isEmpty()) {
            throw YuzplusException.notFound("error.notFound");
        }
        AvgSalesRow row = rows.getFirst();
        LocalDate lyFrom = today.minusYears(1).withDayOfMonth(1);
        LocalDate lyTo = lyFrom.with(TemporalAdjusters.lastDayOfMonth());
        int lastYear = jdbc.sql("""
                SELECT coalesce(sum(sold - returned), 0)::INTEGER FROM product_daily_sales
                WHERE product_id = :p AND branch_id = :b AND day BETWEEN :f AND :t""")
                .param("p", productId).param("b", b).param("f", Date.valueOf(lyFrom)).param("t", Date.valueOf(lyTo))
                .query(Integer.class).single();
        Integer lyPct = lastYear <= 0 ? null
                : BigDecimal.valueOf((long) row.monthly() - lastYear).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(lastYear), 0, RoundingMode.HALF_UP).intValueExact();
        LocalDate firstWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(WEEKS - 1);
        List<LocalDate> weekStarts = new ArrayList<>();
        for (int i = 0; i < WEEKS; i++) {
            weekStarts.add(firstWeek.plusWeeks(i));
        }
        record Cust(Long id, String name, int qty) {}
        List<Cust> custs = jdbc.sql("""
                WITH x AS (
                    SELECT s.customer_id, l.qty FROM sale_line l JOIN sale s ON s.id = l.sale_id
                    WHERE l.product_id = :p AND s.branch_id = :b AND s.status = 'POSTED' AND s.sale_date BETWEEN :f AND :t
                    UNION ALL
                    SELECT r.customer_id, -l.qty FROM sales_return_line l JOIN sales_return r ON r.id = l.return_id
                    WHERE l.product_id = :p AND r.branch_id = :b AND r.cancelled_at IS NULL AND r.return_date BETWEEN :f AND :t
                )
                SELECT x.customer_id AS id, c.name, sum(x.qty)::INTEGER AS qty FROM x JOIN counterparty c ON c.id = x.customer_id
                GROUP BY x.customer_id, c.name HAVING sum(x.qty) > 0 ORDER BY 3 DESC, 2""")
                .param("p", productId).param("b", b).param("f", Date.valueOf(from)).param("t", Date.valueOf(to))
                .query((rs, n) -> new Cust(rs.getLong("id"), rs.getString("name"), rs.getInt("qty"))).list();
        int total = custs.stream().mapToInt(Cust::qty).sum();
        List<AvgTopCustomer> top = new ArrayList<>();
        int topQty = 0;
        for (int i = 0; i < Math.min(3, custs.size()); i++) {
            Cust c = custs.get(i);
            topQty += c.qty();
            top.add(new AvgTopCustomer(c.id(), c.name(), c.qty(), pct(c.qty(), total)));
        }
        int others = Math.max(0, custs.size() - 3);
        if (others > 0) {
            top.add(new AvgTopCustomer(null, "", total - topQty, pct(total - topQty, total)));
        }
        String lastPrice = null;
        String estimate = null;
        if (canSeeCost) {
            Supply s = supplies(b, List.of(productId)).get(productId);
            if (s != null && s.price() != null) {
                Money price = new Money(s.price());
                lastPrice = price.toString();
                estimate = price.times(row.orderQty()).toString();
            }
        }
        return new AvgSalesDetail(row, lastYear, lyPct, weekStarts, top, others, lastPrice, estimate);
    }

    private static int pct(int part, int total) {
        return total <= 0 ? 0 : BigDecimal.valueOf(part * 100L).divide(BigDecimal.valueOf(total), 0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Berilgan mahsulotlar qatorlari (tartib — kirish tartibida). */
    List<AvgSalesRow> rows(long b, List<Long> ids, LocalDate from, LocalDate to, LocalDate today, int reserveDays) {
        if (ids.isEmpty()) {
            return List.of();
        }
        LocalDate firstWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(WEEKS - 1);
        LocalDate start = from.isBefore(firstWeek) ? from : firstWeek;
        Map<Long, Info> infos = new HashMap<>();
        jdbc.sql("""
                SELECT p.id, p.name, mf.name AS mf, p.per_pack FROM product p LEFT JOIN manufacturer mf ON mf.id = p.manufacturer_id
                WHERE p.id IN (:ids)""")
                .param("ids", ids)
                .query((rs, n) -> new Info(rs.getLong("id"), rs.getString("name"), rs.getString("mf"), (Integer) rs.getObject("per_pack")))
                .list().forEach(i -> infos.put(i.id(), i));
        Map<Long, Map<LocalDate, AvgSalesMath.Day>> days = new HashMap<>();
        jdbc.sql("""
                SELECT product_id, day, sold, returned, closing_stock FROM product_daily_sales
                WHERE branch_id = :b AND product_id IN (:ids) AND day BETWEEN :f AND :t""")
                .param("b", b).param("ids", ids).param("f", Date.valueOf(start)).param("t", Date.valueOf(today))
                .query((RowCallbackHandler) rs -> {
                    days.computeIfAbsent(rs.getLong("product_id"), k -> new HashMap<>()).put(rs.getDate("day").toLocalDate(),
                            new AvgSalesMath.Day(rs.getInt("sold"), rs.getInt("returned"), (Integer) rs.getObject("closing_stock")));
                });
        Map<Long, Integer> opening = new HashMap<>();
        jdbc.sql("""
                SELECT i.id, (SELECT d.closing_stock FROM product_daily_sales d
                              WHERE d.product_id = i.id AND d.branch_id = :b AND d.day < :f AND d.closing_stock IS NOT NULL
                              ORDER BY d.day DESC LIMIT 1) AS c
                FROM product i WHERE i.id IN (:ids)""")
                .param("b", b).param("ids", ids).param("f", Date.valueOf(start))
                .query((RowCallbackHandler) rs -> {
                    opening.put(rs.getLong("id"), (Integer) rs.getObject("c"));
                });
        Map<Long, Supply> supplies = supplies(b, ids);
        Map<Long, Stock> stock = stock(b, ids);

        List<AvgSalesRow> out = new ArrayList<>();
        for (Long id : ids) {
            Info info = infos.get(id);
            if (info == null) {
                continue;
            }
            AvgSalesMath.Series s = AvgSalesMath.series(start, today, opening.get(id), days.getOrDefault(id, Map.of()));
            BigDecimal daily = AvgSalesMath.dailyAverage(s, from, to);
            List<Integer> weeks = new ArrayList<>();
            List<Boolean> stockout = new ArrayList<>();
            for (int w = 0; w < WEEKS; w++) {
                LocalDate ws = firstWeek.plusWeeks(w);
                LocalDate we = ws.plusDays(6).isAfter(today) ? today : ws.plusDays(6);
                weeks.add(Math.max(0, AvgSalesMath.sum(s, ws, we)));
                stockout.add(AvgSalesMath.unavailableDays(s, ws, we) >= 4);
            }
            LocalDate mid = firstWeek.plusWeeks(WEEKS / 2);
            Integer trend = AvgSalesMath.trendPercent(AvgSalesMath.dailyAverage(s, firstWeek, mid.minusDays(1)),
                    AvgSalesMath.dailyAverage(s, mid, today));
            Stock st = stock.getOrDefault(id, new Stock(0, 0, 0));
            int usable = Math.max(0, st.onHand() - st.reserved());
            Supply sup = supplies.get(id);
            int lead = sup == null ? AvgSalesMath.DEFAULT_LEAD_DAYS : sup.leadDays();
            AvgSalesMath.Recommendation r = AvgSalesMath.recommend(daily, lead, reserveDays, usable, st.inTransit(), info.boxQty());
            Integer cover = AvgSalesMath.coverDays(daily, usable, st.inTransit());
            out.add(new AvgSalesRow(id, info.name(), info.manufacturer(), sup == null ? null : sup.supplierId(),
                    sup == null ? null : sup.supplier(), info.boxQty(), daily.toPlainString(), AvgSalesMath.times(daily, 7),
                    AvgSalesMath.times(daily, 30), weeks, stockout, trend, st.onHand(), st.reserved(), usable, st.inTransit(), cover,
                    cover == null ? null : today.plusDays(cover), AvgSalesMath.level(cover), lead, r.need(), r.orderQty(), r.boxes(),
                    r.surplus(), AvgSalesMath.unavailableDays(s, from, to)));
        }
        return out;
    }

    /** Oxirgi oʻtkazilgan kirim: taʼminotchi, uning yetkazish muddati (filial sharti, boʻlmasa 5 kun) va narxi. */
    private Map<Long, Supply> supplies(long b, List<Long> ids) {
        Map<Long, Supply> m = new HashMap<>();
        jdbc.sql("""
                SELECT DISTINCT ON (rl.product_id) rl.product_id, r.supplier_id, cp.name, rl.price, t.supplier_delivery_days
                FROM receipt_line rl JOIN receipt r ON r.id = rl.receipt_id JOIN counterparty cp ON cp.id = r.supplier_id
                LEFT JOIN counterparty_branch_terms t ON t.counterparty_id = r.supplier_id AND t.branch_id = r.branch_id
                WHERE r.branch_id = :b AND r.status = 'POSTED' AND rl.product_id IN (:ids)
                ORDER BY rl.product_id, r.receipt_date DESC, r.id DESC""")
                .param("b", b).param("ids", ids)
                .query((RowCallbackHandler) rs -> {
                    Integer lead = (Integer) rs.getObject("supplier_delivery_days");
                    m.put(rs.getLong("product_id"), new Supply(rs.getLong("supplier_id"), rs.getString("name"),
                            lead == null ? AvgSalesMath.DEFAULT_LEAD_DAYS : lead, rs.getBigDecimal("price")));
                });
        return m;
    }

    /** Omborda (karantinsiz), mijozlarga zahira (faol rezervlar) va yoʻlda (KK: yoʻlda / qisman qabul qilingan qoldiq). */
    private Map<Long, Stock> stock(long b, List<Long> ids) {
        Map<Long, Stock> m = new HashMap<>();
        jdbc.sql("""
                SELECT i.id,
                       (SELECT coalesce(sum(sb.qty), 0) FROM stock_balance sb JOIN zone z ON z.id = sb.zone_id
                        WHERE sb.product_id = i.id AND sb.branch_id = :b AND z.type <> 'QUARANTINE')::INTEGER AS on_hand,
                       (SELECT coalesce(sum(sr.qty), 0) FROM stock_reservation sr JOIN warehouse w ON w.id = sr.warehouse_id
                        JOIN zone z ON z.id = sr.zone_id
                        WHERE sr.product_id = i.id AND w.branch_id = :b AND sr.status = 'ACTIVE' AND z.type <> 'QUARANTINE')::INTEGER AS reserved,
                       (SELECT coalesce(sum(greatest(el.qty - el.received_qty - el.written_off_qty, 0)), 0)
                        FROM expected_receipt_line el JOIN expected_receipt e ON e.id = el.expected_receipt_id
                        WHERE el.product_id = i.id AND e.branch_id = :b AND e.status IN ('IN_TRANSIT', 'PARTIAL'))::INTEGER AS in_transit
                FROM product i WHERE i.id IN (:ids)""")
                .param("b", b).param("ids", ids)
                .query((RowCallbackHandler) rs -> {
                    m.put(rs.getLong("id"), new Stock(rs.getInt("on_hand"), rs.getInt("reserved"), rs.getInt("in_transit")));
                });
        return m;
    }
}
