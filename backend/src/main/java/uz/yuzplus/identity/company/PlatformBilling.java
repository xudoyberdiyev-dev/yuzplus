package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.identity.company.BillingMath.Allocation;
import uz.yuzplus.identity.company.BillingMath.Line;
import uz.yuzplus.identity.company.BillingMath.Open;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA3-1: kompaniya billingi (docs/v2/SA3-reja.md) — hisob-faktura (HF-YYYY-NNNN), qoʻlda toʻlov, toʻlovni taqsimlash, balans/qarz/avans.
 * Har yozuvchi amal — bitta tranzaksiya: kompaniya qatori {@code FOR NO KEY UPDATE} (shu kompaniyaning billing amallari ketma-ket; FK ning
 * {@code KEY SHARE} qulfi bilan toʻqnashmaydi), yozuvlar faqat
 * qoʻshiladi (jurnal + taqsimot + audit). Balans {@code platform.billing_ledger} yigʻindisidan: musbat — qarz, manfiy — avans.
 */
@Component
class PlatformBilling {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    enum PaymentMethod {
        BANK, CASH, CLICK, PAYME, UZUM
    }

    record BillingLine(@Schema(allowableValues = {"TARIFF", "EXTRA_BRANCH", "EXTRA_USER"}) String kind, int qty,
            @Schema(description = "Birlik narxi, soʻm («250000.00»)") String unitPrice, String amount) {}

    record BillingInvoice(long id, @Schema(description = "HF-2026-0412") String number, long companyId, String tariff,
            LocalDate periodStart, LocalDate periodEnd, LocalDate dueDate,
            @Schema(description = "Summa, soʻm («1200000.00»)") String amount,
            @Schema(description = "Toʻlangan (taqsimlangan) qism") String paid,
            @Schema(description = "Qoldiq; bekor qilinganda — «0.00»") String remaining,
            @Schema(allowableValues = {"ISSUED", "PARTIAL", "PAID", "OVERDUE", "CANCELLED"}) String status,
            @Schema(nullable = true) String note, Instant createdAt,
            @Schema(nullable = true, description = "Bekor qilish sababi") String cancelReason,
            @Schema(nullable = true) Instant cancelledAt, List<BillingLine> lines) {}

    record BillingAllocation(long invoiceId, String invoiceNumber,
            @Schema(description = "Musbat — hisob-fakturaga yozilgan; manfiy — hisob-faktura bekor qilinib, avansga qaytarilgan") String amount) {}

    record BillingRefund(long id, @Schema(description = "Qaytarilgan summa, soʻm") String amount, LocalDate refundedOn, String reason,
            @Schema(nullable = true, description = "Kiritgan xodim") String createdBy, Instant createdAt) {}

    record BillingPayment(long id, long companyId, String amount,
            @Schema(description = "Hisob-fakturalarga taqsimlangan qism") String allocated,
            @Schema(description = "Taqsimlanmagan qism (qaytarilgani ayirilgan) — avans") String unallocated,
            @Schema(description = "SA3-2: qaytarilgan qism") String refunded,
            @Schema(allowableValues = {"BANK", "CASH", "CLICK", "PAYME", "UZUM"}) String method,
            @Schema(allowableValues = {"MANUAL"}) String source, LocalDate paidOn,
            @Schema(nullable = true) String reference, @Schema(nullable = true) String note,
            @Schema(nullable = true, description = "Kiritgan xodim") String createdBy, Instant createdAt,
            List<BillingAllocation> allocations, List<BillingRefund> refunds) {}

    /** SA3-2: toʻlovni qaytarish toʻliq toʻlangan hisob-fakturani qayta ochdi (qoldiq paydo boʻldi). */
    record ReopenedInvoice(long id, String number, LocalDate dueDate,
            @Schema(description = "Qaytarishdan keyingi qoldiq, soʻm") String remaining,
            @Schema(description = "Muddatdan necha kun oʻtgan (Toshkent); oʻtmagan — 0") long daysOverdue) {}

    /** SA3-2: qaytarish natijasi — toʻlov, qayta ochilgan hisob-fakturalar va avto-toʻxtatish imtiyozi (qayta ochilgan boʻlsa). */
    record RefundOutcome(BillingPayment payment, List<ReopenedInvoice> reopened, LocalDate suspendNotBefore) {}

    record BillingSummary(@Schema(description = "Jurnal yigʻindisi: musbat — qarz, manfiy — avans") String balance,
            @Schema(description = "Ochiq hisob-fakturalar qoldigʻi") String debt,
            @Schema(description = "Taqsimlanmagan toʻlovlar") String advance,
            List<BillingInvoice> invoices, List<BillingPayment> payments) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;
    private final PlatformAdmins admins;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    PlatformBilling(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, Clock clock,
            org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.jdbc = jdbc;
        this.tx = tx;
        this.readTx = new TransactionTemplate(tx.getTransactionManager());
        this.readTx.setReadOnly(true);
        this.readTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.admins = admins;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    // ===== hisob-faktura =====

    /**
     * Oylik hisob-faktura: davr {@code periodStart} dan bir oy; summa — joriy tarif + limitdan oshish (faol filial — kompaniya «xona»sidan,
     * faol foydalanuvchi — aʼzoliklar). Bekor qilinmagan hisob-faktura davri shu davr bilan kesishsa — 409. Avans boʻlsa — darhol ayriladi.
     */
    BillingInvoice createInvoice(long companyId, LocalDate periodStart, LocalDate dueDate, String note, Long accountId, String ip) {
        // langar (birinchi qoʻlda hisob-faktura) toʻridagi davr — oxiri ham toʻr boʻyicha: avto davrlar bilan boʻshliq/kesishuv yoʻq
        LocalDate anchor = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT min(m.period_start) FROM platform.billing_invoice m WHERE m.company_id = :c AND NOT m.auto
                          AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = m.id)""")
                .param("c", companyId).query((rs, n) -> rs.getObject(1, LocalDate.class)).optional().orElse(null));
        return createInvoice(companyId, periodStart, BillingAutoInvoices.periodEnd(anchor, periodStart), dueDate, note, accountId, ip, false);
    }

    /**
     * {@code auto} — SA3-2 oylik avtomatik chiqarish: audit «platform.invoiceAuto», xodimsiz; davr oxiri langar boʻyicha
     * ({@link BillingAutoInvoices#period}: 28.02 dan boshlangan davr 30.03 da tugashi mumkin).
     */
    BillingInvoice createInvoice(long companyId, LocalDate periodStart, LocalDate periodEnd, LocalDate dueDate, String note, Long accountId,
            String ip, boolean auto) {
        if (periodEnd.isBefore(periodStart.plusDays(26)) || periodEnd.isAfter(periodStart.plusDays(31))) {
            throw YuzplusException.badRequest("billing.periodRange");
        }
        if (dueDate.isBefore(periodStart.minusDays(31)) || dueDate.isAfter(periodEnd)) {
            throw YuzplusException.badRequest("billing.dueRange");
        }
        long branches = activeBranches(companyId);
        String cleanNote = blankToNull(note);
        long id = TenantContext.callPlatform(() -> tx.execute(st -> {
            record Plan(long tariffId, String code, Money price, int maxBranches, Money extraBranch, int maxUsers, Money extraUser) {}
            Plan plan = jdbc.sql("""
                            SELECT t.id, t.code, t.price, t.max_branches, t.extra_branch_price, t.max_users, t.extra_user_price
                            FROM platform.company c JOIN platform.tariff t ON t.id = c.tariff_id WHERE c.id = :c AND NOT c.technical FOR NO KEY UPDATE OF c""")
                    .param("c", companyId)
                    .query((rs, n) -> new Plan(rs.getLong(1), rs.getString(2), money(rs, 3), rs.getInt(4), money(rs, 5), rs.getInt(6), money(rs, 7)))
                    .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            jdbc.sql("""
                    SELECT i.number FROM platform.billing_invoice i
                    WHERE i.company_id = :c
                      AND daterange(i.period_start, i.period_end, '[]') && daterange(CAST(:ps AS date), CAST(:pe AS date), '[]')
                      AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)
                    ORDER BY i.period_start LIMIT 1""")
                    .param("c", companyId).param("ps", periodStart).param("pe", periodEnd).query(String.class).optional()
                    .ifPresent(n -> {
                        throw YuzplusException.conflict("billing.periodTaken", n);
                    });
            long users = jdbc.sql("SELECT count(*) FROM platform.membership WHERE company_id = :c AND status = 'ACTIVE'")
                    .param("c", companyId).query(Long.class).single();
            List<Line> lines = BillingMath.lines(plan.price(), plan.maxBranches(), branches, plan.extraBranch(), plan.maxUsers(), users,
                    plan.extraUser());
            Money total = BillingMath.total(lines);
            if (!total.isPositive()) {
                throw YuzplusException.conflict("billing.zeroAmount");
            }
            String number = nextNumber(today().getYear());
            long invoiceId = jdbc.sql("""
                    INSERT INTO platform.billing_invoice (number, company_id, tariff_id, period_start, period_end, due_date, amount, note, created_by, auto)
                    VALUES (:n, :c, :t, :ps, :pe, :d, :a, :note, :by, :auto) RETURNING id""")
                    .param("auto", auto).param("n", number).param("c", companyId).param("t", plan.tariffId()).param("ps", periodStart).param("pe", periodEnd)
                    .param("d", dueDate).param("a", total.amount()).param("note", cleanNote).param("by", accountId)
                    .query(Long.class).single();
            int no = 1;
            for (Line l : lines) {
                jdbc.sql("""
                        INSERT INTO platform.billing_invoice_line (invoice_id, line_no, kind, qty, unit_price, amount)
                        VALUES (:i, :no, :k, :q, :u, :a)""")
                        .param("i", invoiceId).param("no", no++).param("k", l.kind().name()).param("q", l.qty())
                        .param("u", l.unitPrice().amount()).param("a", l.amount().amount()).update();
            }
            jdbc.sql("INSERT INTO platform.billing_ledger (company_id, kind, invoice_id, amount) VALUES (:c, 'INVOICE', :i, :a)")
                    .param("c", companyId).param("i", invoiceId).param("a", total.amount()).update();
            List<Allocation> made = allocate(companyId, null, accountId);
            admins.audit(accountId, auto ? "platform.invoiceAuto" : "platform.invoiceCreate", companyId, Map.of("number", number, "amount", total.toString(),
                    "tariff", plan.code(), "period", periodStart.toString(), "fromAdvance", sum(made).toString()), ip);
            // SA4-2: «Hisob-faktura yaratildi» — tranzaksiya yakunlangach, avtomatik yuborish yoqilgan boʻlsa
            events.publishEvent(new PlatformMessages.AutoMessage(MessageTemplate.INVOICE_ISSUED, companyId, "INVOICE_ISSUED:" + invoiceId,
                    Map.of("hisob_faktura_raqami", number, "summa", MessageTexts.money(total.amount()), "tolov_muddati", MessageTexts.date(dueDate))));
            return invoiceId;
        }));
        return invoice(id);
    }

    /**
     * Yil boʻyicha keyingi raqam (HF-YYYY-NNNN): {@code INSERT … ON CONFLICT DO UPDATE … RETURNING} — parallel holatda, jumladan yilning
     * birinchi raqamida (hisoblagich qatori hali yoʻq) ham takrorlanmaydi. Chaqiruvchi tranzaksiyasida ishlaydi; 999 999 dan oshsa — 409.
     */
    String nextNumber(int year) {
        int seq = jdbc.sql("""
                INSERT INTO platform.billing_number (year, last) VALUES (:y, 1)
                ON CONFLICT (year) DO UPDATE SET last = platform.billing_number.last + 1 RETURNING last""")
                .param("y", year).query(Integer.class).single();
        if (seq > BillingMath.MAX_SEQ) {
            throw YuzplusException.conflict("billing.numberExhausted", String.valueOf(year));
        }
        return BillingMath.invoiceNumber(year, seq);
    }

    /**
     * Bekor qilish — alohida yozuv (sabab majburiy), jurnalga teskari yozuv va har taqsimotga teskari taqsimot: toʻlangan qism (toʻgʻridan-toʻgʻri
     * toʻlovdan yoki avansdan) toʻlovga qaytadi — avans boʻladi va shu tranzaksiyada boshqa ochiq hisob-fakturalarga (eng eski muddat) yoziladi.
     */
    BillingInvoice cancelInvoice(long invoiceId, String reason, Long accountId, String ip) {
        String why = blankToNull(reason);
        if (why == null) {
            throw YuzplusException.badRequest("billing.reasonRequired");
        }
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            record Inv(long companyId, String number, BigDecimal amount) {}
            Inv inv = jdbc.sql("SELECT company_id, number, amount FROM platform.billing_invoice WHERE id = :i")
                    .param("i", invoiceId).query((rs, n) -> new Inv(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3)))
                    .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            lockCompany(inv.companyId());
            boolean cancelled = jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel WHERE invoice_id = :i)")
                    .param("i", invoiceId).query(Boolean.class).single();
            if (cancelled) {
                throw YuzplusException.conflict("billing.alreadyCancelled", inv.number());
            }
            jdbc.sql("INSERT INTO platform.billing_invoice_cancel (invoice_id, reason, created_by) VALUES (:i, :r, :by)")
                    .param("i", invoiceId).param("r", why).param("by", accountId).update();
            // asl taqsimotlar (hali qaytarilmagan) — teskari yozuv bilan toʻlovga qaytadi
            BigDecimal returned = jdbc.sql("""
                    WITH r AS (
                        INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount, reverses_id, created_by)
                        SELECT a.payment_id, a.invoice_id, -a.amount, a.id, :by FROM platform.billing_allocation a
                        WHERE a.invoice_id = :i AND a.reverses_id IS NULL
                          AND NOT EXISTS (SELECT 1 FROM platform.billing_allocation b WHERE b.reverses_id = a.id)
                        ORDER BY a.id
                        RETURNING amount)
                    SELECT coalesce(-sum(amount), 0) FROM r""")
                    .param("i", invoiceId).param("by", accountId).query(BigDecimal.class).single();
            jdbc.sql("INSERT INTO platform.billing_ledger (company_id, kind, invoice_id, amount) VALUES (:c, 'INVOICE_CANCEL', :i, :a)")
                    .param("c", inv.companyId()).param("i", invoiceId).param("a", inv.amount().negate()).update();
            List<Allocation> made = allocate(inv.companyId(), null, accountId);
            admins.audit(accountId, "platform.invoiceCancel", inv.companyId(), Map.of("number", inv.number(), "amount",
                    new Money(inv.amount()).toString(), "reason", why, "returned", new Money(returned).toString(),
                    "reallocated", sum(made).toString()), ip);
        }));
        return invoice(invoiceId);
    }

    // ===== toʻlov =====

    /**
     * Qoʻlda toʻlov: jurnalga yoziladi va shu tranzaksiyada taqsimlanadi — koʻrsatilgan hisob-faktura birinchi, soʻng eng eski muddatli
     * ochiq hisob-fakturalar; ortgani — avans (keyingi hisob-fakturadan ayriladi).
     */
    BillingPayment pay(long companyId, String amountText, PaymentMethod method, LocalDate paidOn, String reference, String note, Long invoiceId,
            Long accountId, String ip) {
        Money amount = BillingMath.parseAmount(amountText).orElseThrow(() -> YuzplusException.badRequest("billing.amountInvalid"));
        if (paidOn.isAfter(today())) {
            throw YuzplusException.badRequest("billing.paidOnFuture");
        }
        String ref = blankToNull(reference);
        String cleanNote = blankToNull(note);
        long paymentId = TenantContext.callPlatform(() -> tx.execute(st -> {
            lockCompany(companyId);
            if (invoiceId != null) {
                Money left = jdbc.sql("""
                                SELECT i.amount - coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0)
                                FROM platform.billing_invoice i
                                WHERE i.id = :i AND i.company_id = :c
                                  AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)""")
                        .param("i", invoiceId).param("c", companyId).query((rs, n) -> money(rs, 1)).optional()
                        .orElseThrow(() -> YuzplusException.notFound("billing.invoiceNotFound"));
                if (!left.isPositive()) {
                    throw YuzplusException.conflict("billing.invoiceClosed");
                }
            }
            long id = jdbc.sql("""
                    INSERT INTO platform.billing_payment (company_id, amount, method, paid_on, reference, note, created_by)
                    VALUES (:c, :a, :m, :d, :r, :note, :by) RETURNING id""")
                    .param("c", companyId).param("a", amount.amount()).param("m", method.name()).param("d", paidOn)
                    .param("r", ref).param("note", cleanNote).param("by", accountId).query(Long.class).single();
            jdbc.sql("INSERT INTO platform.billing_ledger (company_id, kind, payment_id, amount) VALUES (:c, 'PAYMENT', :p, :a)")
                    .param("c", companyId).param("p", id).param("a", amount.amount().negate()).update();
            List<Allocation> made = allocate(companyId, invoiceId, accountId);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("amount", amount.toString());
            details.put("method", method.name());
            details.put("paidOn", paidOn.toString());
            details.put("allocated", sum(made).toString());
            if (ref != null) {
                details.put("reference", ref);
            }
            admins.audit(accountId, "platform.paymentManual", companyId, details, ip);
            return id;
        }));
        return payment(paymentId);
    }

    /**
     * SA3-2: toʻlovni qaytarish (qisman yoki toʻliq) — alohida yozuv, sabab majburiy; jurnalga «+». Taqsimlanmagan qism yetmasa, toʻlovning
     * taqsimotlari (eng yangisi birinchi) teskari yozuv bilan qaytariladi (hisob-faktura qayta ochiladi) va ortgani shu tranzaksiyada qayta
     * taqsimlanadi (eng eski muddat). Kompaniya qatori qulflanadi — parallel qaytarishlar toʻlovdan oshmaydi.
     *
     * <p>Tekshiruv tuzatishi: avval toʻliq toʻlangan hisob-faktura qayta ochilsa — natijada roʻyxat (UI ogohlantiradi) va kompaniyaga
     * avto-toʻxtatish imtiyozi {@code billing_suspend_not_before = bugun + 14} (eski muddatli hisob-faktura qayta ochilib, ertasi kecha
     * ogohlantirishsiz toʻxtatilmasin).
     */
    RefundOutcome refund(long paymentId, String amountText, String reason, Long accountId, String ip) {
        Money amount = BillingMath.parseAmount(amountText).orElseThrow(() -> YuzplusException.badRequest("billing.amountInvalid"));
        String why = blankToNull(reason);
        if (why == null) {
            throw YuzplusException.badRequest("billing.reasonRequired");
        }
        record Done(List<ReopenedInvoice> reopened, LocalDate notBefore) {}
        Done done = TenantContext.callPlatform(() -> tx.execute(st -> {
            long companyId = jdbc.sql("SELECT company_id FROM platform.billing_payment WHERE id = :p").param("p", paymentId)
                    .query(Long.class).optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            lockCompany(companyId);
            List<Long> paidBefore = jdbc.sql("""
                            SELECT i.id FROM platform.billing_invoice i
                            WHERE i.company_id = :c AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)
                              AND i.amount = coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0)""")
                    .param("c", companyId).query(Long.class).list();
            record State(Money amount, Money allocated, Money refunded) {}
            State s = jdbc.sql("""
                            SELECT p.amount,
                                   coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.payment_id = p.id), 0),
                                   coalesce((SELECT sum(r.amount) FROM platform.billing_refund r WHERE r.payment_id = p.id), 0)
                            FROM platform.billing_payment p WHERE p.id = :p""")
                    .param("p", paymentId).query((rs, n) -> new State(money(rs, 1), money(rs, 2), money(rs, 3))).single();
            Money available = s.amount().minus(s.refunded());
            if (amount.compareTo(available) > 0) {
                throw YuzplusException.conflict("billing.refundExceeds", available.toString());
            }
            long refundId = jdbc.sql("""
                    INSERT INTO platform.billing_refund (payment_id, company_id, amount, refunded_on, reason, created_by)
                    VALUES (:p, :c, :a, :d, :r, :by) RETURNING id""")
                    .param("p", paymentId).param("c", companyId).param("a", amount.amount()).param("d", today()).param("r", why)
                    .param("by", accountId).query(Long.class).single();
            Money free = s.amount().minus(s.allocated()).minus(s.refunded());
            Money reversed = Money.ZERO;
            if (amount.compareTo(free) > 0) {
                Money need = amount.minus(free);
                record Live(long id, long invoiceId, Money amount) {}
                List<Live> live = jdbc.sql("""
                                SELECT a.id, a.invoice_id, a.amount FROM platform.billing_allocation a
                                WHERE a.payment_id = :p AND a.reverses_id IS NULL
                                  AND NOT EXISTS (SELECT 1 FROM platform.billing_allocation b WHERE b.reverses_id = a.id)
                                ORDER BY a.id DESC""")
                        .param("p", paymentId).query((rs, n) -> new Live(rs.getLong(1), rs.getLong(2), money(rs, 3))).list();
                for (Live l : live) {
                    if (reversed.compareTo(need) >= 0) {
                        break;
                    }
                    jdbc.sql("""
                            INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount, reverses_id, refund_id, created_by)
                            VALUES (:p, :i, :a, :o, :r, :by)""")
                            .param("p", paymentId).param("i", l.invoiceId()).param("a", l.amount().amount().negate()).param("o", l.id())
                            .param("r", refundId).param("by", accountId).update();
                    reversed = reversed.plus(l.amount());
                }
            }
            jdbc.sql("INSERT INTO platform.billing_ledger (company_id, kind, payment_id, refund_id, amount) VALUES (:c, 'REFUND', :p, :r, :a)")
                    .param("c", companyId).param("p", paymentId).param("r", refundId).param("a", amount.amount()).update();
            List<Allocation> made = allocate(companyId, null, accountId);
            LocalDate today = today();
            List<ReopenedInvoice> reopened = paidBefore.isEmpty() ? List.of() : jdbc.sql("""
                            SELECT i.id, i.number, i.due_date,
                                   i.amount - coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0) AS left_amount
                            FROM platform.billing_invoice i WHERE i.id IN (:ids)
                            ORDER BY i.due_date, i.id""")
                    .param("ids", paidBefore)
                    .query((rs, n) -> {
                        LocalDate due = rs.getObject(3, LocalDate.class);
                        return new ReopenedInvoice(rs.getLong(1), rs.getString(2), due, money(rs, 4).toString(),
                                Math.max(0, ChronoUnit.DAYS.between(due, today)));
                    }).list().stream().filter(r -> Money.ofStored(r.remaining()).isPositive()).toList();
            LocalDate notBefore = null;
            if (!reopened.isEmpty()) {
                notBefore = jdbc.sql("""
                        UPDATE platform.company SET billing_suspend_not_before = greatest(billing_suspend_not_before, CAST(:d AS date))
                        WHERE id = :c RETURNING billing_suspend_not_before""")
                        .param("d", today.plusDays(BillingDebtors.SUSPEND_GRACE_DAYS)).param("c", companyId)
                        .query(LocalDate.class).single();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("paymentId", paymentId);
            details.put("amount", amount.toString());
            details.put("reason", why);
            details.put("reversed", reversed.toString());
            details.put("reallocated", sum(made).toString());
            if (!reopened.isEmpty()) {
                details.put("reopened", reopened.stream().map(ReopenedInvoice::number).toList());
                details.put("suspendNotBefore", notBefore.toString());
            }
            admins.audit(accountId, "platform.paymentRefund", companyId, details, ip);
            return new Done(reopened, notBefore);
        }));
        return new RefundOutcome(payment(paymentId), done.reopened(), done.notBefore());
    }

    /** Kompaniya qatori qulflangan holda chaqiriladi: taqsimlanmagan toʻlovlarni ochiq hisob-fakturalarga yozadi. */
    private List<Allocation> allocate(long companyId, Long preferredInvoice, Long accountId) {
        List<Open> payments = jdbc.sql("""
                        SELECT id, free FROM (
                            SELECT p.id, p.paid_on,
                                   p.amount - coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.payment_id = p.id), 0)
                                            - coalesce((SELECT sum(r.amount) FROM platform.billing_refund r WHERE r.payment_id = p.id), 0) AS free
                            FROM platform.billing_payment p WHERE p.company_id = :c) x
                        WHERE free > 0 ORDER BY paid_on, id""")
                .param("c", companyId).query((rs, n) -> new Open(rs.getLong(1), money(rs, 2))).list();
        if (payments.isEmpty()) {
            return List.of();
        }
        List<Open> invoices = jdbc.sql("""
                        SELECT i.id, i.amount - coalesce(sum(a.amount), 0) FROM platform.billing_invoice i
                        LEFT JOIN platform.billing_allocation a ON a.invoice_id = i.id
                        WHERE i.company_id = :c AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)
                        GROUP BY i.id HAVING i.amount - coalesce(sum(a.amount), 0) > 0
                        ORDER BY (i.id = :pref) DESC, i.due_date, i.id""")
                .param("c", companyId).param("pref", preferredInvoice == null ? -1L : preferredInvoice)
                .query((rs, n) -> new Open(rs.getLong(1), money(rs, 2))).list();
        List<Allocation> plan = BillingMath.plan(payments, invoices);
        for (Allocation a : plan) {
            jdbc.sql("INSERT INTO platform.billing_allocation (payment_id, invoice_id, amount, created_by) VALUES (:p, :i, :a, :by)")
                    .param("p", a.paymentId()).param("i", a.invoiceId()).param("a", a.amount().amount()).param("by", accountId).update();
        }
        return plan;
    }

    // ===== oʻqish =====

    /** Bitta suratdan (read-only {@code REPEATABLE READ}): balans, hisob-fakturalar va toʻlovlar oʻzaro mos. */
    BillingSummary summary(long companyId) {
        return TenantContext.callPlatform(() -> readTx.execute(st -> {
            boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.company WHERE id = :c AND NOT technical)").param("c", companyId)
                    .query(Boolean.class).single();
            if (!exists) {
                throw YuzplusException.notFound("error.notFound");
            }
            Money balance = jdbc.sql("SELECT coalesce(sum(amount), 0) FROM platform.billing_ledger WHERE company_id = :c")
                    .param("c", companyId).query((rs, n) -> money(rs, 1)).single();
            List<BillingInvoice> invoices = invoices("i.company_id = :k", companyId);
            List<BillingPayment> payments = payments("p.company_id = :k", companyId);
            Money debt = Money.ZERO;
            for (BillingInvoice i : invoices) {
                debt = debt.plus(Money.ofStored(i.remaining()));
            }
            Money advance = Money.ZERO;
            for (BillingPayment p : payments) {
                advance = advance.plus(Money.ofStored(p.unallocated()));
            }
            return new BillingSummary(balance.toString(), debt.toString(), advance.toString(), invoices, payments);
        }));
    }

    /** SA3-3: kompaniya nomi (roʻyxatlar uchun). */
    record BillingCompanyName(long id, String name) {}

    /** SA3-3: barcha kompaniyalar boʻyicha koʻrinish — KPI va davr ichidagi hisob-fakturalar/toʻlovlar (har biri koʻpi bilan 500). */
    record BillingOverview(LocalDate from, LocalDate to, @Schema(description = "Hisob sanasi (Toshkent)") LocalDate today,
            @Schema(description = "Davrda tushgan: toʻlovlar − qaytarilgani, soʻm") String received,
            @Schema(description = "Kutilayotgan: muddati oʻtmagan ochiq hisob-fakturalar qoldigʻi (davrdan qatʼi nazar)") String expected,
            @Schema(description = "Qarz: muddati oʻtgan ochiq hisob-fakturalar qoldigʻi (davrdan qatʼi nazar)") String debt,
            @Schema(description = "Avans: taqsimlanmagan toʻlovlar (davrdan qatʼi nazar)") String advance,
            @Schema(description = "Davr boshi shu oraliqdagi hisob-fakturalar") List<BillingInvoice> invoices,
            @Schema(description = "Toʻlov sanasi shu oraliqdagi toʻlovlar") List<BillingPayment> payments,
            List<BillingCompanyName> companies) {}

    static final int OVERVIEW_LIMIT = 500;
    /** SA3-3: Excel eksporti uchun roʻyxat chegarasi (davr ≤ 366 kun). */
    static final int EXPORT_LIMIT = 20_000;

    /** Bitta suratdan (read-only {@code REPEATABLE READ}); asosiy kompaniya kirmaydi. */
    BillingOverview overview(LocalDate from, LocalDate to) {
        return overview(from, to, OVERVIEW_LIMIT);
    }

    /** {@link #overview(LocalDate, LocalDate)} — roʻyxatlar chegarasi berilgan (eksport). */
    BillingOverview overview(LocalDate from, LocalDate to, int limit) {
        if (to.isBefore(from) || to.isAfter(from.plusDays(366))) {
            throw YuzplusException.badRequest("billing.filterRange");
        }
        long main = Tenant.DEFAULT.companyId();
        return TenantContext.callPlatform(() -> readTx.execute(st -> {
            LocalDate today = today();
            Map<String, Object> range = Map.of("from", from, "to", to, "main", main);
            List<BillingInvoice> invoices = invoices("i.company_id <> :main AND i.period_start BETWEEN CAST(:from AS date) AND CAST(:to AS date)"
                    + " AND i.id IN (SELECT id FROM platform.billing_invoice WHERE company_id <> :main"
                    + " AND period_start BETWEEN CAST(:from AS date) AND CAST(:to AS date) ORDER BY due_date DESC, id DESC LIMIT " + limit + ")",
                    range);
            List<BillingPayment> payments = payments("p.company_id <> :main AND p.paid_on BETWEEN CAST(:from AS date) AND CAST(:to AS date)"
                    + " AND p.id IN (SELECT id FROM platform.billing_payment WHERE company_id <> :main"
                    + " AND paid_on BETWEEN CAST(:from AS date) AND CAST(:to AS date) ORDER BY paid_on DESC, id DESC LIMIT " + limit + ")",
                    range);
            record Kpi(Money received, Money expected, Money debt, Money advance) {}
            Kpi k = jdbc.sql("""
                            WITH open AS (
                                SELECT i.due_date,
                                       i.amount - coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0) AS left_amount
                                FROM platform.billing_invoice i
                                WHERE i.company_id <> :main AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)),
                            pay AS (
                                SELECT p.paid_on, p.amount,
                                       coalesce((SELECT sum(r.amount) FROM platform.billing_refund r WHERE r.payment_id = p.id), 0) AS refunded,
                                       coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.payment_id = p.id), 0) AS allocated
                                FROM platform.billing_payment p WHERE p.company_id <> :main)
                            SELECT (SELECT coalesce(sum(amount - refunded), 0) FROM pay
                                    WHERE paid_on BETWEEN CAST(:from AS date) AND CAST(:to AS date)),
                                   (SELECT coalesce(sum(left_amount), 0) FROM open WHERE left_amount > 0 AND due_date >= CAST(:today AS date)),
                                   (SELECT coalesce(sum(left_amount), 0) FROM open WHERE left_amount > 0 AND due_date < CAST(:today AS date)),
                                   (SELECT coalesce(sum(amount - refunded - allocated), 0) FROM pay)""")
                    .param("main", main).param("from", from).param("to", to).param("today", today)
                    .query((rs, n) -> new Kpi(money(rs, 1), money(rs, 2), money(rs, 3), money(rs, 4))).single();
            java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
            invoices.forEach(i -> ids.add(i.companyId()));
            payments.forEach(p -> ids.add(p.companyId()));
            List<BillingCompanyName> names = ids.isEmpty() ? List.of() : jdbc.sql("SELECT id, name FROM platform.company WHERE id IN (:ids) ORDER BY name, id")
                    .param("ids", List.copyOf(ids)).query((rs, n) -> new BillingCompanyName(rs.getLong(1), rs.getString(2))).list();
            return new BillingOverview(from, to, today, k.received().toString(), k.expected().toString(), k.debt().toString(),
                    k.advance().toString(), invoices, payments, names);
        }));
    }

    BillingInvoice invoice(long id) {
        return TenantContext.callPlatform(() -> invoices("i.id = :k", id)).stream().findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    BillingPayment payment(long id) {
        return TenantContext.callPlatform(() -> payments("p.id = :k", id)).stream().findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private List<BillingInvoice> invoices(String where, long key) {
        return invoices(where, Map.of("k", key));
    }

    private List<BillingInvoice> invoices(String where, Map<String, ?> params) {
        LocalDate today = today();
        record Raw(long id, String number, long companyId, String tariff, LocalDate ps, LocalDate pe, LocalDate due, Money amount, Money paid,
                String note, Instant createdAt, String cancelReason, Instant cancelledAt) {}
        List<Raw> raw = jdbc.sql("""
                        SELECT i.id, i.number, i.company_id, t.code, i.period_start, i.period_end, i.due_date, i.amount,
                               coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0),
                               i.note, i.created_at, x.reason, x.created_at
                        FROM platform.billing_invoice i JOIN platform.tariff t ON t.id = i.tariff_id
                        LEFT JOIN platform.billing_invoice_cancel x ON x.invoice_id = i.id
                        WHERE""" + " " + where + " ORDER BY i.due_date DESC, i.id DESC")
                .params(params)
                .query((rs, n) -> new Raw(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), money(rs, 8), money(rs, 9), rs.getString(10),
                        instant(rs, 11), rs.getString(12), instant(rs, 13)))
                .list();
        if (raw.isEmpty()) {
            return List.of();
        }
        Map<Long, List<BillingLine>> lines = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT l.invoice_id, l.kind, l.qty, l.unit_price, l.amount FROM platform.billing_invoice_line l
                        WHERE l.invoice_id IN (:ids) ORDER BY l.invoice_id, l.line_no""")
                .param("ids", raw.stream().map(Raw::id).toList())
                .query((RowCallbackHandler) rs -> {
                    lines.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new BillingLine(rs.getString(2), rs.getInt(3), money(rs, 4).toString(), money(rs, 5).toString()));
                });
        return raw.stream().map(r -> {
            boolean cancelled = r.cancelledAt() != null;
            Money remaining = cancelled ? Money.ZERO : r.amount().minus(r.paid());
            return new BillingInvoice(r.id(), r.number(), r.companyId(), r.tariff(), r.ps(), r.pe(), r.due(), r.amount().toString(),
                    r.paid().toString(), remaining.toString(), BillingMath.status(r.amount(), r.paid(), cancelled, r.due(), today).name(),
                    r.note(), r.createdAt(), r.cancelReason(), r.cancelledAt(), lines.getOrDefault(r.id(), List.of()));
        }).toList();
    }

    private List<BillingPayment> payments(String where, long key) {
        return payments(where, Map.of("k", key));
    }

    private List<BillingPayment> payments(String where, Map<String, ?> params) {
        record Raw(long id, long companyId, Money amount, String method, String source, LocalDate paidOn, String reference, String note,
                String createdBy, Instant createdAt) {}
        List<Raw> raw = jdbc.sql("""
                        SELECT p.id, p.company_id, p.amount, p.method, p.source, p.paid_on, p.reference, p.note, acc.login, p.created_at
                        FROM platform.billing_payment p LEFT JOIN platform.account acc ON acc.id = p.created_by
                        WHERE""" + " " + where + " ORDER BY p.paid_on DESC, p.id DESC")
                .params(params)
                .query((rs, n) -> new Raw(rs.getLong(1), rs.getLong(2), money(rs, 3), rs.getString(4), rs.getString(5),
                        rs.getObject(6, LocalDate.class), rs.getString(7), rs.getString(8), rs.getString(9), instant(rs, 10)))
                .list();
        if (raw.isEmpty()) {
            return List.of();
        }
        Map<Long, List<BillingRefund>> refunds = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT r.payment_id, r.id, r.amount, r.refunded_on, r.reason, acc.login, r.created_at FROM platform.billing_refund r
                        LEFT JOIN platform.account acc ON acc.id = r.created_by
                        WHERE r.payment_id IN (:ids) ORDER BY r.payment_id, r.id""")
                .param("ids", raw.stream().map(Raw::id).toList())
                .query((RowCallbackHandler) rs -> {
                    refunds.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new BillingRefund(rs.getLong(2), money(rs, 3).toString(), rs.getObject(4, LocalDate.class), rs.getString(5),
                                    rs.getString(6), instant(rs, 7)));
                });
        Map<Long, List<BillingAllocation>> allocations = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT a.payment_id, a.invoice_id, i.number, a.amount FROM platform.billing_allocation a
                        JOIN platform.billing_invoice i ON i.id = a.invoice_id
                        WHERE a.payment_id IN (:ids) ORDER BY a.payment_id, a.id""")
                .param("ids", raw.stream().map(Raw::id).toList())
                .query((RowCallbackHandler) rs -> {
                    allocations.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                            .add(new BillingAllocation(rs.getLong(2), rs.getString(3), money(rs, 4).toString()));
                });
        return raw.stream().map(r -> {
            List<BillingAllocation> list = allocations.getOrDefault(r.id(), List.of());
            Money allocated = Money.ZERO;
            for (BillingAllocation a : list) {
                allocated = allocated.plus(Money.ofStored(a.amount()));
            }
            List<BillingRefund> back = refunds.getOrDefault(r.id(), List.of());
            Money refunded = Money.ZERO;
            for (BillingRefund x : back) {
                refunded = refunded.plus(Money.ofStored(x.amount()));
            }
            return new BillingPayment(r.id(), r.companyId(), r.amount().toString(), allocated.toString(),
                    r.amount().minus(allocated).minus(refunded).toString(), refunded.toString(),
                    r.method(), r.source(), r.paidOn(), r.reference(), r.note(), r.createdBy(), r.createdAt(), list, back);
        }).toList();
    }

    // ===== yordamchilar =====

    private void lockCompany(long companyId) {
        jdbc.sql("SELECT id FROM platform.company WHERE id = :c AND NOT technical FOR NO KEY UPDATE").param("c", companyId).query(Long.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Faol filiallar — kompaniya «xona»sidan (tranzaksiyadan oldin, alohida ulanishda). */
    private long activeBranches(long companyId) {
        String schema = TenantContext.callPlatform(() -> jdbc.sql("SELECT schema_name FROM platform.company WHERE id = :c AND NOT technical")
                .param("c", companyId).query(String.class).optional().orElseThrow(() -> YuzplusException.notFound("error.notFound")));
        return TenantContext.callAs(new Tenant(companyId, schema), () -> jdbc.sql("SELECT count(*) FROM branch WHERE active")
                .query(Long.class).single());
    }

    private static Money sum(List<Allocation> list) {
        Money s = Money.ZERO;
        for (Allocation a : list) {
            s = s.plus(a.amount());
        }
        return s;
    }

    private static Money money(ResultSet rs, int col) throws SQLException {
        return new Money(rs.getBigDecimal(col));
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        var ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
