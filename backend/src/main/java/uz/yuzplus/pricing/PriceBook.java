package uz.yuzplus.pricing;

import java.sql.Date;
import java.time.LocalDate;
import java.util.Collection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.money.Money;

/**
 * Narxlar — pricing modulining ochiq API'si (buyurtma va boshqa modullar uchun). Narx tanlash (SPEC 6, {@link PriceMath#select}):
 * partiya narxi (mijoz turida, bo'lmasa bazaviy) → mijoz narx turi → bazaviy narx. Partiya narxi «Kirim bo'yicha» NO bilan yoziladi.
 */
@Service
public class PriceBook {

    /** Tanlangan narx va qaysi turdan olingani. */
    public record Quote(Money price, long priceTypeId, boolean fromBase, boolean batchPriced) {}

    /** Qatorning partiya ulushi (FEFO rejasi). {@code batchId == null} — partiyasi aniqlanmagan qism (mahsulot narxida). */
    public record BatchShare(Long batchId, int qty) {}

    private final JdbcClient jdbc;

    PriceBook(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public long basePriceTypeId() {
        return jdbc.sql("SELECT id FROM price_type WHERE base").query(Long.class).single();
    }

    /**
     * «Vozvrat» narx turidagi narxlar (QQS bilan) shu filial va sanada — QM qatori shu narxda (SPEC 6). Bazaviyga
     * qaytilmaydi: narxi yo'q mahsulot natijada yo'q.
     */
    @Transactional(readOnly = true)
    public Map<Long, Money> returnPrices(long branchId, Collection<Long> productIds, LocalDate at) {
        Map<Long, Money> out = new HashMap<>();
        if (productIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT DISTINCT ON (pr.product_id) pr.product_id, pr.amount
                FROM price pr JOIN price_type t ON t.id = pr.price_type_id
                WHERE t.code = 'RETURN' AND t.active AND pr.branch_id = :b AND pr.product_id IN (:p) AND pr.effective_from <= :at
                ORDER BY pr.product_id, pr.effective_from DESC, pr.id DESC""")
                .param("b", branchId)
                .param("p", productIds)
                .param("at", Date.valueOf(at))
                .query((rs, n) -> out.put(rs.getLong("product_id"), new Money(rs.getBigDecimal("amount"))))
                .list();
        return out;
    }

    /** Mahsulot → narx (QQS bilan) shu filial va sanada; mijoz turi bo'lmasa — bazaviy. Narxi yo'q mahsulot natijada yo'q. */
    @Transactional(readOnly = true)
    public Map<Long, Quote> quotes(long branchId, Long customerPriceTypeId, Collection<Long> productIds, LocalDate at) {
        Map<Long, Quote> out = new HashMap<>();
        if (productIds.isEmpty()) {
            return out;
        }
        long base = basePriceTypeId();
        Map<String, Money> m = new HashMap<>();
        jdbc.sql("""
                SELECT DISTINCT ON (product_id, price_type_id) product_id, price_type_id, amount
                FROM price WHERE branch_id = :b AND product_id IN (:p) AND price_type_id IN (:t) AND effective_from <= :at
                ORDER BY product_id, price_type_id, effective_from DESC, id DESC""")
                .param("b", branchId)
                .param("p", productIds)
                .param("t", customerPriceTypeId == null ? List.of(base) : List.of(base, customerPriceTypeId))
                .param("at", Date.valueOf(at))
                .query((rs, n) -> m.put(rs.getLong("product_id") + ":" + rs.getLong("price_type_id"), new Money(rs.getBigDecimal("amount"))))
                .list();
        for (Long p : productIds) {
            Money own = customerPriceTypeId == null ? null : m.get(p + ":" + customerPriceTypeId);
            Money b = m.get(p + ":" + base);
            if (own != null) {
                out.put(p, new Quote(own, customerPriceTypeId, false, false));
            } else if (b != null) {
                out.put(p, new Quote(b, base, true, false));
            }
        }
        return out;
    }

    /**
     * Partiyalar bo'yicha narx (SPEC 6): har ulush o'z partiyasining narxida (mijoz turida, bo'lmasa bazaviy turda), partiya narxi
     * bo'lmasa — mahsulot narxida ({@link #quotes}); qator narxi — o'rtacha tortilgan. Hech bir ulushda partiya narxi bo'lmasa —
     * mahsulot narxi o'zgarishsiz. Biror ulushga narx topilmasa — mahsulot natijada yo'q.
     */
    @Transactional(readOnly = true)
    public Map<Long, Quote> quotes(long branchId, Long customerPriceTypeId, Map<Long, List<BatchShare>> shares, LocalDate at) {
        Map<Long, Quote> product = quotes(branchId, customerPriceTypeId, shares.keySet(), at);
        List<Long> batchIds = shares.values().stream().flatMap(List::stream).map(BatchShare::batchId).filter(java.util.Objects::nonNull)
                .distinct().toList();
        if (batchIds.isEmpty()) {
            return product;
        }
        long base = basePriceTypeId();
        Map<String, Money> bp = new HashMap<>();
        jdbc.sql("""
                SELECT DISTINCT ON (batch_id, price_type_id) batch_id, price_type_id, amount
                FROM batch_price WHERE branch_id = :b AND batch_id IN (:ids) AND price_type_id IN (:t) AND effective_from <= :at
                ORDER BY batch_id, price_type_id, effective_from DESC, id DESC""")
                .param("b", branchId)
                .param("ids", batchIds)
                .param("t", customerPriceTypeId == null ? List.of(base) : List.of(base, customerPriceTypeId))
                .param("at", Date.valueOf(at))
                .query((rs, n) -> bp.put(rs.getLong("batch_id") + ":" + rs.getLong("price_type_id"), new Money(rs.getBigDecimal("amount"))))
                .list();
        Map<Long, Quote> out = new HashMap<>(product);
        shares.forEach((productId, list) -> {
            Quote pq = product.get(productId);
            List<PriceMath.Part> parts = new ArrayList<>();
            boolean anyBatch = false;
            boolean customerType = false;
            for (BatchShare s : list) {
                Money own = s.batchId() == null || customerPriceTypeId == null ? null : bp.get(s.batchId() + ":" + customerPriceTypeId);
                Money b = s.batchId() == null ? null : bp.get(s.batchId() + ":" + base);
                Money chosen = PriceMath.select(Optional.ofNullable(own), Optional.ofNullable(b),
                        Optional.ofNullable(pq).map(Quote::price), Optional.empty()).orElse(null);
                if (chosen == null) {
                    out.remove(productId);
                    return;
                }
                anyBatch |= own != null || b != null;
                customerType |= own != null || (b == null && pq != null && !pq.fromBase());
                parts.add(new PriceMath.Part(chosen, s.qty()));
            }
            if (!anyBatch) {
                return;
            }
            boolean useCustomer = customerType && customerPriceTypeId != null;
            Optional<Money> avg = PriceMath.weightedAverage(parts);
            if (avg.isPresent()) {
                out.put(productId, new Quote(avg.get(), useCustomer ? customerPriceTypeId : base, !useCustomer, true));
            }
        });
        return out;
    }

    /**
     * TK-9: partiya ulushining narxi va manbasi. {@code price} — {@link #quotes(long, Long, Map, LocalDate)} bilan bir xil tanlov
     * (partiya narxi mijoz turida → bazaviy turda → mahsulot narxi). {@code approvedCost} — shu narx yozuvida Direktor oldindan
     * tasdiqlagan tannarx chegarasi (NULL — tasdiq yoʻq): partiya tannarxi undan oshmasa qayta soʻralmaydi.
     */
    public record BatchPart(Long batchId, int qty, Money price, Money approvedCost) {}

    /** TK-9: mahsulot → ulushlar boʻyicha narx va «oldindan tasdiqlangan» belgisi. Biror ulushga narx topilmasa — mahsulot yoʻq. */
    @Transactional(readOnly = true)
    public Map<Long, List<BatchPart>> batchParts(long branchId, Long customerPriceTypeId, Map<Long, List<BatchShare>> shares, LocalDate at) {
        Map<Long, List<BatchPart>> out = new HashMap<>();
        if (shares.isEmpty()) {
            return out;
        }
        long base = basePriceTypeId();
        List<Long> types = customerPriceTypeId == null ? List.of(base) : List.of(base, customerPriceTypeId);
        record Src(Money amount, Money approved) {}
        Map<String, Src> pp = new HashMap<>();
        jdbc.sql("""
                SELECT DISTINCT ON (p.product_id, p.price_type_id) p.product_id, p.price_type_id, p.amount, p.below_cost_approved_cost
                FROM price p
                WHERE p.branch_id = :b AND p.product_id IN (:p) AND p.price_type_id IN (:t) AND p.effective_from <= :at
                ORDER BY p.product_id, p.price_type_id, p.effective_from DESC, p.id DESC""")
                .param("b", branchId)
                .param("p", shares.keySet())
                .param("t", types)
                .param("at", Date.valueOf(at))
                .query((rs, n) -> pp.put(rs.getLong("product_id") + ":" + rs.getLong("price_type_id"),
                        new Src(new Money(rs.getBigDecimal("amount")), approved(rs.getBigDecimal("below_cost_approved_cost")))))
                .list();
        List<Long> batchIds = shares.values().stream().flatMap(List::stream).map(BatchShare::batchId).filter(java.util.Objects::nonNull)
                .distinct().toList();
        Map<String, Src> bp = new HashMap<>();
        if (!batchIds.isEmpty()) {
            jdbc.sql("""
                    SELECT DISTINCT ON (p.batch_id, p.price_type_id) p.batch_id, p.price_type_id, p.amount, p.below_cost_approved_cost
                    FROM batch_price p
                    WHERE p.branch_id = :b AND p.batch_id IN (:ids) AND p.price_type_id IN (:t) AND p.effective_from <= :at
                    ORDER BY p.batch_id, p.price_type_id, p.effective_from DESC, p.id DESC""")
                    .param("b", branchId)
                    .param("ids", batchIds)
                    .param("t", types)
                    .param("at", Date.valueOf(at))
                    .query((rs, n) -> bp.put(rs.getLong("batch_id") + ":" + rs.getLong("price_type_id"),
                            new Src(new Money(rs.getBigDecimal("amount")), approved(rs.getBigDecimal("below_cost_approved_cost")))))
                    .list();
        }
        shares.forEach((productId, list) -> {
            Src productSrc = Optional.ofNullable(customerPriceTypeId == null ? null : pp.get(productId + ":" + customerPriceTypeId))
                    .orElse(pp.get(productId + ":" + base));
            List<BatchPart> parts = new ArrayList<>();
            for (BatchShare s : list) {
                Src own = s.batchId() == null || customerPriceTypeId == null ? null : bp.get(s.batchId() + ":" + customerPriceTypeId);
                Src b = s.batchId() == null ? null : bp.get(s.batchId() + ":" + base);
                Src chosen = own != null ? own : b != null ? b : productSrc;
                if (chosen == null) {
                    return;
                }
                parts.add(new BatchPart(s.batchId(), s.qty(), chosen.amount(), chosen.approved()));
            }
            out.put(productId, parts);
        });
        return out;
    }

    private static Money approved(java.math.BigDecimal v) {
        return v == null ? null : new Money(v);
    }
}
