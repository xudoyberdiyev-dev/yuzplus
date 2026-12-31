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
import uz.yuzplus.shared.file.FileSignatures;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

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

    private record Head(long branchId, long customerId, String status) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final ClientZoneScope zoneScope;

    PaymentReceipts(JdbcClient jdbc, AuditLog audit, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.zoneScope = zoneScope;
    }

    private Head head(Actor actor, long paymentId, boolean lock) {
        return jdbc.sql("SELECT branch_id, customer_id, status FROM customer_payment WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", paymentId)
                .query((rs, n) -> new Head(rs.getLong("branch_id"), rs.getLong("customer_id"), rs.getString("status")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .filter(h -> zoneScope.visible(h.customerId())) // OK2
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

    /** Fayl mazmuni turiga mos ({@link FileSignatures#matches}). */
    static boolean magicMatches(String type, byte[] d) {
        return FileSignatures.matches(type, d);
    }
}
