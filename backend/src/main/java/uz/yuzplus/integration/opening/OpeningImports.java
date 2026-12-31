package uz.yuzplus.integration.opening;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.finance.opening.OpeningFinanceImport;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileDoc;
import uz.yuzplus.integration.opening.OpeningImportModels.Existing;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileGroup;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileIssue;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFilePreview;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileResult;
import uz.yuzplus.integration.opening.OpeningImportModels.Section;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileSection;
import uz.yuzplus.integration.opening.OpeningImportSheets.Field;
import uz.yuzplus.integration.opening.OpeningImportSheets.ParsedSheet;
import uz.yuzplus.integration.opening.OpeningImportSheets.SheetRow;
import uz.yuzplus.integration.opening.OpeningImportSheets.ValueError;
import uz.yuzplus.inventory.opening.OpeningGoodsImport;
import uz.yuzplus.shared.money.QtyScales;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.Texts;

/**
 * BQ1 — «SmartUp dan ko'chirish»: bitta Excel fayldan tovar, mijozlar qarzi, YB qarzi, kassa va bank boshlang'ich qoldig'i.
 * Ko'rib chiqish hech narsa yozmaydi. Yaratish — bitta tranzaksiyada: har ombor uchun tovar BQ qoralamasi, har filial×tur uchun
 * pul BQ qoralamasi (mavjud qoralama almashtiriladi; o'tkazilgani bo'lsa — xato), ixtiyoriy ravishda hammasi o'tkaziladi.
 * Qoidalar — mavjud BQ servislarida (yangi biznes qoidasi yo'q).
 */
@Service
class OpeningImports {

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    /** Nomlar boʻyicha oqim bilan oʻqish (tranzaksiya ichida kursor, butun natija xotiraga olinmaydi). */
    private final JdbcTemplate streaming;
    private final OpeningGoodsImport goods;
    private final OpeningFinanceImport finance;
    private final Texts texts;
    private final Clock clock;
    private final QtyScales qtyScales;

    OpeningImports(JdbcClient jdbc, JdbcTemplate template, OpeningGoodsImport goods, OpeningFinanceImport finance, Texts texts, Clock clock,
            QtyScales qtyScales) {
        this.jdbc = jdbc;
        this.streaming = new JdbcTemplate(Objects.requireNonNull(template.getDataSource()));
        this.streaming.setFetchSize(1_000);
        this.goods = goods;
        this.finance = finance;
        this.texts = texts;
        this.clock = clock;
        this.qtyScales = qtyScales;
    }

    /** Foydalanuvchi huquqlari (controller beradi). */
    record Rights(boolean goods, boolean finance, boolean cost, boolean approve) {}

    // ===== Reja (ko'rib chiqish va yaratish uchun umumiy) =====

    private record BranchRef(long id, String code, String name) {}

    private record WarehouseRef(long id, long branchId, String name) {}

    private record PartyRef(long id, boolean customer, boolean supplier) {}

    /** KOʻCH: shu koʻchirishda yaratiladigan (hali bazada yoʻq) kontragentlar — tekshirishda «topildi» deb sanaladi. */
    record Pending(Set<String> customerTins, Set<String> supplierTins) {

        static final Pending NONE = new Pending(Set.of(), Set.of());
    }

    /**
     * KOʻCH: koʻchirish ustasidan chaqirish. {@code pending} — tekshirishda hali yaratilmagan kontragentlar; {@code products} — fayldagi
     * mahsulot qatorlari qaysi mahsulot (yoki nega oʻtkazib yuborilgan); {@code catalogSheets} — katalog varaqlari («sarlavha topilmadi»
     * deb ogohlantirilmaydi).
     */
    record Context(Pending pending, ProductLinks products, Set<String> catalogSheets) {}

    /** KOʻCH-4: qoldiq faylida boʻlib katalogda yoʻq mahsulot (fayldagi kod, shtrix-kod, nom) — «Yetishmayotgan mahsulotlar» fayli uchun. */
    record MissingProduct(String code, String barcode, String name) {}

    /** KOʻCH: tekshiruv natijasi va yetishmayotgan mahsulotlar. */
    record Checked(OpeningFilePreview preview, List<MissingProduct> missing) {}

    /** Tekshirishdagi vaqtinchalik id (faqat {@link #preview}; qoʻllashda haqiqiy yozuvlar oʻqiladi). */
    private static final long PENDING_ID = -2L;

    private record AccountRef(long id, long branchId, String code, String name) {}

    /** Qoʻllanadigan guruh (bitta BQ hujjati) — umumiy tartib kaliti bilan ({@link #ORDER}). */
    private sealed interface Group permits GoodsGroup, FinanceGroup {
        OrderKey key();
    }

    private static final class GoodsGroup implements Group {
        final BranchRef branch;
        final WarehouseRef warehouse;
        final String sheet;
        final List<OpeningGoodsImport.Line> lines = new ArrayList<>();
        final List<Integer> rows = new ArrayList<>();
        long qty;
        BigDecimal cost = BigDecimal.ZERO;

        GoodsGroup(BranchRef branch, WarehouseRef warehouse, String sheet) {
            this.branch = branch;
            this.warehouse = warehouse;
            this.sheet = sheet;
        }

        @Override
        public OrderKey key() {
            return new OrderKey(Section.GOODS, branch.id(), warehouse.id());
        }
    }

    private static final class FinanceGroup implements Group {
        final Section section;
        final BranchRef branch;
        final String sheet;
        final List<OpeningFinanceImport.Line> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        FinanceGroup(Section section, BranchRef branch, String sheet) {
            this.section = section;
            this.branch = branch;
            this.sheet = sheet;
        }

        @Override
        public OrderKey key() {
            return new OrderKey(section, branch.id(), 0);
        }
    }

    private final class Plan {
        final Actor actor;
        final Rights rights;
        final LocalDate cutoff;
        final List<OpeningFileIssue> errors = new ArrayList<>();
        final List<OpeningFileIssue> warnings = new ArrayList<>();
        boolean truncated;
        final Map<Long, GoodsGroup> goodsGroups = new LinkedHashMap<>();
        final Map<String, FinanceGroup> financeGroups = new LinkedHashMap<>();
        final Map<Long, Existing> goodsExisting = new HashMap<>();
        final Map<String, Existing> financeExisting = new HashMap<>();

        // Ma'lumotnomalar
        final List<BranchRef> branches = new ArrayList<>();
        final List<WarehouseRef> warehouses = new ArrayList<>();
        final Map<String, Long> productByCode = new HashMap<>();
        /** KS5: kasr birlikli mahsulotlar aniqligi (miqdor faylda haqiqiy — «1,5» kg). */
        QtyScales.Scales scales = QtyScales.Scales.NONE;
        final Map<String, Long> productByBarcode = new HashMap<>();
        final Map<String, Long> productByName = new HashMap<>();
        final Map<String, PartyRef> partyByTin = new HashMap<>();
        final Map<String, PartyRef> partyByName = new HashMap<>();
        final List<AccountRef> accounts = new ArrayList<>();

        Pending pending = Pending.NONE;
        ProductLinks links = ProductLinks.NONE;
        final Map<String, MissingProduct> missing = new LinkedHashMap<>();

        Plan(Actor actor, Rights rights, LocalDate cutoff) {
            this.actor = actor;
            this.rights = rights;
            this.cutoff = cutoff;
        }

        void error(String sheet, Integer row, String key, Object... args) {
            if (errors.size() >= OpeningImportModels.MAX_ISSUES) {
                truncated = true;
                return;
            }
            errors.add(new OpeningFileIssue(sheet, row, texts.getIn(Texts.requestLocale(), key, args)));
        }

        void warn(String sheet, Integer row, String key, Object... args) {
            if (warnings.size() < OpeningImportModels.MAX_ISSUES) {
                warnings.add(new OpeningFileIssue(sheet, row, texts.getIn(Texts.requestLocale(), key, args)));
            }
        }
    }

    // ===== Ochiq amallar =====

    @Transactional(readOnly = true)
    OpeningFilePreview preview(Actor actor, Rights rights, InputStream in, String fileName, LocalDate cutoff) {
        return toPreview(plan(actor, rights, in, cutoff, Pending.NONE, null), fileName);
    }

    /** KOʻCH: tekshiruv + katalogda yoʻq mahsulotlar roʻyxati (hech narsa yozilmaydi). */
    @Transactional(readOnly = true)
    Checked check(Actor actor, Rights rights, InputStream in, String fileName, LocalDate cutoff, Context ctx) {
        Plan p = plan(actor, rights, in, cutoff, ctx.pending(), ctx);
        return new Checked(toPreview(p, fileName), List.copyOf(p.missing.values()));
    }

    @Transactional
    OpeningFileResult apply(Actor actor, Rights rights, InputStream in, String fileName, LocalDate cutoff, boolean post) {
        return apply(actor, rights, in, fileName, cutoff, post, null);
    }

    /** KOʻCH: {@code ctx} bilan — qoldiq varaqlari boʻsh boʻlsa hujjatsiz natija (faqat katalog koʻchirilyapti). */
    @Transactional
    OpeningFileResult apply(Actor actor, Rights rights, InputStream in, String fileName, LocalDate cutoff, boolean post, Context ctx) {
        requirePostRight(rights, post);
        Plan p = checkedPlan(actor, rights, in, cutoff, ctx);
        if (p.goodsGroups.isEmpty() && p.financeGroups.isEmpty()) {
            if (ctx != null) {
                return new OpeningFileResult(List.of(), post);
            }
            throw YuzplusException.badRequest("import.empty");
        }
        List<OpeningFileDoc> docs = write(actor, cutoff, post, List.of(new PlannedFile(p, fileName))).stream().map(FileDoc::doc).toList();
        return new OpeningFileResult(docs, post);
    }

    /** KOʻCH: koʻchirishdagi bitta qoldiq fayli. */
    record FileInput(byte[] bytes, String fileName, Context ctx) {}

    /** Yaratilgan (oʻtkazilgan) hujjat va u qaysi fayldan. */
    record FileDoc(OpeningFileDoc doc, String fileName) {}

    /**
     * KOʻCH: bir nechta qoldiq fayli — avval hammasi tekshiriladi, keyin hujjatlar BITTA umumiy tartibda ({@link #ORDER}: tovar → pul →
     * qarz, filial, ombor) yaratiladi va oʻtkaziladi — fayllar qaysi tartibda yuklangani natijaga ham, qulflar tartibiga ham taʼsir qilmaydi.
     * Bitta ombor (yoki filial × tur) ikki faylda boʻlsa — 400 {@code migration.sameGroup} (ikkinchisi birinchisini almashtirmasin).
     */
    @Transactional
    List<FileDoc> applyAll(Actor actor, Rights rights, List<FileInput> files, LocalDate cutoff, boolean post) {
        requirePostRight(rights, post);
        List<PlannedFile> planned = new ArrayList<>();
        for (FileInput f : files) {
            planned.add(new PlannedFile(checkedPlan(actor, rights, new java.io.ByteArrayInputStream(f.bytes()), cutoff, f.ctx()), f.fileName()));
        }
        return write(actor, cutoff, post, planned);
    }

    private static void requirePostRight(Rights rights, boolean post) {
        if (post && !rights.approve()) {
            throw YuzplusException.forbidden("openingImport.postForbidden");
        }
    }

    /** Reja; xato boʻlsa — hech narsa yozilmaydi. */
    private Plan checkedPlan(Actor actor, Rights rights, InputStream in, LocalDate cutoff, Context ctx) {
        Plan p = plan(actor, rights, in, cutoff, Pending.NONE, ctx);
        if (!p.errors.isEmpty()) {
            // Tekshirishdan keyin ham chiqsa — qayerda ekani bilan (birinchisi matnda, roʻyxat — «issues»)
            throw YuzplusException.badRequest("openingImport.hasErrors", p.errors.size() + (p.truncated ? "+" : ""), where(p.errors.getFirst()))
                    .withProperties(Map.of("issues", List.copyOf(p.errors.subList(0, Math.min(p.errors.size(), APPLY_ISSUES)))));
        }
        return p;
    }

    private record PlannedFile(Plan plan, String fileName) {}

    /**
     * Qoralamalar ham, oʻtkazish ham bitta umumiy tartibda ({@link #ORDER}) — fayldagi varaq / qator va fayllar tartibiga bogʻliq emas:
     * ikki parallel koʻchirish qulflarni (ombor, filial × tur, hisob, qoralama qatorlari) bir xil tartibda oladi — bir-birini kutib qolmaydi (hujjat raqami alohida
     * ulanishda beriladi, qulf ushlamaydi).
     */
    private List<FileDoc> write(Actor actor, LocalDate cutoff, boolean post, List<PlannedFile> files) {
        record Item(Group group, String fileName, String note) {}
        List<Item> items = new ArrayList<>();
        Map<OrderKey, String> owner = new HashMap<>();
        for (PlannedFile f : files) {
            String note = texts.getIn(Texts.UZ, "openingImport.note", f.fileName() == null ? "" : f.fileName());
            List<Group> groups = new ArrayList<>(f.plan().goodsGroups.values());
            groups.addAll(f.plan().financeGroups.values());
            for (Group g : groups) {
                String first = owner.putIfAbsent(g.key(), f.fileName());
                if (first != null) {
                    String where = g instanceof GoodsGroup gg ? gg.warehouse.name() : ((FinanceGroup) g).branch.name();
                    throw YuzplusException.badRequest("migration.sameGroup", where, first, f.fileName());
                }
                items.add(new Item(g, f.fileName(), note));
            }
        }
        items.sort(Comparator.comparing((Item i) -> i.group().key(), ORDER));
        List<FileDoc> docs = new ArrayList<>();
        for (Item item : items) {
            OpeningFileDoc doc = switch (item.group()) {
                case GoodsGroup g -> {
                    // Reja tuzishdagi «omborda BQ allaqachon oʻtkazilgan» tekshiruvi — endi oʻtkazish navbati ichida qayta: parallel import /
                    // oʻtkazish shu omborga ikkinchi BQ qoʻymasin (tartib — ORDER: filial, ombor id; qoralama qatori qulfidan oldin).
                    if (goods.lockForImport(g.warehouse.id()) == OpeningGoodsImport.Existing.POSTED) {
                        OpeningFileIssue issue = new OpeningFileIssue(g.sheet, null,
                                texts.getIn(Texts.requestLocale(), "openingImport.goodsPosted", g.warehouse.name()));
                        throw YuzplusException.badRequest("openingImport.hasErrors", "1", where(issue)).withProperties(Map.of("issues", List.of(issue)));
                    }
                    long id = goods.replaceDraft(actor, g.branch.id(), g.warehouse.id(), cutoff, g.lines, item.fileName(), item.note());
                    yield new OpeningFileDoc(Section.GOODS, id, goods.number(id), g.branch.id(), g.branch.name(), g.warehouse.name(), g.lines.size(), post);
                }
                case FinanceGroup g -> {
                    OpeningFinanceImport.Section s = OpeningFinanceImport.Section.valueOf(g.section.name());
                    long id = finance.replaceDraft(actor, s, g.branch.id(), cutoff, g.lines, item.note());
                    yield new OpeningFileDoc(g.section, id, finance.number(id), g.branch.id(), g.branch.name(), null, g.lines.size(), post);
                }
            };
            docs.add(new FileDoc(doc, item.fileName()));
        }
        if (post) {
            for (FileDoc d : docs) {
                if (d.doc().section() == Section.GOODS) {
                    goods.post(actor, d.doc().id());
                } else {
                    finance.post(actor, d.doc().id());
                }
            }
        }
        return docs;
    }

    /** Qoʻllash xatosidagi izohlar roʻyxati chegarasi. */
    private static final int APPLY_ISSUES = 50;

    /** Xato joyi foydalanuvchi tilida: «Tovar» varagʻi, 5-qator: sabab. */
    private String where(OpeningFileIssue e) {
        if (e.row() != null) {
            return texts.getIn(Texts.requestLocale(), "openingImport.errorAt", e.sheet(), String.valueOf(e.row()), e.message());
        }
        if (e.sheet() != null && !e.sheet().isBlank()) {
            return texts.getIn(Texts.requestLocale(), "openingImport.errorAtSheet", e.sheet(), e.message());
        }
        return e.message();
    }

    /**
     * Hujjatlarni yaratish va oʻtkazish tartibi. Qulf tartibi: tovar → pul → qarz (qarz jurnali qulfi eng oxirida — toʻlov ham uni
     * ushlab turib hisob qatorini kutadi); boʻlim ichida — filial id, keyin ombor id (tovar) yoki tur (qarz: mijoz → YB).
     */
    static int rank(Section s) {
        return switch (s) {
            case GOODS -> 0;
            case MONEY -> 1;
            case CUSTOMER_DEBT -> 2;
            case SUPPLIER_DEBT -> 3;
        };
    }

    /** Tartib kaliti: boʻlim, filial, ombor (pul / qarz — 0). */
    record OrderKey(Section section, long branchId, long warehouseId) {}

    static final Comparator<OrderKey> ORDER = Comparator.<OrderKey>comparingInt(k -> rank(k.section()))
            .thenComparingLong(OrderKey::branchId)
            .thenComparingLong(OrderKey::warehouseId);

    // ===== Rejani tuzish =====

    private Plan plan(Actor actor, Rights rights, InputStream in, LocalDate cutoff, Pending pending, Context ctx) {
        Plan p = new Plan(actor, rights, cutoff);
        p.pending = pending;
        if (ctx != null) {
            p.links = ctx.products();
        }
        OpeningImportSheets.Parsed parsed = OpeningImportSheets.read(in);
        if (cutoff.isAfter(LocalDate.now(clock.withZone(TASHKENT)))) {
            p.error("", null, "opening.futureDate");
        }
        for (OpeningImportSheets.SkippedSheet s : parsed.skipped()) {
            if (ctx == null || !ctx.catalogSheets().contains(s.name())) {
                p.warn(s.name(), null, s.reason());
            }
        }
        if (parsed.sheets().isEmpty() || parsed.sheets().stream().allMatch(s -> s.rows().isEmpty())) {
            if (ctx != null) {
                return p; // KOʻCH: qoldiq varaqlari boʻsh — katalog varaqlari alohida koʻchiriladi
            }
            throw YuzplusException.badRequest("openingImport.noSheets");
        }
        loadRefs(p, parsed);
        for (ParsedSheet sheet : parsed.sheets()) {
            if (sheet.section() == Section.GOODS) {
                if (!rights.goods() && !sheet.rows().isEmpty()) {
                    p.error(sheet.name(), null, "openingImport.goodsForbidden");
                    continue;
                }
                sheet.rows().forEach(r -> goodsRow(p, sheet.name(), r));
            } else {
                if (!rights.finance() && !sheet.rows().isEmpty()) {
                    p.error(sheet.name(), null, "openingImport.financeForbidden");
                    continue;
                }
                sheet.rows().forEach(r -> financeRow(p, sheet, r));
            }
        }
        // Qatorlararo qoidalar (takror, bir partiya — bitta yaroqlilik, Seyf) — BQ qoralamasi bilan bir xil
        for (GoodsGroup g : p.goodsGroups.values()) {
            if (g.lines.size() > OpeningGoodsImport.MAX_LINES) {
                p.error(g.sheet, null, "openingImport.tooManyLines", g.warehouse.name(), String.valueOf(g.lines.size()),
                        String.valueOf(OpeningGoodsImport.MAX_LINES));
                continue;
            }
            // KOʻCH: shu koʻchirishda yaratiladigan mahsulot qatorlari (manfiy id) — fayldagi kartasi bilan, qoʻllashdagi qoidalarning hammasi
            Map<Long, OpeningGoodsImport.PendingProduct> pendingProducts = new HashMap<>();
            for (OpeningGoodsImport.Line l : g.lines) {
                if (l.productId() < 0) {
                    p.links.created(l.productId()).ifPresent(c -> pendingProducts.put(l.productId(),
                            new OpeningGoodsImport.PendingProduct(c.code(), c.name(), c.controlled())));
                }
            }
            for (String e : goods.validate(g.warehouse.id(), g.lines, pendingProducts)) {
                int dash = e.indexOf('-');
                int at = Integer.parseInt(e.substring(0, dash)) - 1;
                p.error(g.sheet, g.rows.get(at), "openingImport.lineRule", e.substring(e.indexOf(':') + 1).strip());
            }
            Existing ex = Existing.valueOf(goods.existing(g.warehouse.id()).name());
            p.goodsExisting.put(g.warehouse.id(), ex);
            if (ex == Existing.POSTED) {
                p.error(g.sheet, null, "openingImport.goodsPosted", g.warehouse.name());
            }
        }
        for (Map.Entry<String, FinanceGroup> e : p.financeGroups.entrySet()) {
            FinanceGroup g = e.getValue();
            Existing ex = Existing.valueOf(finance.existing(g.branch.id(), OpeningFinanceImport.Section.valueOf(g.section.name())).name());
            p.financeExisting.put(e.getKey(), ex);
            if (ex == Existing.POSTED) {
                p.error(g.sheet, null, "openingImport.financePosted", g.branch.name());
            }
        }
        return p;
    }

    private void loadRefs(Plan p, OpeningImportSheets.Parsed parsed) {
        jdbc.sql("SELECT id, code, name FROM branch WHERE active ORDER BY id")
                .query((rs, n) -> new BranchRef(rs.getLong("id"), rs.getString("code"), rs.getString("name")))
                .list()
                .stream()
                .filter(b -> p.actor.canAccessBranch(b.id()))
                .forEach(p.branches::add);
        jdbc.sql("SELECT id, branch_id, name FROM warehouse WHERE active ORDER BY id")
                .query((rs, n) -> new WarehouseRef(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("name")))
                .list()
                .stream()
                .filter(w -> p.actor.canAccessBranch(w.branchId()))
                .forEach(p.warehouses::add);
        // KOʻCH: butun katalog emas — faqat fayldagi kod, shtrix-kod, STIR va nomlar boʻyicha (natija avvalgi toʻliq yuklash bilan aynan bir xil)
        Set<String> codes = new TreeSet<>();
        Set<String> barcodes = new TreeSet<>();
        Set<String> productNames = new HashSet<>();
        Set<String> tins = new TreeSet<>();
        Set<String> partyNames = new HashSet<>();
        for (ParsedSheet sheet : parsed.sheets()) {
            for (SheetRow r : sheet.rows()) {
                if (sheet.section() == Section.GOODS) {
                    String code = r.text(Field.PRODUCT_CODE);
                    String barcode = r.text(Field.BARCODE);
                    if (!code.isEmpty()) {
                        codes.add(code);
                        barcodes.add(code); // kod topilmasa — shtrix-kod sifatida ham qidiriladi (product())
                    }
                    if (!barcode.isEmpty()) {
                        barcodes.add(barcode);
                    }
                    if (code.isEmpty() && barcode.isEmpty() && !r.text(Field.PRODUCT_NAME).isEmpty()) {
                        productNames.add(OpeningImportSheets.key(r.text(Field.PRODUCT_NAME))); // nom faqat kod va shtrix-kod boʻlmaganda
                    }
                } else if (sheet.section() == Section.CUSTOMER_DEBT || sheet.section() == Section.SUPPLIER_DEBT) {
                    String tin = OpeningImportSheets.tin(r);
                    if (!tin.isEmpty()) {
                        tins.add(tin);
                    }
                    // Nom — STIR yozilmagan qatorlarda (financeRow); ortiqcha kalit natijaga taʼsir qilmaydi
                    String name = firstNonEmpty(r.text(Field.PARTY_NAME), r.text(Field.PRODUCT_NAME));
                    if (!name.isEmpty() && r.text(Field.PARTY_TIN).chars().noneMatch(Character::isDigit)) {
                        partyNames.add(OpeningImportSheets.key(name));
                    }
                }
            }
        }
        boolean hasGoods = parsed.sheets().stream().anyMatch(s -> s.section() == Section.GOODS);
        if (hasGoods) {
            p.scales = qtyScales.all();
            for (List<String> part : chunks(codes)) {
                jdbc.sql("SELECT id, code FROM product WHERE active AND code IN (:c)").param("c", part)
                        .query((rs, n) -> p.productByCode.put(rs.getString("code"), rs.getLong("id")))
                        .list();
            }
            for (List<String> part : chunks(barcodes)) {
                jdbc.sql("SELECT b.barcode, b.product_id FROM product_barcode b JOIN product p ON p.id = b.product_id WHERE p.active AND b.barcode IN (:b)")
                        .param("b", part)
                        .query((rs, n) -> p.productByBarcode.putIfAbsent(rs.getString("barcode"), rs.getLong("product_id")))
                        .list();
            }
            if (!productNames.isEmpty()) {
                // Nom kaliti (OpeningImportSheets.key) SQL da aynan takrorlanmaydi — nomlar oqim bilan oʻqiladi, xotirada faqat
                // fayldagi kalitlarga mos kelganlari qoladi. Bir xil kalitli ikki mahsulot — nom boʻyicha topilmaydi (-1)
                streaming.query("SELECT id, name FROM product WHERE active", (RowCallbackHandler) rs -> {
                    String k = OpeningImportSheets.key(rs.getString("name"));
                    if (productNames.contains(k)) {
                        p.productByName.merge(k, rs.getLong("id"), (a, b) -> -1L);
                    }
                });
            }
        }
        for (List<String> part : chunks(tins)) {
            jdbc.sql("SELECT id, tin, is_customer, is_supplier FROM counterparty WHERE tin IN (:t)").param("t", part)
                    .query((rs, n) -> p.partyByTin.put(rs.getString("tin"),
                            new PartyRef(rs.getLong("id"), rs.getBoolean("is_customer"), rs.getBoolean("is_supplier"))))
                    .list();
        }
        if (!partyNames.isEmpty()) {
            streaming.query("SELECT id, name, is_customer, is_supplier FROM counterparty", (RowCallbackHandler) rs -> {
                String k = OpeningImportSheets.key(rs.getString("name"));
                if (partyNames.contains(k)) {
                    PartyRef ref = new PartyRef(rs.getLong("id"), rs.getBoolean("is_customer"), rs.getBoolean("is_supplier"));
                    p.partyByName.merge(k, ref, (a, b) -> new PartyRef(-1, false, false));
                }
            });
        }
        jdbc.sql("SELECT id, branch_id, code, name FROM money_account WHERE active ORDER BY id")
                .query((rs, n) -> new AccountRef(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("code"), rs.getString("name")))
                .list()
                .stream()
                .filter(a -> p.actor.canAccessBranch(a.branchId()))
                .forEach(p.accounts::add);
        // KOʻCH: shu koʻchirishda yaratiladiganlar (bazada borlari ustidan yozilmaydi)
        for (String t : p.pending.customerTins()) {
            p.partyByTin.merge(t, new PartyRef(PENDING_ID, true, false), (a, b) -> a.id() == PENDING_ID ? new PartyRef(PENDING_ID, true,
                    a.supplier()) : a);
        }
        for (String t : p.pending.supplierTins()) {
            p.partyByTin.merge(t, new PartyRef(PENDING_ID, false, true), (a, b) -> a.id() == PENDING_ID ? new PartyRef(PENDING_ID,
                    a.customer(), true) : a);
        }
    }

    /** Filial ustuni (kod yoki nom); bo'sh — yagona ruxsatli filial. Topilmasa — xato va {@code null}. */
    private BranchRef branch(Plan p, String sheet, SheetRow r, boolean optional) {
        String text = r.text(Field.BRANCH);
        if (text.isEmpty()) {
            if (p.branches.size() == 1) {
                return p.branches.getFirst();
            }
            if (!optional) {
                p.error(sheet, r.rowNo(), "openingImport.branchRequired");
            }
            return null;
        }
        String k = OpeningImportSheets.key(text);
        for (BranchRef b : p.branches) {
            if (b.code().equalsIgnoreCase(text.strip()) || OpeningImportSheets.key(b.name()).equals(k)) {
                return b;
            }
        }
        p.error(sheet, r.rowNo(), "openingImport.branchUnknown", text);
        return null;
    }

    private void goodsRow(Plan p, String sheet, SheetRow r) {
        int row = r.rowNo();
        BranchRef branch = branch(p, sheet, r, true);
        if (branch == null && !r.text(Field.BRANCH).isEmpty()) {
            return;
        }
        // Ombor: nomi bo'yicha (filial ichida yoki barcha ruxsatli filiallarda — yagona bo'lsa); bo'sh — filialning yagona ombori
        String wText = r.text(Field.WAREHOUSE);
        List<WarehouseRef> candidates = p.warehouses.stream()
                .filter(w -> branch == null || w.branchId() == branch.id())
                .filter(w -> wText.isEmpty() || OpeningImportSheets.key(w.name()).equals(OpeningImportSheets.key(wText)))
                .toList();
        if (candidates.size() != 1) {
            if (wText.isEmpty()) {
                p.error(sheet, row, "openingImport.warehouseRequired");
            } else if (candidates.isEmpty()) {
                p.error(sheet, row, "openingImport.warehouseUnknown", wText);
            } else {
                p.error(sheet, row, "openingImport.warehouseAmbiguous", wText);
            }
            return;
        }
        WarehouseRef w = candidates.getFirst();
        BranchRef wb = p.branches.stream().filter(b -> b.id() == w.branchId()).findFirst().orElse(null);
        if (wb == null) {
            p.error(sheet, row, "openingImport.warehouseUnknown", wText);
            return;
        }
        Long product = product(p, sheet, r);
        if (product == null) {
            return;
        }
        Long zone = goods.zone(w.id(), r.text(Field.ZONE)).orElse(null);
        if (zone == null) {
            p.error(sheet, row, "openingImport.zoneUnknown", r.text(Field.ZONE), w.name());
            return;
        }
        String batch = r.text(Field.BATCH);
        if (batch.isEmpty()) {
            p.error(sheet, row, "openingImport.batchRequired");
            return;
        }
        if (batch.length() > 60) {
            p.error(sheet, row, "openingImport.batchTooLong");
            return;
        }
        try {
            LocalDate produced = OpeningImportSheets.date(r.raw(Field.PRODUCED));
            LocalDate expiry = OpeningImportSheets.date(r.raw(Field.EXPIRY));
            if (expiry == null) {
                p.error(sheet, row, "openingImport.expiryRequired");
                return;
            }
            boolean bonus = OpeningImportSheets.yes(r.text(Field.BONUS));
            BigDecimal cost = OpeningImportSheets.amount(r.raw(Field.COST));
            if (cost == null) {
                if (!bonus) {
                    p.error(sheet, row, "openingImport.costRequired");
                    return;
                }
                cost = BigDecimal.ZERO.setScale(2);
            }
            if (cost.signum() < 0) {
                p.error(sheet, row, "openingImport.badAmount", r.text(Field.COST));
                return;
            }
            if (bonus) {
                cost = BigDecimal.ZERO.setScale(2); // bonus partiya tannarxi — doim 0 (BQ ham shunday yozadi)
            }
            int scale = p.scales.scale(product);
            Integer qty = OpeningImportSheets.qty(r.raw(Field.QTY), scale);
            if (qty == null) {
                p.error(sheet, row, "openingImport.qtyRequired");
                return;
            }
            if (expiry.isBefore(p.cutoff)) {
                p.warn(sheet, row, "openingImport.expired", batch);
            }
            GoodsGroup g = p.goodsGroups.computeIfAbsent(w.id(), k -> new GoodsGroup(wb, w, sheet));
            // KS5: tannarx × miqdor / 10^aniqlik, HALF_UP (qator boʻyicha — kirim bilan bir xil)
            BigDecimal lineCost = cost.multiply(BigDecimal.valueOf(qty)).movePointLeft(scale).setScale(2, java.math.RoundingMode.HALF_UP);
            // Qator summasi va ombor boʻyicha jami ham NUMERIC(18,2) ga sigʻishi kerak — aks holda bazada overflow
            if (lineCost.compareTo(uz.yuzplus.shared.money.Money.LIMIT) >= 0
                    || g.cost.add(lineCost).compareTo(uz.yuzplus.shared.money.Money.LIMIT) >= 0) {
                p.error(sheet, row, "openingImport.badAmount", r.text(Field.COST));
                return;
            }
            g.lines.add(new OpeningGoodsImport.Line(product, zone, batch, produced, expiry, cost.toPlainString(), bonus, qty));
            g.rows.add(row);
            g.qty += qty;
            g.cost = g.cost.add(lineCost);
        } catch (ValueError e) {
            p.error(sheet, row, e.key, e.args);
        }
    }

    /**
     * Qator mahsuloti. Kod yoki shtrix-kod yozilgan boʻlsa — faqat shular boʻyicha (topilmasa nomga oʻtilmaydi: qoldiq oʻxshash nomli begona
     * mahsulotga tushmasin); ikkalasi ham boʻlmasa — nomi boʻyicha. Topilmasa — xato yoziladi, {@code null}.
     */
    private static Long product(Plan p, String sheet, SheetRow r) {
        String code = r.text(Field.PRODUCT_CODE);
        String barcode = r.text(Field.BARCODE);
        String name = r.text(Field.PRODUCT_NAME);
        String shown = firstNonEmpty(code, barcode, name);
        int row = r.rowNo();
        if (shown.isEmpty()) {
            p.error(sheet, row, "openingImport.productRequired");
            return null;
        }
        ProductLinks.Target found;
        if (code.isEmpty() && barcode.isEmpty()) {
            found = byName(p, name);
        } else {
            ProductLinks.Target byCode = code.isEmpty() ? null : p.links.code(code);
            Long dbByCode = code.isEmpty() ? null : p.productByCode.get(code);
            if (byCode != null && byCode.id() != null && dbByCode != null && !dbByCode.equals(byCode.id())) {
                // Fayldagi kod bazada BOSHQA mahsulotniki (yangi karta avtomatik kod oldi) — kod ikki mahsulotga mos: taxmin qilinmaydi
                byCode = new ProductLinks.Target(null, null);
            }
            if (byCode == null && !code.isEmpty()) {
                byCode = target(p.productByCode.get(code));
                byCode = byCode != null ? byCode : byBarcode(p, code);
            }
            ProductLinks.Target byBarcode = barcode.isEmpty() ? null : byBarcode(p, barcode);
            if (byCode != null && byBarcode != null && byCode.id() != null && byBarcode.id() != null && !byCode.id().equals(byBarcode.id())) {
                p.error(sheet, row, "openingImport.productConflict", code, barcode);
                return null;
            }
            boolean codeUnclear = byCode == null || byCode.ambiguous();
            boolean barcodeUnclear = byBarcode == null || byBarcode.id() == null;
            // Kod noaniq (yoʻq yoki ikki mahsulotda) boʻlsa — shtrix-kod hal qiladi; shtrix-kod xatoli mahsulotniki boʻlsa — xato
            found = codeUnclear && byBarcode != null || byBarcode != null && barcodeUnclear ? byBarcode : byCode;
        }
        if (found == null) {
            p.error(sheet, row, "openingImport.productUnknown", shown);
            p.missing.putIfAbsent(shown, new MissingProduct(code, barcode, name));
            return null;
        }
        if (found.failed() != null) {
            ProductLinks.Source f = found.failed();
            p.error(sheet, row, "openingImport.productSkipped", shown, f.sheet(), String.valueOf(f.row()), f.reason());
            return null;
        }
        if (found.ambiguous()) {
            p.error(sheet, row, "openingImport.productAmbiguous", shown);
            return null;
        }
        return found.id();
    }

    private static ProductLinks.Target target(Long id) {
        return id == null ? null : new ProductLinks.Target(id, null);
    }

    private static ProductLinks.Target byBarcode(Plan p, String barcode) {
        ProductLinks.Target t = p.links.barcode(barcode);
        return t != null ? t : target(p.productByBarcode.get(barcode));
    }

    /** Nom: fayldagi va bazadagi mahsulot boshqa-boshqa boʻlsa yoki bazada shu nomli bir nechta boʻlsa — noaniq. */
    private static ProductLinks.Target byName(Plan p, String name) {
        ProductLinks.Target t = p.links.name(name);
        Long db = p.productByName.get(OpeningImportSheets.key(name));
        if (t != null) {
            return t.id() == null || db == null || db.equals(t.id()) ? t : new ProductLinks.Target(null, null);
        }
        return db == null ? null : db > 0 ? target(db) : new ProductLinks.Target(null, null);
    }

    private void financeRow(Plan p, ParsedSheet sheet, SheetRow r) {
        int row = r.rowNo();
        BranchRef branch = branch(p, sheet.name(), r, false);
        if (branch == null) {
            return;
        }
        BigDecimal amount;
        LocalDate due;
        try {
            amount = OpeningImportSheets.amount(r.raw(Field.AMOUNT));
            due = OpeningImportSheets.date(r.raw(Field.DUE));
        } catch (ValueError e) {
            p.error(sheet.name(), row, e.key, e.args);
            return;
        }
        if (amount == null || amount.signum() == 0) {
            p.error(sheet.name(), row, "openingImport.amountRequired");
            return;
        }
        String key = sheet.section().name() + ":" + branch.id();
        OpeningFinanceImport.Line line;
        if (sheet.section() == Section.MONEY) {
            if (amount.signum() < 0) {
                p.error(sheet.name(), row, "openingImport.moneyNegative");
                return;
            }
            String text = firstNonEmpty(r.text(Field.ACCOUNT), r.text(Field.PRODUCT_NAME));
            String k = OpeningImportSheets.key(text);
            AccountRef a = p.accounts.stream()
                    .filter(x -> x.branchId() == branch.id())
                    .filter(x -> x.code().equalsIgnoreCase(text) || OpeningImportSheets.key(x.name()).equals(k))
                    .findFirst()
                    .orElse(null);
            if (a == null) {
                p.error(sheet.name(), row, "openingImport.accountUnknown", text, branch.name());
                return;
            }
            FinanceGroup g = p.financeGroups.get(key);
            if (g != null && g.lines.stream().anyMatch(l -> Objects.equals(l.accountId(), a.id()))) {
                p.error(sheet.name(), row, "openingImport.accountDuplicate", a.name());
                return;
            }
            line = new OpeningFinanceImport.Line(null, a.id(), amount.toPlainString(), null, null);
        } else {
            String tin = OpeningImportSheets.tin(r);
            String name = firstNonEmpty(r.text(Field.PARTY_NAME), r.text(Field.PRODUCT_NAME));
            // STIR yozilgan boʻlsa — faqat STIR boʻyicha: nomi bir xil BOSHQA kontragentga qarz yozilib qolmasin
            String tinText = r.text(Field.PARTY_TIN);
            boolean byTin = tinText.chars().anyMatch(Character::isDigit);
            if (byTin && tin.isEmpty()) {
                p.error(sheet.name(), row, "openingImport.tinInvalid", tinText);
                return;
            }
            PartyRef party = byTin ? p.partyByTin.get(tin) : null;
            if (byTin && party == null) {
                p.error(sheet.name(), row, "openingImport.tinUnknown", tin);
                return;
            }
            if (party == null && !name.isEmpty()) {
                PartyRef byName = p.partyByName.get(OpeningImportSheets.key(name));
                party = byName == null || byName.id() < 0 ? null : byName;
            }
            if (party == null) {
                String shown = firstNonEmpty(tin, name, r.text(Field.PARTY_TIN));
                p.error(sheet.name(), row, shown.isEmpty() ? "openingImport.partyRequired" : "openingImport.partyUnknown", shown);
                return;
            }
            boolean customer = sheet.section() == Section.CUSTOMER_DEBT;
            if (customer ? !party.customer() : !party.supplier()) {
                p.error(sheet.name(), row, customer ? "openingImport.notCustomer" : "openingImport.notSupplier", firstNonEmpty(name, tin));
                return;
            }
            String ref = r.text(Field.DOC_REF);
            if (ref.length() > 60) {
                ref = ref.substring(0, 60);
            }
            line = new OpeningFinanceImport.Line(party.id(), null, amount.toPlainString(), amount.signum() > 0 ? due : null,
                    ref.isEmpty() ? null : ref);
        }
        FinanceGroup g = p.financeGroups.computeIfAbsent(key, k -> new FinanceGroup(sheet.section(), branch, sheet.name()));
        g.lines.add(line);
        g.total = g.total.add(amount);
    }

    // ===== Natija =====

    private OpeningFilePreview toPreview(Plan p, String fileName) {
        Map<Section, long[]> counts = new EnumMap<>(Section.class);
        Map<Section, BigDecimal> sums = new EnumMap<>(Section.class);
        List<OpeningFileGroup> groups = new ArrayList<>();
        for (GoodsGroup g : p.goodsGroups.values()) {
            counts.computeIfAbsent(Section.GOODS, s -> new long[2])[0] += g.lines.size();
            counts.get(Section.GOODS)[1] += g.qty;
            sums.merge(Section.GOODS, g.cost, BigDecimal::add);
            groups.add(new OpeningFileGroup(Section.GOODS, g.branch.id(), g.branch.name(), g.warehouse.id(), g.warehouse.name(), g.lines.size(), g.qty,
                    p.rights.cost() ? new Money(g.cost).toString() : null, p.goodsExisting.getOrDefault(g.warehouse.id(), Existing.NONE)));
        }
        for (Map.Entry<String, FinanceGroup> e : p.financeGroups.entrySet()) {
            FinanceGroup g = e.getValue();
            counts.computeIfAbsent(g.section, s -> new long[2])[0] += g.lines.size();
            sums.merge(g.section, g.total, BigDecimal::add);
            groups.add(new OpeningFileGroup(g.section, g.branch.id(), g.branch.name(), null, null, g.lines.size(), 0, new Money(g.total).toString(),
                    p.financeExisting.getOrDefault(e.getKey(), Existing.NONE)));
        }
        List<OpeningFileSection> sections = new ArrayList<>();
        for (Section s : Section.values()) {
            long[] c = counts.get(s);
            if (c == null) {
                continue;
            }
            String amount = s == Section.GOODS && !p.rights.cost() ? null : new Money(sums.getOrDefault(s, BigDecimal.ZERO)).toString();
            sections.add(new OpeningFileSection(s, (int) c[0], s == Section.GOODS ? c[1] : 0, amount));
        }
        boolean canApply = p.errors.isEmpty() && !groups.isEmpty();
        return new OpeningFilePreview(fileName == null ? "" : fileName, p.cutoff, sections, groups, p.errors, p.warnings, p.truncated, canApply);
    }

    /** Bitta {@code IN (...)} soʻrovidagi qiymatlar chegarasi (PostgreSQL parametrlar soni 65 535 dan oshmasin). */
    private static final int IN_CHUNK = 5_000;

    private static List<List<String>> chunks(Set<String> values) {
        List<String> all = List.copyOf(values);
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += IN_CHUNK) {
            out.add(all.subList(i, Math.min(all.size(), i + IN_CHUNK)));
        }
        return out;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return "";
    }
}
