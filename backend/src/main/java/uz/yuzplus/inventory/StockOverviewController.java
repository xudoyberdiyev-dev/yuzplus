package uz.yuzplus.inventory;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.text.SearchText;

/**
 * Qoldiqlar ekrani (prototip «Stock»): mahsulot bo'yicha jamlanma (jami / band / mavjud / yopiq / jo'natish zonasida, partiyalar,
 * eng yaqin yaroqlilik, tannarx va sotuv narxida summa, oxirgi kirim) hamda kartalar va filtr variantlari (soni bilan).
 * «Yopiq» — Qabul, Karantin zonalari va muddati o'tgan partiyalar; «Mavjud» — sotuvga ochiq zonada, muddati o'tmagan, band qilinmagan.
 */
@RestController
@RequestMapping("/api/stock")
@Tag(name = "stock", description = "Qoldiqlar")
class StockOverviewController {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    /** Muddat nazorati chegarasi (sidebar nishoni bilan bir xil). */

    enum ExpiryBucket { EXPIRED, D0_30, D31_60, D61_90, D90_PLUS }

    enum StockState { HAS, ZERO, ALL_RESERVED }

    enum StockFlag { MARKED, CONTROLLED, PRESCRIPTION, BONUS }

    enum ProductSort { NAME, CODE, TOTAL, AVAILABLE, RESERVED, BATCHES, NEAREST_EXPIRY, COST_SUM, SALE_SUM, LAST_IN }

    record ProductStockRow(
            long productId,
            String code,
            String name,
            @Schema(nullable = true) String manufacturer,
            @Schema(nullable = true) String category,
            @Schema(nullable = true) String country,
            String unit,
            int total,
            int reserved,
            int available,
            @Schema(description = "Qabul, Karantin va muddati o'tgan") int closed,
            int shipping,
            int batches,
            @Schema(nullable = true) LocalDate nearestExpiry,
            @Schema(nullable = true, description = "Eng yaqin yaroqlilikka qolgan kun (manfiy — o'tgan)") Long nearestDays,
            @Schema(nullable = true, description = "Faqat prices.cost ruxsati bilan") String costSum,
            @Schema(description = "Bazaviy narx turida (partiya narxi, bo'lmasa mahsulot narxi), QQS bilan") String saleSum,
            @Schema(nullable = true) LocalDate lastIn,
            @Schema(nullable = true) String supplyBy,
            boolean marked,
            boolean controlled,
            boolean prescription,
            @Schema(description = "Qoldiqda bonus partiya bor") boolean bonus,
            @Schema(nullable = true, description = "Ombordagi joyi (O13; qoldiq bor omborlar bo'yicha, vergul bilan)") String location) {}

    record ProductStockPage(
            List<ProductStockRow> items,
            long total,
            int page,
            int size,
            @Schema(description = "Filtr bo'yicha jami (sahifadagi emas)") long totalQty,
            long availableQty,
            @Schema(nullable = true) String costSum,
            String saleSum) {}

    record Facet(@Schema(description = "0 — belgilanmagan (masalan, boshlang'ich qoldiq: yetkazib beruvchi yo'q)") long id,
            @Schema(nullable = true) String name, long count) {}

    record CodeCount(String code, long count) {}

    record StockSummary(
            @Schema(description = "Qoldig'i bor mahsulotlar") long products,
            @Schema(nullable = true, description = "Tannarxda qoldiq — faqat prices.cost") String value,
            @Schema(description = "0–90 kun ichida tugaydigan partiyalar") long near,
            long expired,
            @Schema(description = "Karantindagi partiyalar") long quarantine,
            @Schema(description = "Yo'lda (OK va FS jo'natilgan, qabul qilinmagan + hal qilinmagan kamomad) — dona") long transitQty,
            long transitDocs,
            @Schema(description = "Variantlar soni — partiya × zona qatorlari, filial doirasida") List<Facet> warehouses,
            List<Facet> manufacturers,
            List<Facet> categories,
            List<Facet> countries,
            List<Facet> supplyBy,
            List<Facet> suppliers,
            List<CodeCount> zoneTypes,
            List<CodeCount> expiry) {}

    record TreeNode(
            @Schema(description = "BRANCH, WAREHOUSE yoki ZONE") String level,
            long branchId,
            String branch,
            @Schema(nullable = true) Long warehouseId,
            @Schema(nullable = true) String warehouse,
            @Schema(nullable = true) Long zoneId,
            @Schema(nullable = true) String zone,
            @Schema(nullable = true) ZoneType zoneType,
            @Schema(description = "Turli mahsulotlar soni") long products,
            long qty,
            @Schema(nullable = true, description = "Tannarxda — faqat prices.cost") String value) {}

    record TransitRow(
            @Schema(description = "OK — ombor ko'chirishi, FS — filiallararo savdo") String kind,
            long docId,
            String number,
            String fromBranch,
            String fromWarehouse,
            String toBranch,
            String toWarehouse,
            long productId,
            String productName,
            String batchNumber,
            @Schema(description = "Yo'ldagi (yoki kamomad bo'lsa — hal qilinmagan) miqdor") long qty,
            @Schema(nullable = true, description = "Tannarxda — faqat prices.cost") String value,
            @Schema(description = "Qabul qilingan, lekin yetishmagan va hal qilinmagan miqdor") boolean shortage,
            @Schema(nullable = true) OffsetDateTime sentAt) {}

    record BatchMove(OffsetDateTime occurredAt, String docType, long docId, String docNumber, int qty,
            @Schema(description = "Shu partiya × zona qoldig'i harakatdan keyin") long balance) {}

    record BatchCard(
            long productId,
            String productName,
            boolean marked,
            long batchId,
            String batchNumber,
            boolean bonus,
            long zoneId,
            String zone,
            ZoneType zoneType,
            String warehouse,
            String branch,
            @Schema(nullable = true) LocalDate producedOn,
            LocalDate expiryDate,
            boolean expired,
            long qty,
            long reserved,
            long available,
            long closed,
            @Schema(nullable = true, description = "Birlik tannarxi — faqat prices.cost") String cost,
            @Schema(nullable = true) Long receiptId,
            @Schema(nullable = true) String receiptNumber,
            @Schema(nullable = true) LocalDate receiptDate,
            @Schema(nullable = true) String supplier,
            List<BatchMove> moves) {}

    private final JdbcClient jdbc;
    private final CurrentActor currentActor;
    private final Clock clock;

    private final SystemSettings settings;

    StockOverviewController(JdbcClient jdbc, CurrentActor currentActor, Clock clock, SystemSettings settings) {
        this.settings = settings;
        this.jdbc = jdbc;
        this.currentActor = currentActor;
        this.clock = clock;
    }

    @GetMapping("/products")
    @PreAuthorize("hasAuthority('stock.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Qoldiqlar — mahsulot bo'yicha", description = "Partiya filtrlari (ombor, zona, muddat, yetkazib beruvchi, bonus) "
            + "jamlanadigan qatorlarni tanlaydi; mahsulot filtrlari — mahsulotni. stock=ZERO — qoldig'i yo'q faol mahsulotlar.")
    ProductStockPage products(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) List<Long> warehouseId,
            @Parameter(description = "Aniq zona (ombor daraxtidan tanlangan)") @RequestParam(required = false) List<Long> zoneId,
            @RequestParam(required = false) List<ZoneType> zoneType,
            @RequestParam(required = false) List<ExpiryBucket> expiry,
            @RequestParam(required = false) List<StockState> stock,
            @RequestParam(required = false) List<Long> manufacturerId,
            @RequestParam(required = false) List<Long> categoryId,
            @Parameter(description = "0 — davlati belgilanmagan") @RequestParam(required = false) List<Long> countryId,
            @Parameter(description = "0 — ta'minot mas'uli belgilanmagan") @RequestParam(required = false) List<Long> supplyEmployeeId,
            @Parameter(description = "0 — yetkazib beruvchisiz (boshlang'ich qoldiq va b.)") @RequestParam(required = false) List<Long> supplierId,
            @RequestParam(required = false) List<StockFlag> flag,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) ProductSort sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            Authentication auth) {
        Actor actor = actor();
        boolean showCost = showCost(auth);
        LocalDate today = today();
        Filter fl = filter(actor, today, branchId, warehouseId, zoneId, zoneType, expiry, manufacturerId, categoryId, countryId, supplyEmployeeId, supplierId, flag, q);
        Map<String, Object> params = fl.params();
        StringBuilder w = fl.w();
        StringBuilder pw = fl.pw();
        List<String> st = new ArrayList<>();
        boolean zero = stock != null && stock.contains(StockState.ZERO);
        if (stock == null || stock.isEmpty() || stock.contains(StockState.HAS)) {
            st.add("a.product_id IS NOT NULL");
        }
        if (stock != null && stock.contains(StockState.ALL_RESERVED)) {
            st.add("(a.product_id IS NOT NULL AND a.available = 0 AND a.reserved > 0)");
        }
        if (zero) {
            st.add("(a.product_id IS NULL AND p.active)");
        }
        String base = cte(w) + """
                , agg AS (
                    SELECT product_id, sum(qty) AS total, sum(res) AS reserved,
                           sum(CASE WHEN sellable AND NOT expired THEN qty - res ELSE 0 END) AS available,
                           sum(CASE WHEN zone_type IN ('RECEIVING', 'QUARANTINE') OR expired THEN qty ELSE 0 END) AS closed,
                           sum(CASE WHEN zone_type = 'SHIPPING' AND NOT expired THEN qty ELSE 0 END) AS shipping,
                           count(DISTINCT batch_id) AS batches, min(expiry_date) AS nearest,
                           sum(yuzplus_scaled_amount(cost, qty, qscale)) AS cost_sum, coalesce(sum(yuzplus_scaled_amount(sale_price, qty, qscale)), 0) AS sale_sum,
                           max(receipt_date) AS last_in, bool_or(bonus) AS bonus
                    FROM bal GROUP BY product_id)
                """;
        String from = " FROM product p LEFT JOIN agg a ON a.product_id = p.id"
                + " LEFT JOIN manufacturer m ON m.id = p.manufacturer_id LEFT JOIN category c ON c.id = p.category_id"
                + " LEFT JOIN country co ON co.id = p.country_id JOIN unit u ON u.id = p.unit_id"
                + " LEFT JOIN employee se ON se.id = p.supply_employee_id"
                + " WHERE (" + String.join(" OR ", st) + ")" + pw;
        record Totals(long total, long totalQty, long availableQty, BigDecimal costSum, BigDecimal saleSum) {}
        Totals totals = jdbc.sql(base + "SELECT count(*) AS total, coalesce(sum(a.total), 0) AS total_qty, coalesce(sum(a.available), 0) AS available_qty,"
                        + " coalesce(sum(a.cost_sum), 0) AS cost_sum, coalesce(sum(a.sale_sum), 0) AS sale_sum" + from)
                .params(params)
                .query(Totals.class)
                .single();
        int safePage = Math.max(page, 0);
        int safeSize = Math.clamp(size, 1, 200);
        List<ProductStockRow> items = jdbc.sql(base + """
                SELECT p.id, p.code, p.name, m.name AS manufacturer, c.name AS category, co.name AS country,
                       coalesce(u.short_name, u.name) AS unit, coalesce(a.total, 0) AS total, coalesce(a.reserved, 0) AS reserved,
                       coalesce(a.available, 0) AS available, coalesce(a.closed, 0) AS closed, coalesce(a.shipping, 0) AS shipping,
                       coalesce(a.batches, 0) AS batches, a.nearest, coalesce(a.cost_sum, 0) AS cost_sum, coalesce(a.sale_sum, 0) AS sale_sum,
                       a.last_in, se.full_name AS supply_by, p.marked, p.controlled, p.prescription, coalesce(a.bonus, false) AS bonus,
                       (SELECT string_agg(DISTINCT l.location, ', ') FROM product_location l WHERE l.product_id = p.id
                          AND l.warehouse_id IN (SELECT b2.warehouse_id FROM bal b2 WHERE b2.product_id = p.id)) AS location
                """ + from + " ORDER BY " + orderBy(visibleSort(sort, showCost), visibleSort(sort, showCost) == sort && desc) + ", p.id LIMIT :l OFFSET :o")
                .params(params)
                .param("l", safeSize)
                .param("o", (long) safePage * safeSize)
                .query((rs, n) -> {
                    Date nearest = rs.getDate("nearest");
                    Date lastIn = rs.getDate("last_in");
                    LocalDate ne = nearest == null ? null : nearest.toLocalDate();
                    return new ProductStockRow(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("manufacturer"),
                            rs.getString("category"), rs.getString("country"), rs.getString("unit"), rs.getInt("total"), rs.getInt("reserved"),
                            rs.getInt("available"), rs.getInt("closed"), rs.getInt("shipping"), rs.getInt("batches"), ne,
                            ne == null ? null : ChronoUnit.DAYS.between(today, ne),
                            showCost ? new Money(rs.getBigDecimal("cost_sum")).toString() : null,
                            new Money(rs.getBigDecimal("sale_sum")).toString(), lastIn == null ? null : lastIn.toLocalDate(),
                            rs.getString("supply_by"), rs.getBoolean("marked"), rs.getBoolean("controlled"), rs.getBoolean("prescription"),
                            rs.getBoolean("bonus"), rs.getString("location"));
                })
                .list();
        return new ProductStockPage(items, totals.total(), safePage, safeSize, totals.totalQty(), totals.availableQty(),
                showCost ? new Money(totals.costSum()).toString() : null, new Money(totals.saleSum()).toString());
    }

    /** Prototip Stock «Partiya bo'yicha» ustunlari uchun saralash. Standart — yaroqlilik (FEFO). */
    enum BatchSort { EXPIRY, NAME, CODE, WAREHOUSE, QTY, AVAILABLE, COST_SUM, SALE_SUM, RECEIPT_DATE }

    record BatchStockRow(
            long productId,
            String productCode,
            String productName,
            @Schema(nullable = true) String manufacturer,
            long branchId,
            String branchCode,
            long warehouseId,
            String warehouse,
            long zoneId,
            String zone,
            ZoneType zoneType,
            boolean sellable,
            long batchId,
            String batchNumber,
            @Schema(nullable = true) LocalDate producedOn,
            LocalDate expiryDate,
            @Schema(description = "Yaroqlilikka qolgan kunlar (manfiy — o'tgan)") long daysLeft,
            int qty,
            int reserved,
            @Schema(description = "Sotuvga ochiq zonada, muddati o'tmagan: miqdor − band") int available,
            @Schema(nullable = true, description = "Faqat prices.cost ruxsati bilan") String cost,
            @Schema(nullable = true, description = "Faqat prices.cost ruxsati bilan") String costSum,
            @Schema(description = "Bazaviy narx turida (partiya narxi, bo'lmasa mahsulot narxi), QQS bilan") String saleSum,
            @Schema(nullable = true, description = "Kirim hujjati (partiya kirimdan bo'lsa)") Long receiptId,
            @Schema(nullable = true) String receiptNumber,
            @Schema(nullable = true) LocalDate receiptDate,
            @Schema(nullable = true) String supplier,
            boolean marked,
            boolean controlled,
            boolean prescription,
            boolean bonus,
            @Schema(nullable = true, description = "Mahsulotning shu ombordagi joyi (O13)") String location) {}

    record BatchStockPage(
            List<BatchStockRow> items,
            long total,
            int page,
            int size,
            @Schema(description = "Filtr bo'yicha jami (sahifadagi emas)") long totalQty,
            long reservedQty,
            long availableQty,
            @Schema(nullable = true) String costSum,
            String saleSum) {}

    @GetMapping("/batches")
    @PreAuthorize("hasAuthority('stock.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Qoldiqlar — partiya bo'yicha (zona × partiya)", description = "Filtrlar «mahsulot bo'yicha» bilan bir xil. "
            + "stock=ALL_RESERVED — mavjudi 0, band > 0 qatorlar; faqat ZERO — bo'sh.")
    BatchStockPage stockBatches(
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) List<Long> warehouseId,
            @Parameter(description = "Aniq zona (ombor daraxtidan tanlangan)") @RequestParam(required = false) List<Long> zoneId,
            @RequestParam(required = false) List<ZoneType> zoneType,
            @RequestParam(required = false) List<ExpiryBucket> expiry,
            @RequestParam(required = false) List<StockState> stock,
            @RequestParam(required = false) List<Long> manufacturerId,
            @RequestParam(required = false) List<Long> categoryId,
            @Parameter(description = "0 — davlati belgilanmagan") @RequestParam(required = false) List<Long> countryId,
            @Parameter(description = "0 — ta'minot mas'uli belgilanmagan") @RequestParam(required = false) List<Long> supplyEmployeeId,
            @Parameter(description = "0 — yetkazib beruvchisiz") @RequestParam(required = false) List<Long> supplierId,
            @RequestParam(required = false) List<StockFlag> flag,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) BatchSort sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            Authentication auth) {
        boolean showCost = showCost(auth);
        LocalDate today = today();
        Filter fl = filter(actor(), today, branchId, warehouseId, zoneId, zoneType, expiry, manufacturerId, categoryId, countryId, supplyEmployeeId,
                supplierId, flag, q);
        String avail = "(CASE WHEN bal.sellable AND NOT bal.expired THEN bal.qty - bal.res ELSE 0 END)";
        StringBuilder sw = new StringBuilder();
        if (stock != null && !stock.isEmpty() && !stock.contains(StockState.HAS)) {
            sw.append(stock.contains(StockState.ALL_RESERVED) ? " AND " + avail + " = 0 AND bal.res > 0" : " AND false");
        }
        if (!SearchText.normalize(q).isEmpty()) {
            // Partiya yoki kirim raqami bilan topilgan bo'lsa — mahsulotning faqat shu qatorlari (prototip hitB)
            sw.append(" AND (bal.batch_number = :exact OR bal.receipt_number = :exact OR NOT EXISTS (SELECT 1 FROM bal x"
                    + " WHERE x.product_id = bal.product_id AND (x.batch_number = :exact OR x.receipt_number = :exact)))");
        }
        String from = " FROM bal JOIN product p ON p.id = bal.product_id JOIN zone z ON z.id = bal.zone_id"
                + " JOIN warehouse w ON w.id = bal.warehouse_id JOIN branch br ON br.id = bal.branch_id"
                + " LEFT JOIN manufacturer m ON m.id = p.manufacturer_id LEFT JOIN counterparty cp ON cp.id = bal.supplier_id"
                + " WHERE true" + fl.pw() + sw;
        String cte = cte(fl.w());
        record Totals(long total, long totalQty, long reservedQty, long availableQty, BigDecimal costSum, BigDecimal saleSum) {}
        Totals t = jdbc.sql(cte + "SELECT count(*) AS total, coalesce(sum(bal.qty), 0) AS total_qty, coalesce(sum(bal.res), 0) AS reserved_qty,"
                        + " coalesce(sum(" + avail + "), 0) AS available_qty, coalesce(sum(yuzplus_scaled_amount(bal.cost, bal.qty, bal.qscale)), 0) AS cost_sum,"
                        + " coalesce(sum(yuzplus_scaled_amount(bal.sale_price, bal.qty, bal.qscale)), 0) AS sale_sum" + from)
                .params(fl.params())
                .query(Totals.class)
                .single();
        int safePage = Math.max(page, 0);
        int safeSize = Math.clamp(size, 1, 200);
        List<BatchStockRow> items = jdbc.sql(cte + "SELECT p.id AS product_id, p.code, p.name, m.name AS manufacturer, br.id AS branch_id,"
                        + " br.code AS branch_code, w.id AS warehouse_id, w.name AS warehouse, z.id AS zone_id, z.name AS zone, z.type AS zone_type,"
                        + " z.sellable, bal.batch_id, bal.batch_number, bal.produced_on, bal.expiry_date, bal.qty, bal.res, " + avail + " AS available,"
                        + " bal.cost, bal.qscale, coalesce(yuzplus_scaled_amount(bal.sale_price, bal.qty, bal.qscale), 0) AS sale_sum, bal.receipt_id, bal.receipt_number, bal.receipt_date,"
                        + " cp.name AS supplier, p.marked, p.controlled, p.prescription, bal.bonus,"
                        + " (SELECT l.location FROM product_location l WHERE l.product_id = p.id AND l.warehouse_id = w.id) AS location"
                        + from + " ORDER BY " + batchOrderBy(visibleSort(sort, showCost), visibleSort(sort, showCost) == sort && desc)
                        + ", bal.zone_id, bal.batch_id LIMIT :l OFFSET :o")
                .params(fl.params())
                .param("l", safeSize)
                .param("o", (long) safePage * safeSize)
                .query((rs, n) -> {
                    LocalDate exp = rs.getDate("expiry_date").toLocalDate();
                    Date made = rs.getDate("produced_on");
                    Date rd = rs.getDate("receipt_date");
                    BigDecimal cost = rs.getBigDecimal("cost");
                    int qty = rs.getInt("qty");
                    return new BatchStockRow(rs.getLong("product_id"), rs.getString("code"), rs.getString("name"), rs.getString("manufacturer"),
                            rs.getLong("branch_id"), rs.getString("branch_code"), rs.getLong("warehouse_id"), rs.getString("warehouse"),
                            rs.getLong("zone_id"), rs.getString("zone"), ZoneType.valueOf(rs.getString("zone_type")), rs.getBoolean("sellable"),
                            rs.getLong("batch_id"), rs.getString("batch_number"), made == null ? null : made.toLocalDate(), exp,
                            ChronoUnit.DAYS.between(today, exp), qty, rs.getInt("res"), rs.getInt("available"),
                            showCost ? new Money(cost).toString() : null,
                            showCost ? new Money(cost).times(qty, rs.getInt("qscale")).toString() : null,
                            new Money(rs.getBigDecimal("sale_sum")).toString(), rs.getObject("receipt_id", Long.class), rs.getString("receipt_number"),
                            rd == null ? null : rd.toLocalDate(), rs.getString("supplier"), rs.getBoolean("marked"), rs.getBoolean("controlled"),
                            rs.getBoolean("prescription"), rs.getBoolean("bonus"), rs.getString("location"));
                })
                .list();
        return new BatchStockPage(items, t.total(), safePage, safeSize, t.totalQty(), t.reservedQty(), t.availableQty(),
                showCost ? new Money(t.costSum()).toString() : null, new Money(t.saleSum()).toString());
    }

    /** Tannarx boʻyicha tartib faqat {@code prices.cost} ruxsati bilan; aks holda — standart tartib (yoʻnalishsiz). */
    static BatchSort visibleSort(BatchSort sort, boolean showCost) {
        return sort == BatchSort.COST_SUM && !showCost ? null : sort;
    }

    static ProductSort visibleSort(ProductSort sort, boolean showCost) {
        return sort == ProductSort.COST_SUM && !showCost ? null : sort;
    }

    static String batchOrderBy(BatchSort sort, boolean desc) {
        String d = desc ? " DESC NULLS LAST" : " NULLS LAST";
        return switch (sort == null ? BatchSort.EXPIRY : sort) {
            case EXPIRY -> "bal.expiry_date" + d + ", lower(p.name)";
            case NAME -> "lower(p.name)" + (desc ? " DESC" : "") + ", bal.expiry_date";
            case CODE -> "p.code" + (desc ? " DESC" : "") + ", bal.expiry_date";
            case WAREHOUSE -> "lower(w.name)" + (desc ? " DESC" : "") + ", lower(z.name), lower(p.name)";
            case QTY -> "bal.qty" + d + ", lower(p.name)";
            case AVAILABLE -> "available" + d + ", lower(p.name)";
            case COST_SUM -> "yuzplus_scaled_amount(bal.cost, bal.qty, bal.qscale)" + d + ", lower(p.name)";
            case SALE_SUM -> "yuzplus_scaled_amount(bal.sale_price, bal.qty, bal.qscale)" + d + ", lower(p.name)";
            case RECEIPT_DATE -> "bal.receipt_date" + d + ", lower(p.name)";
        };
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('stock.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Qoldiqlar — kartalar va filtr variantlari", description = "Filial doirasida (boshqa filtrlarsiz).")
    StockSummary summary(@RequestParam(required = false) Long branchId, Authentication auth) {
        Actor actor = actor();
        Map<String, Object> params = new HashMap<>();
        params.put("today", Date.valueOf(today()));
        StringBuilder w = new StringBuilder(" WHERE s.qty > 0");
        scope(actor, branchId, w, params);
        String cte = cte(w);
        record Kpi(long products, BigDecimal value, long near, long expired, long quarantine) {}
        Kpi k = jdbc.sql(cte + """
                SELECT count(DISTINCT product_id) AS products, coalesce(sum(yuzplus_scaled_amount(cost, qty, qscale)), 0) AS value,
                       count(DISTINCT batch_id) FILTER (WHERE NOT expired AND expiry_date - :today <= :warn) AS near,
                       count(DISTINCT batch_id) FILTER (WHERE expired) AS expired,
                       count(DISTINCT batch_id) FILTER (WHERE zone_type = 'QUARANTINE') AS quarantine
                FROM bal""")
                .params(params)
                .param("warn", settings.intValue(SettingKey.expiryWarnDays))
                .query(Kpi.class)
                .single();
        List<TransitRow> transit = transitRows(actor, branchId, false);
        long transitQty = transit.stream().mapToLong(TransitRow::qty).sum();
        long transitDocs = transit.stream().map(r -> r.kind() + r.number()).distinct().count();
        boolean all = !params.containsKey("own") && !params.containsKey("branch");
        String whName = all ? "w.name || ' · ' || br.code" : "w.name";
        List<Facet> warehouses = facets(cte, "bal.warehouse_id", whName,
                "JOIN warehouse w ON w.id = bal.warehouse_id JOIN branch br ON br.id = w.branch_id", params);
        List<Facet> manufacturers = facets(cte, "p.manufacturer_id", "m.name",
                "JOIN product p ON p.id = bal.product_id LEFT JOIN manufacturer m ON m.id = p.manufacturer_id", params);
        List<Facet> categories = facets(cte, "p.category_id", "c.name",
                "JOIN product p ON p.id = bal.product_id LEFT JOIN category c ON c.id = p.category_id", params);
        List<Facet> countries = facets(cte, "p.country_id", "c.name",
                "JOIN product p ON p.id = bal.product_id LEFT JOIN country c ON c.id = p.country_id", params);
        List<Facet> supplyBy = facets(cte, "p.supply_employee_id", "e.full_name",
                "JOIN product p ON p.id = bal.product_id LEFT JOIN employee e ON e.id = p.supply_employee_id", params);
        List<Facet> suppliers = facets(cte, "bal.supplier_id", "cp.name", "LEFT JOIN counterparty cp ON cp.id = bal.supplier_id", params);
        List<CodeCount> zones = jdbc.sql(cte + "SELECT zone_type AS code, count(*) AS count FROM bal GROUP BY zone_type ORDER BY zone_type")
                .params(params)
                .query(CodeCount.class)
                .list();
        List<CodeCount> exp = jdbc.sql(cte + """
                SELECT b AS code, count(*) AS count FROM (
                    SELECT CASE WHEN expired THEN 'EXPIRED' WHEN expiry_date - :today <= 30 THEN 'D0_30'
                                WHEN expiry_date - :today <= 60 THEN 'D31_60' WHEN expiry_date - :today <= 90 THEN 'D61_90'
                                ELSE 'D90_PLUS' END AS b FROM bal) x GROUP BY b ORDER BY b""")
                .params(params)
                .query(CodeCount.class)
                .list();
        return new StockSummary(k.products(), showCost(auth) ? new Money(k.value()).toString() : null, k.near(), k.expired(), k.quarantine(),
                transitQty, transitDocs, warehouses, manufacturers, categories, countries, supplyBy, suppliers, zones, exp);
    }

    @GetMapping("/tree")
    @PreAuthorize("hasAuthority('stock.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Ombor daraxti", description = "Filial → ombor → zona: mahsulotlar soni, miqdor, tannarxda summa (qoldiq > 0).")
    List<TreeNode> tree(@RequestParam(required = false) Long branchId, Authentication auth) {
        Actor actor = actor();
        boolean showCost = showCost(auth);
        Map<String, Object> params = new HashMap<>();
        params.put("today", Date.valueOf(today()));
        StringBuilder w = new StringBuilder(" WHERE s.qty > 0");
        scope(actor, branchId, w, params);
        return jdbc.sql(cte(w) + """
                SELECT CASE WHEN GROUPING(bal.zone_id) = 0 THEN 'ZONE' WHEN GROUPING(bal.warehouse_id) = 0 THEN 'WAREHOUSE' ELSE 'BRANCH' END AS level,
                       bal.branch_id, min(br.code || ' · ' || br.name) AS branch, bal.warehouse_id, min(w.name) AS warehouse,
                       bal.zone_id, min(z.name) AS zone, min(z.type) AS zone_type,
                       count(DISTINCT bal.product_id) AS products, sum(bal.qty) AS qty, sum(yuzplus_scaled_amount(bal.cost, bal.qty, bal.qscale)) AS value
                FROM bal JOIN branch br ON br.id = bal.branch_id JOIN warehouse w ON w.id = bal.warehouse_id JOIN zone z ON z.id = bal.zone_id
                GROUP BY GROUPING SETS ((bal.branch_id), (bal.branch_id, bal.warehouse_id), (bal.branch_id, bal.warehouse_id, bal.zone_id))
                ORDER BY min(br.code), bal.branch_id, GROUPING(bal.warehouse_id) DESC, min(w.name), bal.warehouse_id,
                         GROUPING(bal.zone_id) DESC, min(z.name), bal.zone_id""")
                .params(params)
                .query((rs, n) -> {
                    String level = rs.getString("level");
                    boolean wh = !"BRANCH".equals(level);
                    boolean zn = "ZONE".equals(level);
                    return new TreeNode(level, rs.getLong("branch_id"), rs.getString("branch"), wh ? rs.getLong("warehouse_id") : null,
                            wh ? rs.getString("warehouse") : null, zn ? rs.getLong("zone_id") : null, zn ? rs.getString("zone") : null,
                            zn ? ZoneType.valueOf(rs.getString("zone_type")) : null, rs.getLong("products"), rs.getLong("qty"),
                            showCost ? new Money(rs.getBigDecimal("value")).toString() : null);
                })
                .list();
    }

    @GetMapping("/batch")
    @PreAuthorize("hasAnyAuthority('stock.view', 'expiry.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Partiya kartasi (BatchPanel)", description = "Partiya × zona: muddat, taqsimot (mavjud / band / yopiq), tafsilotlar, "
            + "kirim hujjati va shu zonadagi barcha harakatlar (qoldiq bilan). Filial doirasida.")
    BatchCard batch(@RequestParam long batchId, @RequestParam long zoneId, Authentication auth) {
        Actor actor = actor();
        Map<String, Object> params = new HashMap<>();
        params.put("today", Date.valueOf(today()));
        params.put("bid", batchId);
        params.put("zid", zoneId);
        StringBuilder w = new StringBuilder(" WHERE s.batch_id = :bid AND s.zone_id = :zid");
        scope(actor, null, w, params);
        boolean showCost = showCost(auth);
        List<BatchCard> found = jdbc.sql(cte(w) + """
                SELECT bal.product_id, p.name AS product_name, p.marked, bal.batch_id, bal.batch_number, bal.bonus, bal.zone_id, z.name AS zone,
                       bal.zone_type, w.name AS warehouse, br.name AS branch, b.produced_on, bal.expiry_date, bal.expired, bal.qty, bal.res,
                       CASE WHEN bal.sellable AND NOT bal.expired THEN bal.qty - bal.res ELSE 0 END AS available,
                       CASE WHEN bal.zone_type IN ('RECEIVING', 'QUARANTINE') OR bal.expired THEN bal.qty ELSE 0 END AS closed,
                       bal.cost, rc.id AS receipt_id, bal.receipt_number, bal.receipt_date, cp.name AS supplier
                FROM bal JOIN product p ON p.id = bal.product_id JOIN zone z ON z.id = bal.zone_id JOIN warehouse w ON w.id = bal.warehouse_id
                JOIN branch br ON br.id = bal.branch_id JOIN batch b ON b.id = bal.batch_id
                LEFT JOIN counterparty cp ON cp.id = bal.supplier_id
                LEFT JOIN LATERAL (SELECT r.id FROM receipt_line l JOIN receipt r ON r.id = l.receipt_id
                                   WHERE b.source_type = 'KR' AND l.id = b.source_id) rc ON true""")
                .params(params)
                .query((rs, n) -> {
                    BigDecimal cost = rs.getBigDecimal("cost");
                    Date produced = rs.getDate("produced_on");
                    Date received = rs.getDate("receipt_date");
                    long receipt = rs.getLong("receipt_id");
                    boolean hasReceipt = !rs.wasNull();
                    return new BatchCard(rs.getLong("product_id"), rs.getString("product_name"), rs.getBoolean("marked"), rs.getLong("batch_id"),
                            rs.getString("batch_number"), rs.getBoolean("bonus"), rs.getLong("zone_id"), rs.getString("zone"),
                            ZoneType.valueOf(rs.getString("zone_type")), rs.getString("warehouse"), rs.getString("branch"),
                            produced == null ? null : produced.toLocalDate(), rs.getDate("expiry_date").toLocalDate(), rs.getBoolean("expired"),
                            rs.getLong("qty"), rs.getLong("res"), rs.getLong("available"), rs.getLong("closed"),
                            showCost && cost != null ? new Money(cost).toString() : null, hasReceipt ? receipt : null,
                            rs.getString("receipt_number"), received == null ? null : received.toLocalDate(), rs.getString("supplier"), List.of());
                })
                .list();
        if (found.isEmpty()) {
            throw YuzplusException.notFound("stock.batchUnknown");
        }
        List<BatchMove> moves = jdbc.sql("""
                SELECT occurred_at, doc_type, doc_id, doc_number, qty,
                       sum(qty) OVER (ORDER BY occurred_at, id) AS balance
                FROM stock_move WHERE batch_id = :bid AND zone_id = :zid ORDER BY occurred_at DESC, id DESC LIMIT 200""")
                .param("bid", batchId)
                .param("zid", zoneId)
                .query((rs, n) -> new BatchMove(rs.getTimestamp("occurred_at").toInstant().atOffset(ZoneOffset.UTC), rs.getString("doc_type"),
                        rs.getLong("doc_id"), rs.getString("doc_number"), rs.getInt("qty"), rs.getLong("balance")))
                .list();
        BatchCard c = found.getFirst();
        return new BatchCard(c.productId(), c.productName(), c.marked(), c.batchId(), c.batchNumber(), c.bonus(), c.zoneId(), c.zone(), c.zoneType(),
                c.warehouse(), c.branch(), c.producedOn(), c.expiryDate(), c.expired(), c.qty(), c.reserved(), c.available(), c.closed(), c.cost(),
                c.receiptId(), c.receiptNumber(), c.receiptDate(), c.supplier(), moves);
    }

    @GetMapping("/transit")
    @PreAuthorize("hasAuthority('stock.view')")
    @Transactional(readOnly = true)
    @Operation(summary = "Yo'ldagi tovar", description = "Jo'natilgan, qabul qilinmagan OK va FS qatorlari hamda qabulda yetishmagan, hal qilinmagan "
            + "miqdorlar (prototip «Yo'lda»). Filial doirasi: jo'natuvchi yoki qabul qiluvchi filial.")
    List<TransitRow> transit(@RequestParam(required = false) Long branchId, Authentication auth) {
        return transitRows(actor(), branchId, showCost(auth));
    }

    private List<TransitRow> transitRows(Actor actor, Long branchId, boolean showCost) {
        Map<String, Object> params = new HashMap<>();
        List<Long> scope = new ArrayList<>();
        if (!actor.allBranches()) {
            scope.add(actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            scope.add(branchId);
        }
        String okScope = "";
        String fsScope = "";
        for (int i = 0; i < scope.size(); i++) {
            params.put("b" + i, scope.get(i));
            okScope += " AND t.branch_id = :b" + i;
            fsScope += " AND (t.seller_branch_id = :b" + i + " OR t.buyer_branch_id = :b" + i + ")";
        }
        String cols = """
                t.id AS doc_id, t.number, fb.code AS from_branch, fw.name AS from_wh, tb.code AS to_branch, tw.name AS to_wh,
                l.product_id, p.name AS product_name, b.number AS batch_number, b.cost, t.sent_at, t.status, l.line_no,
                coalesce((SELECT u.scale FROM unit u WHERE u.id = p.unit_id), 0) AS qscale,
                CASE WHEN t.status = 'IN_TRANSIT' THEN l.qty ELSE l.qty - coalesce(l.received_qty, 0) END AS qty""";
        String joins = """
                JOIN batch b ON b.id = l.batch_id JOIN product p ON p.id = l.product_id
                JOIN warehouse fw ON fw.id = t.from_warehouse_id JOIN branch fb ON fb.id = fw.branch_id
                JOIN warehouse tw ON tw.id = t.to_warehouse_id JOIN branch tb ON tb.id = tw.branch_id""";
        String sql = "SELECT 'OK' AS kind, " + cols + ", t.shortage_qty - coalesce((SELECT sum(r.qty) FROM warehouse_transfer_resolution r"
                + " WHERE r.transfer_id = t.id), 0) AS left_qty FROM warehouse_transfer t JOIN warehouse_transfer_line l ON l.transfer_id = t.id "
                + joins + " WHERE (t.status = 'IN_TRANSIT' OR (t.status = 'RECEIVED' AND t.shortage_qty > 0))" + okScope
                + " UNION ALL SELECT 'FS' AS kind, " + cols + ", t.shortage_qty - coalesce((SELECT sum(r.qty) FROM branch_sale_resolution r"
                + " WHERE r.sale_id = t.id), 0) AS left_qty FROM branch_sale t JOIN branch_sale_line l ON l.sale_id = t.id "
                + joins + " WHERE (t.status = 'IN_TRANSIT' OR (t.status = 'RECEIVED' AND t.shortage_qty > 0))" + fsScope
                + " ORDER BY sent_at DESC NULLS LAST, number, line_no";
        // Kamomad hujjat bo'yicha hal qilinadi — hal qilinmagan qoldiq qatorlarga tartib bo'yicha taqsimlanadi
        Map<String, Long> left = new HashMap<>();
        List<TransitRow> out = new ArrayList<>();
        jdbc.sql(sql).params(params).query(rs -> {
            boolean shortage = "RECEIVED".equals(rs.getString("status"));
            long qty = rs.getLong("qty");
            if (shortage) {
                String key = rs.getString("kind") + rs.getLong("doc_id");
                long docLeft = Math.max(0, rs.getLong("left_qty"));
                long rest = left.getOrDefault(key, docLeft);
                qty = Math.min(qty, rest);
                left.put(key, rest - qty);
            }
            if (qty <= 0) {
                return;
            }
            BigDecimal cost = rs.getBigDecimal("cost");
            Timestamp sent = rs.getTimestamp("sent_at");
            out.add(new TransitRow(rs.getString("kind"), rs.getLong("doc_id"), rs.getString("number"), rs.getString("from_branch"),
                    rs.getString("from_wh"), rs.getString("to_branch"), rs.getString("to_wh"), rs.getLong("product_id"),
                    rs.getString("product_name"), rs.getString("batch_number"), qty,
                    showCost && cost != null ? new Money(cost).times(qty, rs.getInt("qscale")).toString() : null, shortage,
                    sent == null ? null : sent.toInstant().atOffset(ZoneOffset.UTC)));
        });
        return out;
    }

    /** Partiya filtrlari ({@code w} — {@code bal} CTE uchun) va mahsulot filtrlari ({@code pw} — {@code p} ustida). */
    record Filter(StringBuilder w, StringBuilder pw, Map<String, Object> params) {}

    private static Filter filter(Actor actor, LocalDate today, Long branchId, List<Long> warehouseId, List<Long> zoneId,
            List<ZoneType> zoneType, List<ExpiryBucket> expiry,
            List<Long> manufacturerId, List<Long> categoryId, List<Long> countryId, List<Long> supplyEmployeeId, List<Long> supplierId,
            List<StockFlag> flag, String q) {
        Map<String, Object> params = new HashMap<>();
        params.put("today", Date.valueOf(today));
        StringBuilder w = new StringBuilder(" WHERE s.qty > 0");
        scope(actor, branchId, w, params);
        in(w, params, "s.warehouse_id", "wh", warehouseId, false);
        in(w, params, "s.zone_id", "zid", zoneId, false);
        if (zoneType != null && !zoneType.isEmpty()) {
            w.append(" AND z.type IN (:zt)");
            params.put("zt", zoneType.stream().map(Enum::name).toList());
        }
        if (expiry != null && !expiry.isEmpty()) {
            List<String> or = new ArrayList<>();
            for (ExpiryBucket e : expiry) {
                or.add(switch (e) {
                    case EXPIRED -> "b.expiry_date < :today";
                    case D0_30 -> "(b.expiry_date - :today) BETWEEN 0 AND 30";
                    case D31_60 -> "(b.expiry_date - :today) BETWEEN 31 AND 60";
                    case D61_90 -> "(b.expiry_date - :today) BETWEEN 61 AND 90";
                    case D90_PLUS -> "(b.expiry_date - :today) > 90";
                });
            }
            w.append(" AND (").append(String.join(" OR ", or)).append(")");
        }
        in(w, params, "rc.supplier_id", "sup", supplierId, true);
        if (flag != null && !flag.isEmpty()) {
            List<String> or = new ArrayList<>();
            for (StockFlag f : flag) {
                or.add(switch (f) {
                    case MARKED -> "p.marked";
                    case CONTROLLED -> "p.controlled";
                    case PRESCRIPTION -> "p.prescription";
                    case BONUS -> "b.bonus";
                });
            }
            w.append(" AND (").append(String.join(" OR ", or)).append(")");
        }
        // Mahsulot filtrlari (qoldig'i yo'q mahsulotlarga ham)
        StringBuilder pw = new StringBuilder();
        in(pw, params, "p.manufacturer_id", "mf", manufacturerId, false);
        in(pw, params, "p.category_id", "cat", categoryId, false);
        in(pw, params, "p.country_id", "cn", countryId, true);
        in(pw, params, "p.supply_employee_id", "se", supplyEmployeeId, true);
        if (flag != null && !flag.isEmpty() && !flag.contains(StockFlag.BONUS)) {
            List<String> or = new ArrayList<>();
            flag.forEach(f -> or.add(switch (f) {
                case MARKED -> "p.marked";
                case CONTROLLED -> "p.controlled";
                case PRESCRIPTION -> "p.prescription";
                case BONUS -> "false";
            }));
            pw.append(" AND (").append(String.join(" OR ", or)).append(")");
        }
        String nq = SearchText.normalize(q);
        if (!nq.isEmpty()) {
            String[] parts = nq.split(" ");
            pw.append(" AND (p.code = :exact OR EXISTS (SELECT 1 FROM bal x WHERE x.product_id = p.id AND (x.batch_number = :exact OR x.receipt_number = :exact))"
                    + " OR (true");
            for (int i = 0; i < parts.length && i < 8; i++) {
                pw.append(" AND p.search_text LIKE :q").append(i).append(" ESCAPE '\\'");
                params.put("q" + i, "%" + SearchText.likeEscape(parts[i]) + "%");
            }
            pw.append("))");
            params.put("exact", q.strip());
        }
        return new Filter(w, pw, params);
    }

    private List<Facet> facets(String cte, String idExpr, String nameExpr, String joins, Map<String, Object> params) {
        return jdbc.sql(cte + "SELECT coalesce(" + idExpr + ", 0) AS id, " + nameExpr + " AS name, count(*) AS count FROM bal " + joins
                        + " GROUP BY 1, 2 ORDER BY count(*) DESC, 2 NULLS LAST LIMIT 500")
                .params(params)
                .query(Facet.class)
                .list();
    }

    /**
     * Partiya × zona qatorlari (qoldiq > 0): band qilingan miqdor, muddati o'tganmi, kirim hujjati (yetkazib beruvchi, sana) va
     * bazaviy sotuv narxi (partiya narxi, bo'lmasa mahsulot narxi — shu filialda, bugungi sanada).
     */
    private static String cte(CharSequence where) {
        return """
                WITH bal AS (
                    SELECT s.product_id, s.batch_id, s.zone_id, s.warehouse_id, s.branch_id, s.qty, z.type AS zone_type, z.sellable,
                           b.number AS batch_number, b.expiry_date, b.expiry_date < :today AS expired, b.cost, b.bonus,
                           rc.supplier_id, rc.id AS receipt_id, rc.number AS receipt_number, rc.receipt_date, b.produced_on,
                           coalesce((SELECT sum(r.qty) FROM stock_reservation r
                                     WHERE r.zone_id = s.zone_id AND r.batch_id = s.batch_id AND r.status = 'ACTIVE'), 0) AS res,
                           coalesce((SELECT bp.amount FROM batch_price bp
                                     WHERE bp.batch_id = s.batch_id AND bp.branch_id = s.branch_id AND bp.effective_from <= :today
                                       AND bp.price_type_id = (SELECT id FROM price_type WHERE base)
                                     ORDER BY bp.effective_from DESC, bp.id DESC LIMIT 1),
                                    (SELECT pr.amount FROM price pr
                                     WHERE pr.product_id = s.product_id AND pr.branch_id = s.branch_id AND pr.effective_from <= :today
                                       AND pr.price_type_id = (SELECT id FROM price_type WHERE base)
                                     ORDER BY pr.effective_from DESC, pr.id DESC LIMIT 1)) AS sale_price,
                           coalesce(uq.scale, 0)::smallint AS qscale
                    FROM stock_balance s JOIN batch b ON b.id = s.batch_id JOIN zone z ON z.id = s.zone_id JOIN product p ON p.id = s.product_id
                    LEFT JOIN unit uq ON uq.id = p.unit_id
                    LEFT JOIN LATERAL (SELECT r.id, r.supplier_id, r.number, r.receipt_date FROM receipt_line l JOIN receipt r ON r.id = l.receipt_id
                                       WHERE b.source_type = 'KR' AND l.id = b.source_id) rc ON true
                """ + where + ")\n";
    }

    private static void scope(Actor actor, Long branchId, StringBuilder w, Map<String, Object> params) {
        if (!actor.allBranches()) {
            w.append(" AND s.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            w.append(" AND s.branch_id = :branch");
            params.put("branch", branchId);
        }
    }

    /** {@code col IN (:name)}; {@code nullable} bo'lsa 0 qiymati — «belgilanmagan» (IS NULL). */
    private static void in(StringBuilder w, Map<String, Object> params, String col, String name, List<Long> ids, boolean nullable) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        List<Long> real = ids.stream().filter(i -> i != null && i > 0).distinct().toList();
        boolean none = nullable && ids.contains(0L);
        List<String> or = new ArrayList<>();
        if (!real.isEmpty()) {
            or.add(col + " IN (:" + name + ")");
            params.put(name, real);
        }
        if (none) {
            or.add(col + " IS NULL");
        }
        w.append(or.isEmpty() ? " AND false" : " AND (" + String.join(" OR ", or) + ")");
    }

    static String orderBy(ProductSort sort, boolean desc) {
        String d = desc ? " DESC NULLS LAST" : " NULLS LAST";
        return switch (sort == null ? ProductSort.NAME : sort) {
            case NAME -> "lower(p.name)" + (desc ? " DESC" : "");
            case CODE -> "p.code" + (desc ? " DESC" : "");
            case TOTAL -> "a.total" + d + ", lower(p.name)";
            case AVAILABLE -> "a.available" + d + ", lower(p.name)";
            case RESERVED -> "a.reserved" + d + ", lower(p.name)";
            case BATCHES -> "a.batches" + d + ", lower(p.name)";
            case NEAREST_EXPIRY -> "a.nearest" + d + ", lower(p.name)";
            case COST_SUM -> "a.cost_sum" + d + ", lower(p.name)";
            case SALE_SUM -> "a.sale_sum" + d + ", lower(p.name)";
            case LAST_IN -> "a.last_in" + d + ", lower(p.name)";
        };
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    private static boolean showCost(Authentication auth) {
        return auth.getAuthorities().stream().anyMatch(a -> "prices.cost".equals(a.getAuthority()));
    }
}
