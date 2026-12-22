package uz.yuzplus.identity.company;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA3-2: oylik hisob-faktura avtomatik (Qoidalar «Hisob-faktura»: toʻlov muddatidan 5 kun oldin). Davr — birinchi toʻlov kuni boʻyicha:
 * keyingi davr = oxirgi (bekor qilinmagan) hisob-faktura davri tugagan kunning ertasi; hisob-faktura yoʻq boʻlsa — sinov tugagan kun. Toʻlov
 * muddati — davr boshi (oldindan toʻlov). Faqat {@code ACTIVE}, {@code SUSPENDED} (qarzi hujjatlanadi) va {@code TRIAL} (sinov tugashidan).
 *
 * <p>Oʻtkazib yuborilgan kunlar (server oʻchgan) — davr tugaguncha chiqariladi; davri butunlay oʻtib ketgan (masalan, billingdan oldingi
 * kompaniya, hisob-fakturasi yoʻq) — chiqarilmaydi: birinchi hisob-faktura qoʻlda, keyingilari avtomatik. Takroriy/parallel ishga tushish —
 * {@link PlatformBilling#createInvoice} kompaniya qulfi ostida davr kesishuvini tekshiradi (409 → oʻtkazib yuboriladi): bir davr — bitta.
 */
@Component
class BillingAutoInvoices {

    private static final Logger log = LoggerFactory.getLogger(BillingAutoInvoices.class);

    /** Toʻlov muddatidan shuncha kun oldin chiqariladi. */
    static final int DAYS_BEFORE_DUE = 5;

    record Next(LocalDate periodStart, LocalDate dueDate) {}

    private final JdbcClient jdbc;
    private final PlatformBilling billing;

    BillingAutoInvoices(JdbcClient jdbc, PlatformBilling billing) {
        this.jdbc = jdbc;
        this.billing = billing;
    }

    /** Kunlik, Toshkent 00:15 (avto-toʻxtatishdan keyin). */
    @Scheduled(cron = "0 15 0 * * *", zone = "Asia/Tashkent")
    void daily() {
        int n = run(billing.today());
        if (n > 0) {
            log.info("Avtomatik hisob-faktura: {} ta chiqarildi", n);
        }
    }

    int run(LocalDate today) {
        List<Long> companies = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id FROM platform.company WHERE status IN ('ACTIVE', 'SUSPENDED', 'TRIAL') AND id <> :main ORDER BY id""")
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

    /** Keyingi davr (chiqarish vaqti kelmagan boʻlsa ham); aniqlab boʻlmasa — boʻsh. */
    Optional<Next> next(long companyId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT coalesce(
                                   (SELECT max(i.period_end) + 1 FROM platform.billing_invoice i
                                    WHERE i.company_id = c.id AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)),
                                   (c.trial_ends_at AT TIME ZONE 'Asia/Tashkent')::date)
                        FROM platform.company c WHERE c.id = :c AND c.status IN ('ACTIVE', 'SUSPENDED', 'TRIAL')""")
                .param("c", companyId).query((rs, n) -> Optional.ofNullable(rs.getObject(1, LocalDate.class))).optional()
                .flatMap(x -> x).map(ps -> new Next(ps, ps)));
    }

    /** Vaqti kelgan boʻlsa ({@code muddat − 5 ≤ bugun ≤ davr oxiri}) — chiqaradi; davr band (parallel/takroriy) — boʻsh. */
    Optional<PlatformBilling.BillingInvoice> issueIfDue(long companyId, LocalDate today) {
        if (companyId == Tenant.DEFAULT.companyId()) {
            return Optional.empty();
        }
        Optional<Next> next = next(companyId);
        if (next.isEmpty()) {
            return Optional.empty();
        }
        LocalDate ps = next.get().periodStart();
        LocalDate due = next.get().dueDate();
        if (today.isBefore(due.minusDays(DAYS_BEFORE_DUE)) || today.isAfter(ps.plusMonths(1).minusDays(1))) {
            return Optional.empty();
        }
        try {
            return Optional.of(billing.createInvoice(companyId, ps, due, null, null, null, true));
        } catch (YuzplusException e) {
            if (e.status() == HttpStatus.CONFLICT) { // davr band (boshqa ishga tushish chiqardi) yoki summa 0
                return Optional.empty();
            }
            throw e;
        }
    }
}
