package uz.yuzplus.identity.asset;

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
import uz.yuzplus.identity.asset.Assets.AssetCard;
import uz.yuzplus.identity.asset.Assets.AssetMovement;
import uz.yuzplus.identity.asset.Assets.AssetRow;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.text.Texts;

/**
 * V2-M1 Inventar .xlsx: roʻyxat (joriy filtrlar bilan) va bitta buyum harakatlari tarixi. Sarlavha, holat va «Masʼuli yoʻq» —
 * foydalanuvchi tilida ({@code YUZPLUS_LOCALE}); qiymat — raqamli katak ({@code #,##0.00}), jami BigDecimal’da hisoblanadi;
 * foydalanuvchi kiritgan matn — {@link ExcelText#safe} (formula injection himoyasi).
 */
@Component
class AssetsExcel {

    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    static final List<String> LIST_COLUMNS = List.of("name", "invNumber", "category", "cost", "purchasedOn", "location", "holder", "status");
    static final List<String> HISTORY_COLUMNS = List.of("at", "kind", "employee", "status", "note", "by");

    private final Texts texts;

    AssetsExcel(Texts texts) {
        this.texts = texts;
    }

    private record Styles(CellStyle bold, CellStyle money, CellStyle boldMoney) {}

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
        return new Styles(bold, money, boldMoney);
    }

    private void header(Row row, Locale locale, String prefix, List<String> columns, CellStyle bold) {
        for (int i = 0; i < columns.size(); i++) {
            Cell c = row.createCell(i);
            c.setCellValue(texts.getIn(locale, prefix + columns.get(i)));
            c.setCellStyle(bold);
        }
    }

    /** Joyi: «Filial, xona» (xona boʻlmasa — faqat filial). */
    static String location(AssetRow a) {
        return a.room() == null || a.room().isBlank() ? a.branchName() : a.branchName() + ", " + a.room();
    }

    void list(List<AssetRow> rows, Locale locale, OutputStream out) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Styles st = styles(wb);
            Sheet sheet = wb.createSheet(texts.getIn(locale, "assets.excel.sheet"));
            header(sheet.createRow(0), locale, "assets.excel.col.", LIST_COLUMNS, st.bold());
            String noHolder = texts.getIn(locale, "assets.excel.noHolder");
            BigDecimal total = BigDecimal.ZERO.setScale(Money.SCALE);
            int n = 1;
            for (AssetRow a : rows) {
                Row r = sheet.createRow(n++);
                r.createCell(0).setCellValue(ExcelText.safe(a.name()));
                r.createCell(1).setCellValue(ExcelText.safe(a.invNumber()));
                r.createCell(2).setCellValue(ExcelText.safe(a.category()));
                BigDecimal cost = new BigDecimal(a.cost());
                total = total.add(cost);
                Cell c = r.createCell(3);
                c.setCellValue(cost.doubleValue()); // POI faqat double qabul qiladi; hisob BigDecimal’da
                c.setCellStyle(st.money());
                r.createCell(4).setCellValue(a.purchasedOn() == null ? "" : a.purchasedOn().format(DAY));
                r.createCell(5).setCellValue(ExcelText.safe(location(a)));
                r.createCell(6).setCellValue(a.holderName() == null ? noHolder : ExcelText.safe(a.holderName()));
                r.createCell(7).setCellValue(texts.getIn(locale, "assets.excel.status." + a.status()));
            }
            Row t = sheet.createRow(n);
            Cell label = t.createCell(0);
            label.setCellValue(texts.getIn(locale, "assets.excel.total", rows.size()));
            label.setCellStyle(st.bold());
            Cell sum = t.createCell(3);
            sum.setCellValue(total.doubleValue());
            sum.setCellStyle(st.boldMoney());
            int[] widths = {36, 16, 20, 18, 16, 36, 28, 22};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            wb.write(out);
        }
    }

    void history(AssetCard card, Locale locale, OutputStream out) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            Styles st = styles(wb);
            Sheet sheet = wb.createSheet(texts.getIn(locale, "assets.excel.historySheet"));
            AssetRow a = card.asset();
            Cell title = sheet.createRow(0).createCell(0);
            title.setCellValue(ExcelText.safe(a.invNumber() + " — " + a.name()));
            title.setCellStyle(st.bold());
            header(sheet.createRow(2), locale, "assets.excel.history.", HISTORY_COLUMNS, st.bold());
            int n = 3;
            for (AssetMovement m : card.history()) {
                Row r = sheet.createRow(n++);
                r.createCell(0).setCellValue(m.at().format(DAY_TIME));
                r.createCell(1).setCellValue(texts.getIn(locale, "assets.excel.kind." + m.kind()));
                String employee = "RETURN".equals(m.kind()) ? m.prevEmployeeName() : m.employeeName();
                r.createCell(2).setCellValue(ExcelText.safe(employee));
                String status = m.statusTo() == null ? ""
                        : (m.statusFrom() == null ? "" : texts.getIn(locale, "assets.excel.status." + m.statusFrom()) + " → ")
                                + texts.getIn(locale, "assets.excel.status." + m.statusTo());
                r.createCell(3).setCellValue(status);
                r.createCell(4).setCellValue(ExcelText.safe(m.note()));
                r.createCell(5).setCellValue(ExcelText.safe(m.by()));
            }
            int[] widths = {18, 20, 28, 30, 40, 28};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 3);
            wb.write(out);
        }
    }
}
