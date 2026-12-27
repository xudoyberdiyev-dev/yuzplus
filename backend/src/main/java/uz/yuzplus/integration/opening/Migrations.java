package uz.yuzplus.integration.opening;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.catalog.CatalogImport;
import uz.yuzplus.integration.opening.MigrationModels.CatalogSection;
import uz.yuzplus.integration.opening.MigrationModels.MigrationApplyResult;
import uz.yuzplus.integration.opening.MigrationModels.MigrationFile;
import uz.yuzplus.integration.opening.MigrationModels.MigrationIssue;
import uz.yuzplus.integration.opening.MigrationModels.MigrationReconcile;
import uz.yuzplus.integration.opening.MigrationModels.MigrationPrior;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRun;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRunRow;
import uz.yuzplus.integration.opening.MigrationModels.MigrationSheet;
import uz.yuzplus.integration.opening.MigrationModels.Mode;
import uz.yuzplus.integration.opening.MigrationModels.ReconcileRow;
import uz.yuzplus.integration.opening.MigrationModels.SheetPlan;
import uz.yuzplus.integration.opening.MigrationModels.MigrationSummary;
import uz.yuzplus.integration.opening.MigrationModels.Source;
import uz.yuzplus.integration.opening.MigrationModels.Status;
import uz.yuzplus.integration.opening.MigrationSheets.SheetGuess;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileDoc;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileGroup;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFilePreview;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileSection;
import uz.yuzplus.integration.opening.OpeningImportModels.Section;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.excel.ExcelUploadGuard;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.Texts;

/**
 * KOʻCH-2: koʻchish ustasining orkestri (reja 2.2 {@code Migrations}). Hozircha — tekshirish: fayllarni oʻqiydi, har varaq turini
 * aniqlaydi ({@link MigrationSheets}), qoldiq/qarz/kassa varaqlarini mavjud BQ1 tekshiruvidan oʻtkazadi ({@link OpeningImports#preview})
 * va ishga tushirishni ({@code migration_run}, holat CHECKED) saqlaydi. Hech qanday hujjat, mahsulot yoki kontragent yozilmaydi.
 * Qoʻllash (bitta tranzaksiya) — KOʻCH-3.
 */
@Service
class Migrations {

    /** Bir varaqdan ortiq maʼlumot qatori boʻlsa — boʻlib yuklash (reja 2.3 chegaralari). */
    static final int MAX_ROWS = 50_000;

    private final JdbcClient jdbc;
    private final OpeningImports opening;
    private final JsonMapper json;
    private final AuditLog audit;
    private final CatalogImport catalog;
    private final Texts texts;

    Migrations(JdbcClient jdbc, OpeningImports opening, JsonMapper json, AuditLog audit, CatalogImport catalog, Texts texts) {
        this.texts = texts;
        this.jdbc = jdbc;
        this.opening = opening;
        this.json = json;
        this.audit = audit;
        this.catalog = catalog;
    }

    /** Qoʻllash ruxsatlari (controller Authentication dan): katalog boʻlimlari va boshlangʻich qoldiq yaratish. */
    record ApplyRights(boolean products, boolean customers, boolean suppliers, boolean opening, OpeningImports.Rights openingRights) {}

    /** Yuklangan fayl: nomi va baytlari (hajm chegarasi — controllerda). */
    record Upload(String name, byte[] bytes) {}

    @Transactional
    MigrationRun check(Actor actor, OpeningImports.Rights rights, List<Upload> uploads, Source source, LocalDate date, List<SheetPlan> plan) {
        if (uploads.isEmpty()) {
            throw YuzplusException.badRequest("import.empty");
        }
        if (uploads.size() > MigrationModels.MAX_FILES) {
            throw YuzplusException.badRequest("migration.tooManyFiles", MigrationModels.MAX_FILES);
        }
        OpeningImports.Pending pending = pending(uploads, plan);
        List<MigrationFile> files = new ArrayList<>();
        List<MigrationSheet> sheets = new ArrayList<>();
        List<OpeningFilePreview> previews = new ArrayList<>();
        Set<OpeningImports.MissingProduct> missing = new java.util.LinkedHashSet<>();
        Map<String, String> groupFile = new LinkedHashMap<>();
        boolean emptyOpening = false;
        for (int i = 0; i < uploads.size(); i++) {
            Upload u = uploads.get(i);
            String sha = sha256(u.bytes());
            files.add(new MigrationFile(name(u), u.bytes().length, sha, prior(sha)));
            List<SheetGuess> guesses = classify(u.bytes());
            for (SheetGuess g : guesses) {
                if (g.rows() > MAX_ROWS) {
                    throw YuzplusException.badRequest("import.tooManyRows", MAX_ROWS);
                }
                sheets.add(new MigrationSheet(i, g.name(), g.kind(), g.headerRow(), g.confident(), g.rows()));
            }
            if (hasOpening(guesses)) {
                OpeningImports.Checked c = opening.check(actor, rights, new ByteArrayInputStream(u.bytes()), name(u), date,
                        new OpeningImports.Context(pending, Map.of(), catalogSheets(guesses)));
                if (c.preview().groups().isEmpty() && c.preview().errors().isEmpty()) {
                    emptyOpening = true; // faqat sarlavha / izoh qatorlari — koʻchiriladigan qoldiq yoʻq
                    continue;
                }
                previews.add(onceOnly(c.preview(), groupFile));
                missing.addAll(c.missing());
            } else {
                emptyOpening |= guesses.stream().anyMatch(g -> isOpening(g.kind()));
            }
        }
        boolean recognised = !previews.isEmpty()
                || sheets.stream().anyMatch(s -> s.kind() != SheetKind.UNKNOWN && !isOpening(s.kind()) && s.rows() > 0);
        if (emptyOpening && !recognised) {
            throw YuzplusException.badRequest("openingImport.noSheets");
        }
        boolean canApply = recognised && previews.stream().allMatch(OpeningFilePreview::canApply);
        List<OpeningFileSection> sections = previews.stream().flatMap(p -> p.sections().stream()).toList();

        long id = jdbc.sql("""
                INSERT INTO migration_run (source, opening_date, status, summary, created_by)
                VALUES (:s, :d, 'CHECKED', CAST(:j AS jsonb), :e) RETURNING id""")
                .param("s", source.name())
                .param("d", date)
                .param("j", json.writeValueAsString(new MigrationSummary(sheets, sections,
                        previews.stream().flatMap(p -> p.groups().stream()).toList())))
                .param("e", actor.employeeId())
                .query(Long.class)
                .single();
        for (int i = 0; i < files.size(); i++) {
            MigrationFile f = files.get(i);
            jdbc.sql("INSERT INTO migration_run_file (run_id, seq, name, size, sha256) VALUES (:r, :q, :n, :z, :h)")
                    .param("r", id)
                    .param("q", i)
                    .param("n", f.name())
                    .param("z", f.size())
                    .param("h", f.sha256())
                    .update();
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("source", source.name());
        after.put("date", date.toString());
        after.put("files", files.stream().map(MigrationFile::name).toList());
        after.put("sheets", sheets.size());
        audit.record(AuditEntry.of("migration.check", "migration_run", id).change(null, after));

        var head = jdbc.sql("""
                SELECT r.created_at, e.full_name FROM migration_run r JOIN employee e ON e.id = r.created_by WHERE r.id = :id""")
                .param("id", id)
                .query((rs, n) -> Map.entry(rs.getObject(1, OffsetDateTime.class), rs.getString(2)))
                .single();
        return new MigrationRun(id, source, date, Status.CHECKED, head.getKey(), head.getValue(), files, sheets, previews, canApply,
                missing.size());
    }

    /** Run: holat va sana. Faqat boshlagan xodim yoki hamma filialni koʻradigan; fayllar tekshirilganlarning oʻzi (SHA-256). */
    private record Head(String status, LocalDate date) {}

    private Head head(Actor actor, long runId, List<Upload> uploads, boolean lock) {
        Head h = jdbc.sql("SELECT status, opening_date, created_by FROM migration_run WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", runId)
                .query((rs, n) -> Map.entry(new Head(rs.getString(1), rs.getObject(2, LocalDate.class)), rs.getLong(3)))
                .optional()
                .filter(r -> actor.allBranches() || r.getValue() == actor.employeeId())
                .map(Map.Entry::getKey)
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        List<String> hashes = jdbc.sql("SELECT sha256 FROM migration_run_file WHERE run_id = :id ORDER BY seq")
                .param("id", runId).query(String.class).list();
        if (hashes.size() != uploads.size()) {
            throw YuzplusException.badRequest("migration.filesChanged");
        }
        for (int i = 0; i < uploads.size(); i++) {
            if (!hashes.get(i).equals(sha256(uploads.get(i).bytes()))) {
                throw YuzplusException.badRequest("migration.filesChanged");
            }
        }
        return h;
    }

    /** KOʻCH-4: «Yetishmayotgan mahsulotlar» fayli (mahsulot shabloni ustunlarida). Hech narsa yozilmaydi. */
    @Transactional(readOnly = true)
    void missingProducts(Actor actor, OpeningImports.Rights rights, long runId, List<Upload> uploads, List<SheetPlan> plan, OutputStream out)
            throws IOException {
        Head h = head(actor, runId, uploads, false);
        OpeningImports.Pending pending = pending(uploads, plan);
        Set<OpeningImports.MissingProduct> missing = new java.util.LinkedHashSet<>();
        for (Upload u : uploads) {
            List<SheetGuess> guesses = classify(u.bytes());
            if (hasOpening(guesses)) {
                missing.addAll(opening.check(actor, rights, new ByteArrayInputStream(u.bytes()), name(u), h.date(),
                        new OpeningImports.Context(pending, Map.of(), catalogSheets(guesses))).missing());
            }
        }
        MigrationExcel.missingProducts(List.copyOf(missing), out);
    }

    /** KOʻCH-4: xatolar fayli — xatoli qatorlar asl ustunlari bilan + «Xato» ustuni. */
    @Transactional(readOnly = true)
    void errors(Actor actor, long runId, List<Upload> uploads, List<MigrationExcel.ErrorRow> errors, MigrationExcel.Labels labels,
            OutputStream out) throws IOException {
        head(actor, runId, uploads, false);
        // Fayllarni ochish va natijani yozish umumiy Excel oʻrin chegarasi ichida (band boʻlsa — 429 import.busy)
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit()) {
            MigrationExcel.errors(uploads.stream().map(Upload::bytes).toList(), uploads.stream().map(Migrations::name).toList(), errors, labels, out);
        }
    }

    /**
     * KOʻCH-3: qoʻllash — BITTA tranzaksiyada, tartib bilan: mahsulotlar → mijozlar → taʼminotchilar → boshlangʻich qoldiq qoralamalari
     * (mode=POST — oʻtkaziladi). Katalogda xato qatorlar (mavjud karta va h.k.) oʻtkazib yuboriladi; qoldiq/qarz/kassada xato boʻlsa —
     * hech narsa yozilmaydi (BQ1 qoidasi). Run qulflanadi ({@code FOR UPDATE}): ikkinchi parallel qoʻllash — «allaqachon qoʻllangan».
     * Fayllar tekshirilgan fayllarning oʻzi boʻlishi shart (SHA-256).
     */
    @Transactional
    MigrationApplyResult apply(Actor actor, ApplyRights rights, long runId, List<Upload> uploads, List<SheetPlan> plan, Mode mode) {
        Head run = head(actor, runId, uploads, true);
        if (!Status.CHECKED.name().equals(run.status())) {
            throw YuzplusException.conflict("migration.alreadyApplied");
        }
        LocalDate date = run.date();
        for (SheetPlan p : plan) {
            if (!Set.of(SheetKind.PRODUCTS, SheetKind.CUSTOMERS, SheetKind.SUPPLIERS).contains(p.kind())) {
                throw YuzplusException.badRequest("migration.badSheet", p.sheet());
            }
        }

        List<MigrationIssue> issues = new ArrayList<>();
        int[] issueCount = {0};
        List<CatalogSection> sections = new ArrayList<>();
        Map<String, String> codes = new HashMap<>();
        for (SheetKind kind : List.of(SheetKind.PRODUCTS, SheetKind.CUSTOMERS, SheetKind.SUPPLIERS)) {
            int rows = 0;
            int created = 0;
            int skipped = 0;
            int warn = 0;
            boolean any = false;
            for (SheetPlan p : plan) {
                if (p.kind() != kind) {
                    continue;
                }
                any = true;
                boolean allowed = switch (kind) {
                    case PRODUCTS -> rights.products();
                    case CUSTOMERS -> rights.customers();
                    default -> rights.suppliers();
                };
                if (!allowed) {
                    throw YuzplusException.forbidden("migration.sectionForbidden", p.sheet());
                }
                if (p.file() < 0 || p.file() >= uploads.size()) {
                    throw YuzplusException.badRequest("migration.badSheet", p.sheet());
                }
                List<CatalogImport.Row> input = rows(uploads.get(p.file()).bytes(), p);
                CatalogImport.Outcome o = kind == SheetKind.PRODUCTS ? catalog.products(input)
                        : catalog.counterparties(kind == SheetKind.SUPPLIERS, input);
                if (kind == SheetKind.PRODUCTS) {
                    ownCodes(input, o.createdCodes(), codes);
                }
                rows += input.size();
                created += o.created();
                skipped += o.error();
                warn += o.warn();
                for (CatalogImport.Issue is : o.issues()) {
                    if (issueCount[0]++ < MigrationModels.MAX_ISSUES) {
                        issues.add(new MigrationIssue(p.file(), p.sheet(), kind, p.headerRow() + is.row(), is.tone(), is.key(), is.params()));
                    }
                }
            }
            if (any) {
                sections.add(new CatalogSection(kind, rows, created, skipped, warn));
            }
        }

        boolean post = mode == Mode.POST;
        List<OpeningFileDoc> docs = new ArrayList<>();
        Map<String, String> docFile = new HashMap<>();
        for (Upload u : uploads) {
            List<SheetGuess> guesses = classify(u.bytes());
            if (!hasOpening(guesses)) {
                continue;
            }
            if (!rights.opening()) {
                throw YuzplusException.forbidden("migration.sectionForbidden", name(u));
            }
            for (OpeningFileDoc d : opening.apply(actor, rights.openingRights(), new ByteArrayInputStream(u.bytes()), name(u), date, post,
                    new OpeningImports.Context(OpeningImports.Pending.NONE, codes, catalogSheets(guesses))).documents()) {
                // Qoralama almashtiriladi: ikkinchi fayl birinchisining qatorlarini oʻchirib yubormasin (butun koʻchirish qaytariladi)
                String first = docFile.putIfAbsent(d.section() + ":" + d.id(), name(u));
                if (first != null) {
                    throw YuzplusException.badRequest("migration.sameGroup", d.warehouse() == null ? d.branch() : d.warehouse(), first, name(u));
                }
                docs.add(d);
            }
        }
        if (sections.isEmpty() && docs.isEmpty()) {
            throw YuzplusException.badRequest("import.empty");
        }

        Status status = post ? Status.POSTED : Status.APPLIED;
        jdbc.sql("UPDATE migration_run SET status = :s, applied_at = now(), version = version + 1 WHERE id = :id")
                .param("s", status.name())
                .param("id", runId)
                .update();
        for (OpeningFileDoc d : docs) {
            jdbc.sql("INSERT INTO migration_run_doc (run_id, kind, doc_id) VALUES (:r, :k, :d) ON CONFLICT DO NOTHING")
                    .param("r", runId)
                    .param("k", d.section().name())
                    .param("d", d.id())
                    .update();
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", status.name());
        for (CatalogSection c : sections) {
            after.put(c.kind().name(), c.created() + "/" + c.rows());
        }
        after.put("documents", docs.size());
        audit.record(AuditEntry.of("migration.apply", "migration_run", runId).change(null, after));
        return new MigrationApplyResult(runId, status, sections, docs, issues, issueCount[0] > MigrationModels.MAX_ISSUES);
    }

    /**
     * Ustun moslash (plan) boʻlsa — mahsulot / mijoz / taʼminotchi varaqlaridagi kod, shtrix-kod, nom va STIR: qoldiq va qarz
     * tekshiruvida «katalogda yoʻq» xatosi chiqmasin (ular shu koʻchirishda, qoʻllashda birinchi yaratiladi).
     */
    private static OpeningImports.Pending pending(List<Upload> uploads, List<SheetPlan> plan) {
        if (plan.isEmpty()) {
            return OpeningImports.Pending.NONE;
        }
        Set<String> codes = new HashSet<>();
        Map<String, List<String>> seen = new HashMap<>();
        Set<String> repeated = new HashSet<>();
        Set<String> barcodes = new HashSet<>();
        Set<String> names = new HashSet<>();
        Set<String> customers = new HashSet<>();
        Set<String> suppliers = new HashSet<>();
        for (SheetPlan p : plan) {
            if (p.file() < 0 || p.file() >= uploads.size()) {
                throw YuzplusException.badRequest("migration.badSheet", p.sheet());
            }
            for (CatalogImport.Row r : rows(uploads.get(p.file()).bytes(), p)) {
                switch (p.kind()) {
                    case PRODUCTS -> {
                        String code = r.values().getOrDefault("code", "").strip();
                        List<String> own = barcodes(r);
                        List<String> before = code.isEmpty() ? null : seen.putIfAbsent(code, own);
                        if (before != null && (own.isEmpty() || !own.equals(before))) {
                            repeated.add(code); // ikki xil mahsulotda bir xil kod — tovar qatori qaysi biriga ekani nomaʼlum
                        }
                        addIfPresent(codes, code);
                        barcodes.addAll(own);
                        addIfPresent(names, r.values().get("name"));
                    }
                    case CUSTOMERS, SUPPLIERS -> {
                        String tin = r.values().getOrDefault("stir", "").replaceAll("[\\s\u00a0]", "");
                        if (tin.matches("^(\\d{9}|\\d{14})$")) {
                            (p.kind() == SheetKind.CUSTOMERS ? customers : suppliers).add(tin);
                        }
                    }
                    default -> throw YuzplusException.badRequest("migration.badSheet", p.sheet());
                }
            }
        }
        codes.removeAll(repeated);
        codes.addAll(barcodes);
        return new OpeningImports.Pending(Set.copyOf(codes), Set.copyOf(names), Set.copyOf(customers), Set.copyOf(suppliers));
    }

    /** Qoldiq / qarz / kassa varagʻida maʼlumot qatori bor (faqat sarlavhali boʻsh varaq — hisobga olinmaydi). */
    private static boolean hasOpening(List<SheetGuess> guesses) {
        return guesses.stream().anyMatch(g -> isOpening(g.kind()) && g.rows() > 0);
    }

    private static Set<String> catalogSheets(List<SheetGuess> guesses) {
        return guesses.stream()
                .filter(g -> g.kind() == SheetKind.PRODUCTS || g.kind() == SheetKind.CUSTOMERS || g.kind() == SheetKind.SUPPLIERS)
                .map(SheetGuess::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * Bitta ombor (yoki filial × tur) faqat bitta faylda: har faylga alohida qoralama almashtiriladi — ikkinchi fayl birinchisining
     * qatorlarini oʻchirib yuborardi. Takror boʻlsa — aniq xato, qoʻllab boʻlmaydi.
     */
    private OpeningFilePreview onceOnly(OpeningFilePreview p, Map<String, String> groupFile) {
        List<OpeningImportModels.OpeningFileIssue> errors = new ArrayList<>(p.errors());
        for (OpeningFileGroup g : p.groups()) {
            String first = groupFile.putIfAbsent(g.section() + ":" + (g.warehouseId() == null ? g.branchId() : g.warehouseId()), p.fileName());
            if (first != null) {
                errors.addFirst(new OpeningImportModels.OpeningFileIssue("", null, texts.getIn(Texts.requestLocale(), "migration.sameGroup",
                        g.warehouse() == null ? g.branch() : g.warehouse(), first, p.fileName())));
            }
        }
        return errors.size() == p.errors().size() ? p : new OpeningFilePreview(p.fileName(), p.cutoffDate(), p.sections(), p.groups(), errors,
                p.warnings(), p.errorsTruncated(), false);
    }

    /**
     * Fayldagi kod → 100+ kodi: yaratilgan mahsulot, oʻtkazib yuborilgan qatorda (qayta yuklash) — shtrix-kodi bir xil mavjud mahsulot.
     * Bir xil kod ikki xil mahsulotda — boʻsh (qaysi biri ekani nomaʼlum, bogʻlanmaydi).
     */
    private void ownCodes(List<CatalogImport.Row> input, Map<Integer, String> created, Map<String, String> codes) {
        for (CatalogImport.Row r : input) {
            String old = r.values().getOrDefault("code", "").strip();
            if (old.isEmpty()) {
                continue;
            }
            String code = created.get(r.row());
            if (code == null) {
                List<String> barcodes = barcodes(r);
                List<String> found = barcodes.isEmpty() ? List.of() : jdbc.sql("SELECT DISTINCT p.code FROM product_barcode b JOIN product p"
                                + " ON p.id = b.product_id WHERE p.active AND b.barcode IN (:b)")
                        .param("b", barcodes).query(String.class).list();
                if (found.size() != 1) {
                    continue;
                }
                code = found.getFirst();
            }
            codes.merge(old, code, (a, b) -> a.equals(b) ? a : "");
        }
    }

    private static List<String> barcodes(CatalogImport.Row r) {
        return java.util.Arrays.stream(r.values().getOrDefault("barcode", "").split("[\\s,;]+")).filter(b -> !b.isBlank()).toList();
    }

    private static void addIfPresent(Set<String> set, String v) {
        if (v != null && !v.isBlank()) {
            set.add(v.strip());
        }
    }

    /** Varaqdan katalog qatorlari: sarlavhadan keyingi qatorlar, moslangan ustunlar; hamma qiymati boʻsh qator tashlanadi. */
    private static List<CatalogImport.Row> rows(byte[] bytes, SheetPlan p) {
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit(); Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(bytes)))) {
            Sheet sheet = wb.getSheet(p.sheet());
            if (sheet == null || p.headerRow() < 1) {
                throw YuzplusException.badRequest("migration.badSheet", p.sheet());
            }
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            List<CatalogImport.Row> out = new ArrayList<>();
            for (int i = p.headerRow(); i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                Map<String, String> values = new LinkedHashMap<>();
                boolean blank = true;
                for (Map.Entry<String, Integer> m : p.mapping().entrySet()) {
                    if (m.getValue() == null || m.getValue() < 0) {
                        continue;
                    }
                    Cell c = row.getCell(m.getValue());
                    String v = c == null ? "" : ExcelText.cell(c, fmt);
                    values.put(m.getKey(), v);
                    blank &= v.isEmpty();
                }
                if (!blank) {
                    out.add(new CatalogImport.Row(i + 1 - p.headerRow(), values));
                }
            }
            // Qoʻllashdagi chegara bilan bir xil — tekshirishda «tayyor», qoʻllashda xato boʻlmasin
            int max = p.kind() == SheetKind.PRODUCTS ? CatalogImport.MAX_PRODUCTS : CatalogImport.MAX_COUNTERPARTIES;
            if (out.size() > max) {
                throw YuzplusException.badRequest("import.tooManyRows", max);
            }
            return out;
        } catch (IOException | RuntimeException e) {
            if (e instanceof YuzplusException me) {
                throw me;
            }
            throw YuzplusException.badRequest("import.unreadable");
        }
    }

    /**
     * KOʻCH-5: yakuniy solishtirish — manba fayl jami (tekshirishdagi ombor / filial guruhlari) ↔ dasturdagi BQ hujjatlari
     * (shu run yaratgan; qoralama qoʻlda oʻzgartirilgan boʻlsa — farq koʻrinadi). Tovar summasi — faqat {@code cost} bilan.
     */
    @Transactional(readOnly = true)
    MigrationReconcile reconcile(Actor actor, boolean cost, long runId) {
        var run = jdbc.sql("SELECT status, summary::text, created_by FROM migration_run WHERE id = :id")
                .param("id", runId)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getLong(3)})
                .optional()
                .filter(r -> actor.allBranches() || (Long) r[2] == actor.employeeId())
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Status status = Status.valueOf((String) run[0]);
        if (status == Status.CHECKED || status == Status.FAILED) {
            throw YuzplusException.badRequest("migration.notApplied");
        }
        MigrationSummary summary = json.readValue((String) run[1], MigrationSummary.class);
        List<OpeningFileGroup> source = summary.groups() == null ? List.of() : summary.groups();

        record Program(Section section, long branchId, String branch, Long warehouseId, String warehouse, String number, String status, int rows,
                long qty, BigDecimal amount) {}
        List<Program> program = new ArrayList<>();
        program.addAll(jdbc.sql("""
                SELECT ob.branch_id, b.name, ob.warehouse_id, w.name, ob.number, ob.status, count(l.id), coalesce(sum(l.qty), 0),
                       coalesce(sum(yuzplus_qty_amount(l.cost, l.qty, l.product_id)), 0)
                FROM migration_run_doc d JOIN opening_balance ob ON ob.id = d.doc_id
                JOIN branch b ON b.id = ob.branch_id JOIN warehouse w ON w.id = ob.warehouse_id
                LEFT JOIN opening_balance_line l ON l.opening_id = ob.id
                WHERE d.run_id = :r AND d.kind = 'GOODS'
                GROUP BY ob.id, b.name, w.name""")
                .param("r", runId)
                .query((rs, n) -> new Program(Section.GOODS, rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getInt(7), rs.getLong(8), rs.getBigDecimal(9)))
                .list());
        program.addAll(jdbc.sql("""
                SELECT f.kind, f.branch_id, b.name, f.number, f.status, count(l.id), coalesce(sum(l.amount), 0)
                FROM migration_run_doc d JOIN opening_finance f ON f.id = d.doc_id
                JOIN branch b ON b.id = f.branch_id
                LEFT JOIN opening_finance_line l ON l.opening_id = f.id
                WHERE d.run_id = :r AND d.kind <> 'GOODS'
                GROUP BY f.id, b.name""")
                .param("r", runId)
                .query((rs, n) -> new Program(Section.valueOf(rs.getString(1)), rs.getLong(2), rs.getString(3), null, null, rs.getString(4),
                        rs.getString(5), rs.getInt(6), 0, rs.getBigDecimal(7)))
                .list());

        // Bekor qilingan BQ dasturga hech narsa kiritmagan (qoldiq/qarz qaytarilgan) — 0 deb solishtiriladi, «mos» emas
        program.replaceAll(p -> "CANCELLED".equals(p.status()) ? new Program(p.section(), p.branchId(), p.branch(), p.warehouseId(), p.warehouse(),
                p.number(), p.status(), 0, 0, BigDecimal.ZERO) : p);
        List<ReconcileRow> rows = new ArrayList<>();
        List<Program> left = new ArrayList<>(program);
        for (OpeningFileGroup g : source) {
            Program p = left.stream()
                    .filter(x -> x.section() == g.section() && x.branchId() == g.branchId()
                            && java.util.Objects.equals(x.warehouseId(), g.warehouseId()))
                    .findFirst()
                    .orElse(null);
            if (p != null) {
                left.remove(p);
            }
            boolean goods = g.section() == Section.GOODS;
            String programAmount = p == null ? (goods && !cost ? null : "0.00") : goods && !cost ? null : new Money(p.amount()).toString();
            String sourceAmount = goods && !cost ? null : g.amount();
            boolean match = p != null && !"CANCELLED".equals(p.status()) && p.rows() == g.rows() && p.qty() == g.qty()
                    && (sourceAmount == null || new BigDecimal(sourceAmount).compareTo(p.amount()) == 0);
            rows.add(new ReconcileRow(g.section(), g.branchId(), g.branch(), g.warehouseId(), g.warehouse(), g.rows(), g.qty(), sourceAmount,
                    p == null ? 0 : p.rows(), p == null ? 0 : p.qty(), programAmount, p == null ? null : p.number(), p == null ? null : p.status(),
                    match));
        }
        for (Program p : left) {
            boolean goods = p.section() == Section.GOODS;
            rows.add(new ReconcileRow(p.section(), p.branchId(), p.branch(), p.warehouseId(), p.warehouse(), 0, 0, goods && !cost ? null : "0.00",
                    p.rows(), p.qty(), goods && !cost ? null : new Money(p.amount()).toString(), p.number(), p.status(), false));
        }
        return new MigrationReconcile(runId, status, rows, !rows.isEmpty() && rows.stream().allMatch(ReconcileRow::match));
    }

    /** Koʻchirishlar tarixi: hamma filiallarni koʻradigan — barchasi, boshqalar — faqat oʻzi boshlaganlari. */
    @Transactional(readOnly = true)
    List<MigrationRunRow> list(Actor actor) {
        return jdbc.sql("""
                SELECT r.id, r.source, r.opening_date, r.status, r.created_at, e.full_name, r.summary::text,
                       (SELECT coalesce(array_agg(f.name ORDER BY f.seq), '{}') FROM migration_run_file f WHERE f.run_id = r.id) AS files
                FROM migration_run r JOIN employee e ON e.id = r.created_by
                WHERE :all OR r.created_by = :e
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT 100""")
                .param("all", actor.allBranches())
                .param("e", actor.employeeId())
                .query((rs, n) -> new MigrationRunRow(
                        rs.getLong(1),
                        Source.valueOf(rs.getString(2)),
                        rs.getObject(3, LocalDate.class),
                        Status.valueOf(rs.getString(4)),
                        rs.getObject(5, OffsetDateTime.class),
                        rs.getString(6),
                        List.of((String[]) rs.getArray(8).getArray()),
                        json.readValue(rs.getString(7), MigrationSummary.class)))
                .list();
    }

    /** Shu xeshli fayl bilan avval qoʻllangan / oʻtkazilgan koʻchirish (eng oxirgisi). */
    private MigrationPrior prior(String sha) {
        return jdbc.sql("""
                SELECT r.id, r.status, coalesce(r.applied_at, r.created_at), e.full_name
                FROM migration_run_file f JOIN migration_run r ON r.id = f.run_id JOIN employee e ON e.id = r.created_by
                WHERE f.sha256 = :h AND r.status IN ('APPLIED', 'POSTED')
                ORDER BY coalesce(r.applied_at, r.created_at) DESC LIMIT 1""")
                .param("h", sha)
                .query((rs, n) -> new MigrationPrior(rs.getLong(1), Status.valueOf(rs.getString(2)), rs.getObject(3, OffsetDateTime.class),
                        rs.getString(4)))
                .optional()
                .orElse(null);
    }

    private static List<SheetGuess> classify(byte[] bytes) {
        try (ExcelUploadGuard.Permit _ = ExcelUploadGuard.permit(); Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(bytes)))) {
            return MigrationSheets.classify(wb);
        } catch (IOException | RuntimeException e) {
            if (e instanceof YuzplusException me) {
                throw me;
            }
            throw YuzplusException.badRequest("import.unreadable");
        }
    }

    static boolean isOpening(SheetKind k) {
        return k == SheetKind.GOODS || k == SheetKind.CUSTOMER_DEBT || k == SheetKind.SUPPLIER_DEBT || k == SheetKind.MONEY;
    }

    private static String name(Upload u) {
        String n = u.name() == null || u.name().isBlank() ? "fayl.xlsx" : u.name().strip();
        return n.length() > 255 ? n.substring(0, 255) : n;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
