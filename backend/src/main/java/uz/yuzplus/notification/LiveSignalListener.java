package uz.yuzplus.notification;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * PostgreSQL {@code LISTEN yuzplus_live} (V32 triggerlari): hujjat tranzaksiyasi yakunlangach keladigan «mavzu:filial»
 * signallarini ochiq oynalarga uzatadi. Alohida ulanishda; uzilsa 5 soniyadan keyin qayta ulanadi. Signal yo'qolsa
 * ham sahifalar so'rov oralig'i bilan yangilanadi (zaxira).
 */
@Component
class LiveSignalListener implements SmartLifecycle {

    static final String CHANNEL = "yuzplus_live";
    private static final int POLL_MS = 5_000;
    private static final long RETRY_MS = 5_000;
    private static final Logger log = LoggerFactory.getLogger(LiveSignalListener.class);

    private final DataSource dataSource;
    private final NotificationStream stream;
    private volatile boolean running;
    private volatile boolean listening;
    private Thread thread;

    private final Tenants tenants;

    LiveSignalListener(DataSource dataSource, NotificationStream stream, Tenants tenants) {
        this.tenants = tenants;
        this.dataSource = dataSource;
        this.stream = stream;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = Thread.ofPlatform().daemon().name("live-signal-listener").start(() -> TenantContext.runAs(Tenant.DEFAULT, this::loop)); // SA0-1: LISTEN butun baza boʻyicha; ulanish 1-kompaniyada
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Testlar uchun: LISTEN o'rnatilganmi. */
    boolean listening() {
        return listening;
    }

    private void loop() {
        while (running) {
            try (Connection c = dataSource.getConnection()) {
                c.setAutoCommit(true);
                try (Statement s = c.createStatement()) {
                    s.execute("LISTEN " + CHANNEL);
                }
                PGConnection pg = c.unwrap(PGConnection.class);
                listening = true;
                while (running) {
                    PGNotification[] batch = pg.getNotifications(POLL_MS);
                    if (batch != null) {
                        for (PGNotification n : batch) {
                            dispatch(n.getParameter());
                        }
                    }
                }
            } catch (SQLException | RuntimeException e) {
                listening = false;
                if (running) {
                    log.warn("Real vaqt signallari ulanishi uzildi, qayta ulanadi: {}", e.getMessage());
                    sleep();
                }
            }
        }
        listening = false;
    }

    /**
     * «orders:12» → 1-kompaniya, mavzu «orders», filial 12; «c_0002|orders:12» → shu sxemadagi kompaniya (SA0-4, V161).
     * Notoʻgʻri koʻrinishdagi yoki nomaʼlum (toʻxtatilgan) kompaniya signali eʼtiborsiz qoldiriladi.
     */
    void dispatch(String payload) {
        if (payload == null) {
            return;
        }
        long company = Tenant.DEFAULT.companyId();
        String rest = payload;
        int bar = payload.indexOf('|');
        if (bar >= 0) {
            String schema = payload.substring(0, bar);
            java.util.Optional<Tenant> t;
            try {
                t = tenants.active().stream().filter(x -> x.schema().equals(schema)).findFirst();
            } catch (RuntimeException e) {
                log.warn("Real vaqt signali oʻtkazib yuborildi: kompaniyalar roʻyxati nomaʼlum");
                return;
            }
            if (t.isEmpty()) {
                return;
            }
            company = t.get().companyId();
            rest = payload.substring(bar + 1);
        }
        int i = rest.indexOf(':');
        if (i <= 0) {
            return;
        }
        try {
            stream.broadcast(company, rest.substring(0, i), Long.parseLong(rest.substring(i + 1)));
        } catch (NumberFormatException e) {
            log.debug("Noto'g'ri signal: {}", payload);
        }
    }

    private void sleep() {
        try {
            Thread.sleep(RETRY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
