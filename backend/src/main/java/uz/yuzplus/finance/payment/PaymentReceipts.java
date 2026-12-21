package uz.yuzplus.finance.payment;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/**
 * V2-M4-8: MT ga chek skrinshoti / bank toʻlov hujjati (dalil). Faqat qoʻshiladi; oʻchirish — faqat qoralama MT da.
 * Bekor qilingan MT ga yangi fayl qoʻshilmaydi. Fayl turi mazmuni boʻyicha ham tekshiriladi (kengaytmaga ishonilmaydi).
 */
@Service
class PaymentReceipts {

    static final int MAX_FILES = 5;
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp", "application/pdf");

    @Schema(name = "PaymentReceipt")
    record Receipt(long id, String contentType, int sizeBytes, String createdBy, Instant createdAt) {}

    record ReceiptFile(String contentType, byte[] data) {}

    private record Head(long branchId, String status) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;

    PaymentReceipts(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    private Head head(Actor actor, long paymentId, boolean lock) {
        return jdbc.sql("SELECT branch_id, status FROM customer_payment WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", paymentId)
                .query((rs, n) -> new Head(rs.getLong("branch_id"), rs.getString("status")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @Transactional
    long add(Actor actor, long paymentId, String contentType, byte[] data) {
        Head h = head(actor, paymentId, true);
        if ("CANCELLED".equals(h.status())) {
            throw YuzplusException.conflict("payment.receiptLocked");
        }
        String type = contentType == null ? null : contentType.toLowerCase(java.util.Locale.ROOT).split(";")[0].strip();
        if (type == null || !TYPES.contains(type) || data == null || data.length == 0 || data.length > MAX_BYTES || !magicMatches(type, data)) {
            throw YuzplusException.badRequest("payment.receiptInvalid");
        }
        int count = jdbc.sql("SELECT count(*) FROM customer_payment_receipt WHERE payment_id = :p").param("p", paymentId)
                .query(Integer.class).single();
        if (count >= MAX_FILES) {
            throw YuzplusException.badRequest("payment.receiptTooMany");
        }
        long id = jdbc.sql("""
                INSERT INTO customer_payment_receipt (payment_id, content_type, size_bytes, data, created_by)
                VALUES (:p, :ct, :sz, :d, :by) RETURNING id""")
                .param("p", paymentId).param("ct", type).param("sz", data.length).param("d", data).param("by", actor.employeeId())
                .query(Long.class).single();
        audit.record(AuditEntry.of("payment.receiptAdd", "customer_payment", paymentId)
                .change(null, Map.of("receipt", id, "type", type, "size", data.length)));
        return id;
    }

    @Transactional(readOnly = true)
    List<Receipt> list(Actor actor, long paymentId) {
        head(actor, paymentId, false);
        return jdbc.sql("""
                SELECT r.id, r.content_type, r.size_bytes, e.full_name AS created_by, r.created_at
                FROM customer_payment_receipt r JOIN employee e ON e.id = r.created_by
                WHERE r.payment_id = :p ORDER BY r.id""")
                .param("p", paymentId)
                .query((rs, n) -> new Receipt(rs.getLong("id"), rs.getString("content_type"), rs.getInt("size_bytes"), rs.getString("created_by"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @Transactional(readOnly = true)
    ReceiptFile file(Actor actor, long paymentId, long receiptId) {
        head(actor, paymentId, false);
        return jdbc.sql("SELECT content_type, data FROM customer_payment_receipt WHERE id = :r AND payment_id = :p")
                .param("r", receiptId).param("p", paymentId)
                .query((rs, n) -> new ReceiptFile(rs.getString("content_type"), rs.getBytes("data")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    @Transactional
    void delete(Actor actor, long paymentId, long receiptId) {
        Head h = head(actor, paymentId, true);
        if (!"DRAFT".equals(h.status())) {
            throw YuzplusException.conflict("payment.receiptLocked");
        }
        int n = jdbc.sql("DELETE FROM customer_payment_receipt WHERE id = :r AND payment_id = :p")
                .param("r", receiptId).param("p", paymentId).update();
        if (n == 0) {
            throw YuzplusException.notFound("error.notFound");
        }
        audit.record(AuditEntry.of("payment.receiptDelete", "customer_payment", paymentId).change(Map.of("receipt", receiptId), null));
    }

    /** Fayl mazmuni turiga mos: PDF «%PDF», JPEG FF D8 FF, PNG 89 «PNG», WEBP «RIFF….WEBP». */
    static boolean magicMatches(String type, byte[] d) {
        return switch (type) {
            case "application/pdf" -> d.length >= 4 && d[0] == '%' && d[1] == 'P' && d[2] == 'D' && d[3] == 'F';
            case "image/jpeg" -> d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF;
            case "image/png" -> d.length >= 4 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G';
            case "image/webp" -> d.length >= 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                    && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P';
            default -> false;
        };
    }
}
