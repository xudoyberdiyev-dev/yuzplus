package uz.yuzplus.reporting.avgsales;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.money.QtyScales;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** T8-4 «Oʻrtacha sotuv» va buyurtma tavsiyasi: avgsales.view (Xarid, Direktor, Bosh admin, Filial rahbari — oʻz filiali). */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class AvgSalesController {

    private final AvgSales service;
    private final CurrentActor currentActor;
    private final QtyScales qtyScales;

    AvgSalesController(AvgSales service, CurrentActor currentActor, QtyScales qtyScales) {
        this.service = service;
        this.currentActor = currentActor;
        this.qtyScales = qtyScales;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    @GetMapping("/api/avg-sales")
    @PreAuthorize("hasAuthority('avgsales.view')")
    @Operation(summary = "Oʻrtacha sotuv roʻyxati (≤ 200 dori): kunlik/haftalik/oylik oʻrtacha, 12 hafta, omborda, yoʻlda, necha kunga "
            + "yetadi, buyurtma tavsiyasi")
    AvgSales.AvgSalesView avgSalesList(@RequestParam(required = false) Long branchId, @RequestParam(required = false) AvgSales.Period period,
            @RequestParam(required = false) Integer reserveDays, @RequestParam(required = false) List<Long> productIds,
            @RequestParam(required = false) List<Long> manufacturerIds, @RequestParam(required = false) Long supplierId,
            Authentication auth) {
        return service.list(actor(), branchId, period, reserveDays, productIds, manufacturerIds, supplierId, has(auth, "prices.cost"));
    }

    @GetMapping("/api/avg-sales/defaults")
    @PreAuthorize("hasAuthority('avgsales.view')")
    @io.swagger.v3.oas.annotations.Operation(summary = "Q12-5: standart davr, zaxira kunlari va yetkazish muddati (Sozlamalar → Ombor)")
    AvgSales.AvgDefaults defaults() {
        return service.defaults();
    }

    @GetMapping("/api/avg-sales/search")
    @PreAuthorize("hasAuthority('avgsales.view')")
    @Operation(summary = "T9-1 dori qidiruvi (≤ 20): nomi, shartnoma/klassifikator nomi, ishlab chiqaruvchi, kod, shtrix-kod; filial qoldigʻi")
    List<AvgSales.AvgSearchHit> avgSalesSearch(@RequestParam(required = false) Long branchId,
            @RequestParam @Size(max = 100) String q) {
        return service.search(actor(), branchId, q);
    }

    @GetMapping("/api/avg-sales/{productId}")
    @PreAuthorize("hasAuthority('avgsales.view')")
    @Operation(summary = "Dori batafsil: KPI, oʻtgan yil shu oy, haftalik grafik, eng koʻp oluvchi mijozlar, «Nega shuncha?», taxminiy summa "
            + "(prices.cost)")
    AvgSales.AvgSalesDetail avgSalesDetail(@PathVariable long productId, @RequestParam(required = false) Long branchId,
            @RequestParam(required = false) AvgSales.Period period, @RequestParam(required = false) Integer reserveDays,
            Authentication auth) {
        return service.detail(actor(), branchId, productId, period, reserveDays, has(auth, "prices.cost"));
    }

    public record AvgOrderLine(@NotNull Long productId, @Min(1) @Max(1_000_000) int qty) {}

    public record AvgOrderListRequest(@Schema(nullable = true) Long branchId,
            @NotNull @Size(min = 1, max = 500) List<@Valid AvgOrderLine> lines) {}

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @PostMapping("/api/avg-sales/order-list.xlsx")
    @PreAuthorize("hasAuthority('avgsales.view')")
    @Operation(summary = "Buyurtma roʻyxati .xlsx (taʼminotchiga): dori, ishlab chiqaruvchi, soni, quti")
    void avgSalesOrderList(@Valid @RequestBody AvgOrderListRequest req, HttpServletResponse response) throws IOException {
        Actor actor = actor();
        long b = service.resolveBranch(actor, req.branchId());
        List<Long> ids = req.lines().stream().map(AvgOrderLine::productId).distinct().toList();
        Map<Long, AvgSales.AvgSalesRow> rows = new HashMap<>();
        var today = service.today();
        for (AvgSales.AvgSalesRow r : service.rows(b, ids, today.minusDays(AvgSales.Period.M3.days), today.minusDays(1), today, 30)) {
            rows.put(r.productId(), r);
        }
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"buyurtma-royxati-" + today + ".xlsx\"");
        // KS5: kasr birlikda (kg, l) miqdor kichik birlikda keladi → Excel’da haqiqiy qiymat («1,5»), quti hisobi yoʻq
        QtyScales.Scales scales = qtyScales.of(ids);
        Map<Long, String> units = scales.byProduct().isEmpty() ? Map.of() : qtyScales.unitNames(scales.byProduct().keySet());
        record Line(AvgSales.AvgSalesRow row, int qty) {
        }
        List<Line> lines = new java.util.ArrayList<>();
        for (AvgOrderLine l : req.lines()) {
            AvgSales.AvgSalesRow r = rows.get(l.productId());
            if (r != null) {
                lines.add(new Line(r, l.qty()));
            }
        }
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            String[] head = scales.byProduct().isEmpty()
                    ? new String[] {"№", "Dori", "Ishlab chiqaruvchi", "Taʼminotchi", "Soni", "Quti", "Qutida"}
                    : new String[] {"№", "Dori", "Ishlab chiqaruvchi", "Taʼminotchi", "Soni", "Quti", "Qutida", "Birlik"};
            // V1Y-8: taʼminotchi boʻyicha alohida varaqlar (boʻsh roʻyxat — bitta boʻsh «Buyurtma» varagʻi)
            Map<String, List<Line>> sheets = OrderListSheets.group(lines, x -> x.row().supplier());
            if (sheets.isEmpty()) {
                sheets = Map.of("Buyurtma", List.of());
            }
            for (Map.Entry<String, List<Line>> e : sheets.entrySet()) {
                Sheet sheet = wb.createSheet(e.getKey());
                Row title = sheet.createRow(0);
                title.createCell(0).setCellValue("Buyurtma roʻyxati · " + e.getKey() + " · " + today);
                title.getCell(0).setCellStyle(bold);
                Row h = sheet.createRow(2);
                for (int i = 0; i < head.length; i++) {
                    Cell c = h.createCell(i);
                    c.setCellValue(head[i]);
                    c.setCellStyle(bold);
                }
                int n = 3;
                int no = 1;
                for (Line l : e.getValue()) {
                    AvgSales.AvgSalesRow r = l.row();
                    Row row = sheet.createRow(n++);
                    row.createCell(0).setCellValue(no++);
                    row.createCell(1).setCellValue(r.name());
                    row.createCell(2).setCellValue(r.manufacturer() == null ? "" : r.manufacturer());
                    row.createCell(3).setCellValue(r.supplier() == null ? "" : r.supplier());
                    int scale = scales.scale(r.productId());
                    if (scale > 0) {
                        row.createCell(4).setCellValue(java.math.BigDecimal.valueOf(l.qty(), scale).doubleValue());
                        row.createCell(7).setCellValue(units.getOrDefault(r.productId(), ""));
                    } else {
                        row.createCell(4).setCellValue(l.qty());
                    }
                    if (scale == 0 && r.boxQty() != null && r.boxQty() > 1) {
                        row.createCell(5).setCellValue((l.qty() + r.boxQty() - 1) / r.boxQty());
                        row.createCell(6).setCellValue(r.boxQty());
                    }
                    ExcelCells.protect(row);
                }
                sheet.setColumnWidth(1, 45 * 256);
                sheet.setColumnWidth(2, 25 * 256);
                sheet.setColumnWidth(3, 25 * 256);
            }
            wb.write(response.getOutputStream());
        }
    }
}
