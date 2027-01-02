package uz.yuzplus.catalog.counterparty;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.ContractRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.CounterpartyDetail;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.CounterpartyRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.CounterpartyRow;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.LicenseRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.CounterpartyPage;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.PriceTypeAttachRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.PriceTypeAttachResult;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.PriceTypeCustomers;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.ReasonRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.Role;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.SortField;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.Status;
import uz.yuzplus.catalog.counterparty.CounterpartyModels.TermsRequest;
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.catalog.counterparty.CounterpartyImport.CounterpartyImportRequest;
import uz.yuzplus.catalog.counterparty.CounterpartyImport.CounterpartyImportResult;
import uz.yuzplus.catalog.product.ProductImport;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.pdf.PdfFormat;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * Kontragentlar (Ma'lumotnomalar → Mijozlar / Yetkazib beruvchilar). Ruxsat kartadagi rol bo'yicha (1.3):
 * mijoz — {@code clients.*}, yetkazib beruvchi — {@code suppliers.*}; ikki rolli kartada ikkala tomon tekshiriladi.
 * Filial shartlarida xodim faqat ruxsati bor tomonni o'zgartiradi (masalan, Xarid — faqat YB shartlarini).
 */
@RestController
@RequestMapping("/api/counterparties")
@Tag(name = "counterparties", description = "Kontragentlar")
class CounterpartyController {


    private final Counterparties counterparties;
    private final CurrentActor currentActor;
    private final CounterpartyExcel excel;
    private final CounterpartyOverview overview;
    private final CounterpartyDocuments documents;
    private final CounterpartyImport importer;
    private final ProductImport files;

    CounterpartyController(Counterparties counterparties, CurrentActor currentActor, CounterpartyExcel excel, CounterpartyOverview overview,
            CounterpartyDocuments documents, CounterpartyImport importer, ProductImport files,
            uz.yuzplus.shared.security.ClientZoneScope zoneScope) {
        this.zoneScope = zoneScope;
        this.counterparties = counterparties;
        this.currentActor = currentActor;
        this.excel = excel;
        this.overview = overview;
        this.documents = documents;
        this.importer = importer;
        this.files = files;
    }

    private final uz.yuzplus.shared.security.ClientZoneScope zoneScope;

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    private static void require(Authentication auth, String key) {
        if (!has(auth, key)) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
    }

    /** Karta: mijoz tomoni — clients.create, YB tomoni — suppliers.create (ikkalasi bo'lsa ikkalasi). */
    private static void requireEdit(Authentication auth, boolean customer, boolean supplier) {
        if ((customer && !has(auth, "clients.create")) || (supplier && !has(auth, "suppliers.create")) || (!customer && !supplier
                && !has(auth, "clients.create") && !has(auth, "suppliers.create"))) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
    }

    private static void requireEdit(Authentication auth, CounterpartyDetail cp) {
        requireEdit(auth, cp.customer(), cp.supplier());
    }

    private static void requireBlock(Authentication auth, CounterpartyDetail cp) {
        if (!((cp.customer() && has(auth, "clients.block")) || (cp.supplier() && has(auth, "suppliers.block")))) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
    }

    /** Litsenziya: clients.lic + kartani koʻrish (zona); sof taʼminotchi kartasi — suppliers.create bilan ham. */
    private static void requireLicenseEdit(Authentication auth, CounterpartyDetail cp) {
        require(auth, "clients.lic");
        if (!cp.customer()) {
            requireEdit(auth, cp);
        }
    }

    private CounterpartyDetail detail(long id) {
        zoneScope.requireCounterpartyVisible(id); // OK2: mijoz — oʻz zonasidan, sof taʼminotchi — suppliers.view bilan
        return counterparties.find(id, actor()).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Kontragentlar", description = "Qidiruv: nom, STIR, telefon, kontakt (lotin/kirill farqsiz).")
    CounterpartyPage list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "ALL") Role role,
            @RequestParam(defaultValue = "ACTIVE") Status status,
            @RequestParam(required = false) Long regionId,
            @Parameter(description = "Eskirgan: sort=TIN bilan bir xil") @RequestParam(defaultValue = "false") boolean sortByTin,
            @RequestParam(required = false) SortField sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @Parameter(description = "V2-M2: masʼul xodim boʻyicha") @RequestParam(required = false) Long managerId,
            @Parameter(description = "V2-M2: «Masʼuli yoʻq»") @RequestParam(defaultValue = "false") boolean noManager,
            Authentication auth) {
        return counterparties.search(q, scope(auth, role), status, regionId, sort(sort, sortByTin), desc, Math.max(page, 0),
                Math.clamp(size, 1, 200), zoneScope.restrictedOperator().orElse(null), managerId, noManager);
    }

    /** P1: mijozlar — clients.view, YB — suppliers.view; ALL faqat ruxsat etilgan tomonga toraytiriladi. */
    static Role scope(Authentication auth, Role role) {
        boolean customers = has(auth, "clients.view");
        boolean suppliers = has(auth, "suppliers.view");
        Role scope = switch (role) {
            case CUSTOMER -> customers ? Role.CUSTOMER : null;
            case SUPPLIER -> suppliers ? Role.SUPPLIER : null;
            case ALL -> customers && suppliers ? Role.ALL : customers ? Role.CUSTOMER : suppliers ? Role.SUPPLIER : null;
        };
        if (scope == null) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return scope;
    }

    private static SortField sort(SortField sort, boolean sortByTin) {
        return sort != null ? sort : sortByTin ? SortField.TIN : SortField.NAME;
    }

    @GetMapping("/overview")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Mijozlar / Yetkazib beruvchilar ro'yxati (prototip Counterparties)",
            description = "To'liq ro'yxat: filial shartlari, litsenziya, qarz, oxirgi sotuv/kirim. branchId — faqat barcha filiallarni ko'radiganlar uchun.")
    CounterpartyOverview.CounterpartyOverviewPage overview(
            @RequestParam(defaultValue = "CUSTOMER") Role role,
            @RequestParam(required = false) Long branchId,
            Authentication auth) {
        boolean customers = role != Role.SUPPLIER;
        if (!has(auth, customers ? "clients.view" : "suppliers.view")) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return overview.overview(actor(), customers, branchId, has(auth, customers ? "clients.contact" : "suppliers.contact"),
                zoneScope.restrictedOperator().orElse(null)); // OK2
    }

    @GetMapping("/{id}/summary")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Kartochka o'ng paneli: filiallar bo'yicha qarz, limit, oxirgi sotuv/kirim va to'lov")
    CounterpartyOverview.CounterpartySummary summary(@PathVariable long id, @RequestParam(defaultValue = "CUSTOMER") Role role,
            Authentication auth) {
        boolean customers = role != Role.SUPPLIER;
        if (!has(auth, customers ? "clients.view" : "suppliers.view")) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        detail(id);
        if (customers) {
            zoneScope.requireVisible(id); // OK2: mijoz paneli (qarz, toʻlov) — faqat oʻz zonasi mijozi
        }
        return overview.summary(actor(), id, customers);
    }

    @GetMapping("/{id}/documents")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Kartochka hujjat yorliqlari: Buyurtmalar, Sotuvlar, To'lovlar, Qaytarishlar, Kirimlar (oxirgi 100 ta)",
            description = "Ruxsat: kartochka (clients.view / suppliers.view) + yorliq ruxsati — orders.view, shipments.view, payments.view, "
                    + "qm.view / qy.view, receipt.view, Bonus — sdebt.view yoki supplierBonus.confirm. Filial — xodim ko'radiganlari.")
    CounterpartyDocuments.CounterpartyDocumentsPage documents(@PathVariable long id, @RequestParam(defaultValue = "CUSTOMER") Role role,
            @RequestParam CounterpartyDocuments.Section section, Authentication auth) {
        boolean customers = role != Role.SUPPLIER;
        require(auth, customers ? "clients.view" : "suppliers.view");
        String need = switch (section) {
            case ORDERS -> customers ? "orders.view" : null;
            case SALES -> customers ? "shipments.view" : null;
            case PAYMENTS -> "payments.view";
            case RETURNS -> customers ? "qm.view" : "qy.view";
            case RECEIPTS -> customers ? null : "receipt.view";
            case BONUS -> customers ? null : has(auth, "supplierBonus.confirm") ? "supplierBonus.confirm" : "sdebt.view";
        };
        if (need == null) {
            throw YuzplusException.badRequest("counterparty.section.invalid");
        }
        require(auth, need);
        detail(id);
        if (customers) {
            zoneScope.requireVisible(id); // OK2: mijoz hujjatlari (MT ham) — faqat oʻz zonasi mijozi
        }
        return documents.list(actor(), id, customers, section);
    }

    @GetMapping("/{id}/products")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "YB kartochkasi «Mahsulotlar»: o'tkazilgan kirimlardagi mahsulotlar (oxirgi narx, sana, soni, kirimlar)",
            description = "Ruxsat: suppliers.view + receipt.view. days — oxirgi N kun (30, 90), bo'sh — hammasi. Narx — faqat prices.cost "
                    + "(kirim qoidasi bilan bir xil). Filial — xodim ko'radiganlari.")
    CounterpartyDocuments.SupplierProductsPage products(@PathVariable long id, @RequestParam(required = false) Integer days,
            Authentication auth) {
        require(auth, "suppliers.view");
        require(auth, "receipt.view");
        if (days != null && (days < 1 || days > 3660)) {
            throw YuzplusException.badRequest("counterparty.section.invalid");
        }
        detail(id);
        boolean prices = has(auth, "prices.cost");
        return documents.products(actor(), id, days, prices, LocalDate.now(PdfFormat.TASHKENT));
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Kartochka «Tarix»: yaratish, tahrir, shartlar, holat, litsenziya va shartnoma o'zgarishlari (yangisi birinchi)")
    List<CounterpartyDocuments.CounterpartyHistoryEvent> history(@PathVariable long id, @RequestParam(defaultValue = "CUSTOMER") Role role,
            Authentication auth) {
        require(auth, role != Role.SUPPLIER ? "clients.view" : "suppliers.view");
        detail(id);
        if (role != Role.SUPPLIER) {
            zoneScope.requireVisible(id); // OK2: mijoz konteksti — qatʼiy
        }
        return documents.history(actor(), id);
    }

    @GetMapping("/price-type-customers")
    @PreAuthorize("hasAuthority('clients.terms')")
    @Operation(summary = "Narx turiga biriktirish — mijozlar ro'yxati",
            description = "Faol mijozlar va shu filialdagi joriy narx turi; avval shu turga biriktirilganlar. Qidiruv: nom, STIR.")
    PriceTypeCustomers priceTypeCustomers(@RequestParam long branchId, @RequestParam long priceTypeId,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "200") int limit) {
        if (!actor().canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        return counterparties.priceTypeCustomers(branchId, priceTypeId, q, Math.clamp(limit, 1, 500));
    }

    @PutMapping("/price-type-customers")
    @PreAuthorize("hasAuthority('clients.terms')")
    @Operation(summary = "Mijozlarni narx turiga biriktirish",
            description = "attach — shu filial shartidagi narx turi shu turga; detach — shu turda bo'lsa bazaviyga qaytadi. Auditda.")
    PriceTypeAttachResult attachPriceType(@Valid @RequestBody PriceTypeAttachRequest r) {
        if (!actor().canAccessBranch(r.branchId())) {
            throw YuzplusException.notFound("error.notFound");
        }
        return new PriceTypeAttachResult(counterparties.attachPriceType(r));
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/export")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Excel'ga eksport (.xlsx)",
            description = "Jadvaldagi filtrlar va saralash bilan; ko'pi bilan 50 000 qator. Mijozlar — clients.view, YB — suppliers.view; "
                    + "telefon va kontakt — clients.contact / suppliers.contact bilan.")
    void export(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "ALL") Role role,
            @RequestParam(defaultValue = "ACTIVE") Status status,
            @RequestParam(required = false) Long regionId,
            @RequestParam(required = false) SortField sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @Parameter(description = "Faqat shu kontragentlar (jadvalda tanlanganlar)") @RequestParam(required = false) List<Long> ids,
            Authentication auth,
            HttpServletResponse response) throws IOException {
        Role scope = scope(auth, role);
        boolean contacts = switch (scope) {
            case CUSTOMER -> has(auth, "clients.contact");
            case SUPPLIER -> has(auth, "suppliers.contact");
            case ALL -> has(auth, "clients.contact") && has(auth, "suppliers.contact");
        };
        String file = switch (scope) {
            case CUSTOMER -> "mijozlar.xlsx";
            case SUPPLIER -> "yetkazib-beruvchilar.xlsx";
            case ALL -> "kontragentlar.xlsx";
        };
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + file + "\"");
        CounterpartyPage rows = counterparties.search(q, scope, status, regionId, sort(sort, false), desc, 0, CounterpartyExcel.MAX_EXPORT_ROWS,
                zoneScope.restrictedOperator().orElse(null));
        if (ids != null && !ids.isEmpty()) {
            Set<Long> only = Set.copyOf(ids);
            List<CounterpartyRow> picked = rows.items().stream().filter(r -> only.contains(r.id())).toList();
            rows = new CounterpartyPage(picked, picked.size(), 0, picked.size());
        }
        excel.export(rows, contacts, response.getOutputStream());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('clients.view', 'suppliers.view')")
    @Operation(summary = "Kontragent kartasi")
    CounterpartyDetail get(@PathVariable long id, Authentication auth) {
        CounterpartyDetail cp = detail(id);
        // P1: faqat ko'rish ruxsati bor tomon (mijoz / YB) kartasi; aks holda — topilmadi.
        boolean neither = !cp.customer() && !cp.supplier();
        if (!((cp.customer() || neither) && has(auth, "clients.view")) && !((cp.supplier() || neither) && has(auth, "suppliers.view"))) {
            throw YuzplusException.notFound("error.notFound");
        }
        return cp;
    }

    // ===== Import ustasi (prototip ImportWizard «cust» / «sup») =====

    private static void requireImport(Authentication auth, Role role) {
        if (role == Role.ALL) {
            throw YuzplusException.badRequest("counterparty.roleRequired");
        }
        requireEdit(auth, role == Role.CUSTOMER, role == Role.SUPPLIER);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/import/read", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Import ustasi: faylni o'qish",
            description = ".xlsx yoki .csv — varaqlar va katakchalar (matn). Hech narsa yozilmaydi; sarlavha va ustunlar brauzerda tanlanadi.")
    ProductImport.ImportFile importRead(@RequestPart("file") MultipartFile file) throws IOException {
        try (var in = file.getInputStream()) {
            return files.read(file.getOriginalFilename(), file.getSize(), in);
        }
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping("/import/check")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Import ustasi: qatorlarni tekshirish yoki yaratish",
            description = "role — CUSTOMER (clients.create) yoki SUPPLIER (suppliers.create). apply=false — har qator uchun holat va izohlar; "
                    + "apply=true — OK va ogohlantirishli qatorlar bitta tranzaksiyada yaratiladi, xato qatorlar o'tkazib yuboriladi. "
                    + "Limit va muddatlar branchId filial shartlariga yoziladi (clients.terms / suppliers.terms bo'lsa).")
    CounterpartyImportResult importCheck(@Valid @RequestBody CounterpartyImportRequest r, @RequestParam(defaultValue = "false") boolean apply,
            Authentication auth) {
        requireImport(auth, r.role());
        if (r.branchId() != null && !actor().canAccessBranch(r.branchId())) {
            throw YuzplusException.notFound("error.notFound");
        }
        boolean terms = has(auth, r.role() == Role.CUSTOMER ? "clients.terms" : "suppliers.terms");
        return importer.check(r, apply, terms);
    }

    @GetMapping("/import/profile")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Import ustasi: saqlangan moslashtirish profili", description = "Profil bo'lmasa — 204.")
    ResponseEntity<ProductImport.ImportProfile> importProfile(@RequestParam Role role, Authentication auth) {
        requireImport(auth, role);
        return files.profile(CounterpartyImport.profileType(role)).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PutMapping("/import/profile")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Import ustasi: moslashtirishni saqlash", description = "Keyingi safar avtomatik qo'llanadi.")
    ProductImport.ImportProfile saveImportProfile(@RequestParam Role role, @Valid @RequestBody ProductImport.ImportProfileRequest r,
            Authentication auth) {
        requireImport(auth, role);
        return files.saveProfile(CounterpartyImport.profileType(role), CounterpartyImport.fields(role), r);
    }

    @PostMapping
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Kontragent qo'shish")
    CounterpartyDetail create(@Valid @RequestBody CounterpartyRequest r, Authentication auth) {
        requireEdit(auth, r.customer(), r.supplier());
        long created = counterparties.create(r);
        // Yangi mijoz — yaratganga javob qaytadi (zonasi boʻlmasa operator roʻyxatida keyin koʻrinmaydi — OK2)
        return counterparties.find(created, actor()).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Kartani tahrirlash")
    CounterpartyDetail update(@PathVariable long id, @Valid @RequestBody CounterpartyRequest r, Authentication auth) {
        CounterpartyDetail current = detail(id);
        requireEdit(auth, current.customer() || r.customer(), current.supplier() || r.supplier());
        counterparties.update(id, r);
        return detail(id);
    }

    @PutMapping("/{id}/point")
    @PreAuthorize("hasAuthority('clients.create')")
    @Operation(summary = "HT-1: mijozning xaritadagi nuqtasini qoʻlda belgilash")
    CounterpartyDetail setPoint(@PathVariable long id, @Valid @RequestBody CounterpartyModels.PointRequest r, Authentication auth) {
        CounterpartyDetail current = detail(id);
        if (!current.customer()) {
            throw YuzplusException.notFound("error.notFound");
        }
        requireEdit(auth, true, false);
        counterparties.setPoint(id, r.lat(), r.lng());
        return detail(id);
    }

    @PostMapping("/{id}/block")
    @PreAuthorize("hasAnyAuthority('clients.block', 'suppliers.block')")
    @Operation(summary = "Bloklash", description = "Bloklangan mijozga buyurtma kiritilmaydi.")
    CounterpartyDetail block(@PathVariable long id, @Valid @RequestBody ReasonRequest r, Authentication auth) {
        requireBlock(auth, detail(id));
        counterparties.block(id, r.reason());
        return detail(id);
    }

    @PostMapping("/{id}/unblock")
    @PreAuthorize("hasAnyAuthority('clients.block', 'suppliers.block')")
    @Operation(summary = "Blokdan chiqarish")
    CounterpartyDetail unblock(@PathVariable long id, Authentication auth) {
        requireBlock(auth, detail(id));
        counterparties.unblock(id);
        return detail(id);
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Nofaol qilish")
    CounterpartyDetail deactivate(@PathVariable long id, @Valid @RequestBody ReasonRequest r, Authentication auth) {
        requireEdit(auth, detail(id));
        counterparties.setActive(id, false, r.reason());
        return detail(id);
    }

    @PostMapping("/{id}/activate")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Faollashtirish")
    CounterpartyDetail activate(@PathVariable long id, Authentication auth) {
        requireEdit(auth, detail(id));
        counterparties.setActive(id, true, null);
        return detail(id);
    }

    @PostMapping("/{id}/licenses")
    @PreAuthorize("hasAuthority('clients.lic')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Litsenziya qo'shish")
    CounterpartyDetail addLicense(@PathVariable long id, @Valid @RequestBody LicenseRequest r, Authentication auth) {
        requireLicenseEdit(auth, detail(id));
        counterparties.saveLicense(id, null, r);
        return detail(id);
    }

    @PutMapping("/{id}/licenses/{licenseId}")
    @PreAuthorize("hasAuthority('clients.lic')")
    @Operation(summary = "Litsenziyani tahrirlash")
    CounterpartyDetail updateLicense(@PathVariable long id, @PathVariable long licenseId, @Valid @RequestBody LicenseRequest r,
            Authentication auth) {
        requireLicenseEdit(auth, detail(id));
        counterparties.saveLicense(id, licenseId, r);
        return detail(id);
    }

    @PostMapping("/{id}/contracts")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Shartnoma qo'shish")
    CounterpartyDetail addContract(@PathVariable long id, @Valid @RequestBody ContractRequest r, Authentication auth) {
        requireEdit(auth, detail(id));
        counterparties.saveContract(id, null, r, actor());
        return detail(id);
    }

    @PutMapping("/{id}/contracts/{contractId}")
    @PreAuthorize("hasAnyAuthority('clients.create', 'suppliers.create')")
    @Operation(summary = "Shartnomani tahrirlash")
    CounterpartyDetail updateContract(@PathVariable long id, @PathVariable long contractId, @Valid @RequestBody ContractRequest r,
            Authentication auth) {
        requireEdit(auth, detail(id));
        counterparties.saveContract(id, contractId, r, actor());
        return detail(id);
    }

    @PutMapping("/{id}/terms/{branchId}")
    @PreAuthorize("hasAnyAuthority('clients.terms', 'suppliers.terms')")
    @Operation(summary = "Filial shartlari", description = "Limit, to'lov muddati, narx turi, minimal yaroqlilik, operator; YB shartlari.")
    CounterpartyDetail saveTerms(@PathVariable long id, @PathVariable long branchId, @Valid @RequestBody TermsRequest r,
            Authentication auth) {
        if (!actor().canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        CounterpartyDetail cp = detail(id);
        boolean customerSide = cp.customer() && has(auth, "clients.terms");
        boolean supplierSide = cp.supplier() && has(auth, "suppliers.terms");
        if (!customerSide && !supplierSide) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        counterparties.saveTerms(id, branchId, r, customerSide, supplierSide, true);
        return detail(id);
    }
}
