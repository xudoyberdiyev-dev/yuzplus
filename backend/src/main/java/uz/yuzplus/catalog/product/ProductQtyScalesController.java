package uz.yuzplus.catalog.product;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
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
                    + "API dagi miqdorlar butun «kichik birlik»da: haqiqiy = miqdor / 10^aniqlik") Map<String, Integer> scales,
            @Schema(description = "KS5-5: shu mahsulotlar birligining qisqa nomi (yoʻq boʻlsa — nomi), "
                    + "hujjat jami miqdorini birlik boʻyicha guruhlash uchun («12 dona · 3,5 kg»)") Map<String, String> units) {}

    private final QtyScales qtyScales;
    private final JdbcClient jdbc;

    ProductQtyScalesController(QtyScales qtyScales, JdbcClient jdbc) {
        this.qtyScales = qtyScales;
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Kasr miqdorli mahsulotlar aniqligi", description = "Faqat aniqligi 0 dan katta mahsulotlar (odatda boʻsh).")
    QtyScalesResponse scales() {
        Map<String, Integer> out = new TreeMap<>();
        qtyScales.all().byProduct().forEach((id, scale) -> out.put(String.valueOf(id), scale));
        Map<String, String> units = new TreeMap<>();
        if (!out.isEmpty()) {
            jdbc.sql("SELECT p.id, COALESCE(NULLIF(btrim(u.short_name), ''), u.name) FROM product p "
                            + "JOIN unit u ON u.id = p.unit_id WHERE u.scale > 0")
                    .query((rs, n) -> Map.entry(String.valueOf(rs.getLong(1)), rs.getString(2)))
                    .list()
                    .forEach(e -> units.put(e.getKey(), e.getValue()));
        }
        return new QtyScalesResponse(out, units);
    }
}
