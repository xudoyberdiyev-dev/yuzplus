package uz.yuzplus.reporting.sales;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.HeavyRequest;

/** Savdo hisoboti (SPEC 8): reports.all / reports.view — filial doirasida; faqat reports.own — o'z buyurtmalari. .xlsx eksport. */
@RestController
@Tag(name = "reports", description = "Hisobotlar")
class SalesReportController {

    private final SalesReport report;
    private final CurrentActor currentActor;

    private final Texts texts;

    SalesReportController(SalesReport report, CurrentActor currentActor, Texts texts) {
        this.report = report;
        this.currentActor = currentActor;
        this.texts = texts;
    }

    private static boolean has(Authentication auth, String key) {
        return auth.getAuthorities().stream().anyMatch(a -> key.equals(a.getAuthority()));
    }

    private SalesReport.SalesReportView build(Long branchId, LocalDate from, LocalDate to, SalesReport.GroupBy groupBy,
            SalesReport.GroupBy groupBy2, SalesReport.PaymentType paymentType, Long regionId, Long managerId, Boolean noManager,
            Authentication auth) {
        Actor actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        boolean full = has(auth, "reports.all") || has(auth, "reports.view");
        return report.report(actor, branchId, from, to, groupBy, groupBy2, paymentType, regionId, managerId, Boolean.TRUE.equals(noManager), full,
                has(auth, "prices.cost"));
    }

    @GetMapping("/api/reports/sales")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view', 'reports.own')")
    @Operation(summary = "Savdo hisoboti: sof savdo (sotuv − qaytarish), mijoz / operator / filial / kun / hudud / to'lov turi bo'yicha, ixtiyoriy Guruh 2 (groupBy2 — ichki qatorlar); QQS alohida; tannarx va yalpi foyda — prices.cost")
    SalesReport.SalesReportView salesReport(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) SalesReport.GroupBy groupBy, @RequestParam(required = false) SalesReport.GroupBy groupBy2,
            @RequestParam(required = false) SalesReport.PaymentType paymentType,
            @RequestParam(required = false) Long regionId,
            @Parameter(description = "V2-M2: buyurtmaga yozilgan masʼul menejer (xodim id); «Yangi imkoniyatlar» oʻchiq boʻlsa eʼtiborsiz")
            @RequestParam(required = false) Long managerId,
            @Parameter(description = "V2-M2: faqat masʼuli yoʻq buyurtmalar; «Yangi imkoniyatlar» oʻchiq boʻlsa eʼtiborsiz")
            @RequestParam(required = false) Boolean noManager, Authentication auth) {
        return build(branchId, from, to, groupBy, groupBy2, paymentType, regionId, managerId, noManager, auth);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/api/reports/sales/export")
    @PreAuthorize("hasAnyAuthority('reports.all', 'reports.view', 'reports.own')")
    @Operation(summary = "Savdo hisoboti .xlsx")
    void salesReportExport(@RequestParam(required = false) Long branchId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) SalesReport.GroupBy groupBy, @RequestParam(required = false) SalesReport.GroupBy groupBy2,
            @RequestParam(required = false) SalesReport.PaymentType paymentType,
            @RequestParam(required = false) Long regionId, @RequestParam(required = false) Long managerId,
            @RequestParam(required = false) Boolean noManager, Authentication auth, HttpServletResponse response)
            throws IOException {
        SalesReport.SalesReportView r = build(branchId, from, to, groupBy, groupBy2, paymentType, regionId, managerId, noManager, auth);
        java.util.Locale locale = Texts.requestLocale();
        String managerLabel = texts.getIn(locale, "report.manager");
        String noManagerText = texts.getIn(locale, "report.noManager");
        // V2-M2: «Menejer» guruhida (1- yoki 2-daraja) masʼuli yoʻq qator — foydalanuvchi tilida «Masʼuli yoʻq»
        String emptyName = r.groupBy() == SalesReport.GroupBy.MANAGER ? noManagerText : "—";
        String emptyChild = r.groupBy2() == SalesReport.GroupBy.MANAGER ? noManagerText : "—";
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"savdo-hisoboti-" + r.from() + "-" + r.to() + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Sheet sheet = wb.createSheet("Savdo");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle right = wb.createCellStyle();
            right.setAlignment(HorizontalAlignment.RIGHT);
            CellStyle boldRight = wb.createCellStyle();
            boldRight.setFont(font);
            boldRight.setAlignment(HorizontalAlignment.RIGHT);

            String first = switch (r.groupBy()) {
                case CUSTOMER -> "Mijoz";
                case OPERATOR -> "Operator";
                case BRANCH -> "Filial";
                case DAY -> "Sana";
                case REGION -> "Hudud";
                case SALES_ZONE -> "Savdo zonasi";
                case PAYMENT_TYPE -> "Toʻlov turi";
                case WEEK -> "Hafta";
                case MONTH -> "Oy";
                case MANAGER -> managerLabel;
            };
            List<String> titles = new ArrayList<>(List.of(first, "Buyurtmalar", "Sotuv", "Chegirma", "Qaytarish", "Sof savdo (QQS bilan)", "QQS",
                    "Sof savdo (QQSsiz)"));
            if (r.costVisible()) {
                titles.addAll(List.of("Tannarx", "Yalpi foyda (QQSsiz)"));
            }
            Row period = sheet.createRow(0);
            period.createCell(0).setCellValue("Savdo hisoboti: " + format(r.from()) + " – " + format(r.to()) + (r.mineOnly() ? " · oʻz buyurtmalarim" : "")
                    + ReturnsReportController.managerCaption(r.managerId(), r.noManager(), r.managers(), managerLabel, noManagerText));
            Row h = sheet.createRow(2);
            for (int i = 0; i < titles.size(); i++) {
                Cell c = h.createCell(i);
                c.setCellValue(titles.get(i));
                c.setCellStyle(bold);
            }
            int n = 3;
            for (SalesReport.SalesRow row : r.rows()) {
                write(sheet.createRow(n++), row, "", r.costVisible(), null, right, emptyName);
                if (row.children() != null) {
                    for (SalesReport.SalesRow child : row.children()) {
                        write(sheet.createRow(n++), child, "    ", r.costVisible(), null, right, emptyChild);
                    }
                }
            }
            write(sheet.createRow(n), r.total(), "", r.costVisible(), bold, boldRight, "—");
            int[] widths = {40, 12, 18, 16, 18, 22, 16, 20, 18, 20};
            for (int i = 0; i < titles.size(); i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 3);
            wb.write(response.getOutputStream());
        }
    }

    private static String format(LocalDate d) {
        return "%02d.%02d.%d".formatted(d.getDayOfMonth(), d.getMonthValue(), d.getYear());
    }

    /** Pul matn sifatida (1.250.000,00): float/double ishlatilmaydi (CLAUDE.md). */
    private static void write(Row x, SalesReport.SalesRow r, String indent, boolean cost, CellStyle text, CellStyle money, String emptyName) {
        Cell name = x.createCell(0);
        name.setCellValue(indent + switch (r.name()) {
            case "" -> emptyName;
            case "CASH" -> "Naqd";
            case "TRANSFER" -> "Perechisleniye";
            case "ONLINE" -> "Online";
            default -> r.name();
        });
        if (text != null) {
            name.setCellStyle(text);
        }
        x.createCell(1).setCellValue(r.orders());
        List<String> values = new ArrayList<>(List.of(r.sales(), r.discount(), r.returns(), r.net(), r.vat(), r.netExVat()));
        if (cost) {
            values.add(r.cost());
            values.add(r.profit());
        }
        for (int i = 0; i < values.size(); i++) {
            Cell c = x.createCell(2 + i);
            c.setCellValue(Money.ofStored(values.get(i)).format());
            c.setCellStyle(money);
        }
        ExcelCells.protect(x);
    }
}
