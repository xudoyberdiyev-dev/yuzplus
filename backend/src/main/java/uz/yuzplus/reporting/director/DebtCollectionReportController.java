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
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** DH2 · Qarz va undirish: reports.all / reports.view (filial doirasida) + cdebt.view (mijozlar qarzini ko'rish). «Eslatma ro'yxati» — .xlsx. */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class DebtCollectionReportController {

    private static final String ALLOWED = "hasAnyAuthority('reports.all', 'reports.view') and hasAuthority('cdebt.view')";

    private static final Map<DebtMath.Level, String> LEVELS = Map.of(DebtMath.Level.HIGH, "Yuqori", DebtMath.Level.MEDIUM, "Oʻrta",
            DebtMath.Level.LOW, "Past");

    private static final Map<DebtMath.Advice, String> ADVICE = Map.of(
            DebtMath.Advice.STOP_AND_RECONCILE, "Yangi buyurtmani toʻxtatish, akt sverka qilish",
            DebtMath.Advice.OVER_LIMIT, "Qarz chegarasidan oshgan — yangi buyurtma faqat toʻlovdan keyin",
            DebtMath.Advice.CALL, "Operator qoʻngʻiroq qilsin",
            DebtMath.Advice.WATCH, "Kuzatib borish",
            DebtMath.Advice.RAISE_LIMIT, "Qarz chegarasini oshirsa boʻladi");

    private final DebtCollectionReport report;
    private final CurrentActor currentActor;

    DebtCollectionReportController(DebtCollectionReport report, CurrentActor currentActor) {
        this.report = report;
        this.currentActor = currentActor;
    }

    private DebtCollectionReport.DebtCollectionView build(Long branchId, Integer limit) {
        return report.report(currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")), branchId, limit);
    }

    @GetMapping("/api/reports/director/debt-collection")
    @PreAuthorize(ALLOWED)
    @Operation(summary = "Qarz va undirish (DH2): jami/muddati o'tgan qarz, DSO, 30 kunda kutilayotgan tushum, muddat guruhlari, xavfli mijozlar "
            + "(xavf balli, tavsiya) va qarz manbai — operator qarzga bergan / haydovchi naqd olmay topshirgan")
    DebtCollectionReport.DebtCollectionView debtCollection(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) Integer limit) {
        return build(branchId, limit);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/api/reports/director/debt-collection/export")
    @PreAuthorize(ALLOWED)
    @Operation(summary = "Eslatma ro'yxati .xlsx: xavfli mijozlar (telefon, qarz, muddati o'tgani, xavf, nima qilish kerak)")
    void debtCollectionExport(@RequestParam(required = false) Long branchId, @RequestParam(required = false) Integer limit,
            HttpServletResponse response) throws IOException {
        DebtCollectionReport.DebtCollectionView r = build(branchId, limit == null ? 500 : limit);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"eslatma-royxati-" + r.today() + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(100)) {
            Sheet sheet = wb.createSheet("Eslatma roʻyxati");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle right = wb.createCellStyle();
            right.setAlignment(HorizontalAlignment.RIGHT);
            sheet.createRow(0).createCell(0).setCellValue("Eslatma roʻyxati — " + r.today() + (r.branchId() == null ? " · Barcha filiallar" : ""));
            String[] head = {"Mijoz", "Telefon", "Jami qarzi", "Muddati oʻtgani", "Necha kun kechikkan", "Xavf", "Xavf balli", "Nima qilish kerak",
                "Operatorlar qarzga bergan", "Haydovchilar pulni olmay qoldirgan"};
            Row h = sheet.createRow(2);
            for (int i = 0; i < head.length; i++) {
                Cell c = h.createCell(i);
                c.setCellValue(head[i]);
                c.setCellStyle(bold);
            }
            int n = 3;
            for (DebtCollectionReport.DebtCustomer c : r.rows()) {
                Row x = sheet.createRow(n++);
                x.createCell(0).setCellValue(c.name());
                x.createCell(1).setCellValue(c.phone() == null ? "" : c.phone());
                money(x.createCell(2), c.debt(), right);
                money(x.createCell(3), c.overdue(), right);
                x.createCell(4).setCellValue(c.maxOverdueDays());
                x.createCell(5).setCellValue(LEVELS.get(c.level()));
                x.createCell(6).setCellValue(c.score());
                x.createCell(7).setCellValue(ADVICE.get(c.advice()));
                money(x.createCell(8), c.sources().operatorTotal(), right);
                money(x.createCell(9), c.sources().driverTotal(), right);
                ExcelCells.protect(x);
            }
            int[] widths = {34, 18, 18, 18, 12, 10, 10, 44, 20, 20};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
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
