package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.sales.order.CustomerReturnModels.Status;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.security.Actor;

/**
 * TK-4/3 — rekolkatsiya boʻyicha mijozlardan qaytarish. RQ dagi partiyalar sotilgan har yetkazilgan sotuv (SV) uchun bitta QM
 * loyihasi («Qabul kutilmoqda», sabab RECALL, qolgan miqdor) — bitta tranzaksiyada; qayta bosilsa faqat yangi qolganlar uchun
 * (kutilayotgan QM qaytarish mumkin miqdoridan ayriladi). Yoʻldagi (hali yetkazilmagan) sotuvlar sanaladi, QM yaratilmaydi —
 * yetkazilgach yana bosiladi. Mijozga xabar hozircha telefon orqali (roʻyxatda telefon); Telegram — B2B dan keyin.
 */
@Service
class RecallReturns {

    record RecallCustomerReturn(long id, String number, long customerId, String customer, @Schema(nullable = true) String phone,
            long saleId, String saleNumber,
            @Schema(description = "PENDING — qabul kutilmoqda, POSTED — qaytdi, REJECTED, CANCELLED") Status status, long qty,
            String total, Instant createdAt, @Schema(nullable = true) Instant postedAt) {}

    record RecallReturnsResult(@Schema(description = "Shu bosishda yaratilgan QM loyihalari") List<RecallCustomerReturn> created,
            @Schema(description = "Yoʻldagi (hali yetkazilmagan) sotuvlar — yetkazilgach qayta bosing") int inTransit,
            @Schema(description = "Rekolkatsiyaning barcha QM hujjatlari") List<RecallCustomerReturn> all) {}

    private record Recall(long id, String number, String reason, String status) {}

    private final JdbcClient jdbc;
    private final CustomerReturns returns;
    private final AuditLog audit;

    RecallReturns(JdbcClient jdbc, CustomerReturns returns, AuditLog audit) {
        this.jdbc = jdbc;
        this.returns = returns;
        this.audit = audit;
    }

    private Recall recall(long id, boolean lock) {
        return jdbc.sql("SELECT id, number, reason, status FROM batch_recall WHERE id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", id)
                .query((rs, n) -> new Recall(rs.getLong("id"), rs.getString("number"), rs.getString("reason"), rs.getString("status")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Rekolkatsiyaning QM hujjatlari (filial doirasida), yangisi birinchi. */
    @Transactional(readOnly = true)
    List<RecallCustomerReturn> list(Actor actor, long recallId) {
        recall(recallId, false);
        return jdbc.sql("""
                SELECT h.id, h.number, h.customer_id, c.name AS customer, c.phone, h.sale_id, s.number AS sale_number, h.status, h.total,
                       h.created_at, h.posted_at,
                       (SELECT coalesce(sum(l.qty), 0) FROM customer_return_line l WHERE l.customer_return_id = h.id) AS qty
                FROM customer_return h JOIN counterparty c ON c.id = h.customer_id JOIN sale s ON s.id = h.sale_id
                WHERE h.recall_id = :r AND (:all OR h.branch_id = :own)
                ORDER BY h.created_at DESC, h.id DESC""")
                .param("r", recallId)
                .param("all", actor.allBranches())
                .param("own", actor.branchId() == null ? -1L : actor.branchId())
                .query((rs, n) -> new RecallCustomerReturn(rs.getLong("id"), rs.getString("number"), rs.getLong("customer_id"),
                        rs.getString("customer"), rs.getString("phone"), rs.getLong("sale_id"), rs.getString("sale_number"),
                        Status.valueOf(rs.getString("status")), rs.getLong("qty"), new Money(rs.getBigDecimal("total")).toString(),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("posted_at") == null ? null : rs.getTimestamp("posted_at").toInstant()))
                .list();
    }

    /**
     * QM loyihalarini yaratish. Qulf tartibi: rekolkatsiya qatori (ikki marta bosish navbatlanadi) → sotuvlar id tartibida (QM
     * yaratish sotuvni qulflaydi).
     */
    @Transactional
    RecallReturnsResult create(Actor actor, long recallId) {
        Recall rq = recall(recallId, true);
        if (!"ACTIVE".equals(rq.status())) {
            throw YuzplusException.conflict("recall.closed");
        }
        Set<Long> batches = new HashSet<>(jdbc.sql("SELECT batch_id FROM batch_recall_batch WHERE recall_id = :r")
                .param("r", recallId)
                .query(Long.class)
                .list());
        if (batches.isEmpty()) {
            return new RecallReturnsResult(List.of(), 0, list(actor, recallId));
        }
        Map<String, Object> scope = Map.of("b", batches, "all", actor.allBranches(), "own",
                actor.branchId() == null ? -1L : actor.branchId());
        List<Long> sales = jdbc.sql("""
                SELECT DISTINCT sa.id FROM sale_line l JOIN sale sa ON sa.id = l.sale_id JOIN sales_order o ON o.id = sa.order_id
                WHERE l.batch_id IN (:b) AND sa.status = 'POSTED' AND o.status = 'DELIVERED' AND (:all OR sa.branch_id = :own)
                ORDER BY sa.id""")
                .params(scope)
                .query(Long.class)
                .list();
        int inTransit = jdbc.sql("""
                SELECT count(DISTINCT sa.id) FROM sale_line l JOIN sale sa ON sa.id = l.sale_id JOIN sales_order o ON o.id = sa.order_id
                WHERE l.batch_id IN (:b) AND sa.status = 'POSTED' AND o.status NOT IN ('DELIVERED', 'UNDELIVERED', 'REJECTED', 'CANCELLED')
                  AND (:all OR sa.branch_id = :own)""")
                .params(scope)
                .query(Integer.class)
                .single();
        // Qulf tartibi (deadlock yoʻq): barcha sotuvlar id tartibida — raqam ketma-ketligi (document_sequence) qulfidan OLDIN;
        // qulfdan keyin holat qayta tekshiriladi (oraliqda bekor qilingan sotuv tashlab ketiladi, butun tranzaksiya yiqilmaydi)
        if (!sales.isEmpty()) {
            sales = jdbc.sql("""
                    SELECT s.id FROM sale s JOIN sales_order o ON o.id = s.order_id
                    WHERE s.id IN (:ids) AND s.status = 'POSTED' AND o.status = 'DELIVERED' ORDER BY s.id FOR UPDATE OF s""")
                    .param("ids", sales)
                    .query(Long.class)
                    .list();
        }
        String note = rq.number() + ": " + rq.reason().strip();
        List<Long> created = new ArrayList<>();
        for (long saleId : sales) {
            Optional<Long> id = returns.createForRecall(actor, saleId, recallId, note, batches);
            id.ifPresent(created::add);
        }
        if (!created.isEmpty()) {
            audit.record(AuditEntry.of("recall.customerReturns", "batch_recall", recallId)
                    .change(null, Map.of("number", rq.number(), "created", created.size(), "inTransit", inTransit)), actor);
        }
        List<RecallCustomerReturn> all = list(actor, recallId);
        return new RecallReturnsResult(all.stream().filter(r -> created.contains(r.id())).toList(), inTransit, all);
    }
}
