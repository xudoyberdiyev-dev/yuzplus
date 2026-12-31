package uz.yuzplus.reporting.director;

import java.time.YearMonth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * V1Y-6 DB1: direktor bosh sahifasi KPI kartalari uchun mavjud direktor hisobotlari manbalari (yangi hisob qoidasi yoʻq): oy savdo rejasi —
 * Reja va fakt (DH5, operator rejalari yigʻindisi), yalpi foyda va marja — Foyda va zarar (DH1, joriy oy hozirgacha), tushgan pul —
 * Direktor analitikasi (DH6, mijoz toʻlovlari MT). Filial doirasi chaqiruvchida tekshirilgan boʻladi.
 */
@Service
public class DirectorHomeKpis {

    /** Yalpi foyda (QQSsiz) va har 100 soʻm savdodan qolgan foyda (marja %, 1 kasr; savdo yoʻq — null). */
    public record Gross(String gross, String marginPct) {}

    private final PlanFactReport planFact;
    private final ProfitLossReport profitLoss;
    private final DirectorSummaryReport summary;

    DirectorHomeKpis(PlanFactReport planFact, ProfitLossReport profitLoss, DirectorSummaryReport summary) {
        this.planFact = planFact;
        this.profitLoss = profitLoss;
        this.summary = summary;
    }

    /** Oy rejasi (QQS bilan): faol operator rejalarining oyga tushgan ulushi yigʻindisi; reja yoʻq — null. */
    @Transactional(readOnly = true)
    public Money monthPlan(YearMonth month, Long branchId) {
        var plans = planFact.plans(month, branchId);
        return plans.isEmpty() ? null : plans.stream().map(PlanFactReport.Plan::month).reduce(Money.ZERO, Money::plus);
    }

    /** Joriy oy (1-kundan bugungacha) yalpi foydasi — DH1 bilan bir manba. Faqat tannarx koʻrish ruxsati (prices.cost) bilan chaqiriladi. */
    @Transactional(readOnly = true)
    public Gross currentMonthGross(Actor actor, Long branchId) {
        var months = profitLoss.report(actor, branchId, 1).months();
        var m = months.getLast();
        return new Gross(m.gross(), m.grossPer100());
    }

    /** Oy boshidan bugungacha mijozlardan tushgan pul — DH6 bilan bir manba. */
    @Transactional(readOnly = true)
    public Money collectedThisMonth(Actor actor, Long branchId) {
        return Money.ofStored(summary.summary(actor, branchId).collected());
    }
}
