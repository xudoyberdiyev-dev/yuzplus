package uz.yuzplus.identity.company;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA6-5: texnik ishlar rejimi hozir yoqilganmi — kirish filtri har soʻrovda soʻraydi. Ochiq (tugamagan) davrlar xotirada
 * {@link #TTL} gacha saqlanadi; holat esa har chaqiruvda <b>joriy vaqt</b> bilan solishtiriladi — davr tugashi bilan kirish darhol
 * ochiladi (kesh kutilmaydi). Shu ilova nusxasida yaratish / yoqish / oʻchirish keshni darhol yangilaydi ({@link #invalidate()}),
 * boshqa nusxalarda — koʻpi bilan {@link #TTL} ichida. Bazadan oʻqib boʻlmasa — oxirgi maʼlum holat (baza ishlamasa ERP baribir ishlamaydi).
 */
@Component
public class MaintenanceGate implements uz.yuzplus.shared.maintenance.MaintenanceStatus {

    /** Yoqilgan davr: kompaniyalarga xato matnida tugash vaqti. */
    public record Window(long id, Instant startsAt, Instant endsAt, String messageLatn, String messageRu) {
        boolean covers(Instant now) {
            return !now.isBefore(startsAt) && now.isBefore(endsAt);
        }
    }

    static final Duration TTL = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(MaintenanceGate.class);

    private final JdbcClient jdbc;

    private record Snapshot(List<Window> windows, Instant loadedAt) {}

    private volatile Snapshot snapshot;
    /** {@link #invalidate()} hisoblagichi: oʻqish paytida bekor qilingan boʻlsa, eski natija keshga yozilmaydi. */
    private final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong();

    MaintenanceGate(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Hozir yoqilgan davr (boʻlmasa — boʻsh). */
    public Optional<Window> active() {
        Instant now = Instant.now();
        for (Window w : windows(now)) {
            if (w.covers(now)) {
                return Optional.of(w);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean maintenanceActive() {
        return active().isPresent();
    }

    /** Keyingi soʻrov bazadan qayta oʻqiydi. */
    public synchronized void invalidate() {
        generation.incrementAndGet();
        snapshot = null;
    }

    private List<Window> windows(Instant now) {
        Snapshot s = snapshot;
        if (s != null && now.isBefore(s.loadedAt().plus(TTL))) {
            return s.windows();
        }
        long gen = generation.get();
        try {
            List<Window> fresh = TenantContext.callPlatform(() -> jdbc.sql("""
                            SELECT id, starts_at, ends_at, message_latn, message_ru FROM platform.maintenance
                            WHERE ended_at IS NULL AND ends_at > now() ORDER BY starts_at LIMIT 20""")
                    .query((rs, n) -> new Window(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getTimestamp(3).toInstant(),
                            rs.getString(4), rs.getString(5)))
                    .list());
            synchronized (this) {
                if (generation.get() == gen) {
                    snapshot = new Snapshot(List.copyOf(fresh), now);
                }
            }
            return fresh;
        } catch (RuntimeException e) {
            log.warn("Texnik ishlar holatini oʻqib boʻlmadi: {}", e.toString());
            List<Window> last = s == null ? List.of() : s.windows();
            // Har soʻrovda bazaga urinmaslik uchun oxirgi maʼlum holat yana TTL ga saqlanadi
            synchronized (this) {
                if (generation.get() == gen) {
                    snapshot = new Snapshot(last, now);
                }
            }
            return last;
        }
    }
}
