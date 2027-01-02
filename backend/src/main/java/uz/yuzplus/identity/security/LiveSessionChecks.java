package uz.yuzplus.identity.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.security.LiveSessionCheck;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Ochiq bildirishnomalar oqimining seansi/tokeni va xodim doirasi hali oʻzgarmaganmi ({@link LiveSessionCheck}). Obunada
 * xodimning doira izi olinadi ({@link SessionFreshnessFilter} tekshiradigan maydonlar + rol holati); davriy tekshiruvda bitta
 * partiyali soʻrov bilan solishtiriladi. Doira yoki hisob oʻzgarsa — ulanish yopiladi, brauzer qayta ulanadi va kirish filtri
 * yangi doirani (yoki 401) beradi.
 */
@Component
class LiveSessionChecks implements LiveSessionCheck {

    private static final Logger log = LoggerFactory.getLogger(LiveSessionChecks.class);

    private static final String FINGERPRINTS = """
            SELECT e.id, concat_ws('|', e.login, e.status, e.password_hash, coalesce(e.branch_id::text, '-'),
                       (e.all_branches OR r.scope = 'all')::text, r.code, r.perm_version::text, r.active::text) AS fp
            FROM employee e JOIN role r ON r.id = e.role_id
            WHERE e.id IN (:ids)""";

    private final JdbcClient jdbc;

    LiveSessionChecks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Ticket> capture(HttpServletRequest request, long employeeId) {
        long company = TenantContext.effective().companyId();
        String bearer = MobileTokens.bearer(request.getHeader("Authorization"));
        String sessionId = null;
        String tokenHash = null;
        if (bearer != null) {
            tokenHash = MobileTokens.hash(bearer);
        } else {
            HttpSession session = request.getSession(false);
            if (session == null) {
                return Optional.empty();
            }
            sessionId = session.getId();
        }
        Optional<String> fp = Optional.ofNullable(fingerprints(List.of(employeeId)).get(employeeId));
        String sid = sessionId;
        String th = tokenHash;
        return fp.map(f -> new Ticket(company, employeeId, sid, th, f));
    }

    @Override
    public Set<Ticket> stale(Collection<Ticket> tickets) {
        if (tickets.isEmpty()) {
            return Set.of();
        }
        Set<String> sessions;
        Map<Long, Tenant> companies;
        try {
            sessions = liveSessions(tickets.stream().map(Ticket::sessionId).filter(s -> s != null).collect(Collectors.toSet()));
            companies = activeCompanies(tickets.stream().map(Ticket::companyId).collect(Collectors.toSet()));
        } catch (RuntimeException e) {
            // platforma bazasi vaqtincha ishlamasa — hammani yopib yubormaymiz; keyingi tekshiruvda yana
            log.warn("Ochiq oqimlar seansini tekshirib boʻlmadi", e);
            return Set.of();
        }
        Set<Ticket> stale = new HashSet<>();
        Map<Long, List<Ticket>> byCompany = tickets.stream().collect(Collectors.groupingBy(Ticket::companyId));
        byCompany.forEach((companyId, list) -> {
            Tenant tenant = companies.get(companyId);
            if (tenant == null) {
                stale.addAll(list); // kompaniya toʻxtatilgan yoki oʻchirilgan
                return;
            }
            try {
                Map<Long, String> fps = TenantContext.callAs(tenant,
                        () -> fingerprints(list.stream().map(Ticket::employeeId).collect(Collectors.toSet())));
                Set<String> tokens = TenantContext.callAs(tenant,
                        () -> liveTokens(list.stream().map(Ticket::tokenHash).filter(h -> h != null).collect(Collectors.toSet())));
                for (Ticket t : list) {
                    boolean sessionGone = t.sessionId() != null ? !sessions.contains(t.sessionId()) : !tokens.contains(t.tokenHash());
                    if (sessionGone || !t.fingerprint().equals(fps.get(t.employeeId()))) {
                        stale.add(t);
                    }
                }
            } catch (RuntimeException e) {
                // bitta kompaniya sxemasi xato bersa — uning oqimlari ochiq qoladi, boshqa kompaniyalar baribir tekshiriladi
                log.warn("Kompaniya {} ochiq oqimlarini tekshirib boʻlmadi", companyId, e);
            }
        });
        return stale;
    }

    private Map<Long, String> fingerprints(Collection<Long> employeeIds) {
        if (employeeIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> out = new HashMap<>();
        jdbc.sql(FINGERPRINTS).param("ids", employeeIds)
                .query((rs, n) -> Map.entry(rs.getLong("id"), rs.getString("fp")))
                .list()
                .forEach(en -> out.put(en.getKey(), fingerprint(en.getValue())));
        return out;
    }

    /** Parol xeshi izda ochiq saqlanmaydi — uning SHA-256 i (kirish seansidagi parol izi bilan bir xil usul). */
    private static String fingerprint(String raw) {
        return SessionPermStamp.passwordStamp(raw);
    }

    private Set<String> liveSessions(Set<String> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        long now = System.currentTimeMillis();
        return Set.copyOf(TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT session_id FROM platform.spring_session WHERE session_id IN (:ids) AND expiry_time > :now")
                .param("ids", ids).param("now", now).query(String.class).list()));
    }

    private Set<String> liveTokens(Set<String> hashes) {
        if (hashes.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("""
                        SELECT token_hash FROM mobile_device_token
                        WHERE token_hash IN (:h) AND revoked_at IS NULL
                          AND last_used_at > now() - CAST(:idle || ' days' AS interval)
                          AND created_at > now() - CAST(:max || ' days' AS interval)""")
                .param("h", hashes).param("idle", MobileTokens.IDLE_DAYS).param("max", MobileTokens.MAX_DAYS)
                .query(String.class).list());
    }

    /** 1-kompaniya (public) toʻxtatilmaydi va platforma roʻyxatida boʻlmasligi mumkin — doim faol. */
    private Map<Long, Tenant> activeCompanies(Set<Long> ids) {
        Map<Long, Tenant> out = new HashMap<>();
        Set<Long> others = new HashSet<>(ids);
        if (others.remove(Tenant.DEFAULT.companyId())) {
            out.put(Tenant.DEFAULT.companyId(), Tenant.DEFAULT);
        }
        if (!others.isEmpty()) {
            TenantContext.callPlatform(() -> jdbc.sql(
                            "SELECT id, schema_name FROM platform.company WHERE id IN (:ids) AND status <> 'SUSPENDED'")
                    .param("ids", others)
                    .query((rs, n) -> new Tenant(rs.getLong(1), rs.getString(2)))
                    .list())
                    .forEach(t -> out.put(t.companyId(), t));
        }
        return out;
    }
}
