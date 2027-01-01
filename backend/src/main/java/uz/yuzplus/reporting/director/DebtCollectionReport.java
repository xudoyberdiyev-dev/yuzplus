package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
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
import uz.yuzplus.finance.DebtSummaries;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * DH2 · R4 Qarz va undirish (dizayn {@code design/direktor-hisobotlari/Qarz.html}). Mijozlar qarzi va muddat guruhlari — «Mijozlar
 * qarzi» bilan bitta manba ({@link DebtSummaries#byParty}: avans eng eski qarzdan ayriladi). Qo'shimcha:
 * <ul>
 * <li>DSO = qarz / oxirgi 90 kun savdosi × 90; shartnoma bo'yicha — qarzdorlar to'lov sharti (kun), qarz bilan vaznlangan.</li>
 * <li>30 kunda qaytishi kutiladi = Σ (muddati o'tgan + 30 kun ichida muddati keladigan ochiq hujjatlar) × mijoz to'lov intizomi
 * (oxirgi 6 oy: to'langan / sotilgan); oraliq — oxirgi 3 oy va 6 oy intizomining kichigi/kattasi.</li>
 * <li>Xavf — {@link DebtMath#risk}.</li>
 * <li>Qarz manbai (ochiq sotuv hujjatlari, avans FIFO bilan ayrilgach): NAQD buyurtma reysda topshirilgan, lekin pul olinmagan — haydovchi
 * (reys haydovchisi); qolgan sotuvlar — operator qarzga rasmiylashtirgan (mijoz zonasi operatori / biriktirilgan operator, bo'lmasa
 * buyurtmani yaratgan xodim); sotuvdan boshqa hujjatlar (boshlang'ich qoldiq va h.k.) — «boshqa».</li>
 * </ul>
 */
@Service
class DebtCollectionReport {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int TOP = 50;
    static final int DSO_DAYS = 90;

    public record DebtAging(String notDue, String d1to30, String d31to60, String d61to90, String d90plus) {}

    public record DebtRange(String low, String mid, String high) {}

    public record SourcePerson(@Schema(nullable = true) Long employeeId, @Schema(nullable = true, description = "null — aniqlanmagan") String name,
            int docs, String amount) {}

    public record DebtSources(String operatorTotal, List<SourcePerson> operators, String driverTotal, List<SourcePerson> drivers,
            @Schema(description = "Sotuvdan boshqa hujjatlar (boshlang'ich qoldiq va h.k.)") String other) {}

    public record DebtCustomer(long counterpartyId, String name, @Schema(nullable = true) String phone, String debt, String overdue,
            @Schema(description = "Eng eski muddati o'tgan hujjat necha kun kechikkan") int maxOverdueDays,
            @Schema(nullable = true, description = "Muddati o'tgan qarz bo'lsa — oxirgi to'lovdan beri (to'lov bo'lmagan — eng eski ochiq hujjatdan) kun")
            Integer silentDays,
            @Schema(nullable = true) String creditLimit, int score, DebtMath.Level level, DebtMath.Advice advice, boolean overLimit, boolean growing,
            DebtSources sources) {}

    public enum InsightKind {
        /** count, pct: muddati o'tgan qarzning pct % i atigi count ta mijozda */
        CONCENTRATION,
        /** name (zona), days (zona DSO), diff (kompaniyadan farq, kun) */
        ZONE_DSO,
        /** name (mijoz), score, days (kechikish) */
        TOP_RISK,
        /** pct, amount: qarzning pct % i — haydovchi naqd olmay topshirgan yetkazishlardan */
        DRIVER_SHARE
    }

    public record DebtInsight(InsightKind kind, @Schema(nullable = true) String name, @Schema(nullable = true) Integer count,
            @Schema(nullable = true) String pct, @Schema(nullable = true) Integer days, @Schema(nullable = true) Integer diff,
            @Schema(nullable = true) Integer score, @Schema(nullable = true) String amount) {}

    public record DebtCollectionView(@Schema(nullable = true) Long branchId, LocalDate today, String debt, int customers, String overdue,
            @Schema(description = "Muddati o'tgan ulushi, %, 1 kasr") String overduePct, @Schema(nullable = true) Integer dso,
            @Schema(nullable = true, description = "Shartnoma bo'yicha o'rtacha to'lov sharti, kun") Integer contractDays, DebtRange expected30,
            DebtAging aging, String operatorTotal, String driverTotal, String otherTotal, List<DebtInsight> insights, List<DebtCustomer> rows) {}

    private record Info(String name, String phone, BigDecimal limit, Integer days, Integer silent) {}

    private record Discipline(BigDecimal r6, BigDecimal r3, BigDecimal growth30) {}

    private record OpenDoc(long branchId, long customerId, String src, Long empId, Money open) {}

    private static final class Acc {
        final Map<Long, SourceAcc> operators = new LinkedHashMap<>();
        final Map<Long, SourceAcc> drivers = new LinkedHashMap<>();
        Money operator = Money.ZERO;
        Money driver = Money.ZERO;
        Money other = Money.ZERO;
    }

    private static final class SourceAcc {
        final Long id;
        final String name;
        int docs;
        Money amount = Money.ZERO;

        SourceAcc(Long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private final JdbcClient jdbc;
    private final DebtSummaries debts;
    private final Clock clock;

    DebtCollectionReport(JdbcClient jdbc, DebtSummaries debts, Clock clock) {
        this.jdbc = jdbc;
        this.debts = debts;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public DebtCollectionView report(Actor actor, Long requestedBranch, Integer limit) {
        Long branchId = requestedBranch == null && !actor.allBranches() ? actor.branchId() : requestedBranch;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        int top = limit == null ? TOP : Math.max(1, Math.min(1000, limit));
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));

        Map<Long, DebtSummaries.PartyDebt> byParty = new LinkedHashMap<>();
        debts.byParty(actor, Side.CUSTOMER, branchId).forEach((id, d) -> {
            if (Money.ofStored(d.debt()).isPositive()) {
                byParty.put(id, d);
            }
        });
        Money total = Money.ZERO;
        Money overdue = Money.ZERO;
        Money a1 = Money.ZERO;
        Money a2 = Money.ZERO;
        Money a3 = Money.ZERO;
        Money a4 = Money.ZERO;
        for (DebtSummaries.PartyDebt d : byParty.values()) {
            total = total.plus(Money.ofStored(d.debt()));
            overdue = overdue.plus(Money.ofStored(d.overdue()));
            a1 = a1.plus(Money.ofStored(d.d1to30()));
            a2 = a2.plus(Money.ofStored(d.d31to60()));
            a3 = a3.plus(Money.ofStored(d.d61to90()));
            a4 = a4.plus(Money.ofStored(d.d90plus()));
        }
        Money notDue = total.minus(overdue);

        Money sales90 = sales(branchId, today.minusDays(DSO_DAYS - 1L), today);
        Integer dso = DebtMath.dso(total.amount(), sales90.amount(), DSO_DAYS);

        Map<Long, Info> info = info(byParty, branchId, today);
        Integer contractDays = contractDays(byParty, info);
        Map<Long, Discipline> disc = discipline(byParty, branchId, today);
        Map<Long, Money> due30 = due30(byParty, branchId, today.plusDays(30));
        BigDecimal low = BigDecimal.ZERO;
        BigDecimal mid = BigDecimal.ZERO;
        BigDecimal high = BigDecimal.ZERO;
        for (Map.Entry<Long, DebtSummaries.PartyDebt> e : byParty.entrySet()) {
            Money due = due30.getOrDefault(e.getKey(), Money.ZERO);
            Money debt = Money.ofStored(e.getValue().debt());
            BigDecimal amount = (due.compareTo(debt) > 0 ? debt : due).amount();
            Discipline d = disc.get(e.getKey());
            BigDecimal r6 = d == null ? null : d.r6();
            BigDecimal r3 = d == null || d.r3() == null ? r6 : d.r3();
            BigDecimal x = DebtMath.expected(amount, r6);
            BigDecimal y = DebtMath.expected(amount, r3);
            mid = mid.add(x);
            low = low.add(x.min(y));
            high = high.add(x.max(y));
        }

        Map<Long, Acc> sources = sources(byParty, branchId);
        Money opTotal = Money.ZERO;
        Money drTotal = Money.ZERO;
        Money otherTotal = Money.ZERO;
        for (Acc a : sources.values()) {
            opTotal = opTotal.plus(a.operator);
            drTotal = drTotal.plus(a.driver);
            otherTotal = otherTotal.plus(a.other);
        }

        List<DebtCustomer> all = new ArrayList<>();
        for (Map.Entry<Long, DebtSummaries.PartyDebt> e : byParty.entrySet()) {
            DebtSummaries.PartyDebt d = e.getValue();
            Info in = info.get(e.getKey());
            Discipline ds = disc.get(e.getKey());
            DebtMath.Risk r = DebtMath.risk(new DebtMath.Input(Money.ofStored(d.debt()).amount(), Money.ofStored(d.overdue()).amount(), d.maxOverdueDays(),
                    in == null ? null : in.limit(), ds == null ? null : ds.growth30(), ds == null ? null : ds.r6(), total.amount()));
            Acc a = sources.getOrDefault(e.getKey(), new Acc());
            boolean late = Money.ofStored(d.overdue()).isPositive();
            all.add(new DebtCustomer(e.getKey(), in == null ? "" : in.name(), in == null ? null : in.phone(), d.debt(), d.overdue(),
                    d.maxOverdueDays(), late && in != null ? in.silent() : null, in == null || in.limit() == null ? null : new Money(in.limit()).toString(),
                    r.score(), r.level(), r.advice(), r.overLimit(), r.growing(),
                    new DebtSources(a.operator.toString(), people(a.operators), a.driver.toString(), people(a.drivers), a.other.toString())));
        }
        all.sort(Comparator.comparingInt(DebtCustomer::score).reversed()
                .thenComparing((DebtCustomer c) -> Money.ofStored(c.overdue()), Comparator.reverseOrder())
                .thenComparing((DebtCustomer c) -> Money.ofStored(c.debt()), Comparator.reverseOrder()));

        List<DebtInsight> insights = insights(all, total, overdue, opTotal, drTotal, dso, branchId, today);
        return new DebtCollectionView(branchId, today, total.toString(), byParty.size(), overdue.toString(), pct(overdue, total), dso, contractDays,
                new DebtRange(scale(low), scale(mid), scale(high)),
                new DebtAging(notDue.toString(), a1.toString(), a2.toString(), a3.toString(), a4.toString()), opTotal.toString(), drTotal.toString(),
                otherTotal.toString(), insights, all.size() > top ? List.copyOf(all.subList(0, top)) : all);
    }

    private static String scale(BigDecimal v) {
        return new Money(v.setScale(2, RoundingMode.HALF_UP)).toString();
    }

    private static String pct(Money part, Money whole) {
        if (!whole.isPositive()) {
            return "0.0";
        }
        return part.amount().multiply(BigDecimal.valueOf(100)).divide(whole.amount(), 1, RoundingMode.HALF_UP).toPlainString();
    }

    private static List<SourcePerson> people(Map<Long, SourceAcc> m) {
        return m.values().stream()
                .sorted(Comparator.comparing((SourceAcc s) -> s.amount, Comparator.reverseOrder()))
                .map(s -> new SourcePerson(s.id, s.name, s.docs, s.amount.toString()))
                .toList();
    }

    private List<DebtInsight> insights(List<DebtCustomer> all, Money total, Money overdue, Money op, Money dr, Integer dso, Long branchId,
            LocalDate today) {
        List<DebtInsight> out = new ArrayList<>();
        if (overdue.isPositive()) {
            List<Money> od = all.stream().map(c -> Money.ofStored(c.overdue())).filter(Money::isPositive).sorted(Comparator.reverseOrder()).toList();
            Money acc = Money.ZERO;
            int n = 0;
            for (Money m : od) {
                acc = acc.plus(m);
                n++;
                if (acc.amount().multiply(BigDecimal.valueOf(2)).compareTo(overdue.amount()) >= 0) {
                    break;
                }
            }
            if (n < od.size()) {
                out.add(new DebtInsight(InsightKind.CONCENTRATION, null, n, pct(acc, overdue), null, null, null, acc.toString()));
            }
        }
        if (dso != null) {
            zoneDso(branchId, today).ifPresent(z -> {
                int diff = z.days() - dso;
                if (diff >= 5) {
                    out.add(new DebtInsight(InsightKind.ZONE_DSO, z.name(), null, null, z.days(), diff, null, null));
                }
            });
        }
        all.stream().filter(c -> c.level() == DebtMath.Level.HIGH).findFirst()
                .ifPresent(c -> out.add(new DebtInsight(InsightKind.TOP_RISK, c.name(), null, null, c.maxOverdueDays(), null, c.score(), c.debt())));
        if (dr.isPositive()) {
            out.add(new DebtInsight(InsightKind.DRIVER_SHARE, null, null, pct(dr, op.plus(dr)), null, null, null, dr.toString()));
        }
        return out;
    }

    private record ZoneDso(String name, int days) {}

    /** Eng katta DSO li savdo zonasi (zona qarzi / zona 90 kunlik savdosi × 90). */
    private java.util.Optional<ZoneDso> zoneDso(Long branchId, LocalDate today) {
        return jdbc.sql("""
                WITH d AS (
                    SELECT t.sales_zone_id AS z, sum(b.open_amount) AS debt FROM party_doc_balance b
                    JOIN counterparty_branch_terms t ON t.counterparty_id = b.counterparty_id AND t.branch_id = b.branch_id
                    WHERE b.side = 'CUSTOMER' AND b.own_rows > 0 AND b.open_amount <> 0 AND t.sales_zone_id IS NOT NULL
                      AND (CAST(:b AS BIGINT) IS NULL OR b.branch_id = :b)
                    GROUP BY 1),
                s AS (
                    SELECT t.sales_zone_id AS z, sum(sa.total) AS sales FROM sale sa
                    JOIN counterparty_branch_terms t ON t.counterparty_id = sa.customer_id AND t.branch_id = sa.branch_id
                    WHERE sa.status = 'POSTED' AND sa.sale_date BETWEEN :f AND :t AND t.sales_zone_id IS NOT NULL
                      AND (CAST(:b AS BIGINT) IS NULL OR sa.branch_id = :b)
                    GROUP BY 1)
                SELECT z.name, round(d.debt * :days / s.sales) AS dso
                FROM d JOIN s ON s.z = d.z JOIN sales_zone z ON z.id = d.z
                WHERE s.sales > 0 AND d.debt > 0
                ORDER BY dso DESC, z.name LIMIT 1""")
                .param("b", branchId).param("f", Date.valueOf(today.minusDays(DSO_DAYS - 1L))).param("t", Date.valueOf(today))
                .param("days", DSO_DAYS)
                .query((rs, i) -> new ZoneDso(rs.getString("name"), rs.getBigDecimal("dso").intValue()))
                .optional();
    }

    private Money sales(Long branchId, LocalDate f, LocalDate t) {
        BigDecimal v = jdbc.sql("""
                SELECT coalesce(sum(total), 0) FROM sale
                WHERE status = 'POSTED' AND sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("f", Date.valueOf(f)).param("t", Date.valueOf(t)).param("b", branchId)
                .query(BigDecimal.class).single();
        return new Money(v);
    }

    /** Nomi, telefon, kredit limiti (filiallar yig'indisi; birortasida limit yo'q — null), to'lov sharti, oxirgi to'lovdan beri kun. */
    private Map<Long, Info> info(Map<Long, DebtSummaries.PartyDebt> byParty, Long branchId, LocalDate today) {
        Map<Long, Info> out = new HashMap<>();
        if (byParty.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT c.id, c.name, c.phone,
                       (SELECT CASE WHEN count(*) > 0 AND count(*) = count(t.credit_limit) THEN sum(t.credit_limit) END
                        FROM counterparty_branch_terms t WHERE t.counterparty_id = c.id AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)) AS lim,
                       (SELECT max(t.payment_days) FROM counterparty_branch_terms t
                        WHERE t.counterparty_id = c.id AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)) AS days,
                       coalesce(
                         (SELECT max((p.occurred_at AT TIME ZONE 'Asia/Tashkent')::date) FROM party_ledger p
                          WHERE p.counterparty_id = c.id AND p.side = 'CUSTOMER' AND p.doc_type = 'MT' AND p.amount < 0
                            AND NOT EXISTS (SELECT 1 FROM party_ledger r WHERE r.doc_type = p.doc_type AND r.doc_id = p.doc_id AND r.amount > 0)
                            AND (CAST(:b AS BIGINT) IS NULL OR p.branch_id = :b)),
                         (SELECT min((d.first_at AT TIME ZONE 'Asia/Tashkent')::date) FROM party_doc_balance d
                          WHERE d.counterparty_id = c.id AND d.side = 'CUSTOMER' AND d.own_rows > 0 AND d.open_amount > 0
                            AND (CAST(:b AS BIGINT) IS NULL OR d.branch_id = :b))) AS since
                FROM counterparty c WHERE c.id IN (:ids)""")
                .param("b", branchId).param("ids", byParty.keySet())
                .query((rs, i) -> {
                    Date since = rs.getDate("since");
                    out.put(rs.getLong("id"), new Info(rs.getString("name"), rs.getString("phone"), rs.getBigDecimal("lim"),
                            Rows.intOrNull(rs, "days"),
                            since == null ? null : (int) Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(since.toLocalDate(), today))));
                    return 0;
                })
                .list();
        return out;
    }

    private static Integer contractDays(Map<Long, DebtSummaries.PartyDebt> byParty, Map<Long, Info> info) {
        BigDecimal w = BigDecimal.ZERO;
        BigDecimal s = BigDecimal.ZERO;
        for (Map.Entry<Long, DebtSummaries.PartyDebt> e : byParty.entrySet()) {
            Info in = info.get(e.getKey());
            if (in != null && in.days() != null) {
                BigDecimal d = Money.ofStored(e.getValue().debt()).amount();
                w = w.add(d);
                s = s.add(d.multiply(BigDecimal.valueOf(in.days())));
            }
        }
        return w.signum() > 0 ? s.divide(w, 0, RoundingMode.HALF_UP).intValue() : null;
    }

    /** To'lov intizomi (6 va 3 oy: to'langan / sotilgan) va oxirgi 30 kunda qarz o'zgarishi — jurnaldan. */
    private Map<Long, Discipline> discipline(Map<Long, DebtSummaries.PartyDebt> byParty, Long branchId, LocalDate today) {
        Map<Long, Discipline> out = new HashMap<>();
        if (byParty.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT counterparty_id,
                       sum(amount) FILTER (WHERE doc_type = 'SV' AND applies_doc_type IS NULL AND amount > 0 AND occurred_at >= :f6) AS sold6,
                       -sum(amount) FILTER (WHERE doc_type = 'MT' AND occurred_at >= :f6) AS paid6,
                       sum(amount) FILTER (WHERE doc_type = 'SV' AND applies_doc_type IS NULL AND amount > 0 AND occurred_at >= :f3) AS sold3,
                       -sum(amount) FILTER (WHERE doc_type = 'MT' AND occurred_at >= :f3) AS paid3,
                       sum(amount) FILTER (WHERE occurred_at >= :f30) AS growth
                FROM party_ledger
                WHERE side = 'CUSTOMER' AND counterparty_id IN (:ids) AND occurred_at >= :f6 AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                GROUP BY counterparty_id""")
                .param("ids", byParty.keySet()).param("b", branchId)
                .param("f6", start(today.minusMonths(6))).param("f3", start(today.minusMonths(3))).param("f30", start(today.minusDays(30)))
                .query((rs, i) -> {
                    out.put(rs.getLong("counterparty_id"), new Discipline(DebtMath.ratio(rs.getBigDecimal("paid6"), rs.getBigDecimal("sold6")),
                            DebtMath.ratio(rs.getBigDecimal("paid3"), rs.getBigDecimal("sold3")), rs.getBigDecimal("growth")));
                    return 0;
                })
                .list();
        return out;
    }

    private static java.sql.Timestamp start(LocalDate d) {
        return java.sql.Timestamp.from(d.atStartOfDay(TASHKENT).toInstant());
    }

    /** Muddati o'tgan + 30 kun ichida muddati keladigan ochiq qarz (muddatsiz hujjat kirmaydi). */
    private Map<Long, Money> due30(Map<Long, DebtSummaries.PartyDebt> byParty, Long branchId, LocalDate until) {
        Map<Long, Money> out = new HashMap<>();
        if (byParty.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT counterparty_id, sum(open_amount) AS due FROM party_doc_balance
                WHERE side = 'CUSTOMER' AND own_rows > 0 AND open_amount > 0 AND due_date <= :u AND counterparty_id IN (:ids)
                  AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)
                GROUP BY counterparty_id""")
                .param("u", Date.valueOf(until)).param("ids", byParty.keySet()).param("b", branchId)
                .query((rs, i) -> {
                    out.put(rs.getLong("counterparty_id"), new Money(rs.getBigDecimal("due")));
                    return 0;
                })
                .list();
        return out;
    }

    /** Qarz manbai: ochiq hujjatlar (eng eskisi birinchi), avans (manfiy qoldiq) eng eski qarzdan ayriladi — Aging bilan bir qoida. */
    private Map<Long, Acc> sources(Map<Long, DebtSummaries.PartyDebt> byParty, Long branchId) {
        Map<Long, Acc> out = new HashMap<>();
        if (byParty.isEmpty()) {
            return out;
        }
        List<OpenDoc> docs = jdbc.sql("""
                SELECT b.branch_id, b.counterparty_id, b.open_amount,
                       CASE WHEN b.doc_type <> 'SV' OR sa.id IS NULL THEN 'OTHER'
                            WHEN o.payment_type = 'CASH' AND st.driver_id IS NOT NULL THEN 'DRIVER'
                            ELSE 'OPERATOR' END AS src,
                       CASE WHEN b.doc_type <> 'SV' OR sa.id IS NULL THEN NULL
                            WHEN o.payment_type = 'CASH' AND st.driver_id IS NOT NULL THEN st.driver_id
                            ELSE coalesce(v.operator_id, o.created_by) END AS emp_id
                FROM party_doc_balance b
                LEFT JOIN sale sa ON b.doc_type = 'SV' AND sa.id = b.doc_id
                LEFT JOIN sales_order o ON o.id = sa.order_id
                LEFT JOIN sale_operator_v v ON v.sale_id = sa.id
                LEFT JOIN LATERAL (SELECT t.driver_id FROM trip_stop s JOIN trip t ON t.id = s.trip_id
                                   WHERE s.order_id = o.id AND s.outcome IN ('DELIVERED', 'PARTIAL')
                                   ORDER BY s.outcome_at DESC LIMIT 1) st ON true
                WHERE b.side = 'CUSTOMER' AND b.own_rows > 0 AND b.open_amount <> 0 AND b.counterparty_id IN (:ids)
                  AND (CAST(:b AS BIGINT) IS NULL OR b.branch_id = :b)
                ORDER BY b.branch_id, b.counterparty_id, coalesce(b.due_date, (b.first_at AT TIME ZONE 'Asia/Tashkent')::date), b.first_at, b.doc_id""")
                .param("ids", byParty.keySet()).param("b", branchId)
                .query((rs, i) -> new OpenDoc(rs.getLong("branch_id"), rs.getLong("counterparty_id"), rs.getString("src"),
                        rs.getObject("emp_id", Long.class), new Money(rs.getBigDecimal("open_amount"))))
                .list();
        Map<Long, String> names = new HashMap<>();
        List<Long> ids = docs.stream().map(OpenDoc::empId).filter(java.util.Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) {
            jdbc.sql("SELECT id, full_name FROM employee WHERE id IN (:ids)").param("ids", ids)
                    .query((rs, i) -> {
                        names.put(rs.getLong("id"), rs.getString("full_name"));
                        return 0;
                    }).list();
        }
        int i = 0;
        while (i < docs.size()) {
            OpenDoc first = docs.get(i);
            int j = i;
            Money advance = Money.ZERO;
            while (j < docs.size() && docs.get(j).branchId() == first.branchId() && docs.get(j).customerId() == first.customerId()) {
                if (docs.get(j).open().isNegative()) {
                    advance = advance.minus(docs.get(j).open());
                }
                j++;
            }
            Acc acc = out.computeIfAbsent(first.customerId(), k -> new Acc());
            for (int k = i; k < j; k++) {
                OpenDoc d = docs.get(k);
                if (!d.open().isPositive()) {
                    continue;
                }
                Money open = d.open();
                if (advance.isPositive()) {
                    Money used = advance.compareTo(open) >= 0 ? open : advance;
                    open = open.minus(used);
                    advance = advance.minus(used);
                }
                if (!open.isPositive()) {
                    continue;
                }
                switch (d.src()) {
                    case "DRIVER" -> {
                        acc.driver = acc.driver.plus(open);
                        add(acc.drivers, d.empId(), names);
                        acc.drivers.get(key(d.empId())).amount = acc.drivers.get(key(d.empId())).amount.plus(open);
                    }
                    case "OPERATOR" -> {
                        acc.operator = acc.operator.plus(open);
                        add(acc.operators, d.empId(), names);
                        acc.operators.get(key(d.empId())).amount = acc.operators.get(key(d.empId())).amount.plus(open);
                    }
                    default -> acc.other = acc.other.plus(open);
                }
            }
            i = j;
        }
        return out;
    }

    private static long key(Long id) {
        return id == null ? -1L : id;
    }

    private static void add(Map<Long, SourceAcc> m, Long id, Map<Long, String> names) {
        m.computeIfAbsent(key(id), k -> new SourceAcc(id, id == null ? null : names.get(id))).docs++;
    }
}
