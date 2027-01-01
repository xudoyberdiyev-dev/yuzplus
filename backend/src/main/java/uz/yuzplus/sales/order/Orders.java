package uz.yuzplus.sales.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uz.yuzplus.finance.PartyLedger.CreditState;
import uz.yuzplus.finance.PartyLedger.Side;
import uz.yuzplus.finance.PartyLedger;
import uz.yuzplus.inventory.StockAvailability.Available;
import uz.yuzplus.inventory.StockAvailability;
import uz.yuzplus.inventory.StockLedger;
import uz.yuzplus.inventory.StockReservations.Allocation;
import uz.yuzplus.inventory.StockReservations;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.pricing.PriceBook.Quote;
import uz.yuzplus.pricing.PriceBook;
import uz.yuzplus.sales.order.OrderModels.ApprovalLevel;
import uz.yuzplus.sales.order.OrderModels.CreditFlag;
import uz.yuzplus.sales.order.OrderModels.CustomerCredit;
import uz.yuzplus.sales.order.OrderModels.DeliveryType;
import uz.yuzplus.sales.order.OrderModels.FilterOption;
import uz.yuzplus.sales.order.OrderModels.IssueLevel;
import uz.yuzplus.sales.order.OrderModels.OrderDetail;
import uz.yuzplus.sales.order.OrderModels.OrderFacets;
import uz.yuzplus.sales.order.OrderModels.OrderIssue;
import uz.yuzplus.sales.order.OrderModels.OrderLine;
import uz.yuzplus.sales.order.OrderModels.OrderLineRequest;
import uz.yuzplus.sales.order.OrderModels.OrderPage;
import uz.yuzplus.sales.order.OrderModels.OrderRequest;
import uz.yuzplus.sales.order.OrderModels.OrderStatus;
import uz.yuzplus.sales.order.OrderModels.OrderSummary;
import uz.yuzplus.sales.order.OrderModels.PaymentType;
import uz.yuzplus.sales.order.OrderModels.PreviousOrder;
import uz.yuzplus.sales.order.OrderModels.StatusCount;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.money.QtyScales;
import uz.yuzplus.shared.numbering.DocumentPrefix;
import uz.yuzplus.shared.numbering.DocumentSequenceService;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.text.SearchText;
import uz.yuzplus.shared.text.Texts;

/**
 * BY — buyurtma (SPEC 5.2, 5.3, 6). Qoralama → (Tasdiqlashda) → Navbatda. Yuborishda barcha qoidalar bir joyda tekshiriladi
 * ({@link #evaluate}): xato — yuborilmaydi; tasdiq sababi — Filial rahbari yoki Direktor tasdig'iga. Narx yuborishda
 * hisoblanadi va muzlatiladi (mijoz narx turi → bazaviy). Kredit nazorati bloklamaydi — tasdiqqa yuboradi.
 */
@Service
class Orders {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final String DOC_TYPE = "BY";
    /** E7: operator o'zi beradigan chegirma chegarasi, %; undan katta — Filial rahbari tasdig'i. */
    static final BigDecimal DISCOUNT_SELF_PCT = BigDecimal.valueOf(5);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** Chegirmali narx: narx × (100 − %) / 100, HALF_UP (2 xona). */
    static Money discounted(Money list, BigDecimal pct) {
        if (pct == null || pct.signum() == 0) {
            return list;
        }
        return new Money(list.amount().multiply(HUNDRED.subtract(pct)).divide(HUNDRED, 2, RoundingMode.HALF_UP));
    }

    private static BigDecimal pct(BigDecimal p) {
        return p == null ? BigDecimal.ZERO : p.stripTrailingZeros().signum() == 0 ? BigDecimal.ZERO : p;
    }
    static final Set<OrderStatus> CANCEL_BY_WAREHOUSE = Set.of(OrderStatus.QUEUED, OrderStatus.PICKING, OrderStatus.MARKING,
            OrderStatus.CHECKING, OrderStatus.DOCUMENTING, OrderStatus.LOADING);

    private final JdbcClient jdbc;
    private final PriceBook prices;
    private final StockAvailability availability;
    private final PartyLedger parties;
    private final AuditLog audit;
    private final DocumentSequenceService numbers;
    private final Clock clock;
    private final SystemSettings settings;
    private final StockReservations reservations;
    private final StockLedger stock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final Notifications notifications;
    private final Texts texts;
    private final uz.yuzplus.shared.security.ClientZoneScope zoneScope;
    private final OrderQueue orderQueue;
    private final QtyScales qtyScales;

    private final org.springframework.beans.factory.ObjectProvider<uz.yuzplus.shared.telegram.TelegramNotifier> telegram;

    /** MK1: bekor qilinganda reyestrdagi kodlar omborga qaytadi. */
    private final uz.yuzplus.inventory.MarkingCodes markingCodes;

    /** TK-9: partiya tannarxi (faqat server ichida) va «Yangi imkoniyatlar» kaliti. */
    private final uz.yuzplus.inventory.BatchCosts batchCosts;
    private final uz.yuzplus.shared.feature.Features features;

    Orders(JdbcClient jdbc, PriceBook prices, StockAvailability availability, PartyLedger parties, AuditLog audit,
            DocumentSequenceService numbers, Clock clock, StockReservations reservations, StockLedger stock,
            org.springframework.context.ApplicationEventPublisher events, Notifications notifications, Texts texts,
            SystemSettings settings, uz.yuzplus.shared.security.ClientZoneScope zoneScope, OrderQueue orderQueue,
            org.springframework.beans.factory.ObjectProvider<uz.yuzplus.shared.telegram.TelegramNotifier> telegram, QtyScales qtyScales,
            uz.yuzplus.inventory.MarkingCodes markingCodes, uz.yuzplus.inventory.BatchCosts batchCosts,
            uz.yuzplus.shared.feature.Features features) {
        this.markingCodes = markingCodes;
        this.batchCosts = batchCosts;
        this.features = features;
        this.telegram = telegram;
        this.qtyScales = qtyScales;
        this.orderQueue = orderQueue;
        this.zoneScope = zoneScope;
        this.settings = settings;
        this.texts = texts;
        this.events = events;
        this.notifications = notifications;
        this.reservations = reservations;
        this.stock = stock;
        this.jdbc = jdbc;
        this.prices = prices;
        this.availability = availability;
        this.parties = parties;
        this.audit = audit;
        this.numbers = numbers;
        this.clock = clock;
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    // ===== Tekshiruv =====

    record Customer(long id, String name, String tin, boolean customer, boolean active, boolean blocked, String address) {}

    record Terms(BigDecimal creditLimit, Integer paymentDays, Long priceTypeId, String priceType, Integer minShelfLifeDays,
            BigDecimal discountPct) {}

    record Product(long id, String code, String name, String manufacturer, boolean active, boolean controlled, boolean marked,
            Integer minQty, Integer maxQty, BigDecimal vatRate) {}

    /** Baholash natijasi: qator narxlari, jami, muammolar va tasdiq darajasi. */
    record Evaluation(Map<Long, Quote> quotes, Map<Long, Available> available, Map<Long, Product> products, Money total,
            List<OrderIssue> issues, ApprovalLevel level, CustomerCredit credit, Money gross, Map<Long, BigDecimal> discounts,
            QtyScales.Scales scales, boolean belowCost, ApprovalLevel levelOther) {

        /** Qator chegirmasi, % (mahsulot bo'yicha). */
        BigDecimal discount(long productId) {
            return discounts.getOrDefault(productId, BigDecimal.ZERO);
        }

        boolean hasErrors() {
            return issues.stream().anyMatch(i -> i.level() == IssueLevel.ERROR);
        }

        List<String> approvalReasons() {
            return issues.stream().filter(i -> i.level() == IssueLevel.APPROVAL).map(OrderIssue::message).toList();
        }
    }

    /** Muammo matni — {@code issue.<kod>} kaliti (messages.properties) va o'rinbosarlar (T12-audit №20). */
    private OrderIssue issue(IssueLevel level, String code, Integer lineNo, Object... args) {
        return new OrderIssue(level, code, texts.get("issue." + code, args), lineNo);
    }

    /** Tasdiqlovchi nomi: «Filial rahbari» / «Direktor». */
    private String approver(ApprovalLevel level) {
        return texts.get("approvalLevel." + level.name());
    }

    private Customer customer(long id) {
        return jdbc.sql("SELECT id, name, tin, is_customer AS customer, active, blocked, address FROM counterparty WHERE id = :id")
                .param("id", id)
                .query(Customer.class)
                .optional()
                .orElseThrow(() -> YuzplusException.badRequest("order.customerUnknown"));
    }

    private Terms terms(long customerId, long branchId) {
        return jdbc.sql("""
                SELECT t.credit_limit, t.payment_days, t.price_type_id, pt.name AS price_type, t.min_shelf_life_days, t.discount_pct
                FROM counterparty_branch_terms t LEFT JOIN price_type pt ON pt.id = t.price_type_id
                WHERE t.counterparty_id = :c AND t.branch_id = :b""")
                .param("c", customerId)
                .param("b", branchId)
                .query(Terms.class)
                .optional()
                .orElse(new Terms(null, null, null, null, null, null));
    }

    private Map<Long, Product> products(List<Long> ids) {
        Map<Long, Product> m = new HashMap<>();
        if (ids.isEmpty()) {
            return m;
        }
        jdbc.sql("""
                SELECT p.id, p.code, p.name, mf.name AS manufacturer, p.active, p.controlled, p.marked, p.min_qty, p.max_qty, p.vat_rate
                FROM product p LEFT JOIN manufacturer mf ON mf.id = p.manufacturer_id WHERE p.id IN (:ids)""")
                .param("ids", ids)
                .query(Product.class)
                .list()
                .forEach(p -> m.put(p.id(), p));
        return m;
    }

    /** Nazoratdagi preparatlar litsenziyasi: null — litsenziya yozuvi yo'q; true/false — amal qiladimi. */
    private Boolean controlledLicense(long customerId, LocalDate today) {
        record Lic(boolean controlledAllowed, Date validUntil) {}
        List<Lic> l = jdbc.sql("SELECT controlled_allowed, valid_until FROM counterparty_license WHERE counterparty_id = :c")
                .param("c", customerId)
                .query(Lic.class)
                .list();
        if (l.isEmpty()) {
            return null;
        }
        return l.stream().anyMatch(x -> x.controlledAllowed() && (x.validUntil() == null || !x.validUntil().toLocalDate().isBefore(today)));
    }

    private boolean anyLicenseValid(long customerId, LocalDate today) {
        return jdbc.sql("""
                SELECT NOT EXISTS (SELECT 1 FROM counterparty_license WHERE counterparty_id = :c)
                    OR EXISTS (SELECT 1 FROM counterparty_license WHERE counterparty_id = :c AND (valid_until IS NULL OR valid_until >= :t))""")
                .param("c", customerId)
                .param("t", Date.valueOf(today))
                .query(Boolean.class)
                .single();
    }

    /**
     * Barcha qoidalar (SPEC 5.3, 6): mijoz holati va litsenziyasi, narx, qoldiq (sotuvga ochiq, muddati va minimal yaroqlilik),
     * min/max, kredit limiti va muddati o'tgan qarz.
     */
    Evaluation evaluate(long branchId, long warehouseId, long customerId, List<OrderLineRequest> lines) {
        return evaluate(null, branchId, warehouseId, customerId, lines, true);
    }

    Evaluation evaluate(Long orderId, long branchId, long warehouseId, long customerId, List<OrderLineRequest> lines) {
        return evaluate(orderId, branchId, warehouseId, customerId, lines, true);
    }

    Evaluation evaluate(long branchId, long warehouseId, long customerId, List<OrderLineRequest> lines, boolean checkCost) {
        return evaluate(null, branchId, warehouseId, customerId, lines, checkCost);
    }

    /**
     * {@code checkCost} — TK-9 tannarxdan past tekshiruvi. Koʻrish javoblarida (qoralama detali, maslahat) {@code prices.cost} ruxsati
     * yoʻq xodimga oʻchiriladi — chegirmani oʻzgartirib tannarxni qidirib topa olmasin; yuborish va tasdiqda doim yoqiq.
     */
    Evaluation evaluate(Long orderId, long branchId, long warehouseId, long customerId, List<OrderLineRequest> lines, boolean checkCost) {
        return evaluate(orderId, branchId, warehouseId, customerId, lines, checkCost, true);
    }

    /**
     * {@code countPending} — kredit limitida boshqa «Tasdiqlashda» buyurtmalar hisobga olinadimi. Yuborishda — ha (ehtiyotkor: yangi
     * buyurtma tasdiq kutayotganlar bilan birga limitdan oshsa, tasdiqqa ketadi). Tasdiqlashda (va tasdiq kutayotgan buyurtma
     * detalida) — yoʻq: tasdiq kutayotgan ikki buyurtma bir-birini oshirmasin; har biri tasdiqlanganda (qulf ostida, ketma-ket)
     * allaqachon tasdiqlangan/navbatdagilar bilan tekshiriladi, shuning uchun limitdan bexabar oʻtib ketish yoʻq.
     */
    Evaluation evaluate(Long orderId, long branchId, long warehouseId, long customerId, List<OrderLineRequest> lines, boolean checkCost,
            boolean countPending) {
        LocalDate today = today();
        List<OrderIssue> issues = new ArrayList<>();
        Customer c = customer(customerId);
        Terms t = terms(customerId, branchId);
        if (!c.customer() || !c.active()) {
            issues.add(issue(IssueLevel.ERROR, "order.customerInactive", null));
        }
        if (c.blocked()) {
            issues.add(issue(IssueLevel.ERROR, "order.customerBlocked", null));
        }
        if (!anyLicenseValid(customerId, today)) {
            issues.add(issue(IssueLevel.ERROR, "order.licenseExpired", null));
        }
        if (lines.isEmpty()) {
            issues.add(issue(IssueLevel.ERROR, "order.noLines", null));
        }
        List<Long> ids = lines.stream().map(OrderLineRequest::productId).distinct().toList();
        Map<Long, Product> products = products(ids);
        QtyScales.Scales scales = qtyScales.of(ids);
        LocalDate minExpiry = today.plusDays(t.minShelfLifeDays() == null ? 0 : t.minShelfLifeDays());
        Map<Long, List<PriceBook.BatchShare>> shares = batchShares(warehouseId, minExpiry, lines);
        Map<Long, Quote> quotes = prices.quotes(branchId, t.priceTypeId(), shares, today);
        Map<Long, Available> available = availability.available(warehouseId, ids, minExpiry);
        // TK-9: tannarxdan past sotuv — faqat «Yangi imkoniyatlar» yoqilganda (oʻchiq — hozirgidek)
        Set<Long> belowCostProducts = checkCost && features.isOn(uz.yuzplus.shared.feature.Feature.NEW_FEATURES)
                ? belowCostProducts(branchId, t.priceTypeId(), shares, lines, t.discountPct(), today) : Set.of();
        boolean belowCost = false;
        Boolean license = controlledLicense(customerId, today);
        Money total = Money.ZERO;
        Money gross = Money.ZERO;
        Map<Long, BigDecimal> discounts = new HashMap<>();
        ApprovalLevel level = null;
        Set<Long> seen = new HashSet<>();
        int no = 0;
        for (OrderLineRequest l : lines) {
            no++;
            Product p = products.get(l.productId());
            if (p == null || !p.active()) {
                issues.add(issue(IssueLevel.ERROR, "order.productInactive", no, no));
                continue;
            }
            if (!seen.add(p.id())) {
                issues.add(issue(IssueLevel.ERROR, "order.duplicateLine", no, no, p.name()));
            }
            BigDecimal d = pct(l.discountPct() != null ? l.discountPct() : t.discountPct());
            discounts.put(p.id(), d);
            if (d.compareTo(DISCOUNT_SELF_PCT) > 0) {
                issues.add(issue(IssueLevel.APPROVAL, "order.discountOver", no, p.name(), d.stripTrailingZeros().toPlainString(),
                        DISCOUNT_SELF_PCT.toPlainString(), approver(ApprovalLevel.BRANCH)));
                level = max(level, ApprovalLevel.BRANCH);
            }
            Quote q = quotes.get(p.id());
            if (q == null) {
                issues.add(issue(IssueLevel.ERROR, "order.noPrice", no, no, p.name()));
            } else {
                gross = gross.plus(scales.amount(q.price(), p.id(), l.qty()));
                total = total.plus(scales.amount(discounted(q.price(), d), p.id(), l.qty()));
            }
            int have = Optional.ofNullable(available.get(p.id())).map(Available::qty).orElse(0);
            if (l.qty() > have) {
                issues.add(issue(IssueLevel.ERROR, "order.insufficient", no, no, p.name(), have, l.qty()));
            }
            if (p.minQty() != null && l.qty() < p.minQty()) {
                issues.add(issue(IssueLevel.ERROR, "order.belowMin", no, no, p.name(), p.minQty()));
            }
            if (p.maxQty() != null && l.qty() > p.maxQty()) {
                issues.add(issue(IssueLevel.APPROVAL, "order.aboveMax", no, p.name(), l.qty(), p.maxQty(), approver(ApprovalLevel.BRANCH)));
                level = max(level, ApprovalLevel.BRANCH);
            }
            if (p.controlled() && !Boolean.TRUE.equals(license)) {
                issues.add(issue(IssueLevel.ERROR, "order.controlledLicense", no, no, p.name()));
            }
            if (q != null && belowCostProducts.contains(p.id())) {
                // Tannarx qiymati matnga qoʻyilmaydi (ruxsatsizga koʻrinmaydi) — faqat «Direktor tasdigʻi kerak»
                issues.add(issue(IssueLevel.APPROVAL, "order.belowCost", no, no, p.name(), approver(ApprovalLevel.DIRECTOR)));
                belowCost = true;
            }
        }
        // Kredit nazorati (SPEC 6): bloklamaydi, tasdiqqa yuboradi.
        CreditState cs = parties.creditState(branchId, customerId, Side.CUSTOMER, today);
        Money limitLeft = null;
        if (t.creditLimit() != null) {
            Money limit = new Money(t.creditLimit());
            // Qarz jurnalga jo'natishda yoziladi — hali sotuvga aylanmagan ochiq buyurtmalar (shu buyurtmadan tashqari) ham limitga kiradi
            Money used = cs.debt().plus(openOrdersTotal(orderId, branchId, customerId, countPending));
            // «Qolgan limit» — server qoidasi bilan bir xil: oshgan summa = joriy buyurtma − qolgan limit (shuning uchun manfiy ham bo'ladi)
            limitLeft = limit.minus(used);
            Money exposure = used.plus(total);
            if (exposure.compareTo(limit) > 0 && !total.isZero()) {
                Money over = exposure.minus(limit);
                boolean small = !limit.isZero()
                        && over.amount().multiply(BigDecimal.valueOf(100)).divide(limit.amount(), 2, RoundingMode.HALF_UP).compareTo(settings.value(SettingKey.limitBranchPct)) <= 0;
                ApprovalLevel need = small ? ApprovalLevel.BRANCH : ApprovalLevel.DIRECTOR;
                issues.add(issue(IssueLevel.APPROVAL, "order.overLimit", null, over.format(), approver(need)));
                level = max(level, need);
            }
        }
        if (cs.overdueDays() > 0) {
            ApprovalLevel need = cs.overdueDays() > settings.intValue(SettingKey.overdueDirDays) ? ApprovalLevel.DIRECTOR : ApprovalLevel.BRANCH;
            issues.add(issue(IssueLevel.APPROVAL, "order.overdue", null, cs.overdue().format(), cs.overdueDays(), approver(need)));
            level = max(level, need);
        }
        ApprovalLevel levelOther = level;
        if (belowCost) {
            level = ApprovalLevel.DIRECTOR;
        }
        CustomerCredit credit = new CustomerCredit(t.priceType(), cs.debt().toString(), cs.overdue().toString(), cs.overdueDays(),
                t.creditLimit() == null ? null : new Money(t.creditLimit()).toString(), limitLeft == null ? null : limitLeft.toString(),
                t.paymentDays(), t.minShelfLifeDays(), c.blocked(), license);
        return new Evaluation(quotes, available, products, total, issues, level, credit, gross, discounts, scales, belowCost, levelOther);
    }

    /** Ochiq statuslar: yuborilgan, lekin hali sotuv (qarz) yozilmagan. «Tasdiqlashda» ham kiradi ({@code countPending} bilan boshqariladi). */
    static final String OPEN_STATUSES = "'PENDING_APPROVAL', 'QUEUED', 'PICKING', 'MARKING', 'CHECKING', 'DOCUMENTING', 'LOADING'";

    /** Shu filial va mijozning boshqa ochiq (sotuvga aylanmagan) buyurtmalari summasi; {@code countPending=false} — «Tasdiqlashda»siz. */
    private Money openOrdersTotal(Long orderId, long branchId, long customerId, boolean countPending) {
        java.math.BigDecimal sum = jdbc.sql("""
                SELECT coalesce(sum(o.total), 0) FROM sales_order o
                WHERE o.branch_id = :b AND o.customer_id = :c AND o.status IN (""" + OPEN_STATUSES + """
                ) AND (CAST(:o AS BIGINT) IS NULL OR o.id <> :o)
                  AND (CAST(:p AS BOOLEAN) OR o.status <> 'PENDING_APPROVAL')
                  AND NOT EXISTS (SELECT 1 FROM sale s WHERE s.order_id = o.id AND s.status = 'POSTED')""")
                .param("b", branchId)
                .param("c", customerId)
                .param("o", orderId)
                .param("p", countPending)
                .query(java.math.BigDecimal.class)
                .single();
        return new Money(sum);
    }

    /** Bir mijozning limit tekshiruvi ketma-ket (filial, mijoz) — parallel yuborishda ikkalasi limitdan o'tib ketmasin. */
    private void lockCredit(long branchId, long customerId) {
        lockCredit(jdbc, branchId, customerId);
    }

    /** Tartib: avval buyurtma qatori (FOR UPDATE), keyin shu qulf — jo'natish (sotuv) ham shu tartibda oladi. */
    static void lockCredit(JdbcClient jdbc, long branchId, long customerId) {
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended('order-credit:' || :b || ':' || :c, 0) # yuzplus_lock_salt())) x")
                .param("b", branchId)
                .param("c", customerId)
                .query((rs, n) -> 1)
                .list();
    }

    /**
     * TK-9 (egasi 23.12.2026): sotuv narxi (chegirmadan keyin, QQS bilan) FEFO rejasidagi partiyaning tannarxidan (kirim narxi, QQS bilan —
     * mahsulotning bir xil QQS stavkasida, ya'ni ikkalasi bir xil asosda) past boʻlgan mahsulotlar. Bonus partiya (tannarx 0) tekshirilmaydi;
     * muddati yaqin partiyaga istisno yoʻq. Direktor shu narxni NO hujjatida oldindan tasdiqlagan boʻlsa (va qoʻshimcha chegirma
     * berilmagan boʻlsa) — qayta soʻralmaydi.
     */
    private Set<Long> belowCostProducts(long branchId, Long priceTypeId, Map<Long, List<PriceBook.BatchShare>> shares,
            List<OrderLineRequest> lines, BigDecimal standardDiscount, LocalDate today) {
        Map<Long, List<PriceBook.BatchPart>> parts = prices.batchParts(branchId, priceTypeId, shares, today);
        Map<Long, uz.yuzplus.inventory.BatchCosts.BatchCost> costs = batchCosts.costs(parts.values().stream().flatMap(List::stream)
                .map(PriceBook.BatchPart::batchId).filter(java.util.Objects::nonNull).distinct().toList());
        Map<Long, BigDecimal> discount = lineDiscounts(lines, standardDiscount);
        Set<Long> out = new HashSet<>();
        parts.forEach((productId, list) -> {
            BigDecimal d = discount.getOrDefault(productId, BigDecimal.ZERO);
            for (PriceBook.BatchPart part : list) {
                uz.yuzplus.inventory.BatchCosts.BatchCost c = part.batchId() == null ? null : costs.get(part.batchId());
                if (c == null || c.bonus() || part.qty() <= 0) {
                    continue;
                }
                // Oldindan tasdiq — faqat qoʻshimcha chegirmasiz va partiya tannarxi tasdiqdagi chegaradan oshmasa
                boolean preApproved = part.approvedCost() != null && d.signum() == 0 && c.cost().compareTo(part.approvedCost()) <= 0;
                if (discounted(part.price(), d).compareTo(c.cost()) < 0 && !preApproved) {
                    out.add(productId);
                    return;
                }
            }
        });
        return out;
    }

    /** TK-9: joriy xodim tannarxni koʻra oladimi ({@code prices.cost}). */
    private static boolean costVisible() {
        return uz.yuzplus.shared.security.Authorities.has("prices.cost");
    }

    /** TK-9: mahsulot boʻyicha chegirma — bir mahsulot bir necha qatorda boʻlsa, eng kattasi (eng past narx) tekshiriladi. */
    static Map<Long, BigDecimal> lineDiscounts(List<OrderLineRequest> lines, BigDecimal standardDiscount) {
        Map<Long, BigDecimal> discount = new HashMap<>();
        for (OrderLineRequest l : lines) {
            discount.merge(l.productId(), pct(l.discountPct() != null ? l.discountPct() : standardDiscount), BigDecimal::max);
        }
        return discount;
    }

    /** TK-9: tannarxni koʻrmaydigan xodim — bir mahsulotga bir kunda nechta turli (standartdan farqli) chegirma bilan yubora oladi. */
    static final int BELOW_COST_VALUES_PER_DAY = 5;

    /** Bir xodimning tannarxdan past chegirma sinovlari navbati; kalit kompaniya sxemasi bilan (V162) — boshqa kompaniya kutmaydi. */
    static final String BELOW_COST_LOCK_KEY = "hashtextextended('below_cost_probe:' || :e, 0) # yuzplus_lock_salt()";

    /**
     * TK-9: yuborishdan OLDIN (natija hisoblanmasdan) — {@code prices.cost} ruxsatisiz xodim uchun standartdan farqli chegirma
     * qiymatlari xodim va mahsulot boʻyicha kunlik roʻyxatga yoziladi. Yangi qiymat chegaradan oshsa — natijadan qatʼi nazar rad etiladi.
     * Standart chegirma va bugun ishlatilgan qiymat cheklanmaydi. Alohida tranzaksiya: yuborish rad etilsa ham yozuv qoladi.
     */
    @Transactional
    void belowCostGate(Actor actor, long id) {
        if (costVisible() || !features.isOn(uz.yuzplus.shared.feature.Feature.NEW_FEATURES)) {
            return;
        }
        Optional<Head> head = jdbc.sql("SELECT id, number, branch_id, warehouse_id, customer_id, status, created_by FROM sales_order WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("warehouse_id"),
                        rs.getLong("customer_id"), OrderStatus.valueOf(rs.getString("status")), rs.getLong("created_by")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()) && h.status() == OrderStatus.DRAFT);
        if (head.isEmpty()) {
            return; // holat/ruxsat xatosini yuborishning oʻzi beradi
        }
        Head h = head.get();
        BigDecimal standard = pct(terms(h.customerId(), h.branchId()).discountPct()).setScale(2, RoundingMode.HALF_UP);
        Map<Long, BigDecimal> custom = new java.util.TreeMap<>();
        for (LineRow r : lineRows(id)) {
            if (r.discountPct() != null) {
                BigDecimal d = pct(r.discountPct()).setScale(2, RoundingMode.HALF_UP);
                if (d.compareTo(standard) != 0) {
                    custom.merge(r.productId(), d, BigDecimal::max);
                }
            }
        }
        if (custom.isEmpty()) {
            return;
        }
        // Bir xodimning parallel soʻrovlari ketma-ket
        jdbc.sql("SELECT pg_advisory_xact_lock(" + BELOW_COST_LOCK_KEY + ")")
                .param("e", actor.employeeId())
                .query((rs, n) -> 1)
                .list();
        LocalDate day = today();
        for (Map.Entry<Long, BigDecimal> e : custom.entrySet()) {
            List<BigDecimal> used = jdbc.sql("""
                    SELECT discount_pct FROM below_cost_probe WHERE employee_id = :e AND product_id = :p AND day = :d""")
                    .param("e", actor.employeeId())
                    .param("p", e.getKey())
                    .param("d", java.sql.Date.valueOf(day))
                    .query(BigDecimal.class)
                    .list();
            if (used.stream().noneMatch(u -> u.compareTo(e.getValue()) == 0) && used.size() >= BELOW_COST_VALUES_PER_DAY) {
                throw new YuzplusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "order.belowCostTooMany");
            }
        }
        for (Map.Entry<Long, BigDecimal> e : custom.entrySet()) {
            jdbc.sql("""
                    INSERT INTO below_cost_probe (employee_id, product_id, day, discount_pct, branch_id) VALUES (:e, :p, :d, :v, :b)
                    ON CONFLICT DO NOTHING""")
                    .param("e", actor.employeeId())
                    .param("p", e.getKey())
                    .param("d", java.sql.Date.valueOf(day))
                    .param("v", e.getValue())
                    .param("b", h.branchId())
                    .update();
        }
    }

    private static ApprovalLevel max(ApprovalLevel a, ApprovalLevel b) {
        if (a == null) {
            return b;
        }
        return a == ApprovalLevel.DIRECTOR || b == ApprovalLevel.DIRECTOR ? ApprovalLevel.DIRECTOR : ApprovalLevel.BRANCH;
    }

    // ===== O'qish =====

    /** Ro'yxat filtrlari: mijoz, kiritgan xodim, sotuv/qaytarish davri (hisobotdan o'tish), buyurtma sanasi (SPEC 120). */
    record OrderFilter(List<Long> customerIds, List<Long> operatorIds, LocalDate soldFrom, LocalDate soldTo, LocalDate orderFrom,
            LocalDate orderTo, List<OrderStatus> statuses, List<DeliveryType> deliveryTypes, List<PaymentType> paymentTypes,
            List<Long> regionIds, List<Long> salesZoneIds, boolean overdue) {
        OrderFilter {
            salesZoneIds = salesZoneIds == null ? List.of() : List.copyOf(salesZoneIds);
            customerIds = customerIds == null ? List.of() : List.copyOf(customerIds);
            operatorIds = operatorIds == null ? List.of() : List.copyOf(operatorIds);
            statuses = statuses == null ? List.of() : List.copyOf(statuses);
            deliveryTypes = deliveryTypes == null ? List.of() : List.copyOf(deliveryTypes);
            paymentTypes = paymentTypes == null ? List.of() : List.copyOf(paymentTypes);
            regionIds = regionIds == null ? List.of() : List.copyOf(regionIds);
        }
    }

    /** Buyurtma tarixi — audit jurnalidan (eng eskisi birinchi). Kirish huquqi — {@code find} bilan tekshiriladi. */
    @Transactional(readOnly = true)
    List<OrderModels.OrderHistoryEvent> history(long id) {
        return jdbc.sql("""
                SELECT a.occurred_at, e.full_name AS employee, a.action, a.reason
                FROM audit_log a LEFT JOIN employee e ON e.id = a.employee_id
                WHERE a.entity_type = 'sales_order' AND a.entity_id = :id
                ORDER BY a.occurred_at, a.id""")
                .param("id", String.valueOf(id))
                .query((rs, n) -> new OrderModels.OrderHistoryEvent(rs.getTimestamp("occurred_at").toInstant(), rs.getString("employee"),
                        rs.getString("action"), rs.getString("reason")))
                .list();
    }

    @Transactional(readOnly = true)
    OrderPage list(Actor actor, Long branchId, OrderStatus status, OrderFilter filter, String q, boolean mine, int page, int size) {
        return list(actor, branchId, status, filter, q, mine, OrderSort.CREATED, true, page, size);
    }

    @Transactional(readOnly = true)
    OrderPage list(Actor actor, Long branchId, OrderStatus status, OrderFilter filter, String q, boolean mine, OrderSort sort, boolean desc,
            int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE true");
        Map<String, Object> params = new HashMap<>();
        if (!actor.allBranches()) {
            where.append(" AND o.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            where.append(" AND o.branch_id = :b");
            params.put("b", branchId);
        }
        // V1T-2(a): operator (clients.zoneOnly) — faqat oʻz zonasi mijozlari buyurtmalari va oʻzi yaratganlar (roʻyxat, qidiruv, eksport, filtrlar)
        zoneScope.restrictedOperator().ifPresent(op -> {
            where.append(" AND ").append(uz.yuzplus.shared.security.ClientZoneScope.orderPredicate("o.customer_id", "o.created_by"));
            params.put(uz.yuzplus.shared.security.ClientZoneScope.PARAM, op);
        });
        // Filtr variantlari (prototip FilterBar: har variant soni bilan) — faqat filial doirasida, boshqa filtrlarsiz
        String scope = where.toString();
        Map<String, Object> scopeParams = new HashMap<>(params);
        if (!filter.customerIds().isEmpty()) {
            where.append(" AND o.customer_id IN (:c)");
            params.put("c", filter.customerIds());
        }
        if (!filter.operatorIds().isEmpty()) {
            where.append(" AND o.created_by IN (:op)");
            params.put("op", filter.operatorIds());
        }
        if (!filter.statuses().isEmpty()) {
            where.append(" AND o.status IN (:ss)");
            params.put("ss", filter.statuses().stream().map(Enum::name).toList());
        }
        if (!filter.deliveryTypes().isEmpty()) {
            where.append(" AND o.delivery_type IN (:dt)");
            params.put("dt", filter.deliveryTypes().stream().map(Enum::name).toList());
        }
        if (!filter.paymentTypes().isEmpty()) {
            where.append(" AND o.payment_type IN (:pt)");
            params.put("pt", filter.paymentTypes().stream().map(Enum::name).toList());
        }
        if (!filter.regionIds().isEmpty()) {
            where.append(" AND c.region_id IN (:rg)");
            params.put("rg", filter.regionIds());
        }
        if (!filter.salesZoneIds().isEmpty()) {
            // O6: mijozning shu filialdagi savdo zonasi
            where.append(" AND EXISTS (SELECT 1 FROM counterparty_branch_terms zt WHERE zt.counterparty_id = o.customer_id"
                    + " AND zt.branch_id = o.branch_id AND zt.sales_zone_id IN (:sz))");
            params.put("sz", filter.salesZoneIds());
        }
        if (filter.soldFrom() != null || filter.soldTo() != null) {
            // Savdo hisoboti bilan bir xil: o'tkazilgan sotuv (sale_date) yoki qaytarish (return_date) shu davrda.
            where.append(" AND (EXISTS (SELECT 1 FROM sale s WHERE s.order_id = o.id AND s.status = 'POSTED' AND s.sale_date BETWEEN :sf AND :st)")
                    .append(" OR EXISTS (SELECT 1 FROM sales_return r WHERE r.order_id = o.id AND r.cancelled_at IS NULL AND r.return_date BETWEEN :sf AND :st))");
            params.put("sf", java.sql.Date.valueOf(filter.soldFrom() == null ? LocalDate.of(2000, 1, 1) : filter.soldFrom()));
            params.put("st", java.sql.Date.valueOf(filter.soldTo() == null ? LocalDate.of(2999, 12, 31) : filter.soldTo()));
        }
        if (filter.orderFrom() != null) {
            where.append(" AND o.order_date >= :of");
            params.put("of", java.sql.Date.valueOf(filter.orderFrom()));
        }
        if (filter.orderTo() != null) {
            where.append(" AND o.order_date <= :ot");
            params.put("ot", java.sql.Date.valueOf(filter.orderTo()));
        }
        // U5 «Kechikkanlar»: yetkazish sanasi oʻtgan, lekin hali yetkazilmagan (jarayondagi) buyurtmalar
        if (filter.overdue()) {
            where.append(" AND o.delivery_date < :today AND o.status IN ('PENDING_APPROVAL', 'QUEUED', 'PICKING', 'MARKING', 'CHECKING',"
                    + " 'DOCUMENTING', 'LOADING', 'IN_TRANSIT')");
            params.put("today", java.sql.Date.valueOf(today()));
        }
        if (mine) {
            where.append(" AND o.created_by = :me");
            params.put("me", actor.employeeId());
        }
        String nq = SearchText.normalize(q);
        if (!nq.isEmpty()) {
            // Raqam, STIR yoki mijoz nomi — lotin/kirill farqsiz, so'zlar istalgan tartibda (counterparty.search_text)
            where.append(" AND (o.number ILIKE :q ESCAPE '\\' OR c.tin = :exact OR (true");
            String[] parts = nq.split(" ");
            for (int i = 0; i < parts.length && i < 8; i++) {
                where.append(" AND c.search_text LIKE :w").append(i).append(" ESCAPE '\\'");
                params.put("w" + i, "%" + SearchText.likeEscape(parts[i]) + "%");
            }
            where.append("))");
            params.put("q", "%" + SearchText.likeEscape(q.strip()) + "%");
            params.put("exact", q.strip());
        }
        String from = " FROM sales_order o JOIN counterparty c ON c.id = o.customer_id JOIN warehouse w ON w.id = o.warehouse_id"
                + " JOIN employee e ON e.id = o.created_by";
        // S1: yigʻindi soʻrovlarida faqat kerakli JOIN (mijoz — hudud filtri yoki qidiruvda); jadvalni oʻqimasdan (index-only) hisoblanadi
        String countFrom = " FROM sales_order o" + (filter.regionIds().isEmpty() && nq.isEmpty() ? "" : " JOIN counterparty c ON c.id = o.customer_id");
        // Holat yorliqlari — holat filtrisiz (SPEC 5.2: «raqamlar filtrga bog'liq»)
        List<StatusCount> statuses = jdbc.sql("SELECT o.status, count(*) AS cnt, coalesce(sum(o.total), 0) AS total" + countFrom + where
                        + " GROUP BY o.status")
                .params(params)
                .query((rs, n) -> new StatusCount(OrderStatus.valueOf(rs.getString("status")), rs.getLong("cnt"),
                        new Money(rs.getBigDecimal("total")).toString()))
                .list();
        if (status != null) {
            where.append(" AND o.status = :s");
            params.put("s", status.name());
        }
        // S1: jami soni holat yorliqlaridan (alohida count(*) soʻrovi butun tarixni qayta oʻqirdi)
        long total = statuses.stream().filter(sc -> status == null || sc.status() == status).mapToLong(StatusCount::count).sum();
        List<OrderSummary> items = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, w.name AS warehouse, o.customer_id, c.name AS customer, o.order_date, o.delivery_type,
                       o.delivery_date, o.payment_type, o.status, o.approval_level, (SELECT count(*) FROM sales_order_line l WHERE l.order_id = o.id) AS lines,
                       o.total, e.full_name AS created_by, o.created_at, o.status_changed_at,
                       (SELECT r.name FROM region r WHERE r.id = c.region_id) AS region, o.pick_minutes, o.pick_started_at, o.pick_finished_at,
                       (SELECT full_name FROM employee WHERE id = o.picker_id) AS picker,
                       (SELECT full_name FROM employee WHERE id = o.marker_id) AS marker,
                       (SELECT d.full_name FROM trip_stop ts JOIN trip t ON t.id = ts.trip_id JOIN employee d ON d.id = t.driver_id
                        WHERE ts.order_id = o.id AND ts.active AND t.status <> 'CANCELLED' ORDER BY ts.id DESC LIMIT 1) AS driver""" + from + where
                        + (sort == null ? OrderSort.CREATED : sort).orderBy(desc) + " LIMIT :l OFFSET :o")
                .params(params)
                .param("l", size)
                .param("o", (long) page * size)
                .query((rs, n) -> new OrderSummary(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("warehouse"),
                        rs.getLong("customer_id"), rs.getString("customer"), rs.getDate("order_date").toLocalDate(),
                        DeliveryType.valueOf(rs.getString("delivery_type")), localDate(rs.getDate("delivery_date")),
                        PaymentType.valueOf(rs.getString("payment_type")), OrderStatus.valueOf(rs.getString("status")),
                        rs.getString("approval_level") == null ? null : ApprovalLevel.valueOf(rs.getString("approval_level")), rs.getInt("lines"),
                        new Money(rs.getBigDecimal("total")).toString(), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("status_changed_at").toInstant(),
                        holderText(OrderStatus.valueOf(rs.getString("status")), DeliveryType.valueOf(rs.getString("delivery_type")),
                                rs.getString("created_by"), rs.getString("picker"), rs.getString("marker"), rs.getString("driver")),
                        rs.getString("region"), Rows.intOrNull(rs, "pick_minutes"), instant(rs.getTimestamp("pick_started_at")),
                        instant(rs.getTimestamp("pick_finished_at")), null, null))
                .list();
        Map<Long, OrderQueue.QueueInfo> queueInfos = orderQueue.infos(items.stream().map(OrderSummary::id).toList());
        items = items.stream().map(this::withCreditFlag).map(o -> o.withQueue(queueInfos.get(o.id()))).toList();
        OrderFacets facets = cachedFacets(scope, scopeParams);
        return new OrderPage(items, total, page, size, statusTabs(statuses), facets);
    }

    /** S1 6-qism: filtr variantlari keshi — faqat filial doirasiga bogʻliq, holat oʻzgarishi ularga taʼsir qilmaydi. */
    private static final long FACETS_TTL_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(60);

    private record CachedFacets(long generation, long at, OrderFacets value) {}

    private final Map<String, CachedFacets> facetCache = new ConcurrentHashMap<>();
    /** Buyurtma yaratilgan / mijozi oʻzgargan tranzaksiya yakunlanganda oshadi — kesh darhol eskiradi. */
    private final AtomicLong facetGeneration = new AtomicLong();

    /** Yaratish/tahrirdan keyin (tranzaksiya yakunlangach) filtr variantlari qayta hisoblansin. */
    private void facetsChanged() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    facetGeneration.incrementAndGet();
                }
            });
        } else {
            facetGeneration.incrementAndGet();
        }
    }

    private OrderFacets cachedFacets(String scope, Map<String, Object> scopeParams) {
        // SA0-1 (7a-3): kalitda kompaniya — filial id lari kompaniyalar orasida takrorlanadi
        String key = uz.yuzplus.shared.tenant.TenantContext.effective().companyId() + "|" + scope + new java.util.TreeMap<>(scopeParams);
        long generation = facetGeneration.get(); // soʻrovdan OLDIN oʻqiladi: soʻrov paytida commit boʻlsa — yozuv eskirgan hisoblanadi
        long now = System.nanoTime();
        CachedFacets hit = facetCache.get(key);
        if (hit != null && hit.generation() == generation && now - hit.at() < FACETS_TTL_NANOS) {
            return hit.value();
        }
        OrderFacets value = loadFacets(scope, scopeParams);
        if (facetCache.size() > 200) {
            facetCache.clear();
        }
        facetCache.put(key, new CachedFacets(generation, now, value));
        return value;
    }

    private OrderFacets loadFacets(String scope, Map<String, Object> scopeParams) {
        // S1: filtr variantlari bitta oʻqishda (mijoz × operator boʻyicha guruh, keyin uchta roʻyxat) — avval uchta toʻliq skan edi
        record Facet(String kind, FilterOption option) {}
        List<Facet> facets = jdbc.sql("""
                WITH cc AS MATERIALIZED (SELECT o.customer_id, o.created_by, count(*) AS n FROM sales_order o""" + scope + """
                 GROUP BY 1, 2)
                (SELECT 'C' AS kind, c.id, c.name, sum(cc.n) AS cnt FROM cc JOIN counterparty c ON c.id = cc.customer_id
                 GROUP BY c.id, c.name ORDER BY c.name LIMIT 300)
                UNION ALL
                (SELECT 'O', e.id, e.full_name, sum(cc.n) FROM cc JOIN employee e ON e.id = cc.created_by
                 GROUP BY e.id, e.full_name ORDER BY e.full_name LIMIT 300)
                UNION ALL
                (SELECT 'R', r.id, r.name, sum(cc.n) FROM cc JOIN counterparty c ON c.id = cc.customer_id JOIN region r ON r.id = c.region_id
                 GROUP BY r.id, r.name ORDER BY r.name LIMIT 300)""")
                .params(scopeParams)
                .query((rs, n) -> new Facet(rs.getString("kind"), new FilterOption(rs.getLong("id"), rs.getString("name"), rs.getLong("cnt"))))
                .list();
        List<FilterOption> customers = facets.stream().filter(x -> "C".equals(x.kind())).map(Facet::option).toList();
        List<FilterOption> operators = facets.stream().filter(x -> "O".equals(x.kind())).map(Facet::option).toList();
        List<FilterOption> regions = facets.stream().filter(x -> "R".equals(x.kind())).map(Facet::option).toList();
        return new OrderFacets(customers, operators, regions);
    }

    /** Ochiq buyurtmalar uchun kredit ogohlantirishi (faqat qoralama va tasdiqlashda — sahifadagi qatorlar). */
    private OrderSummary withCreditFlag(OrderSummary o) {
        if (o.status() != OrderStatus.DRAFT && o.status() != OrderStatus.PENDING_APPROVAL) {
            return o;
        }
        Customer c = customer(o.customerId());
        Terms t = terms(o.customerId(), o.branchId());
        CreditState cs = parties.creditState(o.branchId(), o.customerId(), Side.CUSTOMER, today());
        String over = null;
        if (t.creditLimit() != null) {
            // evaluate() bilan bir xil: boshqa ochiq buyurtmalar ham (tasdiq kutayotganda — boshqa tasdiq kutayotganlarsiz)
            Money exposure = cs.debt().plus(openOrdersTotal(o.id(), o.branchId(), o.customerId(), o.status() != OrderStatus.PENDING_APPROVAL))
                    .plus(Money.ofStored(o.total()));
            Money limit = new Money(t.creditLimit());
            if (exposure.compareTo(limit) > 0) {
                over = exposure.minus(limit).toString();
            }
        }
        String overdue = cs.overdueDays() > 0 ? cs.overdue().toString() : null;
        if (!c.blocked() && over == null && overdue == null) {
            return o;
        }
        return new OrderSummary(o.id(), o.number(), o.branchId(), o.warehouse(), o.customerId(), o.customer(), o.orderDate(), o.deliveryType(),
                o.deliveryDate(), o.paymentType(), o.status(), o.approvalLevel(), o.lines(), o.total(), o.createdBy(), o.createdAt(),
                o.statusChangedAt(), o.holder(), o.region(), o.pickMinutes(), o.pickStartedAt(), o.pickFinishedAt(),
                new CreditFlag(c.blocked(), over, overdue, cs.overdueDays()), o.queue());
    }

    record LineRow(long id, int lineNo, long productId, int qty, BigDecimal price, Long priceTypeId, String priceType, BigDecimal discountPct,
            BigDecimal listPrice) {

        OrderLineRequest request() {
            return new OrderLineRequest(productId, qty, discountPct);
        }
    }

    @Transactional(readOnly = true)
    Optional<OrderDetail> find(long id, Actor actor) {
        record HeadRow(long id, String number, long branchId, long warehouseId, String warehouse, long customerId, String customer,
                String customerTin, Date orderDate, String deliveryType, Date deliveryDate, String address, String paymentType, String note,
                String status, String approvalLevel, String approvalReasons, BigDecimal total, String createdBy, long createdById,
                Timestamp createdAt, Timestamp submittedAt, String decidedBy, Timestamp decidedAt, String decisionReason, String cancelledBy,
                Timestamp cancelledAt, String cancelReason, Integer pickMinutes, Integer markMinutes, String picker, Timestamp pickStartedAt,
                Timestamp pickFinishedAt, boolean fefoDeviation, Integer places) {}
        Optional<HeadRow> head = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, o.warehouse_id, w.name AS warehouse, o.customer_id, c.name AS customer, c.tin AS customer_tin,
                       o.order_date, o.delivery_type, o.delivery_date, o.address, o.payment_type, o.note, o.status, o.approval_level,
                       o.approval_reasons, o.total, cb.full_name AS created_by, o.created_by AS created_by_id, o.created_at, o.submitted_at,
                       db.full_name AS decided_by, o.decided_at, o.decision_reason, xb.full_name AS cancelled_by, o.cancelled_at, o.cancel_reason,
                       o.pick_minutes, o.mark_minutes, pk.full_name AS picker, o.pick_started_at, o.pick_finished_at, o.fefo_deviation, o.places
                FROM sales_order o
                JOIN warehouse w ON w.id = o.warehouse_id
                JOIN counterparty c ON c.id = o.customer_id
                JOIN employee cb ON cb.id = o.created_by
                LEFT JOIN employee db ON db.id = o.decided_by
                LEFT JOIN employee xb ON xb.id = o.cancelled_by
                LEFT JOIN employee pk ON pk.id = o.picker_id
                WHERE o.id = :id""")
                .param("id", id)
                .query(HeadRow.class)
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                // V1T-2(a): operator — boshqa zona mijozining (oʻzi yaratmagan) buyurtmasi koʻrinmaydi (404)
                .filter(h -> zoneScope.orderVisible(h.customerId(), h.createdById()));
        if (head.isEmpty()) {
            return Optional.empty();
        }
        HeadRow h = head.get();
        OrderStatus status = OrderStatus.valueOf(h.status());
        List<LineRow> rows = lineRows(id);
        Evaluation ev = evaluate(id, h.branchId(), h.warehouseId(), h.customerId(),
                rows.stream().map(LineRow::request).toList(), status != OrderStatus.DRAFT || costVisible(), status != OrderStatus.PENDING_APPROVAL);
        boolean draft = status == OrderStatus.DRAFT;
        boolean priceChanged = false;
        Map<Long, Integer> picked = draft ? Map.of() : pickedByLine(id);
        Map<Long, Integer> shipped = draft ? Map.of() : shippedByLine(id);
        List<OrderLine> lines = new ArrayList<>();
        Map<Long, String> locations = locations(h.warehouseId(), rows.stream().map(LineRow::productId).toList());
        // TK-2: loyihada — qaysi seriya birinchi sotiladi va muddati yaqinmi (buyurtmadan keyin zahira koʻrinadi)
        Map<Long, OrderModels.FefoHint> fefo = draft
                ? fefoHints(h.warehouseId(), rows.stream().map(LineRow::productId).distinct().toList(), minExpiry(h.customerId(), h.branchId()))
                : Map.of();
        Money vatTotal = Money.ZERO;
        Money storedGross = Money.ZERO;
        for (LineRow r : rows) {
            Product p = ev.products().get(r.productId());
            Quote q = ev.quotes().get(r.productId());
            Money stored = r.price() == null ? null : new Money(r.price());
            Money current = q == null ? null : discounted(q.price(), r.discountPct());
            Money list = draft ? (q == null ? null : q.price()) : r.listPrice() == null ? stored : new Money(r.listPrice());
            if (!draft && list != null) {
                storedGross = storedGross.plus(ev.scales().amount(list, r.productId(), r.qty()));
            }
            if (draft && stored != null && current != null && stored.compareTo(current) != 0) {
                priceChanged = true;
            }
            Money shown = draft ? current : stored;
            Available a = ev.available().get(r.productId());
            Money amount = shown == null ? null : ev.scales().amount(shown, r.productId(), r.qty());
            // QQS narx ichida (SPEC 68): qator QQSi = summa × stavka / (100 + stavka), HALF_UP — sotuvdagi kabi
            Money vat = amount == null ? null : includedVat(amount, p.vatRate());
            if (vat != null) {
                vatTotal = vatTotal.plus(vat);
            }
            lines.add(new OrderLine(r.id(), r.lineNo(), r.productId(), p.code(), p.name(), p.manufacturer(), r.qty(),
                    stored == null ? null : stored.toString(), current == null ? null : current.toString(),
                    pct(r.discountPct()).setScale(2, RoundingMode.HALF_UP).toPlainString(), list == null ? null : list.toString(),
                    amount == null ? null : amount.toString(), vat == null ? null : vat.toString(), r.priceType(), a == null ? 0 : a.qty(),
                    a == null ? null : a.nearestExpiry(), p.minQty(), p.maxQty(), p.controlled(), p.marked(), List.of(),
                    picked.get(r.id()), shipped.get(r.id()), locations.get(r.productId()), fefo.get(r.productId())));
        }
        Map<Long, List<OrderModels.ReservedBatch>> reserved = new HashMap<>();
        for (Allocation a : reservations.active(DOC_TYPE, id)) {
            reserved.computeIfAbsent(a.lineId(), k -> new ArrayList<>())
                    .add(new OrderModels.ReservedBatch(a.batchNumber(), a.expiry(), a.zone(), a.qty()));
        }
        lines = lines.stream().map(l -> l.withReserved(reserved.getOrDefault(l.id(), List.of()))).toList();
        List<OrderIssue> issues = draft ? new ArrayList<>(ev.issues()) : List.of();
        if (draft && priceChanged) {
            issues.add(issue(IssueLevel.WARNING, "order.priceChanged", null));
        }
        List<String> reasons = h.approvalReasons() == null || h.approvalReasons().isBlank() ? List.of()
                : uz.yuzplus.shared.text.CostReasons.display(Arrays.asList(h.approvalReasons().split("\n")), costVisible(), texts);
        Money totalMoney = draft ? ev.total() : new Money(h.total());
        String total = totalMoney.toString();
        Money gross = draft ? ev.gross() : storedGross;
        CodesOwners.Info owner = CodesOwners.info(jdbc, id);
        List<CodesOwners.LineOwner> lineOwners = CodesOwners.lineOwners(jdbc, id);
        return Optional.of(new OrderDetail(h.id(), h.number(), h.branchId(), h.warehouseId(), h.warehouse(), h.customerId(), h.customer(),
                h.customerTin(), h.orderDate().toLocalDate(), DeliveryType.valueOf(h.deliveryType()), localDate(h.deliveryDate()), h.address(),
                PaymentType.valueOf(h.paymentType()), h.note(), status,
                h.approvalLevel() == null ? null : ApprovalLevel.valueOf(h.approvalLevel()), reasons, total, gross.toString(),
                gross.minus(totalMoney).toString(), vatTotal.toString(), priceChanged,
                ev.credit(), issues,
                h.createdBy(), h.createdById(), h.createdAt().toInstant(), instant(h.submittedAt()), h.decidedBy(), instant(h.decidedAt()),
                h.decisionReason(), h.cancelledBy(), instant(h.cancelledAt()), h.cancelReason(), h.pickMinutes(), h.markMinutes(), h.picker(),
                instant(h.pickStartedAt()), instant(h.pickFinishedAt()), h.fefoDeviation(), h.places(), documents(id),
                holder(id, status, DeliveryType.valueOf(h.deliveryType())), lines,
                jdbc.sql("SELECT unnest(repick_line_ids) FROM sales_order WHERE id = :id").param("id", id).query(Long.class).list(),
                owner.owner(), owner.manual(), CodesOwners.mode(lineOwners, owner.owner()), lineOwners, orderQueue.info(id).orElse(null)));
    }

    /** O13: mahsulotlarning ombordagi joyi (catalog moduli jadvali, faqat o'qish). */
    private Map<Long, String> locations(long warehouseId, List<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> m = new HashMap<>();
        jdbc.sql("SELECT product_id, location FROM product_location WHERE warehouse_id = :w AND product_id IN (:p)")
                .param("w", warehouseId)
                .param("p", productIds)
                .query((rs, n) -> m.put(rs.getLong("product_id"), rs.getString("location")))
                .list();
        return m;
    }

    /**
     * Qator bo'yicha yig'ilgan miqdor: terilgan − yig'ishga qaytarilgan (V45 dan qator bo'yicha; undan oldingilari — shu qatorda
     * terilgan partiya bo'yicha). Yig'ish boshlanmagan qatorlar ro'yxatda yo'q.
     */
    private Map<Long, Integer> pickedByLine(long orderId) {
        Map<Long, Integer> out = new HashMap<>();
        jdbc.sql("""
                SELECT p.line_id, (p.q - coalesce((SELECT sum(r.qty) FROM sales_order_pick_return r
                                                   WHERE r.order_id = :o AND (r.line_id = p.line_id
                                                         OR (r.line_id IS NULL AND r.batch_id IN (SELECT batch_id FROM sales_order_pick
                                                                                                   WHERE order_id = :o AND line_id = p.line_id)))), 0))::int AS qty
                FROM (SELECT line_id, sum(qty) AS q FROM sales_order_pick WHERE order_id = :o GROUP BY line_id) p""")
                .param("o", orderId)
                .query((rs, n) -> out.put(rs.getLong("line_id"), Math.max(0, rs.getInt("qty"))))
                .list();
        return out;
    }

    /** Qator bo'yicha jo'natilgan miqdor — o'tkazilgan (bekor qilinmagan) sotuv qatorlaridan. */
    private Map<Long, Integer> shippedByLine(long orderId) {
        Map<Long, Integer> out = new HashMap<>();
        jdbc.sql("""
                SELECT sl.order_line_id, sum(sl.qty)::int AS qty
                FROM sale_line sl JOIN sale s ON s.id = sl.sale_id
                WHERE s.order_id = :o AND s.status <> 'CANCELLED'
                GROUP BY sl.order_line_id""")
                .param("o", orderId)
                .query((rs, n) -> out.put(rs.getLong("order_line_id"), rs.getInt("qty")))
                .list();
        return out;
    }

    /** Narx ichidagi QQS: summa × stavka / (100 + stavka), 2 xona HALF_UP; stavka yoʻq yoki 0 — QQS 0. */
    static Money includedVat(Money amount, BigDecimal rate) {
        if (rate == null || rate.signum() == 0) {
            return Money.ZERO;
        }
        return new Money(amount.amount().multiply(rate).divide(BigDecimal.valueOf(100).add(rate), Money.SCALE, RoundingMode.HALF_UP));
    }

    private OrderModels.OrderDocuments documents(long orderId) {
        return jdbc.sql("""
                SELECT o.waybill_number, s.id AS sale_id, s.number AS sale, s.invoice_number, s.status AS sale_status, s.total AS sale_total,
                       q.number AS qm, q.total AS qm_total, t.number AS trip, d.full_name AS driver, v.plate_number AS vehicle
                FROM sales_order o
                LEFT JOIN sale s ON s.order_id = o.id
                LEFT JOIN LATERAL (SELECT number, total FROM sales_return WHERE order_id = o.id AND cancelled_at IS NULL ORDER BY id DESC LIMIT 1) q ON true
                LEFT JOIN LATERAL (SELECT ts.trip_id FROM trip_stop ts JOIN trip tt ON tt.id = ts.trip_id
                                   WHERE ts.order_id = o.id AND ts.active AND tt.status <> 'CANCELLED'
                                   ORDER BY ts.id DESC LIMIT 1) st ON true
                LEFT JOIN trip t ON t.id = st.trip_id
                LEFT JOIN employee d ON d.id = t.driver_id
                LEFT JOIN vehicle v ON v.id = t.vehicle_id
                WHERE o.id = :id""")
                .param("id", orderId)
                .query((rs, n) -> new OrderModels.OrderDocuments(rs.getString("waybill_number"), rs.getString("sale"), rs.getString("invoice_number"),
                        rs.getString("sale_status"), rs.getBigDecimal("sale_total") == null ? null : new Money(rs.getBigDecimal("sale_total")).toString(),
                        rs.getString("qm"), rs.getBigDecimal("qm_total") == null ? null : new Money(rs.getBigDecimal("qm_total")).toString(),
                        rs.getString("trip"), rs.getString("driver"), rs.getString("vehicle"), rs.getObject("sale_id", Long.class)))
                .single();
    }

    /** «Hozir kimda» (SPEC 5.2): bosqich egasi — xodim nomi bilan, bo'lmasa rol. */
    private String holder(long orderId, OrderStatus status, DeliveryType delivery) {
        record W(String creator, String picker, String marker, String driver) {}
        W w = jdbc.sql("""
                SELECT cb.full_name AS creator, pk.full_name AS picker, mk.full_name AS marker,
                       (SELECT d.full_name FROM trip_stop ts JOIN trip t ON t.id = ts.trip_id JOIN employee d ON d.id = t.driver_id
                        WHERE ts.order_id = o.id AND ts.active AND t.status <> 'CANCELLED' ORDER BY ts.id DESC LIMIT 1) AS driver
                FROM sales_order o JOIN employee cb ON cb.id = o.created_by
                LEFT JOIN employee pk ON pk.id = o.picker_id LEFT JOIN employee mk ON mk.id = o.marker_id
                WHERE o.id = :id""")
                .param("id", orderId)
                .query((rs, n) -> new W(rs.getString("creator"), rs.getString("picker"), rs.getString("marker"), rs.getString("driver")))
                .single();
        return holderText(status, delivery, w.creator(), w.picker(), w.marker(), w.driver());
    }

    /** «Hammasi» (status = null) + har holat; bo'sh holat — 0. */
    static List<StatusCount> statusTabs(List<StatusCount> found) {
        Map<OrderStatus, StatusCount> by = new java.util.EnumMap<>(OrderStatus.class);
        found.forEach(c -> by.put(c.status(), c));
        Money all = found.stream().map(c -> Money.ofStored(c.total())).reduce(Money.ZERO, Money::plus);
        List<StatusCount> out = new java.util.ArrayList<>();
        out.add(new StatusCount(null, found.stream().mapToLong(StatusCount::count).sum(), all.toString()));
        for (OrderStatus st : OrderStatus.values()) {
            out.add(by.getOrDefault(st, new StatusCount(st, 0, Money.ZERO.toString())));
        }
        return out;
    }

    static String holderText(OrderStatus status, DeliveryType delivery, String creator, String picker, String marker, String driver) {
        record W(String creator, String picker, String marker, String driver) {}
        W w = new W(creator, picker, marker, driver);
        boolean pickup = delivery == DeliveryType.PICKUP;
        return switch (status) {
            case DRAFT -> "Operator · " + w.creator();
            case PENDING_APPROVAL -> "Tasdiqlovchi (Filial rahbari / Direktor)";
            case QUEUED -> "Ombor mudiri — vaqt berish va yigʻuvchi navbati";
            case PICKING -> w.picker() == null ? "Yigʻuvchilar navbatida" : "Yigʻuvchi · " + w.picker();
            case MARKING -> w.marker() == null ? "Markirovkachilar navbatida" : "Markirovkachi · " + w.marker();
            case CHECKING -> "Ombor mudiri — hisobdan oʻtkazish";
            case DOCUMENTING -> "Ombor mudiri — hujjatlashtirish";
            case LOADING -> pickup ? "Joʻnatish zonasi — mijoz olib ketadi" : w.driver() == null ? "Joʻnatish zonasi" : "Haydovchi · " + w.driver();
            case IN_TRANSIT -> pickup ? "Mijoz olib ketdi" : w.driver() == null ? "Yoʻlda" : "Haydovchi · " + w.driver();
            case DELIVERED, UNDELIVERED, REJECTED, CANCELLED -> "Yakunlangan";
        };
    }

    private List<LineRow> lineRows(long orderId) {
        return jdbc.sql("""
                SELECT l.id, l.line_no, l.product_id, l.qty, l.price, l.price_type_id, pt.name AS price_type, l.discount_pct, l.list_price
                FROM sales_order_line l LEFT JOIN price_type pt ON pt.id = l.price_type_id WHERE l.order_id = :id ORDER BY l.line_no""")
                .param("id", orderId)
                .query(LineRow.class)
                .list();
    }

    /**
     * «Mahsulot qo'shish» katalogi: faol mahsulotlar, sotuvga mavjud qoldiq (mijozning minimal yaroqlilik talabi bilan) va mijoz
     * narxi. Qidiruv — kod, shtrix-kod yoki nom (lotin/kirill). «Faqat bor mahsulotlar» standart yoqilgan.
     */
    @Transactional(readOnly = true)
    OrderModels.CatalogPage catalog(Actor actor, long warehouseId, Long customerId, String q, boolean inStockOnly, OrderModels.CatalogFilter filter,
            int page, int size) {
        Place place = place(actor, warehouseId);
        Terms t = customerId == null ? new Terms(null, null, null, null, null, null) : terms(customerId, place.branchId());
        LocalDate minExpiry = today().plusDays(t.minShelfLifeDays() == null ? 0 : t.minShelfLifeDays());
        StringBuilder where = new StringBuilder(" WHERE p.active");
        Map<String, Object> params = new HashMap<>();
        params.put("w", warehouseId);
        params.put("min", Date.valueOf(minExpiry));
        params.put("nearDay", Date.valueOf(today().plusDays(settings.intValue(SettingKey.expiryWarnDays))));
        String nq = uz.yuzplus.shared.text.SearchText.normalize(q);
        if (!nq.isEmpty()) {
            String[] parts = nq.split(" ");
            where.append(" AND (p.code = :exact OR EXISTS (SELECT 1 FROM product_barcode pb WHERE pb.product_id = p.id AND pb.barcode = :exact)"
                    + " OR (true");
            for (int i = 0; i < parts.length && i < 8; i++) {
                where.append(" AND p.search_text LIKE :q").append(i).append(" ESCAPE '\\'");
                params.put("q" + i, "%" + uz.yuzplus.shared.text.SearchText.likeEscape(parts[i]) + "%");
            }
            where.append("))");
            params.put("exact", q.strip());
        }
        if (inStockOnly) {
            where.append(" AND coalesce(a.qty, 0) > 0");
        }
        if (!filter.productIds().isEmpty()) {
            where.append(" AND p.id IN (:pid)");
            params.put("pid", filter.productIds());
        }
        // Sotuvga mavjud qoldiq (StockAvailability bilan bir xil qoida) — o'qish modeli.
        String from = " " + """
                FROM product p LEFT JOIN manufacturer mf ON mf.id = p.manufacturer_id
                LEFT JOIN (SELECT s.product_id, sum(s.qty - coalesce(r.qty, 0)) AS qty, min(b.expiry_date) AS nearest
                           FROM stock_balance s JOIN batch b ON b.id = s.batch_id JOIN zone z ON z.id = s.zone_id
                           LEFT JOIN (SELECT zone_id, batch_id, sum(qty) AS qty FROM stock_reservation WHERE status = 'ACTIVE'
                                      GROUP BY zone_id, batch_id) r ON r.zone_id = s.zone_id AND r.batch_id = s.batch_id
                           WHERE s.warehouse_id = :w AND s.qty > coalesce(r.qty, 0) AND z.sellable AND z.active AND b.expiry_date >= :min
                             AND""" + uz.yuzplus.inventory.StockAvailability.NOT_RECALLED + """
                           GROUP BY s.product_id) a ON a.product_id = p.id
                """;
        // Filtr variantlari — qidiruv va «Faqat bor» bo'yicha (filtrlarning o'zisiz), soni bilan.
        // S1 (22.11): bitta GROUPING SETS soʻrovi (avval 4 ta alohida skan + jami soni — har biri qoldiq agregati bilan)
        String base = from + where;
        FacetResult fr = facets(base, params);
        OrderModels.CatalogFacets facets = fr.facets();
        boolean facetFilter = !filter.manufacturerIds().isEmpty() || !filter.categoryIds().isEmpty() || !filter.countryIds().isEmpty()
                || !filter.flags().isEmpty();
        if (!filter.manufacturerIds().isEmpty()) {
            where.append(" AND p.manufacturer_id IN (:fm)");
            params.put("fm", filter.manufacturerIds());
        }
        if (!filter.categoryIds().isEmpty()) {
            where.append(" AND p.category_id IN (:fc)");
            params.put("fc", filter.categoryIds());
        }
        if (!filter.countryIds().isEmpty()) {
            where.append(" AND p.country_id IN (:fk)");
            params.put("fk", filter.countryIds());
        }
        if (!filter.flags().isEmpty()) {
            where.append(" AND (false");
            for (OrderModels.CatalogFlag f : filter.flags()) {
                where.append(switch (f) {
                    case MARKED -> " OR p.marked";
                    case CONTROLLED -> " OR p.controlled";
                    case PRESCRIPTION -> " OR p.prescription";
                    case NEAR_EXPIRY -> " OR a.nearest <= :nearDay";
                });
            }
            where.append(")");
        }
        long total = facetFilter ? jdbc.sql("SELECT count(*)" + from + where).params(params).query(Long.class).single() : fr.total();
        record Row(long id, String code, String name, String manufacturer, Integer qty, Date nearest, Integer minQty, Integer maxQty,
                boolean controlled, boolean marked) {}
        List<Row> rows = jdbc.sql("SELECT p.id, p.code, p.name, mf.name AS manufacturer, a.qty, a.nearest, p.min_qty, p.max_qty, p.controlled, p.marked"
                        + from + where + " ORDER BY lower(p.name), p.id LIMIT :l OFFSET :o")
                .params(params)
                .param("l", size)
                .param("o", (long) page * size)
                .query(Row.class)
                .list();
        // EQ4: narx buyurtmadagidek — 1 dona uchun FEFO partiyasi narxi («Kirim boʻyicha» narx), boʻlmasa mahsulot narxi.
        // Avval faqat mahsulot narxi olinardi: narxlar «Kirim boʻyicha» qoʻyilganda katalogda «narx yoʻq» chiqardi.
        Map<Long, Integer> one = new HashMap<>();
        rows.forEach(r -> one.put(r.id(), 1));
        Map<Long, Quote> quotes = prices.quotes(place.branchId(), t.priceTypeId(), batchShares(warehouseId, minExpiry, one), today());
        Map<Long, OrderModels.FefoHint> fefo = fefoHints(warehouseId, one.keySet(), minExpiry);
        List<OrderModels.CatalogRow> items = rows.stream().map(r -> new OrderModels.CatalogRow(r.id(), r.code(), r.name(), r.manufacturer(),
                r.qty() == null ? 0 : r.qty(), Optional.ofNullable(quotes.get(r.id())).map(x -> x.price().toString()).orElse(null),
                localDate(r.nearest()), r.minQty(), r.maxQty(), r.controlled(), r.marked(), fefo.get(r.id()))).toList();
        return new OrderModels.CatalogPage(items, total, page, size, facets);
    }

    /** TK-2: FEFO boʻyicha birinchi seriya va «muddati yaqin» belgisi ({@code expiryWarnDays} — «Muddat nazorati» chegarasi). */
    private Map<Long, OrderModels.FefoHint> fefoHints(long warehouseId, java.util.Collection<Long> productIds, LocalDate minExpiry) {
        LocalDate today = today();
        int warn = settings.intValue(SettingKey.expiryWarnDays);
        Map<Long, OrderModels.FefoHint> out = new HashMap<>();
        availability.fefoSeries(warehouseId, productIds, minExpiry).forEach((id, f) -> {
            int left = (int) java.time.temporal.ChronoUnit.DAYS.between(today, f.expiryDate());
            out.put(id, new OrderModels.FefoHint(f.series(), f.expiryDate(), left, f.qty(), left <= warn));
        });
        return out;
    }

    /** Mijozning eng kam qoldiq muddati boʻyicha sotiladigan eng erta yaroqlilik sanasi (zahira bilan bir xil). */
    private LocalDate minExpiry(long customerId, long branchId) {
        Integer days = terms(customerId, branchId).minShelfLifeDays();
        return today().plusDays(days == null ? 0 : days);
    }

    private record FacetResult(OrderModels.CatalogFacets facets, long total) {}

    /**
     * Katalog filtr variantlari (ishlab chiqaruvchi / kategoriya / mamlakat — soni bilan, nom boʻyicha), belgilar soni va jami — bitta
     * skan: {@code GROUPING SETS} (har toʻplam alohida guruhlanadi, {@code ()} — umumiy qator; boʻsh natijada ham bitta qator).
     */
    private FacetResult facets(String base, Map<String, Object> params) {
        record G(String kind, Long id, String name, long n, long marked, long controlled, long prescription, long near) {}
        List<G> rows = jdbc.sql("WITH g AS MATERIALIZED (SELECT GROUPING(p.manufacturer_id) AS gm, GROUPING(p.category_id) AS gc,"
                        + " GROUPING(p.country_id) AS gk, p.manufacturer_id AS m, p.category_id AS c, p.country_id AS k, count(*) AS n,"
                        + " count(*) FILTER (WHERE p.marked) AS marked, count(*) FILTER (WHERE p.controlled) AS controlled,"
                        + " count(*) FILTER (WHERE p.prescription) AS prescription, count(*) FILTER (WHERE a.nearest <= :nearDay) AS near" + base
                        + " GROUP BY GROUPING SETS ((p.manufacturer_id), (p.category_id), (p.country_id), ())) " + """
                        SELECT 'a' AS kind, NULL::bigint AS id, NULL AS name, NULL AS sort_name, n, marked, controlled, prescription, near
                        FROM g WHERE gm = 1 AND gc = 1 AND gk = 1
                        UNION ALL SELECT 'm', d.id, d.name, lower(d.name), g.n, 0, 0, 0, 0 FROM g JOIN manufacturer d ON d.id = g.m WHERE g.gm = 0
                        UNION ALL SELECT 'c', d.id, d.name, lower(d.name), g.n, 0, 0, 0, 0 FROM g JOIN category d ON d.id = g.c WHERE g.gc = 0
                        UNION ALL SELECT 'k', d.id, d.name, lower(d.name), g.n, 0, 0, 0, 0 FROM g JOIN country d ON d.id = g.k WHERE g.gk = 0
                        ORDER BY kind, sort_name, id""")
                .params(params)
                .query(G.class)
                .list();
        List<OrderModels.CatalogFacet> m = new java.util.ArrayList<>();
        List<OrderModels.CatalogFacet> c = new java.util.ArrayList<>();
        List<OrderModels.CatalogFacet> k = new java.util.ArrayList<>();
        G all = new G("a", null, null, 0, 0, 0, 0, 0);
        for (G g : rows) {
            switch (g.kind()) {
                case "m" -> m.add(new OrderModels.CatalogFacet(g.id(), g.name(), g.n()));
                case "c" -> c.add(new OrderModels.CatalogFacet(g.id(), g.name(), g.n()));
                case "k" -> k.add(new OrderModels.CatalogFacet(g.id(), g.name(), g.n()));
                default -> all = g;
            }
        }
        return new FacetResult(new OrderModels.CatalogFacets(m, c, k, new OrderModels.CatalogFlagCounts(all.marked(), all.controlled(),
                all.prescription(), all.near())), all.n());
    }

    /** Mijozning oxirgi 5 ta buyurtmasi («Oldingi buyurtmani takrorlash»). */
    @Transactional(readOnly = true)
    List<PreviousOrder> previous(Actor actor, long customerId) {
        return jdbc.sql("""
                SELECT o.id, o.number, o.order_date, (SELECT count(*) FROM sales_order_line l WHERE l.order_id = o.id) AS lines, o.total, o.branch_id,
                       ARRAY(SELECT p.name FROM sales_order_line l JOIN product p ON p.id = l.product_id
                             WHERE l.order_id = o.id ORDER BY l.line_no LIMIT 3) AS products
                FROM sales_order o WHERE o.customer_id = :c AND o.status NOT IN ('CANCELLED', 'REJECTED')
                ORDER BY o.created_at DESC, o.id DESC LIMIT 20""")
                .param("c", customerId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? new PreviousOrder(rs.getLong("id"), rs.getString("number"),
                        rs.getDate("order_date").toLocalDate(), rs.getInt("lines"), new Money(rs.getBigDecimal("total")).toString(),
                        List.of((String[]) rs.getArray("products").getArray())) : null)
                .list()
                .stream()
                .filter(java.util.Objects::nonNull)
                .limit(5)
                .toList();
    }

    /** Mijoz holati (prototip «Buyurtma kiritish» — mijoz qatori): saqlanmagan buyurtmada ham — narx turi, qarz, limit, blok, litsenziya. */
    @Transactional(readOnly = true)
    OrderModels.CustomerCredit customerCredit(Actor actor, long warehouseId, long customerId) {
        return evaluate(place(actor, warehouseId).branchId(), warehouseId, customerId, List.of()).credit();
    }

    /** To'lov turi standarti: mijozning oxirgi buyurtmasidan, bo'lmasa Perechisleniye (SPEC 5.3). */
    @Transactional(readOnly = true)
    PaymentType defaultPaymentType(Actor actor, long customerId) {
        // Faqat xodim koʻradigan filiallar buyurtmalaridan
        return jdbc.sql("""
                SELECT payment_type FROM sales_order WHERE customer_id = :c AND (:all OR branch_id = :b)
                ORDER BY created_at DESC, id DESC LIMIT 1""")
                .param("c", customerId)
                .param("all", actor.allBranches())
                .param("b", actor.branchId() == null ? -1L : actor.branchId())
                .query(String.class)
                .optional()
                .map(PaymentType::valueOf)
                .orElse(PaymentType.TRANSFER);
    }

    // ===== Qoralama =====

    @Transactional
    long create(Actor actor, OrderRequest r, boolean discountRight) {
        Place place = place(actor, r.warehouseId());
        Customer c = customer(r.customerId());
        if (!c.customer() || !c.active() || c.blocked()) {
            throw YuzplusException.badRequest(c.blocked() ? "order.customerBlocked" : "order.customerInactive");
        }
        String number = numbers.next(DocumentPrefix.BY, place.branchCode()).toString();
        facetsChanged();
        long id = jdbc.sql("""
                INSERT INTO sales_order (number, branch_id, warehouse_id, customer_id, order_date, delivery_type, delivery_date, address,
                                         payment_type, note, created_by)
                VALUES (:n, :b, :w, :c, :d, :dt, :dd, :a, :pt, :note, :by) RETURNING id""")
                .param("n", number)
                .param("b", place.branchId())
                .param("w", r.warehouseId())
                .param("c", r.customerId())
                .param("d", Date.valueOf(today()))
                .param("dt", r.deliveryType().name())
                .param("dd", r.deliveryDate() == null ? null : Date.valueOf(r.deliveryDate()))
                .param("a", blankToNull(r.address() == null ? c.address() : r.address()))
                .param("pt", r.paymentType().name())
                .param("note", blankToNull(r.note()))
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        writeLines(id, place.branchId(), r, discountRight);
        audit.record(AuditEntry.of("order.create", "sales_order", id).change(null, Map.of("number", number, "lines", r.lines().size())));
        return id;
    }

    @Transactional
    void update(Actor actor, long id, OrderRequest r, boolean discountRight) {
        Head h = lock(id, actor);
        requireStatus(h, OrderStatus.DRAFT);
        Place place = place(actor, r.warehouseId());
        facetsChanged();
        jdbc.sql("""
                UPDATE sales_order SET branch_id = :b, warehouse_id = :w, customer_id = :c, delivery_type = :dt, delivery_date = :dd, address = :a,
                       payment_type = :pt, note = :note, updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("b", place.branchId())
                .param("w", r.warehouseId())
                .param("c", r.customerId())
                .param("dt", r.deliveryType().name())
                .param("dd", r.deliveryDate() == null ? null : Date.valueOf(r.deliveryDate()))
                .param("a", blankToNull(r.address()))
                .param("pt", r.paymentType().name())
                .param("note", blankToNull(r.note()))
                .param("id", id)
                .update();
        jdbc.sql("DELETE FROM sales_order_line WHERE order_id = :id").param("id", id).update();
        writeLines(id, place.branchId(), r, discountRight);
        audit.record(AuditEntry.of("order.update", "sales_order", id).change(null, Map.of("lines", r.lines().size())));
    }

    /** Qatorlar va joriy narx (qoralamada — ogohlantirish uchun saqlanadi). Takror mahsulot — bitta qatorga qo'shiladi. */
    private void writeLines(long id, long branchId, OrderRequest r, boolean discountRight) {
        Map<Long, Integer> merged = new java.util.LinkedHashMap<>();
        Map<Long, BigDecimal> given = new HashMap<>();
        for (OrderLineRequest l : r.lines()) {
            merged.merge(l.productId(), l.qty(), Integer::sum);
            if (l.discountPct() != null) {
                given.put(l.productId(), pct(l.discountPct()));
            }
        }
        Terms t = terms(r.customerId(), branchId);
        BigDecimal standard = pct(t.discountPct());
        // E7: qo'lda chegirma faqat orders.discount bilan; mijozning standart chegirmasi (E8) — shartnoma bo'yicha, ruxsatsiz ham.
        if (!discountRight && given.values().stream().anyMatch(d -> d.signum() > 0 && d.compareTo(standard) != 0)) {
            throw YuzplusException.forbidden("order.discountForbidden");
        }
        LocalDate minExpiry = today().plusDays(t.minShelfLifeDays() == null ? 0 : t.minShelfLifeDays());
        Map<Long, Quote> quotes = prices.quotes(branchId, t.priceTypeId(), batchShares(r.warehouseId(), minExpiry, r.lines()), today());
        Map<Long, Product> products = products(List.copyOf(merged.keySet()));
        QtyScales.Scales scales = qtyScales.of(merged.keySet());
        int no = 0;
        Money total = Money.ZERO;
        for (Map.Entry<Long, Integer> e : merged.entrySet()) {
            no++;
            Product p = products.get(e.getKey());
            if (p == null || !p.active()) {
                throw YuzplusException.badRequest("order.productUnknown", no);
            }
            if (e.getValue() > OrderModels.MAX_QTY) {
                throw YuzplusException.badRequest("order.qtyTooLarge", no);
            }
            Quote q = quotes.get(e.getKey());
            BigDecimal d = given.getOrDefault(e.getKey(), standard);
            Money net = q == null ? null : discounted(q.price(), d);
            if (net != null) {
                total = total.plus(scales.amount(net, e.getKey(), e.getValue()));
            }
            jdbc.sql("""
                    INSERT INTO sales_order_line (order_id, line_no, product_id, qty, price, price_type_id, discount_pct, list_price)
                    VALUES (:o, :n, :p, :q, :pr, :pt, :d, :lp)""")
                    .param("o", id)
                    .param("n", no)
                    .param("p", e.getKey())
                    .param("q", e.getValue())
                    .param("pr", net == null ? null : net.amount())
                    .param("pt", q == null ? null : q.priceTypeId())
                    .param("d", d)
                    .param("lp", q == null ? null : q.price().amount())
                    .update();
        }
        jdbc.sql("UPDATE sales_order SET total = :t, price_type_id = :pt WHERE id = :id")
                .param("t", total.amount())
                .param("pt", t.priceTypeId())
                .param("id", id)
                .update();
    }

    // ===== Yuborish va tasdiq =====

    /**
     * V1T-2(c): qoralama uchun maslahat (yuborishdan oldin) — submit bilan bir xil baholash, holat oʻzgarmaydi.
     * READY — muammo yoʻq, navbatga oʻtkazish mumkin; APPROVAL — sabablar va kim tasdiqlaydi; BLOCKED — xatolar (yuborilmaydi).
     */
    @Transactional(readOnly = true)
    OrderModels.SubmitAdvice advice(Actor actor, long id) {
        OrderDetail d = find(id, actor).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (d.status() != OrderStatus.DRAFT) {
            throw YuzplusException.conflict("order.badStatus", d.status().name());
        }
        List<LineRow> rows = lineRows(id);
        Evaluation ev = evaluate(id, d.branchId(), d.warehouseId(), d.customerId(), rows.stream().map(LineRow::request).toList(), costVisible());
        List<String> errors = ev.issues().stream().filter(i -> i.level() == IssueLevel.ERROR).map(OrderIssue::message).toList();
        OrderModels.AdviceOutcome outcome = !errors.isEmpty() || rows.isEmpty() ? OrderModels.AdviceOutcome.BLOCKED
                : ev.level() == null ? OrderModels.AdviceOutcome.READY : OrderModels.AdviceOutcome.APPROVAL;
        return new OrderModels.SubmitAdvice(outcome, ev.level(), ev.level() == null ? null : approver(ev.level()), ev.approvalReasons(),
                errors, ev.total().toString(), ev.belowCost());
    }

    /**
     * Yuborish: xato bo'lsa — yuborilmaydi; tasdiq sababi bo'lsa — «Tasdiqlashda», aks holda — «Navbatda». Narx muzlatiladi.
     * TK-9: tannarxdan past qator boʻlsa — sabab majburiy (server tekshiradi), «Boshqa» — izoh bilan; aks holda sabab eʼtiborsiz.
     */
    @Transactional
    OrderStatus submit(Actor actor, long id, OrderModels.BelowCostReason belowCostReason, String belowCostNote) {
        Head h = lock(id, actor);
        requireStatus(h, OrderStatus.DRAFT);
        lockCredit(h.branchId(), h.customerId());
        List<LineRow> rows = lineRows(id);
        Evaluation ev = evaluate(id, h.branchId(), h.warehouseId(), h.customerId(),
                rows.stream().map(LineRow::request).toList());
        if (ev.hasErrors()) {
            OrderIssue first = ev.issues().stream().filter(i -> i.level() == IssueLevel.ERROR).findFirst().orElseThrow();
            throw YuzplusException.badRequest("order.hasErrors", first.message());
        }
        String note = blankToNull(belowCostNote);
        if (ev.belowCost()) {
            if (belowCostReason == null) {
                throw YuzplusException.badRequest("order.belowCostReasonRequired");
            }
            if (belowCostReason == OrderModels.BelowCostReason.OTHER && note == null) {
                throw YuzplusException.badRequest("order.belowCostNoteRequired");
            }
        } else {
            belowCostReason = null;
            note = null;
        }
        List<String> reasons = new ArrayList<>();
        for (OrderIssue i : ev.issues()) {
            if (i.level() == IssueLevel.APPROVAL) {
                reasons.add("order.belowCost".equals(i.code()) ? uz.yuzplus.shared.text.CostReasons.mark(i.message()) : i.message());
            }
        }
        if (ev.belowCost()) {
            String label = texts.get("belowCostReason." + belowCostReason.name());
            reasons.add(note == null ? texts.get("issue.order.belowCostWhy", label) : texts.get("issue.order.belowCostWhyNote", label, note));
        }
        // Narxni muzlatish: qatorlar hali qoralamada — yangilanadi, keyin holat o'zgaradi.
        for (LineRow r : rows) {
            Quote q = ev.quotes().get(r.productId());
            jdbc.sql("UPDATE sales_order_line SET price = :p, list_price = :lp, price_type_id = :t WHERE id = :id")
                    .param("p", discounted(q.price(), ev.discount(r.productId())).amount())
                    .param("lp", q.price().amount())
                    .param("t", q.priceTypeId())
                    .param("id", r.id())
                    .update();
        }
        OrderStatus next = ev.level() == null ? OrderStatus.QUEUED : OrderStatus.PENDING_APPROVAL;
        if (next == OrderStatus.QUEUED) {
            reserve(h, rows, ev);
        }
        jdbc.sql("""
                UPDATE sales_order SET status = :s, total = :t, approval_level = :lvl, approval_reasons = :rs, submitted_at = now(), approval_debt = :debt,
                       below_cost_reason = :bcr, below_cost_note = :bcn, approval_level_other = :lvlo,
                       queued_at = CASE WHEN :s = 'QUEUED' THEN now() ELSE NULL END, decided_by = NULL, decided_at = NULL, decision_reason = NULL,
                       status_changed_at = now(), updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("s", next.name())
                .param("t", ev.total().amount())
                .param("lvl", ev.level() == null ? null : ev.level().name())
                .param("rs", ev.level() == null ? null : String.join("\n", reasons))
                .param("bcr", belowCostReason == null ? null : belowCostReason.name())
                .param("bcn", note)
                .param("lvlo", ev.levelOther() == null ? null : ev.levelOther().name())
                // NQ: toʻxtatish sababi «Qarz limiti oshgan» — tasdiqqa limit yoki muddati oʻtgan qarz sababli tushganda
                .param("debt", ev.level() != null && ev.issues().stream()
                        .anyMatch(i -> i.level() == IssueLevel.APPROVAL && ("order.overLimit".equals(i.code()) || "order.overdue".equals(i.code()))))
                .param("id", id)
                .update();
        Map<String, Object> after = new java.util.LinkedHashMap<>(Map.of("status", next.name(), "total", ev.total().toString()));
        if (belowCostReason != null) {
            after.put("belowCostReason", belowCostReason.name());
            if (note != null) {
                after.put("belowCostNote", note);
            }
        }
        audit.record(AuditEntry.of("order.submit", "sales_order", id).change(Map.of("status", OrderStatus.DRAFT.name()), after));
        if (next == OrderStatus.PENDING_APPROVAL) {
            List<String> shown = uz.yuzplus.shared.text.CostReasons.display(reasons, true, texts);
            // Tasdiqlovchiga bildirishnoma: Direktor darajasi — faqat approvals.director, aks holda approvals.branch (Direktor ham ko'radi)
            String permission = ev.level() == ApprovalLevel.DIRECTOR ? "approvals.director" : "approvals.branch";
            Notifications.Message m = notifications.message("order.approval", "order.approval", "/orders?open=" + id,
                    "order.approval:" + id + ":" + clock.millis(), h.number(), String.join("; ", shown));
            notifications.notify(permission, h.branchId(), List.of(), m);
            if (ev.level() != ApprovalLevel.DIRECTOR) {
                notifications.notify("approvals.director", h.branchId(), List.of(), m);
            }
            if (ev.belowCost()) {
                // TK-9: Bosh administrator ham tasdiqlaydi
                notifications.notify("approvals.belowCost", h.branchId(), List.of(), m);
            }
            // V5-5: Telegram bogʻlagan tasdiqlovchilarga — inline «Tasdiqlash / Rad etish» (tranzaksiya yakunlangach)
            long submission = submission(id).orElseThrow();
            telegram.ifAvailable(tg -> tg.approvalRequest(id, h.branchId(), submission,
                    ev.belowCost() ? List.of("approvals.director", "approvals.belowCost")
                            : ev.level() == ApprovalLevel.DIRECTOR ? List.of("approvals.director") : List.of("approvals.branch", "approvals.director"),
                    telegramText(id, shown)));
        }
        return next;
    }

    /** Tasdiq darajasi: (daraja, tannarxdan pastmi, boshqa sabablar darajasi). */
    private record Decision(ApprovalLevel level, boolean belowCost, ApprovalLevel other) {}

    private Decision decision(long id) {
        return jdbc.sql("SELECT approval_level, below_cost_reason, approval_level_other FROM sales_order WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Decision(ApprovalLevel.valueOf(rs.getString("approval_level")), rs.getString("below_cost_reason") != null,
                        rs.getString("approval_level_other") == null ? null : ApprovalLevel.valueOf(rs.getString("approval_level_other"))))
                .single();
    }

    /**
     * Kim tasdiqlay oladi: Direktor darajasi — approvals.director; TK-9 tannarxdan past sotuv — yana approvals.belowCost (Bosh admin),
     * agar boshqa sabablar Direktor darajasida boʻlmasa (Filial rahbari darajasidagi sabab — approvals.branch ham kerak).
     */
    static boolean canDecide(ApprovalLevel level, boolean belowCost, ApprovalLevel other, boolean branchRight, boolean directorRight,
            boolean belowCostRight) {
        if (directorRight) {
            return true;
        }
        if (belowCost) {
            return belowCostRight && (other == null || (other == ApprovalLevel.BRANCH && branchRight));
        }
        return level != ApprovalLevel.DIRECTOR && branchRight;
    }

    @Transactional
    void approve(Actor actor, long id, boolean branchRight, boolean directorRight, boolean belowCostRight) {
        Head h = lock(id, actor);
        requireStatus(h, OrderStatus.PENDING_APPROVAL);
        Decision dc = decision(id);
        ApprovalLevel level = dc.level();
        if (!canDecide(level, dc.belowCost(), dc.other(), branchRight, directorRight, belowCostRight)) {
            throw YuzplusException.forbidden(level == ApprovalLevel.DIRECTOR ? "order.directorOnly" : "order.approveForbidden");
        }
        lockCredit(h.branchId(), h.customerId());
        List<LineRow> rows = lineRows(id);
        // Boshqa tasdiq kutayotganlar hisobga olinmaydi — ular oʻz tasdigʻida shu buyurtma bilan birga tekshiriladi
        Evaluation ev = evaluate(id, h.branchId(), h.warehouseId(), h.customerId(), rows.stream().map(LineRow::request).toList(), true, false);
        // TK-9: tasdiqda FEFO qayta tanlanadi — yangi rejada tannarxdan past chiqsa (yuborishda boʻlmagan), Direktorsiz oʻtmasin
        if (ev.belowCost() && !dc.belowCost()) {
            throw YuzplusException.conflict("order.costChanged");
        }
        // Yuborilgandan keyin daraja oshgan bo'lsa (qarz, muddati o'tgan qarz) — tasdiqlovchi huquqi yangi daraja bo'yicha
        ApprovalLevel nowOther = max(dc.other(), ev.levelOther());
        ApprovalLevel nowLevel = dc.belowCost() ? ApprovalLevel.DIRECTOR : max(level, ev.levelOther());
        if (!canDecide(nowLevel, dc.belowCost(), nowOther, branchRight, directorRight, belowCostRight)) {
            throw YuzplusException.conflict("order.levelChanged");
        }
        reserve(h, rows, ev);
        jdbc.sql("""
                UPDATE sales_order SET status = 'QUEUED', decided_by = :by, decided_at = now(), queued_at = now(), status_changed_at = now(),
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.approve", "sales_order", id).change(Map.of("status", OrderStatus.PENDING_APPROVAL.name()),
                Map.of("status", OrderStatus.QUEUED.name(), "level", level.name())));
        notifyAuthor(h, actor, notifications.message("order.approved", "order.approved", "/orders?open=" + id,
                "order.approved:" + id + ":" + clock.millis(), h.number()));
    }

    @Transactional
    void reject(Actor actor, long id, String reason, boolean branchRight, boolean directorRight, boolean belowCostRight) {
        Head h = lock(id, actor);
        requireStatus(h, OrderStatus.PENDING_APPROVAL);
        Decision dc = decision(id);
        ApprovalLevel level = dc.level();
        if (!canDecide(level, dc.belowCost(), dc.other(), branchRight, directorRight, belowCostRight)) {
            throw YuzplusException.forbidden(level == ApprovalLevel.DIRECTOR ? "order.directorOnly" : "order.approveForbidden");
        }
        jdbc.sql("""
                UPDATE sales_order SET status = 'REJECTED', decided_by = :by, decided_at = now(), decision_reason = :r, status_changed_at = now(),
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", reason.strip())
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.reject", "sales_order", id).withReason(reason.strip()));
        notifyAuthor(h, actor, notifications.message("order.rejected", "order.rejected", "/orders?open=" + id,
                "order.rejected:" + id + ":" + clock.millis(), h.number(), reason.strip()));
    }

    /** V5-5 Telegram xabari: buyurtma, mijoz, summa, sabab(lar) — raqamlar bilan (tasdiq sabablari matni). */
    private String telegramText(long id, List<String> reasons) {
        record T(String number, String customer, java.math.BigDecimal total) {}
        T t = jdbc.sql("""
                SELECT o.number, c.name AS customer, o.total FROM sales_order o JOIN counterparty c ON c.id = o.customer_id WHERE o.id = :id""")
                .param("id", id).query(T.class).single();
        return "⚠️ Tasdiq kerak\n" + t.number() + " · " + t.customer() + " · " + new uz.yuzplus.shared.money.Money(t.total()).format() + " soʻm"
                + "\nSabab: " + String.join("; ", reasons);
    }

    /** V5-5: Telegram tugmasidan — joriy xodim (SecurityContext) ruxsatlari bilan, API bilan bir xil yoʻl. */
    @Transactional
    void approveFromTelegram(Actor actor, long id, long submission, java.util.Set<String> permissions) {
        requireSubmission(actor, id, submission);
        approve(actor, id, permissions.contains("approvals.branch"), permissions.contains("approvals.director"),
                permissions.contains("approvals.belowCost"));
    }

    @Transactional
    void rejectFromTelegram(Actor actor, long id, String reason, long submission, java.util.Set<String> permissions) {
        requireSubmission(actor, id, submission);
        reject(actor, id, reason, permissions.contains("approvals.branch"), permissions.contains("approvals.director"),
                permissions.contains("approvals.belowCost"));
    }

    /** Yuborilish belgisi: {@code submitted_at} mikrosekundda (bazadagi aniqlik, yaxlitlashsiz); yuborilmagan boʻlsa — boʻsh. */
    private java.util.Optional<Long> submission(long id) {
        return jdbc.sql("""
                SELECT CAST(extract(epoch FROM submitted_at) * 1000000 AS BIGINT) FROM sales_order WHERE id = :id AND submitted_at IS NOT NULL""")
                .param("id", id).query(Long.class).optional();
    }

    /** Qator qulflangach: tugma aynan joriy yuborilishga tegishli boʻlsin (qulf tranzaksiya oxirigacha turadi). */
    private void requireSubmission(Actor actor, long id, long expected) {
        requireStatus(lock(id, actor), OrderStatus.PENDING_APPROVAL);
        if (submission(id).filter(s -> s == expected).isEmpty()) {
            throw YuzplusException.conflict("telegram.orderChanged");
        }
    }

    /** Muallifga (o'zi qaror qilmagan bo'lsa) — bildirishnoma; ruxsat kaliti yo'q, faqat aniq xodim. */
    private void notifyAuthor(Head h, Actor actor, Notifications.Message m) {
        if (h.createdBy() != actor.employeeId()) {
            notifications.notify("-", h.branchId(), List.of(h.createdBy()), m);
        }
    }

    /** Qoralamaga qaytarish — faqat «Tasdiqlashda» holatidan (SPEC 5.2): muallif yoki tasdiqlovchi. */
    @Transactional
    void returnToDraft(Actor actor, long id, boolean approver) {
        Head h = lock(id, actor);
        requireStatus(h, OrderStatus.PENDING_APPROVAL);
        if (!approver && h.createdBy() != actor.employeeId()) {
            throw YuzplusException.forbidden("order.notOwner");
        }
        jdbc.sql("""
                UPDATE sales_order SET status = 'DRAFT', approval_level = NULL, approval_reasons = NULL, submitted_at = NULL,
                       below_cost_reason = NULL, below_cost_note = NULL, approval_level_other = NULL,
                       status_changed_at = now(), updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.returnToDraft", "sales_order", id));
        telegram.ifAvailable(tg -> tg.approvalClosed(id, h.number() + "\n" + texts.get("telegram.orderReturned")));
    }

    /**
     * Bekor qilish (SPEC 5.2): Qoralama / Tasdiqlashda — muallif (orders.cancel) yoki boshqaruvchi (orders.manage);
     * Navbatda … Yuklanmoqda — orders.cancelPick (Filial rahbari, Direktor, Ombor mudiri). «Yo'lda» va keyin — yo'q.
     */
    @Transactional
    void cancel(Actor actor, long id, String reason, boolean canCancelOwn, boolean manage, boolean cancelPick) {
        Head h = lock(id, actor);
        boolean early = h.status() == OrderStatus.DRAFT || h.status() == OrderStatus.PENDING_APPROVAL;
        if (early) {
            if (!manage && !(canCancelOwn && h.createdBy() == actor.employeeId())) {
                throw YuzplusException.forbidden("order.notOwner");
            }
        } else if (CANCEL_BY_WAREHOUSE.contains(h.status())) {
            if (!cancelPick) {
                throw YuzplusException.forbidden("order.cancelForbidden");
            }
        } else {
            throw YuzplusException.conflict("order.cannotCancel", h.status().name());
        }
        reservations.release(DOC_TYPE, id);
        // Yig'ilgan tovar saqlash zonasiga qaytadi (SPEC 5.2): Jo'natish → olingan zona (sof yig'ilgan miqdor).
        List<StockLedger.Move> back = netPicked(id).stream()
                .flatMap(n -> java.util.stream.Stream.of(StockLedger.Move.out(n.shippingZone(), n.batchId(), n.qty()),
                        StockLedger.Move.in(n.storageZone(), n.batchId(), n.qty())))
                .toList();
        stock.post(new StockLedger.DocRef(DOC_TYPE, id, h.number()), back);
        // Kodlar qoldiqdan keyin (kirimni bekor qilish bilan bir xil tartib: qoldiq → reyestr)
        OrderMarking.releaseCodes(jdbc, markingCodes, id, actor.employeeId(), reason.strip());
        jdbc.sql("""
                UPDATE sales_order SET status = 'CANCELLED', cancelled_by = :by, cancelled_at = now(), cancel_reason = :r, status_changed_at = now(),
                       updated_at = now(), version = version + 1 WHERE id = :id""")
                .param("by", actor.employeeId())
                .param("r", reason.strip())
                .param("id", id)
                .update();
        events.publishEvent(new uz.yuzplus.sales.OrderCancelled(id, h.number(), reason.strip()));
        audit.record(AuditEntry.of("order.cancel", "sales_order", id)
                .change(Map.of("status", h.status().name()), Map.of("status", OrderStatus.CANCELLED.name())).withReason(reason.strip()));
        if (h.status() == OrderStatus.PENDING_APPROVAL) {
            telegram.ifAvailable(tg -> tg.approvalClosed(id, h.number() + "\n" + texts.get("telegram.orderCancelled")));
        }
    }

    /** Sof yig'ilgan (yig'ilgan − qaytarilgan): saqlash zonasi, jo'natish zonasi, partiya, miqdor. */
    record NetPick(long storageZone, long shippingZone, long batchId, int qty) {}

    List<NetPick> netPicked(long orderId) {
        return jdbc.sql("""
                SELECT storage_zone, shipping_zone, batch_id, sum(qty) AS qty FROM (
                    SELECT from_zone_id AS storage_zone, to_zone_id AS shipping_zone, batch_id, qty FROM sales_order_pick WHERE order_id = :id
                    UNION ALL
                    SELECT to_zone_id, from_zone_id, batch_id, -qty FROM sales_order_pick_return WHERE order_id = :id) t
                GROUP BY storage_zone, shipping_zone, batch_id HAVING sum(qty) > 0 ORDER BY storage_zone, batch_id""")
                .param("id", orderId)
                .query(NetPick.class)
                .list();
    }

    /** Qator bo'yicha sof yig'ilgan (yig'ilgan − shu qatordan qaytarilgan): «Yig'ishga qaytarish» tanlangan qatorlar uchun (SPEC 188). */
    record LinePick(long lineId, long storageZone, long shippingZone, long batchId, int qty) {}

    List<LinePick> netPickedByLine(long orderId) {
        return jdbc.sql("""
                SELECT line_id, storage_zone, shipping_zone, batch_id, sum(qty) AS qty FROM (
                    SELECT line_id, from_zone_id AS storage_zone, to_zone_id AS shipping_zone, batch_id, qty FROM sales_order_pick WHERE order_id = :id
                    UNION ALL
                    SELECT line_id, to_zone_id, from_zone_id, batch_id, -qty FROM sales_order_pick_return WHERE order_id = :id AND line_id IS NOT NULL) t
                GROUP BY line_id, storage_zone, shipping_zone, batch_id HAVING sum(qty) > 0 ORDER BY line_id, storage_zone, batch_id""")
                .param("id", orderId)
                .query(LinePick.class)
                .list();
    }

    /** FEFO zahira (SPEC 6-7): «Navbatda»ga o'tishda — sotuvga ochiq zona va mijozning minimal yaroqlilik talabi bilan. */
    void reserveAgain(long orderId) {
        reserveAgain(orderId, null);
    }

    /** Faqat tanlangan qatorlarga (null — barchasiga) zahira qayta qo'yiladi. */
    void reserveAgain(long orderId, java.util.Set<Long> onlyLines) {
        Head h = jdbc.sql("SELECT id, number, branch_id, warehouse_id, customer_id, status, created_by FROM sales_order WHERE id = :id")
                .param("id", orderId)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("warehouse_id"),
                        rs.getLong("customer_id"), OrderStatus.valueOf(rs.getString("status")), rs.getLong("created_by")))
                .single();
        List<LineRow> rows = lineRows(orderId).stream().filter(r -> onlyLines == null || onlyLines.contains(r.id())).toList();
        List<StockReservations.Allocation> got = reserve(h, rows, evaluate(orderId, h.branchId(), h.warehouseId(), h.customerId(),
                rows.stream().map(LineRow::request).toList()));
        // TK-9: qayta zahira boshqa (qimmatroq) partiyaga tushsa — muzlatilgan narx tannarxdan past boʻlmasin
        Map<Long, Set<Long>> batches = new HashMap<>();
        for (StockReservations.Allocation a : got) {
            batches.computeIfAbsent(a.lineId(), k -> new HashSet<>()).add(a.batchId());
        }
        requireBatchesNotBelowCost(orderId, batches, "order.reserveBelowCost");
    }

    /**
     * TK-9: buyurtma narxi muzlatilgandan keyin partiya almashsa (teruvchi boshqa partiya oldi, qayta zahira) — qator narxi (chegirmadan
     * keyin, QQS bilan) tanlangan partiya tannarxidan past boʻlmasin. Bonus partiya tekshirilmaydi; narx yozuvidagi oldindan tasdiq
     * ({@link #belowCostProducts} bilan bir xil shart) va buyurtmaning oʻzi tannarxdan past sifatida tasdiqlangan boʻlsa — qayta soʻralmaydi.
     * Past boʻlsa — rad etiladi (tannarx qiymati xabarda yoʻq), {@code code} — xato kaliti ({0} — qator raqami).
     */
    void requireBatchesNotBelowCost(long orderId, Map<Long, Set<Long>> batchesByLine, String code) {
        if (batchesByLine.isEmpty() || !features.isOn(uz.yuzplus.shared.feature.Feature.NEW_FEATURES)) {
            return;
        }
        record O(long branchId, long customerId, boolean approvedBelowCost) {}
        O o = jdbc.sql("SELECT branch_id, customer_id, below_cost_reason IS NOT NULL AS bc FROM sales_order WHERE id = :id")
                .param("id", orderId)
                .query((rs, n) -> new O(rs.getLong("branch_id"), rs.getLong("customer_id"), rs.getBoolean("bc")))
                .single();
        if (o.approvedBelowCost()) {
            return; // tannarxdan past sotuvni Direktor yoki Bosh admin tasdiqlagan
        }
        Map<Long, LineRow> rows = new HashMap<>();
        for (LineRow r : lineRows(orderId)) {
            rows.put(r.id(), r);
        }
        Map<Long, uz.yuzplus.inventory.BatchCosts.BatchCost> costs = batchCosts.costs(batchesByLine.values().stream()
                .flatMap(Set::stream).distinct().toList());
        Map<Long, List<PriceBook.BatchShare>> shares = new HashMap<>();
        batchesByLine.forEach((lineId, set) -> {
            LineRow r = rows.get(lineId);
            if (r != null) {
                set.forEach(b -> shares.computeIfAbsent(r.productId(), k -> new ArrayList<>()).add(new PriceBook.BatchShare(b, 1)));
            }
        });
        Map<Long, List<PriceBook.BatchPart>> parts = prices.batchParts(o.branchId(), terms(o.customerId(), o.branchId()).priceTypeId(),
                shares, today());
        for (Map.Entry<Long, Set<Long>> e : batchesByLine.entrySet()) {
            LineRow r = rows.get(e.getKey());
            if (r == null || r.price() == null) {
                continue;
            }
            Money price = new Money(r.price());
            BigDecimal d = pct(r.discountPct());
            for (Long b : e.getValue()) {
                uz.yuzplus.inventory.BatchCosts.BatchCost c = costs.get(b);
                if (c == null || c.bonus()) {
                    continue;
                }
                Money approved = parts.getOrDefault(r.productId(), List.of()).stream().filter(pt -> b.equals(pt.batchId()))
                        .map(PriceBook.BatchPart::approvedCost).filter(java.util.Objects::nonNull).findFirst().orElse(null);
                boolean preApproved = approved != null && d.signum() == 0 && c.cost().compareTo(approved) <= 0;
                if (price.compareTo(c.cost()) < 0 && !preApproved) {
                    throw YuzplusException.conflict(code, r.lineNo());
                }
            }
        }
    }

    /** Narx partiyalar bo'yicha (SPEC 6): FEFO rejasi — zahira qaysi partiyalardan olinsa, narx ham shulardan; qoldiq yetmagan qism — partiyasiz. */
    private Map<Long, List<PriceBook.BatchShare>> batchShares(long warehouseId, LocalDate minExpiry, List<OrderLineRequest> lines) {
        Map<Long, Integer> qty = new HashMap<>();
        for (OrderLineRequest l : lines) {
            qty.merge(l.productId(), Math.max(0, l.qty()), Integer::sum);
        }
        return batchShares(warehouseId, minExpiry, qty);
    }

    private Map<Long, List<PriceBook.BatchShare>> batchShares(long warehouseId, LocalDate minExpiry, Map<Long, Integer> qty) {
        Map<Long, List<StockReservations.Planned>> plan = reservations.plan(warehouseId, minExpiry, qty);
        Map<Long, List<PriceBook.BatchShare>> out = new HashMap<>();
        qty.forEach((productId, need) -> {
            List<PriceBook.BatchShare> list = new ArrayList<>();
            int left = need;
            for (StockReservations.Planned pl : plan.getOrDefault(productId, List.of())) {
                list.add(new PriceBook.BatchShare(pl.batchId(), pl.qty()));
                left -= pl.qty();
            }
            if (left > 0 || list.isEmpty()) {
                list.add(new PriceBook.BatchShare(null, Math.max(left, 1)));
            }
            out.put(productId, list);
        });
        return out;
    }

    private List<StockReservations.Allocation> reserve(Head h, List<LineRow> rows, Evaluation ev) {
        Terms t = terms(h.customerId(), h.branchId());
        LocalDate minExpiry = today().plusDays(t.minShelfLifeDays() == null ? 0 : t.minShelfLifeDays());
        return reservations.reserve(DOC_TYPE, h.id(), h.number(), h.warehouseId(), minExpiry, rows.stream()
                .map(r -> new StockReservations.Request(r.id(), r.productId(), r.qty(), ev.products().get(r.productId()).name()))
                .toList());
    }

    // ===== Ichki =====

    private record Head(long id, String number, long branchId, long warehouseId, long customerId, OrderStatus status, long createdBy) {}

    private Head lock(long id, Actor actor) {
        return jdbc.sql("SELECT id, number, branch_id, warehouse_id, customer_id, status, created_by FROM sales_order WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getLong("warehouse_id"),
                        rs.getLong("customer_id"), OrderStatus.valueOf(rs.getString("status")), rs.getLong("created_by")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private static void requireStatus(Head h, OrderStatus expected) {
        if (h.status() != expected) {
            throw YuzplusException.conflict(expected == OrderStatus.DRAFT ? "order.notDraft" : "order.badStatus", h.status().name());
        }
    }

    private record Place(long branchId, String branchCode) {}

    private Place place(Actor actor, long warehouseId) {
        return jdbc.sql("""
                SELECT w.branch_id, b.code FROM warehouse w JOIN branch b ON b.id = w.branch_id WHERE w.id = :w AND w.active AND b.active""")
                .param("w", warehouseId)
                .query((rs, n) -> new Place(rs.getLong("branch_id"), rs.getString("code")))
                .optional()
                .filter(p -> actor.canAccessBranch(p.branchId()))
                .orElseThrow(() -> YuzplusException.badRequest("order.warehouseUnknown"));
    }

    private static LocalDate localDate(Date d) {
        return d == null ? null : d.toLocalDate();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
