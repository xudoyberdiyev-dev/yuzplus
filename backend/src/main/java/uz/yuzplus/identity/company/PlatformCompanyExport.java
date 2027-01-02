package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.excel.ExcelCells;
import uz.yuzplus.shared.web.HeavyRequest;

/**
 * SA2-3: kompaniyalar roʻyxati Excel’ga — roʻyxatdagi filtrlar bilan bir xil (nomi/STIR, holat, tarif, soha, toʻlov holati). Faqat umumiy
 * holat (kompaniya ichidagi maʼlumot yoʻq). Platforma auditiga yoziladi.
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformCompanyExport {

    private static final ZoneId TZ = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(TZ);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(TZ);
    private static final Map<String, String> STATUS = Map.of("ACTIVE", "Faol", "TRIAL", "Sinov", "SUSPENDED", "Toʻxtatilgan");
    private static final Map<String, String> INDUSTRY = Map.of("PHARMA", "Farmatsevtika", "FMCG", "Oziq-ovqat va kundalik mahsulotlar",
            "HOUSEHOLD", "Xoʻjalik mollari", "BUILDING", "Qurilish mollari", "OTHER", "Boshqa");

    private final PlatformController companies;
    private final PlatformAdmins admins;

    PlatformCompanyExport(PlatformController companies, PlatformAdmins admins) {
        this.companies = companies;
        this.admins = admins;
    }

    /** SA-KARKAS: «Toʻlov kutilmoqda» tabi — muddati oʻtgan hisob-faktura bor va kompaniya toʻxtatilmagan. */
    static final String PAYMENT_OVERDUE = "OVERDUE";
    /** SA-KARKAS: «Faol» tabi — toʻlovi kechikmaganlar. */
    static final String PAYMENT_CURRENT = "CURRENT";

    /** Frontend `paymentAwaited` bilan bir xil qoida. */
    static boolean paymentAwaited(PlatformController.CompanyRow c) {
        return c.paymentOverdueDays() != null && c.paymentOverdueDays() > 0 && !"SUSPENDED".equals(c.status());
    }

    /** Roʻyxat filtri (frontend `filterCompanies` bilan bir xil qoida); {@code payment} — OVERDUE / CURRENT yoki boʻsh. */
    static List<PlatformController.CompanyRow> filter(List<PlatformController.CompanyRow> rows, String q, String status, String tariff,
            String industry, String payment) {
        String query = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        String digits = query.replaceAll("\\s+", "");
        return rows.stream()
                .filter(c -> query.isEmpty() || c.name().toLowerCase(Locale.ROOT).contains(query)
                        || (!digits.isEmpty() && c.tin() != null && c.tin().contains(digits)))
                .filter(c -> blank(status) || c.status().equals(status))
                .filter(c -> blank(tariff) || c.tariff().equals(tariff))
                .filter(c -> blank(industry) || c.industry().equals(industry))
                .filter(c -> !PAYMENT_OVERDUE.equals(payment) || paymentAwaited(c))
                .filter(c -> !PAYMENT_CURRENT.equals(payment) || !paymentAwaited(c))
                .toList();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/companies/export")
    @PreAuthorize("@platformAdmins.can('companies.export')")
    @Operation(summary = "SA2-3: kompaniyalar .xlsx", description = "Roʻyxat filtrlari bilan: q (nomi yoki STIR), status, tariff, industry, "
            + "payment (OVERDUE — toʻlov kutilmoqda, CURRENT — kechikmagan; faqat billing.view bilan hisobga olinadi).")
    void export(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
            @RequestParam(required = false) String tariff, @RequestParam(required = false) String industry,
            @RequestParam(required = false) String payment, HttpServletRequest request, HttpServletResponse response) throws IOException {
        // billing.view yoʻq — roʻyxatda paymentOverdueDays null, toʻlov filtri eʼtiborsiz (ekran bilan bir xil)
        String pay = admins.can("billing.view") && (PAYMENT_OVERDUE.equals(payment) || PAYMENT_CURRENT.equals(payment)) ? payment : null;
        List<PlatformController.CompanyRow> rows = filter(companies.companies(null, null).companies(), q, status, tariff, industry, pay);
        Map<String, Object> details = new HashMap<>();
        details.put("rows", rows.size());
        if (!blank(q)) {
            details.put("q", q.strip());
        }
        if (!blank(status)) {
            details.put("status", status);
        }
        if (!blank(tariff)) {
            details.put("tariff", tariff);
        }
        if (!blank(industry)) {
            details.put("industry", industry);
        }
        if (pay != null) {
            details.put("payment", pay);
        }
        admins.audit(admins.currentAccountId(), "platform.companiesExport", null, details, request.getRemoteAddr());
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"kompaniyalar-" + DATE.format(Instant.now()).replace('.', '-') + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Sheet sheet = wb.createSheet("Kompaniyalar");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            List<String> titles = List.of("ID", "Kompaniya", "STIR", "Soha", "Tarif", "Holat", "Sinov tugashi", "Filiallar", "Omborlar",
                    "Xodimlar", "Oxirgi faollik", "Yaratilgan");
            Row h = sheet.createRow(0);
            for (int i = 0; i < titles.size(); i++) {
                Cell c = h.createCell(i);
                c.setCellValue(titles.get(i));
                c.setCellStyle(bold);
            }
            int n = 1;
            for (PlatformController.CompanyRow c : rows) {
                Row r = sheet.createRow(n++);
                r.createCell(0).setCellValue(c.id());
                r.createCell(1).setCellValue(c.name());
                r.createCell(2).setCellValue(c.tin() == null ? "" : c.tin());
                r.createCell(3).setCellValue(INDUSTRY.getOrDefault(c.industry(), c.industry()));
                r.createCell(4).setCellValue(c.tariff());
                r.createCell(5).setCellValue(STATUS.getOrDefault(c.status(), c.status()));
                r.createCell(6).setCellValue(c.trialEndsAt() == null ? "" : DATE.format(c.trialEndsAt()));
                count(r.createCell(7), c.branches());
                count(r.createCell(8), c.warehouses());
                r.createCell(9).setCellValue(c.employees());
                r.createCell(10).setCellValue(c.lastActivity() == null ? "" : DATE_TIME.format(c.lastActivity()));
                r.createCell(11).setCellValue(DATE_TIME.format(c.createdAt()));
                ExcelCells.protect(r);
            }
            int[] widths = {8, 36, 14, 20, 14, 14, 14, 10, 10, 10, 18, 18};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            wb.write(response.getOutputStream());
        }
    }

    private static void count(Cell cell, Long value) {
        if (value != null) {
            cell.setCellValue(value);
        }
    }
}
