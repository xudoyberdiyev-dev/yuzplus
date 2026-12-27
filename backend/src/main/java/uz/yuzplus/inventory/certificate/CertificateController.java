package uz.yuzplus.inventory.certificate;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateBatchCard;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateBatchOption;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateCreated;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateOptions;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificatePage;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateProduct;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateTab;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/** SERT — «Sertifikatlar»: faqat farmatsevtika moduli va «Yangi imkoniyatlar» yoqilganda. Koʻrish stock.view, yuklash certificates.manage. */
@RestController
@RequestMapping("/api/certificates")
@Tag(name = "certificates", description = "Dori partiyalarining sertifikatlari")
class CertificateController {

    private final Certificates certificates;
    private final CurrentActor currentActor;
    private final Features features;

    CertificateController(Certificates certificates, CurrentActor currentActor, Features features) {
        this.certificates = certificates;
        this.currentActor = currentActor;
        this.features = features;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "Sertifikatlar roʻyxati", description = "SERT: filial omborlariga kirgan har partiya; sertifikatsizlar tepada. "
            + "counts — tablar soni (filtr va qidiruv bilan). Qoldiq filial doirasida, sertifikat hamma filialga.")
    CertificatePage certificateList(@RequestParam(defaultValue = "ALL") CertificateTab tab,
            @Parameter(description = "true — omborda bor; false — qoldigʻi 0 ham") @RequestParam(defaultValue = "true") boolean inStock,
            @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) List<Long> warehouseId,
            @Parameter(description = "0 — yetkazib beruvchisiz (boshlangʻich qoldiq)") @RequestParam(required = false) List<Long> supplierId,
            @Parameter(description = "Dori, partiya yoki sertifikat raqami") @RequestParam(required = false) String q,
            @Parameter(description = "«Muddati yaqin» chegarasi, kun (1…365)") @RequestParam(defaultValue = "30") int nearDays,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return certificates.list(actor(), new Certificates.ListFilter(tab, inStock, branchId, warehouseId, supplierId, q, nearDays, page, size));
    }

    @GetMapping("/options")
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "Filtr variantlari", description = "SERT: filial doirasidagi omborlar va yetkazib beruvchilar.")
    CertificateOptions certificateOptions(@RequestParam(required = false) Long branchId) {
        return certificates.options(actor(), branchId);
    }

    @GetMapping("/products")
    @PreAuthorize("hasAuthority('certificates.manage')")
    @Operation(summary = "Yuklash oynasi: partiyasi bor dorilar", description = "SERT: ≤ 30 ta.")
    List<CertificateProduct> certificateProducts(@RequestParam(required = false) String q) {
        return certificates.products(actor(), q);
    }

    @GetMapping("/products/{productId}/batches")
    @PreAuthorize("hasAuthority('certificates.manage')")
    @Operation(summary = "Yuklash oynasi: dori partiyalari", description = "SERT: qoldigʻi borlar birinchi, ≤ 200.")
    List<CertificateBatchOption> certificateProductBatches(@PathVariable long productId) {
        return certificates.productBatches(actor(), productId);
    }

    @GetMapping("/batches/{batchId}")
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "Partiya sertifikati va tarixi")
    CertificateBatchCard certificateBatchCard(@PathVariable long batchId) {
        return certificates.card(actor(), batchId);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('certificates.manage')")
    @Operation(summary = "Sertifikat yuklash yoki almashtirish", description = "SERT: PDF/JPG/PNG (mazmuni boʻyicha), ≤ 10 MB; 1…50 partiya. "
            + "Partiyaning oldingi sertifikati tarixga oʻtadi. Bonus («-B») partiya oʻrniga asl partiyaga yoziladi.")
    CertificateCreated certificateUpload(@RequestParam(required = false) Long productId,
            @RequestParam(required = false) List<Long> batchId,
            @RequestParam(required = false) String number,
            @RequestParam(required = false) String issuer,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate issuedOn,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate validUntil,
            @RequestParam(value = "file", required = false) MultipartFile file) throws IOException {
        Actor actor = actor();
        if (file == null || file.isEmpty()) {
            throw YuzplusException.badRequest("certificate.fileRequired");
        }
        if (file.getSize() > Certificates.MAX_BYTES) {
            throw YuzplusException.badRequest("certificate.fileTooLarge");
        }
        return new CertificateCreated(certificates.upload(actor, new Certificates.Upload(productId, batchId, number, issuer, issuedOn, validUntil,
                file.getOriginalFilename(), file.getBytes())));
    }

    @GetMapping("/{id}/file")
    @PreAuthorize("hasAuthority('stock.view')")
    @Operation(summary = "Sertifikat faylini koʻrish yoki yuklab olish", description = "SERT: hamma filialga; download=true — yuklab olish.")
    ResponseEntity<byte[]> certificateFile(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download) {
        actor();
        Certificates.CertificateFile f = certificates.file(id);
        ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(f.fileName(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("Content-Security-Policy", "sandbox; default-src 'none'; img-src 'self'; style-src 'unsafe-inline'")
                .body(f.data());
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        features.require(CompanyModule.PHARMA);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
