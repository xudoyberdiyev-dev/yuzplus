package uz.yuzplus.integration.opening;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.integration.opening.MigrationModels.MigrationApplyRequest;
import uz.yuzplus.integration.opening.MigrationModels.MigrationApplyResult;
import uz.yuzplus.integration.opening.MigrationModels.MigrationErrorsRequest;
import uz.yuzplus.integration.opening.MigrationModels.MigrationReconcile;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRun;
import uz.yuzplus.integration.opening.MigrationModels.MigrationRunRow;
import uz.yuzplus.integration.opening.MigrationModels.Mode;
import uz.yuzplus.integration.opening.MigrationModels.Source;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * KOʻCH — koʻchish ustasi (SmartUp / 1C / 100+ shabloni). Ruxsat — {@code migration.run} (standart: Direktor va Bosh administrator);
 * qoldiq varaqlari uchun mavjud BQ ruxsatlari ham amal qiladi (opening.goods, opening.finance, tannarx — prices.cost).
 * «Yangi imkoniyatlar» kaliti ortida (CLAUDE.md 6a).
 */
@RestController
@RequestMapping("/api/migration")
@Tag(name = "migration", description = "Koʻchish ustasi")
class MigrationController {

    private final Migrations migrations;
    private final CurrentActor currentActor;
    private final Features features;
    private final Texts texts;

    MigrationController(Migrations migrations, CurrentActor currentActor, Features features, Texts texts) {
        this.migrations = migrations;
        this.currentActor = currentActor;
        this.features = features;
        this.texts = texts;
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/runs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('migration.run')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Koʻchirishni boshlash — fayllarni tekshirish",
            description = "Hech narsa yaratilmaydi: har varaq turi aniqlanadi, qoldiq/qarz/kassa varaqlari BQ1 qoidalari bilan tekshiriladi, "
                    + "ishga tushirish CHECKED holatida saqlanadi (fayl matni emas — nomi, hajmi, SHA-256 va jami). plan (ixtiyoriy) — mahsulot/mijoz/"
                    + "taʼminotchi varaqlari ustun moslashi: ulardagi yozuvlar qoldiq va qarz tekshiruvida «topildi» deb sanaladi.")
    MigrationRun start(@RequestPart(name = "files", required = false) List<MultipartFile> files, @RequestParam Source source,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @Valid @RequestPart(name = "plan", required = false) MigrationApplyRequest plan, Authentication auth) throws IOException {
        Actor actor = actor();
        List<Migrations.Upload> uploads = uploads(files);
        return migrations.check(actor, openingRights(auth), uploads, source, date, plan == null ? List.of() : plan.sheets());
    }

    private static List<Migrations.Upload> uploads(List<MultipartFile> files) throws IOException {
        if (files == null || files.isEmpty()) {
            throw YuzplusException.badRequest("import.empty");
        }
        if (files.size() > MigrationModels.MAX_FILES) {
            throw YuzplusException.badRequest("migration.tooManyFiles", MigrationModels.MAX_FILES);
        }
        List<Migrations.Upload> uploads = new ArrayList<>();
        for (MultipartFile f : files) {
            if (f.isEmpty()) {
                throw YuzplusException.badRequest("import.empty");
            }
            if (f.getSize() > OpeningImportModels.MAX_FILE_BYTES) {
                throw YuzplusException.badRequest("openingImport.tooLarge", 10);
            }
            uploads.add(new Migrations.Upload(f.getOriginalFilename(), f.getBytes()));
        }
        return uploads;
    }

    private static OpeningImports.Rights openingRights(Authentication auth) {
        return new OpeningImports.Rights(has(auth, "opening.goods"), has(auth, "opening.finance"), has(auth, "prices.cost"),
                has(auth, "opening.approve"));
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/runs/{id}/apply", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('migration.run')")
    @Operation(summary = "Koʻchirishni qoʻllash (bitta tranzaksiya)",
            description = "Tekshirilgan fayllarning oʻzi (SHA-256) va mahsulot/mijoz/taʼminotchi varaqlari uchun ustun moslash (plan). Tartib: "
                    + "mahsulotlar → mijozlar → taʼminotchilar → BQ qoralamalari; mode=POST — oʻtkaziladi (opening.approve). Katalogda xato "
                    + "qatorlar oʻtkazib yuboriladi (mavjud kartaga tegilmaydi); qoldiq/qarz/kassada xato — hech narsa yozilmaydi. "
                    + "Ruxsatlar: products.create, clients.create, suppliers.create, opening.create.")
    MigrationApplyResult apply(@PathVariable long id, @RequestPart(name = "files", required = false) List<MultipartFile> files,
            @Valid @RequestPart(name = "plan", required = false) MigrationApplyRequest plan, @RequestParam(defaultValue = "DRAFT") Mode mode,
            Authentication auth) throws IOException {
        Actor actor = actor();
        List<Migrations.Upload> uploads = uploads(files);
        var rights = new Migrations.ApplyRights(has(auth, "products.create"), has(auth, "clients.create"), has(auth, "suppliers.create"),
                has(auth, "opening.create"), openingRights(auth));
        return migrations.apply(actor, rights, id, uploads, plan == null ? List.of() : plan.sheets(), mode);
    }

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private static void send(HttpServletResponse response, String fileName, byte[] body) throws IOException {
        response.setContentType(XLSX);
        response.setHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/runs/{id}/missing-products", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('migration.run')")
    @Operation(summary = "«Yetishmayotgan mahsulotlar» fayli (.xlsx)",
            description = "Qoldiq faylida boʻlib katalogda va shu koʻchirishning mahsulot varaqlarida yoʻq mahsulotlar — mahsulot shabloni "
                    + "ustunlarida (kod, nom, shtrix-kod toʻldirilgan). Toʻldirib, ustaga «Mahsulotlar» varagʻi sifatida qayta yuklanadi.")
    void missingProducts(@PathVariable long id, @RequestPart(name = "files", required = false) List<MultipartFile> files,
            @Valid @RequestPart(name = "plan", required = false) MigrationApplyRequest plan, Authentication auth, HttpServletResponse response)
            throws IOException {
        Actor actor = actor();
        List<Migrations.Upload> uploads = uploads(files);
        var buf = new java.io.ByteArrayOutputStream();
        migrations.missingProducts(actor, openingRights(auth), id, uploads, plan == null ? List.of() : plan.sheets(), buf);
        send(response, "yetishmayotgan-mahsulotlar.xlsx", buf.toByteArray());
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/runs/{id}/errors", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('migration.run')")
    @Operation(summary = "Xatolar fayli (.xlsx)",
            description = "Ustada koʻrsatilgan xatolar: har varaqning xatoli qatorlari asl ustunlari bilan + «Xato» ustuni — tuzatib, qayta yuklash uchun.")
    void errors(@PathVariable long id, @RequestPart(name = "files", required = false) List<MultipartFile> files,
            @Valid @RequestPart(name = "errors", required = false) MigrationErrorsRequest errors, HttpServletResponse response) throws IOException {
        Actor actor = actor();
        List<Migrations.Upload> uploads = uploads(files);
        List<MigrationExcel.ErrorRow> rows = errors == null ? List.of()
                : errors.errors().stream().map(e -> new MigrationExcel.ErrorRow(e.file(), e.sheet(), e.row(), e.message())).toList();
        var locale = Texts.requestLocale();
        var labels = new MigrationExcel.Labels(texts.getIn(locale, "migration.col.error"), texts.getIn(locale, "migration.col.general"),
                texts.getIn(locale, "migration.col.file"), texts.getIn(locale, "migration.col.sheet"));
        var buf = new java.io.ByteArrayOutputStream();
        migrations.errors(actor, id, uploads, rows, labels, buf);
        send(response, "kochish-xatolar.xlsx", buf.toByteArray());
    }

    @HeavyRequest
    @GetMapping("/template")
    @PreAuthorize("hasAuthority('migration.run')")
    @Operation(summary = "100+ shabloni (.xlsx, 7 varaq)",
            description = "Mahsulotlar, Mijozlar, Taʼminotchilar (faqat sarlavha) va boshlangʻich qoldiqning 4 varagʻi (izoh va namuna bilan).")
    void template(HttpServletResponse response) throws IOException {
        actor();
        response.setContentType(XLSX);
        response.setHeader("Content-Disposition", "attachment; filename=\"kochish-shablon.xlsx\"");
        MigrationTemplate.write(response.getOutputStream());
    }

    @GetMapping("/runs/{id}/reconcile")
    @PreAuthorize("hasAuthority('migration.run')")
    @Operation(summary = "Yakuniy solishtirish: manba fayl ↔ dastur",
            description = "Har ombor (tovar) va filial × tur (qarz, kassa) boʻyicha: qatorlar, dona, summa. Tovar summasi — faqat prices.cost bilan.")
    MigrationReconcile reconcile(@PathVariable long id, Authentication auth) {
        return migrations.reconcile(actor(), has(auth, "prices.cost"), id);
    }

    @GetMapping("/runs")
    @PreAuthorize("hasAuthority('migration.run')")
    @Operation(summary = "Koʻchirishlar tarixi", description = "Oxirgi 100 ta; hamma filialni koʻrmaydigan — faqat oʻzi boshlaganlari.")
    List<MigrationRunRow> runs() {
        return migrations.list(actor());
    }
}
