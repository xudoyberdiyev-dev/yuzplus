package uz.yuzplus.integration.opening;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.integration.opening.MigrationModels.MigrationFile;
import uz.yuzplus.integration.opening.MigrationModels.MigrationPrior;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRun;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRunRow;
import uz.yuzplus.integration.opening.MigrationModels.MigrationSheet;
import uz.yuzplus.integration.opening.MigrationModels.MigrationSummary;
import uz.yuzplus.integration.opening.MigrationModels.Source;
import uz.yuzplus.integration.opening.MigrationModels.Status;
import uz.yuzplus.integration.opening.MigrationSheets.SheetGuess;
import uz.yuzplus.integration.opening.MigrationSheets.SheetKind;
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

    Migrations(JdbcClient jdbc, OpeningImports opening, JsonMapper json, AuditLog audit) {
        this.jdbc = jdbc;
        this.opening = opening;
        this.json = json;
        this.audit = audit;
    }

    /** Yuklangan fayl: nomi va baytlari (hajm chegarasi — controllerda). */
    record Upload(String name, byte[] bytes) {}

    @Transactional
    MigrationRun check(Actor actor, OpeningImports.Rights rights, List<Upload> uploads, Source source, LocalDate date) {
        if (uploads.isEmpty()) {
            throw YuzplusException.badRequest("import.empty");
        }
        if (uploads.size() > MigrationModels.MAX_FILES) {
            throw YuzplusException.badRequest("migration.tooManyFiles", MigrationModels.MAX_FILES);
        }
        List<MigrationFile> files = new ArrayList<>();
        List<MigrationSheet> sheets = new ArrayList<>();
        List<OpeningFilePreview> previews = new ArrayList<>();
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
                previews.add(opening.preview(actor, rights, new ByteArrayInputStream(u.bytes()), name(u), date));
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
        return new MigrationRun(id, source, date, Status.CHECKED, head.getKey(), head.getValue(), files, sheets, previews, canApply);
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
