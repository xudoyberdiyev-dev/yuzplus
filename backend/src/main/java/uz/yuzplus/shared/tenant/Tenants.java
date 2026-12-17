package uz.yuzplus.shared.tenant;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Faol kompaniyalar va ular boʻyicha aylanish (SA0-1).
 *
 * <p>Roʻyxat — {@code platform.company} (toʻxtatilganlardan tashqari), bir daqiqa keshlanadi; platforma jadvali hali
 * yoʻq boʻlsa (migratsiyadan oldin) yoki oʻqib boʻlmasa — faqat 1-kompaniya.
 * Rejali ishlar shu yerdan oʻtadi: har kompaniya oʻz kontekstida, bittasidagi xato qolganlarini toʻxtatmaydi; oxirida
 * birinchi xato qayta tashlanadi (rejali vazifalar ijrochisi uni «Tizim holati» jurnaliga yozadi).
 */
@Component
public class Tenants {

    private static final Logger log = LoggerFactory.getLogger(Tenants.class);

    private static final long TTL_NANOS = 60_000_000_000L;

    private record Cached(long at, List<Tenant> tenants) {}

    private final JdbcClient jdbc;
    private volatile Cached cached;

    public Tenants(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Tenant> active() {
        Cached c = cached;
        long now = System.nanoTime();
        if (c == null || now - c.at() > TTL_NANOS) {
            List<Tenant> loaded = load();
            if (loaded == null) {
                return List.of(Tenant.DEFAULT); // xato keshlanmaydi — keyingi chaqiruvda yana urinadi
            }
            c = new Cached(now, loaded);
            cached = c;
        }
        return c.tenants();
    }

    /** Kompaniya qoʻshilgan / toʻxtatilganda — keyingi chaqiruvda qayta oʻqiladi. */
    public void invalidate() {
        cached = null;
    }

    private List<Tenant> load() {
        if (jdbc == null) {
            return List.of(Tenant.DEFAULT);
        }
        try {
            List<Tenant> list = TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql(
                            "SELECT id, schema_name FROM platform.company WHERE status <> 'SUSPENDED' ORDER BY id")
                    .query((rs, n) -> new Tenant(rs.getLong(1), rs.getString(2))).list());
            return list.isEmpty() ? List.of(Tenant.DEFAULT) : List.copyOf(list);
        } catch (RuntimeException e) {
            log.warn("Kompaniyalar roʻyxati oʻqilmadi — faqat 1-kompaniya: {}", e.getMessage());
            return null;
        }
    }

    public void forEachActive(String job, Runnable task) {
        RuntimeException first = null;
        for (Tenant t : active()) {
            try {
                TenantContext.runAs(t, task);
            } catch (RuntimeException e) {
                log.error("Rejali vazifa xatosi: {} (kompaniya {})", job, t.companyId(), e);
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
