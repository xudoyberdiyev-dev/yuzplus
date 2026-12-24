package uz.yuzplus.inventory.marking;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.inventory.MarkingCodes;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.gs1.Gs1Code;
import uz.yuzplus.shared.gs1.MarkCodeFile;
import uz.yuzplus.shared.security.Actor;

/**
 * MK1: kirim hujjatiga markirovka kodlarini qoʻshish (skaner yoki taʼminotchi fayli) va «qoldiq ↔ kodlar» solishtiruvi.
 *
 * <p>Tekshiruv tartibi: format (GS1, faqat dona kodi — quti SSCC MK3 da) → takror (kompaniya ichida, barcha kirimlar) → mahsulot
 * (GTIN kirim qatorlaridagi mahsulotniki) → partiya (kodda boʻlsa) → mahsulot boʻyicha kodlar soni kirim miqdoridan oshmaydi.
 * Kirim holati: qoralama, qabul qilingan va oʻtkazilgan (bekor qilingan — yoʻq). Qoldiqqa tegmaydi.
 */
@Service
class ReceiptMarkingCodes {

    static final String DOC_RECEIPT = "RECEIPT";

    private final JdbcClient jdbc;
    private final AuditLog audit;

    ReceiptMarkingCodes(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    record Head(long id, String number, long branchId, String status) {}

    /** Kirim qatori (mahsulot boʻyicha birlashtirilmagan). */
    record Line(int lineNo, long productId, String productName, String batchNumber, Long batchId, long qty) {}

    /** Kirimni oʻqish (filial doirasi). Topilmasa yoki filial ochiq boʻlmasa — boʻsh. */
    Optional<Head> head(Actor actor, long receiptId, boolean lock) {
        return jdbc.sql("SELECT id, number, branch_id, status FROM receipt WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", receiptId)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("status")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()));
    }

    private Head writable(Actor actor, long receiptId) {
        Head h = head(actor, receiptId, true).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if ("CANCELLED".equals(h.status())) {
            throw YuzplusException.conflict("markingCodes.receiptCancelled");
        }
        return h;
    }

    List<Line> lines(long receiptId) {
        return jdbc.sql("""
                SELECT l.line_no, l.product_id, p.name, l.batch_number, l.batch_id,
                       coalesce(l.received_qty, l.qty) + l.bonus_qty AS qty
                FROM receipt_line l JOIN product p ON p.id = l.product_id WHERE l.receipt_id = :r ORDER BY l.line_no""")
                .param("r", receiptId)
                .query((rs, n) -> new Line(rs.getInt("line_no"), rs.getLong("product_id"), rs.getString("name"), rs.getString("batch_number"),
                        rs.getObject("batch_id", Long.class), rs.getLong("qty")))
                .list();
    }

    /** Qoʻshilgan kod. */
    record MarkCodeAdded(long id, String code, long productId, String productName) {}

    /** Skaner: bitta kod; xato — 4xx (birinchi sabab). */
    @Transactional
    MarkCodeAdded addOne(Actor actor, long receiptId, String raw) {
        Head h = writable(actor, receiptId);
        MarkCodeAdded a = insert(actor, h, lines(receiptId), raw, "SCAN");
        audit.record(AuditEntry.of("receipt.markCodeAdd", "receipt", receiptId).change(null, Map.of("code", a.code())));
        return a;
    }

    /** Fayldagi bitta kod natijasi: qoʻshildi yoki xato kaliti (butun fayl yiqilmaydi). */
    record Outcome(int row, String code, boolean ok, String productName, String errorCode, Object[] errorArgs) {}

    /** Fayl: har kod alohida tekshiriladi (SAVEPOINT); mos kelganlari saqlanadi, qolgani xato roʻyxatida. */
    @Transactional
    List<Outcome> addFile(Actor actor, long receiptId, List<MarkCodeFile.FileCode> codes) {
        Head h = writable(actor, receiptId);
        List<Line> lines = lines(receiptId);
        List<Outcome> out = new ArrayList<>();
        for (MarkCodeFile.FileCode fc : codes) {
            jdbc.sql("SAVEPOINT mark_code_file").update();
            try {
                MarkCodeAdded a = insert(actor, h, lines, fc.code(), "FILE");
                jdbc.sql("RELEASE SAVEPOINT mark_code_file").update();
                out.add(new Outcome(fc.row(), a.code(), true, a.productName(), null, null));
            } catch (YuzplusException e) {
                jdbc.sql("ROLLBACK TO SAVEPOINT mark_code_file").update();
                out.add(new Outcome(fc.row(), Gs1Code.visibleGs(fc.code()), false, null, e.code(), e.args()));
            }
        }
        long ok = out.stream().filter(Outcome::ok).count();
        audit.record(AuditEntry.of("receipt.markCodeImport", "receipt", receiptId)
                .change(null, Map.of("accepted", ok, "rejected", out.size() - ok)));
        return out;
    }

    private MarkCodeAdded insert(Actor actor, Head h, List<Line> lines, String raw, String source) {
        Gs1Code code = switch (Gs1Code.parse(raw)) {
            case Gs1Code.Ok ok -> ok.code();
            case Gs1Code.Error e -> throw YuzplusException.badRequest(e.key());
        };
        if (code.kind() == Gs1Code.Kind.AGGREGATE) {
            throw YuzplusException.badRequest("markingCodes.aggregate");
        }
        if (code.serial().length() > 64) {
            throw YuzplusException.badRequest("marking.format");
        }
        Optional<String> usedIn = jdbc.sql("""
                SELECT r.number FROM marking_code m JOIN receipt r ON r.id = m.receipt_id WHERE m.gtin = :g AND m.serial = :s""")
                .param("g", code.gtin()).param("s", code.serial()).query(String.class).optional();
        if (usedIn.isPresent()) {
            throw YuzplusException.conflict("markingCodes.duplicate", usedIn.get());
        }
        // Mahsulot: kodning GTIN i kirim qatoridagi mahsulot shtrix-kodlaridan biri
        Map<Long, List<Line>> byProduct = new LinkedHashMap<>();
        for (Line l : lines) {
            byProduct.computeIfAbsent(l.productId(), k -> new ArrayList<>()).add(l);
        }
        Long productId = null;
        for (Long p : byProduct.keySet()) {
            if (productId == null && productHasGtin(p, code.gtin())) {
                productId = p;
            }
        }
        if (productId == null) {
            throw YuzplusException.conflict("markingCodes.productMismatch", code.gtin());
        }
        List<Line> pl = byProduct.get(productId);
        Line line = pl.getFirst();
        if (code.batch() != null) {
            line = pl.stream().filter(l -> sameBatch(l.batchNumber(), code.batch())).findFirst()
                    .orElseThrow(() -> YuzplusException.conflict("markingCodes.batchMismatch", code.batch(),
                            String.join(", ", pl.stream().map(Line::batchNumber).distinct().toList())));
        }
        long capacity = pl.stream().mapToLong(Line::qty).sum();
        long have = jdbc.sql("SELECT count(*) FROM marking_code WHERE receipt_id = :r AND product_id = :p")
                .param("r", h.id()).param("p", productId).query(Long.class).single();
        if (have >= capacity) {
            throw YuzplusException.conflict("markingCodes.full", line.productName(), capacity);
        }
        String human = code.humanReadable();
        Optional<Long> id = jdbc.sql("""
                INSERT INTO marking_code (gtin, serial, raw, product_id, batch_id, branch_id, receipt_id, source, created_by)
                VALUES (:g, :s, :raw, :p, :b, :br, :r, :src, :by)
                ON CONFLICT (gtin, serial) DO NOTHING RETURNING id""")
                .param("g", code.gtin()).param("s", code.serial()).param("raw", truncate(human, 300)).param("p", productId)
                .param("b", line.batchId()).param("br", h.branchId()).param("r", h.id()).param("src", source)
                .param("by", actor.employeeId())
                .query(Long.class).optional();
        if (id.isEmpty()) {
            // Parallel qoʻshish: shu daqiqada boshqa soʻrov qoʻshdi
            throw YuzplusException.conflict("markingCodes.duplicate", "—");
        }
        jdbc.sql("""
                INSERT INTO marking_code_event (code_id, from_status, to_status, doc_type, doc_id, doc_number, employee_id)
                VALUES (:c, NULL, :t, :dt, :d, :dn, :e)""")
                .param("c", id.get()).param("t", MarkingCodes.Status.IN_STOCK.name()).param("dt", DOC_RECEIPT).param("d", h.id())
                .param("dn", h.number()).param("e", actor.employeeId()).update();
        return new MarkCodeAdded(id.get(), human, productId, line.productName());
    }

    private boolean productHasGtin(long productId, String gtin) {
        return jdbc.sql("SELECT barcode FROM product_barcode WHERE product_id = :p").param("p", productId).query(String.class).list().stream()
                .anyMatch(bc -> Gs1Code.gtin14(bc).filter(gtin::equals).isPresent());
    }

    /** Partiya: katta-kichik harf va chetdagi boʻshliqsiz; bonus partiya «-B» qoʻshimchasisiz ham mos. */
    static boolean sameBatch(String batchNumber, String scanned) {
        if (batchNumber == null || scanned == null) {
            return false;
        }
        String a = batchNumber.strip().toUpperCase(Locale.ROOT);
        String b = scanned.strip().toUpperCase(Locale.ROOT);
        return a.equals(b) || (a.endsWith("-B") && a.substring(0, a.length() - 2).equals(b));
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Roʻyxatdagi kod. */
    record ReceiptMarkCode(long id, String code, String gtin, String serial, long productId, String productName, String batch, MarkingCodes.Status status,
            String source, String orderNumber, String createdBy, Instant createdAt) {}

    /** Mahsulot boʻyicha: kirim miqdori va kiritilgan kodlar. */
    record ReceiptMarkProduct(long productId, String productName, long qty, long codes) {}

    record ReceiptMarkCodes(List<ReceiptMarkProduct> products, List<ReceiptMarkCode> codes, long total) {}

    @Transactional(readOnly = true)
    ReceiptMarkCodes view(Actor actor, long receiptId, int page, int size) {
        head(actor, receiptId, false).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Map<Long, long[]> qty = new LinkedHashMap<>();
        Map<Long, String> names = new LinkedHashMap<>();
        for (Line l : lines(receiptId)) {
            qty.computeIfAbsent(l.productId(), k -> new long[2])[0] += l.qty();
            names.putIfAbsent(l.productId(), l.productName());
        }
        jdbc.sql("SELECT product_id, count(*) AS n FROM marking_code WHERE receipt_id = :r GROUP BY product_id")
                .param("r", receiptId)
                .query((rs, n) -> {
                    long p = rs.getLong("product_id");
                    qty.computeIfAbsent(p, k -> new long[2])[1] = rs.getLong("n");
                    return p;
                })
                .list();
        List<ReceiptMarkProduct> products = new ArrayList<>();
        for (var e : qty.entrySet()) {
            String name = names.computeIfAbsent(e.getKey(), p -> jdbc.sql("SELECT name FROM product WHERE id = :p").param("p", p)
                    .query(String.class).single());
            products.add(new ReceiptMarkProduct(e.getKey(), name, e.getValue()[0], e.getValue()[1]));
        }
        long total = jdbc.sql("SELECT count(*) FROM marking_code WHERE receipt_id = :r").param("r", receiptId).query(Long.class).single();
        List<ReceiptMarkCode> codes = jdbc.sql("""
                SELECT m.id, m.raw, m.gtin, m.serial, m.product_id, p.name AS product, b.number AS batch, m.status, m.source,
                       o.number AS order_number, e.full_name AS created_by, m.created_at
                FROM marking_code m JOIN product p ON p.id = m.product_id JOIN employee e ON e.id = m.created_by
                LEFT JOIN batch b ON b.id = m.batch_id LEFT JOIN sales_order o ON o.id = m.order_id
                WHERE m.receipt_id = :r ORDER BY m.id DESC LIMIT :lim OFFSET :off""")
                .param("r", receiptId).param("lim", size).param("off", (long) page * size)
                .query((rs, n) -> new ReceiptMarkCode(rs.getLong("id"), rs.getString("raw"), rs.getString("gtin"), rs.getString("serial"),
                        rs.getLong("product_id"), rs.getString("product"), rs.getString("batch"), MarkingCodes.Status.valueOf(rs.getString("status")), rs.getString("source"),
                        rs.getString("order_number"), rs.getString("created_by"), instant(rs.getTimestamp("created_at"))))
                .list();
        return new ReceiptMarkCodes(products, codes, total);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    /** Mahsulot boʻyicha «qoldiq ↔ omborda kodlar»: filial doirasi; farq = qoldiq − kodlar («kodsiz qoldiq»). */
    record MarkCodeStockRow(long productId, String productName, long stockQty, long codesInStock, long withoutCodes) {}

    record MarkCodeStockPage(List<MarkCodeStockRow> items, long total) {}

    @Transactional(readOnly = true)
    MarkCodeStockPage stock(Actor actor, Long branchId, String q, int page, int size) {
        Long scope = branchId;
        if (!actor.allBranches()) {
            if (branchId != null && !actor.canAccessBranch(branchId)) {
                throw YuzplusException.forbidden("auth.forbidden");
            }
            scope = actor.branchId() == null ? -1L : actor.branchId();
        }
        String where = (scope == null ? "" : " AND branch_id = :b");
        String search = q == null || q.isBlank() ? null : "%" + q.strip().toLowerCase(Locale.ROOT) + "%";
        String sql = """
                WITH codes AS (SELECT product_id, count(*) FILTER (WHERE status IN ('IN_STOCK', 'RESERVED')) AS n
                               FROM marking_code WHERE true%s GROUP BY product_id),
                     stock AS (SELECT product_id, sum(qty) AS n FROM stock_balance WHERE product_id IN (SELECT product_id FROM codes)%s
                               GROUP BY product_id)
                SELECT p.id, p.name, coalesce(s.n, 0) AS stock_qty, c.n AS codes
                FROM codes c JOIN product p ON p.id = c.product_id LEFT JOIN stock s ON s.product_id = c.product_id
                WHERE (CAST(:q AS text) IS NULL OR lower(p.name) LIKE :q)""".formatted(where, where);
        var total = jdbc.sql("SELECT count(*) FROM (" + sql + ") t");
        var list = jdbc.sql(sql + " ORDER BY p.name, p.id LIMIT :lim OFFSET :off");
        if (scope != null) {
            total = total.param("b", scope);
            list = list.param("b", scope);
        }
        long n = total.param("q", search).query(Long.class).single();
        List<MarkCodeStockRow> items = list.param("q", search).param("lim", size).param("off", (long) page * size)
                .query((rs, i) -> {
                    long stock = rs.getLong("stock_qty");
                    long codes = rs.getLong("codes");
                    return new MarkCodeStockRow(rs.getLong("id"), rs.getString("name"), stock, codes, stock - codes);
                })
                .list();
        return new MarkCodeStockPage(items, n);
    }
}
