package uz.yuzplus.finance.cash;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.CashierGuard;
import uz.yuzplus.finance.account.Accounts;
import uz.yuzplus.finance.cash.CashModels.CloseRequest;
import uz.yuzplus.finance.cash.CashModels.ClosePreview;
import uz.yuzplus.finance.cash.CashModels.DayClose;
import uz.yuzplus.finance.cash.CashModels.Denomination;
import uz.yuzplus.finance.cash.CashModels.Move;
import uz.yuzplus.finance.cash.CashModels.Statement;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.telegram.TelegramNotifier;

/**
 * Kunni yopish (SPEC 5.5): faqat kassalarda — kupyuralar sanog'i. Kutilgan qoldiq = shu kungacha (shu kun ham) pul jurnali yig'indisi.
 * Q12-3 (egasi 12.12.2026): kassir sanaydi → «Yopilmoqda» → tasdiq faqat Direktor / Bosh administrator (cash.closeApprove; dasturda
 * yoki Telegram) → farq tuzatuvchi KO bilan, kun «Yopilgan»; rad — sabab bilan, qayta sanash. Farq ruxsat etilgan chegaradan katta
 * boʻlsa — izoh majburiy. Yopilmoqda / yopilgan kunga va undan oldingi kunlarga shu kassada yangi harakat yozilmaydi
 * ({@link uz.yuzplus.finance.MoneyLedger} + baza triggeri). Hisob jurnali (ko'chirma) ham shu yerda.
 */
@Service
class DayCloses {

    /** O'zbekiston so'mi banknota va tangalari. */
    static final List<Integer> NOMINALS = List.of(200_000, 100_000, 50_000, 20_000, 10_000, 5_000, 2_000, 1_000, 500, 200, 100, 50);

    private final JdbcClient jdbc;
    private final Accounts accounts;
    private final CashierGuard cashiers;
    private final CashOps ops;
    private final AuditLog audit;
    private final Notifications notifications;
    private final SystemSettings settings;
    private final org.springframework.beans.factory.ObjectProvider<TelegramNotifier> telegram;

    DayCloses(JdbcClient jdbc, Accounts accounts, CashierGuard cashiers, CashOps ops, AuditLog audit, Notifications notifications,
            SystemSettings settings, org.springframework.beans.factory.ObjectProvider<TelegramNotifier> telegram) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.cashiers = cashiers;
        this.ops = ops;
        this.notifications = notifications;
        this.settings = settings;
        this.telegram = telegram;
        this.audit = audit;
    }

    private Accounts.Account account(Actor actor, long accountId) {
        return accounts.find(accountId)
                .filter(a -> actor.canAccessBranch(a.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private Optional<LocalDate> lastClosed(long accountId) {
        return jdbc.sql("SELECT close_date FROM cash_day_close WHERE account_id = :a AND status = 'CLOSED' ORDER BY close_date DESC LIMIT 1")
                .param("a", accountId)
                .query(Date.class)
                .optional()
                .map(Date::toLocalDate);
    }

    private Money sumThrough(long accountId, LocalDate date) {
        return new Money(jdbc.sql("SELECT coalesce(sum(amount), 0) FROM money_move WHERE account_id = :a AND move_date <= :d")
                .param("a", accountId)
                .param("d", Date.valueOf(date))
                .query(java.math.BigDecimal.class)
                .single());
    }

    private Money[] dayTurnover(long accountId, LocalDate from, LocalDate to) {
        record T(java.math.BigDecimal in, java.math.BigDecimal out) {}
        T t = jdbc.sql("""
                SELECT coalesce(sum(amount) FILTER (WHERE amount > 0), 0) AS inc, coalesce(-sum(amount) FILTER (WHERE amount < 0), 0) AS exp
                FROM money_move WHERE account_id = :a AND move_date BETWEEN :f AND :t""")
                .param("a", accountId)
                .param("f", Date.valueOf(from))
                .param("t", Date.valueOf(to))
                .query((rs, n) -> new T(rs.getBigDecimal("inc"), rs.getBigDecimal("exp")))
                .single();
        return new Money[] {new Money(t.in()), new Money(t.out())};
    }

    private int pendingOps(long accountId, LocalDate date) {
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM cash_op WHERE account_id = :a AND status = 'PENDING' AND op_date <= :d)
                     + (SELECT count(*) FROM money_transfer WHERE (from_account_id = :a OR to_account_id = :a) AND status = 'PENDING'
                        AND transfer_date <= :d)""")
                .param("a", accountId)
                .param("d", Date.valueOf(date))
                .query(Integer.class)
                .single();
    }

    // ===== Ko'chirma =====

    @Transactional(readOnly = true)
    Statement statement(Actor actor, long accountId, LocalDate from, LocalDate to) {
        Accounts.Account acc = account(actor, accountId);
        LocalDate t = to == null ? ops.today() : to;
        LocalDate f = from == null ? t : from;
        if (f.isAfter(t)) {
            throw YuzplusException.badRequest("cash.periodInvalid");
        }
        Money opening = sumThrough(accountId, f.minusDays(1));
        Money[] turn = dayTurnover(accountId, f, t);
        List<Move> moves = jdbc.sql("""
                SELECT m.id, m.occurred_at, m.move_date, m.amount, m.doc_type, m.doc_id, m.doc_number, e.full_name AS employee, m.note
                FROM money_move m LEFT JOIN employee e ON e.id = m.employee_id
                WHERE m.account_id = :a AND m.move_date BETWEEN :f AND :t ORDER BY m.move_date, m.id LIMIT 2000""")
                .param("a", accountId)
                .param("f", Date.valueOf(f))
                .param("t", Date.valueOf(t))
                .query((rs, n) -> new Move(rs.getLong("id"), rs.getTimestamp("occurred_at").toInstant(), rs.getDate("move_date").toLocalDate(),
                        new Money(rs.getBigDecimal("amount")).toString(), rs.getString("doc_type"), rs.getLong("doc_id"), rs.getString("doc_number"),
                        rs.getString("employee"), rs.getString("note")))
                .list();
        Money closing = opening.plus(turn[0]).minus(turn[1]);
        return new Statement(accountId, acc.name(), f, t, opening.toString(), turn[0].toString(), turn[1].toString(), closing.toString(),
                lastClosed(accountId).orElse(null), moves);
    }

    // ===== Kunni yopish =====

    @Transactional(readOnly = true)
    ClosePreview preview(Actor actor, long accountId, LocalDate date) {
        Accounts.Account acc = account(actor, accountId);
        if (acc.kind() != Accounts.Kind.CASH) {
            throw YuzplusException.badRequest("cashClose.onlyCash");
        }
        LocalDate d = date == null ? ops.today() : date;
        Money[] turn = dayTurnover(accountId, d, d);
        return new ClosePreview(accountId, acc.name(), d, lastClosed(accountId).orElse(null), sumThrough(accountId, d).toString(),
                turn[0].toString(), turn[1].toString(), pendingOps(accountId, d), NOMINALS, settings.money(SettingKey.cashCloseTolerance).toString(),
                pendingClose(accountId).orElse(null));
    }

    @Transactional
    long close(Actor actor, CloseRequest r, boolean mayApprove) {
        Accounts.Account acc = account(actor, r.accountId());
        if (acc.kind() != Accounts.Kind.CASH) {
            throw YuzplusException.badRequest("cashClose.onlyCash");
        }
        cashiers.check(acc.id());
        // Hisob qulflanadi: yopish paytida shu kassaga harakat yozilmaydi
        jdbc.sql("SELECT id FROM money_account WHERE id = :a FOR NO KEY UPDATE").param("a", acc.id()).query(Long.class).single();
        LocalDate d = r.closeDate() == null ? ops.today() : r.closeDate();
        if (d.isAfter(ops.today())) {
            throw YuzplusException.badRequest("payment.dateFuture");
        }
        if (pendingClose(acc.id()).isPresent()) {
            throw YuzplusException.conflict("cashClose.pendingExists");
        }
        Optional<LocalDate> last = lastClosed(acc.id());
        if (last.isPresent() && !d.isAfter(last.get())) {
            throw YuzplusException.conflict("cashClose.alreadyClosed", last.get().format(DMY));
        }
        if (pendingOps(acc.id(), d) > 0) {
            throw YuzplusException.conflict("cashClose.pending");
        }
        Set<Integer> seen = new HashSet<>();
        Money counted = Money.ZERO;
        StringBuilder json = new StringBuilder("[");
        for (Denomination den : r.denominations()) {
            if (!NOMINALS.contains(den.nominal()) || !seen.add(den.nominal())) {
                throw YuzplusException.badRequest("cashClose.nominalInvalid");
            }
            if (den.count() == 0) {
                continue;
            }
            counted = counted.plus(Money.of(den.nominal()).times(den.count()));
            json.append(json.length() > 1 ? "," : "").append("{\"nominal\":").append(den.nominal()).append(",\"count\":").append(den.count()).append('}');
        }
        json.append(']');
        String coinsRaw = CashOps.blank(r.coins());
        if (coinsRaw != null) {
            // Foydalanuvchi shakli ham qabul qilinadi: «987 654,25» (boʻsh joy/NBSP, vergul) va «987654.25» (ssenariy-9 topdi)
            Money coins = Money.parseInput(coinsRaw).orElseThrow(() -> YuzplusException.badRequest("cashClose.coinsInvalid"));
            if (coins.isNegative()) {
                throw YuzplusException.badRequest("cashClose.coinsInvalid");
            }
            counted = counted.plus(coins);
        }
        Money expected = sumThrough(acc.id(), d);
        Money diff = counted.minus(expected);
        String note = CashOps.blank(r.note());
        // Q12-3: farq sozlamadagi ruxsat etilgan chegaradan (standart 0) katta boʻlsa — izoh majburiy
        Money tolerance = settings.money(SettingKey.cashCloseTolerance);
        Money abs = diff.isNegative() ? Money.ZERO.minus(diff) : diff;
        if (note == null && abs.compareTo(tolerance) > 0) {
            throw YuzplusException.badRequest("cashClose.noteRequired");
        }
        long id = jdbc.sql("""
                INSERT INTO cash_day_close (account_id, close_date, expected, counted, diff, denominations, note, closed_by, status)
                VALUES (:a, :d, :e, :c, :diff, CAST(:j AS JSONB), :note, :by, 'PENDING') RETURNING id""")
                .param("a", acc.id())
                .param("d", Date.valueOf(d))
                .param("e", expected.amount())
                .param("c", counted.amount())
                .param("diff", diff.amount())
                .param("j", json.toString())
                .param("note", note)
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        audit.record(AuditEntry.of("cash.close", "cash_day_close", id)
                .change(null, Map.of("account", acc.code(), "date", d.toString(), "expected", expected.toString(), "counted", counted.toString(),
                        "diff", diff.toString(), "status", "PENDING")));
        if (mayApprove) {
            // Direktor / Bosh administrator oʻzi sanasa — darhol tasdiqlanadi
            approve(actor, id);
            return id;
        }
        String dmy = d.format(DMY);
        notifications.notify(APPROVE, acc.branchId(), List.of(), notifications.message("cashClose.approval", "cashClose.approval",
                "/cash?tab=close", "cashClose.approval:" + id, acc.name(), dmy, diff.format(), note == null ? "" : note));
        String tgText = telegramText(acc, d, expected, counted, diff, note, actor.employeeId());
        telegram.ifAvailable(tg -> tg.cashCloseRequest(id, acc.branchId(), tgText));
        return id;
    }

    /** Tasdiq ruxsati (Q12-4: «top» — faqat Direktor va Bosh administrator). */
    static final String APPROVE = "cash.closeApprove";

    private static final java.time.format.DateTimeFormatter DMY = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private String telegramText(Accounts.Account acc, LocalDate d, Money expected, Money counted, Money diff, String note, long by) {
        String who = jdbc.sql("SELECT full_name FROM employee WHERE id = :e").param("e", by).query(String.class).optional().orElse("");
        return "100+ · Kassa kunini yopish — tasdiq kerak\n" + acc.name() + " · " + d.format(DMY) + "\nKassir: " + who
                + "\nKutilgan: " + expected.format() + " soʻm\nSanalgan: " + counted.format() + " soʻm\nFarq: " + diff.format() + " soʻm"
                + (note == null ? "" : "\nIzoh: " + note);
    }

    private Optional<Long> pendingClose(long accountId) {
        return jdbc.sql("SELECT id FROM cash_day_close WHERE account_id = :a AND status = 'PENDING'").param("a", accountId).query(Long.class)
                .optional();
    }

    private record Pending(long id, long accountId, long branchId, LocalDate date, BigDecimal expected, BigDecimal diff, String note,
            String status, long closedBy, String account) {}

    private Pending lockPending(Actor actor, long id) {
        Pending p = jdbc.sql("""
                SELECT c.id, c.account_id, a.branch_id, c.close_date, c.expected, c.diff, c.note, c.status, c.closed_by, a.name
                FROM cash_day_close c JOIN money_account a ON a.id = c.account_id WHERE c.id = :id FOR UPDATE OF c""")
                .param("id", id)
                .query((rs, n) -> new Pending(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getDate(4).toLocalDate(), rs.getBigDecimal(5),
                        rs.getBigDecimal(6), rs.getString(7), rs.getString(8), rs.getLong(9), rs.getString(10)))
                .optional()
                .filter(x -> actor.canAccessBranch(x.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!"PENDING".equals(p.status())) {
            throw YuzplusException.conflict("cashClose.notPending");
        }
        return p;
    }

    /**
     * Q12-3: tasdiq — farq tuzatuvchi KO bilan yoziladi (shu kunga, faqat shu tranzaksiyada qulfdan oʻtadi), kun «Yopilgan».
     * Yopilmoqda paytida kassaga harakat yozilmaydi, shuning uchun kutilgan qoldiq oʻzgarmagan boʻlishi shart.
     */
    @Transactional
    void approve(Actor actor, long id) {
        Pending p = lockPending(actor, id);
        Accounts.Account acc = account(actor, p.accountId());
        jdbc.sql("SELECT id FROM money_account WHERE id = :a FOR NO KEY UPDATE").param("a", acc.id()).query(Long.class).single();
        if (sumThrough(acc.id(), p.date()).amount().compareTo(p.expected()) != 0) {
            throw YuzplusException.conflict("cashClose.changed");
        }
        Money diff = new Money(p.diff());
        Long correction = null;
        if (!diff.isZero()) {
            jdbc.sql("SELECT set_config('yuzplus.day_close_account', :a, true)").param("a", String.valueOf(acc.id())).query(String.class).single();
            try {
                correction = ops.correction(actor, acc, diff, p.date(), "Kunni yopish: " + (p.note() == null ? "farq" : p.note()));
            } finally {
                jdbc.sql("SELECT set_config('yuzplus.day_close_account', '', true)").query(String.class).single();
            }
        }
        jdbc.sql("""
                UPDATE cash_day_close SET status = 'CLOSED', approved_by = :by, decided_at = now(), correction_op_id = :c WHERE id = :id""")
                .param("by", actor.employeeId()).param("c", correction).param("id", id).update();
        audit.record(AuditEntry.of("cash.close.approve", "cash_day_close", id)
                .change(Map.of("status", "PENDING"), Map.of("status", "CLOSED", "diff", diff.toString())));
        if (p.closedBy() != actor.employeeId()) {
            notifications.notifyEmployees(List.of(p.closedBy()), notifications.message("cashClose.approved", "cashClose.approved",
                    "/cash?tab=close", "cashClose.approved:" + id, p.account(), p.date().format(DMY)));
        }
    }

    /** Q12-3: rad etish — sabab majburiy; kassir qayta sanaydi (yangi yozuv). */
    @Transactional
    void reject(Actor actor, long id, String reason) {
        String why = CashOps.blank(reason);
        if (why == null) {
            throw YuzplusException.badRequest("cashClose.reasonRequired");
        }
        Pending p = lockPending(actor, id);
        jdbc.sql("""
                UPDATE cash_day_close SET status = 'REJECTED', rejected_by = :by, decided_at = now(), reject_reason = :r WHERE id = :id""")
                .param("by", actor.employeeId()).param("r", why).param("id", id).update();
        audit.record(AuditEntry.of("cash.close.reject", "cash_day_close", id)
                .change(Map.of("status", "PENDING"), Map.of("status", "REJECTED", "reason", why)));
        notifications.notifyEmployees(List.of(p.closedBy()), notifications.message("cashClose.rejected", "cashClose.rejected",
                "/cash?tab=close", "cashClose.rejected:" + id, p.account(), p.date().format(DMY), why));
    }

    /** Telegram natija xabari sarlavhasi. */
    String label(long id) {
        return jdbc.sql("""
                SELECT a.name || ' · ' || to_char(c.close_date, 'DD.MM.YYYY') FROM cash_day_close c JOIN money_account a ON a.id = c.account_id
                WHERE c.id = :id""").param("id", id).query(String.class).optional().orElse("");
    }

    // ===== O'qish =====

    private static final String SELECT = """
            SELECT c.id, c.account_id, a.name AS account, a.branch_id, c.close_date, c.expected, c.counted, c.diff, c.note, o.number AS correction,
                   e.full_name AS closed_by, c.closed_at, ap.full_name AS approved_by, c.status, c.decided_at, rj.full_name AS rejected_by,
                   c.reject_reason
            FROM cash_day_close c JOIN money_account a ON a.id = c.account_id JOIN employee e ON e.id = c.closed_by
            LEFT JOIN employee ap ON ap.id = c.approved_by LEFT JOIN employee rj ON rj.id = c.rejected_by
            LEFT JOIN cash_op o ON o.id = c.correction_op_id""";

    private List<Denomination> denominations(long id) {
        return jdbc.sql("""
                SELECT (e->>'nominal')::int AS nominal, (e->>'count')::int AS cnt
                FROM cash_day_close c, jsonb_array_elements(c.denominations) e WHERE c.id = :id ORDER BY 1 DESC""")
                .param("id", id)
                .query((rs, n) -> new Denomination(rs.getInt("nominal"), rs.getInt("cnt")))
                .list();
    }

    /** Kupyuralar alohida so'rov bilan — asosiy ResultSet yopilgandan keyin. */
    private DayClose map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new DayClose(rs.getLong("id"), rs.getLong("account_id"), rs.getString("account"), rs.getDate("close_date").toLocalDate(),
                new Money(rs.getBigDecimal("expected")).toString(), new Money(rs.getBigDecimal("counted")).toString(),
                new Money(rs.getBigDecimal("diff")).toString(), List.of(), rs.getString("note"), rs.getString("correction"),
                rs.getString("closed_by"), rs.getTimestamp("closed_at").toInstant(), rs.getString("approved_by"),
                CashModels.CloseStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant(), rs.getString("rejected_by"),
                rs.getString("reject_reason"));
    }

    private DayClose withDenominations(DayClose c) {
        return new DayClose(c.id(), c.accountId(), c.account(), c.closeDate(), c.expected(), c.counted(), c.diff(), denominations(c.id()), c.note(),
                c.correctionNumber(), c.closedBy(), c.closedAt(), c.approvedBy(), c.status(), c.decidedAt(), c.rejectedBy(), c.rejectReason());
    }

    @Transactional(readOnly = true)
    List<DayClose> list(Actor actor, long branchId, Long accountId) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        return jdbc.sql(SELECT + " WHERE a.branch_id = :b AND (CAST(:a AS BIGINT) IS NULL OR c.account_id = :a)"
                + " ORDER BY c.close_date DESC, c.id DESC LIMIT 100")
                .param("b", branchId)
                .param("a", accountId)
                .query((rs, n) -> map(rs))
                .list()
                .stream()
                .map(this::withDenominations)
                .toList();
    }

    /** Q12-3: tasdiq kutayotgan («Yopilmoqda») kunlar — tasdiqlovchi doirasidagi filiallar (branchId boʻlsa — faqat shu filial). */
    @Transactional(readOnly = true)
    List<DayClose> pending(Actor actor, Long branchId) {
        return jdbc.sql(SELECT + " WHERE c.status = 'PENDING' AND (CAST(:b AS BIGINT) IS NULL OR a.branch_id = :b) ORDER BY c.closed_at, c.id")
                .param("b", branchId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? map(rs) : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .map(this::withDenominations)
                .toList();
    }

    @Transactional(readOnly = true)
    DayClose find(Actor actor, long id) {
        return jdbc.sql(SELECT + " WHERE c.id = :id")
                .param("id", id)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? map(rs) : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .map(this::withDenominations)
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }
}
