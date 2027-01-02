package uz.yuzplus.reporting.kpi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** OK3, OK5, OK6: savdo rejalari, operator KPI (oʻzi), Direktor — «Operatorlar KPI» va Excel. */
@RestController
@Tag(name = "kpi", description = "Operator savdo rejasi va KPI")
class OperatorKpiController {

    private static final String MONEY = "^\\d{1,16}([.,]\\d{1,2})?$";
    private static final String PCT = "^\\d{1,3}([.,]\\d{1,2})?$";

    @Schema(name = "SalesPlanRequest")
    record PlanBody(
            @NotNull(message = "{validation.required}") Long operatorId,
            @NotNull(message = "{validation.required}") OperatorKpi.PeriodKind periodKind,
            @NotNull(message = "{validation.required}") LocalDate dateFrom,
            @NotNull(message = "{validation.required}") LocalDate dateTo,
            @Schema(description = "Reja summasi, QQS bilan") @NotBlank(message = "{validation.required}") @Pattern(regexp = MONEY, message = "{validation.money}") String planAmount,
            @Schema(description = "KPI foizi (standart sozlamadan, 7,5)") @NotBlank(message = "{validation.required}") @Pattern(regexp = PCT, message = "{salesPlan.badPct}") String kpiPct,
            @Schema(description = "Rejadan oshgan qism foizi — majburiy, standarti yoʻq") @NotBlank(message = "{validation.required}") @Pattern(regexp = PCT, message = "{salesPlan.badPct}") String overPct,
            @Schema(nullable = true) @Size(max = 300) String note) {

        OperatorKpi.PlanRequest request() {
            return new OperatorKpi.PlanRequest(operatorId, periodKind, dateFrom, dateTo, planAmount, kpiPct, overPct, note);
        }
    }

    @Schema(name = "SalesPlanRemoveRequest")
    record ReasonBody(@NotBlank(message = "{validation.required}") @Size(max = 300) String reason) {}

    private final OperatorKpi kpi;
    private final CurrentActor currentActor;

    OperatorKpiController(OperatorKpi kpi, CurrentActor currentActor) {
        this.kpi = kpi;
        this.currentActor = currentActor;
    }

    private Actor actor() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }

    @GetMapping("/api/sales-plans")
    @PreAuthorize("hasAnyAuthority('kpi.view', 'kpi.plan')")
    @Operation(summary = "Savdo rejalari", description = "Faollari; operator va davr boʻyicha filtr.")
    List<OperatorKpi.Plan> plans(@RequestParam(required = false) Long operatorId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return kpi.plans(actor(), operatorId, from, to);
    }

    @PostMapping("/api/sales-plans")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('kpi.plan')")
    @Operation(summary = "Savdo rejasi qoʻshish", description = "Bir operatorda kesishgan faol rejalar boʻlmaydi.")
    OperatorKpi.Plan create(@Valid @RequestBody PlanBody b) {
        return kpi.createPlan(actor(), b.request());
    }

    @PutMapping("/api/sales-plans/{id}")
    @PreAuthorize("hasAuthority('kpi.plan')")
    @Operation(summary = "Savdo rejasini tahrirlash", description = "Davr boshlangach — faqat Direktor (audit).")
    OperatorKpi.Plan update(@PathVariable long id, @Valid @RequestBody PlanBody b) {
        return kpi.updatePlan(actor(), id, b.request());
    }

    @PostMapping("/api/sales-plans/{id}/deactivate")
    @PreAuthorize("hasAuthority('kpi.plan')")
    @Operation(summary = "Savdo rejasini oʻchirish (faolsizlantirish)")
    OperatorKpi.Plan deactivate(@PathVariable long id, @Valid @RequestBody ReasonBody b) {
        return kpi.deactivatePlan(actor(), id, b.reason().strip());
    }

    @GetMapping("/api/kpi/me")
    @PreAuthorize("hasAuthority('orders.create')")
    @Operation(summary = "OK5: operator bosh sahifasi — joriy reja, savdo, qarz, KPI", description = "Reja boʻlmasa — joriy oy.")
    OperatorKpi.Kpi me() {
        return kpi.kpi(actor().employeeId(), null, null);
    }

    @GetMapping("/api/kpi/operators")
    @PreAuthorize("hasAuthority('kpi.view')")
    @Operation(summary = "OK6: Operatorlar KPI (Direktor)", description = "Davr — standart joriy oy.")
    OperatorKpi.OperatorsView operators(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return kpi.operators(actor(), from, to);
    }

    @GetMapping("/api/kpi/operators/{id}")
    @PreAuthorize("hasAuthority('kpi.view')")
    @Operation(summary = "Bitta operator KPI kartasi (Direktor)")
    OperatorKpi.Kpi operator(@PathVariable long id, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (!kpi.operatorInScope(actor(), id)) {
            throw YuzplusException.notFound("error.notFound");
        }
        return kpi.kpi(id, from, to);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/api/kpi/operators/export")
    @PreAuthorize("hasAuthority('kpi.view')")
    @Operation(summary = "Operatorlar KPI .xlsx")
    void export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, HttpServletResponse response)
            throws IOException {
        OperatorKpi.OperatorsView v = kpi.operators(actor(), from, to);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"operatorlar-kpi-" + v.from() + "-" + v.to() + ".xlsx\"");
        DateTimeFormatter d = DateTimeFormatter.ofPattern("dd.MM.yyyy");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Sheet sheet = wb.createSheet("Operatorlar KPI");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            sheet.createRow(0).createCell(0).setCellValue("Operatorlar KPI: " + v.from().format(d) + " – " + v.to().format(d));
            List<String> titles = List.of("Operator", "Zonalar", "Reja", "Savdo (QQS bilan)", "Bajarildi, %", "Tushum", "Qarz", "KPI");
            Row h = sheet.createRow(2);
            for (int i = 0; i < titles.size(); i++) {
                Cell c = h.createCell(i);
                c.setCellValue(titles.get(i));
                c.setCellStyle(bold);
            }
            int n = 3;
            for (OperatorKpi.OperatorRow r : v.rows()) {
                Row row = sheet.createRow(n++);
                row.createCell(0).setCellValue(r.operator());
                row.createCell(1).setCellValue(String.join(", ", r.zones()));
                if (r.plan() != null) {
                    row.createCell(2).setCellValue(Money.ofStored(r.plan()).format());
                }
                row.createCell(3).setCellValue(Money.ofStored(r.sales()).format());
                row.createCell(4).setCellValue(r.percent());
                row.createCell(5).setCellValue(Money.ofStored(r.cash()).format());
                row.createCell(6).setCellValue(Money.ofStored(r.debt()).format());
                row.createCell(7).setCellValue(Money.ofStored(r.kpi()).format());
                ExcelCells.protect(row);
            }
            Row total = sheet.createRow(n);
            total.createCell(0).setCellValue("Jami");
            total.getCell(0).setCellStyle(bold);
            total.createCell(3).setCellValue(Money.ofStored(v.totalSales()).format());
            total.createCell(5).setCellValue(Money.ofStored(v.totalCash()).format());
            total.createCell(7).setCellValue(Money.ofStored(v.totalKpi()).format());
            int[] widths = {32, 36, 18, 20, 14, 18, 18, 18};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            wb.write(response.getOutputStream());
        }
    }
}
