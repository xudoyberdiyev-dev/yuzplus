package uz.yuzplus.reporting.moneyalert;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;

/**
 * AI2-1 «Qarz va pul nazorati» (egasi 23.12.2026): oddiy qoidalar bilan ogohlantirish — faqat koʻrsatadi, hech narsani toʻxtatmaydi va
 * oʻzgartirmaydi (mavjud jurnallardan faqat oʻqiydi, oʻzi faqat {@code money_alert} ga yozadi). Bir holat — bir marta:
 * {@code money_alert_once} kaliti + {@code ON CONFLICT DO NOTHING} (qayta va parallel tekshiruvda ham). Qoidalar — docs/v2/AI2-reja.md.
 */
@Service
public class MoneyAlerts {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    /** Katta chegirma: faqat shuncha kun ichida yuborilgan buyurtmalar (kalit yoqilganda eski tarix toʻlib ketmasin). */
    static final int DISCOUNT_LOOKBACK_DAYS = 30;
    static final int MAX_ROWS = 500;

    enum Kind { DEBT_OVERDUE, CASH_UNHANDED, BIG_DISCOUNT, PRICE_OFF }

    @Schema(description = "Ogohlantirish. Summa — soʻm (satr); days — necha kun (qarz muddati oʻtgani / naqd topshirilmagani); "
            + "pct — eng katta chegirma foizi; priorCount — shu mijoz boʻyicha oldingi «toʻlamaslik xavfi» holatlari (toʻlov tarixi)")
    record AlertView(long id, long branchId, String branchName, Kind kind, String subjectType, long subjectId,
            @Schema(nullable = true) String subjectName, @Schema(nullable = true) String docNumber, @Schema(nullable = true) String amount,
            @Schema(nullable = true) Integer days, @Schema(nullable = true) String pct, int priorCount, OffsetDateTime detectedAt,
            @Schema(nullable = true) OffsetDateTime seenAt) {}

    @Schema(description = "Roʻyxat (eng yangi birinchi, koʻpi bilan 500) va tur boʻyicha koʻrilmaganlar soni")
    record AlertList(List<AlertView> items, Map<String, Integer> newByKind, int newTotal) {}

    private final JdbcClient jdbc;
    private final SystemSettings settings;

    MoneyAlerts(JdbcClient jdbc, SystemSettings settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    /** Joriy kompaniyada barcha qoidalarni tekshiradi; yangi yozilgan holatlar soni (allaqachon bori qayta yozilmaydi). */
    @Transactional
    public int scan(Instant now) {
        return debtOverdue(now) + cashUnhanded(now) + bigDiscount(now);
    }

    /** Toʻlamaslik xavfi: muddati N kundan oshgan ochiq hujjatlar (mijoz × filial); langar — eng eski kechikkan hujjat. */
    int debtOverdue(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, TASHKENT);
        int n = settings.intValue(SettingKey.aiDebtOverdueDays);
        return jdbc.sql("""
                INSERT INTO money_alert (branch_id, kind, subject_type, subject_id, ref_key, amount, days, doc_number, detected_at)
                SELECT x.branch_id, 'DEBT_OVERDUE', 'CUSTOMER', x.counterparty_id, x.doc_type || ':' || x.doc_id, x.total,
                       CAST(:today AS DATE) - x.due_date, x.doc_number, :now
                FROM (SELECT DISTINCT ON (d.branch_id, d.counterparty_id) d.branch_id, d.counterparty_id, d.doc_type, d.doc_id, d.due_date,
                             d.doc_number, sum(d.open_amount) OVER (PARTITION BY d.branch_id, d.counterparty_id) AS total
                      FROM party_doc_balance d
                      WHERE d.side = 'CUSTOMER' AND d.own_rows > 0 AND d.open_amount > 0 AND d.due_date IS NOT NULL
                        AND d.due_date < CAST(:today AS DATE) - CAST(:n AS INTEGER)
                      ORDER BY d.branch_id, d.counterparty_id, d.due_date, d.doc_id) x
                ON CONFLICT ON CONSTRAINT money_alert_once DO NOTHING""")
                .param("today", Date.valueOf(today))
                .param("n", n)
                .param("now", Timestamp.from(now))
                .update();
    }

    /**
     * Topshirilmagan naqd (FIFO): haydovchi balansi B = Σ(→DRIVER) − Σ(DRIVER→); topshirish eng eski puldan yopadi, shuning uchun
     * kirimlar yangidan eskiga yigʻilganda B ga yetgan yozuv — eng eski topshirilmagan pul. U N kundan eski boʻlsa — holat (langar — shu yozuv).
     */
    int cashUnhanded(Instant now) {
        int n = settings.intValue(SettingKey.aiCashHoldDays);
        return jdbc.sql("""
                WITH e AS (SELECT id, branch_id, created_at, amount, to_id AS driver, true AS incoming FROM custody_entry WHERE to_type = 'DRIVER'
                           UNION ALL
                           SELECT id, branch_id, created_at, amount, from_id AS driver, false AS incoming FROM custody_entry WHERE from_type = 'DRIVER'),
                     bal AS (SELECT driver, sum(CASE WHEN incoming THEN amount ELSE -amount END) AS b FROM e GROUP BY driver),
                     inc AS (SELECT e.id, e.branch_id, e.created_at, e.driver, bal.b,
                                    sum(e.amount) OVER (PARTITION BY e.driver ORDER BY e.id DESC) AS cum, e.amount
                             FROM e JOIN bal ON bal.driver = e.driver WHERE e.incoming AND bal.b > 0)
                INSERT INTO money_alert (branch_id, kind, subject_type, subject_id, ref_key, amount, days, detected_at)
                SELECT a.branch_id, 'CASH_UNHANDED', 'DRIVER', a.driver, CAST(a.id AS VARCHAR), a.b,
                       CAST(floor(extract(EPOCH FROM (CAST(:now AS TIMESTAMPTZ) - a.created_at)) / 86400) AS INTEGER), :now
                FROM inc a
                WHERE a.cum >= a.b AND a.cum - a.amount < a.b
                  AND a.created_at < CAST(:now AS TIMESTAMPTZ) - CAST(:n AS INTEGER) * INTERVAL '1 day'
                ON CONFLICT ON CONSTRAINT money_alert_once DO NOTHING""")
                .param("n", n)
                .param("now", Timestamp.from(now))
                .update();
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
                WHERE o.status NOT IN ('DRAFT', 'CANCELLED', 'REJECTED')
                  AND o.submitted_at >= CAST(:now AS TIMESTAMPTZ) - CAST(:lb AS INTEGER) * INTERVAL '1 day'
                GROUP BY o.id, o.branch_id, o.number
                HAVING max(l.discount_pct) >= CAST(:pct AS NUMERIC) AND CAST(:pct AS NUMERIC) > 0
                ON CONFLICT ON CONSTRAINT money_alert_once DO NOTHING""")
                .param("pct", pct)
                .param("lb", DISCOUNT_LOOKBACK_DAYS)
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
    AlertList list(Actor actor, Kind kind, boolean onlyNew, Long branchId) {
        Long b = scope(actor, branchId);
        List<AlertView> items = jdbc.sql("""
                SELECT a.id, a.branch_id, br.name AS branch_name, a.kind, a.subject_type, a.subject_id, a.doc_number, a.amount, a.days, a.pct,
                       a.detected_at, a.seen_at,
                       CASE a.subject_type WHEN 'CUSTOMER' THEN (SELECT c.name FROM counterparty c WHERE c.id = a.subject_id)
                                           WHEN 'DRIVER' THEN (SELECT e.full_name FROM employee e WHERE e.id = a.subject_id)
                                           ELSE (SELECT c.name FROM sales_order o JOIN counterparty c ON c.id = o.customer_id WHERE o.id = a.subject_id)
                       END AS subject_name,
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
                            rs.getObject("detected_at", OffsetDateTime.class), rs.getObject("seen_at", OffsetDateTime.class));
                })
                .list();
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
}
