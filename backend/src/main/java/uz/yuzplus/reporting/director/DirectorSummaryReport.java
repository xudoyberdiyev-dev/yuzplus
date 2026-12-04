package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * DH6 · Direktor analitikasi bosh sahifasi uchun qo'shimcha ko'rsatkich: shu oyda mijozlardan tushgan pul (mijoz to'lovlari — MT,
 * {@code party_ledger}) va o'tgan oyning shu kunigacha tushgani. Qolgan kartalar R1–R5 hisobotlaridan olinadi.
 */
@Service
class DirectorSummaryReport {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    public record DirectorSummaryView(@Schema(nullable = true) Long branchId, LocalDate today,
            @Schema(description = "Oy, YYYY-MM") String month,
            @Schema(description = "Shu oy boshidan bugungacha mijozlardan tushgan pul") String collected,
            @Schema(description = "O'tgan oyning shu kunigacha tushgan pul") String collectedPrev) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    DirectorSummaryReport(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public DirectorSummaryView summary(Actor actor, Long requestedBranch) {
        Long branchId = requestedBranch == null && !actor.allBranches() ? actor.branchId() : requestedBranch;
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        LocalDate today = LocalDate.now(clock.withZone(TASHKENT));
        LocalDate from = today.withDayOfMonth(1);
        LocalDate prevFrom = from.minusMonths(1);
        LocalDate prevTo = prevFrom.plusDays(Math.min(today.getDayOfMonth(), prevFrom.lengthOfMonth()) - 1L);
        return new DirectorSummaryView(branchId, today, from.toString().substring(0, 7),
                collected(branchId, from, today), collected(branchId, prevFrom, prevTo));
    }

    private String collected(Long branchId, LocalDate from, LocalDate to) {
        BigDecimal v = jdbc.sql("""
                SELECT coalesce(-sum(amount), 0) FROM party_ledger
                WHERE side = 'CUSTOMER' AND doc_type = 'MT' AND occurred_at >= :f AND occurred_at < :t
                  AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("f", start(from)).param("t", start(to.plusDays(1))).param("b", branchId)
                .query(BigDecimal.class).single();
        return new Money(v).toString();
    }

    private static Timestamp start(LocalDate d) {
        return Timestamp.from(d.atStartOfDay(TASHKENT).toInstant());
    }
}
