package uz.yuzplus.inventory.marking;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
 * MK1: kirim hujjatiga markirovka kodlarini qoʻshish (skaner yoki taʼminotchi fayli), olib tashlash va «qoldiq ↔ kodlar»
 * solishtiruvi.
 *
 * <p>Tekshiruv tartibi: format (GS1, faqat dona kodi — quti SSCC MK3 da) → takror (kompaniya ichida, bekor qilinmagan kodlar) →
 * mahsulot (GTIN kirim qatorlaridagi mahsulotniki, mahsulot «Markirovka majburiy») → partiya (kodda boʻlsa) → mahsulot boʻyicha
 * kodlar soni kirim miqdoridan oshmaydi. Kirim holati: faqat qabul qilingan va oʻtkazilgan (qoralama qatorlari hali oʻzgaradi,
 * bekor qilinganiga — yoʻq). Qoldiqqa tegmaydi.
 *
 * <p>Fayl importi: mahsulot shtrix-kodlari, mavjud kodlar soni va takrorlar bir marta oʻqiladi; har kodga bitta SQL (kod + jurnal).
 */
@Service
class ReceiptMarkingCodes {

    static final String DOC_RECEIPT = MarkingCodes.DOC_RECEIPT;

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final MarkingCodes markingCodes;

    ReceiptMarkingCodes(JdbcClient jdbc, AuditLog audit, MarkingCodes markingCodes) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.markingCodes = markingCodes;
    }

    record Head(long id, String number, long branchId, String status) {}

    /**
     * Kirim qatori (mahsulot boʻyicha birlashtirilmagan). {@code qty} — kod sigʻimi (kelgan yaroqli + bonus); {@code paidQty} —
     * asosiy partiyadagi yaroqli dona, {@code bonusQty} — aksiya bonusi («-B» partiya, {@code bonusBatchId}). Bonus balans
     * hisobidan kirimda bonus partiya alohida emas — hammasi {@code batchId} da.
     */
    record Line(int lineNo, long productId, String productName, String batchNumber, Long batchId, long qty, boolean marked, long paidQty,
            Long bonusBatchId, long bonusQty) {

        /** Asosiy partiya sigʻimi: bonus partiya boʻlmasa, bonus donalari ham shu partiyada. */
        long paidCapacity() {
            return bonusBatchId == null ? paidQty + bonusQty : paidQty;
        }

        /** Bonus («-B») partiya sigʻimi. */
        long bonusCapacity() {
            return bonusBatchId == null ? 0 : bonusQty;
        }
    }

    /** Kod bogʻlanadigan partiya va uning sigʻimi. */
    record Slot(Long batchId, long capacity) {}

    /**
     * Kod qaysi partiyaga bogʻlanadi (MK1: bonus donalar kodi bonus partiyaga). Bonus va pullik dona kodi bir xil (bitta taʼminotchi
     * partiyasi), shuning uchun sigʻim boʻyicha: avval mos qatorlarning asosiy partiyalari, toʻlgach — bonus («-B») partiyalari
     * (kirim qatorlari tartibida). Har partiyada kodlar soni uning donalaridan oshmaydi. {@code have} — partiya boʻyicha mavjud kodlar
     * (kalit {@link #batchKey}). Boʻsh — joy yoʻq.
     */
    static Optional<Slot> pickSlot(List<Line> lines, Map<Long, Long> have) {
        List<Slot> slots = new ArrayList<>();
        for (Line l : lines) {
            slots.add(new Slot(l.batchId(), l.paidCapacity()));
        }
        for (Line l : lines) {
            if (l.bonusCapacity() > 0) {
                slots.add(new Slot(l.bonusBatchId(), l.bonusCapacity()));
            }
        }
        for (Slot s : slots) {
            if (s.capacity() > 0 && have.getOrDefault(batchKey(s.batchId()), 0L) < s.capacity()) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    /** Partiya kaliti ({@code null} partiya — 0; partiya id lari musbat). */
    static long batchKey(Long batchId) {
        return batchId == null ? 0L : batchId;
    }

    /** Kirimni oʻqish (filial doirasi). Topilmasa yoki filial ochiq boʻlmasa — boʻsh. */
    Optional<Head> head(Actor actor, long receiptId, boolean lock) {
        return jdbc.sql("SELECT id, number, branch_id, status FROM receipt WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", receiptId)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("status")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()));
    }

    /** Kod qoʻshish mumkin boʻlgan kirim: qabul qilingan yoki oʻtkazilgan. */
    private Head writable(Actor actor, long receiptId) {
        return checkWritable(head(actor, receiptId, true));
    }

    /**
     * Fayl oʻqilishidan OLDIN (qulfsiz): kirim mavjud, filiali ochiq va kod qoʻshiladigan holatda. Saqlashda {@link #addFile}
     * qulf bilan qayta tekshiradi.
     */
    @Transactional(readOnly = true)
    void requireWritable(Actor actor, long receiptId) {
        checkWritable(head(actor, receiptId, false));
    }

    private static Head checkWritable(Optional<Head> head) {
        Head h = head.orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if ("CANCELLED".equals(h.status())) {
            throw YuzplusException.conflict("markingCodes.receiptCancelled");
        }
        if ("DRAFT".equals(h.status())) {
            throw YuzplusException.conflict("markingCodes.receiptDraft");
        }
        return h;
    }

    List<Line> lines(long receiptId) {
        return jdbc.sql("""
                SELECT l.line_no, l.product_id, p.name, p.marked, l.batch_number, l.batch_id, l.bonus_batch_id, l.bonus_qty,
                       coalesce(l.received_qty, l.qty) AS paid
                FROM receipt_line l JOIN product p ON p.id = l.product_id WHERE l.receipt_id = :r ORDER BY l.line_no""")
                .param("r", receiptId)
                .query((rs, n) -> new Line(rs.getInt("line_no"), rs.getLong("product_id"), rs.getString("name"), rs.getString("batch_number"),
                        rs.getObject("batch_id", Long.class), rs.getLong("paid") + rs.getLong("bonus_qty"), rs.getBoolean("marked"),
                        rs.getLong("paid"), rs.getObject("bonus_batch_id", Long.class), rs.getLong("bonus_qty")))
                .list();
    }

    /**
     * Bir soʻrov davomidagi holat (bir marta oʻqiladi): GTIN → mahsulot (kirim qatorlari tartibida birinchisi), mahsulot boʻyicha
     * kiritilgan kodlar soni va soʻralgan kodlardan reyestrda borlari (kalit — GTIN + seriya → koʻrsatiladigan kirim raqami).
     */
    private final class Ctx {
        final Head head;
        final Map<Long, List<Line>> byProduct = new LinkedHashMap<>();
        final Map<String, Long> gtinProduct = new HashMap<>();
        final Map<Long, Long> have = new HashMap<>();
        /** Partiya boʻyicha kiritilgan kodlar (kalit — {@link #batchKey}). */
        final Map<Long, Long> haveBatch = new HashMap<>();
        final Map<String, String> used = new HashMap<>();

        Ctx(Actor actor, Head head, List<String> raws) {
            this.head = head;
            for (Line l : lines(head.id())) {
                byProduct.computeIfAbsent(l.productId(), k -> new ArrayList<>()).add(l);
            }
            if (!byProduct.isEmpty()) {
                Map<Long, List<String>> barcodes = new HashMap<>();
                jdbc.sql("SELECT product_id, barcode FROM product_barcode WHERE product_id IN (:ps) ORDER BY id")
                        .param("ps", List.copyOf(byProduct.keySet()))
                        .query((rs, n) -> barcodes.computeIfAbsent(rs.getLong("product_id"), k -> new ArrayList<>()).add(rs.getString("barcode")))
                        .list();
                for (Long p : byProduct.keySet()) {
                    for (String bc : barcodes.getOrDefault(p, List.of())) {
                        Gs1Code.gtin14(bc).ifPresent(g -> gtinProduct.putIfAbsent(g, p));
                    }
                }
            }
            jdbc.sql("SELECT product_id, count(*) AS n FROM marking_code WHERE receipt_id = :r AND status <> 'VOID' GROUP BY product_id")
                    .param("r", head.id())
                    .query((rs, n) -> have.put(rs.getLong("product_id"), rs.getLong("n")))
                    .list();
            jdbc.sql("SELECT batch_id, count(*) AS n FROM marking_code WHERE receipt_id = :r AND status <> 'VOID' GROUP BY batch_id")
                    .param("r", head.id())
                    .query((rs, n) -> haveBatch.put(batchKey(rs.getObject("batch_id", Long.class)), rs.getLong("n")))
                    .list();
            List<String> keys = new ArrayList<>();
            for (String raw : raws) {
                if (Gs1Code.parse(raw) instanceof Gs1Code.Ok ok && ok.code().gtin() != null && ok.code().serial() != null
                        && ok.code().serial().indexOf('\n') < 0) {
                    keys.add(ok.code().gtin() + ok.code().serial());
                }
            }
            if (!keys.isEmpty()) {
                // Bitta soʻrov: 14 belgi GTIN + seriya (seriyada yangi qator boʻlmaydi — GS1 belgilar toʻplami)
                jdbc.sql("""
                        SELECT m.gtin, m.serial, m.branch_id, r.number FROM marking_code m JOIN receipt r ON r.id = m.receipt_id
                        JOIN (SELECT CAST(left(k, 14) AS char(14)) AS g, substr(k, 15) AS s
                              FROM unnest(string_to_array(:keys, E'\\n')) AS k) x ON m.gtin = x.g AND m.serial = x.s
                        WHERE m.status <> 'VOID'""")
                        .param("keys", String.join("\n", keys))
                        .query((rs, n) -> used.put(rs.getString("gtin") + rs.getString("serial"),
                                actor.canAccessBranch(rs.getLong("branch_id")) ? rs.getString("number") : "—"))
                        .list();
            }
        }
    }

    /** Qoʻshilgan kod. */
    record MarkCodeAdded(long id, String code, long productId, String productName) {}

    /** Skaner: bitta kod; xato — 4xx (birinchi sabab). */
    @Transactional
    MarkCodeAdded addOne(Actor actor, long receiptId, String raw) {
        Head h = writable(actor, receiptId);
        markingCodes.lockUncodedForReceipt(receiptId);
        Pending p = check(new Ctx(actor, h, List.of(raw)), raw);
        long id = write(actor, h, p, "SCAN").orElseThrow(() -> YuzplusException.conflict("markingCodes.duplicate", "—"));
        MarkCodeAdded a = new MarkCodeAdded(id, p.human(), p.productId(), p.line().productName());
        audit.record(AuditEntry.of("receipt.markCodeAdd", "receipt", receiptId).change(null, Map.of("code", a.code())));
        return a;
    }

    /** Fayldagi bitta kod natijasi: qoʻshildi yoki xato kaliti (butun fayl yiqilmaydi). */
    record Outcome(int row, String code, boolean ok, String productName, String errorCode, Object[] errorArgs) {}

    /**
     * Fayl: har kod alohida tekshiriladi (xotirada, oldindan oʻqilgan maʼlumot bilan, fayl tartibida — qaysi kod sigʻishi shu
     * tartibda aniqlanadi); mos kelganlari saqlanadi, qolgani xato roʻyxatida. Fayl ichidagi takror ham «takror». Yozish — GTIN +
     * seriya tartibida: bir xil kodlarni turli tartibda yuklayotgan ikki soʻrov bir-birini kutib qolmaydi.
     */
    @Transactional
    List<Outcome> addFile(Actor actor, long receiptId, List<MarkCodeFile.FileCode> codes) {
        Head h = writable(actor, receiptId);
        markingCodes.lockUncodedForReceipt(receiptId);
        Ctx ctx = new Ctx(actor, h, codes.stream().map(MarkCodeFile.FileCode::code).toList());
        Outcome[] out = new Outcome[codes.size()];
        List<Integer> accepted = new ArrayList<>();
        Pending[] pending = new Pending[codes.size()];
        for (int i = 0; i < codes.size(); i++) {
            MarkCodeFile.FileCode fc = codes.get(i);
            try {
                pending[i] = check(ctx, fc.code());
                accepted.add(i);
            } catch (YuzplusException e) {
                out[i] = new Outcome(fc.row(), Gs1Code.visibleGs(fc.code()), false, null, e.code(), e.args());
            }
        }
        accepted.sort(Comparator.comparing(i -> pending[i].key()));
        for (int i : accepted) {
            Pending p = pending[i];
            int row = codes.get(i).row();
            out[i] = write(actor, h, p, "FILE").isPresent()
                    ? new Outcome(row, p.human(), true, p.line().productName(), null, null)
                    // Parallel qoʻshish: shu daqiqada boshqa soʻrov qoʻshdi
                    : new Outcome(row, p.human(), false, null, "markingCodes.duplicate", new Object[] {"—"});
        }
        List<Outcome> list = List.of(out);
        long ok = list.stream().filter(Outcome::ok).count();
        audit.record(AuditEntry.of("receipt.markCodeImport", "receipt", receiptId)
                .change(null, Map.of("accepted", ok, "rejected", list.size() - ok)));
        return list;
    }

    /** Tekshiruvdan oʻtgan, hali yozilmagan kod. {@code key} — GTIN + seriya (yozish tartibi). */
    private record Pending(Gs1Code code, String key, long productId, Line line, Long batchId, String human) {}

    /** Tekshiruv xotirada (ctx); muvaffaqiyatda ctx yangilanadi (keyingi kodlar uchun soni va takror). */
    private Pending check(Ctx ctx, String raw) {
        Head h = ctx.head;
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
        String key = code.gtin() + code.serial();
        String usedIn = ctx.used.get(key);
        if (usedIn != null) {
            throw YuzplusException.conflict("markingCodes.duplicate", usedIn);
        }
        // Mahsulot: kodning GTIN i kirim qatoridagi mahsulot shtrix-kodlaridan biri
        Long productId = ctx.gtinProduct.get(code.gtin());
        if (productId == null) {
            throw YuzplusException.conflict("markingCodes.productMismatch", code.gtin());
        }
        List<Line> pl = ctx.byProduct.get(productId);
        Line line = pl.getFirst();
        if (!line.marked()) {
            throw YuzplusException.conflict("markingCodes.notMarked", line.productName());
        }
        List<Line> candidates = code.batch() == null ? pl : pl.stream().filter(l -> sameBatch(l.batchNumber(), code.batch())).toList();
        if (code.batch() != null) {
            if (candidates.isEmpty()) {
                throw YuzplusException.conflict("markingCodes.batchMismatch", code.batch(),
                        String.join(", ", pl.stream().map(Line::batchNumber).distinct().toList()));
            }
            line = candidates.getFirst();
        }
        long capacity = pl.stream().mapToLong(Line::qty).sum();
        long have = ctx.have.getOrDefault(productId, 0L);
        if (have >= capacity) {
            throw YuzplusException.conflict("markingCodes.full", line.productName(), capacity);
        }
        // Partiya: asosiy partiya toʻlgach — bonus («-B») partiya; kodda partiya boʻlsa — faqat shu partiya qatorlari
        Slot slot = pickSlot(candidates, ctx.haveBatch).orElseThrow(() -> YuzplusException.conflict("markingCodes.full",
                ctx.byProduct.get(productId).getFirst().productName(), candidates.stream().mapToLong(Line::qty).sum()));
        ctx.have.merge(productId, 1L, Long::sum);
        ctx.haveBatch.merge(batchKey(slot.batchId()), 1L, Long::sum);
        ctx.used.put(key, h.number());
        return new Pending(code, key, productId, line, slot.batchId(), code.humanReadable());
    }

    /** Yozish — bitta SQL (kod + jurnal). Boʻsh — kod shu daqiqada boshqa soʻrovda qoʻshilgan. */
    private Optional<Long> write(Actor actor, Head h, Pending p, String source) {
        return jdbc.sql("""
                WITH ins AS (
                    INSERT INTO marking_code (gtin, serial, raw, product_id, batch_id, branch_id, receipt_id, source, created_by)
                    VALUES (:g, :s, :raw, :p, :b, :br, :r, :src, :by)
                    ON CONFLICT (gtin, serial) WHERE status <> 'VOID' DO NOTHING RETURNING id)
                INSERT INTO marking_code_event (code_id, from_status, to_status, doc_type, doc_id, doc_number, employee_id)
                SELECT id, NULL, :t, :dt, :r, :dn, :by FROM ins RETURNING code_id""")
                .param("g", p.code().gtin()).param("s", p.code().serial()).param("raw", truncate(p.human(), 300)).param("p", p.productId())
                .param("b", p.batchId()).param("br", h.branchId()).param("r", h.id()).param("src", source)
                .param("by", actor.employeeId()).param("t", MarkingCodes.Status.IN_STOCK.name()).param("dt", DOC_RECEIPT)
                .param("dn", h.number())
                .query(Long.class).optional();
    }

    /**
     * Qabul qilingan yoki oʻtkazilgan kirimdan notoʻgʻri kodni sabab bilan olib tashlash: kod «Bekor qilingan» (tarixda qoladi,
     * jurnal va audit yoziladi), qayta kiritiladi. Faqat «Omborda» holatidagi kod (zaxirada yoki chiqib ketgani — yoʻq). Reyestr
     * qoldiq jurnali emas: oʻtkazilgan kirimda ham qoldiqqa tegilmaydi.
     */
    @Transactional
    void remove(Actor actor, long receiptId, long codeId, String reason) {
        Head h = writable(actor, receiptId);
        markingCodes.lockUncodedForReceipt(receiptId);
        String status = jdbc.sql("SELECT status FROM marking_code WHERE id = :c AND receipt_id = :r AND status <> 'VOID' FOR UPDATE")
                .param("c", codeId).param("r", receiptId).query(String.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (!MarkingCodes.Status.IN_STOCK.name().equals(status)) {
            throw YuzplusException.conflict("markingCodes.notRemovable");
        }
        String why = reason.strip();
        jdbc.sql("UPDATE marking_code SET status = 'VOID', updated_at = now(), version = version + 1 WHERE id = :c")
                .param("c", codeId).update();
        jdbc.sql("""
                INSERT INTO marking_code_event (code_id, from_status, to_status, doc_type, doc_id, doc_number, reason, employee_id)
                VALUES (:c, :f, 'VOID', :dt, :d, :dn, :why, :e)""")
                .param("c", codeId).param("f", status).param("dt", DOC_RECEIPT).param("d", receiptId).param("dn", h.number())
                .param("why", truncate(why, 500)).param("e", actor.employeeId()).update();
        audit.record(AuditEntry.of("receipt.markCodeRemove", "receipt", receiptId).change(null, Map.of("codeId", codeId)).withReason(why));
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

    /** LIKE naqshi uchun {@code \}, {@code %}, {@code _} ekranlanadi ({@code ESCAPE '\'}). */
    static String likeContains(String q) {
        String s = truncate(q.strip(), 300).toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + s + "%";
    }

    /**
     * Kod boʻyicha qidiruv naqshi: skanerlangan toʻliq dona kodi — GTIN + seriya (partiya/muddat qismidan qatʼi nazar), aks holda
     * yozilgan matn (kodning bir qismi, GTIN yoki seriya). Boʻsh — null.
     */
    static String codeSearch(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        if (Gs1Code.parse(q.strip()) instanceof Gs1Code.Ok ok && ok.code().kind() != Gs1Code.Kind.AGGREGATE && ok.code().gtin() != null
                && ok.code().serial() != null) {
            return likeContains(ok.code().gtin() + ok.code().serial());
        }
        return likeContains(q.replace("\u001d", ""));
    }

    /** Roʻyxatdagi kod. */
    record ReceiptMarkCode(long id, String code, String gtin, String serial, long productId, String productName, String batch, MarkingCodes.Status status,
            String source, String orderNumber, String createdBy, Instant createdAt) {}

    /** Mahsulot boʻyicha: kirim miqdori va kiritilgan kodlar. */
    record ReceiptMarkProduct(long productId, String productName, long qty, long codes) {}

    /**
     * {@code total} — filtr boʻyicha kodlar soni (sahifalash uchun); {@code products} — filtrsiz, butun kirim boʻyicha.
     */
    record ReceiptMarkCodes(List<ReceiptMarkProduct> products, List<ReceiptMarkCode> codes, long total) {}

    /**
     * Kirim kodlari (bekor qilinganlari hisobga olinmaydi va koʻrsatilmaydi), oxirgisi birinchi, sahifalab. {@code q} — kod (toʻliq
     * matn, GTIN yoki seriya) boʻyicha qidiruv; {@code status} — holat filtri (VOID — boʻsh roʻyxat).
     */
    @Transactional(readOnly = true)
    ReceiptMarkCodes view(Actor actor, long receiptId, int page, int size, String q, MarkingCodes.Status status) {
        head(actor, receiptId, false).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Map<Long, long[]> qty = new LinkedHashMap<>();
        Map<Long, String> names = new LinkedHashMap<>();
        for (Line l : lines(receiptId)) {
            qty.computeIfAbsent(l.productId(), k -> new long[2])[0] += l.qty();
            names.putIfAbsent(l.productId(), l.productName());
        }
        jdbc.sql("SELECT product_id, count(*) AS n FROM marking_code WHERE receipt_id = :r AND status <> 'VOID' GROUP BY product_id")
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
        String search = codeSearch(q);
        String st = status == null ? null : status.name();
        String where = """
                m.receipt_id = :r AND m.status <> 'VOID' AND (CAST(:st AS text) IS NULL OR m.status = :st)
                  AND (CAST(:q AS text) IS NULL OR lower(m.raw) LIKE :q ESCAPE '\\' OR lower(m.gtin || m.serial) LIKE :q ESCAPE '\\')""";
        long total = jdbc.sql("SELECT count(*) FROM marking_code m WHERE " + where)
                .param("r", receiptId).param("st", st).param("q", search)
                .query(Long.class).single();
        List<ReceiptMarkCode> codes = jdbc.sql("""
                SELECT m.id, m.raw, m.gtin, m.serial, m.product_id, p.name AS product, b.number AS batch, m.status, m.source,
                       o.number AS order_number, e.full_name AS created_by, m.created_at
                FROM marking_code m JOIN product p ON p.id = m.product_id JOIN employee e ON e.id = m.created_by
                LEFT JOIN batch b ON b.id = m.batch_id LEFT JOIN sales_order o ON o.id = m.order_id
                WHERE""" + " " + where + " ORDER BY m.id DESC LIMIT :lim OFFSET :off")
                .param("r", receiptId).param("st", st).param("q", search).param("lim", size).param("off", (long) page * size)
                .query((rs, n) -> new ReceiptMarkCode(rs.getLong("id"), rs.getString("raw"), rs.getString("gtin"), rs.getString("serial"),
                        rs.getLong("product_id"), rs.getString("product"), rs.getString("batch"), MarkingCodes.Status.valueOf(rs.getString("status")), rs.getString("source"),
                        rs.getString("order_number"), rs.getString("created_by"), instant(rs.getTimestamp("created_at"))))
                .list();
        return new ReceiptMarkCodes(products, codes, total);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    /**
     * Mahsulot boʻyicha «qoldiq ↔ kodlar»: filial doirasi. codesInStock — «Omborda» yoki «Zaxirada»; codesMarked — markirovkada
     * buyurtmaga bogʻlangan, lekin buyurtma hali sotilmagan (tovar joʻnatish zonasida, qoldiqda turibdi); farq = qoldiq − ikkalasi
     * («kodsiz qoldiq», manfiy emas).
     */
    record MarkCodeStockRow(long productId, String productName, long stockQty, long codesInStock, long codesMarked, long withoutCodes) {}

    record MarkCodeStockPage(List<MarkCodeStockRow> items, long total) {}

    /**
     * Filial: barcha filiallarga ruxsati bor xodim — soʻralgani (yoʻq — hammasi); qolganlar — soʻralgan filial (ruxsati boʻlsa) yoki
     * oʻz filiali.
     */
    @Transactional(readOnly = true)
    MarkCodeStockPage stock(Actor actor, Long branchId, String q, int page, int size) {
        Long scope = branchId;
        if (!actor.allBranches()) {
            if (branchId != null && !actor.canAccessBranch(branchId)) {
                throw YuzplusException.forbidden("auth.forbidden");
            }
            scope = branchId != null ? branchId : (actor.branchId() == null ? -1L : actor.branchId());
        }
        String codesWhere = (scope == null ? "" : " AND m.branch_id = :b");
        String stockWhere = (scope == null ? "" : " AND branch_id = :b");
        String search = q == null || q.isBlank() ? null : likeContains(q);
        // Kod boʻyicha ham (kamida 6 belgi — qisqa matn dori nomi deb olinadi)
        String code = q == null || q.strip().length() < 6 ? null : codeSearch(q);
        // Mijozga chiqqan kod sotuv oʻtkazilguncha tovar bilan birga qoldiqda (joʻnatish zonasida) — qoldiq tomonda hisoblanadi.
        // Bekor qilingan sotuv («Yetkazilmadi») — tovar omborga qabul qilingach yana qoldiq tomonda (yoʻlda qaytayotgani — yoʻq).
        String sql = """
                WITH codes AS (SELECT m.product_id,
                                      count(*) FILTER (WHERE m.status IN ('IN_STOCK', 'RESERVED')) AS n,
                                      count(*) FILTER (WHERE m.status = 'SHIPPED_CUSTOMER' AND m.order_id IS NOT NULL
                                          AND NOT EXISTS (SELECT 1 FROM sale s WHERE s.order_id = m.order_id AND s.status = 'POSTED')
                                          AND NOT EXISTS (SELECT 1 FROM sales_return_pending rp
                                                          WHERE rp.order_id = m.order_id AND rp.received_at IS NULL)) AS marked
                               FROM marking_code m WHERE m.status <> 'VOID'%s GROUP BY m.product_id),
                     stock AS (SELECT product_id, sum(qty) AS n FROM stock_balance WHERE product_id IN (SELECT product_id FROM codes)%s
                               GROUP BY product_id)
                SELECT p.id, p.name, coalesce(s.n, 0) AS stock_qty, c.n AS codes, c.marked
                FROM codes c JOIN product p ON p.id = c.product_id LEFT JOIN stock s ON s.product_id = c.product_id
                WHERE (CAST(:q AS text) IS NULL OR lower(p.name) LIKE :q ESCAPE '\\'
                       OR (CAST(:code AS text) IS NOT NULL AND EXISTS (SELECT 1 FROM marking_code mc WHERE mc.product_id = p.id
                           AND mc.status <> 'VOID'%s AND (lower(mc.raw) LIKE :code ESCAPE '\\' OR lower(mc.gtin || mc.serial) LIKE :code ESCAPE '\\'))))"""
                .formatted(codesWhere, stockWhere, codesWhere.replace("m.", "mc."));
        var total = jdbc.sql("SELECT count(*) FROM (" + sql + ") t");
        var list = jdbc.sql(sql + " ORDER BY p.name, p.id LIMIT :lim OFFSET :off");
        if (scope != null) {
            total = total.param("b", scope);
            list = list.param("b", scope);
        }
        long n = total.param("q", search).param("code", code).query(Long.class).single();
        List<MarkCodeStockRow> items = list.param("q", search).param("code", code).param("lim", size).param("off", (long) page * size)
                .query((rs, i) -> {
                    long stock = rs.getLong("stock_qty");
                    long codes = rs.getLong("codes");
                    long marked = rs.getLong("marked");
                    return new MarkCodeStockRow(rs.getLong("id"), rs.getString("name"), stock, codes, marked, Math.max(stock - codes - marked, 0));
                })
                .list();
        return new MarkCodeStockPage(items, n);
    }
}
