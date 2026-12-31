package uz.yuzplus.finance.payment;

import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Toʻlov sanasining pastki chegarasi: filialda oʻtkazilgan boshlangʻich qoldiq (BQ) boʻlsa — toʻlov sanasi uning kesish sanasidan oldin
 * boʻlmaydi (BQ qoldigʻi kesish kunining boshida turadi; undan oldingi toʻlov qoldiqni ikki marta kamaytiradi). Hisobga olinadi: shu tomonning
 * qarz BQ si va pul BQ si (kassa/bank), eng kechki kesish sanasi. BQ yoʻq filialda chegara yoʻq.
 */
final class PaymentDateFloor {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private PaymentDateFloor() {}

    static void check(JdbcClient jdbc, long branchId, String debtKind, LocalDate date) {
        jdbc.sql("""
                SELECT cutoff_date FROM opening_finance
                WHERE branch_id = :b AND status = 'POSTED' AND kind IN (:k, 'MONEY') ORDER BY cutoff_date DESC LIMIT 1""")
                .param("b", branchId)
                .param("k", debtKind)
                .query(Date.class)
                .optional()
                .map(Date::toLocalDate)
                .filter(date::isBefore)
                .ifPresent(cut -> {
                    throw YuzplusException.badRequest("payment.dateTooOld", cut.format(DAY));
                });
    }
}
