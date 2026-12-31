package uz.yuzplus.catalog.counterparty;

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

/** CHT-1: mijoz kartasi izohlari. Koʻrish — clients.view / suppliers.view, operator — faqat oʻz zonasi mijozlari. */
@Component
class CounterpartyDocDirectory implements DocumentDirectory {

    private final JdbcClient jdbc;
    private final ClientZoneScope zoneScope;

    CounterpartyDocDirectory(JdbcClient jdbc, ClientZoneScope zoneScope) {
        this.jdbc = jdbc;
        this.zoneScope = zoneScope;
    }

    @Override
    public Set<DocType> types() {
        return Set.of(DocType.CUSTOMER);
    }

    @Override
    public Optional<DocRef> find(DocType type, long id, Actor actor) {
        if (DocType.CUSTOMER.viewPermissions().stream().noneMatch(Authorities::has)) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT id, tin, name FROM counterparty WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new DocRef(DocType.CUSTOMER, rs.getLong(1), rs.getString(2), rs.getString(3), null, null, null, null, null))
                .optional()
                .filter(r -> zoneScope.counterpartyVisible(r.id()));
    }

    @Override
    public Optional<DocRef> findByNumber(DocType type, String number, Actor actor) {
        return Optional.empty();
    }
}
