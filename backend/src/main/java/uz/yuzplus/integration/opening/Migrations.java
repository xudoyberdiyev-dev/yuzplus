package uz.yuzplus.integration.opening;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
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
import uz.yuzplus.integration.opening.MigrationModels.MigrationPrior;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRun;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRunRow;
import uz.yuzplus.integration.opening.MigrationModels.MigrationSheet;
import uz.yuzplus.integration.opening.MigrationModels.Mode;
import uz.yuzplus.integration.opening.MigrationModels.SheetPlan;
import uz.yuzplus.integration.opening.MigrationModels.MigrationSummary;
import uz.yuzplus.integration.opening.MigrationModels.Source;
import uz.yuzplus.integration.opening.MigrationModels.Status;
import uz.yuzplus.integration.opening.MigrationSheets.SheetGuess;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileDoc;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFilePreview;
import uz.yuzplus.integration.opening.OpeningImportModels.OpeningFileSection;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelUploadGuard;
import uz.yuzplus.shared.security.Actor;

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

    Migrations(JdbcClient jdbc, OpeningImports opening, JsonMapper json, AuditLog audit, CatalogImport catalog) {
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
        for (int i = 0; i < uploads.size(); i++) {
            Upload u = uploads.get(i);
            String sha = sha256(u.bytes());
            files.add(new MigrationFile(name(u), u.bytes().length, sha, prior(sha)));
            List<SheetGuess> guesses = classify(u.bytes());
            boolean hasOpening = false;
            for (SheetGuess g : guesses) {
                if (g.rows() > MAX_ROWS) {
                    throw YuzplusException.badRequest("import.tooManyRows", MAX_ROWS);
                }
                sheets.add(new MigrationSheet(i, g.name(), g.kind(), g.headerRow(), g.confident(), g.rows()));
                hasOpening |= isOpening(g.kind());
            }
            if (hasOpening) {
                OpeningImports.Checked c = opening.check(actor, rights, new ByteArrayInputStream(u.bytes()), name(u), date, pending);
                previews.add(c.preview());
                missing.addAll(c.missing());
            }
        }
        boolean recognised = sheets.stream().anyMatch(s -> s.kind() != SheetKind.UNKNOWN && s.rows() > 0);
        boolean canApply = recognised && previews.stream().allMatch(OpeningFilePreview::canApply);
        List<OpeningFileSection> sections = previews.stream().flatMap(p -> p.sections().stream()).toList();

        long id = jdbc.sql("""
                INSERT INTO migration_run (source, opening_date, status, summary, created_by)
                VALUES (:s, :d, 'CHECKED', CAST(:j AS jsonb), :e) RETURNING id""")
                .param("s", source.name())
                .param("d", date)
                .param("j", json.writeValueAsString(new MigrationSummary(sheets, sections)))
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
            if (classify(u.bytes()).stream().anyMatch(g -> isOpening(g.kind()))) {
                missing.addAll(opening.check(actor, rights, new ByteArrayInputStream(u.bytes()), name(u), h.date(), pending).missing());
            }
        }
        MigrationExcel.missingProducts(List.copyOf(missing), out);
    }

    /** KOʻCH-4: xatolar fayli — xatoli qatorlar asl ustunlari bilan + «Xato» ustuni. */
    @Transactional(readOnly = true)
    void errors(Actor actor, long runId, List<Upload> uploads, List<MigrationExcel.ErrorRow> errors, MigrationExcel.Labels labels,
            OutputStream out) throws IOException {
        head(actor, runId, uploads, false);
        MigrationExcel.errors(uploads.stream().map(Upload::bytes).toList(), uploads.stream().map(Migrations::name).toList(), errors, labels, out);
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
        for (Upload u : uploads) {
            if (classify(u.bytes()).stream().noneMatch(g -> isOpening(g.kind()))) {
                continue;
            }
            if (!rights.opening()) {
                throw YuzplusException.forbidden("migration.sectionForbidden", name(u));
            }
            docs.addAll(opening.apply(actor, rights.openingRights(), new ByteArrayInputStream(u.bytes()), name(u), date, post).documents());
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
                        addIfPresent(codes, r.values().get("code"));
                        addIfPresent(codes, r.values().get("barcode"));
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
        return new OpeningImports.Pending(Set.copyOf(codes), Set.copyOf(names), Set.copyOf(customers), Set.copyOf(suppliers));
    }

    private static void addIfPresent(Set<String> set, String v) {
        if (v != null && !v.isBlank()) {
            set.add(v.strip());
        }
    }

    /** Varaqdan katalog qatorlari: sarlavhadan keyingi qatorlar, moslangan ustunlar; hamma qiymati boʻsh qator tashlanadi. */
    private static List<CatalogImport.Row> rows(byte[] bytes, SheetPlan p) {
        try (Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(bytes)))) {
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
                    String v = c == null ? "" : fmt.formatCellValue(c).strip();
                    values.put(m.getKey(), v);
                    blank &= v.isEmpty();
                }
                if (!blank) {
                    out.add(new CatalogImport.Row(i + 1 - p.headerRow(), values));
                }
            }
            if (out.size() > MAX_ROWS) {
                throw YuzplusException.badRequest("import.tooManyRows", MAX_ROWS);
            }
            return out;
        } catch (IOException | RuntimeException e) {
            if (e instanceof YuzplusException me) {
                throw me;
            }
            throw YuzplusException.badRequest("import.unreadable");
        }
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
        try (Workbook wb = WorkbookFactory.create(ExcelUploadGuard.check(new ByteArrayInputStream(bytes)))) {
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
