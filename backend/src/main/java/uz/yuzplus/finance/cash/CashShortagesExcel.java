package uz.yuzplus.finance.cash;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Component;
import uz.yuzplus.finance.cash.CashShortages.CashierTotal;
import uz.yuzplus.finance.cash.CashShortages.Day;
import uz.yuzplus.finance.cash.CashShortages.Report;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.text.Texts;

/**
 * KASSA-KAM .xlsx: «Kunlar» (sana, filial, kassa, kassir, boʻlishi kerak, sanalgan, kam chiqdi, ortiqcha, holat, izoh) va «Kassirlar»
 * (oylik jami). Pul — raqamli katak ({@code #,##0.00}), jami — sahifadagi bilan bir xil (BigDecimal). Foydalanuvchi matni
 * oʻzgarmaydi, xavfli boshlanishli katakka «quote prefix» ({@link ExcelText#dangerous}). Matnlar foydalanuvchi tilida.
 */
@Component
class CashShortagesExcel {

    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    static final List<String> DAY_COLUMNS = List.of("date", "branch", "account", "cashier", "expected", "counted", "shortage", "surplus",
            "status", "note");
    static final List<String> CASHIER_COLUMNS = List.of("cashier", "shortage", "times", "surplus", "pending");

    private final Texts texts;

    CashShortagesExcel(Texts texts) {
        this.texts = texts;
    }

    private record Styles(CellStyle bold, CellStyle money, CellStyle boldMoney, CellStyle quoted) {}

    private static Styles styles(SXSSFWorkbook wb) {
        Font font = wb.createFont();
        font.setBold(true);
        CellStyle bold = wb.createCellStyle();
        bold.setFont(font);
        short fmt = wb.createDataFormat().getFormat("#,##0.00");
        CellStyle money = wb.createCellStyle();
        money.setDataFormat(fmt);
        CellStyle boldMoney = wb.createCellStyle();
        boldMoney.setDataFormat(fmt);
        boldMoney.setFont(font);
        CellStyle quoted = wb.createCellStyle();
        quoted.setQuotePrefixed(true);
        return new Styles(bold, money, boldMoney, quoted);
    }

    private static void text(Row row, int col, String value, Styles st) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? "" : value);
        if (ExcelText.dangerous(value)) {
            c.setCellStyle(st.quoted());
        }
    }

    private static void money(Row row, int col, String value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(new BigDecimal(value).doubleValue()); // POI faqat double qabul qiladi; hisob BigDecimal’da
        c.setCellStyle(style);
    }

    private void header(Row row, Locale locale, String prefix, List<String> columns, CellStyle bold) {
        for (int i = 0; i < columns.size(); i++) {
            Cell c = row.createCell(i);
            c.setCellValue(texts.getIn(locale, prefix + columns.get(i)));
            c.setCellStyle(bold);
        }
    }

    void write(Report report, Locale locale, OutputStream out) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            wb.setCompressTempFiles(true);
            Styles st = styles(wb);
            Sheet days = wb.createSheet(texts.getIn(locale, "cashShortage.excel.sheetDays"));
            header(days.createRow(0), locale, "cashShortage.excel.col.", DAY_COLUMNS, st.bold());
            int n = 1;
            for (Day d : report.days()) {
                Row r = days.createRow(n++);
                r.createCell(0).setCellValue(d.date().format(DAY));
                text(r, 1, d.branch(), st);
                text(r, 2, d.account(), st);
                text(r, 3, d.cashier(), st);
                money(r, 4, d.expected(), st.money());
                money(r, 5, d.counted(), st.money());
                money(r, 6, d.shortage(), st.money());
                money(r, 7, d.surplus(), st.money());
                r.createCell(8).setCellValue(texts.getIn(locale, "cashShortage.excel.status." + d.status().name()));
                text(r, 9, d.note(), st);
            }
            Row t = days.createRow(n);
            Cell label = t.createCell(0);
            label.setCellValue(texts.getIn(locale, "cashShortage.excel.total", report.month(), report.times()));
            label.setCellStyle(st.bold());
            money(t, 6, report.shortage(), st.boldMoney());
            money(t, 7, report.surplus(), st.boldMoney());
            if (report.pending() > 0) {
                Cell note = days.createRow(n + 1).createCell(0);
                note.setCellValue(texts.getIn(locale, "cashShortage.excel.pendingNote", report.pending()));
            }
            if (report.truncated()) {
                Cell note = days.createRow(n + 2).createCell(0);
                note.setCellValue(texts.getIn(locale, "cashShortage.excel.truncated", CashShortages.MAX_ROWS));
                note.setCellStyle(st.bold());
            }
            int[] widths = {12, 22, 24, 28, 18, 18, 18, 18, 20, 40};
            for (int i = 0; i < widths.length; i++) {
                days.setColumnWidth(i, widths[i] * 256);
            }
            days.createFreezePane(0, 1);

            Sheet cashiers = wb.createSheet(texts.getIn(locale, "cashShortage.excel.sheetCashiers"));
            header(cashiers.createRow(0), locale, "cashShortage.excel.cashierCol.", CASHIER_COLUMNS, st.bold());
            int m = 1;
            for (CashierTotal c : report.cashiers()) {
                Row r = cashiers.createRow(m++);
                text(r, 0, c.cashier(), st);
                money(r, 1, c.shortage(), st.money());
                r.createCell(2).setCellValue(c.times());
                money(r, 3, c.surplus(), st.money());
                r.createCell(4).setCellValue(c.pending());
            }
            int[] cw = {32, 18, 14, 18, 18};
            for (int i = 0; i < cw.length; i++) {
                cashiers.setColumnWidth(i, cw[i] * 256);
            }
            cashiers.createFreezePane(0, 1);
            wb.write(out);
        }
    }
}
