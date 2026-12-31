package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;

/**
 * ET (egasi 01.12.2026): quti etiketkalari — ombor mudiri sahifasi. Tekshiruvdan o'tgan buyurtma (joylar soni — tekshiruvdan),
 * joylar tarkibi original + sbor + xalta (yig'indi = jami), har qutiga bitta termoetiketka 57,5 × 60 mm, raqam «JAMI/N»
 * (avval original, keyin sbor, oxirida xalta). Chop etish jurnalga yoziladi (kim, qachon, qaysi qutilar).
 */
@Service
class BoxLabels {

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int MAX_PLACES = 999;

    enum BoxKind { ORIGINAL, SBOR, XALTA }

    record BoxSplit(int original, int sbor, int bag) {}

    record LabelOrder(long orderId, String number, long branchId, String status, @Schema(nullable = true) Instant checkedAt, String customer,
            @Schema(nullable = true) String address, @Schema(nullable = true) String contract, @Schema(nullable = true) String invoice,
            @Schema(nullable = true, description = "Joylar soni (tekshiruvdan); yo'q bo'lsa — kiritish kerak") Integer places,
            @Schema(nullable = true, description = "Saqlangan tarkib; yo'q — hammasi original") BoxSplit split,
            @Schema(description = "Chop etilgan turli qutilar soni") int printed,
            @Schema(nullable = true) Instant lastPrintedAt, @Schema(nullable = true) String lastPrintedBy,
            @Schema(description = "Joylar sonini o'zgartirish mumkin (haydovchi hali yuklamagan)") boolean placesEditable) {}

    record LabelList(List<LabelOrder> orders, @Schema(description = "Bugun chop etilgan etiketkalar") int printedToday,
            @Schema(description = "Bugun qayta chop etishlar") int reprintsToday) {}

    record LabelBox(int box, BoxKind kind) {}

    record LabelSheet(long orderId, String orderNumber, String seller, Instant printedAt, @Schema(nullable = true) String contract,
            @Schema(nullable = true) String invoice, String customer, @Schema(nullable = true) String address, int total, BoxSplit split,
            List<LabelBox> boxes) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;

    BoxLabels(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /** Raqamlash: 1…original — ORIGINAL, keyin sbor, oxirida xalta. */
    static BoxKind kindOf(BoxSplit s, int box) {
        if (box <= s.original()) {
            return BoxKind.ORIGINAL;
        }
        return box <= s.original() + s.sbor() ? BoxKind.SBOR : BoxKind.XALTA;
    }

    private static final String LIST = """
            SELECT o.id, o.number, o.branch_id, o.status, o.checked_at, o.places,
                   CASE WHEN nullif(btrim(c.legal_name), '') IS NOT NULL AND btrim(c.legal_name) <> btrim(c.name)
                        THEN btrim(c.legal_name) || ', ' || c.name ELSE c.name END AS customer,
                   coalesce(nullif(btrim(o.address), ''), c.address) AS address,
                   coalesce(k.number, (SELECT kk.number FROM counterparty_contract kk WHERE kk.counterparty_id = o.customer_id AND kk.branch_id = o.branch_id
                                        ORDER BY kk.signed_on DESC NULLS LAST, kk.id DESC LIMIT 1)) AS contract,
                   s.invoice_number,
                   sp.original, sp.sbor, sp.bag,
                   (SELECT count(DISTINCT b) FROM box_label_print p, unnest(p.boxes) b WHERE p.order_id = o.id)::int AS printed,
                   lp.printed_at AS last_at, le.full_name AS last_by,
                   (o.status = 'DOCUMENTING' OR (o.status = 'LOADING' AND NOT EXISTS (
                        SELECT 1 FROM trip_stop ts WHERE ts.order_id = o.id AND ts.active AND ts.loaded_at IS NOT NULL))) AS editable
            FROM sales_order o JOIN counterparty c ON c.id = o.customer_id
            LEFT JOIN sales_order_contract oc ON oc.order_id = o.id LEFT JOIN counterparty_contract k ON k.id = oc.contract_id
            LEFT JOIN sale s ON s.order_id = o.id AND s.status = 'POSTED'
            LEFT JOIN order_box_split sp ON sp.order_id = o.id
            LEFT JOIN LATERAL (SELECT p.printed_at, p.printed_by FROM box_label_print p WHERE p.order_id = o.id ORDER BY p.printed_at DESC, p.id DESC
                               LIMIT 1) lp ON true
            LEFT JOIN employee le ON le.id = lp.printed_by""";

    private LabelOrder row(java.sql.ResultSet rs) throws java.sql.SQLException {
        Integer o = Rows.intOrNull(rs, "original");
        String contract = rs.getString("contract");
        // Faktura №: hisob-faktura (sotuv) bo'lsa — shu, aks holda hisob varaq-faktura raqami (shartnoma raqami, FT6)
        String invoice = rs.getString("invoice_number") != null ? rs.getString("invoice_number") : contract;
        return new LabelOrder(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("status"),
                rs.getTimestamp("checked_at") == null ? null : rs.getTimestamp("checked_at").toInstant(), rs.getString("customer"),
                rs.getString("address"), contract, invoice, Rows.intOrNull(rs, "places"),
                o == null ? null : new BoxSplit(o, rs.getInt("sbor"), rs.getInt("bag")), rs.getInt("printed"),
                rs.getTimestamp("last_at") == null ? null : rs.getTimestamp("last_at").toInstant(), rs.getString("last_by"), rs.getBoolean("editable"));
    }

    /**
     * Ro'yxat: sana berilmasa — joriy (Hujjatlashtirilmoqda / Yuklanmoqda) buyurtmalar; sana berilsa — shu kuni tekshirilganlar ham.
     */
    @Transactional(readOnly = true)
    LabelList list(Actor actor, Long branchId, LocalDate date) {
        List<LabelOrder> rows = jdbc.sql(LIST + """
                 WHERE o.checked_at IS NOT NULL AND o.status NOT IN ('CANCELLED', 'REJECTED')
                   AND (o.status IN ('DOCUMENTING', 'LOADING')
                        OR (CAST(:d AS DATE) IS NOT NULL AND (o.checked_at AT TIME ZONE 'Asia/Tashkent')::date = CAST(:d AS DATE)))
                   AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                ORDER BY o.checked_at DESC, o.id DESC LIMIT 500""")
                .param("d", date)
                .param("b", branchId)
                .query((rs, n) -> actor.canAccessBranch(rs.getLong("branch_id")) ? row(rs) : null)
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
        record T(long branchId, int labels, boolean reprint) {}
        List<T> today = jdbc.sql("""
                SELECT branch_id, cardinality(boxes) AS labels, reprint FROM box_label_print
                WHERE printed_at >= (CAST(:d AS TIMESTAMP) AT TIME ZONE 'Asia/Tashkent') AND (CAST(:b AS BIGINT) IS NULL OR branch_id = :b)""")
                .param("d", LocalDate.now(TASHKENT).atStartOfDay())
                .param("b", branchId)
                .query((rs, n) -> new T(rs.getLong("branch_id"), rs.getInt("labels"), rs.getBoolean("reprint")))
                .list()
                .stream()
                .filter(t -> actor.canAccessBranch(t.branchId()))
                .toList();
        return new LabelList(rows, today.stream().mapToInt(T::labels).sum(), (int) today.stream().filter(T::reprint).count());
    }

    private LabelOrder one(Actor actor, long orderId, boolean lock) {
        if (lock) {
            jdbc.sql("SELECT id FROM sales_order WHERE id = :id FOR UPDATE").param("id", orderId).query(Long.class).optional();
            // Haydovchi ✓ bilan parallel: reys va bekat ham qulflanadi (yuklangan-yuklanmaganligi aniq boʻlsin)
            jdbc.sql("SELECT t.id FROM trip t JOIN trip_stop s ON s.trip_id = t.id WHERE s.order_id = :id AND s.active FOR UPDATE OF t, s")
                    .param("id", orderId).query(Long.class).list();
        }
        return jdbc.sql(LIST + " WHERE o.id = :id AND o.checked_at IS NOT NULL")
                .param("id", orderId)
                .query((rs, n) -> row(rs))
                .optional()
                .filter(o -> actor.canAccessBranch(o.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** Joylar tarkibi: original + sbor + xalta = jami joylar. */
    @Transactional
    LabelOrder saveSplit(Actor actor, long orderId, BoxSplit split) {
        LabelOrder o = one(actor, orderId, true);
        if (o.places() == null) {
            throw YuzplusException.conflict("labels.placesMissing");
        }
        if (split.original() < 0 || split.sbor() < 0 || split.bag() < 0 || split.original() + split.sbor() + split.bag() != o.places()) {
            throw YuzplusException.badRequest("labels.splitMismatch", o.places());
        }
        jdbc.sql("""
                INSERT INTO order_box_split (order_id, original, sbor, bag, updated_by) VALUES (:o, :a, :s, :x, :by)
                ON CONFLICT (order_id) DO UPDATE SET original = :a, sbor = :s, bag = :x, updated_by = :by, updated_at = now()""")
                .param("o", orderId).param("a", split.original()).param("s", split.sbor()).param("x", split.bag()).param("by", actor.employeeId())
                .update();
        audit.record(AuditEntry.of("labels.split", "sales_order", orderId).change(o.split() == null ? null : Map.of("original", o.split().original(),
                "sbor", o.split().sbor(), "bag", o.split().bag()), Map.of("original", split.original(), "sbor", split.sbor(), "bag", split.bag())));
        return one(actor, orderId, false);
    }

    /**
     * Qutilar sonini tuzatish (ET2): haydovchi hali yuklamagan bo'lsa — buyurtma va reys bekatidagi joylar soni ham o'zgaradi
     * (yetkazishga ham). Tarkib mos kelmay qolsa — o'chiriladi (qaytadan kiritiladi).
     */
    @Transactional
    LabelOrder savePlaces(Actor actor, long orderId, int places) {
        LabelOrder o = one(actor, orderId, true);
        if (!o.placesEditable()) {
            throw YuzplusException.conflict("labels.placesLocked");
        }
        if (places < 1 || places > MAX_PLACES) {
            throw YuzplusException.badRequest("labels.placesInvalid", MAX_PLACES);
        }
        int old = o.places() == null ? 0 : o.places();
        jdbc.sql("UPDATE sales_order SET places = :p, updated_at = now(), version = version + 1 WHERE id = :id")
                .param("p", places).param("id", orderId).update();
        // Rejalashtirilgan reysda — bekat va reys jami joylari ham
        jdbc.sql("""
                UPDATE trip t SET places = t.places - s.places + :p, updated_at = now(), version = t.version + 1
                FROM trip_stop s WHERE s.trip_id = t.id AND s.order_id = :o AND s.active AND s.loaded_at IS NULL AND t.status = 'PLANNED'""")
                .param("p", places).param("o", orderId).update();
        jdbc.sql("""
                UPDATE trip_stop s SET places = :p FROM trip t
                WHERE t.id = s.trip_id AND s.order_id = :o AND s.active AND s.loaded_at IS NULL AND t.status = 'PLANNED'""")
                .param("p", places).param("o", orderId).update();
        if (o.split() != null && o.split().original() + o.split().sbor() + o.split().bag() != places) {
            jdbc.sql("DELETE FROM order_box_split WHERE order_id = :o").param("o", orderId).update();
        }
        audit.record(AuditEntry.of("labels.places", "sales_order", orderId).change(Map.of("places", old), Map.of("places", places)));
        return one(actor, orderId, false);
    }

    /**
     * Chop etish (ET3): qutilar berilmasa — hammasi (1…jami), aks holda faqat tanlanganlari (qayta chop etish). Jurnalga yoziladi;
     * qaytaradi — etiketkalar ma'lumoti (chop etilgan vaqt bilan).
     */
    @Transactional
    LabelSheet print(Actor actor, long orderId, List<Integer> boxes) {
        LabelOrder o = one(actor, orderId, true);
        if (o.places() == null || o.places() < 1) {
            throw YuzplusException.conflict("labels.placesMissing");
        }
        int total = o.places();
        BoxSplit split = o.split() != null ? o.split() : new BoxSplit(total, 0, 0);
        TreeSet<Integer> chosen = new TreeSet<>();
        if (boxes == null || boxes.isEmpty()) {
            for (int i = 1; i <= total; i++) {
                chosen.add(i);
            }
        } else {
            for (Integer b : boxes) {
                if (b == null || b < 1 || b > total) {
                    throw YuzplusException.badRequest("labels.boxInvalid", total);
                }
                chosen.add(b);
            }
        }
        boolean reprint = jdbc.sql("SELECT EXISTS (SELECT 1 FROM box_label_print WHERE order_id = :o)").param("o", orderId)
                .query(Boolean.class).single();
        Instant at = jdbc.sql("""
                INSERT INTO box_label_print (order_id, branch_id, total, boxes, reprint, printed_by)
                VALUES (:o, :b, :t, CAST(:x AS INTEGER[]), :r, :by)
                RETURNING printed_at""")
                .param("o", orderId).param("b", o.branchId()).param("t", total).param("x", "{" + String.join(",", chosen.stream().map(String::valueOf).toList()) + "}").param("r", reprint)
                .param("by", actor.employeeId())
                .query((rs, n) -> rs.getTimestamp("printed_at").toInstant())
                .single();
        String seller = jdbc.sql("SELECT coalesce(nullif(btrim(legal_name), ''), name) FROM branch WHERE id = :b").param("b", o.branchId())
                .query(String.class).single();
        List<LabelBox> out = new ArrayList<>();
        for (int b : chosen) {
            out.add(new LabelBox(b, kindOf(split, b)));
        }
        audit.record(AuditEntry.of(reprint ? "labels.reprint" : "labels.print", "sales_order", orderId)
                .change(null, Map.of("boxes", chosen.size() == total ? "all" : chosen.toString(), "total", total)));
        return new LabelSheet(orderId, o.number(), seller, at, o.contract(), o.invoice(), o.customer(), o.address(), total, split, out);
    }
}
