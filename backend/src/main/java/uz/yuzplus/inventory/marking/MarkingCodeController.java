package uz.yuzplus.inventory.marking;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.inventory.MarkingCodes;
import uz.yuzplus.inventory.marking.ReceiptMarkingCodes.MarkCodeAdded;
import uz.yuzplus.inventory.marking.ReceiptMarkingCodes.MarkCodeStockPage;
import uz.yuzplus.inventory.marking.ReceiptMarkingCodes.ReceiptMarkCodes;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.gs1.MarkCodeFile;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * MK1 — kirimdagi markirovka kodlari reyestri (ogohlantirish rejimi). Koʻrish — {@code receipt.view}, qoʻshish — kirimni qabul
 * qiladiganlar ({@code receipt.accept}: omborchi), «qoldiq ↔ kodlar» — {@code stock.view}. «Markirovka» moduli va «Yangi imkoniyatlar»
 * kaliti ortida. Qoldiqqa tegmaydi.
 */
@RestController
@RequestMapping("/api/marking")
@Tag(name = "marking-codes", description = "Kirimdagi markirovka kodlari reyestri")
class MarkingCodeController {

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final ReceiptMarkingCodes codes;
    private final MarkingCodeBalance balance;
    private final CountMarkingCodes countCodes;
    private final CurrentActor currentActor;
    private final Features features;
    private final Texts texts;
    private final Clock clock;

    MarkingCodeController(ReceiptMarkingCodes codes, MarkingCodeBalance balance, CountMarkingCodes countCodes, CurrentActor currentActor,
            Features features, Texts texts, Clock clock) {
        this.codes = codes;
        this.balance = balance;
        this.countCodes = countCodes;
        this.currentActor = currentActor;
        this.features = features;
        this.texts = texts;
        this.clock = clock;
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    record MarkCodeAddRequest(@NotBlank @Size(max = 300) String code) {}

    record MarkCodeRemoveRequest(@NotBlank(message = "{validation.required}") @Size(max = 500) String reason) {}

    record MarkCodeImportRow(
            @Schema(description = "Fayldagi qator raqami (1 dan)") int row,
            String code,
            boolean ok,
            String productName,
            String errorCode,
            @Schema(description = "Xato matni (soʻrov tilida)") String error) {}

    record MarkCodeImportResult(int total, int added, int rejected, List<MarkCodeImportRow> rows) {}

    @GetMapping("/receipts/{id}/codes")
    @PreAuthorize("hasAuthority('receipt.view')")
    @Operation(summary = "MK1: kirim hujjatining markirovka kodlari",
            description = "Mahsulot boʻyicha kirim miqdori ↔ kiritilgan kodlar soni (filtrsiz) va kodlar roʻyxati (oxirgisi birinchi, "
                    + "sahifalab). q — kod boʻyicha qidiruv (skanerlangan toʻliq kod, GTIN yoki seriya qismi), status — holat filtri; "
                    + "total — filtr boʻyicha soni. Filial doirasida.")
    ReceiptMarkCodes receiptMarkingCodes(@PathVariable long id, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size, @RequestParam(required = false) String q,
            @RequestParam(required = false) MarkingCodes.Status status) {
        return codes.view(actor(), id, Math.max(page, 0), Math.clamp(size, 1, 500), q, status);
    }

    @PostMapping("/receipts/{id}/codes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('receipt.accept')")
    @Operation(summary = "MK1: kirimga bitta kod (skaner)",
            description = "GS1 dona kodi; takror (kompaniya ichida), boshqa mahsulot, partiya mos emasligi yoki miqdordan oshishi — xato. "
                    + "Faqat qabul qilingan yoki oʻtkazilgan kirimga (qoralamaga va bekor qilinganiga — yoʻq). Qoldiqqa tegmaydi.")
    MarkCodeAdded receiptMarkingCodeAdd(@PathVariable long id, @Valid @RequestBody MarkCodeAddRequest r) {
        return codes.addOne(actor(), id, r.code());
    }

    @PostMapping("/receipts/{id}/codes/{codeId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('receipt.accept')")
    @Operation(summary = "MK1: kodni kirimdan olib tashlash (sabab bilan)",
            description = "Qabul qilingan yoki oʻtkazilgan kirim, faqat «Omborda» holatidagi kod (zaxirada yoki chiqib ketgani — yoʻq). "
                    + "Kod «Bekor qilingan» boʻladi (tarixda qoladi, jurnal va audit yoziladi) va qayta kiritilishi mumkin. Qoldiqqa tegmaydi.")
    void receiptMarkingCodeRemove(@PathVariable long id, @PathVariable long codeId, @Valid @RequestBody MarkCodeRemoveRequest r) {
        codes.remove(actor(), id, codeId, r.reason());
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping(path = "/receipts/{id}/codes/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('receipt.accept')")
    @Operation(summary = "MK1: taʼminotchining kodlar fayli (.xlsx / .csv)",
            description = "Ustun «kod» (yoki «Markirovka kodi», «KM», «DataMatrix»). Har kod alohida tekshiriladi: mos kelganlari saqlanadi, "
                    + "qolgani xato roʻyxatida qaytadi — butun fayl yiqilmaydi.")
    MarkCodeImportResult receiptMarkingCodeImport(@PathVariable long id, @RequestPart("file") MultipartFile file) throws IOException {
        Actor a = actor();
        // Fayl oʻqilishidan oldin: kirim mavjud, filiali ochiq va kod qoʻshiladigan holatda
        codes.requireWritable(a, id);
        List<MarkCodeFile.FileCode> list;
        try (var in = file.getInputStream()) {
            list = MarkCodeFile.read(file.getOriginalFilename(), in);
        }
        if (list.isEmpty()) {
            throw YuzplusException.badRequest("marking.import.empty");
        }
        List<ReceiptMarkingCodes.Outcome> out = codes.addFile(a, id, list);
        Locale locale = Texts.requestLocale();
        List<MarkCodeImportRow> rows = new ArrayList<>();
        for (ReceiptMarkingCodes.Outcome o : out) {
            rows.add(new MarkCodeImportRow(o.row(), o.code(), o.ok(), o.productName(), o.errorCode(),
                    o.ok() ? null : texts.getIn(locale, o.errorCode(), o.errorArgs())));
        }
        int ok = (int) out.stream().filter(ReceiptMarkingCodes.Outcome::ok).count();
        return new MarkCodeImportResult(out.size(), ok, out.size() - ok, rows);
    }

    @GetMapping("/code-stock")
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "MK1: mahsulot boʻyicha qoldiq ↔ omborda kodlar",
            description = "Faqat kodi kiritilgan mahsulotlar. codesInStock — «Omborda»/«Zaxirada»; codesMarked — markirovkadan oʻtgan, buyurtma "
                    + "hali sotilmagan yoki sotuvi bekor qilinib tovar omborga qabul qilingan (tovar qoldiqda). q — dori nomi yoki "
                    + "(kamida 6 belgi) markirovka kodi. withoutCodes = qoldiq − codesInStock − codesMarked («kodsiz qoldiq», manfiy emas). "
                    + "Filial filtri serverda: barcha filiallarga ruxsati yoʻq xodim — faqat oʻz filiali.")
    MarkCodeStockPage markingCodeStock(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return codes.stock(actor(), branchId, q, Math.max(page, 0), Math.clamp(size, 1, 200));
    }

    @GetMapping("/code-balance")
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "MK2: kodlar qoldigʻi — dori × filial × holat",
            description = "Reyestrdagi kodlar soni holatlar boʻyicha (Omborda, Zaxirada, markirovkada — sotilmagan, Mijozga chiqdi, Zaxira "
                    + "kodlarga chiqdi, Qaytdi), tizimdagi qoldiq va farq: withoutCodes — «kodsiz qoldiq» (qoldiq − Omborda − Zaxirada − "
                    + "sotilmagan buyurtmalardagi faol dona kodlari, reyestrda yoʻqlari ham; manfiy emas), excess — kodlar qoldiqdan koʻp. Kodi kiritilmagan, qoldigʻi bor «Markirovka majburiy» dorilar ham "
                    + "(butun qoldiq kodsiz). q — dori nomi. totals — filtr boʻyicha jami. Filial filtri serverda.")
    MarkingCodeBalance.CodeBalancePage markingCodeBalance(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return balance.page(actor(), branchId, q, Math.max(page, 0), Math.clamp(size, 1, 200));
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/code-balance/export")
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "MK2: kodlar qoldigʻi .xlsx", description = "Roʻyxat bilan bir xil filtr va filial doirasi; sarlavhalar "
            + "foydalanuvchi tilida, sonlar — raqamli katak, oxirida jami. ≤ 50 000 qator.")
    void markingCodeBalanceExport(@RequestParam(required = false) Long branchId, @RequestParam(required = false) String q,
            HttpServletResponse response) throws IOException {
        MarkingCodeBalance.CodeBalanceExport export = balance.exportRows(actor(), branchId, q);
        response.setContentType(XLSX);
        response.setHeader("Content-Disposition",
                "attachment; filename=\"kodlar-qoldigi-" + LocalDate.now(clock.withZone(ZoneId.of("Asia/Tashkent"))) + ".xlsx\"");
        balance.excel(export, Texts.requestLocale(), response.getOutputStream());
    }

    @GetMapping("/inventory-counts/{id}/codes")
    @PreAuthorize("hasAnyAuthority('inventory.view', 'inventory.create', 'inventory.count', 'inventory.approve')")
    @Operation(summary = "MK2: inventarizatsiya kod boʻyicha — solishtiruv",
            description = "Dori boʻyicha: kutilgan kodlar (inventarizatsiya qatorlaridagi dorilarning shu ombor kirimlaridan «Omborda»/"
                    + "«Zaxirada» kodlari), topildi, topilmadi, reyestrda yoʻq (UNKNOWN), boshqa filial/holat (FOREIGN); oxirgi skanerlangan "
                    + "va topilmagan kodlar (har biri ≤ 200). Koʻr sanoqda «Sanoq» holatida inventory.openCount boʻlmasa kutilgan/topilmagan "
                    + "(expected, missing, missingTotal) yuborilmaydi — faqat skanerlangan kodlar va natijasi. Qoldiq va sanoq miqdoriga "
                    + "tegmaydi. Filial doirasida.")
    CountMarkingCodes.CountCodes inventoryCountCodes(@PathVariable long id, Authentication auth) {
        boolean canSeeBook = auth.getAuthorities().stream().anyMatch(a -> "inventory.openCount".equals(a.getAuthority()));
        return countCodes.view(actor(), id, canSeeBook);
    }

    @PostMapping("/inventory-counts/{id}/codes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('inventory.count')")
    @Operation(summary = "MK2: inventarizatsiyada bitta kod (skaner)",
            description = "Faqat «Sanoq» holatida; GS1 dona kodi; shu inventarizatsiyada takror — 409. Natija: MATCH — shu filialda "
                    + "«Omborda»/«Zaxirada», FOREIGN — boshqa filial yoki chiqib ketgan, UNKNOWN — reyestrda yoʻq. Qoldiqqa tegmaydi.")
    CountMarkingCodes.CountCodeScanned inventoryCountCodeScan(@PathVariable long id, @Valid @RequestBody MarkCodeAddRequest r) {
        return countCodes.scan(actor(), id, r.code());
    }
}
