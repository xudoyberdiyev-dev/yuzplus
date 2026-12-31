package uz.yuzplus.inventory;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.money.Money;

/** Partiyalar tannarxi — inventory modulining ochiq API'si (narx nazorati uchun, SPEC 6: «tannarxdan past narx — Direktor tasdig'i»). */
@Service
public class BatchCosts {

    private final JdbcClient jdbc;

    BatchCosts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Filialdagi qoldig'i bor (bonus bo'lmagan) partiyalarning eng yuqori tannarxi — mahsulot bo'yicha. Qoldiq yo'q mahsulot
     * natijada bo'lmaydi.
     */
    @Transactional(readOnly = true)
    public Map<Long, Money> maxCost(long branchId, Collection<Long> productIds) {
        Map<Long, Money> m = new HashMap<>();
        if (productIds.isEmpty()) {
            return m;
        }
        jdbc.sql("""
                SELECT s.product_id, max(b.cost) AS cost FROM stock_balance s JOIN batch b ON b.id = s.batch_id
                WHERE s.branch_id = :br AND s.qty > 0 AND NOT b.bonus AND s.product_id IN (:ids) GROUP BY s.product_id""")
                .param("br", branchId)
                .param("ids", productIds)
                .query((rs, n) -> m.put(rs.getLong("product_id"), new Money(rs.getBigDecimal("cost"))))
                .list();
        return m;
    }

    /** O'rtacha kirim narxi: filialdagi qoldig'i bor (bonus emas) partiyalar tannarxi, miqdor bo'yicha tortilgan (HALF_UP). */
    @Transactional(readOnly = true)
    public Map<Long, Money> averageCost(long branchId, Collection<Long> productIds) {
        Map<Long, Money> m = new HashMap<>();
        if (productIds.isEmpty()) {
            return m;
        }
        jdbc.sql("""
                SELECT s.product_id, sum(b.cost * s.qty) / sum(s.qty) AS cost FROM stock_balance s JOIN batch b ON b.id = s.batch_id
                WHERE s.branch_id = :br AND s.qty > 0 AND NOT b.bonus AND s.product_id IN (:ids) GROUP BY s.product_id""")
                .param("br", branchId)
                .param("ids", productIds)
                .query((rs, n) -> m.put(rs.getLong("product_id"), new Money(rs.getBigDecimal("cost"))))
                .list();
        return m;
    }

    /** Oxirgi kirim narxi: filialga kirim (KR) bilan kelgan eng so'nggi (bonus emas) partiya tannarxi. */
    @Transactional(readOnly = true)
    public Map<Long, Money> lastReceiptCost(long branchId, Collection<Long> productIds) {
        Map<Long, Money> m = new HashMap<>();
        if (productIds.isEmpty()) {
            return m;
        }
        jdbc.sql("""
                SELECT DISTINCT ON (b.product_id) b.product_id, b.cost
                FROM batch b JOIN stock_move sm ON sm.batch_id = b.id AND sm.doc_type = 'KR' AND sm.qty > 0
                WHERE sm.branch_id = :br AND NOT b.bonus AND b.source_type = 'KR' AND b.product_id IN (:ids)
                ORDER BY b.product_id, b.created_at DESC, b.id DESC""")
                .param("br", branchId)
                .param("ids", productIds)
                .query((rs, n) -> m.put(rs.getLong("product_id"), new Money(rs.getBigDecimal("cost"))))
                .list();
        return m;
    }

    /** TK-9: partiya tannarxi va bonus belgisi (bonus partiya tannarxi 0 — tannarxdan past sotuv tekshirilmaydi). */
    public record BatchCost(Money cost, boolean bonus) {}

    /** TK-9: partiyalar tannarxi (id boʻyicha). Faqat server ichida — API javobiga qoʻyilmaydi. */
    @Transactional(readOnly = true)
    public Map<Long, BatchCost> costs(Collection<Long> batchIds) {
        Map<Long, BatchCost> m = new HashMap<>();
        if (batchIds.isEmpty()) {
            return m;
        }
        jdbc.sql("SELECT id, cost, bonus FROM batch WHERE id IN (:ids)")
                .param("ids", batchIds)
                .query((rs, n) -> m.put(rs.getLong("id"), new BatchCost(new Money(rs.getBigDecimal("cost")), rs.getBoolean("bonus"))))
                .list();
        return m;
    }
}
