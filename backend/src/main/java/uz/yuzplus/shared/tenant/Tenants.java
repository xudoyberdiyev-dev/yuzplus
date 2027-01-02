package uz.yuzplus.shared.tenant;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.error.YuzplusException;

/**
 * Faol kompaniyalar va ular boʻyicha aylanish (SA0-1).
 *
 * <p>Roʻyxat — {@code platform.company} (toʻxtatilganlardan tashqari), bir daqiqa keshlanadi. Oʻqib boʻlmasa — oxirgi
 * toʻgʻri roʻyxat ({@link #STALE_NANOS} gacha: toʻxtatilgan kompaniya uzoq ochiq qolmasin); u ham boʻlmasa — qatʼiy rejimda
 * «nomaʼlum» ({@link #active()} 503 tashlaydi), yumshoq rejimda faqat 1-kompaniya.
 * Rejali ishlar shu yerdan oʻtadi: har kompaniya oʻz kontekstida, bittasidagi xato qolganlarini toʻxtatmaydi; oxirida
 * birinchi xato qayta tashlanadi (rejali vazifalar ijrochisi uni «Tizim holati» jurnaliga yozadi).
 */
@Component
public class Tenants {

    private static final Logger log = LoggerFactory.getLogger(Tenants.class);

    private static final long TTL_NANOS = 60_000_000_000L;

    /** Xatodan keyin oxirgi roʻyxat bilan ishlab, bazaga qayta urinish oraligʻi. */
    static final long RETRY_NANOS = 5_000_000_000L;
    /** Oxirgi toʻgʻri roʻyxat shundan eski boʻlsa ishlatilmaydi (10 daqiqa). */
    static final long STALE_NANOS = 600_000_000_000L;

    /** {@code at} — bazadan oʻqilgan vaqt, {@code until} — shu vaqtgacha qayta oʻqilmaydi; {@code tenants == null} — bekor qilingan. */
    private record Cached(long at, long until, List<Tenant> tenants) {}

    private final JdbcClient jdbc;
    private final LongSupplier nanos;
    private final AtomicReference<Cached> cached = new AtomicReference<>();

    @Autowired
    public Tenants(JdbcClient jdbc) {
        this(jdbc, System::nanoTime);
    }

    Tenants(JdbcClient jdbc, LongSupplier nanos) {
        this.jdbc = jdbc;
        this.nanos = nanos;
    }

    /** @throws YuzplusException 503 — qatʼiy rejimda roʻyxat nomaʼlum (oʻqilmadi, oxirgisi yoʻq yoki juda eski) */
    public List<Tenant> active() {
        Cached c = cached.get();
        long now = nanos.getAsLong();
        if (c != null && c.tenants() != null && now - c.until() <= 0) {
            return c.tenants();
        }
        List<Tenant> loaded = load();
        if (loaded != null) {
            // compareAndSet: oʻqish paytida bekor qilingan (invalidate) boʻlsa, eski natija keshga yozilmaydi
            cached.compareAndSet(c, new Cached(now, now + TTL_NANOS, loaded));
            return loaded;
        }
        now = nanos.getAsLong(); // xato ulanish kutilishidan keyin kelgan boʻlishi mumkin
        if (c != null && c.tenants() != null && now - c.at() < STALE_NANOS) {
            long until = now + Math.min(RETRY_NANOS, STALE_NANOS - 1 - (now - c.at()));
            cached.compareAndSet(c, new Cached(c.at(), until, c.tenants()));
            return c.tenants();
        }
        if (TenantContext.strict()) {
            throw new YuzplusException(HttpStatus.SERVICE_UNAVAILABLE, "error.page.unavailableText");
        }
        return List.of(Tenant.DEFAULT); // xato keshlanmaydi — keyingi chaqiruvda yana urinadi
    }

    /** Kompaniya qoʻshilgan / toʻxtatilganda — keyingi chaqiruvda qayta oʻqiladi. */
    public void invalidate() {
        cached.set(new Cached(0, 0, null)); // har safar yangi obyekt — parallel oʻqish uni ustidan yozmaydi
    }

    private List<Tenant> load() {
        if (jdbc == null) {
            return List.of(Tenant.DEFAULT);
        }
        try {
            List<Tenant> list = TenantContext.callPlatform(() -> jdbc.sql(
                            "SELECT id, schema_name FROM platform.company WHERE status <> 'SUSPENDED' ORDER BY id")
                    .query((rs, n) -> new Tenant(rs.getLong(1), rs.getString(2))).list());
            return list.isEmpty() ? List.of(Tenant.DEFAULT) : List.copyOf(list);
        } catch (RuntimeException e) {
            log.warn("Kompaniyalar roʻyxati oʻqilmadi: {}", e.getMessage());
            return null;
        }
    }

    public void forEachActive(String job, Runnable task) {
        List<Tenant> companies;
        try {
            companies = active();
        } catch (RuntimeException e) {
            log.error("Rejali vazifa bajarilmadi: {} — kompaniyalar roʻyxati nomaʼlum", job, e);
            throw e;
        }
        RuntimeException first = null;
        for (Tenant t : companies) {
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
