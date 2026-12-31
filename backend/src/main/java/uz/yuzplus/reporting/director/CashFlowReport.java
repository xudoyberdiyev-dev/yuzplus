package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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
 * DH3 · R2 Pul oqimi prognozi (dizayn {@code design/direktor-hisobotlari/Pul-oqimi.html}). Hozirgi pul = faol kassa/bank/terminal
 * qoldig'i. Keyingi N kun (30/60/90):
 * <ul>
 * <li>Mijozlardan tushum — ochiq qarz hujjatlari (avans eng eski qarzdan ayriladi) muddati kuni × mijoz to'lov intizomi (oxirgi 6 oy:
 * to'langan / sotilgan; tarix yo'q — 0,5); oraliq — 3 va 6 oylik intizomning kichigi/kattasi. Muddati o'tgan qarz — bir hafta ichida
 * (bugun + 7) olinadi deb hisoblanadi; muddatsiz hujjat kirmaydi.</li>
 * <li>Ta'minotchilarga to'lov — ochiq kirim qarzi (avans ayrilgan) muddati kuni; muddati o'tgani — ertaga.</li>
 * <li>Doimiy xarajatlar — oxirgi 3 tugagan oydagi o'tkazilgan KO/BO chiqimlari o'rtachasi (kamomad/avanssiz, DH1 bilan bir manba): «Ish haqi»
 * — oyda bir marta (oxirgi maosh to'langan kun), qolgani — har kuni teng.</li>
 * </ul>
 */
@Service
class CashFlowReport {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final long BIG_FROM = 50_000_000L;
    static final int OVERDUE_COLLECT_DAYS = 7;

    public enum EventKind {
        RECEIVE,
        PAY_SUPPLIER,
        SALARY
    }

    /** «Bu aniqmi?»: EXACT — hujjatda muddat; MONTHLY — har oy; LIKELY/MAYBE/DOUBTFUL — mijoz to'lov intizomi; UNKNOWN — tarix yo'q. */
    public enum Certainty {
        EXACT,
        MONTHLY,
        LIKELY,
        MAYBE,
        DOUBTFUL,
        UNKNOWN
    }

    public record CfPoint(LocalDate date, String low, String mid, String high) {}

    public record CfEvent(LocalDate date, EventKind kind, @Schema(nullable = true) Long counterpartyId, @Schema(nullable = true) String name,
            int docs, @Schema(description = "Kutilgan summa: + kirim, − chiqim") String amount, Certainty certainty,
            @Schema(nullable = true, description = "Mijoz: oxirgi to'lovdan beri kun (to'lov bo'lmagan — null)") Integer silentDays,
            @Schema(description = "Muddati o'tgan hujjatlar (sana taxminiy)") boolean overdue,
            @Schema(description = "Shu kun oxirida hisobda qoladi (kutilgan)") String balanceAfter) {}

    /** Birinchi pul yetmaydigan kun. */
    public record CfShortfall(LocalDate date, @Schema(description = "Yetishmaydi (musbat)") String amount,
            @Schema(nullable = true, description = "Shu kundagi eng katta to'lov kimga") String causeName,
            @Schema(nullable = true) String causeAmount, @Schema(description = "Shu kungacha kutilayotgan tushum") String inflowUntil,
            @Schema(nullable = true, description = "Muddati o'tgan qarzi eng katta mijoz") String collectName,
            @Schema(nullable = true) String collectAmount,
            @Schema(nullable = true, description = "Qoldiq qayta musbat bo'ladigan kun — to'lovni shu kunga kelishish mumkin") LocalDate recoverDate) {}

    public record CashFlowView(@Schema(nullable = true) Long branchId, LocalDate today, int days, String cash, String bank, String terminal,
            String money, String inflow, String inflowLow, String inflowHigh, String outSuppliers, String outSalary, String outOther, String outflow,
            String endLow, String endMid, String endHigh, LocalDate lowestDate, String lowest, @Schema(nullable = true) CfShortfall shortfall,
            List<CfPoint> points, @Schema(description = "Katta harakatlar (bigFrom dan; bo'lmasa — eng katta 10 tasi)") List<CfEvent> events,
            String bigFrom) {}

    private record Discipline(BigDecimal r6, BigDecimal r3, LocalDate lastPay) {}

    private record Doc(long branchId, long partyId, LocalDate due, Money open) {}

    private record Key(long partyId, LocalDate date) {}

    private static final class Agg {
        int docs;
        boolean overdue;
        BigDecimal open = BigDecimal.ZERO;
    }

    private final JdbcClient jdbc;
    private final Clock clock;

    CashFlowReport(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CashFlowView report(Actor actor, Long requestedBranch, Integer daysParam) {
        Long branchId = requestedBranch == null && !actor.allBranches() ? actor.branchId() : requestedBranch;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        int days = daysParam == null ? 30 : daysParam <= 30 ? 30 : daysParam <= 60 ? 60 : 90;
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        LocalDate end = today.plusDays(days);

        Map<String, BigDecimal> money = new HashMap<>();
        jdbc.sql("""
                SELECT kind, coalesce(sum(balance), 0) AS amount FROM money_account
                WHERE active AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY kind""")
                .param("b", branchId)
                .query((rs, i) -> money.put(rs.getString("kind"), rs.getBigDecimal("amount")))
                .list();
        BigDecimal cash = money.getOrDefault("CASH", BigDecimal.ZERO);
        BigDecimal bank = money.getOrDefault("BANK", BigDecimal.ZERO);
        BigDecimal terminal = money.getOrDefault("TERMINAL", BigDecimal.ZERO);
        BigDecimal start = cash.add(bank).add(terminal);

        List<CashFlowMath.Flow> flows = new ArrayList<>();
        List<CfEvent> events = new ArrayList<>();
        Map<Long, String> names = new HashMap<>();

        // Mijozlar
        Map<Key, Agg> receive = group(open("CUSTOMER", branchId), today, today.plusDays(OVERDUE_COLLECT_DAYS), end);
        Map<Long, Discipline> disc = discipline(receive, branchId, today);
        BigDecimal inLow = BigDecimal.ZERO;
        BigDecimal inMid = BigDecimal.ZERO;
        BigDecimal inHigh = BigDecimal.ZERO;
        Map<Long, BigDecimal> overdueByCustomer = new HashMap<>();
        List<Object[]> receiveRows = new ArrayList<>();
        for (Map.Entry<Key, Agg> e : receive.entrySet()) {
            Discipline d = disc.get(e.getKey().partyId());
            BigDecimal r6 = d == null ? null : d.r6();
            BigDecimal r3 = d == null || d.r3() == null ? r6 : d.r3();
            BigDecimal x = DebtMath.expected(e.getValue().open, r6);
            BigDecimal y = DebtMath.expected(e.getValue().open, r3);
            flows.add(new CashFlowMath.Flow(e.getKey().date(), x.min(y), x, x.max(y)));
            inLow = inLow.add(x.min(y));
            inMid = inMid.add(x);
            inHigh = inHigh.add(x.max(y));
            if (e.getValue().overdue) {
                overdueByCustomer.merge(e.getKey().partyId(), e.getValue().open, BigDecimal::add);
            }
            receiveRows.add(new Object[] {e.getKey(), e.getValue(), x, d});
        }

        // Ta'minotchilar
        Map<Key, Agg> pay = group(open("SUPPLIER", branchId), today, today.plusDays(1), end);
        BigDecimal outSup = BigDecimal.ZERO;
        for (Map.Entry<Key, Agg> e : pay.entrySet()) {
            BigDecimal v = e.getValue().open;
            flows.add(new CashFlowMath.Flow(e.getKey().date(), v.negate(), v.negate(), v.negate()));
            outSup = outSup.add(v);
        }

        // Doimiy xarajatlar
        Recurring rec = recurring(branchId, today);
        List<LocalDate> salaryDates = new ArrayList<>();
        BigDecimal outSalary = BigDecimal.ZERO;
        if (rec.salary().signum() > 0) {
            for (YearMonth ym = YearMonth.from(today); !ym.atDay(1).isAfter(end); ym = ym.plusMonths(1)) {
                LocalDate d = ym.atDay(Math.min(rec.salaryDay(), ym.lengthOfMonth()));
                if (d.isAfter(today) && !d.isAfter(end)) {
                    salaryDates.add(d);
                    flows.add(new CashFlowMath.Flow(d, rec.salary().negate(), rec.salary().negate(), rec.salary().negate()));
                    outSalary = outSalary.add(rec.salary());
                }
            }
        }
        BigDecimal daily = CashFlowMath.daily(rec.other());
        BigDecimal outOther = daily.multiply(BigDecimal.valueOf(days));

        List<CashFlowMath.Point> series = CashFlowMath.series(today, days, start, flows, daily);
        Map<LocalDate, BigDecimal> balance = new HashMap<>();
        series.forEach(p -> balance.put(p.date(), p.mid()));

        // Nomlar
        List<Long> ids = new ArrayList<>();
        receive.keySet().forEach(k -> ids.add(k.partyId()));
        pay.keySet().forEach(k -> ids.add(k.partyId()));
        if (!ids.isEmpty()) {
            jdbc.sql("SELECT id, name FROM counterparty WHERE id IN (:ids)").param("ids", ids.stream().distinct().toList())
                    .query((rs, i) -> names.put(rs.getLong("id"), rs.getString("name"))).list();
        }

        for (Object[] row : receiveRows) {
            Key k = (Key) row[0];
            Agg a = (Agg) row[1];
            Discipline d = (Discipline) row[3];
            LocalDate date = k.date().isAfter(today) ? k.date() : today.plusDays(1);
            events.add(new CfEvent(date, EventKind.RECEIVE, k.partyId(), names.get(k.partyId()), a.docs, new Money((BigDecimal) row[2]).toString(),
                    certainty(d == null ? null : d.r6()), d == null || d.lastPay() == null ? null : (int) ChronoUnit.DAYS.between(d.lastPay(), today),
                    a.overdue, str(balance.get(date))));
        }
        for (Map.Entry<Key, Agg> e : pay.entrySet()) {
            LocalDate date = e.getKey().date().isAfter(today) ? e.getKey().date() : today.plusDays(1);
            events.add(new CfEvent(date, EventKind.PAY_SUPPLIER, e.getKey().partyId(), names.get(e.getKey().partyId()), e.getValue().docs,
                    new Money(e.getValue().open.negate()).toString(), Certainty.EXACT, null, e.getValue().overdue, str(balance.get(date))));
        }
        for (LocalDate d : salaryDates) {
            events.add(new CfEvent(d, EventKind.SALARY, null, null, rec.employees(), new Money(rec.salary().negate()).toString(), Certainty.MONTHLY,
                    null, false, str(balance.get(d))));
        }
        BigDecimal big = BigDecimal.valueOf(BIG_FROM);
        List<CfEvent> bigEvents = events.stream().filter(e -> Money.ofStored(e.amount()).amount().abs().compareTo(big) >= 0).toList();
        if (bigEvents.isEmpty()) {
            bigEvents = events.stream().sorted(Comparator.comparing((CfEvent e) -> Money.ofStored(e.amount()).amount().abs()).reversed()).limit(10).toList();
        }
        bigEvents = bigEvents.stream().sorted(Comparator.comparing(CfEvent::date).thenComparing(e -> Money.ofStored(e.amount()))).limit(50).toList();

        CashFlowMath.Point low = CashFlowMath.lowest(series);
        CashFlowMath.Point neg = CashFlowMath.firstNegative(series);
        CfShortfall shortfall = null;
        if (neg != null) {
            CfEvent cause = events.stream().filter(e -> e.date().equals(neg.date()) && Money.ofStored(e.amount()).isNegative())
                    .min(Comparator.comparing(e -> Money.ofStored(e.amount()))).orElse(null);
            BigDecimal until = BigDecimal.ZERO;
            for (Object[] row : receiveRows) {
                LocalDate date = ((Key) row[0]).date().isAfter(today) ? ((Key) row[0]).date() : today.plusDays(1);
                if (!date.isAfter(neg.date())) {
                    until = until.add((BigDecimal) row[2]);
                }
            }
            Map.Entry<Long, BigDecimal> collect = overdueByCustomer.entrySet().stream().max(Map.Entry.comparingByValue()).orElse(null);
            LocalDate recover = series.stream().filter(p -> p.date().isAfter(neg.date()) && p.mid().signum() >= 0).map(CashFlowMath.Point::date)
                    .findFirst().orElse(null);
            shortfall = new CfShortfall(neg.date(), new Money(neg.mid().negate()).toString(), cause == null ? null : cause.name(),
                    cause == null ? null : new Money(Money.ofStored(cause.amount()).amount().negate()).toString(), new Money(until).toString(),
                    collect == null ? null : names.get(collect.getKey()), collect == null ? null : new Money(collect.getValue()).toString(), recover);
        }
        CashFlowMath.Point last = series.getLast();
        BigDecimal outflow = outSup.add(outSalary).add(outOther);
        return new CashFlowView(branchId, today, days, str(cash), str(bank), str(terminal), str(start), str(inMid), str(inLow), str(inHigh), str(outSup),
                str(outSalary), str(outOther), str(outflow), str(last.low()), str(last.mid()), str(last.high()), low.date(), str(low.mid()), shortfall,
                series.stream().map(p -> new CfPoint(p.date(), str(p.low()), str(p.mid()), str(p.high()))).toList(), bigEvents, str(big));
    }

    private static String str(BigDecimal v) {
        return new Money(v == null ? BigDecimal.ZERO : v.setScale(2, java.math.RoundingMode.HALF_UP)).toString();
    }

    private static Certainty certainty(BigDecimal r6) {
        if (r6 == null) {
            return Certainty.UNKNOWN;
        }
        return r6.compareTo(new BigDecimal("0.9")) >= 0 ? Certainty.LIKELY : r6.compareTo(new BigDecimal("0.5")) >= 0 ? Certainty.MAYBE : Certainty.DOUBTFUL;
    }

    /** Ochiq hujjatlar (eng eskisi birinchi) — Aging bilan bir tartib. */
    private List<Doc> open(String side, Long branchId) {
        return jdbc.sql("""
                SELECT branch_id, counterparty_id, due_date, open_amount FROM party_doc_balance
                WHERE side = :s AND own_rows > 0 AND open_amount <> 0 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                ORDER BY branch_id, counterparty_id, coalesce(due_date, (first_at AT TIME ZONE 'Asia/Tashkent')::date), first_at, doc_id""")
                .param("s", side).param("b", branchId)
                .query((rs, i) -> new Doc(rs.getLong("branch_id"), rs.getLong("counterparty_id"),
                        rs.getDate("due_date") == null ? null : rs.getDate("due_date").toLocalDate(), new Money(rs.getBigDecimal("open_amount"))))
                .list();
    }

    /**
     * Avans (manfiy qoldiq) eng eski qarzdan ayrilgach, muddatli qarz (kontragent, sana) bo'yicha: muddati o'tgani — overdueDate ga, ufqdan
     * keyingilari va muddatsizlari kirmaydi.
     */
    private static Map<Key, Agg> group(List<Doc> docs, LocalDate today, LocalDate overdueDate, LocalDate end) {
        Map<Key, Agg> out = new LinkedHashMap<>();
        int i = 0;
        while (i < docs.size()) {
            Doc first = docs.get(i);
            int j = i;
            Money advance = Money.ZERO;
            while (j < docs.size() && docs.get(j).branchId() == first.branchId() && docs.get(j).partyId() == first.partyId()) {
                if (docs.get(j).open().isNegative()) {
                    advance = advance.minus(docs.get(j).open());
                }
                j++;
            }
            for (int k = i; k < j; k++) {
                Doc d = docs.get(k);
                if (!d.open().isPositive()) {
                    continue;
                }
                Money open = d.open();
                if (advance.isPositive()) {
                    Money used = advance.compareTo(open) >= 0 ? open : advance;
                    open = open.minus(used);
                    advance = advance.minus(used);
                }
                if (!open.isPositive() || d.due() == null) {
                    continue;
                }
                boolean overdue = !d.due().isAfter(today);
                LocalDate date = overdue ? overdueDate : d.due();
                if (date.isAfter(end)) {
                    continue;
                }
                Agg a = out.computeIfAbsent(new Key(d.partyId(), date), x -> new Agg());
                a.docs++;
                a.overdue |= overdue;
                a.open = a.open.add(open.amount());
            }
            i = j;
        }
        return out;
    }

    private Map<Long, Discipline> discipline(Map<Key, Agg> receive, Long branchId, LocalDate today) {
        Map<Long, Discipline> out = new HashMap<>();
        List<Long> ids = receive.keySet().stream().map(Key::partyId).distinct().toList();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT counterparty_id,
                       sum(amount) FILTER (WHERE doc_type = 'SV' AND applies_doc_type IS NULL AND amount > 0) AS sold6,
                       -sum(amount) FILTER (WHERE doc_type = 'MT') AS paid6,
                       sum(amount) FILTER (WHERE doc_type = 'SV' AND applies_doc_type IS NULL AND amount > 0 AND occurred_at >= :f3) AS sold3,
                       -sum(amount) FILTER (WHERE doc_type = 'MT' AND occurred_at >= :f3) AS paid3,
                       max((occurred_at AT TIME ZONE 'Asia/Tashkent')::date) FILTER (WHERE doc_type = 'MT' AND amount < 0 AND NOT EXISTS (
                           SELECT 1 FROM party_ledger r WHERE r.doc_type = party_ledger.doc_type AND r.doc_id = party_ledger.doc_id AND r.amount > 0)) AS last_pay
                FROM party_ledger
                WHERE side = 'CUSTOMER' AND counterparty_id IN (:ids) AND occurred_at >= :f6 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                GROUP BY counterparty_id""")
                .param("ids", ids).param("b", branchId)
                .param("f6", start(today.minusMonths(6))).param("f3", start(today.minusMonths(3)))
                .query((rs, i) -> out.put(rs.getLong("counterparty_id"), new Discipline(DebtMath.ratio(rs.getBigDecimal("paid6"), rs.getBigDecimal("sold6")),
                        DebtMath.ratio(rs.getBigDecimal("paid3"), rs.getBigDecimal("sold3")),
                        rs.getDate("last_pay") == null ? null : rs.getDate("last_pay").toLocalDate())))
                .list();
        return out;
    }

    private static java.sql.Timestamp start(LocalDate d) {
        return java.sql.Timestamp.from(d.atStartOfDay(TASHKENT).toInstant());
    }

    private record Recurring(BigDecimal salary, int salaryDay, int employees, BigDecimal other) {}

    /** Oxirgi 3 tugagan oy: o'rtacha oylik maosh (va oxirgi maosh kuni, nechta xodimga) va boshqa xarajatlar. */
    private Recurring recurring(Long branchId, LocalDate today) {
        YearMonth cur = YearMonth.from(today);
        LocalDate f = cur.minusMonths(3).atDay(1);
        LocalDate t = cur.minusMonths(1).atEndOfMonth();
        BigDecimal[] sums = {BigDecimal.ZERO, BigDecimal.ZERO};
        java.util.Set<String> months = new java.util.HashSet<>();
        LocalDate[] lastSalary = {null};
        jdbc.sql("""
                SELECT c.op_date, i.system, lower(i.name) AS name, c.amount
                FROM cash_op c JOIN expense_item i ON i.id = c.expense_item_id
                WHERE c.direction = 'OUT' AND c.status = 'POSTED' AND c.source NOT IN ('SHORTAGE', 'ADVANCE') AND c.op_date BETWEEN :f AND :t
                  AND (CAST(:b AS BIGINT) IS NULL OR c.branch_id = :b)""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query((rs, i) -> {
                    LocalDate d = rs.getDate("op_date").toLocalDate();
                    months.add(YearMonth.from(d).toString());
                    boolean salary = rs.getBoolean("system")
                            && ProfitLossReport.SYSTEM_ITEMS.get(rs.getString("name")) == ProfitLossReport.ExpenseGroup.SALARY;
                    sums[salary ? 0 : 1] = sums[salary ? 0 : 1].add(rs.getBigDecimal("amount"));
                    if (salary && (lastSalary[0] == null || d.isAfter(lastSalary[0]))) {
                        lastSalary[0] = d;
                    }
                    return 0;
                })
                .list();
        BigDecimal n = BigDecimal.valueOf(Math.max(1, months.size()));
        Long employees = jdbc.sql("SELECT count(*) FROM employee WHERE status = 'ACTIVE' AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)")
                .param("b", branchId).query(Long.class).single();
        return new Recurring(sums[0].divide(n, 2, java.math.RoundingMode.HALF_UP), lastSalary[0] == null ? 10 : lastSalary[0].getDayOfMonth(),
                employees == null ? 0 : employees.intValue(), sums[1].divide(n, 2, java.math.RoundingMode.HALF_UP));
    }
}
