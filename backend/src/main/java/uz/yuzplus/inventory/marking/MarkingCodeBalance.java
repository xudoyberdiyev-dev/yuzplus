package uz.yuzplus.inventory.marking;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.excel.ExcelText;
import uz.yuzplus.shared.money.MoneyFormat;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.Texts;

/**
 * MK2 «Kodlar qoldigʻi» hisoboti: dori × filial boʻyicha reyestrdagi kodlar soni holatlar kesimida, tizimdagi qoldiq va farq.
 * Qatorlar — kodi kiritilgan dorilar va qoldigʻi bor, lekin kodi umuman kiritilmagan «Markirovka majburiy» dorilar (butun qoldiq
 * — kodsiz). Qoldiq tomoni ({@link ReceiptMarkingCodes#stock} bilan bir xil): «Omborda» + «Zaxirada» + markirovkadan oʻtgan, lekin
 * hali sotilmagan kodlar; {@code withoutCodes} — qoldiq ulardan koʻp boʻlsa farq («kodsiz qoldiq»), {@code excess} — kodlar
 * qoldiqdan koʻp boʻlsa farq (tekshirish kerak). Faqat oʻqish, qoldiqqa tegmaydi. Filial filtri serverda.
 */
@Service
class MarkingCodeBalance {

    /** Excel eksportida eng koʻp qator. */
    static final int MAX_EXPORT_ROWS = 50_000;

    static final List<String> COLUMNS = List.of("product", "branch", "stock", "inStock", "reserved", "marked", "shippedCustomer",
            "shippedReserve", "returned", "withoutCodes", "excess");

    private final JdbcClient jdbc;
    private final Texts texts;

    MarkingCodeBalance(JdbcClient jdbc, Texts texts) {
        this.jdbc = jdbc;
        this.texts = texts;
    }

    record CodeBalanceRow(long productId, String productName, long branchId, String branchName, long stockQty, long inStock, long reserved,
            long marked, long shippedCustomer, long shippedReserve, long returned, long withoutCodes, long excess) {}

    record CodeBalanceTotals(long stockQty, long inStock, long reserved, long marked, long shippedCustomer, long shippedReserve,
            long returned, long withoutCodes, long excess) {}

    record CodeBalancePage(List<CodeBalanceRow> items, long total, CodeBalanceTotals totals) {}

    /**
     * Kodsiz qoldiq — qatʼiy markirovka hisobi bilan bir xil ({@link uz.yuzplus.inventory.MarkingCodes#uncoded}): qoldiq − «Omborda» −
     * «Zaxirada» − sotilmagan buyurtmalardagi faol dona kodlari (reyestrda yoʻqlari ham). Manfiy emas.
     */
    static long withoutCodes(long stock, long inStock, long reserved, long activeOrderUnits) {
        return Math.max(uz.yuzplus.inventory.MarkingCodes.uncoded(stock, inStock, reserved, activeOrderUnits), 0);
    }

    /** Kodlar qoldiqdan koʻp — ortigʻi (manfiy emas). */
    static long excess(long stock, long inStock, long reserved, long marked) {
        return Math.max(inStock + reserved + marked - stock, 0);
    }

    /** Filial doirasi: barcha filiallarga ruxsati bor — soʻralgani (yoʻq — hammasi); qolganlar — soʻralgan (ruxsati boʻlsa) yoki oʻzi. */
    static Long scope(Actor actor, Long branchId) {
        if (actor.allBranches()) {
            return branchId;
        }
        if (branchId != null && !actor.canAccessBranch(branchId)) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return branchId != null ? branchId : (actor.branchId() == null ? -1L : actor.branchId());
    }

    /**
     * Filial × dori qatorlari. Kod holatlari: «Omborda», «Zaxirada», «Mijozga chiqdi» (markirovkada, sotilmagan — {@code marked};
     * sotilgani — {@code shippedCustomer}), «Zaxira kodlarga chiqdi», «Qaytdi». Bekor qilingan kodlar hisobga olinmaydi.
     */
    private String sql(Long scope) {
        String codesWhere = scope == null ? "" : " AND m.branch_id = :b";
        String stockWhere = scope == null ? "" : " AND sb.branch_id = :b";
        String unitsWhere = scope == null ? "" : " AND u.branch_id = :b";
        return ("""
                WITH codes AS (SELECT m.branch_id, m.product_id,
                                      count(*) FILTER (WHERE m.status = 'IN_STOCK') AS in_stock,
                                      count(*) FILTER (WHERE m.status = 'RESERVED') AS reserved,
                                      count(*) FILTER (WHERE m.status = 'SHIPPED_CUSTOMER' AND %1$s) AS marked,
                                      count(*) FILTER (WHERE m.status = 'SHIPPED_CUSTOMER' AND NOT (%1$s)) AS shipped_customer,
                                      count(*) FILTER (WHERE m.status = 'SHIPPED_RESERVE') AS shipped_reserve,
                                      count(*) FILTER (WHERE m.status = 'RETURNED') AS returned
                               FROM marking_code m WHERE m.status <> 'VOID'%2$s GROUP BY m.branch_id, m.product_id),
                     stock AS (SELECT sb.branch_id, sb.product_id, sum(sb.qty) AS n FROM stock_balance sb
                               WHERE sb.qty > 0%3$s
                                 AND (EXISTS (SELECT 1 FROM product pm WHERE pm.id = sb.product_id AND pm.marked)
                                      OR EXISTS (SELECT 1 FROM codes c2 WHERE c2.branch_id = sb.branch_id AND c2.product_id = sb.product_id))
                               GROUP BY sb.branch_id, sb.product_id),
                     units AS (SELECT u.branch_id, u.product_id, u.n FROM (""" + uz.yuzplus.inventory.MarkingCodes.ACTIVE_ORDER_UNITS + """
                               ) u WHERE TRUE%4$s),
                     keys AS (SELECT branch_id, product_id FROM codes UNION SELECT branch_id, product_id FROM stock)
                SELECT p.id AS product_id, p.name AS product, b.id AS branch_id, b.name AS branch, coalesce(s.n, 0) AS stock_qty,
                       coalesce(c.in_stock, 0) AS in_stock, coalesce(c.reserved, 0) AS reserved, coalesce(c.marked, 0) AS marked,
                       coalesce(c.shipped_customer, 0) AS shipped_customer, coalesce(c.shipped_reserve, 0) AS shipped_reserve,
                       coalesce(c.returned, 0) AS returned, coalesce(un.n, 0) AS order_units
                FROM keys k JOIN product p ON p.id = k.product_id JOIN branch b ON b.id = k.branch_id
                LEFT JOIN codes c ON c.branch_id = k.branch_id AND c.product_id = k.product_id
                LEFT JOIN stock s ON s.branch_id = k.branch_id AND s.product_id = k.product_id
                LEFT JOIN units un ON un.branch_id = k.branch_id AND un.product_id = k.product_id
                WHERE (CAST(:q AS text) IS NULL OR lower(p.name) LIKE :q ESCAPE '\\')""")
                .formatted(UNSOLD, codesWhere, stockWhere, unitsWhere);
    }

    /**
     * Mijozga chiqqan kodning tovari hali qoldiqda: sotuv oʻtkazilmagan va (bekor qilingan sotuvda) yoʻlda qaytayotgan emas —
     * {@link ReceiptMarkingCodes#stock} bilan bir xil.
     */
    private static final String UNSOLD = """
            m.order_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM sale s WHERE s.order_id = m.order_id AND s.status = 'POSTED')
            AND NOT EXISTS (SELECT 1 FROM sales_return_pending rp WHERE rp.order_id = m.order_id AND rp.received_at IS NULL)""";

    private static CodeBalanceRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        long stock = rs.getLong("stock_qty");
        long in = rs.getLong("in_stock");
        long res = rs.getLong("reserved");
        long marked = rs.getLong("marked");
        return new CodeBalanceRow(rs.getLong("product_id"), rs.getString("product"), rs.getLong("branch_id"), rs.getString("branch"), stock,
                in, res, marked, rs.getLong("shipped_customer"), rs.getLong("shipped_reserve"), rs.getLong("returned"),
                withoutCodes(stock, in, res, rs.getLong("order_units")), excess(stock, in, res, marked));
    }

    private List<CodeBalanceRow> rows(Long scope, String q, int limit, long offset) {
        var st = jdbc.sql(sql(scope) + " ORDER BY p.name, p.id, b.name, b.id LIMIT :lim OFFSET :off");
        if (scope != null) {
            st = st.param("b", scope);
        }
        return st.param("q", like(q)).param("lim", limit).param("off", offset)
                .query((rs, n) -> row(rs)).list();
    }

    private static String like(String q) {
        return q == null || q.isBlank() ? null : ReceiptMarkingCodes.likeContains(q);
    }

    static CodeBalanceTotals totals(List<CodeBalanceRow> rows) {
        long[] t = new long[9];
        for (CodeBalanceRow r : rows) {
            t[0] += r.stockQty();
            t[1] += r.inStock();
            t[2] += r.reserved();
            t[3] += r.marked();
            t[4] += r.shippedCustomer();
            t[5] += r.shippedReserve();
            t[6] += r.returned();
            t[7] += r.withoutCodes();
            t[8] += r.excess();
        }
        return new CodeBalanceTotals(t[0], t[1], t[2], t[3], t[4], t[5], t[6], t[7], t[8]);
    }

    /** Sahifa va jami (filtr boʻyicha, barcha sahifalar). */
    @Transactional(readOnly = true)
    CodeBalancePage page(Actor actor, Long branchId, String q, int page, int size) {
        Long scope = scope(actor, branchId);
        List<CodeBalanceRow> items = rows(scope, q, size, (long) page * size);
        // Jami — SQL’da (barcha sahifalar): qator boʻyicha kodsiz/ortiqcha farqlar ham agregatsiyada hisoblanadi
        var st = jdbc.sql("""
                SELECT count(*) AS total, coalesce(sum(r.stock_qty), 0) AS stock_qty, coalesce(sum(r.in_stock), 0) AS in_stock,
                       coalesce(sum(r.reserved), 0) AS reserved, coalesce(sum(r.marked), 0) AS marked,
                       coalesce(sum(r.shipped_customer), 0) AS shipped_customer, coalesce(sum(r.shipped_reserve), 0) AS shipped_reserve,
                       coalesce(sum(r.returned), 0) AS returned,
                       coalesce(sum(GREATEST(r.stock_qty - r.in_stock - r.reserved - r.order_units, 0)), 0) AS without_codes,
                       coalesce(sum(GREATEST(r.in_stock + r.reserved + r.marked - r.stock_qty, 0)), 0) AS excess
                FROM (""" + sql(scope) + """
                ) r""");
        if (scope != null) {
            st = st.param("b", scope);
        }
        record Agg(long total, CodeBalanceTotals totals) {}
        Agg agg = st.param("q", like(q))
                .query((rs, n) -> new Agg(rs.getLong("total"), new CodeBalanceTotals(rs.getLong("stock_qty"), rs.getLong("in_stock"),
                        rs.getLong("reserved"), rs.getLong("marked"), rs.getLong("shipped_customer"), rs.getLong("shipped_reserve"),
                        rs.getLong("returned"), rs.getLong("without_codes"), rs.getLong("excess"))))
                .single();
        return new CodeBalancePage(items, agg.total(), agg.totals());
    }

    record CodeBalanceExport(List<CodeBalanceRow> rows, boolean truncated) {}

    @Transactional(readOnly = true)
    CodeBalanceExport exportRows(Actor actor, Long branchId, String q) {
        List<CodeBalanceRow> rows = rows(scope(actor, branchId), q, MAX_EXPORT_ROWS + 1, 0);
        boolean truncated = rows.size() > MAX_EXPORT_ROWS;
        return new CodeBalanceExport(truncated ? rows.subList(0, MAX_EXPORT_ROWS) : rows, truncated);
    }

    /** Miqdor: minglar — uzilmaydigan boʻsh joy (1 240). */
    static String count(long n) {
        return String.format(Locale.ROOT, "%,d", n).replace(',', MoneyFormat.THOUSANDS);
    }

    /**
     * .xlsx: sarlavhalar foydalanuvchi tilida, sonlar — raqamli katak ({@code #,##0}); dori va filial nomi oʻzgarmaydi, xavfli
     * boshlanishli katakka «quote prefix» uslubi ({@link ExcelText#dangerous}, formula injection himoyasi). Oxirida jami.
     */
    void excel(CodeBalanceExport export, Locale locale, OutputStream out) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            wb.setCompressTempFiles(true);
            Font font = wb.createFont();
            font.setBold(true);
            CellStyle bold = wb.createCellStyle();
            bold.setFont(font);
            short fmt = wb.createDataFormat().getFormat("#,##0");
            CellStyle num = wb.createCellStyle();
            num.setDataFormat(fmt);
            CellStyle boldNum = wb.createCellStyle();
            boldNum.setDataFormat(fmt);
            boldNum.setFont(font);
            CellStyle quoted = wb.createCellStyle();
            quoted.setQuotePrefixed(true);
            Sheet sheet = wb.createSheet(texts.getIn(locale, "markingCodes.balance.sheet"));
            Row head = sheet.createRow(0);
            for (int i = 0; i < COLUMNS.size(); i++) {
                Cell c = head.createCell(i);
                c.setCellValue(texts.getIn(locale, "markingCodes.balance.col." + COLUMNS.get(i)));
                c.setCellStyle(bold);
            }
            int n = 1;
            for (CodeBalanceRow r : export.rows()) {
                Row x = sheet.createRow(n++);
                text(x, 0, r.productName(), quoted);
                text(x, 1, r.branchName(), quoted);
                numbers(x, values(r), num);
            }
            CodeBalanceTotals t = totals(export.rows());
            Row total = sheet.createRow(n);
            Cell label = total.createCell(0);
            label.setCellValue(texts.getIn(locale, "markingCodes.balance.total", count(export.rows().size())));
            label.setCellStyle(bold);
            numbers(total, new long[] {t.stockQty(), t.inStock(), t.reserved(), t.marked(), t.shippedCustomer(), t.shippedReserve(),
                    t.returned(), t.withoutCodes(), t.excess()}, boldNum);
            if (export.truncated()) {
                Cell note = sheet.createRow(n + 1).createCell(0);
                note.setCellValue(texts.getIn(locale, "markingCodes.balance.truncated", count(MAX_EXPORT_ROWS)));
                note.setCellStyle(bold);
            }
            int[] widths = {40, 24, 12, 12, 12, 14, 14, 14, 12, 14, 12};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            wb.write(out);
        }
    }

    static long[] values(CodeBalanceRow r) {
        return new long[] {r.stockQty(), r.inStock(), r.reserved(), r.marked(), r.shippedCustomer(), r.shippedReserve(), r.returned(),
                r.withoutCodes(), r.excess()};
    }

    private static void text(Row row, int col, String value, CellStyle quoted) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? "" : value);
        if (ExcelText.dangerous(value)) {
            c.setCellStyle(quoted);
        }
    }

    private static void numbers(Row row, long[] values, CellStyle style) {
        for (int i = 0; i < values.length; i++) {
            Cell c = row.createCell(2 + i);
            c.setCellValue(values[i]);
            c.setCellStyle(style);
        }
    }
}
