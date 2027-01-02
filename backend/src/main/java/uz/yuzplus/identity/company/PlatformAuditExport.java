package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * SA6-2: audit jurnali Excel’ga — roʻyxatdagi filtrlar bilan bir xil. Qoidalar «Audit jurnali»: koʻradi va eksport qiladi — faqat
 * Egasi ({@code audit.view}); bir eksportda ≤ {@value #MAX_ROWS} yozuv (oshsa — aniq xato, fayl berilmaydi); har eksport (rad
 * etilgani ham) auditga yoziladi. Foydalanuvchi matni (login, kompaniya nomi, tafsilot) — formula sifatida oʻqilmaydi
 * ({@link ExcelText#dangerous} → «quotePrefixed» uslub).
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformAuditExport {

    static final int MAX_ROWS = 10_000;

    private static final ZoneId TZ = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(TZ);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss").withZone(TZ);
    private static final List<String> RESULTS = List.of("done", "denied", "failed");
    private static final List<String> COLUMNS = List.of("id", "time", "actor", "action", "company", "details", "result", "ip", "integrity");

    private final PlatformController audit;
    private final PlatformAdmins admins;
    private final Clock clock;
    private final Texts texts;

    PlatformAuditExport(PlatformController audit, PlatformAdmins admins, Clock clock, Texts texts) {
        this.audit = audit;
        this.admins = admins;
        this.clock = clock;
        this.texts = texts;
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/audit/export")
    @PreAuthorize("@platformAdmins.can('audit.view')")
    @Operation(summary = "SA6-2: audit jurnali .xlsx",
            description = "Roʻyxat filtrlari bilan (q, actions, results, accountId, companyId, from, to). ≤ 10 000 yozuv; oshsa — 400 "
                    + "«platform.auditExportTooMany». Eksport auditga yoziladi (platform.auditExport).")
    void export(@RequestParam(required = false) Long companyId,
            @RequestParam(required = false) Long accountId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String actions,
            @RequestParam(required = false) String results,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        PlatformController.AuditFilter f = new PlatformController.AuditFilter(null, companyId, accountId, blankToNull(q),
                blankToNull(actions), blankToNull(results), from, to);
        boolean billing = admins.can("billing.view");
        long total = audit.auditCount(f, billing);
        Map<String, Object> details = details(f, total);
        if (total > MAX_ROWS) {
            admins.audit(admins.currentAccountId(), "platform.auditExport", null, details, request.getRemoteAddr(),
                    PlatformAdmins.AuditResult.DENIED);
            throw YuzplusException.badRequest("platform.auditExportTooMany", grouped(MAX_ROWS), grouped(total));
        }
        List<PlatformController.PlatformAuditRow> rows = audit.auditRows(f, null, MAX_ROWS, billing);
        admins.audit(admins.currentAccountId(), "platform.auditExport", null, details, request.getRemoteAddr());
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition",
                "attachment; filename=\"audit-jurnali-" + DATE.format(clock.instant()).replace('.', '-') + ".xlsx\"");
        Locale locale = Texts.requestLocale();
        String system = texts.getIn(locale, "platform.auditExcel.system");
        String intact = texts.getIn(locale, "platform.auditExcel.intact");
        String broken = texts.getIn(locale, "platform.auditExcel.broken");
        Map<String, String> resultText = new LinkedHashMap<>();
        for (String code : RESULTS) {
            resultText.put(code, texts.getIn(locale, "platform.auditExcel.result." + code));
        }
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Sheet sheet = wb.createSheet(texts.getIn(locale, "platform.auditExcel.sheet"));
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle quoted = wb.createCellStyle();
            quoted.setQuotePrefixed(true);
            Row h = sheet.createRow(0);
            for (int i = 0; i < COLUMNS.size(); i++) {
                Cell c = h.createCell(i);
                c.setCellValue(texts.getIn(locale, "platform.auditExcel.col." + COLUMNS.get(i)));
                c.setCellStyle(bold);
            }
            int n = 1;
            for (PlatformController.PlatformAuditRow a : rows) {
                Row r = sheet.createRow(n++);
                r.createCell(0).setCellValue(a.id());
                r.createCell(1).setCellValue(DATE_TIME.format(a.occurredAt()));
                text(r.createCell(2), a.actor() == null ? system : a.actor(), quoted);
                text(r.createCell(3), a.action(), quoted);
                text(r.createCell(4), a.companyName(), quoted);
                text(r.createCell(5), a.details(), quoted);
                r.createCell(6).setCellValue(resultText.getOrDefault(a.result(), a.result()));
                text(r.createCell(7), a.ip(), quoted);
                r.createCell(8).setCellValue(a.intact() ? intact : broken);
            }
            int[] widths = {10, 20, 22, 28, 32, 60, 16, 16, 20};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            wb.write(response.getOutputStream());
        }
    }

    /** Foydalanuvchi matni: «=, +, -, @» (va tab) bilan boshlansa — matn sifatida (formula emas). */
    static void text(Cell cell, String value, CellStyle quoted) {
        if (value == null) {
            return;
        }
        cell.setCellValue(value);
        if (ExcelText.dangerous(value)) {
            cell.setCellStyle(quoted);
        }
    }

    private static Map<String, Object> details(PlatformController.AuditFilter f, long total) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("rows", total);
        // «from/to» emas — tafsilot panelida «Oldin → Keyin» deb oʻqilmasin
        if (f.from() != null || f.to() != null) {
            d.put("period", (f.from() == null ? "…" : DATE.format(f.from())) + " – " + (f.to() == null ? "…" : DATE.format(f.to())));
        }
        if (f.q() != null) {
            d.put("q", f.q());
        }
        if (f.actions() != null) {
            d.put("actions", f.actions().split(",").length);
        }
        if (f.results() != null) {
            d.put("results", f.results());
        }
        if (f.accountId() != null) {
            d.put("account", f.accountId());
        }
        if (f.companyId() != null) {
            d.put("company", f.companyId());
        }
        return d;
    }

    /** 13242 → «13 242» (uzilmaydigan boʻsh joy, UI bilan bir xil). */
    static String grouped(long n) {
        return String.format(java.util.Locale.ROOT, "%,d", n).replace(',', '\u00A0');
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
