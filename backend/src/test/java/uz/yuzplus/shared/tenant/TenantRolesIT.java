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
            st.execute("CREATE TABLE platform.spring_session (primary_id text PRIMARY KEY, principal_name text, session_id text)");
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
            // seanslar va kirish chegarasi jadvallari — faqat platforma darajasida (Spring Session alohida ulanish bilan)
            for (String q : PLATFORM_ONLY) {
                assertThatThrownBy(() -> TenantContext.callAs(B, () -> one(ds, q))).as(q).hasStackTraceContaining("permission denied");
            }
            assertThat(TenantContext.callPlatform(() -> one(ds, "SELECT count(*)::text FROM platform.spring_session"))).isEqualTo("0");
            // oʻz jadvaliga yozish (identity ketma-ketligi bilan)
            assertThat(TenantContext.callAs(B, () -> one(ds, "INSERT INTO item (code, owner) VALUES ('Y" + System.nanoTime()
                    + "', 'B') RETURNING owner"))).isEqualTo("B");
        }
    }

    /** Kompaniya rolida rad etilishi shart boʻlgan platforma texnik jadvallari soʻrovlari. */
    static final List<String> PLATFORM_ONLY = List.of(
            "SELECT session_id FROM platform.spring_session",
            "SELECT count(*)::text FROM platform.spring_session_attributes",
            "WITH d AS (DELETE FROM platform.spring_session RETURNING 1) SELECT count(*)::text FROM d",
            "WITH u AS (UPDATE platform.spring_session SET principal_name = 'x' RETURNING 1) SELECT count(*)::text FROM u",
            "SELECT count(*)::text FROM platform.login_throttle",
            "WITH i AS (INSERT INTO platform.login_throttle VALUES ('x') RETURNING 1) SELECT count(*)::text FROM i");

    /** Avvalgi versiyada berilgan ruxsatlar mavjud rollardan ham olinadi (ishga tushishdagi {@code ensure}). */
    @Test
    void existingRolesLoseSessionTableGrants() throws Exception {
        try (HikariDataSource raw = pool(1)) {
            try (Connection c = raw.getConnection(); Statement st = c.createStatement()) {
                st.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON platform.spring_session, platform.spring_session_attributes, "
                        + "platform.login_throttle TO " + B.dbRole());
            }
            TenantDataSource ds = new TenantDataSource(raw, true);
            assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT count(*)::text FROM platform.spring_session"))).isEqualTo("0");
            TenantRoles.ensureAll(ds, List.of(A, B));
            for (Tenant t : List.of(A, B)) {
                for (String q : PLATFORM_ONLY) {
                    assertThatThrownBy(() -> TenantContext.callAs(t, () -> one(ds, q))).as(t + " " + q)
                            .hasStackTraceContaining("permission denied");
                }
            }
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
    void platformFunctionsWorkOnlyForCallerCompany() throws Exception {
        try (HikariDataSource raw = pool(1)) {
            try (Connection c = raw.getConnection(); Statement st = c.createStatement()) {
                st.execute("ALTER TABLE platform.spring_session ADD COLUMN IF NOT EXISTS session_id text");
                st.execute("ALTER TABLE platform.spring_session_attributes ADD COLUMN IF NOT EXISTS attribute_bytes bytea");
                st.execute("CREATE TABLE IF NOT EXISTS platform.company (id bigint PRIMARY KEY, schema_name text NOT NULL)");
                st.execute("INSERT INTO platform.company VALUES (1, 'public'), (2, 'c_0002') ON CONFLICT DO NOTHING");
                st.execute("CREATE TABLE IF NOT EXISTS platform.membership (account_id bigint, company_id bigint, employee_id bigint)");
                st.execute("INSERT INTO platform.membership VALUES (1, 1, 1)");
                st.execute("CREATE TABLE IF NOT EXISTS public.mobile_device_token (employee_id bigint, revoked_at timestamptz, revoke_reason text)");
                st.execute("INSERT INTO public.mobile_device_token VALUES (1, NULL, NULL)");
                st.execute("INSERT INTO platform.spring_session (primary_id, principal_name, session_id) VALUES ('pa', 'egasi', 'sa'), ('pb', 'egasi', 'sb')");
                try (var ps = c.prepareStatement("INSERT INTO platform.spring_session_attributes VALUES (?, 'YUZPLUS_COMPANY', ?)")) {
                    ps.setString(1, "pa");
                    ps.setBytes(2, serialized(1L));
                    ps.execute();
                    ps.setString(1, "pb");
                    ps.setBytes(2, serialized(2L));
                    ps.execute();
                }
                try (var in = TenantRolesIT.class.getResourceAsStream("/db/platform/P14__company_scoped_functions.sql")) {
                    st.execute(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            TenantDataSource ds = new TenantDataSource(raw, true);
            TenantRoles.ensureAll(ds, List.of(A, B));
            try {
                // har kompaniya faqat oʻz seanslarini koʻradi/tugatadi
                assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT platform.company_sessions('egasi', 2, NULL, false)::text"))).isEqualTo("1");
                assertThatThrownBy(() -> TenantContext.callAs(B, () -> one(ds, "SELECT platform.company_sessions('egasi', 1, NULL, true)::text")))
                        .hasStackTraceContaining("boshqa kompaniya");
                assertThat(TenantContext.callAs(A, () -> one(ds, "SELECT platform.company_sessions('egasi', 1, NULL, true)::text"))).isEqualTo("1");
                assertThat(TenantContext.callPlatform(() -> one(ds, "SELECT string_agg(session_id, ',') FROM platform.spring_session"))).isEqualTo("sb");
                // boshqa kompaniya hisobining tokenlari — tegilmaydi
                assertThat(TenantContext.callAs(B, () -> one(ds, "SELECT platform.revoke_account_tokens(1, 'ADMIN')::text"))).isEqualTo("0");
                assertThat(TenantContext.callPlatform(() -> one(ds, "SELECT count(*)::text FROM public.mobile_device_token WHERE revoked_at IS NULL")))
                        .isEqualTo("1");
                // qatʼiy search_path va PUBLIC ga EXECUTE yoʻq
                assertThat(TenantContext.callPlatform(() -> one(ds, """
                        SELECT count(*)::text FROM pg_proc WHERE pronamespace = 'platform'::regnamespace AND prosecdef
                          AND (proacl IS NULL OR NOT coalesce(proconfig, '{}') @> ARRAY['search_path=pg_catalog, platform, pg_temp']
                               OR EXISTS (SELECT 1 FROM aclexplode(proacl) a WHERE a.grantee = 0))"""))).isEqualTo("0");
            } finally {
                TenantContext.runPlatform(() -> one(ds, "WITH d AS (DELETE FROM platform.spring_session RETURNING 1) SELECT count(*)::text FROM d"));
                TenantContext.runPlatform(() -> one(ds, "WITH d AS (DELETE FROM platform.spring_session_attributes RETURNING 1) SELECT count(*)::text FROM d"));
            }
        }
    }

    private static byte[] serialized(Object value) throws java.io.IOException {
        var out = new java.io.ByteArrayOutputStream();
        try (var o = new java.io.ObjectOutputStream(out)) {
            o.writeObject(value);
        }
        return out.toByteArray();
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
