package uz.yuzplus.sales.order;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.sales.OrderMarkCodes;
import uz.yuzplus.shared.gs1.Gs1Code;
import uz.yuzplus.shared.security.Actor;

/** INT-1: {@link OrderMarkCodes} — buyurtmaning faol kodlari (faqat oʻqish, filial doirasi bilan). */
@Service
class OrderMarkCodesQuery implements OrderMarkCodes {

    private final JdbcClient jdbc;

    OrderMarkCodesQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private record Head(long id, String number, long branchId) {}

    private record Raw(long markId, String gtin, String serial, String kind, String raw, long productId, String productName) {}

    @Override
    @Transactional(readOnly = true)
    public Optional<OrderCodes> active(Actor actor, long orderId) {
        Optional<Head> head = jdbc.sql("SELECT id, number, branch_id FROM sales_order WHERE id = :id")
                .param("id", orderId)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()));
        if (head.isEmpty()) {
            return Optional.empty();
        }
        List<Raw> rows = jdbc.sql("""
                SELECT m.id, m.gtin, m.serial, m.kind, m.raw, l.product_id, p.name
                FROM sales_order_mark m JOIN sales_order_line l ON l.id = m.line_id JOIN product p ON p.id = l.product_id
                WHERE m.order_id = :o AND m.status = 'ACTIVE'
                ORDER BY m.id""")
                .param("o", orderId)
                .query((rs, n) -> new Raw(rs.getLong("id"), rs.getString("gtin"), rs.getString("serial"), rs.getString("kind"), rs.getString("raw"),
                        rs.getLong("product_id"), rs.getString("name")))
                .list();
        Map<Long, Set<String>> gtins = new HashMap<>();
        List<MarkedCode> codes = new ArrayList<>(rows.size());
        for (Raw r : rows) {
            Set<String> productGtins = gtins.computeIfAbsent(r.productId(), this::productGtins);
            Kind kind = switch (r.kind() == null ? "D" : r.kind().strip()) {
                case "A" -> Kind.AGGREGATE;
                case "Q" -> Kind.BOX;
                default -> Kind.UNIT;
            };
            codes.add(new MarkedCode(r.markId(), code(kind, r), r.gtin(), r.serial(), kind, r.productId(), r.productName(), productGtins));
        }
        Head h = head.get();
        return Optional.of(new OrderCodes(h.id(), h.number(), h.branchId(), List.copyOf(codes)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Long> activeMarkIds(long orderId) {
        return jdbc.sql("SELECT id FROM sales_order_mark WHERE order_id = :o AND status = 'ACTIVE' ORDER BY id").param("o", orderId)
                .query(Long.class).list();
    }

    private Set<String> productGtins(long productId) {
        Set<String> out = new LinkedHashSet<>();
        jdbc.sql("SELECT barcode FROM product_barcode WHERE product_id = :p ORDER BY id").param("p", productId).query(String.class).list()
                .forEach(bc -> Gs1Code.gtin14(bc).ifPresent(out::add));
        return Set.copyOf(out);
    }

    /** Asl Belgisiga yuboriladigan koʻrinish (kripto-dumsiz). TODO(PDF): rasmiy hujjatda kod qaysi koʻrinishda kutilishini tasdiqlash. */
    static String code(Kind kind, String gtin, String serial, String raw) {
        return switch (kind) {
            case AGGREGATE -> "00" + serial;
            case UNIT -> "01" + gtin + "21" + serial;
            // eski «Q» kod — skanerlangan koʻrinishi: qavslar va kripto-dum (GS dan keyin) kesiladi, javob ham shunday normallanadi
            case BOX -> raw == null ? "01" + gtin + "21" + serial : OrderMarkCodes.normalize(raw);
        };
    }

    private static String code(Kind kind, Raw r) {
        return code(kind, r.gtin(), r.serial(), r.raw());
    }
}
