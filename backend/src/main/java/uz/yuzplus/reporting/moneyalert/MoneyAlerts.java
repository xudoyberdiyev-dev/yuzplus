package uz.yuzplus.reporting.moneyalert;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * AI2-1 «Qarz va pul nazorati» (egasi 23.12.2026): oddiy qoidalar bilan ogohlantirish — faqat koʻrsatadi, hech narsani toʻxtatmaydi va
 * oʻzgartirmaydi (mavjud jurnallardan faqat oʻqiydi, oʻzi faqat {@code money_alert} ga yozadi). Bir holat — bir marta: qarz va naqd —
 * holat davri (mijoz × filial / haydovchi) uzluksiz davom etar ekan bitta ochiq yozuv ({@code money_alert_open_once}); chegirma —
 * buyurtma ({@code money_alert_once}); qayta va parallel tekshiruvda ham. Qoidalar — docs/v2/AI2-reja.md.
 */
@Service
public class MoneyAlerts {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    /** Katta chegirma: faqat shuncha kun ichida yuborilgan buyurtmalar (kalit yoqilganda eski tarix toʻlib ketmasin). */
    static final int DISCOUNT_LOOKBACK_DAYS = 30;
    static final int MAX_ROWS = 500;
    /** Notoʻgʻri narx: shuncha kun ichida yuborilgan qatorlar (har qator bir marta; 15 daqiqalik tekshiruv uzilsa ham ulguradi). */
    static final int PRICE_LOOKBACK_DAYS = 2;
    /** Toʻlov tarixi: shuncha kun ichida yopilgan hujjatlardan kechikib yopilganlar ulushi (AI2-2). */
    static final int HISTORY_DAYS = 180;

    enum Kind { DEBT_OVERDUE, CASH_UNHANDED, BIG_DISCOUNT, PRICE_OFF }

    @Schema(description = "Ogohlantirish. Summa — soʻm (satr); days — necha kun (qarz muddati oʻtgani / naqd topshirilmagani); "
            + "pct — eng katta chegirma foizi (BIG_DISCOUNT) yoki narx farqi foizi (PRICE_OFF); priorCount — shu mijoz boʻyicha oldingi "
            + "«toʻlamaslik xavfi» holatlari; reason — PRICE_OFF sababi; productName — PRICE_OFF qatoridagi mahsulot; closedTotal/lateClosed — "
            + "DEBT_OVERDUE: oxirgi 180 kunda yopilgan hujjatlar soni va ulardan muddatidan kech yopilganlari (toʻlov tarixi)")
    record AlertView(long id, long branchId, String branchName, Kind kind, String subjectType, long subjectId,
            @Schema(nullable = true) String subjectName, @Schema(nullable = true) String docNumber, @Schema(nullable = true) String amount,
            @Schema(nullable = true) Integer days, @Schema(nullable = true) String pct, int priorCount, OffsetDateTime detectedAt,
            @Schema(nullable = true) OffsetDateTime seenAt,
            @Schema(nullable = true, allowableValues = {"TYPE", "PRICE", "TYPE_PRICE"}) String reason,
            @Schema(nullable = true) String productName, @Schema(nullable = true) Integer closedTotal,
            @Schema(nullable = true) Integer lateClosed) {

        AlertView withHistory(int total, int late) {
            return new AlertView(id, branchId, branchName, kind, subjectType, subjectId, subjectName, docNumber, amount, days, pct, priorCount,
                    detectedAt, seenAt, reason, productName, total, late);
        }
    }

    @Schema(description = "Roʻyxat (eng yangi birinchi, koʻpi bilan 500) va tur boʻyicha koʻrilmaganlar soni")
    record AlertList(List<AlertView> items, Map<String, Integer> newByKind, int newTotal) {}

    private static final Logger log = LoggerFactory.getLogger(MoneyAlerts.class);

    private final JdbcClient jdbc;
    private final SystemSettings settings;
    private final PartyLedger ledger;
    private final Features features;
    private final TransactionTemplate tx;

    MoneyAlerts(JdbcClient jdbc, SystemSettings settings, PartyLedger ledger, Features features, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.ledger = ledger;
        this.features = features;
        this.tx = tx;
    }

    /**
     * Joriy kompaniyada barcha qoidalarni tekshiradi; yangi yozilgan holatlar soni (davom etayotgani qayta yozilmaydi). «Yangi imkoniyatlar»
     * kaliti oʻchiq kompaniyada hech narsa qilmaydi. Har qoida — alohida tranzaksiya: biri yiqilsa, qolganlari saqlanadi.
     */
    public int scan(Instant now) {
        if (!features.isOn(Feature.NEW_FEATURES)) {
            return 0;
        }
        return rule(Kind.DEBT_OVERDUE, () -> debtOverdue(now)) + rule(Kind.CASH_UNHANDED, () -> cashUnhanded(now))
                + rule(Kind.BIG_DISCOUNT, () -> bigDiscount(now)) + rule(Kind.PRICE_OFF, () -> priceOff(now));
    }

    private int rule(Kind kind, IntSupplier body) {
        try {
            Integer n = tx.execute(s -> {
                // Bir qoida bir vaqtda bitta tekshiruvda (parallel ishga tushsa — navbat bilan; takror yozuv yoʻq)
                // Kalit kompaniya sxemasi bilan (V162 yuzplus_lock_salt): boshqa kompaniyaning tekshiruvi bu navbatni kutmaydi
                jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(:k)::bigint # yuzplus_lock_salt())")
                        .param("k", "money_alert:" + kind.name())
                        .query((rs, i) -> 1)
                        .list();
                return body.getAsInt();
            });
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            log.warn("Pul nazorati: {} qoidasi bajarilmadi: {}", kind, e.getMessage());
            return 0;
        }
    }

    /** Holatning joriy qiymati: kim (filial, subyekt), summa, kun, hujjat raqami. */
    record Hit(long branchId, long subjectId, BigDecimal amount, int days, String docNumber) {}

    private record Open(long id, long branchId, long subjectId, BigDecimal amount, Integer days, String docNumber) {}

    /**
     * Holat davri: davom etayotgan holat (ochiq yozuv) — summa/kun yangilanadi, qayta yozilmaydi; yangi holat — yangi yozuv
     * (kalit «ep:&lt;boshlangan vaqt&gt;»); {@code keep} ga kirmagan ochiq yozuvlar — yopiladi. Mos kelish: {@code byBranch} — filial × subyekt,
     * aks holda faqat subyekt (haydovchi).
     */
    private int sync(Kind kind, String subjectType, List<Hit> hits, Map<Long, Hit> refresh, Set<Long> keep, boolean byBranch, Instant now) {
        List<Open> open = jdbc.sql("""
                SELECT id, branch_id, subject_id, amount, days, doc_number FROM money_alert
                WHERE kind = :k AND subject_type = :st AND closed_at IS NULL ORDER BY id""")
                .param("k", kind.name())
                .param("st", subjectType)
                .query((rs, i) -> new Open(rs.getLong("id"), rs.getLong("branch_id"), rs.getLong("subject_id"), rs.getBigDecimal("amount"),
                        rs.getObject("days", Integer.class), rs.getString("doc_number")))
                .list();
        Map<String, Open> byKey = new HashMap<>();
        for (Open o : open) {
            byKey.putIfAbsent(byBranch ? o.branchId() + ":" + o.subjectId() : String.valueOf(o.subjectId()), o);
        }
        Set<Long> touched = new HashSet<>();
        int created = 0;
        for (Hit h : hits) {
            Open o = byKey.get(byBranch ? h.branchId() + ":" + h.subjectId() : String.valueOf(h.subjectId()));
            if (o != null) {
                touched.add(o.id());
                refresh(o, h);
                continue;
            }
            created += jdbc.sql("""
                    INSERT INTO money_alert (branch_id, kind, subject_type, subject_id, ref_key, amount, days, doc_number, detected_at)
                    VALUES (:b, :k, :st, :s, :ref, :a, :d, :dn, :now) ON CONFLICT DO NOTHING""")
                    .param("b", h.branchId())
                    .param("k", kind.name())
                    .param("st", subjectType)
                    .param("s", h.subjectId())
                    .param("ref", "ep:" + now.toEpochMilli())
                    .param("a", h.amount())
                    .param("d", h.days())
                    .param("dn", h.docNumber())
                    .param("now", Timestamp.from(now))
                    .update();
        }
        for (Open o : open) {
            if (touched.contains(o.id())) {
                continue;
            }
            Hit r = refresh.get(o.subjectId());
            if (r != null && keep.contains(o.subjectId())) {
                refresh(o, r);
                continue;
            }
            // Faqat shu qoidaning holat davri yopiladi (chegirma va narx holatlari hech qachon yopilmaydi — V203 qoʻriqchisi ham)
            jdbc.sql("UPDATE money_alert SET closed_at = :now WHERE id = :id AND kind = :k AND closed_at IS NULL")
                    .param("now", Timestamp.from(now))
                    .param("id", o.id())
                    .param("k", kind.name())
                    .update();
        }
        return created;
    }

    private void refresh(Open o, Hit h) {
        if (Objects.equals(o.days(), h.days()) && Objects.equals(o.docNumber(), h.docNumber()) && o.amount() != null
                && o.amount().compareTo(h.amount()) == 0) {
            return;
        }
        jdbc.sql("UPDATE money_alert SET amount = :a, days = :d, doc_number = :dn WHERE id = :id AND closed_at IS NULL")
                .param("a", h.amount())
                .param("d", h.days())
                .param("dn", h.docNumber())
                .param("id", o.id())
                .update();
    }

    private record OverdueDoc(long branchId, long customerId, String key, LocalDate due, String number) {}

    /**
     * Toʻlamaslik xavfi (mijoz × filial): muddati N kundan oshgan qarz — {@link PartyLedger#remainingDebts} bilan (taqsimlanmagan avans
     * eng eski qarzlardan FIFO ayiriladi, {@link PartyLedger#creditState} bilan bir xil qoida). Nomzodlar — {@code party_doc_balance}
     * (avans faqat kamaytiradi, shuning uchun nomzodlar toʻplami kengroq); summa — FIFO dan keyin qolgan kechikkan qism, kun — eng eski.
     */
    int debtOverdue(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, TASHKENT);
        int n = settings.intValue(SettingKey.aiDebtOverdueDays);
        List<OverdueDoc> docs = jdbc.sql("""
                SELECT d.branch_id, d.counterparty_id, d.doc_type || ':' || d.doc_id AS k, d.due_date, d.doc_number
                FROM party_doc_balance d
                WHERE d.side = 'CUSTOMER' AND d.own_rows > 0 AND d.open_amount > 0 AND d.due_date IS NOT NULL
                  AND d.due_date < CAST(:today AS DATE) - CAST(:n AS INTEGER)
                ORDER BY d.branch_id, d.counterparty_id, d.due_date, d.doc_id""")
                .param("today", Date.valueOf(today))
                .param("n", n)
                .query((rs, i) -> new OverdueDoc(rs.getLong("branch_id"), rs.getLong("counterparty_id"), rs.getString("k"),
                        rs.getDate("due_date").toLocalDate(), rs.getString("doc_number")))
                .list();
        Map<String, List<OverdueDoc>> groups = new LinkedHashMap<>();
        for (OverdueDoc d : docs) {
            groups.computeIfAbsent(d.branchId() + ":" + d.customerId(), k -> new ArrayList<>()).add(d);
        }
        List<Hit> hits = new ArrayList<>();
        for (List<OverdueDoc> g : groups.values()) {
            OverdueDoc first = g.getFirst();
            Map<String, Money> left = ledger.remainingDebts(first.branchId(), first.customerId(), PartyLedger.Side.CUSTOMER);
            Money sum = Money.ZERO;
            OverdueDoc oldest = null;
            for (OverdueDoc d : g) {
                Money m = left.get(d.key());
                if (m != null && m.isPositive()) {
                    sum = sum.plus(m);
                    if (oldest == null) {
                        oldest = d;
                    }
                }
            }
            if (oldest != null) {
                hits.add(new Hit(first.branchId(), first.customerId(), sum.amount(), (int) ChronoUnit.DAYS.between(oldest.due(), today),
                        oldest.number()));
            }
        }
        return sync(Kind.DEBT_OVERDUE, "CUSTOMER", hits, Map.of(), Set.of(), true, now);
    }

    /**
     * Topshirilmagan naqd (FIFO): avval balansi B = Σ(→DRIVER) − Σ(DRIVER→) &gt; 0 haydovchilar, keyin faqat ularning kirimlari yangidan
     * eskiga ({@code created_at}, teng boʻlsa id) yigʻiladi — yigʻindi B ga yetgan yozuv eng eski topshirilmagan pul. U N kundan eski boʻlsa — holat. Holat davri — haydovchida
     * pul turgan davr: qisman topshirilsa yozuv yangilanadi (qayta ogohlantirish yoʻq), balans 0 boʻlganda yopiladi.
     */
    int cashUnhanded(Instant now) {
        int n = settings.intValue(SettingKey.aiCashHoldDays);
        record Oldest(long driver, long branchId, BigDecimal balance, Instant at) {}
        List<Oldest> rows = jdbc.sql("""
                WITH bal AS (SELECT driver, sum(s) AS b
                             FROM (SELECT to_id AS driver, amount AS s FROM custody_entry WHERE to_type = 'DRIVER'
                                   UNION ALL
                                   SELECT from_id, -amount FROM custody_entry WHERE from_type = 'DRIVER') t
                             GROUP BY driver HAVING sum(s) > 0),
                     inc AS (SELECT c.id, c.branch_id, c.created_at, c.amount, bal.driver, bal.b,
                                    sum(c.amount) OVER (PARTITION BY bal.driver ORDER BY c.created_at DESC, c.id DESC) AS cum
                             FROM bal JOIN custody_entry c ON c.to_type = 'DRIVER' AND c.to_id = bal.driver)
                SELECT driver, branch_id, b, created_at FROM inc WHERE cum >= b AND cum - amount < b""")
                .query((rs, i) -> new Oldest(rs.getLong("driver"), rs.getLong("branch_id"), rs.getBigDecimal("b"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
        Instant limit = now.minus(n, ChronoUnit.DAYS);
        List<Hit> hits = new ArrayList<>();
        Map<Long, Hit> refresh = new HashMap<>();
        for (Oldest o : rows) {
            Hit h = new Hit(o.branchId(), o.driver(), o.balance(), (int) Math.max(0, Duration.between(o.at(), now).toDays()), null);
            if (o.at().isBefore(limit)) {
                hits.add(h);
            } else {
                refresh.put(o.driver(), h);
            }
        }
        return sync(Kind.CASH_UNHANDED, "DRIVER", hits, refresh, refresh.keySet(), false, now);
    }

    /** Katta chegirma: yuborilgan (qoralama/bekor/rad emas) buyurtmada qator chegirmasi ≥ chegara; summa — Σ qty × (narx turi − sotuv narxi). */
    int bigDiscount(Instant now) {
        BigDecimal pct = settings.value(SettingKey.aiDiscountPct);
        return jdbc.sql("""
                INSERT INTO money_alert (branch_id, kind, subject_type, subject_id, ref_key, amount, pct, doc_number, detected_at)
                SELECT o.branch_id, 'BIG_DISCOUNT', 'ORDER', o.id, 'order',
                       coalesce(sum(yuzplus_qty_amount(greatest(coalesce(l.list_price, l.price) - l.price, 0), l.qty, l.product_id)), 0),
                       max(l.discount_pct), o.number, :now
                FROM sales_order o JOIN sales_order_line l ON l.order_id = o.id
                WHERE o.status NOT IN ('DRAFT', 'CANCELLED', 'REJECTED') AND o.submitted_at IS NOT NULL
                  AND o.submitted_at >= CAST(:now AS TIMESTAMPTZ) - CAST(:lb AS INTEGER) * INTERVAL '1 day'
                GROUP BY o.id, o.branch_id, o.number
                HAVING max(l.discount_pct) >= CAST(:pct AS NUMERIC)
                ON CONFLICT ON CONSTRAINT money_alert_once DO NOTHING""")
                .param("pct", pct.max(BigDecimal.ONE))
                .param("lb", DISCOUNT_LOOKBACK_DAYS)
                .param("now", Timestamp.from(now))
                .update();
    }

    /**
     * Notoʻgʻri narx (AI2-2): yuborilgan buyurtma qatori (oxirgi {@link #PRICE_LOOKBACK_DAYS} kun — har qator bir marta tekshiriladi, tekshiruv
     * har 15 daqiqada; uzilish boʻlsa ham ulguradi). Tizim narxni yuborish paytidagi maʼlumotdan tanlaydi — shuning uchun barcha narx yozuvlari
     * {@code effective_from <= yuborilgan kun} VA {@code created_at <= submitted_at} bilan olinadi (keyin kiritilgan narx soxta holat bermaydi).
     * Qator partiyalari — zahira ({@code stock_reservation}, «BY» qatori), zahira boʻlmasa (tasdiqda) — omborda qoldigʻi bor partiyalar;
     * boshqa (eski, qoldiqsiz) partiyalar hisobga kirmaydi.
     * <ol>
     * <li>TYPE — {@code PriceBook.quotes} qoidasi: partiyalarda narx (mijoz yoki bazaviy turda) boʻlsa ulush mijoz turida yoki bazaviy turda
     * narxlanishi mumkin — {@code line_type ∈ {mijoz turi, bazaviy}} toʻgʻri, faqat uchinchi tur — holat; aks holda kutilgan tur — mijoz turi
     * (shu mahsulotga mijoz turida narx boʻlsa), boʻlmasa bazaviy.</li>
     * <li>PRICE — {@code list_price} oraliqdan (mahsulot narxi qator turida, boʻlmasa bazaviy; qator partiyalarining narxi qator va bazaviy
     * turda) chegaradan KOʻP tashqarida; foiz — eng yaqin chetiga nisbatan.</li>
     * </ol>
     * Faqat koʻrsatadi; har qator — bir marta ({@code line:<id>}).
     */
    int priceOff(Instant now) {
        BigDecimal pct = settings.value(SettingKey.aiPriceOffPct);
        return jdbc.sql("""
                INSERT INTO money_alert (branch_id, kind, subject_type, subject_id, ref_key, amount, pct, doc_number, detected_at, reason)
                SELECT f.branch_id, 'PRICE_OFF', 'ORDER', f.order_id, 'line:' || f.line_id,
                       CASE WHEN f.type_off AND f.exp_price IS NOT NULL THEN yuzplus_qty_amount(abs(f.list_price - f.exp_price), f.qty, f.product_id)
                            WHEN f.price_off THEN yuzplus_qty_amount(f.gap, f.qty, f.product_id) END,
                       CASE WHEN f.price_off THEN least(round(f.dev, 2), 100) END,
                       f.number, :now,
                       CASE WHEN f.type_off AND f.price_off THEN 'TYPE_PRICE' WHEN f.type_off THEN 'TYPE' ELSE 'PRICE' END
                FROM (SELECT r.*,
                             CASE WHEN r.batch_mode THEN r.line_type NOT IN (coalesce(r.cust_type, r.base_type), r.base_type)
                                  ELSE r.line_type <> r.exp_type END AS type_off,
                             r.dev > CAST(:pct AS NUMERIC) AS price_off,
                             (SELECT pr.amount FROM price pr
                              WHERE pr.product_id = r.product_id AND pr.price_type_id = r.exp_type AND pr.branch_id = r.branch_id
                                AND pr.effective_from <= r.d AND pr.created_at <= r.sat
                              ORDER BY pr.effective_from DESC, pr.id DESC LIMIT 1) AS exp_price
                      FROM (SELECT x.*,
                                   CASE WHEN rng.lo IS NULL THEN 0
                                        WHEN x.list_price < rng.lo THEN (rng.lo - x.list_price) * 100 / rng.lo
                                        WHEN x.list_price > rng.hi THEN (x.list_price - rng.hi) * 100 / rng.hi ELSE 0 END AS dev,
                                   CASE WHEN rng.lo IS NULL THEN 0
                                        WHEN x.list_price < rng.lo THEN rng.lo - x.list_price
                                        WHEN x.list_price > rng.hi THEN x.list_price - rng.hi ELSE 0 END AS gap,
                                   EXISTS (SELECT 1 FROM batch_price bp
                                           WHERE bp.batch_id = ANY (x.bids) AND bp.price_type_id IN (x.cust_type, x.base_type)
                                             AND bp.branch_id = x.branch_id AND bp.effective_from <= x.d AND bp.created_at <= x.sat) AS batch_mode,
                                   CASE WHEN x.cust_type IS NOT NULL AND EXISTS (
                                            SELECT 1 FROM price pr WHERE pr.product_id = x.product_id AND pr.price_type_id = x.cust_type
                                              AND pr.branch_id = x.branch_id AND pr.effective_from <= x.d AND pr.created_at <= x.sat)
                                        THEN x.cust_type ELSE x.base_type END AS exp_type
                            FROM (SELECT q.*, coalesce(
                                         (SELECT array_agg(DISTINCT sr.batch_id) FROM stock_reservation sr
                                          WHERE sr.doc_type = 'BY' AND sr.doc_id = q.order_id AND sr.doc_line_id = q.line_id),
                                         (SELECT array_agg(DISTINCT sb.batch_id) FROM stock_balance sb
                                          WHERE sb.product_id = q.product_id AND sb.warehouse_id = q.warehouse_id AND sb.qty > 0),
                                         CAST('{}' AS BIGINT[])) AS bids
                                  FROM (SELECT o.id AS order_id, o.branch_id, o.warehouse_id, o.number, l.id AS line_id, l.product_id, l.qty,
                                               l.list_price, l.price_type_id AS line_type, o.submitted_at AS sat,
                                               CAST(timezone('Asia/Tashkent', o.submitted_at) AS DATE) AS d,
                                               bt.id AS base_type, t.price_type_id AS cust_type
                                        FROM sales_order o JOIN sales_order_line l ON l.order_id = o.id
                                        CROSS JOIN (SELECT id FROM price_type WHERE base) bt
                                        LEFT JOIN counterparty_branch_terms t ON t.counterparty_id = o.customer_id AND t.branch_id = o.branch_id
                                        WHERE o.status NOT IN ('DRAFT', 'CANCELLED', 'REJECTED') AND o.submitted_at IS NOT NULL
                                          AND o.submitted_at >= CAST(:now AS TIMESTAMPTZ) - CAST(:lb AS INTEGER) * INTERVAL '1 day'
                                          AND l.list_price IS NOT NULL AND l.price_type_id IS NOT NULL) q) x
                            LEFT JOIN LATERAL (
                                SELECT min(c.v) AS lo, max(c.v) AS hi
                                FROM ((SELECT coalesce(
                                           (SELECT pr.amount FROM price pr
                                            WHERE pr.product_id = x.product_id AND pr.price_type_id = x.line_type AND pr.branch_id = x.branch_id
                                              AND pr.effective_from <= x.d AND pr.created_at <= x.sat
                                            ORDER BY pr.effective_from DESC, pr.id DESC LIMIT 1),
                                           (SELECT pr.amount FROM price pr
                                            WHERE pr.product_id = x.product_id AND pr.price_type_id = x.base_type AND pr.branch_id = x.branch_id
                                              AND pr.effective_from <= x.d AND pr.created_at <= x.sat
                                            ORDER BY pr.effective_from DESC, pr.id DESC LIMIT 1)) AS v)
                                      UNION ALL
                                      (SELECT DISTINCT ON (bp.batch_id, bp.price_type_id) bp.amount
                                       FROM batch_price bp
                                       WHERE bp.batch_id = ANY (x.bids) AND bp.branch_id = x.branch_id
                                         AND bp.price_type_id IN (x.line_type, x.base_type) AND bp.effective_from <= x.d AND bp.created_at <= x.sat
                                       ORDER BY bp.batch_id, bp.price_type_id, bp.effective_from DESC, bp.id DESC)) c(v)) rng ON true) r) f
                WHERE f.type_off OR f.price_off
                ON CONFLICT ON CONSTRAINT money_alert_once DO NOTHING""")
                .param("pct", pct.max(BigDecimal.ZERO))
                .param("lb", PRICE_LOOKBACK_DAYS)
                .param("now", Timestamp.from(now))
                .update();
    }

    /** Doira: barcha filiallar boʻlmasa — faqat oʻz filiali; boshqa filial soʻralsa — 404 (mavjud uslub). */
    static Long scope(Actor actor, Long branchId) {
        if (branchId != null) {
            if (!actor.canAccessBranch(branchId)) {
                throw YuzplusException.notFound("error.notFound");
            }
            return branchId;
        }
        if (actor.allBranches()) {
            return null;
        }
        return actor.branchId() == null ? -1L : actor.branchId();
    }

    @Transactional(readOnly = true)
    AlertList list(Actor actor, Kind kind, boolean onlyNew, Long branchId, boolean countOnly) {
        Long b = scope(actor, branchId);
        List<AlertView> items = countOnly ? List.of() : jdbc.sql("""
                SELECT a.id, a.branch_id, br.name AS branch_name, a.kind, a.subject_type, a.subject_id, a.doc_number, a.amount, a.days, a.pct,
                       a.detected_at, a.seen_at,
                       CASE a.subject_type WHEN 'CUSTOMER' THEN (SELECT c.name FROM counterparty c WHERE c.id = a.subject_id)
                                           WHEN 'DRIVER' THEN (SELECT e.full_name FROM employee e WHERE e.id = a.subject_id)
                                           ELSE (SELECT c.name FROM sales_order o JOIN counterparty c ON c.id = o.customer_id WHERE o.id = a.subject_id)
                       END AS subject_name,
                       CASE WHEN a.kind = 'PRICE_OFF' THEN (SELECT p.name FROM sales_order_line l JOIN product p ON p.id = l.product_id
                            WHERE l.order_id = a.subject_id AND 'line:' || l.id = a.ref_key) END AS product_name, a.reason,
                       CASE WHEN a.kind = 'DEBT_OVERDUE' THEN (SELECT count(*) FROM money_alert p
                            WHERE p.kind = 'DEBT_OVERDUE' AND p.subject_type = 'CUSTOMER' AND p.subject_id = a.subject_id
                              AND p.branch_id = a.branch_id AND p.id < a.id) ELSE 0 END AS prior_count
                FROM money_alert a JOIN branch br ON br.id = a.branch_id
                WHERE (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b)
                  AND (CAST(:k AS VARCHAR) IS NULL OR a.kind = :k)
                  AND (NOT :onlyNew OR a.seen_at IS NULL)
                ORDER BY a.detected_at DESC, a.id DESC LIMIT :lim""")
                .param("b", b)
                .param("k", kind == null ? null : kind.name())
                .param("onlyNew", onlyNew)
                .param("lim", MAX_ROWS)
                .query((rs, i) -> {
                    BigDecimal amount = rs.getBigDecimal("amount");
                    BigDecimal p = rs.getBigDecimal("pct");
                    return new AlertView(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("branch_name"), Kind.valueOf(rs.getString("kind")),
                            rs.getString("subject_type"), rs.getLong("subject_id"), rs.getString("subject_name"), rs.getString("doc_number"),
                            amount == null ? null : new Money(amount).toString(), rs.getObject("days", Integer.class),
                            p == null ? null : p.stripTrailingZeros().toPlainString(), rs.getInt("prior_count"),
                            rs.getObject("detected_at", OffsetDateTime.class), rs.getObject("seen_at", OffsetDateTime.class), rs.getString("reason"),
                            rs.getString("product_name"), null, null);
                })
                .list();
        items = withHistory(items);
        Map<String, Integer> byKind = new TreeMap<>();
        for (Kind k : Kind.values()) {
            byKind.put(k.name(), 0);
        }
        jdbc.sql("""
                SELECT kind, count(*) AS n FROM money_alert WHERE seen_at IS NULL AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY kind""")
                .param("b", b)
                .query((rs, i) -> byKind.put(rs.getString("kind"), rs.getInt("n")))
                .list();
        int total = byKind.values().stream().mapToInt(Integer::intValue).sum();
        return new AlertList(items, byKind, total);
    }

    /**
     * Toʻlov tarixi (AI2-2): «toʻlamaslik xavfi» ogohlantirishlariga shu mijozning shu filialda oxirgi 180 kunda toʻliq yopilgan qarz
     * hujjatlari soni va ulardan muddatidan (Toshkent kuni) kech yopilganlari. Yopilgan vaqt — hujjatga qoʻllangan oxirgi yozuv.
     */
    private List<AlertView> withHistory(List<AlertView> items) {
        Set<Long> branches = new HashSet<>();
        Set<Long> customers = new HashSet<>();
        for (AlertView v : items) {
            if (v.kind() == Kind.DEBT_OVERDUE) {
                branches.add(v.branchId());
                customers.add(v.subjectId());
            }
        }
        if (customers.isEmpty()) {
            return items;
        }
        Map<String, int[]> stats = new HashMap<>();
        jdbc.sql("""
                SELECT d.branch_id, d.counterparty_id, count(*) AS total,
                       count(*) FILTER (WHERE CAST(timezone('Asia/Tashkent', c.closed_at) AS DATE) > d.due_date) AS late
                FROM party_doc_balance d
                -- Yopilgan payt — haqiqiy (orqa sanali MT jurnalda hujjat sanasida turadi — o'tkazilgan vaqt to'lov hujjatidan)
                CROSS JOIN LATERAL (SELECT max(coalesce(cp.posted_at, pl.occurred_at)) AS closed_at FROM party_ledger pl
                                    LEFT JOIN customer_payment cp ON pl.doc_type = 'MT' AND cp.id = pl.doc_id AND cp.customer_id = pl.counterparty_id
                                    WHERE pl.applies_doc_type = d.doc_type AND pl.applies_doc_id = d.doc_id AND pl.side = d.side
                                      AND pl.branch_id = d.branch_id AND pl.counterparty_id = d.counterparty_id) c
                WHERE d.side = 'CUSTOMER' AND d.branch_id IN (:bs) AND d.counterparty_id IN (:cs)
                  AND d.own_rows > 0 AND d.own_amount > 0 AND d.open_amount = 0 AND d.due_date IS NOT NULL
                  AND c.closed_at >= now() - CAST(:days AS INTEGER) * INTERVAL '1 day'
                GROUP BY d.branch_id, d.counterparty_id""")
                .param("bs", branches)
                .param("cs", customers)
                .param("days", HISTORY_DAYS)
                .query((rs, i) -> stats.put(rs.getLong("branch_id") + ":" + rs.getLong("counterparty_id"),
                        new int[] {rs.getInt("total"), rs.getInt("late")}))
                .list();
        List<AlertView> out = new ArrayList<>(items.size());
        for (AlertView v : items) {
            if (v.kind() != Kind.DEBT_OVERDUE) {
                out.add(v);
                continue;
            }
            int[] s = stats.getOrDefault(v.branchId() + ":" + v.subjectId(), new int[] {0, 0});
            out.add(v.withHistory(s[0], s[1]));
        }
        return out;
    }

    /** «Koʻrildi» — faqat belgi (bir marta; qayta bosilsa oʻzgarmaydi). Boshqa filialniki yoki yoʻq — 404. */
    @Transactional
    void seen(Actor actor, long id) {
        Long branch = jdbc.sql("SELECT branch_id FROM money_alert WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!actor.canAccessBranch(branch)) {
            throw YuzplusException.notFound("error.notFound");
        }
        jdbc.sql("UPDATE money_alert SET seen_at = now(), seen_by = :e WHERE id = :id AND seen_at IS NULL")
                .param("e", actor.employeeId())
                .param("id", id)
                .update();
    }

    /** AI2-3: ertalabki Telegram xulosa uchun eng katta ogohlantirish (mijoz/haydovchi nomisiz — xulosada nomlar yoʻq). */
    public record TopAlert(String kind, String branchName, BigDecimal amount, Integer days, String pct, String docNumber) {}

    /**
     * AI2-3: koʻrilmagan («Yangilari» — sahifadagi nishon bilan bir xil) ogohlantirishlar: tur boʻyicha soni, jami va summasi eng
     * kattalari.
     */
    public record NewSummary(Map<String, Integer> byKind, int total, List<TopAlert> top) {

        public NewSummary {
            byKind = Map.copyOf(byKind);
            top = List.copyOf(top);
        }
    }

    /**
     * AI2-3 (egasi 27.12.2026): ertalabki Telegram xulosaning «Pul nazorati» boʻlimi. Faqat oʻqiydi. «Yangi imkoniyatlar» kaliti oʻchiq —
     * boʻsh. Ruxsat ({@code alerts.money}) va filial doirasini chaqiruvchi tekshiradi.
     *
     * @param branchId {@code null} — kompaniya boʻyicha (barcha filiallar), aks holda faqat shu filial
     * @param limit    eng kattalaridan nechtasi
     */
    @Transactional(readOnly = true)
    public Optional<NewSummary> newSummary(Long branchId, int limit) {
        if (!features.isOn(Feature.NEW_FEATURES)) {
            return Optional.empty();
        }
        Map<String, Integer> byKind = new LinkedHashMap<>();
        for (Kind k : Kind.values()) {
            byKind.put(k.name(), 0);
        }
        jdbc.sql("""
                SELECT kind, count(*) AS n FROM money_alert WHERE seen_at IS NULL AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) GROUP BY kind""")
                .param("b", branchId)
                .query((rs, i) -> byKind.put(rs.getString("kind"), rs.getInt("n")))
                .list();
        int total = byKind.values().stream().mapToInt(Integer::intValue).sum();
        List<TopAlert> top = total == 0 ? List.of() : jdbc.sql("""
                SELECT a.kind, br.name AS branch_name, a.amount, a.days, a.pct, a.doc_number
                FROM money_alert a JOIN branch br ON br.id = a.branch_id
                WHERE a.seen_at IS NULL AND (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b)
                ORDER BY a.amount DESC NULLS LAST, a.detected_at DESC, a.id DESC LIMIT :lim""")
                .param("b", branchId)
                .param("lim", Math.max(0, limit))
                .query((rs, i) -> {
                    BigDecimal p = rs.getBigDecimal("pct");
                    return new TopAlert(rs.getString("kind"), rs.getString("branch_name"), rs.getBigDecimal("amount"),
                            rs.getObject("days", Integer.class), p == null ? null : p.stripTrailingZeros().toPlainString(),
                            rs.getString("doc_number"));
                })
                .list();
        return Optional.of(new NewSummary(byKind, total, top));
    }
}
