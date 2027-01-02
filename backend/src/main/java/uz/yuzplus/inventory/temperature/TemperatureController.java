package uz.yuzplus.inventory.temperature;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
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
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.inventory.temperature.TemperatureLog.TempPoint;
import uz.yuzplus.inventory.temperature.TemperatureLog.TempPointRequest;
import uz.yuzplus.inventory.temperature.TemperatureLog.TempPointsView;
import uz.yuzplus.inventory.temperature.TemperatureLog.TempReading;
import uz.yuzplus.inventory.temperature.TemperatureLog.TempReadingRequest;
import uz.yuzplus.inventory.temperature.TemperatureLog.TempReadingsView;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.web.HeavyRequest;

/** TK-5 — Harorat jurnali (GDP). Ruxsatlar {@code temp.log} (oʻlchov va jurnal), {@code temp.manage} (nuqtalar); «Yangi imkoniyatlar» kaliti ortida. */
@RestController
@RequestMapping("/api/temperature")
@Tag(name = "temperature", description = "Harorat jurnali — sovutkich va xonalar")
class TemperatureController {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final TemperatureLog log;
    private final CurrentActor currentActor;
    private final Features features;

    TemperatureController(TemperatureLog log, CurrentActor currentActor, Features features) {
        this.log = log;
        this.currentActor = currentActor;
        this.features = features;
    }

    @GetMapping("/points")
    @PreAuthorize("hasAnyAuthority('temp.log', 'temp.manage')")
    @Operation(summary = "Nuqtalar va bugungi oʻlchovlar", description = "TK-5: ombor tanlanmasa — xodim filialining birinchi ombori. Har nuqta: "
            + "meʼyor, bugungi oʻlchovlar, ertalabki (12:00 gacha) va kunduzgi (12:00 dan keyin) oʻlchov bor-yoʻqligi, hozir kerakligi.")
    TempPointsView temperaturePoints(@RequestParam(required = false) Long warehouseId) {
        return log.points(actor(), warehouseId);
    }

    @PostMapping("/points")
    @PreAuthorize("hasAuthority('temp.manage')")
    @Operation(summary = "Nuqta qoʻshish", description = "TK-5: sovutkich yoki xona, meʼyor (°C, min < max); omborda nomi takrorlanmaydi.")
    TempPoint temperaturePointCreate(@Valid @RequestBody TempPointRequest request) {
        return log.create(actor(), request);
    }

    @PutMapping("/points/{id}")
    @PreAuthorize("hasAuthority('temp.manage')")
    @Operation(summary = "Nuqtani tahrirlash", description = "TK-5: nom, meʼyor, faol/nofaol. Oldingi oʻlchovlar oʻz meʼyori bilan qoladi.")
    TempPoint temperaturePointUpdate(@PathVariable long id, @Valid @RequestBody TempPointRequest request) {
        return log.update(actor(), id, request);
    }

    @PostMapping("/points/{id}/readings")
    @PreAuthorize("hasAuthority('temp.log')")
    @Operation(summary = "Oʻlchov yozish", description = "TK-5: harorat −40…+60 °C. Meʼyordan tashqarida sabab va chora majburiy — Direktor va "
            + "Ombor mudiriga xabar ketadi. Yozuv oʻzgartirilmaydi va oʻchirilmaydi.")
    TempReading temperatureReading(@PathVariable long id, @Valid @RequestBody TempReadingRequest request) {
        return log.record(actor(), id, request);
    }

    @GetMapping("/readings")
    @PreAuthorize("hasAuthority('temp.log')")
    @Operation(summary = "Harorat jurnali", description = "TK-5: ombor boʻyicha davrdagi oʻlchovlar (yangisi birinchi, ≤ 2000). Davr ≤ 366 kun; "
            + "boʻsh — oxirgi 30 kun.")
    TempReadingsView temperatureReadings(@RequestParam long warehouseId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return log.journal(actor(), warehouseId, from, to);
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/readings/export")
    @PreAuthorize("hasAuthority('temp.log')")
    @Operation(summary = "Harorat jurnali .xlsx", description = "TK-5: tekshiruv (GDP) uchun — sana, nuqta, harorat, meʼyor, holat, sabab, chora, xodim.")
    void temperatureReadingsExport(@RequestParam long warehouseId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, HttpServletResponse response)
            throws IOException {
        Actor actor = actor();
        TempReadingsView r = log.journal(actor, warehouseId, from, to);
        String warehouse = log.warehouseName(actor, warehouseId);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"harorat-jurnali-" + r.from() + "-" + r.to() + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Sheet sheet = wb.createSheet("Harorat jurnali");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            sheet.createRow(0).createCell(0).setCellValue("Harorat jurnali: " + warehouse + ", " + r.from().format(DAY) + " – " + r.to().format(DAY));
            List<String> titles = List.of("Sana va vaqt", "Nuqta", "Harorat, °C", "Meʼyor, °C", "Holat", "Sabab", "Chora", "Xodim");
            Row h = sheet.createRow(2);
            for (int i = 0; i < titles.size(); i++) {
                Cell c = h.createCell(i);
                c.setCellValue(titles.get(i));
                c.setCellStyle(bold);
            }
            int n = 3;
            // jurnal tartibida (eskisi birinchi) — tekshiruvchiga qulay
            for (int i = r.rows().size() - 1; i >= 0; i--) {
                TempReading x = r.rows().get(i);
                Row row = sheet.createRow(n++);
                row.createCell(0).setCellValue(x.measuredAt().format(AT));
                row.createCell(1).setCellValue(x.point());
                row.createCell(2).setCellValue(x.valueC().replace('.', ','));
                row.createCell(3).setCellValue(x.minC().replace('.', ',') + " … " + x.maxC().replace('.', ','));
                row.createCell(4).setCellValue(x.outOfRange() ? "Meʼyordan tashqari" : "Meʼyorda");
                row.createCell(5).setCellValue(x.reason() == null ? "" : x.reason());
                row.createCell(6).setCellValue(x.action() == null ? "" : x.action());
                row.createCell(7).setCellValue(x.by());
                ExcelCells.protect(row);
            }
            int[] widths = {18, 24, 12, 14, 18, 36, 36, 24};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 3);
            wb.write(response.getOutputStream());
        }
    }

    private Actor actor() {
        features.require(Feature.NEW_FEATURES);
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
    }
}
