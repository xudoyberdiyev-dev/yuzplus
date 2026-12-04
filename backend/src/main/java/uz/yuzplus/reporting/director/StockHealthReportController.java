package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.CurrentActor;

/** DH4 · Ombor salomatligi: reports.all / reports.view (filial doirasida) + prices.cost (qiymat tannarxda). «Aksiya ro'yxati» — .xlsx. */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class StockHealthReportController {

    private static final String ALLOWED = "hasAnyAuthority('reports.all', 'reports.view') and hasAuthority('prices.cost')";

    private static final Map<StockMath.Advice, String> ADVICE = Map.of(
            StockMath.Advice.RETURN_SUPPLIER, "Taʼminotchiga qaytarish",
            StockMath.Advice.TRANSFER, "Boshqa filialga koʻchirish",
            StockMath.Advice.PROMO, "Aksiya (chegirma)");

    private final StockHealthReport report;
    private final CurrentActor currentActor;

    StockHealthReportController(StockHealthReport report, CurrentActor currentActor) {
        this.report = report;
        this.currentActor = currentActor;
    }

    private StockHealthReport.StockHealthView build(Long branchId, Integer limit) {
        return report.report(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), branchId, limit);
    }

    @GetMapping("/api/reports/director/stock-health")
    @PreAuthorize(ALLOWED)
    @Operation(summary = "Ombor salomatligi (DH4): ombor qiymati tannarxda, aylanish, sotilish tezligi guruhlari (90 kunlik sotuv), oʻlik tovar, "
            + "muddatigacha sotilib ulgurmaydigan partiyalar (FEFO) va tavsiya")
    StockHealthReport.StockHealthView stockHealth(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer limit) {
        return build(branchId, limit);
    }

    @GetMapping("/api/reports/director/stock-health/export")
    @PreAuthorize(ALLOWED)
    @Operation(summary = "Aksiya roʻyxati .xlsx: muddatigacha sotilib ulgurmaydigan partiyalar")
    void stockHealthExport(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer limit,
            HttpServletResponse response) throws IOException {
        StockHealthReport.StockHealthView r = build(branchId, limit == null ? 1000 : limit);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"aksiya-royxati-" + r.today() + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(100)) {
            Sheet sheet = wb.createSheet("Aksiya roʻyxati");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle right = wb.createCellStyle();
            right.setAlignment(HorizontalAlignment.RIGHT);
            sheet.createRow(0).createCell(0).setCellValue("Aksiya roʻyxati — " + r.today() + (r.branchId() == null ? " · Barcha filiallar" : ""));
            String[] head = {"Mahsulot", "Partiya", "Muddat", "Qolgan kun", "Qoldiq", "Kunlik sotuv", "Sotilib ulguradi", "Xavfdagi summa", "Tavsiya"};
            Row h = sheet.createRow(2);
            for (int i = 0; i < head.length; i++) {
                Cell c = h.createCell(i);
                c.setCellValue(head[i]);
                c.setCellStyle(bold);
            }
            int n = 3;
            for (StockHealthReport.RiskBatch b : r.risks()) {
                Row x = sheet.createRow(n++);
                x.createCell(0).setCellValue(b.product());
                x.createCell(1).setCellValue(b.batch());
                x.createCell(2).setCellValue(b.expiry() == null ? "" : b.expiry().toString());
                x.createCell(3).setCellValue(b.daysLeft());
                x.createCell(4).setCellValue(b.qty());
                x.createCell(5).setCellValue(b.daily().replace('.', ','));
                x.createCell(6).setCellValue(b.sellable() + " (" + b.sellablePct() + "%)");
                Cell m = x.createCell(7);
                m.setCellValue(Money.of(b.atRisk()).format());
                m.setCellStyle(right);
                x.createCell(8).setCellValue(ADVICE.get(b.advice()));
            }
            int[] widths = {40, 16, 12, 10, 10, 12, 16, 18, 26};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(1, 3);
            wb.write(response.getOutputStream());
        }
    }
}
