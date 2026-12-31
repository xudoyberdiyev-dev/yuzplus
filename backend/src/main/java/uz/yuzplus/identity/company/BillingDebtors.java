package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA3-2: qarzdorlar va avto-toʻxtatish (docs/v2/SA3-reja.md, Qoidalar «Toʻlov kechikishi va toʻxtatish»). Muddat oʻtgan kundan — «Toʻlov
 * kutilmoqda»; toʻxtatishdan 2 kun oldin — ogohlantirish (SA4-2: xabar — {@link #warn}); muddatdan 14 kun oʻtsa — {@code SUSPENDED} + audit
 * {@code platform.autoSuspend}. Qayta faollashtirish — Egasi/Buxgalter, mavjud {@code POST /companies/{id}/status}.
 *
 * <p>Poyga: toʻxtatish kompaniya qatorini {@code FOR NO KEY UPDATE} bilan qulflaydi — toʻlov ({@link PlatformBilling#pay}) bilan bir xil qulf, shuning
 * uchun ular ketma-ket; qulfdan keyin qarz qayta oʻqiladi (READ COMMITTED: yangi buyruq — yangi surat), toʻlov avval tushgan boʻlsa — toʻxtatilmaydi.
 * Takroriy ishga tushish: holat qayta tekshiriladi va {@code platform.billing_auto_suspend.invoice_id UNIQUE} — bitta hisob-faktura uchun bir marta.
 *
 * <p>Tekshiruv tuzatishlari: kunlik vazifa {@code yuzplus.billing.auto-suspend.enabled} sozlamasi ortida, standart OʻCHIQ (egasi yoqadi).
 * Imtiyoz: {@code platform.company.billing_suspend_not_before} — qoʻlda qayta yoqilganda (SUSPENDED → ACTIVE) va qaytarish toʻlangan
 * hisob-fakturani qayta ochganda = bugun + 14; shu sanadan oldin avtomatik toʻxtatilmaydi. Toʻxtatish sanasi = max(muddat + 14, imtiyoz).
 */
@Component
class BillingDebtors {

    private static final Logger log = LoggerFactory.getLogger(BillingDebtors.class);

    /** Muddatdan shuncha kun oʻtsa — avto-toʻxtatish (Qoidalar). */
    static final int SUSPEND_AFTER_DAYS = 14;
    /** Toʻxtatishdan shuncha kun oldin — ogohlantirish (Qoidalar: 2 kun). */
    static final int WARN_BEFORE_DAYS = 2;
    /** Qayta yoqish / qaytarishdan keyin avto-toʻxtatishgacha imtiyoz (kun). */
    static final int SUSPEND_GRACE_DAYS = 14;

    enum Stage {
        /** Muddat oʻtgan, ogohlantirishgacha. */
        PAYMENT_AWAITED,
        /** Toʻxtatishgacha ≤ 2 kun. */
        WARNING,
        /** Toʻxtatish sanasi kelgan, kompaniya hali faol (vazifa hali ishlamagan, oʻchiq yoki qoʻlda qayta yoqilgan). */
        SUSPEND_DUE,
        /** Kompaniya toʻxtatilgan. */
        SUSPENDED
    }

    record BillingDebtor(long companyId, String companyName,
            @Schema(allowableValues = {"ACTIVE", "TRIAL", "SUSPENDED"}) String companyStatus,
            @Schema(description = "Ochiq hisob-fakturalar qoldigʻi, soʻm («1200000.00»)") String debt,
            @Schema(description = "Shundan muddati oʻtgani") String overdueDebt,
            long oldestInvoiceId, @Schema(description = "Eng eski muddati oʻtgan hisob-faktura") String oldestInvoiceNumber,
            LocalDate oldestDueDate,
            @Schema(description = "Muddatdan necha kun oʻtgan (Toshkent sanasi boʻyicha)") long daysOverdue,
            @Schema(nullable = true, description = "Avto-toʻxtatish sanasi: avto-toʻxtatish yozuvi YOʻQ eng eski ochiq hisob-faktura muddati + 14 kun "
                    + "va imtiyozdan kechrogʻi (vazifa bilan bir xil hisob); hammasi boʻyicha allaqachon toʻxtatilgan (qoʻlda qayta yoqilgan) — null")
            LocalDate suspendOn,
            @Schema(allowableValues = {"PAYMENT_AWAITED", "WARNING", "SUSPEND_DUE", "SUSPENDED"}) String stage,
            @Schema(nullable = true, description = "Oxirgi avto-toʻxtatish vaqti (ochiq hisob-faktura boʻyicha)") Instant autoSuspendedAt) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformAdmins admins;
    private final PlatformBilling billing;
    private final Tenants tenants;
    private final boolean enabled;
    private final org.springframework.context.ApplicationEventPublisher events;

    BillingDebtors(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, PlatformBilling billing, Tenants tenants,
            @Value("${yuzplus.billing.auto-suspend.enabled:false}") boolean enabled, org.springframework.context.ApplicationEventPublisher events) {
        this.enabled = enabled;
        this.events = events;
        this.jdbc = jdbc;
        this.tx = tx;
        this.admins = admins;
        this.billing = billing;
        this.tenants = tenants;
    }

    /** Ochiq (bekor qilinmagan, qoldigʻi bor) hisob-fakturalar. */
    private static final String OPEN = """
            open AS (
                SELECT i.id, i.company_id, i.number, i.due_date,
                       i.amount - coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0) AS left_amount
                FROM platform.billing_invoice i
                WHERE NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id))""";

    /** Avto-toʻxtatish sababi boʻla oladigan hisob-faktura: ochiq, qoldigʻi bor, avval toʻxtatish sababi boʻlmagan — eng eski muddat. */
    private static final String NEXT_CAUSE = """
            SELECT o.id, o.number, o.due_date FROM open o
            WHERE o.company_id = :c AND o.left_amount > 0
              AND NOT EXISTS (SELECT 1 FROM platform.billing_auto_suspend s WHERE s.invoice_id = o.id)
            ORDER BY o.due_date, o.id LIMIT 1""";

    // ===== qarzdorlar =====

    /** Muddati oʻtgan ochiq hisob-fakturasi bor kompaniyalar — eng uzoq kechikkan birinchi. */
    List<BillingDebtor> debtors(LocalDate today) {
        record Raw(long id, String name, String status, Money debt, Money overdue, long invoiceId, String number, LocalDate due,
                Instant suspendedAt, LocalDate notBefore, LocalDate causeDue) {}
        List<Raw> raw = TenantContext.callPlatform(() -> jdbc.sql("WITH " + OPEN + """
                        , agg AS (
                            SELECT company_id, sum(left_amount) AS debt, sum(left_amount) FILTER (WHERE due_date < :today) AS overdue
                            FROM open WHERE left_amount > 0 GROUP BY company_id
                            HAVING min(due_date) < :today)
                        SELECT c.id, c.name, c.status, agg.debt, agg.overdue, o.id, o.number, o.due_date,
                               (SELECT max(s.created_at) FROM platform.billing_auto_suspend s JOIN open so ON so.id = s.invoice_id
                                WHERE s.company_id = c.id AND so.left_amount > 0),
                               c.billing_suspend_not_before, nc.due_date
                        FROM agg JOIN platform.company c ON c.id = agg.company_id
                        JOIN LATERAL (SELECT id, number, due_date FROM open WHERE company_id = c.id AND left_amount > 0
                                      ORDER BY due_date, id LIMIT 1) o ON true
                        LEFT JOIN LATERAL (SELECT due_date FROM open WHERE company_id = c.id AND left_amount > 0
                                             AND NOT EXISTS (SELECT 1 FROM platform.billing_auto_suspend s WHERE s.invoice_id = open.id)
                                           ORDER BY due_date, id LIMIT 1) nc ON true
                        WHERE c.id <> :main
                        ORDER BY o.due_date, c.id""")
                .param("today", today).param("main", Tenant.DEFAULT.companyId())
                .query((rs, n) -> new Raw(rs.getLong(1), rs.getString(2), rs.getString(3), new Money(rs.getBigDecimal(4)),
                        new Money(rs.getBigDecimal(5)), rs.getLong(6), rs.getString(7), rs.getObject(8, LocalDate.class),
                        rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(), rs.getObject(10, LocalDate.class), rs.getObject(11, LocalDate.class)))
                .list());
        return raw.stream().map(r -> {
            long days = ChronoUnit.DAYS.between(r.due(), today);
            LocalDate suspendOn = r.causeDue() == null ? null : suspendOn(r.causeDue(), r.notBefore());
            return new BillingDebtor(r.id(), r.name(), r.status(), r.debt().toString(), r.overdue().toString(), r.invoiceId(), r.number(), r.due(),
                    days, suspendOn, stage(r.status(), today, suspendOn).name(), r.suspendedAt());
        }).toList();
    }

    /** Toʻxtatish sanasi: muddat + 14, imtiyoz (qayta yoqish/qaytarish) undan keyin boʻlsa — imtiyoz sanasi. */
    static LocalDate suspendOn(LocalDate dueDate, LocalDate notBefore) {
        LocalDate byDue = dueDate.plusDays(SUSPEND_AFTER_DAYS);
        return notBefore != null && notBefore.isAfter(byDue) ? notBefore : byDue;
    }

    /** Vazifa va roʻyxat uchun yagona qoida: sabab boʻla oladigan hisob-faktura bor va toʻxtatish sanasi keldi. */
    static boolean suspendDue(LocalDate today, LocalDate suspendOn) {
        return suspendOn != null && !today.isBefore(suspendOn);
    }

    static Stage stage(String companyStatus, LocalDate today, LocalDate suspendOn) {
        if ("SUSPENDED".equals(companyStatus)) {
            return Stage.SUSPENDED;
        }
        if (suspendOn == null) {
            return Stage.PAYMENT_AWAITED; // qoʻlda qayta yoqilgan, yangi sabab yoʻq — vazifa toʻxtatmaydi
        }
        if (suspendDue(today, suspendOn)) {
            return Stage.SUSPEND_DUE;
        }
        return !today.isBefore(suspendOn.minusDays(WARN_BEFORE_DAYS)) ? Stage.WARNING : Stage.PAYMENT_AWAITED;
    }

    // ===== avto-toʻxtatish =====

    /** Kunlik, Toshkent 00:05 — muddatdan 14 kun oʻtgan qarzli faol/sinovdagi kompaniyalarni toʻxtatadi (sozlama yoqilgan boʻlsa). */
    @Scheduled(cron = "0 5 0 * * *", zone = "Asia/Tashkent")
    void daily() {
        if (!enabled) {
            return;
        }
        LocalDate today = billing.today();
        try {
            warn(today);
        } catch (RuntimeException e) {
            // xabar bosqichidagi xato avto-toʻxtatishni toʻxtatmaydi (shaxsiy maʼlumot logga yozilmaydi)
            log.warn("Avto-toʻxtatish: ogohlantirish xabarlari tayyorlanmadi ({})", e.getClass().getSimpleName());
        }
        int n = run(today);
        if (n > 0) {
            log.info("Avto-toʻxtatish: {} ta kompaniya toʻxtatildi", n);
        }
    }

    /**
     * SA4-2: ogohlantirish bosqichidagi (toʻxtatishgacha ≤ 2 kun) kompaniyalarga «Avtomatik toʻxtatishdan oldin» hodisasi. Faqat avto-toʻxtatish
     * yoqilganda chaqiriladi (aks holda vaʼda qilingan toʻxtatish boʻlmaydi). Kalit — kompaniya + toʻxtatish sanasi: shu sana uchun bir marta.
     * Nechta hodisa nashr qilingani qaytariladi (yuborish — {@link PlatformMessages}, avtomatik yuborish yoqilgan boʻlsa).
     */
    int warn(LocalDate today) {
        int n = 0;
        for (BillingDebtor d : debtors(today)) {
            if (!Stage.WARNING.name().equals(d.stage()) || d.suspendOn() == null) {
                continue;
            }
            try {
                events.publishEvent(warning(d, today));
                n++;
            } catch (RuntimeException e) {
                // bitta kompaniyadagi xato qolganlarini va avto-toʻxtatishni toʻxtatmaydi; logda faqat ichki id va xato turi
                log.warn("Avto-toʻxtatish ogohlantirishi: kompaniya {} — xabar tayyorlanmadi ({})", d.companyId(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    static PlatformMessages.AutoMessage warning(BillingDebtor d, LocalDate today) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("hisob_faktura_raqami", d.oldestInvoiceNumber() == null ? "" : d.oldestInvoiceNumber());
        values.put("summa", MessageTexts.money(new BigDecimal(d.debt())));
        values.put("toxtatish_sanasi", MessageTexts.date(d.suspendOn()));
        values.put("qolgan_kun", String.valueOf(ChronoUnit.DAYS.between(today, d.suspendOn())));
        return new PlatformMessages.AutoMessage(MessageTemplate.SUSPEND_WARNING, d.companyId(),
                "SUSPEND_WARNING:" + d.companyId() + ":" + d.suspendOn(), Map.copyOf(values));
    }

    /** Nomzodlar boʻyicha {@link #suspendIfDue}; bitta kompaniyadagi xato qolganlarini toʻxtatmaydi. */
    int run(LocalDate today) {
        int suspended = 0;
        for (long companyId : candidates(today)) {
            try {
                if (suspendIfDue(companyId, today)) {
                    suspended++;
                }
            } catch (RuntimeException e) {
                log.warn("Avto-toʻxtatish: kompaniya {} — xato", companyId, e);
            }
        }
        return suspended;
    }

    /** Qulfsiz tanlov (yakuniy tekshiruv — {@link #suspendIfDue} ichida, qulf ostida). */
    List<Long> candidates(LocalDate today) {
        return TenantContext.callPlatform(() -> jdbc.sql("WITH " + OPEN + """
                        SELECT DISTINCT c.id FROM open o JOIN platform.company c ON c.id = o.company_id
                        WHERE o.left_amount > 0 AND o.due_date <= CAST(:last AS date) AND c.status IN ('ACTIVE', 'TRIAL') AND c.id <> :main
                          AND (c.billing_suspend_not_before IS NULL OR c.billing_suspend_not_before <= CAST(:today AS date))
                          AND NOT EXISTS (SELECT 1 FROM platform.billing_auto_suspend s WHERE s.invoice_id = o.id)
                        ORDER BY c.id""")
                .param("today", today).param("last", today.minusDays(SUSPEND_AFTER_DAYS)).param("main", Tenant.DEFAULT.companyId())
                .query(Long.class).list());
    }

    /**
     * Bitta kompaniya, bitta tranzaksiya: kompaniya qatori qulflanadi, holat va qarz qulf ostida qayta oʻqiladi. Muddatdan ≥ 14 kun oʻtgan,
     * avval avto-toʻxtatish sababi boʻlmagan ochiq hisob-faktura boʻlsa — yozuv + {@code SUSPENDED} + audit. Toʻxtatdimi — {@code true}.
     */
    boolean suspendIfDue(long companyId, LocalDate today) {
        if (companyId == Tenant.DEFAULT.companyId()) {
            return false;
        }
        boolean done = Boolean.TRUE.equals(TenantContext.callPlatform(() -> tx.execute(st -> {
            record Row(String status, LocalDate notBefore) {}
            Optional<Row> row = jdbc.sql("SELECT status, billing_suspend_not_before FROM platform.company WHERE id = :c FOR NO KEY UPDATE")
                    .param("c", companyId).query((rs, n) -> new Row(rs.getString(1), rs.getObject(2, LocalDate.class))).optional();
            Optional<String> status = row.map(Row::status);
            if (status.isEmpty() || !(status.get().equals("ACTIVE") || status.get().equals("TRIAL"))) {
                return false;
            }
            record Due(long invoiceId, String number, LocalDate due) {}
            Optional<Due> due = jdbc.sql("WITH " + OPEN + " " + NEXT_CAUSE)
                    .param("c", companyId)
                    .query((rs, n) -> new Due(rs.getLong(1), rs.getString(2), rs.getObject(3, LocalDate.class))).optional();
            // roʻyxat bilan bir xil qoida: toʻxtatish sanasi = max(muddat + 14, imtiyoz)
            if (due.isEmpty() || !suspendDue(today, suspendOn(due.get().due(), row.get().notBefore()))) {
                return false;
            }
            BigDecimal debt = jdbc.sql("WITH " + OPEN + " SELECT coalesce(sum(left_amount), 0) FROM open WHERE company_id = :c AND left_amount > 0")
                    .param("c", companyId).query(BigDecimal.class).single();
            int recorded = jdbc.sql("""
                    INSERT INTO platform.billing_auto_suspend (company_id, invoice_id, due_date, debt, run_on)
                    VALUES (:c, :i, :d, :debt, :today) ON CONFLICT (invoice_id) DO NOTHING""")
                    .param("c", companyId).param("i", due.get().invoiceId()).param("d", due.get().due()).param("debt", debt)
                    .param("today", today).update();
            if (recorded == 0) {
                return false;
            }
            jdbc.sql("UPDATE platform.company SET status = 'SUSPENDED', updated_at = now(), version = version + 1 WHERE id = :c")
                    .param("c", companyId).update();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("status", "SUSPENDED");
            details.put("previous", status.get());
            details.put("invoice", due.get().number());
            details.put("dueDate", due.get().due().toString());
            details.put("daysOverdue", ChronoUnit.DAYS.between(due.get().due(), today));
            details.put("debt", new Money(debt).toString());
            admins.audit(null, "platform.autoSuspend", companyId, details, null);
            // SA4-2: «Kompaniya toʻxtatildi» — tranzaksiya yakunlangach (bitta hisob-faktura — bir marta)
            events.publishEvent(new PlatformMessages.AutoMessage(MessageTemplate.COMPANY_SUSPENDED, companyId,
                    "COMPANY_SUSPENDED:" + due.get().invoiceId(), Map.of("summa", MessageTexts.money(debt))));
            return true;
        })));
        if (done) {
            tenants.invalidate();
        }
        return done;
    }
}
