package uz.yuzplus.catalog.product;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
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
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.catalog.product.ProductModels.ChangeCodeRequest;
import uz.yuzplus.catalog.product.ProductModels.DeactivateRequest;
import uz.yuzplus.catalog.product.ProductModels.Filter;
import uz.yuzplus.catalog.product.ProductModels.ProductPage;
import uz.yuzplus.catalog.product.ProductModels.ProductDetail;
import uz.yuzplus.catalog.product.ProductModels.ProductRequest;
import uz.yuzplus.catalog.product.ProductModels.SortField;
import uz.yuzplus.catalog.product.ProductModels.Status;
import uz.yuzplus.catalog.product.ProductModels.View;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * Mahsulotlar (Ma'lumotnomalar → Mahsulotlar). Ko'rish — har bir kirgan xodim; o'zgartirish — Direktor, Bosh administrator,
 * Xarid (ruxsatlar matritsasi 1.3 kelguncha rol bo'yicha).
 */
@RestController
@RequestMapping("/api/products")
@Tag(name = "products", description = "Mahsulotlar")
class ProductController {

    private static final String MANAGE = "hasAuthority('products.create')";
    private static final int MAX_PAGE_SIZE = 200;

    private final Products products;
    private final ProductExcel excel;
    private final ProductImport wizard;

    ProductController(Products products, ProductExcel excel, ProductImport wizard) {
        this.products = products;
        this.excel = excel;
        this.wizard = wizard;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('products.view')")
    @Operation(summary = "Mahsulotlar ro'yxati", description = "Qidiruv lotin/kirill farqsiz: nom, kod, shtrix-kod, IKPU, Farm ID, "
            + "ishlab chiqaruvchi. Yorliqlar soni va filtr variantlari (soni bilan) bilan.")
    ProductPage list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long manufacturerId,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) List<Long> manufacturerIds,
            @RequestParam(required = false) List<Long> categoryIds,
            @RequestParam(required = false) List<Long> countryIds,
            @RequestParam(required = false) List<Long> supplyEmployeeIds,
            @RequestParam(defaultValue = "ACTIVE") Status status,
            @RequestParam(defaultValue = "ALL") View view,
            @RequestParam(required = false) Boolean controlled,
            @RequestParam(required = false) Boolean marked,
            @Parameter(description = "Faqat MXIK (IKPU) kodi boʻsh mahsulotlar (O11)") @RequestParam(defaultValue = "false") boolean noIkpu,
            @Parameter(description = "Qoldiq va narx filiali") @RequestParam(required = false) Long branchId,
            @RequestParam(defaultValue = "false") boolean facets,
            @RequestParam(defaultValue = "NAME") SortField sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @Parameter(description = "0 dan boshlanadi") @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        Filter f = new Filter(q, List.of(), merge(manufacturerIds, manufacturerId), merge(categoryIds, categoryId), countryIds,
                supplyEmployeeIds, status, view, controlled, marked, branchId, sort, desc, Math.max(page, 0), safeSize, noIkpu);
        return products.search(f, facets);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/export")
    @PreAuthorize("hasAuthority('products.view')")
    @Operation(summary = "Excel'ga eksport (.xlsx)", description = "Jadvaldagi filtrlar bilan (yoki tanlanganlar — ids); ko'pi bilan 50 000 qator.")
    void export(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) List<Long> ids,
            @RequestParam(required = false) Long manufacturerId,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) List<Long> manufacturerIds,
            @RequestParam(required = false) List<Long> categoryIds,
            @RequestParam(required = false) List<Long> countryIds,
            @RequestParam(required = false) List<Long> supplyEmployeeIds,
            @RequestParam(defaultValue = "ACTIVE") Status status,
            @RequestParam(defaultValue = "ALL") View view,
            @RequestParam(required = false) Boolean controlled,
            @RequestParam(required = false) Boolean marked,
            @RequestParam(defaultValue = "false") boolean noIkpu,
            @RequestParam(required = false) Long branchId,
            @RequestParam(defaultValue = "NAME") SortField sort,
            @RequestParam(defaultValue = "false") boolean desc,
            HttpServletResponse response) throws IOException {
        xlsx(response, "mahsulotlar.xlsx");
        excel.export(new Filter(q, ids, merge(manufacturerIds, manufacturerId), merge(categoryIds, categoryId), countryIds, supplyEmployeeIds,
                status, view, controlled, marked, branchId, sort, desc, 0, 1, noIkpu), response.getOutputStream());
    }

    private static List<Long> merge(List<Long> many, Long one) {
        List<Long> out = new java.util.ArrayList<>(many == null ? List.of() : many);
        if (one != null && !out.contains(one)) {
            out.add(one);
        }
        return out;
    }

    @HeavyRequest
    @GetMapping("/import-template")
    @PreAuthorize("hasAuthority('products.create')")
    @Operation(summary = "Import shabloni (.xlsx)")
    void importTemplate(HttpServletResponse response) throws IOException {
        xlsx(response, "mahsulotlar-shablon.xlsx");
        excel.template(response.getOutputStream());
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(MANAGE)
    @Operation(summary = "Excel'dan import",
            description = "apply=false — faqat tekshiradi (hech narsa yozilmaydi); apply=true — xato bo'lmasa hammasini yozadi.")
    ProductExcel.ImportResult importFile(@RequestPart("file") MultipartFile file, @RequestParam(defaultValue = "false") boolean apply)
            throws IOException {
        // Kompaniyada bitta eski import (band — darhol 409); fayl tranzaksiyadan tashqarida oʻqiladi, bazaga faqat tayyor qatorlar
        return ProductExcel.exclusive(() -> {
            java.util.List<java.util.Map<String, String>> rows;
            try (var in = file.getInputStream()) {
                rows = ProductExcel.parse(in);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return excel.importRows(rows, apply);
        });
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/import/read", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(MANAGE)
    @Operation(summary = "Import ustasi: faylni o'qish",
            description = ".xlsx yoki .csv — varaqlar va katakchalar (matn). Hech narsa yozilmaydi; sarlavha qatori va ustunlar brauzerda tanlanadi.")
    ProductImport.ImportFile importRead(@RequestPart("file") MultipartFile file) throws IOException {
        try (var in = file.getInputStream()) {
            return wizard.read(file.getOriginalFilename(), file.getSize(), in);
        }
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping("/import/check")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Import ustasi: qatorlarni tekshirish yoki yaratish",
            description = "apply=false — har qator uchun holat va izohlar (hech narsa yozilmaydi); apply=true — OK va ogohlantirishli qatorlar "
                    + "bitta tranzaksiyada yaratiladi, xato qatorlar o'tkazib yuboriladi.")
    ProductImport.ImportCheckResult importCheck(@Valid @RequestBody ProductImport.ImportCheckRequest request,
            @RequestParam(defaultValue = "false") boolean apply) {
        // Yaratish — eski import bilan bitta bayroq (kompaniya boʻyicha): band — darhol 409, tranzaksiya va ulanish olinmaydi.
        // Tekshirish (apply=false) hech narsa yozmaydi va qulf olmaydi — bayroqni egallamaydi (importni bloklamasin); chastota va
        // bir vaqtdagi soni ogʻir soʻrovlar chegarasida (HeavyRequestLimit)
        return apply ? ProductExcel.exclusive(() -> wizard.check(request, true)) : wizard.check(request, false);
    }

    @GetMapping("/import/profile")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Import ustasi: saqlangan moslashtirish profili", description = "Profil bo'lmasa — 204.")
    org.springframework.http.ResponseEntity<ProductImport.ImportProfile> importProfile() {
        return wizard.profile(ProductImport.TYPE).map(org.springframework.http.ResponseEntity::ok)
                .orElseGet(() -> org.springframework.http.ResponseEntity.noContent().build());
    }

    @org.springframework.web.bind.annotation.PutMapping("/import/profile")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Import ustasi: moslashtirishni saqlash", description = "Keyingi safar avtomatik qo'llanadi.")
    ProductImport.ImportProfile saveImportProfile(@Valid @RequestBody ProductImport.ImportProfileRequest request) {
        return wizard.saveProfile(ProductImport.TYPE, request);
    }

    private static void xlsx(HttpServletResponse response, String filename) {
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
    }

    @GetMapping("/new-code")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Bo'sh kod taklifi (shakl: «Yangi kod yaratish»)")
    ProductModels.NewCode newCode() {
        return new ProductModels.NewCode(products.suggestCode());
    }

    @GetMapping("/location-warehouses")
    @PreAuthorize(MANAGE)
    @Operation(summary = "O13: «Hudud» uchun omborlar (yangi mahsulot shakli) — xodim doirasidagi faol omborlar")
    List<ProductModels.Location> locationWarehouses() {
        return products.locationWarehouses();
    }

    @GetMapping("/duplicates")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Shakl tekshiruvi: dublikatlar", description = "Shu nom + ishlab chiqaruvchi, kod egasi (eski kodlar ham), shtrix-kod egalari.")
    ProductModels.DuplicateCheck duplicates(
            @RequestParam(required = false) String name,
            @RequestParam(required = false) Long manufacturerId,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) List<String> barcodes,
            @RequestParam(required = false) Long excludeId) {
        return products.duplicates(name, manufacturerId, code, barcodes, excludeId);
    }

    @GetMapping("/possible-duplicates")
    @PreAuthorize("hasAnyRole('DIRECTOR', 'ADMIN')")
    @Operation(summary = "DP1.4: ehtimoliy dublikat mahsulotlar (faqat koʻrish)",
            description = "Bir xil ishlab chiqaruvchi, nomi bir xil yoki oʻxshash (≥ 0,6); qoldiq va oxirgi harakat bilan. 300 tagacha juft.")
    List<ProductModels.PossibleDuplicate> possibleDuplicates() {
        return products.possibleDuplicates();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('products.view', 'prices.view', 'stock.view')")
    @Operation(summary = "Mahsulot kartasi")
    ProductDetail get(@PathVariable long id) {
        return products.find(id).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @GetMapping("/{id}/history")
    @PreAuthorize("hasAuthority('products.view')")
    @Operation(summary = "Mahsulot tarixi (kartochka «Tarix»)", description = "Yaratish, tahrir, kod va holat o'zgarishlari — yangilari birinchi.")
    List<ProductModels.HistoryRow> history(@PathVariable long id) {
        products.find(id).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        return products.history(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(MANAGE)
    @Operation(summary = "Mahsulot qo'shish", description = "8 raqamli kod: berilsa — shu (band bo'lsa 409), aks holda avtomatik.")
    ProductDetail create(@Valid @RequestBody ProductRequest r) {
        return products.create(r);
    }

    @PutMapping("/{id}")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Mahsulotni tahrirlash")
    ProductDetail update(@PathVariable long id, @Valid @RequestBody ProductRequest r) {
        return products.update(id, r);
    }

    @GetMapping("/{id}/flags-check")
    @PreAuthorize("hasAuthority('products.flagsOverride')")
    @Operation(summary = "Belgilarni oʻzgartirishdan oldin tekshiruv", description = "V1T-3: qoldiq va markirovka…hujjatlashtirish bosqichidagi buyurtmalar.")
    ProductModels.FlagsCheck flagsCheck(@PathVariable long id) {
        return products.flagsCheck(id);
    }

    @PutMapping("/{id}/flags")
    @PreAuthorize("hasAuthority('products.flagsOverride')")
    @Operation(summary = "Markirovka/nazorat belgisini oʻzgartirish", description = "V1T-3: harakatdan keyin ham; faqat shu ikki belgi; "
            + "markirovka…hujjatlashtirishdagi buyurtma boʻlsa — rad; sabab majburiy, audit.")
    ProductDetail overrideFlags(@PathVariable long id, @Valid @RequestBody ProductModels.FlagsRequest r) {
        return products.overrideFlags(id, r.marked(), r.controlled(), r.reason());
    }

    @PutMapping("/{id}/code")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Kodni o'zgartirish", description = "Tarixga yoziladi; eski kod boshqa mahsulotga berilmaydi.")
    ProductDetail changeCode(@PathVariable long id, @Valid @RequestBody ChangeCodeRequest r) {
        return products.changeCode(id, r.code(), r.reason());
    }

    @PostMapping("/{id}/deactivate")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Nofaol qilish")
    ProductDetail deactivate(@PathVariable long id, @Valid @RequestBody DeactivateRequest r) {
        return products.setActive(id, false, r.reason());
    }

    @PostMapping("/{id}/activate")
    @PreAuthorize(MANAGE)
    @Operation(summary = "Faollashtirish")
    ProductDetail activate(@PathVariable long id) {
        return products.setActive(id, true, null);
    }
}
