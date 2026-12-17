package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * SA0-4 (reja 6-boʻlim «Baza roli», 7a-11): ikkinchi qavat — ulanishda kompaniya baza roli. Dastur «xato» qilib boshqa
 * kompaniya jadvaliga sxema bilan murojaat qilsa ham baza rad etadi ({@code permission denied}); platforma jadvallari faqat
 * imtiyozli blokda; bitta fizik ulanishda A → B → A va parallel oqimlarda rol aralashmaydi; ulanish foydalanuvchisi
 * superuser boʻlsa ham.
 */
@Testcontainers
class TenantRolesIT {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:18-alpine");

    static final Tenant A = Tenant.DEFAULT;
    static final Tenant B = new Tenant(2, "c_0002");

    @BeforeAll
    static void schemas() throws SQLException {
        try (HikariDataSource raw = pool(1);
                Connection c = raw.getConnection();
                Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA ext");
            st.execute("CREATE SCHEMA platform");
            st.execute("CREATE TABLE platform.account (id bigint PRIMARY KEY, login text NOT NULL)");
            st.execute("INSERT INTO platform.account VALUES (1, 'egasi')");
            st.execute("CREATE TABLE platform.spring_session (primary_id text PRIMARY KEY, principal_name text)");
            st.execute("CREATE TABLE platform.spring_session_attributes (session_primary_id text, attribute_name text)");
            st.execute("CREATE TABLE platform.login_throttle (login text PRIMARY KEY)");
            st.execute("CREATE TABLE public.item (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, code text UNIQUE, owner text NOT NULL)");
            st.execute("INSERT INTO public.item (code, owner) VALUES ('X1', 'A')");
            st.execute("CREATE SCHEMA c_0002");
            st.execute("CREATE TABLE c_0002.item (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, code text UNIQUE, owner text NOT NULL)");
            st.execute("INSERT INTO c_0002.item (code, owner) VALUES ('X1', 'B')");
        }
        try (HikariDataSource raw = pool(2)) {
            TenantDataSource ds = new TenantDataSource(raw, true);
            TenantRoles.ensureAll(ds, List.of(A, B));
            TenantRoles.ensureAll(ds, List.of(A, B)); // takror — xavfsiz
        }
    }

    private boolean strictBefore;

    @BeforeEach
    void remember() {
        strictBefore = TenantContext.strict();
        TenantContext.setStrict(true);
        TenantContext.markReady();
    }

    @AfterEach
    void restore() {
        TenantContext.setStrict(strictBefore);
    }

    @Test
    void companyRoleCannotReadAnotherCompanyEvenWithSchemaPrefix() throws Exception {
        try (HikariDataSource raw = pool(1)) {
            TenantDataSource ds = new TenantDataSource(raw, true);
            assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT owner FROM item WHERE code = 'X1'"))).isEqualTo("B");
            assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT current_user"))).isEqualTo("yz_c_0002");
            // «unutilgan» sxema: B konteksida 1-kompaniya jadvali
            assertThatThrownBy(() -> TenantContext.callAs(B, () -> one(ds, "SELECT owner FROM public.item WHERE code = 'X1'")))
                    .hasStackTraceContaining("permission denied");
            // va aksincha
            assertThatThrownBy(() -> TenantContext.callAs(A, () -> one(ds, "SELECT owner FROM c_0002.item WHERE code = 'X1'")))
                    .hasStackTraceContaining("permission denied");
            // platforma hisoblari — kompaniya rolida yoʻq, imtiyozli blokda bor
            assertThatThrownBy(() -> TenantContext.callAs(A, () -> one(ds, "SELECT login FROM platform.account")))
                    .hasStackTraceContaining("permission denied");
            assertThat(TenantContext.callPlatform(() -> one(ds, "SELECT login FROM platform.account"))).isEqualTo("egasi");
            // sessiyalar jadvali — kompaniya rolida ham (kirish va parol almashtirish soʻrovlari)
            assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT count(*)::text FROM platform.spring_session"))).isEqualTo("0");
            // oʻz jadvaliga yozish (identity ketma-ketligi bilan)
            assertThat(TenantContext.callAs(B, () -> one(ds, "INSERT INTO item (code, owner) VALUES ('Y" + System.nanoTime()
                    + "', 'B') RETURNING owner"))).isEqualTo("B");
        }
    }

    @Test
    void roleSwitchesOnTheSamePhysicalConnection() throws Exception {
        try (HikariDataSource raw = pool(1)) {
            TenantDataSource ds = new TenantDataSource(raw, true);
            for (int i = 0; i < 12; i++) {
                Tenant t = i % 2 == 0 ? A : B;
                assertThat(TenantContext.callAs(t, () -> one(ds, "SELECT current_user"))).isEqualTo(t.dbRole());
                assertThat(TenantContext.callPlatform(() -> one(ds, "SELECT current_user"))).isEqualTo(PG.getUsername());
            }
            // kontekst yoʻq (qatʼiy) — boʻsh sxema, rolsiz; jadval topilmaydi
            assertThatThrownBy(() -> one(ds, "SELECT owner FROM item")).hasStackTraceContaining("does not exist");
        }
    }

    @Test
    void parallelCompaniesKeepTheirRoles() throws Exception {
        try (HikariDataSource raw = pool(3)) {
            TenantDataSource ds = new TenantDataSource(raw, true);
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int w = 0; w < 6; w++) {
                    Tenant t = w % 2 == 0 ? A : B;
                    futures.add(pool.submit(() -> {
                        for (int i = 0; i < 100; i++) {
                            String got = TenantContext.callAs(t, () -> one(ds, "SELECT current_user || ':' || (SELECT owner FROM item WHERE code = 'X1')"));
                            assertThat(got).isEqualTo(t.dbRole() + ":" + (t == A ? "A" : "B"));
                        }
                    }));
                }
                for (Future<?> f : futures) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void rolesOffKeepsTheConnectionUser() throws Exception {
        try (HikariDataSource raw = pool(1)) {
            TenantDataSource ds = new TenantDataSource(raw);
            assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT current_user"))).isEqualTo(PG.getUsername());
        }
    }

    private static String one(TenantDataSource ds, String sql) {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HikariDataSource pool(int size) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(PG.getJdbcUrl() + (PG.getJdbcUrl().contains("?") ? "&" : "?") + "prepareThreshold=1");
        cfg.setUsername(PG.getUsername());
        cfg.setPassword(PG.getPassword());
        cfg.setMaximumPoolSize(size);
        return new HikariDataSource(cfg);
    }
}
