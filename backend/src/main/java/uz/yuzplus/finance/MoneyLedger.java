package uz.yuzplus.finance;

import java.sql.Date;
import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.ColumnText;

/**
 * Pul jurnali (SPEC 5.5, 6-10): kassa, Terminal va bank qoldig'i faqat hujjatlardan. Har yozuv hisob qatorini qulflaydi
 * (FOR UPDATE) va qoldiqni jurnal bilan bitta tranzaksiyada yangilaydi; qoldiq manfiy bo'lmaydi.
 */
@Service
public class MoneyLedger {

    public record DocRef(String type, long id, String number) {}

    private static final java.time.format.DateTimeFormatter DAY = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final JdbcClient jdbc;
    private final CurrentActor currentActor;
    private final CashierGuard cashiers;

    MoneyLedger(JdbcClient jdbc, CurrentActor currentActor, CashierGuard cashiers) {
        this.jdbc = jdbc;
        this.currentActor = currentActor;
        this.cashiers = cashiers;
    }

    /** Musbat — hisobga kirim, manfiy — chiqim. Chaqiruvchi tranzaksiyasida. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Money post(long accountId, LocalDate date, Money amount, DocRef doc, String note) {
        if (amount.isZero()) {
            throw new IllegalArgumentException("Nol summa");
        }
        cashiers.check(accountId);
        record A(java.math.BigDecimal balance, boolean active, String name) {}
        A a = jdbc.sql("SELECT balance, active, name FROM money_account WHERE id = :id FOR NO KEY UPDATE")
                .param("id", accountId)
                .query((rs, n) -> new A(rs.getBigDecimal("balance"), rs.getBoolean("active"), rs.getString("name")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        // Yopilgan yoki yopilmoqda (Q12-3: tasdiq kutmoqda) kunga va undan oldingi kunlarga yangi harakat yozilmaydi (SPEC 5.5).
        // Istisno — tasdiqdagi tuzatuvchi KO (tranzaksiya sozlamasi yuzplus.day_close_account; bazadagi trigger ham shuni tekshiradi).
        record Closed(LocalDate date, String status) {}
        jdbc.sql("""
                SELECT close_date, status FROM cash_day_close
                WHERE account_id = :id AND status IN ('PENDING', 'CLOSED')
                  AND coalesce(current_setting('yuzplus.day_close_account', true), '') <> CAST(account_id AS TEXT)
                ORDER BY close_date DESC LIMIT 1""")
                .param("id", accountId)
                .query((rs, n) -> new Closed(rs.getDate(1).toLocalDate(), rs.getString(2)))
                .optional()
                .filter(closed -> !date.isAfter(closed.date()))
                .ifPresent(closed -> {
                    throw YuzplusException.conflict("PENDING".equals(closed.status()) ? "money.dayClosing" : "money.dayClosed", a.name(),
                            closed.date().format(DAY));
                });
        Money next = new Money(a.balance()).plus(amount);
        if (next.isNegative()) {
            throw YuzplusException.conflict("money.insufficient", a.name(), new Money(a.balance()).format());
        }
        if (!a.active() && !amount.isNegative()) {
            throw YuzplusException.conflict("money.accountInactive", a.name());
        }
        jdbc.sql("""
                INSERT INTO money_move (account_id, move_date, amount, doc_type, doc_id, doc_number, employee_id, note)
                VALUES (:a, :d, :amt, :t, :i, :n, :e, :note)""")
                .param("a", accountId)
                .param("d", Date.valueOf(date))
                .param("amt", amount.amount())
                .param("t", doc.type())
                .param("i", doc.id())
                .param("n", doc.number())
                .param("e", currentActor.current().map(x -> x.employeeId()).orElse(null))
                .param("note", ColumnText.fit(note, ColumnText.LEDGER_NOTE))
                .update();
        jdbc.sql("UPDATE money_account SET balance = :b, version = version + 1 WHERE id = :id")
                .param("b", next.amount())
                .param("id", accountId)
                .update();
        return next;
    }
}
