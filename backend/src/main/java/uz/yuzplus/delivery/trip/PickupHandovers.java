package uz.yuzplus.delivery.trip;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.sales.OrderDispatch;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ClientZoneScope;

/**
 * OLIB-RASM (egasi 25.12.2026): «Oʻzi olib ketadi» buyurtmasini mijozga topshirish isboti — kamida 1 rasm va «Kim olib ketdi»
 * majburiy, telefon va imzo ixtiyoriy. Isbot + sotuv + «Yetkazildi» — bitta tranzaksiyada. Buyurtmaga bitta isbot: takroriy
 * (yoki parallel) soʻrov buyurtma qatori qulfida kutadi va mavjud sotuv raqamini qaytaradi — ikkinchi sotuv/rasm yozilmaydi.
 * Faqat «Yangi imkoniyatlar» kaliti yoqilganda; oʻchiq boʻlsa eski isbotsiz topshirish ishlaydi.
 */
@Service
class PickupHandovers {

    static final int MAX_PHOTOS = 3;
    static final int NAME_MAX = 120;
    static final int PHONE_MAX = 32;

    /** Yuklangan fayl (multipart dan). */
    record Upload(String contentType, byte[] data) {}

    @Schema(description = "Topshirish isboti rasmi (id va turi: PHOTO — topshirish rasmi, SIGNATURE — imzo)")
    record ProofPhoto(long id,
            @Schema(allowableValues = {"PHOTO", "SIGNATURE"}) String kind) {}

    @Schema(description = "«Topshirish isboti»: kim olib ketdi, telefoni, topshirgan xodim, vaqti, sotuv raqami va rasmlar")
    record PickupProof(
            long orderId,
            String sale,
            String receiverName,
            @Schema(nullable = true) String receiverPhone,
            String handedBy,
            Instant handedAt,
            List<ProofPhoto> photos) {}

    record Photo(String contentType, byte[] data) {}

    private final JdbcClient jdbc;
    private final OrderDispatch dispatch;
    private final Features features;
    private final AuditLog audit;
    private final ClientZoneScope zoneScope;

    PickupHandovers(JdbcClient jdbc, OrderDispatch dispatch, Features features, AuditLog audit, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.dispatch = dispatch;
        this.features = features;
        this.audit = audit;
        this.zoneScope = zoneScope;
    }

    /** Kalit yoqilgan boʻlsa — isbotsiz (eski) topshirish rad etiladi. */
    boolean proofRequired() {
        return features.isOn(Feature.NEW_FEATURES);
    }

    /** Isbotli yoʻl faqat «Yangi imkoniyatlar» yoqilganda (fayllarni oʻqishdan oldin tekshiriladi). */
    void requireProofEnabled() {
        features.require(Feature.NEW_FEATURES);
    }

    /** Mijozga topshirish isbot bilan: tekshiruv → buyurtma qulfi → (mavjud boʻlsa — oʻsha sotuv) → sotuv + «Yetkazildi» → isbot. */
    @Transactional
    String handover(Actor actor, long orderId, List<Upload> photos, Upload signature, String receiverName, String receiverPhone) {
        features.require(Feature.NEW_FEATURES);
        String name = receiverName == null ? "" : receiverName.strip();
        if (name.isEmpty()) {
            throw YuzplusException.badRequest("pickup.receiverRequired");
        }
        if (name.length() > NAME_MAX) {
            throw YuzplusException.badRequest("pickup.receiverTooLong", NAME_MAX);
        }
        String phone = receiverPhone == null || receiverPhone.isBlank() ? null : receiverPhone.strip();
        if (phone != null && (phone.length() > PHONE_MAX || !phone.matches("[0-9+()\\- ]+"))) {
            throw YuzplusException.badRequest("pickup.phoneInvalid");
        }
        List<Upload> shots = photos == null ? List.of() : photos.stream().filter(p -> p != null && p.data() != null && p.data().length > 0).toList();
        if (shots.isEmpty()) {
            throw YuzplusException.badRequest("pickup.photoRequired");
        }
        if (shots.size() > MAX_PHOTOS) {
            throw YuzplusException.badRequest("pickup.tooManyPhotos", MAX_PHOTOS);
        }
        List<String> types = shots.stream().map(p -> Trips.imageType(p.contentType(), p.data())).toList();
        Upload sign = signature == null || signature.data() == null || signature.data().length == 0 ? null : signature;
        String signType = sign == null ? null : Trips.imageType(sign.contentType(), sign.data());

        // buyurtma qatori qulfi: parallel ikkinchi soʻrov shu yerda kutadi va keyin mavjud isbotni koʻradi
        record Locked(long branch, long customerId, long createdBy) {}
        long branch = jdbc.sql("SELECT branch_id, customer_id, created_by FROM sales_order WHERE id = :id FOR UPDATE")
                .param("id", orderId)
                .query((rs, n) -> new Locked(rs.getLong(1), rs.getLong(2), rs.getLong(3)))
                .optional()
                .filter(o -> actor.canAccessBranch(o.branch()))
                .filter(o -> zoneScope.orderVisible(o.customerId(), o.createdBy()))
                .map(Locked::branch)
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        Optional<String> existing = jdbc.sql("""
                SELECT s.number FROM pickup_handover h JOIN sale s ON s.id = h.sale_id WHERE h.order_id = :o""")
                .param("o", orderId)
                .query(String.class)
                .optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        String sale = dispatch.pickedUp(actor, orderId);
        long saleId = jdbc.sql("SELECT id FROM sale WHERE number = :n").param("n", sale).query(Long.class).single();
        long id = jdbc.sql("""
                INSERT INTO pickup_handover (order_id, sale_id, branch_id, receiver_name, receiver_phone, created_by)
                VALUES (:o, :s, :b, :n, :p, :by) RETURNING id""")
                .param("o", orderId)
                .param("s", saleId)
                .param("b", branch)
                .param("n", name)
                .param("p", phone)
                .param("by", actor.employeeId())
                .query(Long.class)
                .single();
        for (int i = 0; i < shots.size(); i++) {
            insertPhoto(actor, id, types.get(i), shots.get(i).data(), "PHOTO");
        }
        if (sign != null) {
            insertPhoto(actor, id, signType, sign.data(), "SIGNATURE");
        }
        audit.record(AuditEntry.of("order.pickupHandover", "sales_order", orderId)
                .change(null, Map.of("sale", sale, "receiver", name, "photos", shots.size(), "signed", sign != null)));
        return sale;
    }

    private void insertPhoto(Actor actor, long handoverId, String type, byte[] data, String kind) {
        jdbc.sql("""
                INSERT INTO pickup_handover_photo (handover_id, content_type, size_bytes, data, kind, created_by)
                VALUES (:h, :ct, :sz, :d, :k, :by)""")
                .param("h", handoverId)
                .param("ct", type)
                .param("sz", data.length)
                .param("d", data)
                .param("k", kind)
                .param("by", actor.employeeId())
                .update();
    }

    /** Buyurtma isboti (filial va operator zonasi doirasida — buyurtma kartasi bilan bir xil); isbot yoʻq — boʻsh. */
    @Transactional(readOnly = true)
    Optional<PickupProof> proof(Actor actor, long orderId) {
        record Head(long id, long branch, String sale, String name, String phone, String by, Instant at, long customerId, long createdBy) {}
        Optional<Head> head = jdbc.sql("""
                SELECT h.id, h.branch_id, s.number, h.receiver_name, h.receiver_phone, e.full_name, h.created_at, so.customer_id, so.created_by
                FROM pickup_handover h JOIN sale s ON s.id = h.sale_id JOIN employee e ON e.id = h.created_by
                JOIN sales_order so ON so.id = h.order_id
                WHERE h.order_id = :o""")
                .param("o", orderId)
                .query((rs, n) -> new Head(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getTimestamp(7).toInstant(), rs.getLong(8), rs.getLong(9)))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branch()))
                .filter(h -> zoneScope.orderVisible(h.customerId(), h.createdBy()));
        return head.map(h -> new PickupProof(orderId, h.sale(), h.name(), h.phone(), h.by(), h.at(),
                jdbc.sql("SELECT id, kind FROM pickup_handover_photo WHERE handover_id = :h ORDER BY kind, id")
                        .param("h", h.id())
                        .query((rs, n) -> new ProofPhoto(rs.getLong(1), rs.getString(2)))
                        .list()));
    }

    /** Bitta isbot rasmi — buyurtma, filial va operator zonasi doirasida. */
    @Transactional(readOnly = true)
    Photo photo(Actor actor, long orderId, long photoId) {
        record Row(long branch, String type, byte[] data, long customerId, long createdBy) {}
        return jdbc.sql("""
                SELECT h.branch_id, p.content_type, p.data, so.customer_id, so.created_by
                FROM pickup_handover_photo p JOIN pickup_handover h ON h.id = p.handover_id JOIN sales_order so ON so.id = h.order_id
                WHERE p.id = :p AND h.order_id = :o""")
                .param("p", photoId)
                .param("o", orderId)
                .query((rs, n) -> new Row(rs.getLong(1), rs.getString(2), rs.getBytes(3), rs.getLong(4), rs.getLong(5)))
                .optional()
                .filter(r -> actor.canAccessBranch(r.branch()))
                .filter(r -> zoneScope.orderVisible(r.customerId(), r.createdBy()))
                .map(r -> new Photo(r.type(), r.data()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }
}
