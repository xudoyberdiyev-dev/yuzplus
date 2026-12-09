package uz.yuzplus.catalog.product;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** V5-1 (DP2): dublikat kartalarni birlashtirish — faqat products.merge (Direktor, Bosh admin). */
@RestController
@Tag(name = "products", description = "Mahsulotlar")
class ProductMergeController {

    public record MergeRequest(@NotNull Long mainId, @NotNull @Size(min = 1, max = 10) List<@NotNull Long> mergedIds) {}

    private final ProductMerge merge;

    ProductMergeController(ProductMerge merge) {
        this.merge = merge;
    }

    @GetMapping("/api/products/merge/preview")
    @PreAuthorize("hasAuthority('products.merge')")
    @Operation(summary = "Birlashtirish — oldindan koʻrish: kartalar, natija (qoldiq, oylik sotuv, kirim/sotuv qatorlari), ziddiyatlar")
    ProductMerge.MergePreview mergePreview(@RequestParam long mainId, @RequestParam List<Long> mergedIds) {
        return merge.preview(mainId, mergedIds);
    }

    @PostMapping("/api/products/merge")
    @PreAuthorize("hasAuthority('products.merge')")
    @Operation(summary = "Birlashtirish (bitta tranzaksiya): bogʻliq yozuvlar asosiy kartaga, qoʻshilgan karta arxivlanadi; audit")
    ProductMerge.MergeResult mergeProducts(@Valid @RequestBody MergeRequest r) {
        return merge.merge(r.mainId(), r.mergedIds());
    }
}
