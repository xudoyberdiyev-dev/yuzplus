package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Buyurtma (BY) API shakllari. Pul — satr. */
final class OrderModels {

    private OrderModels() {}

    static final int MAX_LINES = 500;
    static final int MAX_QTY = 1_000_000;

    enum OrderStatus { DRAFT, PENDING_APPROVAL, QUEUED, PICKING, MARKING, CHECKING, DOCUMENTING, LOADING, IN_TRANSIT, DELIVERED,
        UNDELIVERED, REJECTED, CANCELLED }

    enum DeliveryType { DELIVERY, PICKUP }

    /** O10b: markirovka kodlari egasi — mijoz nomiga yoki zaxira kodlarga. */
    enum CodesOwner { CUSTOMER, RESERVE }

    record CodesOwnerRequest(@NotNull(message = "{validation.required}") CodesOwner owner) {}

    enum PaymentType { CASH, TRANSFER, ONLINE }

    /** Tasdiq darajasi (SPEC 6): limit ≤ 20% — Filial rahbari; > 20% yoki muddati o'tgan qarz 30+ kun — Direktor. */
    enum ApprovalLevel { BRANCH, DIRECTOR }

    /** Muammo darajasi: ERROR — yuborilmaydi; APPROVAL — tasdiqqa ketadi; WARNING — faqat ogohlantirish. */
    enum IssueLevel { ERROR, APPROVAL, WARNING }

    record OrderLineRequest(
            @NotNull(message = "{validation.required}") Long productId,
            @NotNull(message = "{validation.required}") @Min(1) @Max(MAX_QTY) Integer qty,
            @Schema(nullable = true, description = "Chegirma, % (0–99.99); null — mijozning standart chegirmasi")
            @DecimalMin("0") @DecimalMax("99.99") @Digits(integer = 2, fraction = 2) BigDecimal discountPct) {

        OrderLineRequest(Long productId, Integer qty) {
            this(productId, qty, null);
        }
    }

    record OrderRequest(
            @NotNull(message = "{validation.required}") Long warehouseId,
            @NotNull(message = "{validation.required}") Long customerId,
            @NotNull(message = "{validation.required}") DeliveryType deliveryType,
            @Schema(nullable = true) LocalDate deliveryDate,
            @Schema(nullable = true) @Size(max = 500) String address,
            @NotNull(message = "{validation.required}") PaymentType paymentType,
            @Schema(nullable = true) @Size(max = 500) String note,
            @NotNull(message = "{validation.required}") @Size(max = MAX_LINES) List<@Valid OrderLineRequest> lines) {}

    record OrderReasonRequest(@NotBlank(message = "{validation.required}") @Size(max = 300) String reason) {}

    /** «Yig'ishga qaytarish»: sabab va qatorlar (bo'sh yoki yo'q — butun buyurtma, SPEC 188). */
    record ReturnToPickRequest(
            @NotBlank(message = "{validation.required}") @Size(max = 300) String reason,
            @Schema(nullable = true, description = "Qaytariladigan qatorlar; bo'sh — butun buyurtma") @Size(max = 500) List<Long> lineIds) {}

    /** «N ta muammo» paneli: qator (yoki sarlavha — null) va aniq matn. */
    record OrderIssue(IssueLevel level, String code, String message, @Schema(nullable = true) Integer lineNo) {}

    /** Mijoz qatori (SPEC 5.3): narx turi, qarz, muddati o'tgan qarz, limit va qolgan limit. */
    record CustomerCredit(
            @Schema(nullable = true) String priceType,
            String debt,
            String overdue,
            int overdueDays,
            @Schema(nullable = true) String creditLimit,
            @Schema(nullable = true, description = "Qolgan limit = limit − qarz − boshqa joʻnatilmagan ochiq buyurtmalar; manfiy — limitdan oshgan")
            String limitLeft,
            @Schema(nullable = true) Integer paymentDays,
            @Schema(nullable = true) Integer minShelfLifeDays,
            boolean blocked,
            @Schema(nullable = true, description = "Nazoratdagi preparatlar litsenziyasi amal qiladi") Boolean controlledLicense) {}

    record OrderLine(
            long id,
            int lineNo,
            long productId,
            String productCode,
            String productName,
            @Schema(nullable = true) String manufacturer,
            int qty,
            @Schema(nullable = true, description = "Muzlatilgan yoki oxirgi saqlangan narx") String price,
            @Schema(nullable = true, description = "Hozirgi narx (qoralamada), chegirmadan keyin") String currentPrice,
            @Schema(description = "Chegirma, %") String discountPct,
            @Schema(nullable = true, description = "Narx turidagi narx (chegirmasiz)") String listPrice,
            @Schema(nullable = true) String amount,
            @Schema(nullable = true, description = "Summa ichidagi QQS") String vatAmount,
            @Schema(nullable = true) String priceType,
            @Schema(description = "Sotuvga mavjud qoldiq") int available,
            @Schema(nullable = true) LocalDate nearestExpiry,
            @Schema(nullable = true) Integer minQty,
            @Schema(nullable = true) Integer maxQty,
            boolean controlled,
            boolean marked,
            @Schema(description = "FEFO zahira (Navbatda va keyin)") List<ReservedBatch> reserved,
            @Schema(nullable = true, description = "Yig'ilgan (yig'ishga qaytarilgani ayirilgan); yig'ish boshlanmagan — null") Integer picked,
            @Schema(nullable = true, description = "Jo'natilgan (o'tkazilgan sotuv bo'yicha); sotuv yo'q — null") Integer shipped,
            @Schema(nullable = true, description = "Mahsulotning buyurtma omboridagi joyi (O13)") String location,
            @Schema(nullable = true, description = "TK-2: loyihada — FEFO boʻyicha birinchi sotiladigan seriya") FefoHint fefo) {

        OrderLine withReserved(List<ReservedBatch> r) {
            return new OrderLine(id, lineNo, productId, productCode, productName, manufacturer, qty, price, currentPrice, discountPct, listPrice, amount, vatAmount, priceType,
                    available, nearestExpiry, minQty, maxQty, controlled, marked, r, picked, shipped, location, fefo);
        }
    }

    /**
     * TK-2 «Muddati yaqinini avval soting»: FEFO boʻyicha birinchi seriya. {@code near} — muddati «Muddat nazorati» chegarasidan
     * ({@code expiryWarnDays}) kam qolgan: buyurtmada «avval shu seriyani soting» ogohlantirishi.
     */
    record FefoHint(String series, LocalDate expiryDate, @Schema(description = "Yaroqlilik muddatigacha qolgan kun") int daysLeft,
            @Schema(description = "Shu seriyaning boʻsh qoldigʻi (zahiradan tashqari)") int qty, boolean near) {}

    record ReservedBatch(String batch, LocalDate expiryDate, String zone, int qty) {}

    record OrderSummary(
            long id,
            String number,
            long branchId,
            String warehouse,
            long customerId,
            String customer,
            LocalDate orderDate,
            DeliveryType deliveryType,
            @Schema(nullable = true) LocalDate deliveryDate,
            PaymentType paymentType,
            OrderStatus status,
            @Schema(nullable = true) ApprovalLevel approvalLevel,
            int lines,
            String total,
            String createdBy,
            Instant createdAt,
            Instant statusChangedAt,
            @Schema(description = "«Hozir kimda» (SPEC 5.2)") String holder,
            @Schema(nullable = true, description = "Mijoz hududi") String region,
            @Schema(nullable = true, description = "Yig'ishga berilgan vaqt, daqiqa (null — «Vaqt kutilmoqda»)") Integer pickMinutes,
            @Schema(nullable = true) Instant pickStartedAt,
            @Schema(nullable = true) Instant pickFinishedAt,
            @Schema(nullable = true, description = "Ochiq (qoralama / tasdiqlashda) buyurtma mijozining kredit ogohlantirishi") CreditFlag credit,
            @Schema(nullable = true, description = "NQ: kutish va navbat holati (yoʻlga chiqmagan buyurtmalar)") OrderQueue.QueueInfo queue) {

        OrderSummary withQueue(OrderQueue.QueueInfo q) {
            return new OrderSummary(id, number, branchId, warehouse, customerId, customer, orderDate, deliveryType, deliveryDate, paymentType, status,
                    approvalLevel, lines, total, createdBy, createdAt, statusChangedAt, holder, region, pickMinutes, pickStartedAt, pickFinishedAt,
                    credit, q);
        }
    }

    /**
     * Ro'yxatdagi ⚠ belgisi (prototip Orders: issue): mijoz bloklangan, limitdan oshgan summa (shu buyurtma bilan), muddati o'tgan qarz.
     */
    record CreditFlag(boolean blocked, @Schema(nullable = true) String overLimit, @Schema(nullable = true) String overdue, int overdueDays) {}

    /** Filtr varianti: id, nomi va shu filial doirasidagi buyurtmalar soni. */
    record FilterOption(long id, String name, long count) {}

    record OrderFacets(List<FilterOption> customers, List<FilterOption> operators, List<FilterOption> regions) {}

    /** Holat yorlig'i: soni va summasi — boshqa filtrlar (holatdan tashqari) bo'yicha. */
    record StatusCount(@Schema(nullable = true, description = "null — «Hammasi»") OrderStatus status, long count, String total) {}

    record OrderPage(List<OrderSummary> items, long total, int page, int size,
            @Schema(description = "Holat yorliqlari («Hammasi» + har holat): soni va summasi") List<StatusCount> statuses,
            @Schema(description = "Filtr variantlari: mijozlar, operatorlar, hududlar (soni bilan)") OrderFacets facets) {}

    record OrderDetail(
            long id,
            String number,
            long branchId,
            long warehouseId,
            String warehouse,
            long customerId,
            String customer,
            @Schema(nullable = true) String customerTin,
            LocalDate orderDate,
            DeliveryType deliveryType,
            @Schema(nullable = true) LocalDate deliveryDate,
            @Schema(nullable = true) String address,
            PaymentType paymentType,
            @Schema(nullable = true) String note,
            OrderStatus status,
            @Schema(nullable = true) ApprovalLevel approvalLevel,
            List<String> approvalReasons,
            String total,
            @Schema(description = "Summa (chegirmasiz)") String grossTotal,
            @Schema(description = "Chegirma summasi") String discountTotal,
            @Schema(description = "Jami ichidagi QQS (qatorlar bo'yicha, narx QQS bilan)") String vatTotal,
            @Schema(description = "Qoralamada narx o'zgargan qatorlar bor") boolean priceChanged,
            CustomerCredit credit,
            List<OrderIssue> issues,
            String createdBy,
            long createdById,
            Instant createdAt,
            @Schema(nullable = true) Instant submittedAt,
            @Schema(nullable = true) String decidedBy,
            @Schema(nullable = true) Instant decidedAt,
            @Schema(nullable = true) String decisionReason,
            @Schema(nullable = true) String cancelledBy,
            @Schema(nullable = true) Instant cancelledAt,
            @Schema(nullable = true) String cancelReason,
            @Schema(nullable = true, description = "Yig'ish uchun berilgan vaqt, daqiqa") Integer pickMinutes,
            @Schema(nullable = true) Integer markMinutes,
            @Schema(nullable = true) String picker,
            @Schema(nullable = true) Instant pickStartedAt,
            @Schema(nullable = true) Instant pickFinishedAt,
            @Schema(description = "Yig'uvchi FEFO taklif qilmagan partiyani olgan") boolean fefoDeviation,
            @Schema(nullable = true, description = "Joylar soni (quti)") Integer places,
            OrderDocuments documents,
            @Schema(description = "«Hozir kimda»: buyurtma qaysi xodim yoki bosqichda (SPEC 5.2)") String holder,
            List<OrderLine> lines,
            @Schema(description = "Qator bo'yicha «Yig'ishga qaytarish»dan keyin qayta yig'iladigan qatorlar; bo'sh — barcha qatorlar (SPEC 188)")
            List<Long> repickLineIds,
            @Schema(description = "O10b: kodlar egasi (standart — to'lov turidan: Perechisleniye → mijoz, qolgani → zaxira)") CodesOwner codesOwner,
            @Schema(description = "Kodlar egasi qo'lda tanlangan") boolean codesOwnerManual,
            @Schema(description = "O26: zaxira holati — markirovkali qatorlar bo'yicha: NONE «Zaxirasiz», PARTIAL «Qisman», FULL «To'liq»")
            CodesOwners.CodesMode codesMode,
            @Schema(description = "O26: markirovkali qatorlar egasi (qator bo'yicha «Mijozga» / «Zaxiraga»)") List<CodesOwners.LineOwner> lineOwners,
            @Schema(nullable = true, description = "NQ: kutish va navbat holati (yoʻlga chiqmagan buyurtmalar)") OrderQueue.QueueInfo queue) {}

    /** Buyurtmadan yozilgan hujjatlar (SPEC 7). */
    record OrderDocuments(
            @Schema(nullable = true) String waybillNumber,
            @Schema(nullable = true) String saleNumber,
            @Schema(nullable = true) String invoiceNumber,
            @Schema(nullable = true, description = "POSTED yoki CANCELLED") String saleStatus,
            @Schema(nullable = true) String saleTotal,
            @Schema(nullable = true) String returnNumber,
            @Schema(nullable = true) String returnTotal,
            @Schema(nullable = true) String tripNumber,
            @Schema(nullable = true) String driver,
            @Schema(nullable = true) String vehicle,
            @Schema(nullable = true, description = "Sotuv hujjati (SV) id — to'lov holati uchun") Long saleId) {}

    /** Oldingi buyurtmalar (takrorlash uchun). */
    record PreviousOrder(long id, String number, LocalDate orderDate, int lines, String total,
            @Schema(description = "Birinchi 3 ta mahsulot nomi (qator tartibida)") List<String> products) {}

    /** «Mahsulot qo'shish» katalog sahifasi qatori (SPEC 5.3): mavjud qoldiq, mijoz narxi (QQS bilan), eng yaqin muddat, min/max. */
    record CatalogRow(
            long productId,
            String code,
            String name,
            @Schema(nullable = true) String manufacturer,
            int available,
            @Schema(nullable = true) String price,
            @Schema(nullable = true) LocalDate nearestExpiry,
            @Schema(nullable = true) Integer minQty,
            @Schema(nullable = true) Integer maxQty,
            boolean controlled,
            boolean marked,
            @Schema(nullable = true, description = "TK-2: FEFO boʻyicha birinchi sotiladigan seriya") FefoHint fefo) {}

    /** Katalog filtri varianti (prototip `ProductPicker`: Ishlab chiqaruvchi / Kategoriya / Davlat) — qidiruv natijasidagi soni bilan. */
    record CatalogFacet(long id, String name, long count) {}

    /** «Belgilar» filtri: markirovkali / nazoratdagi / retseptli mahsulotlar soni. */
    record CatalogFlagCounts(long marked, long controlled, long prescription,
            @Schema(description = "TK-2: muddati yaqin (expiryWarnDays) qoldigʻi bor") long nearExpiry) {}

    record CatalogFacets(List<CatalogFacet> manufacturers, List<CatalogFacet> categories, List<CatalogFacet> countries, CatalogFlagCounts flags) {}

    /** «Belgilar» filtri qiymatlari (bir nechtasi — «yoki»). */
    enum CatalogFlag { MARKED, CONTROLLED, PRESCRIPTION, NEAR_EXPIRY }

    /**
     * Katalog filtrlari (bo'sh ro'yxat — filtr yo'q). productIds — faqat shu mahsulotlar (U11: tanlangan/qoʻshilgan
     * qatorlarning qoldigʻi va muddati).
     */
    record CatalogFilter(List<Long> manufacturerIds, List<Long> categoryIds, List<Long> countryIds, List<CatalogFlag> flags,
            List<Long> productIds) {
        static final CatalogFilter NONE = new CatalogFilter(List.of(), List.of(), List.of(), List.of(), List.of());
    }

    record CatalogPage(List<CatalogRow> items, long total, int page, int size, CatalogFacets facets) {}

    record TimeRequest(
            @NotNull(message = "{validation.required}") @Min(1) @Max(600) Integer pickMinutes,
            @Schema(nullable = true) @Min(1) @Max(600) Integer markMinutes) {}

    /** Partiya tasdig'i: batchId bo'sh — «Ha, shundan oldim» (FEFO zahira); to'ldirilgan — «Boshqa partiyadan oldim». */
    record PickLineConfirm(@NotNull(message = "{validation.required}") Long lineId, @Schema(nullable = true) Long batchId) {}

    /** «Boshqa partiyadan oldim» tanlovi: partiya, muddat, bo'sh qoldiq (shu qator zahirasi bilan), FEFO zahirasidagi miqdor. */
    record PickBatch(long batchId, String number, java.time.LocalDate expiryDate, boolean bonus, int free, int reserved) {}

    record PickFinishRequest(@Schema(nullable = true) List<@Valid PickLineConfirm> lines) {}

    /** «Bugun yakunlanganlar» (Yig'uvchi, SPEC 5.4): o'zi bugun yig'ib bo'lgan buyurtmalar; vaqtida — berilgan daqiqa ichida. */
    record PickDoneItem(long id, String number, String customer, OrderStatus status, int lines, long totalQty, Instant startedAt,
            Instant finishedAt, @Schema(nullable = true) Integer minutes, boolean onTime,
            @Schema(description = "Yig'ish bosqichida yuborilgan «Muammo bor» xabarlari soni") int issues) {}

    /** TZ5-3: yigʻuvchi bosh sahifasi bitta soʻrovda — navbat va bugun yakunlanganlar (avval 2 ta soʻrov). */
    record PickPanel(List<PickQueueItem> queue, List<PickDoneItem> doneToday) {}

    /** Yig'uvchi navbati kartasi (SPEC 5.4). */
    record PickQueueItem(
            long id,
            String number,
            String customer,
            OrderStatus status,
            int lines,
            long totalQty,
            boolean marked,
            @Schema(nullable = true) Integer pickMinutes,
            @Schema(nullable = true) String picker,
            @Schema(nullable = true) Long pickerId,
            @Schema(nullable = true) Instant pickStartedAt,
            @Schema(nullable = true, description = "Berilgan vaqt tugash payti") Instant deadline,
            Instant queuedAt,
            @Schema(nullable = true, description = "Mijozning amaldagi shartnomasi (shu filial; SPEC 213)") String contract,
            @Schema(nullable = true, description = "Hisob-faktura raqami — sotuv hujjatlashtirilgan bo'lsa") String invoice,
            DeliveryType deliveryType,
            @Schema(nullable = true) java.time.LocalDate deliveryDate,
            @Schema(nullable = true, description = "Buyurtma izohi") String note,
            @Schema(nullable = true, description = "NQ: navbat holati") OrderQueue.QueueInfo queue) {

        PickQueueItem withQueue(OrderQueue.QueueInfo q) {
            return new PickQueueItem(id, number, customer, status, lines, totalQty, marked, pickMinutes, picker, pickerId, pickStartedAt, deadline,
                    queuedAt, contract, invoice, deliveryType, deliveryDate, note, q);
        }
    }

    /** Hisob-faktura (chop etish uchun, SPEC 300): summalar QQS bilan; tannarxsiz. */
    record InvoiceDoc(
            String invoiceNumber,
            String saleNumber,
            String orderNumber,
            long branchId,
            @Schema(description = "POSTED yoki CANCELLED") String status,
            LocalDate saleDate,
            @Schema(nullable = true) LocalDate dueDate,
            String customer,
            @Schema(nullable = true) String customerTin,
            @Schema(nullable = true) String address,
            PaymentType paymentType,
            String warehouse,
            @Schema(nullable = true, description = "Sotuv sanasida amaldagi shartnoma") String contract,
            String total,
            String vatTotal,
            @Schema(description = "QQSsiz qiymat") String netTotal,
            List<InvoiceLine> lines,
            @Schema(nullable = true, description = "Shartnoma sanasi") LocalDate contractDate,
            @Schema(description = "Sotuvchi rekvizitlari (filial)") InvoiceParty seller,
            @Schema(description = "Xaridor rekvizitlari") InvoiceParty buyer,
            @Schema(description = "Jami summa soʻz bilan (QQS bilan)") String totalInWords,
            @Schema(description = "Markirovka kodlari jami") long markCount,
            @Schema(description = "MXIK (IKPU) kodi boʻsh qatorlar soni — ogohlantirish uchun") int missingIkpu,
            @Schema(nullable = true, description = "Reys raqami (buyurtma reysda boʻlsa)") String tripNumber,
            @Schema(nullable = true) String vehicle,
            @Schema(nullable = true) String driver) {}

    /** HF tomoni (O11): nomi, manzili, STIR, QQS toʻlovchi reg. kodi, hisob raqami, bank, MFO, telefon. */
    record InvoiceParty(
            String name,
            @Schema(nullable = true) String address,
            @Schema(nullable = true) String tin,
            @Schema(nullable = true, description = "QQS toʻlovchi registratsiya kodi") String vatCode,
            @Schema(nullable = true, description = "Hisob raqami (r/s)") String bankAccount,
            @Schema(nullable = true) String bankName,
            @Schema(nullable = true) String mfo,
            @Schema(nullable = true) String phone) {}

    record InvoiceLine(
            String productCode,
            String productName,
            @Schema(nullable = true) String manufacturer,
            String batch,
            LocalDate expiryDate,
            int qty,
            @Schema(description = "Narx QQS bilan") String price,
            String amount,
            @Schema(description = "QQS stavkasi, %") String vatRate,
            String vatAmount,
            @Schema(description = "QQSsiz qiymat") String netAmount,
            @Schema(nullable = true, description = "MXIK (IKPU) kodi") String ikpu,
            @Schema(nullable = true, description = "Oʻlchov birligi") String unit,
            @Schema(nullable = true, description = "Oʻlchov birligi kodi") String unitCode,
            @Schema(description = "Shu qator (partiya) markirovka kodlari soni") int markCount,
            @Schema(description = "KS5: miqdor aniqligi (birlik scale, 0..3) — qty kichik birlikda (haqiqiy × 10^scale)") int qtyScale) {}

    /** V1T-2(c): qoralama maslahati natijasi. */
    enum AdviceOutcome { READY, APPROVAL, BLOCKED }

    record SubmitAdvice(AdviceOutcome outcome, @Schema(nullable = true) ApprovalLevel level,
            @Schema(nullable = true, description = "Kim tasdiqlaydi: «Filial rahbari» / «Direktor»") String approver,
            @Schema(description = "Tasdiq sabablari (limit, muddati oʻtgan qarz, chegirma …)") List<String> reasons,
            @Schema(description = "Yuborishni toʻxtatuvchi xatolar") List<String> errors, String total,
            @Schema(description = "TK-9: sotuv narxi partiya tannarxidan past qator bor — yuborishda sabab tanlanadi (tannarx qiymati berilmaydi)")
            boolean belowCost) {}

    /** TK-9: tannarxdan past sotuv sababi — muddati yaqin, aksiya, doimiy mijoz, boshqa (izoh majburiy). */
    enum BelowCostReason { NEAR_EXPIRY, PROMO, REGULAR, OTHER }

    /** Yuborish (ixtiyoriy tana): tannarxdan past qator boʻlsa — sabab majburiy, «Boshqa» boʻlsa — izoh ham. */
    record SubmitRequest(@Schema(nullable = true) BelowCostReason belowCostReason,
            @Schema(nullable = true) @Size(max = 300) String belowCostNote) {}

    record CheckRequest(
            @NotNull(message = "{validation.required}") @Size(min = 1, max = MAX_LINES) List<Long> checkedLines,
            @NotNull(message = "{validation.required}") @Min(1) @Max(10_000) Integer places) {}

    /** Buyurtma tarixi (audit): kim, qachon, nima qildi. */
    record OrderHistoryEvent(Instant at, @Schema(nullable = true) String employee, String action, @Schema(nullable = true) String reason) {}
}
