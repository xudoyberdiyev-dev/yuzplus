package uz.yuzplus.catalog.product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.catalog.product.ProductModels.CodeChange;
import uz.yuzplus.catalog.product.ProductModels.DosageForm;
import uz.yuzplus.catalog.product.ProductModels.Facet;
import uz.yuzplus.catalog.product.ProductModels.Facets;
import uz.yuzplus.catalog.product.ProductModels.Filter;
import uz.yuzplus.catalog.product.ProductModels.ProductPage;
import uz.yuzplus.catalog.product.ProductModels.ProductDetail;
import uz.yuzplus.catalog.product.ProductModels.ProductRequest;
import uz.yuzplus.catalog.product.ProductModels.ProductRow;
import uz.yuzplus.catalog.product.ProductModels.Ref;
import uz.yuzplus.catalog.product.ProductModels.ViewCounts;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.SearchMatch;
import uz.yuzplus.shared.text.SearchText;

/** Mahsulotlar katalogi (SPEC 6-1): 8 raqamli kod, qidiruv (lotin/kirill), nofaol qilish, kod tarixi. */
@Service
public class Products {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Shakldan kod o'zgarganda tarixga yoziladigan sabab. */
    static final String FORM_CODE_REASON = "Mahsulot shaklida oʻzgartirildi";

    private static final String ROW_SELECT = """
            SELECT p.id, p.code, p.name, p.contract_name, p.classifier_name, m.name AS manufacturer, c.name AS category,
                   co.name AS country, p.dosage_form, p.dose, coalesce(u.short_name, u.name) AS unit, p.pack_qty,
                   (SELECT b.barcode FROM product_barcode b WHERE b.product_id = p.id ORDER BY b.id LIMIT 1) AS barcode,
                   p.ikpu, p.farm_id, e.full_name AS supply_employee, p.controlled, p.marked, p.prescription, p.vat_rate,
                   p.min_qty, p.max_qty, coalesce(st.qty, 0) AS stock, pr.amount AS price, p.note, p.active,
                   (SELECT string_agg(DISTINCT l.location, ', ') FROM product_location l JOIN warehouse lw ON lw.id = l.warehouse_id
                    WHERE l.product_id = p.id AND (:allStock OR lw.branch_id = :stockBranch)) AS location, p.mnn
            """;

    /** Filtrlar uchun asosiy FROM (count va variantlar). */
    private static final String FROM = """
             FROM product p
            LEFT JOIN manufacturer m ON m.id = p.manufacturer_id
            """;

    /** Jadval uchun qo'shimcha birlashmalar: ma'lumotnomalar, filial doirasidagi qoldiq, bazaviy narx (o'qish modeli). */
    private static final String ROW_JOINS = """
            JOIN unit u ON u.id = p.unit_id
            LEFT JOIN category c ON c.id = p.category_id
            LEFT JOIN country co ON co.id = p.country_id
            LEFT JOIN employee e ON e.id = p.supply_employee_id
            LEFT JOIN LATERAL (SELECT sum(s.qty) AS qty FROM stock_balance s
                               WHERE s.product_id = p.id AND s.qty > 0 AND (:allStock OR s.branch_id = :stockBranch)) st ON true
            LEFT JOIN LATERAL (SELECT x.amount FROM price x
                               WHERE x.product_id = p.id AND x.branch_id = :priceBranch AND x.effective_from <= :today
                                 AND x.price_type_id = (SELECT t.id FROM price_type t WHERE t.base)
                               ORDER BY x.effective_from DESC, x.id DESC LIMIT 1) pr ON true
            """;

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final CurrentActor currentActor;

    private final java.time.Clock clock;

    Products(JdbcClient jdbc, AuditLog audit, CurrentActor currentActor, java.time.Clock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.audit = audit;
        this.currentActor = currentActor;
    }

    // ===== O'qish =====

    @Transactional(readOnly = true)
    ProductPage search(Filter f) {
        return search(f, false);
    }

    /** {@code withFacets} — yorliqlar soni va filtr variantlari ham hisoblanadi (ro'yxat sahifasi uchun). */
    @Transactional(readOnly = true)
    ProductPage search(Filter f, boolean withFacets) {
        Map<String, Object> params = new HashMap<>();
        // 1) Qidiruv — yorliqlar soni shu bo'yicha
        StringBuilder where = new StringBuilder(" WHERE true");
        String q = SearchText.normalize(f.q());
        if (!q.isEmpty()) {
            // Kod, shtrix-kod, IKPU yoki Farm ID aniq mos kelsa ham topiladi; aks holda har bir so'z search_text ichida.
            StringBuilder words = new StringBuilder();
            String[] parts = q.split(" ");
            for (int i = 0; i < parts.length && i < 8; i++) {
                words.append(" AND p.search_text LIKE :w").append(i).append(" ESCAPE '\\'");
                params.put("w" + i, "%" + SearchText.likeEscape(parts[i]) + "%");
            }
            where.append(" AND ((true").append(words).append(")")
                    .append(" OR p.code = :exact OR p.ikpu = :exact OR lower(p.farm_id) = lower(:exact)")
                    .append(" OR EXISTS (SELECT 1 FROM product_barcode b WHERE b.product_id = p.id AND b.barcode = :exact)")
                    .append(" OR EXISTS (SELECT 1 FROM product_location l WHERE l.product_id = p.id AND lower(l.location) LIKE :locLike ESCAPE '\\'))");
            params.put("exact", f.q().strip());
            params.put("locLike", "%" + SearchText.likeEscape(f.q().strip().toLowerCase(java.util.Locale.ROOT)) + "%");
        }
        if (!f.ids().isEmpty()) {
            where.append(" AND p.id IN (:ids)");
            params.put("ids", f.ids());
        }
        ViewCounts views = withFacets ? jdbc.sql("""
                SELECT count(*) AS all_count, count(*) FILTER (WHERE p.active) AS active,
                       count(*) FILTER (WHERE p.controlled) AS controlled, count(*) FILTER (WHERE p.marked) AS marked,
                       count(*) FILTER (WHERE p.prescription) AS prescription, count(*) FILTER (WHERE NOT p.active) AS inactive""" + FROM + where)
                .params(params)
                .query((rs, n) -> new ViewCounts(rs.getLong("all_count"), rs.getLong("active"), rs.getLong("controlled"),
                        rs.getLong("marked"), rs.getLong("prescription"), rs.getLong("inactive")))
                .single() : null;
        // 2) Yorliq — filtr variantlari shu bo'yicha (filtrlarning o'zisiz)
        where.append(switch (f.view()) {
            case ALL -> "";
            case ACTIVE -> " AND p.active";
            case CONTROLLED -> " AND p.controlled";
            case MARKED -> " AND p.marked";
            case PRESCRIPTION -> " AND p.prescription";
            case INACTIVE -> " AND NOT p.active";
        });
        if (f.controlled() != null) {
            where.append(" AND p.controlled = :controlled");
            params.put("controlled", f.controlled());
        }
        if (f.marked() != null) {
            where.append(" AND p.marked = :marked");
            params.put("marked", f.marked());
        }
        if (f.noIkpu()) {
            where.append(" AND (p.ikpu IS NULL OR btrim(p.ikpu) = '')");
        }
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        if (!f.manufacturerIds().isEmpty()) {
            filters.put("m", " AND p.manufacturer_id IN (:fm)");
            params.put("fm", f.manufacturerIds());
        }
        if (!f.categoryIds().isEmpty()) {
            filters.put("c", " AND p.category_id IN (:fc)");
            params.put("fc", f.categoryIds());
        }
        if (!f.countryIds().isEmpty()) {
            filters.put("k", " AND p.country_id IN (:fk)");
            params.put("fk", f.countryIds());
        }
        if (!f.supplyEmployeeIds().isEmpty()) {
            filters.put("s", " AND p.supply_employee_id IN (:fs)");
            params.put("fs", f.supplyEmployeeIds());
        }
        if (f.status() == ProductModels.Status.ACTIVE) {
            filters.put("a", " AND p.active");
        } else if (f.status() == ProductModels.Status.INACTIVE) {
            filters.put("a", " AND NOT p.active");
        }
        Facets facets = null;
        if (withFacets) {
            // Har filtr variantlari — boshqa filtrlar qo'llangan holda (o'zisiz), soni bilan
            facets = new Facets(
                    facet("manufacturer", "p.manufacturer_id", "d.name", where + except(filters, "m"), params),
                    facet("category", "p.category_id", "d.name", where + except(filters, "c"), params),
                    facet("country", "p.country_id", "d.name", where + except(filters, "k"), params),
                    facet("employee", "p.supply_employee_id", "d.full_name", where + except(filters, "s"), params),
                    0, 0);
            long[] st = jdbc.sql("SELECT count(*) FILTER (WHERE p.active) AS a, count(*) FILTER (WHERE NOT p.active) AS i" + FROM + where
                            + except(filters, "a"))
                    .params(params)
                    .query((rs, n) -> new long[] {rs.getLong("a"), rs.getLong("i")})
                    .single();
            facets = new Facets(facets.manufacturers(), facets.categories(), facets.countries(), facets.supplyEmployees(), st[0], st[1]);
        }
        filters.values().forEach(where::append);

        String dir = f.desc() ? " DESC" : " ASC";
        String order = switch (f.sort()) {
            case CODE -> "p.code" + dir;
            case NAME -> "lower(p.name)" + dir;
            case CONTRACT_NAME -> "lower(p.contract_name)" + dir + " NULLS LAST, lower(p.name)";
            case MANUFACTURER -> "lower(m.name)" + dir + " NULLS LAST, lower(p.name)";
            case CATEGORY -> "lower(c.name)" + dir + " NULLS LAST, lower(p.name)";
            case COUNTRY -> "lower(co.name)" + dir + " NULLS LAST, lower(p.name)";
            case VAT -> "p.vat_rate" + dir + ", lower(p.name)";
            case MIN_QTY -> "p.min_qty" + dir + " NULLS LAST, lower(p.name)";
            case MAX_QTY -> "p.max_qty" + dir + " NULLS LAST, lower(p.name)";
            case STOCK -> "coalesce(st.qty, 0)" + dir + ", lower(p.name)";
            case PRICE -> "pr.amount" + dir + " NULLS LAST, lower(p.name)";
            case LOCATION -> "location" + dir + " NULLS LAST, lower(p.name)";
        };
        long total = jdbc.sql("SELECT count(*)" + FROM + where).params(params).query(Long.class).single();
        Actor actor = currentActor.current().orElse(null);
        boolean allStock = f.branchId() == null && (actor == null || actor.allBranches());
        long stockBranch = f.branchId() != null ? f.branchId() : actor == null || actor.branchId() == null ? -1L : actor.branchId();
        if (f.branchId() != null && actor != null && !actor.canAccessBranch(f.branchId())) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        Long priceBranch = f.branchId() != null ? f.branchId() : actor != null && actor.branchId() != null ? actor.branchId()
                : jdbc.sql("SELECT min(id) FROM branch WHERE active").query(Long.class).optional().orElse(null);
        List<ProductRow> items = jdbc.sql(ROW_SELECT + FROM + ROW_JOINS + where + " ORDER BY " + order + ", p.id LIMIT :limit OFFSET :offset")
                .params(params)
                .param("allStock", allStock)
                .param("stockBranch", stockBranch)
                .param("priceBranch", priceBranch == null ? -1L : priceBranch)
                .param("today", java.sql.Date.valueOf(LocalDate.now(clock.withZone(java.time.ZoneId.of("Asia/Tashkent")))))
                .param("limit", f.size())
                .param("offset", (long) f.page() * f.size())
                .query(Products::row)
                .list();
        if (!q.isEmpty() && !items.isEmpty()) {
            items = withMatches(items, f.q());
        }
        return new ProductPage(items, total, f.page(), f.size(), views, facets);
    }

    private static String except(Map<String, String> filters, String key) {
        StringBuilder sb = new StringBuilder();
        filters.forEach((k, v) -> {
            if (!k.equals(key)) {
                sb.append(v);
            }
        });
        return sb.toString();
    }

    /** Jadval nomi va ustun — faqat ichki konstantalardan. */
    private List<Facet> facet(String table, String column, String nameExpr, String where, Map<String, Object> params) {
        return jdbc.sql("SELECT d.id, " + nameExpr + " AS name, count(*) AS count" + FROM + " JOIN " + table + " d ON d.id = " + column + where
                        + " GROUP BY d.id, " + nameExpr + " ORDER BY lower(" + nameExpr + "), d.id")
                .params(params)
                .query(Facet.class)
                .list();
    }

    @Transactional(readOnly = true)
    Optional<ProductDetail> find(long id) {
        record Base(long id, String code, String name, String contractName, String classifierName, Long manufacturerId,
                String manufacturer, Long categoryId, String category, Long countryId, String country, long unitId, String unit,
                Long supplyEmployeeId, String supplyEmployee, String ikpu, String farmId, boolean controlled, boolean marked,
                boolean prescription, BigDecimal vatRate, Integer minQty, Integer maxQty, String dosageForm, String dose, Integer packQty,
                Integer perPack, String note, boolean active, boolean vatExempt, boolean hasMovements, String mnn) {}
        Optional<Base> base = jdbc.sql("""
                SELECT p.id, p.code, p.name, p.contract_name, p.classifier_name, p.manufacturer_id, m.name AS manufacturer,
                       p.category_id, c.name AS category, p.country_id, co.name AS country, p.unit_id, u.name AS unit,
                       p.supply_employee_id, e.full_name AS supply_employee, p.ikpu, p.farm_id, p.controlled, p.marked,
                       p.prescription, p.vat_rate, p.min_qty, p.max_qty, p.dosage_form, p.dose, p.pack_qty, p.per_pack, p.note,
                       p.active, p.vat_exempt,
                       EXISTS (SELECT 1 FROM stock_move sm WHERE sm.product_id = p.id) AS has_movements, p.mnn
                FROM product p
                JOIN unit u ON u.id = p.unit_id
                LEFT JOIN manufacturer m ON m.id = p.manufacturer_id
                LEFT JOIN category c ON c.id = p.category_id
                LEFT JOIN country co ON co.id = p.country_id
                LEFT JOIN employee e ON e.id = p.supply_employee_id
                WHERE p.id = :id""")
                .param("id", id)
                .query(Base.class)
                .optional();
        if (base.isEmpty()) {
            return Optional.empty();
        }
        Base b = base.get();
        List<CodeChange> history = jdbc.sql("""
                SELECT h.old_code, h.new_code, h.reason, e.full_name AS changed_by, h.changed_at
                FROM product_code_history h LEFT JOIN employee e ON e.id = h.employee_id
                WHERE h.product_id = :id ORDER BY h.changed_at DESC, h.id DESC""")
                .param("id", id)
                .query((rs, n) -> new CodeChange(rs.getString("old_code"), rs.getString("new_code"), rs.getString("reason"),
                        rs.getString("changed_by"), rs.getTimestamp("changed_at").toInstant()))
                .list();
        return Optional.of(new ProductDetail(b.id(), b.code(), b.name(), b.contractName(), b.classifierName(),
                ref(b.manufacturerId(), b.manufacturer()), ref(b.categoryId(), b.category()), ref(b.countryId(), b.country()),
                new Ref(b.unitId(), b.unit()), ref(b.supplyEmployeeId(), b.supplyEmployee()), b.ikpu(), b.farmId(), barcodes(id),
                b.controlled(), b.marked(), b.prescription(), vat(b.vatRate()), b.minQty(), b.maxQty(),
                b.dosageForm() == null ? null : DosageForm.valueOf(b.dosageForm()), b.dose(), b.packQty(), b.perPack(), b.note(), b.active(),
                b.vatExempt(), b.hasMovements(), history, locations(id), b.mnn()));
    }

    @Transactional(readOnly = true)
    List<ProductModels.HistoryRow> history(long id) {
        return jdbc.sql("""
                SELECT a.occurred_at, e.full_name, a.action, a.old_value::text AS old_value, a.new_value::text AS new_value, a.reason
                FROM audit_log a LEFT JOIN employee e ON e.id = a.employee_id
                WHERE a.entity_type = 'product' AND a.entity_id = :id
                ORDER BY a.occurred_at DESC, a.id DESC LIMIT 200""")
                .param("id", String.valueOf(id))
                .query((rs, n) -> new ProductModels.HistoryRow(rs.getTimestamp("occurred_at").toInstant(), rs.getString("full_name"),
                        rs.getString("action"), rs.getString("old_value"), rs.getString("new_value"), rs.getString("reason")))
                .list();
    }

    // ===== Yozish =====

    @Transactional
    ProductDetail create(ProductRequest r) {
        return create(r, null);
    }

    /** {@code presetCode} — import uchun (masalan, SmartUp kodi saqlansin); band bo'lsa xato. */
    @Transactional
    ProductDetail create(ProductRequest r, String presetCode) {
        return create(r, presetCode, false);
    }

    /**
     * Ommaviy import (katalog importi, KOʻCH): chaqiruvchi tranzaksiyada {@link #lockNamesForImport} olingan va fayl qatorlari bazaga qarshi
     * oldindan (shu qulf ostida) tekshirilgan — har qatorga alohida nom qulfi va dublikat / shtrix-kod / maʼlumotnoma soʻrovlari
     * qilinmaydi (20 000 qator = 20 000 advisory qulf → «out of shared memory»). Zaxira — bazadagi UNIQUE indekslar.
     */
    @Transactional
    ProductDetail createImported(ProductRequest r, String presetCode) {
        return create(r, presetCode, true, true);
    }

    /**
     * Eski Excel importi ({@link ProductExcel}): chaqiruvchi tranzaksiyada {@link #lockNamesForImport} (eksklyuziv) olingan — qatorga
     * alohida nomlar maydoni / nom qulfi olinmaydi, lekin barcha tekshiruvlar (maʼlumotnomalar, shtrix-kod egasi, nom dublikati) yakka
     * yaratishdagidek har qatorda bajariladi. Eksklyuziv qulf ostida dublikat tekshiruvi parallel yaratish bilan poygaga kirmaydi.
     * <p><b>Faqat {@link #lockNamesForImport} ostida chaqiriladi</b> (shu tranzaksiyada oldin olingan) — aks holda nom dublikati
     * tekshiruvi parallel yaratish bilan poygaga kiradi.
     */
    @Transactional
    ProductDetail createUnderImportLock(ProductRequest r, String presetCode) {
        return create(r, presetCode, false, true);
    }

    private ProductDetail create(ProductRequest r, String presetCode, boolean imported) {
        return create(r, presetCode, imported, imported);
    }

    /** {@code importLockHeld} — {@link #lockNamesForImport} shu tranzaksiyada olingan: qatorga qulf olinmaydi. */
    private ProductDetail create(ProductRequest r, String presetCode, boolean imported, boolean importLockHeld) {
        if (!importLockHeld) {
            // Qulf tartibi: nomlar maydoni (umumiy) — har qanday qator qulfidan OLDIN (import bilan deadlock boʻlmasin)
            lockNameSpaceShared();
        }
        Normalized n = validate(r, null, imported);
        if (!imported) {
            findDuplicateName(r.name(), r.manufacturerId(), null, !importLockHeld);
        }
        // DP1.2: yangi mahsulotda kamida bitta shtrix-kod; istisno — products.noBarcode + sabab (audit)
        String noBarcodeReason = null;
        if (n.barcodes().isEmpty()) {
            if (!currentHas("products.noBarcode")) {
                throw YuzplusException.badRequest("product.barcodeRequired");
            }
            if (r.noBarcodeReason() == null || r.noBarcodeReason().isBlank()) {
                throw YuzplusException.badRequest("product.noBarcodeReasonRequired");
            }
            noBarcodeReason = r.noBarcodeReason().strip();
        }
        if (presetCode == null && r.code() != null && !r.code().isBlank()) {
            presetCode = r.code().strip();
        }
        if (presetCode != null && codeTaken(presetCode)) {
            throw YuzplusException.conflict("product.codeTaken", presetCode);
        }
        Optional<Long> inserted = insert(presetCode != null ? presetCode : newCode(), n);
        // Tekshiruvdan keyin kodni parallel soʻrov band qilgan: avtomatik kod — qayta tanlanadi, qoʻlda berilgani — 409
        for (int i = 0; inserted.isEmpty() && presetCode == null && i < 10; i++) {
            inserted = insert(newCode(), n);
        }
        if (inserted.isEmpty()) {
            if (presetCode == null) {
                throw new IllegalStateException("Bo'sh mahsulot kodi topilmadi");
            }
            throw YuzplusException.conflict("product.codeTaken", presetCode);
        }
        long id = inserted.get();
        saveBarcodes(id, n.barcodes());
        saveLocations(id, r.locations());
        refreshSearchText(id);
        ProductDetail created = find(id).orElseThrow();
        audit.record(AuditEntry.of("product.create", "product", id).change(null, snapshot(created)));
        if (noBarcodeReason != null) {
            audit.record(AuditEntry.of("product.noBarcode", "product", id).change(null, Map.of("reason", noBarcodeReason)));
        }
        return created;
    }

    /** Yangi mahsulot qatori; kod band boʻlsa — boʻsh (tranzaksiya buzilmaydi). */
    private Optional<Long> insert(String code, Normalized n) {
        return jdbc.sql("""
                INSERT INTO product (code, name, contract_name, classifier_name, manufacturer_id, category_id, country_id, unit_id,
                                     supply_employee_id, ikpu, farm_id, controlled, marked, prescription, vat_rate, min_qty, max_qty,
                                     dosage_form, dose, pack_qty, per_pack, note, vat_exempt, mnn)
                VALUES (:code, :name, :contract, :classifier, :manufacturer, :category, :country, :unit, :supply, :ikpu, :farm,
                        :controlled, :marked, :prescription, :vat, :min, :max, :form, :dose, :pack, :perPack, :note, :vatExempt, :mnn)
                ON CONFLICT (code) DO NOTHING
                RETURNING id""")
                .param("code", code)
                .params(n.params())
                .query(Long.class)
                .optional();
    }

    @Transactional
    ProductDetail update(long id, ProductRequest r) {
        // Qulf tartibi: avval nomlar maydoni (umumiy), keyin mahsulot qatori (FOR UPDATE). Teskarisi importning eksklyuziv qulfi
        // + FOR KEY SHARE (yangi qatorlar P ga havola qiladi) bilan aylana hosil qiladi.
        lockNameSpaceShared();
        ProductDetail before = lock(id);
        Normalized n = validate(r, before, false);
        checkDuplicateName(r.name(), r.manufacturerId(), id);
        if (before.hasMovements()
                && (before.unit().id() != r.unitId()
                        || !Objects.equals(before.perPack(), r.perPack())
                        || before.controlled() != r.controlled()
                        || before.marked() != r.marked())) {
            throw YuzplusException.conflict("product.lockedByMovements");
        }
        if (r.code() != null && !r.code().isBlank() && !r.code().strip().equals(before.code())) {
            changeCode(id, r.code().strip(), FORM_CODE_REASON);
            before = find(id).orElseThrow();
        }
        jdbc.sql("""
                UPDATE product SET name = :name, contract_name = :contract, classifier_name = :classifier,
                       manufacturer_id = :manufacturer, category_id = :category, country_id = :country, unit_id = :unit,
                       supply_employee_id = :supply, ikpu = :ikpu, farm_id = :farm, controlled = :controlled, marked = :marked,
                       prescription = :prescription, vat_rate = :vat, min_qty = :min, max_qty = :max,
                       dosage_form = :form, dose = :dose, pack_qty = :pack, per_pack = :perPack, note = :note,
                       vat_exempt = :vatExempt, mnn = :mnn, updated_at = now(), version = version + 1
                WHERE id = :id""")
                .params(n.params())
                .param("id", id)
                .update();
        jdbc.sql("DELETE FROM product_barcode WHERE product_id = :id").param("id", id).update();
        saveBarcodes(id, n.barcodes());
        saveLocations(id, r.locations());
        refreshSearchText(id);
        ProductDetail after = find(id).orElseThrow();
        audit.record(AuditEntry.of("product.update", "product", id).change(snapshot(before), snapshot(after)));
        return after;
    }

    /** V1T-3: markirovka bosqichidan hujjatlashtirishgacha boʻlgan (shu mahsulotli) buyurtmalar — belgi oʻzgarsa kodlar aralashadi. */
    private static final String ACTIVE_MARKING_ORDERS = """
            FROM sales_order o WHERE o.status IN ('MARKING', 'CHECKING', 'DOCUMENTING')
              AND EXISTS (SELECT 1 FROM sales_order_line l WHERE l.order_id = o.id AND l.product_id = :id)""";

    @Transactional(readOnly = true)
    ProductModels.FlagsCheck flagsCheck(long id) {
        ProductDetail p = find(id).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        long stock = jdbc.sql("SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = :id")
                .param("id", id).query(Long.class).single();
        long active = jdbc.sql("SELECT count(*) " + ACTIVE_MARKING_ORDERS).param("id", id).query(Long.class).single();
        List<String> numbers = jdbc.sql("SELECT o.number " + ACTIVE_MARKING_ORDERS + " ORDER BY o.id LIMIT 20").param("id", id)
                .query(String.class).list();
        return new ProductModels.FlagsCheck(p.marked(), p.controlled(), p.hasMovements(), stock, active, numbers);
    }

    /**
     * V1T-3 (egasi 03.12.2026): «Markirovka majburiy» / «Nazoratdagi» belgilarini harakatdan keyin oʻzgartirish ({@code products.flagsOverride},
     * standart Direktor). Faqat shu ikki belgi; markirovka…hujjatlashtirish bosqichida shu mahsulotli buyurtma boʻlsa — rad etiladi.
     * Yangi qiymat faqat hali markirovkaga yetmagan buyurtmalarga taʼsir qiladi. Sabab majburiy, audit (eski/yangi qiymat, sabab).
     */
    @Transactional
    ProductDetail overrideFlags(long id, boolean marked, boolean controlled, String reason) {
        ProductDetail before = lock(id);
        if (before.marked() == marked && before.controlled() == controlled) {
            return before;
        }
        long active = jdbc.sql("SELECT count(*) " + ACTIVE_MARKING_ORDERS).param("id", id).query(Long.class).single();
        if (active > 0) {
            throw YuzplusException.conflict("product.flagsActiveOrders", active);
        }
        jdbc.sql("UPDATE product SET marked = :m, controlled = :c, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("m", marked).param("c", controlled).param("id", id).update();
        audit.record(AuditEntry.of("product.flagsOverride", "product", id)
                .change(Map.of("marked", before.marked(), "controlled", before.controlled()),
                        Map.of("marked", marked, "controlled", controlled, "reason", reason.strip())));
        return find(id).orElseThrow();
    }

    /** Kodni o'zgartirish (SPEC 6-1): tarixga yoziladi, eski kod qayta ishlatilmaydi. */
    @Transactional
    ProductDetail changeCode(long id, String newCode, String reason) {
        ProductDetail before = lock(id);
        if (before.code().equals(newCode)) {
            return before;
        }
        if (codeTaken(newCode)) {
            throw YuzplusException.conflict("product.codeTaken", newCode);
        }
        jdbc.sql("UPDATE product SET code = :c, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("c", newCode)
                .param("id", id)
                .update();
        jdbc.sql("""
                INSERT INTO product_code_history (product_id, old_code, new_code, reason, employee_id)
                VALUES (:id, :old, :new, :reason, :emp)""")
                .param("id", id)
                .param("old", before.code())
                .param("new", newCode)
                .param("reason", reason.strip())
                .param("emp", currentActor.current().map(a -> a.employeeId()).orElse(null))
                .update();
        refreshSearchText(id);
        audit.record(AuditEntry.of("product.codeChange", "product", id)
                .change(Map.of("code", before.code()), Map.of("code", newCode))
                .withReason(reason.strip()));
        return find(id).orElseThrow();
    }

    @Transactional
    ProductDetail setActive(long id, boolean active, String reason) {
        ProductDetail before = lock(id);
        if (before.active() == active) {
            return before;
        }
        jdbc.sql("UPDATE product SET active = :a, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("a", active)
                .param("id", id)
                .update();
        var entry = AuditEntry.of(active ? "product.activate" : "product.deactivate", "product", id)
                .change(Map.of("active", before.active()), Map.of("active", active));
        audit.record(reason == null || reason.isBlank() ? entry : entry.withReason(reason.strip()));
        return find(id).orElseThrow();
    }

    /** Ishlab chiqaruvchi nomi o'zgarganda — uning mahsulotlari qidiruv matni yangilanadi. */
    @Transactional
    public void refreshByManufacturer(long manufacturerId) {
        jdbc.sql("SELECT id FROM product WHERE manufacturer_id = :m")
                .param("m", manufacturerId)
                .query(Long.class)
                .list()
                .forEach(this::refreshSearchText);
    }

    // ===== Ichki =====

    private record Normalized(Map<String, Object> params, Set<String> barcodes) {}

    /** {@code imported} — ommaviy import: maʼlumotnomalar import boshida faol roʻyxatdan olingan, shtrix-kodlar — oldindan tekshirilgan. */
    private Normalized validate(ProductRequest r, ProductDetail current, boolean imported) {
        if (!imported) {
            checkRef("manufacturer", r.manufacturerId(), current == null || current.manufacturer() == null ? null : current.manufacturer().id());
            checkRef("category", r.categoryId(), current == null || current.category() == null ? null : current.category().id());
            checkRef("country", r.countryId(), current == null || current.country() == null ? null : current.country().id());
            checkRef("unit", r.unitId(), current == null ? null : current.unit().id());
        }
        if (r.supplyEmployeeId() != null) {
            boolean ok = jdbc.sql("SELECT EXISTS (SELECT 1 FROM employee WHERE id = :id AND status = 'ACTIVE')")
                    .param("id", r.supplyEmployeeId())
                    .query(Boolean.class)
                    .single();
            Long was = current == null || current.supplyEmployee() == null ? null : current.supplyEmployee().id();
            if (!ok && !Objects.equals(was, r.supplyEmployeeId())) {
                throw YuzplusException.badRequest("product.supplyEmployeeUnknown");
            }
        }
        if (r.minQty() != null && r.maxQty() != null && r.minQty() > r.maxQty()) {
            throw YuzplusException.badRequest("product.minMax");
        }
        BigDecimal vat = new BigDecimal(r.vatRate()).setScale(2, RoundingMode.HALF_UP);
        if (vat.compareTo(BigDecimal.ZERO) < 0 || vat.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw YuzplusException.badRequest("validation.vatRate");
        }
        if (Boolean.TRUE.equals(r.vatExempt()) && vat.signum() != 0) {
            throw YuzplusException.badRequest("product.vatExemptRate");
        }
        Set<String> barcodes = new LinkedHashSet<>();
        if (r.barcodes() != null) {
            for (String b : r.barcodes()) {
                if (b != null && !b.isBlank()) {
                    barcodes.add(b.strip());
                }
            }
        }
        for (String b : imported ? Set.<String>of() : barcodes) {
            Optional<String> owner = jdbc.sql("""
                    SELECT p.code || ' ' || p.name FROM product_barcode b JOIN product p ON p.id = b.product_id
                    WHERE b.barcode = :b AND b.product_id <> :id""")
                    .param("b", b)
                    .param("id", current == null ? 0L : current.id())
                    .query(String.class)
                    .optional();
            if (owner.isPresent()) {
                throw YuzplusException.conflict("product.barcodeTaken", b, owner.get());
            }
        }
        Map<String, Object> p = new HashMap<>();
        p.put("name", r.name().strip());
        p.put("contract", blankToNull(r.contractName()));
        p.put("classifier", blankToNull(r.classifierName()));
        p.put("mnn", blankToNull(r.mnn()));
        p.put("manufacturer", r.manufacturerId());
        p.put("category", r.categoryId());
        p.put("country", r.countryId());
        p.put("unit", r.unitId());
        p.put("supply", r.supplyEmployeeId());
        p.put("ikpu", blankToNull(r.ikpu()));
        p.put("farm", blankToNull(r.farmId()));
        p.put("controlled", r.controlled());
        p.put("marked", r.marked());
        p.put("prescription", r.prescription());
        p.put("vat", vat);
        p.put("min", r.minQty());
        p.put("max", r.maxQty());
        p.put("form", r.dosageForm() == null ? null : r.dosageForm().name());
        p.put("dose", blankToNull(r.dose()));
        p.put("pack", r.packQty());
        p.put("perPack", r.perPack());
        p.put("note", blankToNull(r.note()));
        p.put("vatExempt", Boolean.TRUE.equals(r.vatExempt()));
        return new Normalized(p, barcodes);
    }

    /** Ma'lumotnoma yozuvi mavjud va faol bo'lishi kerak (agar o'zgartirilayotgan bo'lsa). Jadval nomi — faqat ichki ro'yxatdan. */
    private void checkRef(String table, Long id, Long currentId) {
        if (id == null || Objects.equals(id, currentId)) {
            return;
        }
        boolean ok = jdbc.sql("SELECT EXISTS (SELECT 1 FROM " + table + " WHERE id = :id AND active)")
                .param("id", id)
                .query(Boolean.class)
                .single();
        if (!ok) {
            throw YuzplusException.badRequest("product.refUnknown");
        }
    }

    /** O13: yangi mahsulot shakli uchun — joysiz omborlar ro'yxati. */
    @Transactional(readOnly = true)
    List<ProductModels.Location> locationWarehouses() {
        return locations(-1L);
    }

    /** O13: xodim doirasidagi faol omborlar va ulardagi joy (joy berilmagani — null). */
    private List<ProductModels.Location> locations(long productId) {
        Actor actor = currentActor.current().orElse(null);
        boolean all = actor == null || actor.allBranches();
        return jdbc.sql("""
                SELECT w.id, w.name, b.name AS branch, l.location
                FROM warehouse w JOIN branch b ON b.id = w.branch_id
                LEFT JOIN product_location l ON l.warehouse_id = w.id AND l.product_id = :p
                WHERE (w.active OR l.location IS NOT NULL) AND (:all OR w.branch_id = :b)
                ORDER BY lower(b.name), lower(w.name), w.id""")
                .param("p", productId)
                .param("all", all)
                .param("b", actor == null || actor.branchId() == null ? -1L : actor.branchId())
                .query((rs, n) -> new ProductModels.Location(rs.getLong("id"), rs.getString("name"), rs.getString("branch"),
                        rs.getString("location")))
                .list();
    }

    /**
     * O13 (import ustuni «Hudud»): joy xodim filialining asosiy (birinchi faol) omboriga yoziladi. Bo'sh yoki ombor topilmasa — null.
     */
    List<ProductModels.LocationInput> defaultLocation(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        Long branch = currentActor.current().map(Actor::branchId).orElse(null);
        return jdbc.sql("SELECT id FROM warehouse WHERE active AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b) ORDER BY id LIMIT 1")
                .param("b", branch)
                .query(Long.class)
                .optional()
                .map(w -> List.of(new ProductModels.LocationInput(w, location.strip())))
                .orElse(null);
    }

    /** O13: joylarni saqlash ({@code null} — o'zgartirilmaydi; bo'sh joy — o'chiriladi). Faqat xodim filialidagi omborlar. */
    private void saveLocations(long productId, List<ProductModels.LocationInput> list) {
        if (list == null) {
            return;
        }
        Actor actor = currentActor.current().orElse(null);
        Set<Long> seen = new java.util.HashSet<>();
        for (ProductModels.LocationInput in : list) {
            if (in == null || in.warehouseId() == null || !seen.add(in.warehouseId())) {
                continue;
            }
            Long branch = jdbc.sql("SELECT branch_id FROM warehouse WHERE id = :w")
                    .param("w", in.warehouseId())
                    .query(Long.class)
                    .optional()
                    .orElseThrow(() -> YuzplusException.badRequest("product.locationWarehouse"));
            if (actor != null && !actor.canAccessBranch(branch)) {
                throw YuzplusException.forbidden("auth.forbidden");
            }
            String loc = blankToNull(in.location());
            if (loc == null) {
                jdbc.sql("DELETE FROM product_location WHERE product_id = :p AND warehouse_id = :w")
                        .param("p", productId)
                        .param("w", in.warehouseId())
                        .update();
            } else {
                jdbc.sql("""
                        INSERT INTO product_location (product_id, warehouse_id, location) VALUES (:p, :w, :l)
                        ON CONFLICT (product_id, warehouse_id) DO UPDATE SET location = excluded.location, updated_at = now()""")
                        .param("p", productId)
                        .param("w", in.warehouseId())
                        .param("l", loc)
                        .update();
            }
        }
    }

    private void saveBarcodes(long productId, Set<String> barcodes) {
        for (String b : barcodes) {
            jdbc.sql("INSERT INTO product_barcode (product_id, barcode) VALUES (:p, :b)")
                    .param("p", productId)
                    .param("b", b)
                    .update();
        }
    }

    /** «Topilgan joy qator ostida»: so'z jadvalda ko'rinmaydigan maydonda (shtrix-kod, shartnoma/klassifikator nomi) topilgan bo'lsa. */
    private List<ProductRow> withMatches(List<ProductRow> items, String query) {
        record Hidden(long id, String contractName, String classifierName, String barcodes) {}
        Map<Long, Hidden> hidden = new HashMap<>();
        jdbc.sql("""
                SELECT p.id, p.contract_name, p.classifier_name,
                       (SELECT string_agg(b.barcode, ' ' ORDER BY b.id) FROM product_barcode b WHERE b.product_id = p.id) AS barcodes
                FROM product p WHERE p.id IN (:ids)""")
                .param("ids", items.stream().map(ProductRow::id).toList())
                .query(Hidden.class)
                .list()
                .forEach(h -> hidden.put(h.id(), h));
        List<ProductRow> out = new ArrayList<>(items.size());
        for (ProductRow r : items) {
            Hidden h = hidden.get(r.id());
            List<SearchMatch> candidates = new ArrayList<>();
            if (h != null) {
                if (h.barcodes() != null) {
                    for (String b : h.barcodes().split(" ")) {
                        candidates.add(new SearchMatch("BARCODE", b));
                    }
                }
                candidates.add(new SearchMatch("CONTRACT_NAME", h.contractName()));
                candidates.add(new SearchMatch("CLASSIFIER_NAME", h.classifierName()));
            }
            // V1Y-1: MNN roʻyxatda nom ostida koʻrinadi — «topilgan joy» qatori kerak emas
            SearchMatch m = SearchMatch.hidden(query, Arrays.asList(r.code(), r.name(), r.manufacturer(), r.mnn()), candidates).orElse(null);
            out.add(m == null ? r : r.withMatch(m));
        }
        return out;
    }

    private List<String> barcodes(long productId) {
        return jdbc.sql("SELECT barcode FROM product_barcode WHERE product_id = :p ORDER BY id")
                .param("p", productId)
                .query(String.class)
                .list();
    }

    void refreshSearchText(long id) {
        record Texts(String code, String name, String contractName, String classifierName, String manufacturer, String mnn) {}
        Texts t = jdbc.sql("""
                SELECT p.code, p.name, p.contract_name, p.classifier_name, m.name AS manufacturer, p.mnn
                FROM product p LEFT JOIN manufacturer m ON m.id = p.manufacturer_id WHERE p.id = :id""")
                .param("id", id)
                .query(Texts.class)
                .single();
        List<String> fields = new ArrayList<>(List.of(t.code(), t.name()));
        if (t.contractName() != null) {
            fields.add(t.contractName());
        }
        if (t.classifierName() != null) {
            fields.add(t.classifierName());
        }
        if (t.manufacturer() != null) {
            fields.add(t.manufacturer());
        }
        if (t.mnn() != null) {
            fields.add(t.mnn());
        }
        fields.addAll(barcodes(id));
        jdbc.sql("UPDATE product SET search_text = :s WHERE id = :id")
                .param("s", SearchText.of(fields.toArray(String[]::new)))
                .param("id", id)
                .update();
    }

    /** Shakl uchun bo'sh kod taklifi (band qilinmaydi — saqlashda yana tekshiriladi). */
    @Transactional(readOnly = true)
    String suggestCode() {
        return newCode();
    }

    static boolean currentHasAuthority(String authority) {
        return currentHas(authority);
    }

    private static boolean currentHas(String authority) {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }

    /**
     * Mahsulot nomlari maydonining umumiy qulfi: yakka yaratish / tahrir — umumiy ({@code _shared}, bir-biriga xalal bermaydi), ommaviy
     * import — eksklyuziv ({@link #lockNamesForImport}). Import qulfni olgach: undan oldin boshlangan yakka yaratishlar tugagan (natijasi
     * importning tekshiruvida koʻrinadi), keyingilari import tugashini kutadi (importda yaratilganlarni koʻradi).
     */
    private static final String NAME_SPACE_KEY = "hashtext('product-name-space')::bigint # yuzplus_lock_salt()";

    /**
     * Ommaviy import (katalog importi, koʻchirish ustasi, eski Excel importi): bitta eksklyuziv qulf (har qatorga emas) — fayl
     * tekshiruvidan oldin, import tranzaksiyasida. Cheksiz kutmaydi: boshqa import qulfni ushlab tursa ≤ 5 s qayta urinib
     * ({@code pg_try_advisory_xact_lock}) 409 {@code product.importInProgress}. Tranzaksiya sozlamalari ({@code lock_timeout},
     * {@code statement_timeout}) oʻzgartirilmaydi: koʻchirish ustasida shu tranzaksiya keyin ombor / qoldiq / qarz yozadi va
     * {@code FOR UPDATE} bilan kutishi mumkin — chegara ularga tarqalmasin.
     */
    void lockNamesForImport() {
        awaitNameSpace("pg_try_advisory_xact_lock");
    }

    /** Yakka yaratish / tahrirda nomlar maydonini kutish chegarasi: import ketayotganda soʻrov cheksiz osilib qolmasin. */
    static final long NAME_SPACE_WAIT_MS = 5_000;

    /**
     * Yakka yaratish / tahrir: nomlar maydonining umumiy qulfi — chegaralangan kutish bilan ({@code pg_try_advisory_xact_lock_shared}
     * qayta urinish; {@code lock_timeout} ishlatilmaydi — tranzaksiya buzilmaydi va sozlama qolgan soʻrovlarga oʻtmaydi). Ommaviy import
     * eksklyuziv qulfni 5 s dan koʻp ushlab tursa — 409 {@code product.importInProgress}. Shu tranzaksiyada
     * qulf allaqachon olingan boʻlsa (eksklyuziv yoki umumiy) — darhol oʻtadi.
     */
    void lockNameSpaceShared() {
        awaitNameSpace("pg_try_advisory_xact_lock_shared");
    }

    /** Nomlar maydoni qulfini {@code tryFn} bilan {@link #NAME_SPACE_WAIT_MS} gacha qayta urinib oladi; olmasa — 409. */
    private void awaitNameSpace(String tryFn) {
        long deadline = System.nanoTime() + NAME_SPACE_WAIT_MS * 1_000_000L;
        long pause = 25;
        while (true) {
            Boolean got = jdbc.sql("SELECT " + tryFn + "(" + NAME_SPACE_KEY + ")").query(Boolean.class).single();
            if (Boolean.TRUE.equals(got)) {
                return;
            }
            long left = (deadline - System.nanoTime()) / 1_000_000L;
            if (left <= 0) {
                throw YuzplusException.conflict("product.importInProgress");
            }
            try {
                Thread.sleep(Math.min(pause, left));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw YuzplusException.conflict("product.importInProgress");
            }
            pause = Math.min(pause * 2, 250);
        }
    }

    /**
     * DP1.1 QATTIQ TAQIQ: ishlab chiqaruvchi + normallashtirilgan nom ({@code product_norm_name}) bir xil boʻlsa — rad
     * (mavjud kartaga havola bilan). Parallel yaratishda — tranzaksiya qulfi (+ bazada UNIQUE indeks).
     */
    void checkDuplicateName(String name, Long manufacturerId, Long selfId) {
        findDuplicateName(name, manufacturerId, selfId, true);
    }

    /** {@code lock=false} — faqat {@link #lockNamesForImport} (eksklyuziv) ostida: u nomlar maydonidagi barcha yozuvchilarni toʻxtatadi. */
    private void findDuplicateName(String name, Long manufacturerId, Long selfId, boolean lock) {
        if (name == null || name.isBlank()) {
            return;
        }
        String norm = jdbc.sql("SELECT product_norm_name(:n)").param("n", name.strip()).query(String.class).single();
        if (lock) {
            jdbc.sql("SELECT pg_advisory_xact_lock_shared(" + NAME_SPACE_KEY + ")").query((rs, i) -> 1).list();
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('product-name:' || :m || ':' || :n)::bigint # yuzplus_lock_salt())")
                    .param("m", manufacturerId == null ? 0L : manufacturerId).param("n", norm).query((rs, i) -> 1).list();
        }
        jdbc.sql("""
                SELECT id, code, name FROM product
                WHERE coalesce(manufacturer_id, 0) = :m AND norm_name = :n AND id <> :self
                ORDER BY active DESC, id LIMIT 1""")
                .param("m", manufacturerId == null ? 0L : manufacturerId)
                .param("n", norm)
                .param("self", selfId == null ? -1L : selfId)
                .query((rs, i) -> new Object[] {rs.getLong(1), rs.getString(2), rs.getString(3)})
                .optional()
                .ifPresent(x -> {
                    throw YuzplusException.conflict("product.duplicateName", x[1], x[2]).withRef("product", (Long) x[0]);
                });
    }

    /**
     * DP1.4: ehtimoliy dublikatlar (faqat koʻrish): bir xil ishlab chiqaruvchi va normallashtirilgan nomi bir xil yoki
     * oʻxshash (≥ 0,6). Har tomonda — jami qoldiq va oxirgi harakat. Birlashtirish — DP2 (egasi tasdigʻi).
     */
    @Transactional(readOnly = true)
    List<ProductModels.PossibleDuplicate> possibleDuplicates() {
        jdbc.sql("SELECT set_config('pg_trgm.similarity_threshold', '0.6', true)").query(String.class).single();
        return jdbc.sql("""
                WITH pairs AS (
                    SELECT a.id AS a_id, b.id AS b_id, similarity(a.norm_name, b.norm_name) AS sim, a.norm_name = b.norm_name AS exact
                    FROM product a JOIN product b ON b.id > a.id AND coalesce(b.manufacturer_id, 0) = coalesce(a.manufacturer_id, 0)
                         AND b.norm_name % a.norm_name AND a.merged_into IS NULL AND b.merged_into IS NULL
                    ORDER BY exact DESC, sim DESC LIMIT 300)
                SELECT pr.sim, pr.exact,
                       a.id, a.code, a.name, ma.name AS a_maker, a.active,
                       (SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = a.id) AS a_stock,
                       (SELECT max(occurred_at) FROM stock_move WHERE product_id = a.id) AS a_last,
                       b.id, b.code, b.name, b.active,
                       (SELECT coalesce(sum(qty), 0) FROM stock_balance WHERE product_id = b.id) AS b_stock,
                       (SELECT max(occurred_at) FROM stock_move WHERE product_id = b.id) AS b_last
                FROM pairs pr JOIN product a ON a.id = pr.a_id JOIN product b ON b.id = pr.b_id
                LEFT JOIN manufacturer ma ON ma.id = a.manufacturer_id
                ORDER BY pr.exact DESC, pr.sim DESC, a.name""")
                .query((rs, i) -> {
                    var aLast = rs.getTimestamp(9);
                    var bLast = rs.getTimestamp(15);
                    return new ProductModels.PossibleDuplicate(
                            new ProductModels.DupSide(rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(8),
                                    aLast == null ? null : aLast.toInstant(), rs.getBoolean(7)),
                            new ProductModels.DupSide(rs.getLong(10), rs.getString(11), rs.getString(12), rs.getString(6), rs.getLong(14),
                                    bLast == null ? null : bLast.toInstant(), rs.getBoolean(13)),
                            new BigDecimal(rs.getString(1)).setScale(2, RoundingMode.HALF_UP).toPlainString(), rs.getBoolean(2));
                })
                .list();
    }

    /** DP1.3: oʻxshash nomlar (pg_trgm ≥ 0,6, 5 tagacha) — «Shu mahsulotmi?». */
    List<Ref> similar(String name, Long excludeId) {
        if (name == null || name.strip().length() < 3) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT id, name FROM product
                WHERE id <> :ex AND norm_name % product_norm_name(:n) AND similarity(norm_name, product_norm_name(:n)) >= 0.6
                ORDER BY similarity(norm_name, product_norm_name(:n)) DESC, active DESC, id LIMIT 5""")
                .param("n", name.strip())
                .param("ex", excludeId == null ? 0L : excludeId)
                .query((rs, i) -> new Ref(rs.getLong("id"), rs.getString("name")))
                .list();
    }

    /** Dublikatlar: shu nom + ishlab chiqaruvchi, kod egasi (yoki eski kod), shtrix-kod egalari. {@code excludeId} — tahrirdagi mahsulot. */
    @Transactional(readOnly = true)
    ProductModels.DuplicateCheck duplicates(String name, Long manufacturerId, String code, List<String> barcodes, Long excludeId) {
        long ex = excludeId == null ? 0L : excludeId;
        Ref sameName = null;
        if (name != null && !name.isBlank() && manufacturerId != null) {
            sameName = jdbc.sql("""
                    SELECT id, name FROM product
                    WHERE norm_name = product_norm_name(:n) AND manufacturer_id = :m AND id <> :ex
                    ORDER BY active DESC, id LIMIT 1""")
                    .param("n", name.strip())
                    .param("m", manufacturerId)
                    .param("ex", ex)
                    .query((rs, i) -> new Ref(rs.getLong("id"), rs.getString("name")))
                    .optional()
                    .orElse(null);
        }
        Ref codeOwner = null;
        if (code != null && code.matches("^[1-9][0-9]{7}$")) {
            codeOwner = jdbc.sql("""
                    SELECT p.id, p.name FROM product p
                    WHERE p.id <> :ex AND (p.code = :c
                        OR EXISTS (SELECT 1 FROM product_code_history h WHERE h.product_id = p.id AND h.old_code = :c))
                    LIMIT 1""")
                    .param("c", code)
                    .param("ex", ex)
                    .query((rs, i) -> new Ref(rs.getLong("id"), rs.getString("name")))
                    .optional()
                    .orElse(null);
        }
        List<ProductModels.BarcodeOwner> owners = new ArrayList<>();
        for (String b : barcodes == null ? List.<String>of() : barcodes) {
            if (b == null || b.isBlank()) {
                continue;
            }
            jdbc.sql("""
                    SELECT p.id, p.name FROM product_barcode b JOIN product p ON p.id = b.product_id
                    WHERE b.barcode = :b AND b.product_id <> :ex LIMIT 1""")
                    .param("b", b.strip())
                    .param("ex", ex)
                    .query((rs, i) -> new ProductModels.BarcodeOwner(b.strip(), new Ref(rs.getLong("id"), rs.getString("name"))))
                    .optional()
                    .ifPresent(owners::add);
        }
        return new ProductModels.DuplicateCheck(sameName, codeOwner, owners, similar(name, excludeId));
    }

    /** Boʻsh tasodifiy kod: 10 000 000 – 89 999 999 (90 000 000 dan yuqorisi avtomatik berilmaydi — qoʻlda kiritish va testlar uchun). */
    private String newCode() {
        for (int i = 0; i < 50; i++) {
            String code = String.valueOf(10_000_000 + RANDOM.nextInt(80_000_000));
            if (!codeTaken(code)) {
                return code;
            }
        }
        throw new IllegalStateException("Bo'sh mahsulot kodi topilmadi");
    }

    boolean codeTaken(String code) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM product WHERE code = :c)
                    OR EXISTS (SELECT 1 FROM product_code_history WHERE old_code = :c)""")
                .param("c", code)
                .query(Boolean.class)
                .single();
    }

    private ProductDetail lock(long id) {
        jdbc.sql("SELECT id FROM product WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        return find(id).orElseThrow();
    }

    private static ProductRow row(ResultSet rs, int n) throws SQLException {
        String form = rs.getString("dosage_form");
        BigDecimal price = rs.getBigDecimal("price");
        return new ProductRow(rs.getLong("id"), rs.getString("code"), rs.getString("name"), rs.getString("contract_name"),
                rs.getString("classifier_name"), rs.getString("manufacturer"), rs.getString("category"), rs.getString("country"),
                form == null ? null : DosageForm.valueOf(form), rs.getString("dose"), rs.getString("unit"), Rows.intOrNull(rs, "pack_qty"),
                rs.getString("barcode"), rs.getString("ikpu"), rs.getString("farm_id"), rs.getString("supply_employee"),
                rs.getBoolean("controlled"), rs.getBoolean("marked"), rs.getBoolean("prescription"), vat(rs.getBigDecimal("vat_rate")),
                Rows.intOrNull(rs, "min_qty"), Rows.intOrNull(rs, "max_qty"), rs.getLong("stock"),
                price == null ? null : new uz.yuzplus.shared.money.Money(price).toString(), rs.getString("note"), rs.getBoolean("active"), null,
                rs.getString("location"), rs.getString("mnn"));
    }

    private static String vat(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static Ref ref(Long id, String name) {
        return id == null ? null : new Ref(id, name);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static Map<String, Object> snapshot(ProductDetail d) {
        Map<String, Object> m = new HashMap<>();
        m.put("code", d.code());
        m.put("name", d.name());
        m.put("contractName", d.contractName());
        m.put("classifierName", d.classifierName());
        m.put("mnn", d.mnn());
        m.put("manufacturerId", d.manufacturer() == null ? null : d.manufacturer().id());
        m.put("categoryId", d.category() == null ? null : d.category().id());
        m.put("countryId", d.country() == null ? null : d.country().id());
        m.put("unitId", d.unit().id());
        m.put("supplyEmployeeId", d.supplyEmployee() == null ? null : d.supplyEmployee().id());
        m.put("ikpu", d.ikpu());
        m.put("farmId", d.farmId());
        m.put("barcodes", d.barcodes());
        m.put("controlled", d.controlled());
        m.put("marked", d.marked());
        m.put("prescription", d.prescription());
        m.put("vatRate", d.vatRate());
        m.put("minQty", d.minQty());
        m.put("maxQty", d.maxQty());
        m.put("dosageForm", d.dosageForm() == null ? null : d.dosageForm().name());
        m.put("dose", d.dose());
        m.put("packQty", d.packQty());
        m.put("perPack", d.perPack());
        m.put("note", d.note());
        m.put("vatExempt", d.vatExempt());
        Map<String, String> loc = new java.util.TreeMap<>();
        d.locations().stream().filter(l -> l.location() != null).forEach(l -> loc.put(l.warehouse(), l.location()));
        m.put("locations", loc);
        return m;
    }
}
