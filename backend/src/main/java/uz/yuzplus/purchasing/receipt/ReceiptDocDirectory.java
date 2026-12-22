package uz.yuzplus.purchasing.receipt;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.docs.DocRef;
import uz.yuzplus.shared.docs.DocType;
import uz.yuzplus.shared.docs.DocumentDirectory;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.Authorities;

/** CHT-1/2: kirim (KR) va kutilayotgan kirim (KK). Summa (tannarx) — faqat {@code prices.cost} ruxsati bilan. */
@Component
class ReceiptDocDirectory implements DocumentDirectory {

    private final JdbcClient jdbc;

    ReceiptDocDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<DocType> types() {
        return Set.of(DocType.RECEIPT, DocType.EXPECTED_RECEIPT);
    }

    @Override
    public Optional<DocRef> find(DocType type, long id, Actor actor) {
        return query(type, "d.id = :k", id, actor);
    }

    @Override
    public Optional<DocRef> findByNumber(DocType type, String number, Actor actor) {
        return query(type, "d.number = :k", number, actor);
    }

    private Optional<DocRef> query(DocType type, String where, Object key, Actor actor) {
        if (type.viewPermissions().stream().noneMatch(Authorities::has)) {
            return Optional.empty();
        }
        boolean cost = Authorities.has("prices.cost");
        String sql = type == DocType.RECEIPT
                ? """
                  SELECT d.id, d.number, c.name, d.status, d.updated_at AS since, d.branch_id, d.created_by, d.owner_id,
                         (SELECT sum(yuzplus_qty_amount(l.price, l.qty, l.product_id)) FROM receipt_line l WHERE l.receipt_id = d.id) AS amount
                  FROM receipt d JOIN counterparty c ON c.id = d.supplier_id WHERE"""
                : """
                  SELECT d.id, d.number, c.name, d.status, d.updated_at AS since, d.branch_id, d.created_by, NULL::bigint AS owner_id,
                         d.total_amount AS amount
                  FROM expected_receipt d JOIN counterparty c ON c.id = d.supplier_id WHERE""";
        return jdbc.sql(sql + " " + where)
                .param("k", key)
                .query((rs, n) -> row(type, rs, cost))
                .optional()
                .filter(r -> actor.canAccessBranch(r.branchId()));
    }

    private static DocRef row(DocType type, ResultSet rs, boolean cost) throws SQLException {
        List<Long> owners = new ArrayList<>();
        owners.add(rs.getLong("created_by"));
        long owner = rs.getLong("owner_id");
        if (!rs.wasNull() && !owners.contains(owner)) {
            owners.add(owner);
        }
        java.math.BigDecimal amount = rs.getBigDecimal("amount");
        Timestamp since = rs.getTimestamp("since");
        return new DocRef(type, rs.getLong("id"), rs.getString("number"), rs.getString("name"),
                cost && amount != null ? amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() : null, rs.getString("status"),
                since == null ? null : since.toInstant(), rs.getLong("branch_id"), owners);
    }
}
