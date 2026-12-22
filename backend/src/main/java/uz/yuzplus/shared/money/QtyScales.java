package uz.yuzplus.shared.money;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * KS5: mahsulot birligining aniqligi (kasr xonalari soni). Bazadagi miqdor butun «kichik birlik»da
 * (haqiqiy × 10^scale), shuning uchun har summa = narx × miqdor / 10^scale ({@link Money#times(long, int)}).
 * Hozirgi hamma birlik scale 0 → natija {@link Money#times(long)} bilan bir xil.
 */
@Service
public class QtyScales {

    private final JdbcClient jdbc;

    public QtyScales(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Bitta mahsulot birligining aniqligi (mahsulot topilmasa — 0). */
    public int of(long productId) {
        return of(List.of(productId)).scale(productId);
    }

    /** Mahsulotlar aniqligi — bitta soʻrov; faqat scale > 0 boʻlganlar saqlanadi, qolgani 0. */
    public Scales of(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return Scales.NONE;
        }
        Map<Long, Integer> map = new HashMap<>();
        jdbc.sql("SELECT p.id, u.scale FROM product p JOIN unit u ON u.id = p.unit_id WHERE u.scale > 0 AND p.id IN (:ids)")
                .param("ids", productIds.stream().distinct().toList())
                .query((rs, n) -> Map.entry(rs.getLong(1), (int) rs.getShort(2)))
                .list()
                .forEach(e -> map.put(e.getKey(), e.getValue()));
        return map.isEmpty() ? Scales.NONE : new Scales(Map.copyOf(map));
    }

    /** KS5-4: hamma kasr birlikli mahsulotlar (scale > 0) — ekranlar miqdorni koʻrsatish/kiritish uchun; odatda boʻsh. */
    public Scales all() {
        Map<Long, Integer> map = new HashMap<>();
        jdbc.sql("SELECT p.id, u.scale FROM product p JOIN unit u ON u.id = p.unit_id WHERE u.scale > 0")
                .query((rs, n) -> Map.entry(rs.getLong(1), (int) rs.getShort(2)))
                .list()
                .forEach(e -> map.put(e.getKey(), e.getValue()));
        return map.isEmpty() ? Scales.NONE : new Scales(Map.copyOf(map));
    }

    /** KS5-5: mahsulot → birlik qisqa nomi (PDF jami miqdorini birlik boʻyicha guruhlash uchun); birliksiz mahsulot — yoʻq. */
    public Map<Long, String> unitNames(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>();
        jdbc.sql("SELECT p.id, coalesce(u.short_name, u.name) FROM product p JOIN unit u ON u.id = p.unit_id WHERE p.id IN (:ids)")
                .param("ids", productIds.stream().distinct().toList())
                .query((rs, n) -> Map.entry(rs.getLong(1), rs.getString(2)))
                .list()
                .forEach(e -> map.put(e.getKey(), e.getValue()));
        return map;
    }

    /** Mahsulot → aniqlik. Roʻyxatda yoʻq mahsulot — 0 (butun). */
    public record Scales(Map<Long, Integer> byProduct) {
        public static final Scales NONE = new Scales(Map.of());

        public int scale(long productId) {
            return byProduct.getOrDefault(productId, 0);
        }

        /** Qator summasi: narx × miqdor / 10^scale, HALF_UP tiyingacha. */
        public Money amount(Money price, long productId, long qty) {
            return price.times(qty, scale(productId));
        }
    }
}
