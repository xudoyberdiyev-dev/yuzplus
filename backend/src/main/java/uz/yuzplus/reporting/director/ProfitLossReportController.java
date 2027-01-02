package uz.yuzplus.reporting.director;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.function.Function;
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
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** DH1 · Foyda va zarar: reports.all / reports.view (filial doirasida) + prices.cost (tannarxsiz bu hisobot ma'nosiz). .xlsx eksport. */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class ProfitLossReportController {

    private static final String ALLOWED = "hasAnyAuthority('reports.all', 'reports.view') and hasAuthority('prices.cost')";

    private final ProfitLossReport report;
    private final CurrentActor currentActor;

    ProfitLossReportController(ProfitLossReport report, CurrentActor currentActor) {
        this.report = report;
        this.currentActor = currentActor;
    }

    private ProfitLossReport.ProfitLossView build(Long branchId, Integer months) {
        return report.report(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), branchId, months);
    }

    @GetMapping("/api/reports/director/profit-loss")
    @PreAuthorize(ALLOWED)
    @Operation(summary = "Foyda va zarar (DH1): oylar kesimida savdo QQSsiz − qaytarish − tannarx = yalpi foyda; − xarajat guruhlari = sof foyda; "
            + "joriy oy oxiri taxmini (oraliq bilan) va 2–3 ta avtomatik izoh")
    ProfitLossReport.ProfitLossView profitLoss(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer months) {
        return build(branchId, months);
    }

    private record Line(String title, Function<ProfitLossReport.PnlMonth, String> month, Function<ProfitLossReport.PnlForecast, String> forecast) {}

    private static final List<Line> LINES = List.of(
            new Line("Sotdik (QQSsiz)", ProfitLossReport.PnlMonth::sales, f -> f.sales().mid()),
            new Line("Qaytib keldi", ProfitLossReport.PnlMonth::returns, f -> f.returns().mid()),
            new Line("Dorilarning oʻz narxi", ProfitLossReport.PnlMonth::cost, f -> f.cost().mid()),
            new Line("Savdodan qoldi (yalpi foyda)", ProfitLossReport.PnlMonth::gross, f -> f.gross().mid()),
            new Line("Xodimlar maoshi va KPI", ProfitLossReport.PnlMonth::salary, f -> f.salary().mid()),
            new Line("Yetkazib berish", ProfitLossReport.PnlMonth::delivery, f -> f.delivery().mid()),
            new Line("Ijara va kommunal", ProfitLossReport.PnlMonth::rent, f -> f.rent().mid()),
            new Line("Boshqa xarajatlar", ProfitLossReport.PnlMonth::other, f -> f.other().mid()),
            new Line("Qoʻlimizda qoldi (sof foyda)", ProfitLossReport.PnlMonth::net, f -> f.net().mid()));

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/api/reports/director/profit-loss/export")
    @PreAuthorize(ALLOWED)
    @Operation(summary = "Foyda va zarar .xlsx")
    void profitLossExport(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer months,
            HttpServletResponse response) throws IOException {
        ProfitLossReport.ProfitLossView r = build(branchId, months);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"foyda-zarar-" + r.today() + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(100)) {
            Sheet sheet = wb.createSheet("Foyda va zarar");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle right = wb.createCellStyle();
            right.setAlignment(HorizontalAlignment.RIGHT);
            CellStyle boldRight = wb.createCellStyle();
            boldRight.setFont(font);
            boldRight.setAlignment(HorizontalAlignment.RIGHT);
            sheet.createRow(0).createCell(0).setCellValue("Foyda va zarar (soʻm, QQSsiz)" + (r.branchId() == null ? " · Barcha filiallar" : ""));
            Row h = sheet.createRow(2);
            Cell first = h.createCell(0);
            first.setCellValue("Koʻrsatkich");
            first.setCellStyle(bold);
            int col = 1;
            for (ProfitLossReport.PnlMonth m : r.months()) {
                Cell c = h.createCell(col++);
                c.setCellValue(m.month() + (m.partial() ? " (hozirgacha)" : ""));
                c.setCellStyle(boldRight);
            }
            Cell fc = h.createCell(col);
            fc.setCellValue("Oy oxiri (taxminan)");
            fc.setCellStyle(boldRight);
            int n = 3;
            for (Line line : LINES) {
                boolean total = line.title().startsWith("Savdodan") || line.title().startsWith("Qoʻlimizda");
                Row x = sheet.createRow(n++);
                Cell name = x.createCell(0);
                name.setCellValue(line.title());
                if (total) {
                    name.setCellStyle(bold);
                }
                int c = 1;
                for (ProfitLossReport.PnlMonth m : r.months()) {
                    money(x.createCell(c++), line.month().apply(m), total ? boldRight : right);
                }
                money(x.createCell(c), line.forecast().apply(r.forecast()), total ? boldRight : right);
                ExcelCells.protect(x);
            }
            // CH2: maʼlumot qatorlari — sof foydaga qoʻshilmaydi
            List<Line> info = List.of(new Line("Maʼlumot: olingan chegirmalar (bonus balansga)", ProfitLossReport.PnlMonth::bonusReceived, f -> null),
                    new Line("Maʼlumot: bonus tovar sotuvidan foyda (yalpi foyda ichida)", ProfitLossReport.PnlMonth::bonusGoodsProfit, f -> null));
            for (Line line : info) {
                Row x = sheet.createRow(n++);
                x.createCell(0).setCellValue(line.title());
                int c = 1;
                for (ProfitLossReport.PnlMonth m : r.months()) {
                    money(x.createCell(c++), line.month().apply(m), right);
                }
                ExcelCells.protect(x);
            }
            sheet.createRow(n + 1).createCell(0).setCellValue("Sof foyda oy oxirida: " + Money.ofStored(r.forecast().net().low()).format() + " – "
                    + Money.ofStored(r.forecast().net().high()).format() + " oraligʻida (±" + r.forecast().spreadPct() + " %)");
            sheet.setColumnWidth(0, 34 * 256);
            for (int i = 1; i <= r.months().size() + 1; i++) {
                sheet.setColumnWidth(i, 20 * 256);
            }
            sheet.createFreezePane(1, 3);
            wb.write(response.getOutputStream());
        }
    }

    /** Pul matn sifatida (1.250.000,00): float/double ishlatilmaydi (CLAUDE.md). */
    private static void money(Cell c, String v, CellStyle style) {
        c.setCellValue(Money.ofStored(v).format());
        c.setCellStyle(style);
    }
}
