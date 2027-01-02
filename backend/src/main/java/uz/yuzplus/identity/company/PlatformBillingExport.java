package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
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
 * SA3-3: «Toʻlovlar va hisob-fakturalar» Excel’ga (davr boʻyicha, barcha kompaniyalar; asosiy kompaniya kirmaydi) — ikki varaq: toʻlovlar
 * (toʻlov sanasi davrda) va hisob-fakturalar (davr boshi davrda). Ruxsat {@code billing.view}; platforma auditiga yoziladi.
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformBillingExport {

    private static final ZoneId TZ = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(TZ);
    private static final Map<String, String> METHOD = Map.of("BANK", "Bank oʻtkazmasi", "CASH", "Naqd", "CLICK", "Click", "PAYME", "Payme",
            "UZUM", "Uzum");
    private static final Map<String, String> STATUS = Map.of("ISSUED", "Yuborilgan", "PARTIAL", "Qisman toʻlangan", "PAID", "Toʻlangan",
            "OVERDUE", "Muddati oʻtgan", "CANCELLED", "Bekor qilingan");

    private final PlatformBilling billing;
    private final PlatformAdmins admins;

    PlatformBillingExport(PlatformBilling billing, PlatformAdmins admins) {
        this.billing = billing;
        this.admins = admins;
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    @GetMapping("/billing/export")
    @PreAuthorize("@platformAdmins.can('billing.view')")
    @Operation(summary = "SA3-3: toʻlovlar va hisob-fakturalar .xlsx", description = "Davr (from, to) — «overview» bilan bir xil qoida "
            + "(berilmasa — joriy oy, koʻpi bilan 366 kun). Ikki varaq: Toʻlovlar, Hisob-fakturalar. Platforma auditiga yoziladi.")
    void export(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        LocalDate today = billing.today();
        LocalDate f = from == null ? today.withDayOfMonth(1) : from;
        LocalDate t = to == null ? (from == null ? today.withDayOfMonth(today.lengthOfMonth()) : f.plusMonths(1).minusDays(1)) : to;
        PlatformBilling.BillingOverview data = billing.overview(f, t, PlatformBilling.EXPORT_LIMIT);
        Map<Long, String> names = data.companies().stream()
                .collect(Collectors.toMap(PlatformBilling.BillingCompanyName::id, PlatformBilling.BillingCompanyName::name));
        Map<String, Object> details = new HashMap<>();
        details.put("from", f.toString());
        details.put("to", t.toString());
        details.put("payments", data.payments().size());
        details.put("invoices", data.invoices().size());
        admins.audit(admins.currentAccountId(), "platform.billingExport", null, details, request.getRemoteAddr());

        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename=\"tolovlar-" + f + "-" + t + ".xlsx\"");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle money = wb.createCellStyle();
            money.setDataFormat(wb.createDataFormat().getFormat("#,##0.00"));

            Sheet pays = wb.createSheet("Toʻlovlar");
            header(pays, bold, List.of("ID", "Sana", "Kompaniya", "Summa", "Taqsimlangan", "Avans", "Qaytarilgan", "Usul", "Hujjat raqami",
                    "Hisob-fakturalar", "Izoh", "Kiritgan", "Kiritilgan"));
            int n = 1;
            for (PlatformBilling.BillingPayment p : data.payments()) {
                Row r = pays.createRow(n++);
                r.createCell(0).setCellValue(p.id());
                r.createCell(1).setCellValue(DATE.format(p.paidOn()));
                r.createCell(2).setCellValue(names.getOrDefault(p.companyId(), "#" + p.companyId()));
                money(r.createCell(3), p.amount(), money);
                money(r.createCell(4), p.allocated(), money);
                money(r.createCell(5), p.unallocated(), money);
                money(r.createCell(6), p.refunded(), money);
                r.createCell(7).setCellValue(METHOD.getOrDefault(p.method(), p.method()));
                r.createCell(8).setCellValue(p.reference() == null ? "" : p.reference());
                LinkedHashSet<String> numbers = new LinkedHashSet<>();
                p.allocations().stream().filter(a -> !a.amount().startsWith("-")).forEach(a -> numbers.add(a.invoiceNumber()));
                r.createCell(9).setCellValue(String.join(", ", numbers));
                r.createCell(10).setCellValue(p.note() == null ? "" : p.note());
                r.createCell(11).setCellValue(p.createdBy() == null ? "" : p.createdBy());
                r.createCell(12).setCellValue(DATE_TIME.format(p.createdAt()));
                ExcelCells.protect(r);
            }
            widths(pays, 8, 12, 36, 16, 16, 16, 16, 16, 18, 24, 30, 16, 18);

            Sheet invs = wb.createSheet("Hisob-fakturalar");
            header(invs, bold, List.of("Raqam", "Kompaniya", "Tarif", "Davr boshi", "Davr oxiri", "Toʻlov muddati", "Summa", "Toʻlangan", "Qoldiq",
                    "Holat", "Bekor qilish sababi", "Izoh", "Yaratilgan"));
            n = 1;
            for (PlatformBilling.BillingInvoice i : data.invoices()) {
                Row r = invs.createRow(n++);
                r.createCell(0).setCellValue(i.number());
                r.createCell(1).setCellValue(names.getOrDefault(i.companyId(), "#" + i.companyId()));
                r.createCell(2).setCellValue(i.tariff());
                r.createCell(3).setCellValue(DATE.format(i.periodStart()));
                r.createCell(4).setCellValue(DATE.format(i.periodEnd()));
                r.createCell(5).setCellValue(DATE.format(i.dueDate()));
                money(r.createCell(6), i.amount(), money);
                money(r.createCell(7), i.paid(), money);
                money(r.createCell(8), i.remaining(), money);
                r.createCell(9).setCellValue(STATUS.getOrDefault(i.status(), i.status()));
                r.createCell(10).setCellValue(i.cancelReason() == null ? "" : i.cancelReason());
                r.createCell(11).setCellValue(i.note() == null ? "" : i.note());
                r.createCell(12).setCellValue(DATE_TIME.format(i.createdAt()));
                ExcelCells.protect(r);
            }
            widths(invs, 16, 36, 14, 12, 12, 14, 16, 16, 16, 18, 30, 30, 18);
            wb.write(response.getOutputStream());
        }
    }

    private static void header(Sheet sheet, CellStyle bold, List<String> titles) {
        Row h = sheet.createRow(0);
        for (int i = 0; i < titles.size(); i++) {
            Cell c = h.createCell(i);
            c.setCellValue(titles.get(i));
            c.setCellStyle(bold);
        }
        sheet.createFreezePane(0, 1);
    }

    private static void widths(Sheet sheet, int... w) {
        for (int i = 0; i < w.length; i++) {
            sheet.setColumnWidth(i, w[i] * 256);
        }
    }

    /** Pul satri («1200000.00») → Excel son katagi (faqat koʻrsatish; hisob-kitob serverda BigDecimal bilan). */
    private static void money(Cell cell, String amount, CellStyle style) {
        cell.setCellValue(new BigDecimal(amount).doubleValue());
        cell.setCellStyle(style);
    }
}
