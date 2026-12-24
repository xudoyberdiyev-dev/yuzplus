package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * SA0-1: ulanish kompaniya sxemasiga yoʻnaltiriladi, kontekstsiz ulanish qatʼiy rejimda xato beradi (fail-closed),
 * bitta fizik ulanish A → B → A almashganda (tayyorlangan soʻrovlar bilan ham) maʼlumot aralashmaydi, parallel holat.
 */
@Testcontainers
class TenantDataSourceIT {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:18-alpine");

    static final Tenant A = Tenant.DEFAULT;
    static final Tenant B = new Tenant(2, "c_0002");

    @BeforeAll
    static void schemas() throws SQLException {
        try (HikariDataSource raw = pool(1, true);
                Connection c = raw.getConnection();
                Statement st = c.createStatement()) {
            st.execute("CREATE TABLE public.item (code text PRIMARY KEY, owner text NOT NULL)");
            st.execute("INSERT INTO public.item VALUES ('X1', 'A')");
            st.execute("CREATE SCHEMA c_0002");
            st.execute("CREATE TABLE c_0002.item (code text PRIMARY KEY, owner text NOT NULL)");
            st.execute("INSERT INTO c_0002.item VALUES ('X1', 'B')"); // bir xil kod — ikkala kompaniyada
        }
    }

    private boolean strictBefore;

    @org.junit.jupiter.api.BeforeEach
    void remember() {
        strictBefore = TenantContext.strict();
        TenantContext.setStrict(false);
    }

    @AfterEach
    void restore() {
        TenantContext.setStrict(strictBefore);
    }

    @Test
    void routesEachConnectionToItsCompanySchema() throws Exception {
        try (HikariDataSource raw = pool(1, true)) {
            TenantDataSource ds = new TenantDataSource(raw);
            assertThat(TenantContext.callAs(A, () -> owner(ds))).isEqualTo("A");
            assertThat(TenantContext.callAs(B, () -> owner(ds))).isEqualTo("B");
            assertThat(TenantContext.callAs(A, () -> owner(ds))).isEqualTo("A");
        }
    }

    @Test
    void sameConnectionWithServerPreparedStatementsDoesNotLeak() throws Exception {
        try (HikariDataSource raw = pool(1, true)) {
            TenantDataSource ds = new TenantDataSource(raw);
            for (int i = 0; i < 20; i++) { // prepareThreshold=1 — soʻrov serverda tayyorlangan holda qayta ishlatiladi
                Tenant t = i % 2 == 0 ? A : B;
                assertThat(TenantContext.callAs(t, () -> owner(ds))).isEqualTo(t == A ? "A" : "B");
            }
        }
    }

    @Test
    void strictModeWithoutContextFails() throws Exception {
        TenantContext.markReady();
        TenantContext.setStrict(true);
        try (HikariDataSource raw = pool(1, true)) {
            TenantDataSource ds = new TenantDataSource(raw);
            assertThatThrownBy(() -> owner(ds)).hasStackTraceContaining("does not exist");
            // keyin kontekst bilan — oʻsha ulanish toʻgʻri kompaniyaga qaytadi
            assertThat(TenantContext.callAs(B, () -> owner(ds))).isEqualTo("B");
        }
    }

    @Test
    void lenientModeWithoutContextUsesFirstCompanyAndCounts() throws Exception {
        try (HikariDataSource raw = pool(1, true)) {
            TenantDataSource ds = new TenantDataSource(raw);
            long before = TenantContext.fallbacks();
            TenantContext.callAs(B, () -> owner(ds)); // ulanish B da qoldi
            assertThat(unchecked(() -> owner(ds))).isEqualTo("A");
            assertThat(TenantContext.fallbacks()).isGreaterThan(before);
        }
    }

    @Test
    void rolledBackTransactionKeepsRouting() throws Exception {
        for (boolean autoCommit : new boolean[] {true, false}) {
            try (HikariDataSource raw = pool(1, autoCommit)) {
                TenantDataSource ds = new TenantDataSource(raw);
                TenantContext.runAs(B, () -> {
                    try (Connection c = ds.getConnection()) {
                        c.setAutoCommit(false);
                        try (Statement st = c.createStatement()) {
                            st.execute("SELECT 1");
                        }
                        c.rollback();
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                });
                // SET tranzaksiya bilan bekor boʻlmagan: keshdagi qiymat haqiqatga mos
                assertThat(TenantContext.callAs(B, () -> owner(ds))).isEqualTo("B");
                assertThat(TenantContext.callAs(B, () -> searchPath(ds))).startsWith("c_0002");
            }
        }
    }

    /**
     * Flyway ishidan keyin ulanishda {@code SET ROLE '<foydalanuvchi>'} qoladi ({@code SHOW role} «none» emas). Ulanish hovuzga
     * qaytgach ham rol «none» ga qaytariladi — aks holda kompaniya doirasidagi platforma funksiyalari (P14) soʻrovni rad etadi
     * (e2e «Barcha filiallarga ruxsat berish» beqarorligi). Ikkinchi qavat oʻchiq (standart) holat.
     */
    @Test
    void roleLeftByMigrationToolIsReset() throws Exception {
        try (HikariDataSource raw = pool(1, true)) {
            TenantDataSource ds = new TenantDataSource(raw, false);
            TenantContext.runElevated(A, () -> {
                try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
                    st.execute("SET ROLE '" + PG.getUsername() + "'"); // Flyway doRestoreOriginalState kabi
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            ds.forgetAll(); // TenantMigrations — migratsiyalardan keyin
            assertThat(TenantContext.callAs(A, () -> role(ds))).isEqualTo("none");
            assertThat(TenantContext.callAs(B, () -> role(ds))).isEqualTo("none");
            assertThat(TenantContext.callAs(A, () -> owner(ds))).isEqualTo("A");
        }
    }

    /** Ikkinchi qavat yoqilgan: Flyway qoldirgan rol kompaniya roliga qaytariladi. */
    @Test
    void roleLeftByMigrationToolIsResetWithDbRoles() throws Exception {
        try (HikariDataSource raw = pool(1, true)) {
            try (Connection c = raw.getConnection(); Statement st = c.createStatement()) {
                for (Tenant t : new Tenant[] {A, B}) {
                    st.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + t.dbRole() + "') THEN CREATE ROLE "
                            + t.dbRole() + " NOLOGIN; END IF; END $$");
                    st.execute("GRANT " + t.dbRole() + " TO CURRENT_USER");
                }
            }
            TenantDataSource ds = new TenantDataSource(raw, true);
            TenantContext.runElevated(A, () -> {
                try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
                    st.execute("SET ROLE '" + PG.getUsername() + "'");
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            ds.forgetAll();
            assertThat(TenantContext.callAs(A, () -> role(ds))).isEqualTo(A.dbRole());
            assertThat(TenantContext.callAs(B, () -> role(ds))).isEqualTo(B.dbRole());
            TenantContext.runElevated(A, () -> assertThat(role(ds)).isEqualTo("none"));
        }
    }

    @Test
    void parallelCompaniesNeverSeeEachOther() throws Exception {
        try (HikariDataSource raw = pool(3, true)) {
            TenantDataSource ds = new TenantDataSource(raw);
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Future<Boolean>> results = new ArrayList<>();
                for (int w = 0; w < 6; w++) {
                    Tenant t = w % 2 == 0 ? A : B;
                    String expected = t == A ? "A" : "B";
                    results.add(pool.submit(() -> {
                        for (int i = 0; i < 200; i++) {
                            if (!expected.equals(TenantContext.callAs(t, () -> owner(ds)))) {
                                return false;
                            }
                        }
                        return true;
                    }));
                }
                for (Future<Boolean> f : results) {
                    assertThat(f.get()).isTrue();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void contextIsPassedToBackgroundThreadAndRestored() throws Exception {
        try (HikariDataSource raw = pool(1, true)) {
            TenantDataSource ds = new TenantDataSource(raw);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Runnable[] task = new Runnable[1];
                String[] seen = new String[1];
                TenantContext.runAs(B, () -> task[0] = TenantContext.wrap(() -> {
                    seen[0] = owner(ds);
                }));
                pool.submit(task[0]).get();
                assertThat(seen[0]).isEqualTo("B");
                assertThat(pool.submit(() -> TenantContext.current().isPresent()).get()).isFalse();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private static String owner(TenantDataSource ds) {
        return unchecked(() -> {
            try (Connection c = ds.getConnection();
                    PreparedStatement ps = c.prepareStatement("SELECT owner FROM item WHERE code = ?")) {
                ps.setString(1, "X1");
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getString(1);
                }
            }
        });
    }

    private static String role(TenantDataSource ds) {
        return unchecked(() -> {
            try (Connection c = ds.getConnection();
                    Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SHOW role")) {
                rs.next();
                return rs.getString(1);
            }
        });
    }

    private static String searchPath(TenantDataSource ds) {
        return unchecked(() -> {
            try (Connection c = ds.getConnection();
                    Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SHOW search_path")) {
                rs.next();
                return rs.getString(1);
            }
        });
    }

    interface SqlCall<T> {
        T call() throws SQLException;
    }

    private static <T> T unchecked(SqlCall<T> call) {
        try {
            return call.call();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HikariDataSource pool(int size, boolean autoCommit) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?") + "prepareThreshold=1");
        cfg.setUsername(PG.getUsername());
        cfg.setPassword(PG.getPassword());
        cfg.setMaximumPoolSize(size);
        cfg.setAutoCommit(autoCommit);
        return new HikariDataSource(cfg);
    }
}
