package uz.yuzplus.inventory.certificate;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateBatchCard;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateBatchOption;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateCounts;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateHistoryRow;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateInfo;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateOption;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateOptions;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificatePage;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateProduct;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateRow;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateStatus;
import uz.yuzplus.inventory.certificate.CertificateModels.CertificateTab;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.file.FileSignatures;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.text.SearchText;

/**
 * SERT: dori partiyalarining sertifikatlari. Roʻyxat manbai — {@code batch} + {@code stock_balance} (kirim, boshlangʻich qoldiq va
 * koʻchish ustasi bitta partiya jadvaliga yozadi). Partiya va qoldiq — filial doirasida, sertifikat — butun kompaniyaga.
 * Partiyada bitta amaldagi sertifikat; almashtirilgani tarixda. Savdo, pul va qoldiqqa taʼsiri yoʻq.
 */
@Service
class Certificates {

    static final int MAX_BYTES = 10 * 1024 * 1024;
    static final int MAX_BATCHES = 50;
    static final int NEAR_DAYS = 30;
    /** Bitta partiyada tarixga oʻtgan sertifikatlar soni (har fayl 10 MB gacha — baza cheksiz oʻsmasin). */
    static final int MAX_HISTORY = 20;
    private static final LocalDate MAX_DATE = LocalDate.of(2100, 12, 31);
    private static final int NUMBER_MAX = 64;
    private static final int ISSUER_MAX = 200;
    private static final int FILE_NAME_MAX = 200;
    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final List<String> TYPES = List.of(FileSignatures.PDF, FileSignatures.JPEG, FileSignatures.PNG);

    /**
     * {@code o} — bonus partiya {@code b} ning asl partiyasi: shu kirim qatoridan yoki shu dorining bir xil raqamli («-B» siz) amaldagi
     * partiyasi.
     */
    private static final String SAME_LINE = "(o.source_type = 'KR' AND b.source_type = 'KR' AND o.source_id = b.source_id)";
    private static final String ORIGINAL = " (b.bonus AND NOT o.bonus AND o.product_id = b.product_id AND (" + SAME_LINE
            + " OR b.number_key IN (o.number_key || '-B', o.number_key)) AND" + live("o") + ") ";

    /**
     * Partiya {@code b} ning amaldagi sertifikati: bonus boʻlsa — avval asl partiyaniki, boʻlmasa oʻziniki. Asl partiya faqat bonus
     * qatorlar uchun qidiriladi (oddiy partiya — indeks boʻyicha bitta oʻqish).
     */
    private static final String CURRENT = " LEFT JOIN batch_certificate own ON own.batch_id = b.id AND own.replaced_at IS NULL"
            + " LEFT JOIN LATERAL (SELECT bc.certificate_id FROM batch o JOIN batch_certificate bc ON bc.batch_id = o.id AND bc.replaced_at IS NULL"
            + " WHERE" + ORIGINAL + " ORDER BY coalesce(" + SAME_LINE + ", false) DESC, bc.id DESC LIMIT 1) orig ON b.bonus"
            + " LEFT JOIN product_certificate c ON c.id = coalesce(orig.certificate_id, own.certificate_id)"
            + " LEFT JOIN employee ce ON ce.id = c.created_by ";

    private static final String STATUS = " CASE WHEN c.id IS NULL THEN 'NONE' WHEN c.valid_until < :today THEN 'EXPIRED'"
            + " WHEN c.valid_until <= :near THEN 'EXPIRING' ELSE 'OK' END ";

    /** Sertifikat ustunlari (fayl mazmunisiz). */
    private static final String INFO = " c.id AS cert_id, c.number AS cert_number, c.issuer, c.issued_on, c.valid_until, c.file_name,"
            + " c.content_type, c.size_bytes, c.created_at AS cert_at, ce.full_name AS cert_by ";

    /**
     * Partiya {@code b} amalda: manba hujjati (kirim yoki BQ) bekor qilinmagan. Bekor qilishda qoldiq qaytadi, partiya va nol qoldiq
     * qatori esa qoladi — qayta oʻtkazilgan BQ shu raqamli yangi partiya yaratadi va eski partiya roʻyxatda takror chiqardi.
     */
    private static String live(String b) {
        return " NOT EXISTS (SELECT 1 FROM receipt_line xl JOIN receipt xr ON xr.id = xl.receipt_id WHERE " + b + ".source_type = 'KR'"
                + " AND xl.id = " + b + ".source_id AND xr.status = 'CANCELLED') AND NOT EXISTS (SELECT 1 FROM opening_balance xo WHERE "
                + b + ".source_type = 'BQ' AND xo.id = " + b + ".source_id AND xo.status = 'CANCELLED') ";
    }

    record ListFilter(CertificateTab tab, boolean inStock, Long branchId, List<Long> warehouseId, List<Long> supplierId, String q,
            int nearDays, int page, int size) {}

    record Upload(Long productId, List<Long> batchIds, String number, String issuer, LocalDate issuedOn, LocalDate validUntil,
            String fileName, byte[] data) {}

    record CertificateFile(String contentType, String fileName, byte[] data) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Clock clock;

    Certificates(JdbcClient jdbc, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(TASHKENT));
    }

    /** Filial doirasi ({@code s} — stock_balance): xodim faqat oʻz filiali omborlariga kirgan partiyalarni koʻradi. */
    private static String scope(Actor actor, Long branchId, Map<String, Object> params) {
        StringBuilder w = new StringBuilder(" true ");
        if (!actor.allBranches()) {
            w.append(" AND s.branch_id = :own");
            params.put("own", actor.branchId() == null ? -1L : actor.branchId());
        }
        if (branchId != null) {
            w.append(" AND s.branch_id = :branch");
            params.put("branch", branchId);
        }
        return w.toString();
    }

    /** Partiya qatorlari ({@code r}): qoldiq, hujjat, yetkazib beruvchi, amaldagi sertifikat va holati. */
    private String rows(String stockWhere, boolean inStock, String where, Map<String, Object> params, int nearDays) {
        LocalDate today = today();
        params.put("today", today);
        params.put("near", today.plusDays(nearDays));
        return "WITH st AS (SELECT s.batch_id, sum(s.qty) AS qty FROM stock_balance s WHERE " + stockWhere
                + (inStock ? " AND s.qty > 0" : "") + " GROUP BY s.batch_id), r AS (SELECT b.id AS batch_id, p.id AS product_id, p.code, p.name,"
                + " b.number AS batch_number, b.bonus, b.expiry_date, b.source_type, st.qty, coalesce(rc.id, ob.id) AS doc_id,"
                + " coalesce(rc.number, ob.number) AS doc_number, coalesce(rc.receipt_date, ob.cutoff_date) AS doc_date, cp.name AS supplier,"
                + STATUS + " AS status," + INFO
                + " FROM st JOIN batch b ON b.id = st.batch_id JOIN product p ON p.id = b.product_id"
                + " LEFT JOIN receipt_line rl ON b.source_type = 'KR' AND rl.id = b.source_id LEFT JOIN receipt rc ON rc.id = rl.receipt_id"
                + " LEFT JOIN opening_balance ob ON b.source_type = 'BQ' AND ob.id = b.source_id"
                + " LEFT JOIN counterparty cp ON cp.id = rc.supplier_id " + CURRENT
                + " WHERE coalesce(rc.status, ob.status, '') <> 'CANCELLED'" + where + ") ";
    }

    @Transactional(readOnly = true)
    CertificatePage list(Actor actor, ListFilter f) {
        Map<String, Object> params = new HashMap<>();
        String stock = scope(actor, f.branchId(), params);
        if (f.warehouseId() != null && !f.warehouseId().isEmpty()) {
            stock += " AND s.warehouse_id IN (:wh)";
            params.put("wh", f.warehouseId());
        }
        StringBuilder w = new StringBuilder();
        if (f.supplierId() != null && !f.supplierId().isEmpty()) {
            w.append(" AND (rc.supplier_id IN (:sup)").append(f.supplierId().contains(0L) ? " OR rc.supplier_id IS NULL)" : ")");
            params.put("sup", f.supplierId());
        }
        search(f.q(), "b.number ILIKE :num ESCAPE '\\' OR c.number ILIKE :num ESCAPE '\\'", w, params);
        String cte = rows(stock, f.inStock(), w.toString(), params, Math.clamp(f.nearDays(), 1, 365));
        CertificateCounts counts = jdbc.sql(cte + """
                SELECT count(*) AS "all", count(*) FILTER (WHERE status = 'NONE') AS none, count(*) FILTER (WHERE status = 'EXPIRING') AS expiring,
                       count(*) FILTER (WHERE status = 'EXPIRED') AS expired, count(*) FILTER (WHERE status = 'OK') AS ok FROM r""")
                .params(params)
                .query((rs, n) -> new CertificateCounts(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)))
                .single();
        CertificateTab tab = f.tab() == null ? CertificateTab.ALL : f.tab();
        long total = switch (tab) {
            case ALL -> counts.all();
            case NONE -> counts.none();
            case EXPIRING -> counts.expiring();
            case EXPIRED -> counts.expired();
            case OK -> counts.ok();
        };
        int page = Math.max(f.page(), 0);
        int size = Math.clamp(f.size(), 1, 200);
        List<CertificateRow> items = jdbc.sql(cte + "SELECT r.* FROM r" + (tab == CertificateTab.ALL ? "" : " WHERE status = :tab")
                        + " ORDER BY CASE status WHEN 'NONE' THEN 0 WHEN 'EXPIRED' THEN 1 WHEN 'EXPIRING' THEN 2 ELSE 3 END,"
                        + " doc_date DESC NULLS LAST, batch_id DESC LIMIT :l OFFSET :o")
                .params(params)
                .param("tab", tab.name())
                .param("l", size)
                .param("o", (long) page * size)
                .query((rs, n) -> row(rs))
                .list();
        return new CertificatePage(items, total, page, size, counts);
    }

    /** Qidiruv: dori (nomi, kodi — lotin/kirill) yoki {@code numbers} (partiya, sertifikat raqami). */
    private static void search(String query, String numbers, StringBuilder w, Map<String, Object> params) {
        // Boshqaruv belgilari (masalan, NUL) bazaga bormasin
        String q = query == null ? "" : query.replaceAll("\\p{C}", " ").strip();
        String nq = SearchText.normalize(q);
        if (nq.isEmpty()) {
            return;
        }
        w.append(" AND (").append(numbers == null ? "" : numbers + " OR ").append("p.code = :exact OR (true");
        String[] parts = nq.split(" ");
        for (int i = 0; i < parts.length && i < 8; i++) {
            w.append(" AND p.search_text LIKE :w").append(i).append(" ESCAPE '\\'");
            params.put("w" + i, "%" + SearchText.likeEscape(parts[i]) + "%");
        }
        w.append("))");
        params.put("exact", q.strip());
        if (numbers != null) {
            params.put("num", "%" + SearchText.likeEscape(q.strip()) + "%");
        }
    }

    private CertificateRow row(ResultSet rs) throws SQLException {
        return new CertificateRow(rs.getLong("batch_id"), rs.getLong("product_id"), rs.getString("code"), rs.getString("name"),
                rs.getString("batch_number"), rs.getBoolean("bonus"), rs.getObject("expiry_date", LocalDate.class), rs.getString("source_type"),
                rs.getObject("doc_id", Long.class), rs.getString("doc_number"), rs.getObject("doc_date", LocalDate.class),
                rs.getString("supplier"), rs.getLong("qty"), CertificateStatus.valueOf(rs.getString("status")),
                rs.getObject("cert_id", Long.class) == null ? null : info(rs));
    }

    private CertificateInfo info(ResultSet rs) throws SQLException {
        LocalDate until = rs.getObject("valid_until", LocalDate.class);
        return new CertificateInfo(rs.getLong("cert_id"), rs.getString("cert_number"), rs.getString("issuer"),
                rs.getObject("issued_on", LocalDate.class), until, ChronoUnit.DAYS.between(today(), until), rs.getString("file_name"),
                rs.getString("content_type"), rs.getInt("size_bytes"), rs.getString("cert_by"), rs.getTimestamp("cert_at").toInstant());
    }

    @Transactional(readOnly = true)
    CertificateOptions options(Actor actor, Long branchId) {
        Map<String, Object> params = new HashMap<>();
        String scope = scope(actor, branchId, params);
        List<CertificateOption> warehouses = jdbc.sql("SELECT s.id, s.name FROM warehouse s WHERE s.active AND" + scope + " ORDER BY s.name, s.id")
                .params(params)
                .query((rs, n) -> new CertificateOption(rs.getLong(1), rs.getString(2)))
                .list();
        List<CertificateOption> suppliers = jdbc.sql("""
                SELECT cp.id, cp.name FROM counterparty cp WHERE cp.id IN (
                    SELECT rc.supplier_id FROM stock_balance s JOIN batch b ON b.id = s.batch_id AND b.source_type = 'KR'
                    JOIN receipt_line rl ON rl.id = b.source_id JOIN receipt rc ON rc.id = rl.receipt_id AND rc.status <> 'CANCELLED'
                    WHERE""" + scope + ") ORDER BY cp.name, cp.id")
                .params(params)
                .query((rs, n) -> new CertificateOption(rs.getLong(1), rs.getString(2)))
                .list();
        return new CertificateOptions(warehouses, suppliers);
    }

    @Transactional(readOnly = true)
    List<CertificateProduct> products(Actor actor, String q) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder w = new StringBuilder("EXISTS (SELECT 1 FROM stock_balance s JOIN batch b ON b.id = s.batch_id WHERE s.product_id = p.id AND")
                .append(live("b")).append("AND")
                .append(scope(actor, null, params)).append(")");
        search(q, null, w, params);
        return jdbc.sql("SELECT p.id, p.code, p.name FROM product p WHERE " + w + " ORDER BY lower(p.name), p.id LIMIT 30")
                .params(params)
                .query((rs, n) -> new CertificateProduct(rs.getLong(1), rs.getString(2), rs.getString(3)))
                .list();
    }

    @Transactional(readOnly = true)
    List<CertificateBatchOption> productBatches(Actor actor, long productId) {
        Map<String, Object> params = new HashMap<>();
        String stock = scope(actor, null, params) + " AND s.product_id = :p";
        params.put("p", productId);
        return jdbc.sql(rows(stock, false, "", params, NEAR_DAYS)
                        + "SELECT * FROM r ORDER BY (qty > 0) DESC, doc_date DESC NULLS LAST, batch_id DESC LIMIT 200")
                .params(params)
                .query((rs, n) -> new CertificateBatchOption(rs.getLong("batch_id"), rs.getString("batch_number"), rs.getBoolean("bonus"),
                        rs.getObject("expiry_date", LocalDate.class), rs.getLong("qty"), CertificateStatus.valueOf(rs.getString("status")),
                        rs.getString("cert_number")))
                .list();
    }

    @Transactional(readOnly = true)
    CertificateBatchCard card(Actor actor, long batchId) {
        Map<String, Object> params = new HashMap<>();
        String scope = scope(actor, null, params);
        params.put("b", batchId);
        CertificateRow row = jdbc.sql(rows(scope + " AND s.batch_id = :b", false, "", params, NEAR_DAYS) + "SELECT * FROM r")
                .params(params)
                .query((rs, n) -> row(rs))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        List<String> batches = List.of();
        if (row.certificate() != null) {
            Map<String, Object> p = new HashMap<>();
            String visible = scope(actor, null, p);
            batches = jdbc.sql("SELECT DISTINCT b.number FROM batch_certificate bc JOIN batch b ON b.id = bc.batch_id"
                            + " WHERE bc.certificate_id = :c AND bc.replaced_at IS NULL"
                            + " AND" + live("b") + "AND EXISTS (SELECT 1 FROM stock_balance s WHERE s.batch_id = b.id AND" + visible + ")"
                            + " ORDER BY b.number")
                    .params(p)
                    .param("c", row.certificate().id())
                    .query(String.class)
                    .list();
        }
        List<CertificateHistoryRow> history = jdbc.sql("SELECT bc.replaced_at, re.full_name AS replaced_by_name," + INFO
                        + " FROM batch b JOIN batch o ON o.product_id = b.product_id AND (o.id = b.id OR" + ORIGINAL + ")"
                        + " JOIN batch_certificate bc ON bc.batch_id = o.id AND bc.replaced_at IS NOT NULL"
                        + " JOIN product_certificate c ON c.id = bc.certificate_id JOIN employee ce ON ce.id = c.created_by"
                        + " JOIN employee re ON re.id = bc.replaced_by WHERE b.id = :b ORDER BY bc.replaced_at DESC, bc.id DESC LIMIT 100")
                .param("b", batchId)
                .query((rs, n) -> new CertificateHistoryRow(info(rs), rs.getTimestamp("replaced_at").toInstant(), rs.getString("replaced_by_name")))
                .list();
        return new CertificateBatchCard(row, batches, history);
    }

    /** Sertifikat fayli — hamma filialga (talab); kompaniya devori — sxema. */
    @Transactional(readOnly = true)
    CertificateFile file(long id) {
        return jdbc.sql("SELECT content_type, file_name, data FROM product_certificate WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new CertificateFile(rs.getString(1), rs.getString(2), rs.getBytes(3)))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @Transactional
    long upload(Actor actor, Upload u) {
        String number = text(u.number(), NUMBER_MAX, "certificate.numberRequired", "certificate.numberTooLong");
        String issuer = text(u.issuer(), ISSUER_MAX, "certificate.issuerRequired", "certificate.issuerTooLong");
        if (u.issuedOn() == null) {
            throw YuzplusException.badRequest("certificate.issuedRequired");
        }
        if (u.validUntil() == null) {
            throw YuzplusException.badRequest("certificate.validRequired");
        }
        if (u.issuedOn().isAfter(today())) {
            throw YuzplusException.badRequest("certificate.issuedInFuture");
        }
        if (u.validUntil().isBefore(u.issuedOn())) {
            throw YuzplusException.badRequest("certificate.validBeforeIssued");
        }
        if (u.validUntil().isAfter(MAX_DATE)) {
            throw YuzplusException.badRequest("certificate.validTooFar");
        }
        List<Long> chosen = u.batchIds() == null ? List.of() : u.batchIds().stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (u.productId() == null || chosen.isEmpty()) {
            throw YuzplusException.badRequest("certificate.batchesRequired");
        }
        if (chosen.size() > MAX_BATCHES) {
            throw YuzplusException.badRequest("certificate.tooManyBatches", MAX_BATCHES);
        }
        byte[] data = u.data();
        String type = detect(data).orElseThrow(() -> YuzplusException.badRequest("certificate.fileType"));
        String fileName = fileName(u.fileName(), type);
        String sha = sha256(data);

        List<Long> targets = targets(actor, u.productId(), chosen);
        // Partiya qatorlari id tartibida qulflanadi: parallel almashtirish navbat bilan yoziladi. NO KEY UPDATE — savdo va kirim
        // (partiyaga FK yozuvlari) kutib qolmaydi.
        // Asl partiyasi keyin kirgan bonus ham olinadi: oʻz sertifikati endi asl partiyaniki ostida qoladi — u ham tarixga oʻtadi.
        List<Long> locked = jdbc.sql("SELECT b.id FROM batch b WHERE b.id IN (:ids) OR (b.bonus AND b.product_id = :p"
                        + " AND EXISTS (SELECT 1 FROM batch o WHERE o.id IN (:ids) AND" + ORIGINAL + ")) ORDER BY b.id FOR NO KEY UPDATE OF b")
                .param("ids", targets)
                .param("p", u.productId())
                .query(Long.class)
                .list();
        record Link(long id, long batchId, long certificateId, String number, boolean same) {}
        List<Link> old = jdbc.sql("""
                SELECT bc.id, bc.batch_id, c.id AS cert_id, c.number,
                       (c.number = :n AND c.issuer = :i AND c.issued_on = :f AND c.valid_until = :t AND c.sha256 = :sha) AS same
                FROM batch_certificate bc JOIN product_certificate c ON c.id = bc.certificate_id
                WHERE bc.batch_id IN (:ids) AND bc.replaced_at IS NULL ORDER BY bc.batch_id""")
                .param("n", number).param("i", issuer).param("f", u.issuedOn()).param("t", u.validUntil()).param("sha", sha)
                .param("ids", locked)
                .query((rs, n) -> new Link(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getBoolean(5)))
                .list();
        List<Link> current = old.stream().filter(l -> targets.contains(l.batchId())).toList();
        if (current.size() == targets.size() && current.stream().allMatch(Link::same)) {
            throw YuzplusException.conflict("certificate.alreadyAttached", number);
        }
        boolean full = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM batch_certificate WHERE batch_id IN (:ids) AND replaced_at IS NOT NULL
                               GROUP BY batch_id HAVING count(*) >= :max)""")
                .param("ids", targets)
                .param("max", MAX_HISTORY)
                .query(Boolean.class)
                .single();
        if (full) {
            throw YuzplusException.conflict("certificate.historyLimit", MAX_HISTORY);
        }
        long id = jdbc.sql("""
                INSERT INTO product_certificate (number, issuer, issued_on, valid_until, file_name, content_type, size_bytes, sha256, data, created_by)
                VALUES (:n, :i, :f, :t, :fn, :ct, :sz, :sha, :d, :by) RETURNING id""")
                .param("n", number).param("i", issuer).param("f", u.issuedOn()).param("t", u.validUntil())
                .param("fn", fileName).param("ct", type).param("sz", data.length).param("sha", sha).param("d", data)
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        if (!old.isEmpty()) {
            // clock_timestamp: qulfni kutgan soʻrovda now() (tranzaksiya boshi) oldingi yozuvdan ertaroq boʻlib qoladi
            jdbc.sql("UPDATE batch_certificate SET replaced_at = clock_timestamp(), replaced_by = :by WHERE id IN (:ids)")
                    .param("by", actor.employeeId())
                    .param("ids", old.stream().map(Link::id).toList())
                    .update();
        }
        for (long b : targets) {
            jdbc.sql("INSERT INTO batch_certificate (batch_id, certificate_id, created_by) VALUES (:b, :c, :by)")
                    .param("b", b).param("c", id).param("by", actor.employeeId()).update();
        }
        Map<String, Object> before = new LinkedHashMap<>();
        for (Link l : old) {
            before.put("batch:" + l.batchId(), l.number());
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("productId", u.productId());
        after.put("batches", targets);
        after.put("number", number);
        after.put("issuer", issuer);
        after.put("issuedOn", u.issuedOn().toString());
        after.put("validUntil", u.validUntil().toString());
        after.put("file", fileName);
        after.put("size", data.length);
        audit.record(AuditEntry.of("certificate.upload", "product_certificate", id).change(before.isEmpty() ? null : before, after));
        return id;
    }

    /** Tanlangan partiyalar (filial doirasida, shu dorining) → sertifikat yoziladigan partiyalar: bonus oʻrniga asl partiyasi. */
    private List<Long> targets(Actor actor, long productId, List<Long> chosen) {
        Map<String, Object> params = new HashMap<>();
        String scope = scope(actor, null, params);
        record Target(long productId, long id) {}
        List<Target> found = jdbc.sql("SELECT b.product_id, coalesce((SELECT o.id FROM batch o WHERE" + ORIGINAL
                        + " ORDER BY coalesce(" + SAME_LINE + ", false) DESC, o.id DESC LIMIT 1), b.id) AS target FROM batch b"
                        + " WHERE b.id IN (:ids) AND" + live("b") + "AND EXISTS (SELECT 1 FROM stock_balance s WHERE s.batch_id = b.id AND"
                        + scope + ")")
                .params(params)
                .param("ids", chosen)
                .query((rs, n) -> new Target(rs.getLong(1), rs.getLong(2)))
                .list();
        if (found.size() != chosen.size()) {
            throw YuzplusException.notFound("error.notFound");
        }
        if (found.stream().anyMatch(t -> t.productId() != productId)) {
            throw YuzplusException.badRequest("certificate.batchProductMismatch");
        }
        TreeSet<Long> ids = new TreeSet<>();
        found.forEach(t -> ids.add(t.id()));
        return new ArrayList<>(ids);
    }

    private static String text(String value, int max, String required, String tooLong) {
        String v = value == null ? "" : value.replaceAll("\\p{C}", " ").strip();
        if (v.isEmpty()) {
            throw YuzplusException.badRequest(required);
        }
        if (v.length() > max) {
            throw YuzplusException.badRequest(tooLong, max);
        }
        return v;
    }

    /** Fayl turi faqat mazmuni boʻyicha (kengaytma va Content-Type ga ishonilmaydi). */
    static Optional<String> detect(byte[] data) {
        return TYPES.stream().filter(t -> FileSignatures.matches(t, data)).findFirst();
    }

    /** Koʻrsatiladigan nom: yoʻl va boshqaruv belgilarisiz, kengaytmasi — haqiqiy turi boʻyicha. */
    static String fileName(String original, String type) {
        String ext = switch (type) {
            case FileSignatures.PDF -> ".pdf";
            case FileSignatures.PNG -> ".png";
            default -> ".jpg";
        };
        String n = original == null ? "" : original.replaceAll("\\p{C}", "");
        n = n.substring(Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\')) + 1).replaceAll("[\"<>:|?*%;]", "_").strip();
        int dot = n.lastIndexOf('.');
        n = dot >= 0 ? n.substring(0, dot).strip() : n;
        if (n.isEmpty()) {
            n = "sertifikat";
        }
        return n.substring(0, Math.min(n.length(), FILE_NAME_MAX - ext.length())) + ext;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
