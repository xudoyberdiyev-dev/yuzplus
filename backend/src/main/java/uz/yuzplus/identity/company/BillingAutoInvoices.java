package uz.yuzplus.identity.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import io.swagger.v3.oas.annotations.media.Schema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA3-2: oylik hisob-faktura avtomatik (Qoidalar «Hisob-faktura»: toʻlov muddatidan 5 kun oldin). Davr — birinchi toʻlov kuni boʻyicha:
 * keyingi davr = oxirgi (bekor qilinmagan) hisob-faktura davri tugagan kunning ertasi. Toʻlov muddati — davr boshi (oldindan toʻlov).
 *
 * <p>Tekshiruv tuzatishlari (xavfsizlik):
 * <ul>
 *   <li>kunlik vazifa {@code yuzplus.billing.auto-invoice.enabled} sozlamasi ortida, standart OʻCHIQ;</li>
 *   <li>faqat kamida bitta qoʻlda ({@code auto = false}, bekor qilinmagan) hisob-faktura chiqarilgan kompaniyaga — birinchi hisob-faktura
 *       doim qoʻlda (mavjud/billingdan oldingi kompaniyalarga eski davr uchun avtomatik chiqmaydi);</li>
 *   <li>faqat {@code ACTIVE} va {@code TRIAL}; {@code SUSPENDED} ga chiqmaydi (qayta yoqilgach davom etadi);</li>
 *   <li>muddat = max(davr boshi, bugun + 5): kechikib (server oʻchgan) chiqarilsa ham toʻlashga kamida 5 kun — oʻtgan muddatli hisob-faktura
 *       avtomatik chiqmaydi va ertasi kuni toʻxtatishga sabab boʻlmaydi; bu muddat davr oxiridan oshsa (davrning oxirgi 5 kuni yoki davr
 *       oʻtib ketgan) — chiqarilmaydi, shu davr qoʻlda chiqarilguncha avtomatik chiqarish toʻxtaydi (log).</li>
 * </ul>
 * Takroriy/parallel ishga tushish — {@link PlatformBilling#createInvoice} kompaniya qulfi ostida davr kesishuvini tekshiradi (409 → oʻtkazib
 * yuboriladi): bir davr — bitta.
 */
@Component
class BillingAutoInvoices {

    private static final Logger log = LoggerFactory.getLogger(BillingAutoInvoices.class);

    /** Toʻlov muddatidan shuncha kun oldin chiqariladi. */
    static final int DAYS_BEFORE_DUE = 5;

    record Next(LocalDate periodStart, LocalDate periodEnd, LocalDate dueDate) {}

    /** Avto-faktura holati (xodimga): kutilmoqda / navbatdagi ishga tushishda / toʻxtagan (qoʻlda chiqaring) / mos emas. */
    enum State {
        /** Chiqarish sanasi (davr boshi − 5) hali kelmagan. */
        WAITING,
        /** Vaqti kelgan — navbatdagi kunlik ishga tushishda chiqariladi. */
        DUE,
        /** Kech qoldi (muddat bugun + 5 davr oxiridan oshadi yoki davr oʻtgan) — davrni qoʻlda chiqaring, aks holda avto toʻxtab turadi. */
        STALLED,
        /** Qoʻlda chiqarilgan hisob-faktura yoʻq yoki kompaniya ACTIVE/TRIAL emas. */
        NOT_ELIGIBLE
    }

    record AutoInvoiceStatus(@Schema(description = "Kunlik vazifa yoqilganmi (yuzplus.billing.auto-invoice.enabled)") boolean enabled,
            @Schema(allowableValues = {"WAITING", "DUE", "STALLED", "NOT_ELIGIBLE"}) String state,
            @Schema(nullable = true) LocalDate periodStart, @Schema(nullable = true) LocalDate periodEnd,
            @Schema(nullable = true, description = "Chiqarish sanasi: davr boshi − 5 kun") LocalDate issueOn) {}

    private final JdbcClient jdbc;
    private final PlatformBilling billing;
    private final boolean enabled;

    BillingAutoInvoices(JdbcClient jdbc, PlatformBilling billing, @Value("${yuzplus.billing.auto-invoice.enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.billing = billing;
        this.enabled = enabled;
    }

    /** Kunlik, Toshkent 00:15 (avto-toʻxtatishdan keyin); sozlama yoqilgan boʻlsa. */
    @Scheduled(cron = "0 15 0 * * *", zone = "Asia/Tashkent")
    void daily() {
        if (!enabled) {
            return;
        }
        int n = run(billing.today());
        if (n > 0) {
            log.info("Avtomatik hisob-faktura: {} ta chiqarildi", n);
        }
    }

    int run(LocalDate today) {
        List<Long> companies = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id FROM platform.company WHERE status IN ('ACTIVE', 'TRIAL') AND id <> :main ORDER BY id""")
                .param("main", Tenant.DEFAULT.companyId()).query(Long.class).list());
        int issued = 0;
        for (long id : companies) {
            try {
                if (issueIfDue(id, today).isPresent()) {
                    issued++;
                }
            } catch (RuntimeException e) {
                log.warn("Avtomatik hisob-faktura: kompaniya {} — xato", id, e);
            }
        }
        return issued;
    }

    /**
     * Keyingi davr (chiqarish vaqti kelmagan boʻlsa ham). Langar (anchor) — birinchi qoʻlda chiqarilgan (bekor qilinmagan) hisob-faktura davri
     * boshi; n-davr = [anchor + n oy, anchor + (n+1) oy − 1 kun] — oy oxiri siljimaydi (31.01 → 28.02 → 31.03 …). Keyingisi — oxirgi bekor
     * qilinmagan davr oxiridan keyin boshlanadigan birinchi n-davr; muddat — davr boshi. Kompaniya {@code ACTIVE}/{@code TRIAL} emas yoki
     * qoʻlda chiqarilgan hisob-fakturasi yoʻq — boʻsh.
     */
    Optional<Next> next(long companyId) {
        record Row(LocalDate anchor, LocalDate lastEnd) {}
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT (SELECT min(m.period_start) FROM platform.billing_invoice m WHERE m.company_id = c.id AND NOT m.auto
                                AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = m.id)),
                               (SELECT max(i.period_end) FROM platform.billing_invoice i
                                WHERE i.company_id = c.id AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id))
                        FROM platform.company c WHERE c.id = :c AND c.status IN ('ACTIVE', 'TRIAL')""")
                .param("c", companyId).query((rs, n) -> new Row(rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class))).optional()
                .filter(r -> r.anchor() != null && r.lastEnd() != null)
                .map(r -> period(r.anchor(), r.lastEnd())));
    }

    /** Keyingi davr: oxirgi davrdan keyingi kun (uzluksiz, ustma-ust emas), oxiri — {@link #periodEnd}. */
    static Next period(LocalDate anchor, LocalDate lastEnd) {
        LocalDate ps = lastEnd.plusDays(1);
        return new Next(ps, periodEnd(anchor, ps), ps);
    }

    /**
     * Davr oxiri: boshi langar toʻrida ({@code anchor + n oy}) boʻlsa — {@code anchor + (n+1) oy − 1} (oy oxiri siljimaydi); aks holda (langar
     * yoʻq, boshi langardan oldin yoki toʻrdan tashqari qoʻlda davr) — {@code boshi + 1 oy − 1}. Qoʻlda va avtomatik chiqarishda bir xil.
     */
    static LocalDate periodEnd(LocalDate anchor, LocalDate periodStart) {
        if (anchor != null && !periodStart.isBefore(anchor)) {
            int n = 0;
            while (anchor.plusMonths(n).isBefore(periodStart)) {
                n++;
            }
            if (anchor.plusMonths(n).equals(periodStart)) {
                return anchor.plusMonths(n + 1L).minusDays(1);
            }
        }
        return periodStart.plusMonths(1).minusDays(1);
    }

    /** Xodim uchun holat (kompaniya kartasi / SA3-3): jim toʻxtab qolgan avto-fakturani koʻrsatadi. */
    AutoInvoiceStatus status(long companyId, LocalDate today) {
        Optional<Next> next = companyId == Tenant.DEFAULT.companyId() ? Optional.empty() : next(companyId);
        if (next.isEmpty()) {
            return new AutoInvoiceStatus(enabled, State.NOT_ELIGIBLE.name(), null, null, null);
        }
        Next x = next.get();
        LocalDate issueOn = x.periodStart().minusDays(DAYS_BEFORE_DUE);
        State st = today.isBefore(issueOn) ? State.WAITING
                : dueDate(x.periodStart(), today).isAfter(x.periodEnd()) ? State.STALLED : State.DUE;
        return new AutoInvoiceStatus(enabled, st.name(), x.periodStart(), x.periodEnd(), issueOn);
    }

    /** Muddat: davr boshi, lekin bugundan kamida 5 kun keyin (kechikib chiqarilganda ham oʻtgan muddat boʻlmasin). */
    static LocalDate dueDate(LocalDate periodStart, LocalDate today) {
        LocalDate earliest = today.plusDays(DAYS_BEFORE_DUE);
        return periodStart.isBefore(earliest) ? earliest : periodStart;
    }

    /**
     * Vaqti kelgan boʻlsa ({@code davr boshi − 5 ≤ bugun}) — chiqaradi, muddat = {@link #dueDate}; muddat davr oxiridan oshsa — chiqarilmaydi
     * (qoʻlda). Davr band (parallel/takroriy) — boʻsh.
     */
    Optional<PlatformBilling.BillingInvoice> issueIfDue(long companyId, LocalDate today) {
        if (companyId == Tenant.DEFAULT.companyId()) {
            return Optional.empty();
        }
        Optional<Next> next = next(companyId);
        if (next.isEmpty()) {
            return Optional.empty();
        }
        LocalDate ps = next.get().periodStart();
        LocalDate pe = next.get().periodEnd();
        if (today.isBefore(ps.minusDays(DAYS_BEFORE_DUE))) {
            return Optional.empty();
        }
        LocalDate due = dueDate(ps, today);
        if (due.isAfter(pe)) {
            log.warn("Avtomatik hisob-faktura: kompaniya {} — {} davri uchun kech (muddat {} davrdan tashqarida), qoʻlda chiqaring",
                    companyId, ps, due);
            return Optional.empty();
        }
        try {
            return Optional.of(billing.createInvoice(companyId, ps, pe, due, null, null, null, true));
        } catch (YuzplusException e) {
            if (e.status() == HttpStatus.CONFLICT) { // davr band (boshqa ishga tushish chiqardi) yoki summa 0
                return Optional.empty();
            }
            throw e;
        }
    }
}
