package uz.yuzplus.reporting.accounting;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * V2-M3 «Buxgalteriya paneli» — oy boʻyicha yigʻma (faqat oʻqish, mavjud maʼlumotdan; yangi biznes qoidasi yoʻq):
 * oʻtkazilgan kirimlar (Kirim roʻyxatidagi summa qoidasi — qatorlar narx × miqdor), YB ga qaytarishlar, oʻtkazilgan sotuvlar,
 * mijoz qaytarishlari va faktura navbati (Fakturalar sahifasi bilan bir qoida: navbatga tushgan sana, bekor qilingan buyurtmalarning
 * kutilayotgan vazifalari koʻrinmaydi). Oy chegaralari — Asia/Tashkent.
 */
@Service
class AccountingSummary {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    @Schema(description = "Hujjatlar soni va summasi (soʻm, satr). Kirim va YB qaytarishi summasi — faqat tannarx ruxsati (prices.cost) bilan; "
            + "sotuv va qaytarish summasi — faqat hisobot ruxsati (reports.all / reports.view) bilan, aks holda null")
    record DocTotal(int count, @Schema(nullable = true) String amount) {}

    @Schema(description = "Faktura navbati: oy ichida navbatga tushganlar (holat boʻyicha) va hozir kutilayotganlarning hammasi")
    record InvoiceTotals(int pending, int sent, int pendingAll, int overdueAll) {}

    record AccountingSummaryView(
            @Schema(description = "YYYY-MM") String month,
            LocalDate from,
            LocalDate to,
            @Schema(nullable = true, description = "null — barcha filiallar") Long branchId,
            DocTotal receipts,
            DocTotal supplierReturns,
            DocTotal sales,
            @Schema(nullable = true, description = "Sotuvlar QQS summasi (faqat reports.all / reports.view)") String salesVat,
            DocTotal salesReturns,
            @Schema(nullable = true, description = "Sof sotuv = sotuvlar − mijoz qaytarishlari (faqat reports.all / reports.view)") String netSales,
            InvoiceTotals invoices) {}

    private final JdbcClient jdbc;

    AccountingSummary(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Doira: barcha filiallar ruxsati boʻlmasa — faqat oʻz filiali; boshqa filial soʻralsa — 404 (mavjud uslub). */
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
    AccountingSummaryView summary(Actor actor, YearMonth month, Long branchId, boolean costVisible, boolean salesVisible) {
        Long b = scope(actor, branchId);
        LocalDate from = month.atDay(1);
        LocalDate to = month.atEndOfMonth();
        Timestamp fromTs = Timestamp.from(from.atStartOfDay(TASHKENT).toInstant());
        Timestamp toTs = Timestamp.from(to.plusDays(1).atStartOfDay(TASHKENT).toInstant());

        record Row(int count, BigDecimal amount, BigDecimal vat) {}
        Row receipts = jdbc.sql("""
                SELECT count(DISTINCT r.id) AS n, coalesce(sum(yuzplus_scaled_amount(rl.price, rl.qty, u.scale)), 0) AS amount, 0 AS vat
                FROM receipt r
                LEFT JOIN (receipt_line rl JOIN product p ON p.id = rl.product_id JOIN unit u ON u.id = p.unit_id) ON rl.receipt_id = r.id
                WHERE r.status = 'POSTED' AND r.receipt_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR r.branch_id = :b)""")
                .param("f", Date.valueOf(from)).param("t", Date.valueOf(to)).param("b", b)
                .query((rs, n) -> new Row(rs.getInt("n"), rs.getBigDecimal("amount"), rs.getBigDecimal("vat"))).single();
        Row supplierReturns = jdbc.sql("""
                SELECT count(*) AS n, coalesce(sum(total_amount), 0) AS amount, 0 AS vat FROM supplier_return
                WHERE status = 'POSTED' AND posted_at >= :fs AND posted_at < :ts AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("fs", fromTs).param("ts", toTs).param("b", b)
                .query((rs, n) -> new Row(rs.getInt("n"), rs.getBigDecimal("amount"), rs.getBigDecimal("vat"))).single();
        Row sales = jdbc.sql("""
                SELECT count(*) AS n, coalesce(sum(total), 0) AS amount, coalesce(sum(vat_total), 0) AS vat FROM sale
                WHERE status = 'POSTED' AND sale_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("f", Date.valueOf(from)).param("t", Date.valueOf(to)).param("b", b)
                .query((rs, n) -> new Row(rs.getInt("n"), rs.getBigDecimal("amount"), rs.getBigDecimal("vat"))).single();
        Row returns = jdbc.sql("""
                SELECT count(*) AS n, coalesce(sum(total), 0) AS amount, coalesce(sum(vat_total), 0) AS vat FROM sales_return
                WHERE cancelled_at IS NULL AND return_date BETWEEN :f AND :t AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("f", Date.valueOf(from)).param("t", Date.valueOf(to)).param("b", b)
                .query((rs, n) -> new Row(rs.getInt("n"), rs.getBigDecimal("amount"), rs.getBigDecimal("vat"))).single();
        // Fakturalar sahifasi (InvoiceTasks.list) bilan bir qoida: kutilayotgan vazifa bekor qilingan/rad etilgan buyurtmada koʻrinmaydi
        InvoiceTotals invoices = jdbc.sql("""
                SELECT count(*) FILTER (WHERE t.status = 'PENDING' AND t.opened_at >= :fs AND t.opened_at < :ts) AS pending,
                       count(*) FILTER (WHERE t.status = 'SENT' AND t.opened_at >= :fs AND t.opened_at < :ts) AS sent,
                       count(*) FILTER (WHERE t.status = 'PENDING') AS pending_all,
                       count(*) FILTER (WHERE t.status = 'PENDING' AND t.opened_at < now() - INTERVAL '1 day') AS overdue_all
                FROM invoice_task t
                WHERE NOT (t.status = 'PENDING' AND EXISTS (SELECT 1 FROM sales_order o WHERE o.id = t.order_id
                                                           AND o.status IN ('CANCELLED', 'REJECTED')))
                  AND (CAST(:b AS BIGINT) IS NULL OR t.branch_id = :b)""")
                .param("fs", fromTs).param("ts", toTs).param("b", b)
                .query((rs, n) -> new InvoiceTotals(rs.getInt("pending"), rs.getInt("sent"), rs.getInt("pending_all"), rs.getInt("overdue_all")))
                .single();

        Money salesAmount = money(sales.amount());
        Money returnsAmount = money(returns.amount());
        return new AccountingSummaryView(month.toString(), from, to, b,
                new DocTotal(receipts.count(), costVisible ? money(receipts.amount()).toString() : null),
                new DocTotal(supplierReturns.count(), costVisible ? money(supplierReturns.amount()).toString() : null),
                new DocTotal(sales.count(), salesVisible ? salesAmount.toString() : null), salesVisible ? money(sales.vat()).toString() : null,
                new DocTotal(returns.count(), salesVisible ? returnsAmount.toString() : null),
                salesVisible ? salesAmount.minus(returnsAmount).toString() : null, invoices);
    }

    private static Money money(BigDecimal v) {
        return new Money(v == null ? BigDecimal.ZERO : v);
    }
}
