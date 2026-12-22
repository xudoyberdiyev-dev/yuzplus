package uz.yuzplus.catalog.product;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.money.QtyScales;

/** KS5-4: kasr miqdorli mahsulotlar aniqligi — ekranlar miqdorni «1,250» koʻrinishida koʻrsatadi va kiritadi. */
@RestController
@RequestMapping("/api/products/qty-scales")
@Tag(name = "products", description = "Mahsulotlar")
class ProductQtyScalesController {

    record QtyScalesResponse(
            @Schema(description = "Mahsulot ID → birlik aniqligi (1..3). Roʻyxatda yoʻq mahsulot — butun (0). "
                    + "API dagi miqdorlar butun «kichik birlik»da: haqiqiy = miqdor / 10^aniqlik") Map<String, Integer> scales) {}

    private final QtyScales qtyScales;

    ProductQtyScalesController(QtyScales qtyScales) {
        this.qtyScales = qtyScales;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Kasr miqdorli mahsulotlar aniqligi", description = "Faqat aniqligi 0 dan katta mahsulotlar (odatda boʻsh).")
    QtyScalesResponse scales() {
        Map<String, Integer> out = new TreeMap<>();
        qtyScales.all().byProduct().forEach((id, scale) -> out.put(String.valueOf(id), scale));
        return new QtyScalesResponse(out);
    }
}
