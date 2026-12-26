package uz.yuzplus.finance.cash;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CashierGuard;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.Authorities;

/**
 * KASSA-KAM (egasi 26.12.2026 17:07): kassa kamomadlari hisoboti — faqat aniqlash va yigʻish, pul harakati yoʻq. Manba — mavjud
 * {@code cash_day_close} (kunni yopish): {@code diff < 0} — kamomad, {@code diff > 0} — ortiqcha (alohida, kamomaddan ayirilmaydi).
 * Jamiga faqat tasdiqlangan ({@code CLOSED}) kunlar kiradi; «Yopilmoqda» ({@code PENDING}) — «Tasdiq kutilmoqda», jamiga kirmaydi;
 * rad etilgan ({@code REJECTED}) — koʻrsatilmaydi (kassir qayta sanaydi). Oy — {@code close_date} (Toshkent ish kuni) boʻyicha.
 * Koʻrish: {@code shortage.view}; filial doirasi serverda; nazoratchi ({@code cash.supervise}) va barcha hisobotlar
 * ({@code reports.all}) egasi boʻlmagan xodim (kassir) — faqat oʻzi yopgan kunlar.
 */
@Service
class CashShortages {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final String REPORTS_ALL = "reports.all";
    /** Bir oyda bitta soʻrovga qator chegarasi (filiallar × kassalar × 31 kundan ancha koʻp). */
    static final int MAX_ROWS = 5000;

    enum DayStatus { CLOSED, PENDING }

    @Schema(name = "CashShortageDay")
    record Day(long id, LocalDate date, long branchId, String branch, long accountId, String account, long cashierId, String cashier,
            @Schema(description = "Boʻlishi kerak") String expected, @Schema(description = "Sanalgan") String counted,
            @Schema(description = "Kam chiqdi (≥ 0)") String shortage, @Schema(description = "Ortiqcha (≥ 0)") String surplus,
            @Schema(nullable = true) String note, DayStatus status) {}

    @Schema(name = "CashShortageCashier")
    record CashierTotal(long cashierId, String cashier, String shortage, int times, String surplus, int pending) {}

    @Schema(name = "CashShortageReport")
    record Report(@Schema(description = "yyyy-MM") String month, @Schema(description = "Tasdiqlangan kamomadlar jami") String shortage,
            @Schema(description = "Tasdiqlangan kamomadli kunlar soni") int times,
            @Schema(description = "Tasdiqlangan ortiqchalar jami (kamomaddan ayirilmaydi)") String surplus,
            @Schema(description = "Tasdiq kutilayotgan kunlar soni") int pending,
            @Schema(description = "Tasdiq kutilayotgan kamomadlar (jamiga kirmaydi)") String pendingShortage,
            @Schema(description = "Oldingi oy tasdiqlangan kamomadlar jami") String previousShortage,
            @Schema(description = "Oldingi oy kamomadli kunlar soni") int previousTimes,
            @Schema(description = "Faqat oʻz kunlari (kassir)") boolean ownOnly,
            List<Day> days, List<CashierTotal> cashiers, boolean truncated) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    CashShortages(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** {@code yyyy-MM}; boʻsh — joriy oy (Toshkent). Notoʻgʻri — 400. */
    YearMonth month(String raw) {
        if (raw == null || raw.isBlank()) {
            return YearMonth.now(clock.withZone(TASHKENT));
        }
        try {
            YearMonth m = YearMonth.parse(raw.strip());
            if (m.getYear() < 2000 || m.getYear() > 2100) {
                throw YuzplusException.badRequest("cashShortage.monthInvalid");
            }
            return m;
        } catch (DateTimeParseException e) {
            throw YuzplusException.badRequest("cashShortage.monthInvalid");
        }
    }

    /** Kassir (nazoratchi ham, barcha hisobotlar egasi ham emas) — faqat oʻzi yopgan kunlar. */
    static boolean ownOnly() {
        return !Authorities.has(CashierGuard.SUPERVISOR) && !Authorities.has(REPORTS_ALL);
    }

    private record Scope(String where, Map<String, Object> params) {}

    private Scope scope(Actor actor, Long branchId, boolean ownOnly) {
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        StringBuilder w = new StringBuilder(" AND d.diff <> 0 AND d.status IN ('CLOSED', 'PENDING')");
        Map<String, Object> p = new LinkedHashMap<>();
        if (!actor.allBranches()) {
            w.append(" AND a.branch_id = :own");
            p.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            w.append(" AND a.branch_id = :b");
            p.put("b", branchId);
        }
        if (ownOnly) {
            w.append(" AND d.closed_by = :me");
            p.put("me", actor.employeeId());
        }
        return new Scope(w.toString(), p);
    }

    @Transactional(readOnly = true)
    Report report(Actor actor, YearMonth month, Long branchId) {
        boolean own = ownOnly();
        Scope s = scope(actor, branchId, own);
        List<Day> days = jdbc.sql("""
                SELECT d.id, d.close_date, a.branch_id, br.name AS branch, a.id AS account_id, a.name AS account, d.closed_by,
                       e.full_name AS cashier, d.expected, d.counted, d.diff, d.note, d.status
                FROM cash_day_close d JOIN money_account a ON a.id = d.account_id JOIN branch br ON br.id = a.branch_id
                JOIN employee e ON e.id = d.closed_by
                WHERE d.close_date >= :from AND d.close_date < :to""" + s.where() + " ORDER BY d.close_date, br.name, a.name, d.id LIMIT :lim")
                .params(s.params())
                .param("from", java.sql.Date.valueOf(month.atDay(1)))
                .param("to", java.sql.Date.valueOf(month.plusMonths(1).atDay(1)))
                .param("lim", MAX_ROWS + 1)
                .query((rs, n) -> {
                    BigDecimal diff = rs.getBigDecimal("diff");
                    return new Day(rs.getLong("id"), rs.getDate("close_date").toLocalDate(), rs.getLong("branch_id"), rs.getString("branch"),
                            rs.getLong("account_id"), rs.getString("account"), rs.getLong("closed_by"), rs.getString("cashier"),
                            new Money(rs.getBigDecimal("expected")).toString(), new Money(rs.getBigDecimal("counted")).toString(),
                            new Money(diff.signum() < 0 ? diff.negate() : BigDecimal.ZERO).toString(),
                            new Money(diff.signum() > 0 ? diff : BigDecimal.ZERO).toString(), rs.getString("note"),
                            DayStatus.valueOf(rs.getString("status")));
                })
                .list();
        boolean truncated = days.size() > MAX_ROWS;
        if (truncated) {
            days = days.subList(0, MAX_ROWS);
        }
        // Jami va kassirlar — alohida SUM/COUNT (MAX_ROWS chegarasi faqat kunlar roʻyxatiga); faqat tasdiqlangan kunlar jamiga kiradi
        java.sql.Date from = java.sql.Date.valueOf(month.atDay(1));
        java.sql.Date to = java.sql.Date.valueOf(month.plusMonths(1).atDay(1));
        record Totals(BigDecimal shortage, int times, BigDecimal surplus, int pending, BigDecimal pendingShortage) {}
        Totals tot = jdbc.sql("""
                SELECT coalesce(sum(-d.diff) FILTER (WHERE d.status = 'CLOSED' AND d.diff < 0), 0) AS sh,
                       count(*) FILTER (WHERE d.status = 'CLOSED' AND d.diff < 0) AS times,
                       coalesce(sum(d.diff) FILTER (WHERE d.status = 'CLOSED' AND d.diff > 0), 0) AS su,
                       count(*) FILTER (WHERE d.status = 'PENDING') AS pending,
                       coalesce(sum(-d.diff) FILTER (WHERE d.status = 'PENDING' AND d.diff < 0), 0) AS psh
                FROM cash_day_close d JOIN money_account a ON a.id = d.account_id
                WHERE d.close_date >= :from AND d.close_date < :to""" + s.where())
                .params(s.params())
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> new Totals(rs.getBigDecimal("sh"), rs.getInt("times"), rs.getBigDecimal("su"), rs.getInt("pending"),
                        rs.getBigDecimal("psh")))
                .single();
        List<CashierTotal> cashiers = new ArrayList<>(jdbc.sql("""
                SELECT d.closed_by, e.full_name AS cashier,
                       coalesce(sum(-d.diff) FILTER (WHERE d.status = 'CLOSED' AND d.diff < 0), 0) AS sh,
                       count(*) FILTER (WHERE d.status = 'CLOSED' AND d.diff < 0) AS times,
                       coalesce(sum(d.diff) FILTER (WHERE d.status = 'CLOSED' AND d.diff > 0), 0) AS su,
                       count(*) FILTER (WHERE d.status = 'PENDING') AS pending
                FROM cash_day_close d JOIN money_account a ON a.id = d.account_id JOIN employee e ON e.id = d.closed_by
                WHERE d.close_date >= :from AND d.close_date < :to""" + s.where() + " GROUP BY d.closed_by, e.full_name")
                .params(s.params())
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> new CashierTotal(rs.getLong("closed_by"), rs.getString("cashier"), new Money(rs.getBigDecimal("sh")).toString(),
                        rs.getInt("times"), new Money(rs.getBigDecimal("su")).toString(), rs.getInt("pending")))
                .list());
        cashiers.sort((a, b) -> {
            int cmp = new BigDecimal(b.shortage()).compareTo(new BigDecimal(a.shortage()));
            return cmp != 0 ? cmp : a.cashier().compareTo(b.cashier());
        });
        YearMonth prev = month.minusMonths(1);
        record Prev(BigDecimal sum, int times) {}
        Prev p = jdbc.sql("""
                SELECT coalesce(sum(-d.diff), 0) AS s, count(*) AS n
                FROM cash_day_close d JOIN money_account a ON a.id = d.account_id
                WHERE d.close_date >= :from AND d.close_date < :to AND d.diff < 0 AND d.status = 'CLOSED'""" + s.where())
                .params(s.params())
                .param("from", java.sql.Date.valueOf(prev.atDay(1)))
                .param("to", java.sql.Date.valueOf(month.atDay(1)))
                .query((rs, n) -> new Prev(rs.getBigDecimal("s"), rs.getInt("n")))
                .single();
        return new Report(month.toString(), new Money(tot.shortage()).toString(), tot.times(), new Money(tot.surplus()).toString(),
                tot.pending(), new Money(tot.pendingShortage()).toString(), new Money(p.sum()).toString(), p.times(), own, days, cashiers, truncated);
    }
}
