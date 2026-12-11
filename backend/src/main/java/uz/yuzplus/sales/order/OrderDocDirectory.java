package uz.yuzplus.sales.order;

import java.sql.ResultSet;
import java.sql.SQLException;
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
import uz.yuzplus.shared.security.ClientZoneScope;

/** CHT-1/2: buyurtma — izohlar va havola kartochkasi uchun (koʻrish qoidasi Orders.find bilan bir xil). */
@Component
class OrderDocDirectory implements DocumentDirectory {

    private final JdbcClient jdbc;
    private final ClientZoneScope zoneScope;

    OrderDocDirectory(JdbcClient jdbc, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.zoneScope = zoneScope;
    }

    @Override
    public Set<DocType> types() {
        return Set.of(DocType.ORDER);
    }

    private record Row(DocRef ref, long customerId, long createdBy) {}

    @Override
    public Optional<DocRef> find(DocType type, long id, Actor actor) {
        return query("o.id = :k", id, actor);
    }

    @Override
    public Optional<DocRef> findByNumber(DocType type, String number, Actor actor) {
        return query("o.number = :k", number, actor);
    }

    private Optional<DocRef> query(String where, Object key, Actor actor) {
        if (DocType.ORDER.viewPermissions().stream().noneMatch(Authorities::has)) {
            return Optional.empty();
        }
        return jdbc.sql("""
                SELECT o.id, o.number, c.name, o.total, o.status, o.status_changed_at, o.branch_id, o.customer_id, o.created_by, o.picker_id
                FROM sales_order o JOIN counterparty c ON c.id = o.customer_id WHERE """ + " " + where)
                .param("k", key)
                .query(OrderDocDirectory::row)
                .optional()
                .filter(r -> actor.canAccessBranch(r.ref().branchId()))
                .filter(r -> zoneScope.orderVisible(r.customerId(), r.createdBy()))
                .map(Row::ref);
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        List<Long> owners = new ArrayList<>();
        owners.add(rs.getLong("created_by"));
        long picker = rs.getLong("picker_id");
        if (!rs.wasNull() && !owners.contains(picker)) {
            owners.add(picker);
        }
        DocRef ref = new DocRef(DocType.ORDER, rs.getLong("id"), rs.getString("number"), rs.getString("name"),
                rs.getBigDecimal("total").toPlainString(), rs.getString("status"), rs.getTimestamp("status_changed_at").toInstant(),
                rs.getLong("branch_id"), owners);
        return new Row(ref, rs.getLong("customer_id"), rs.getLong("created_by"));
    }
}
