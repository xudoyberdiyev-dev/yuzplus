package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import uz.yuzplus.shared.error.YuzplusException;

/** SA0-1: kompaniya sxemasi nomi, kontekst qoidalari va ilova kodida {@code search_path} oʻzgartirilmasligi. */
class TenantTest {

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
    void schemaNamesAreWhitelisted() {
        assertThat(new Tenant(2, "c_0002").searchPath()).isEqualTo("c_0002, ext");
        assertThat(Tenant.schemaFor(1)).isEqualTo("public");
        assertThat(Tenant.schemaFor(17)).isEqualTo("c_0017");
        for (String bad : List.of("c_02", "pg_catalog", "public; DROP TABLE x", "C_0002", "c_0002,public", "")) {
            assertThatThrownBy(() -> new Tenant(2, bad)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void nestedContextIsRestored() {
        Tenant b = new Tenant(2, "c_0002");
        assertThat(TenantContext.current()).isEmpty();
        TenantContext.runAs(Tenant.DEFAULT, () -> {
            TenantContext.runAs(b, () -> assertThat(TenantContext.current()).contains(b));
            assertThat(TenantContext.current()).contains(Tenant.DEFAULT);
        });
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void contextIsRestoredAfterFailure() {
        assertThatThrownBy(() -> TenantContext.runAs(Tenant.DEFAULT, () -> {
            throw new IllegalStateException("x");
        })).hasMessage("x");
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void effectiveWithoutContext() {
        assertThat(TenantContext.effective()).isEqualTo(Tenant.DEFAULT);
        TenantContext.markReady();
        TenantContext.setStrict(true);
        assertThat(TenantContext.effective()).isEqualTo(Tenant.NONE);
    }

    @Test
    void forEachActiveRunsEveryCompanyAndRethrows() {
        Tenants tenants = new Tenants(null);
        int[] runs = new int[1];
        tenants.forEachActive("t", () -> {
            runs[0]++;
            assertThat(TenantContext.current()).contains(Tenant.DEFAULT);
        });
        assertThat(runs[0]).isEqualTo(tenants.active().size());
        assertThatThrownBy(() -> tenants.forEachActive("t", () -> {
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(TenantContext.current()).isEmpty();
    }

    private static final Tenant SECOND = new Tenant(2, "c_0002");
    private static final long SECOND_NANOS = 1_000_000_000L;

    /** {@code platform.company} soʻrovi: {@code rows} boʻsh (null) boʻlsa — xato beradi. */
    static JdbcClient companies(AtomicReference<List<Tenant>> rows, AtomicInteger reads) {
        JdbcClient jdbc = mock();
        JdbcClient.StatementSpec spec = mock();
        JdbcClient.MappedQuerySpec<Tenant> query = mock();
        when(jdbc.sql(anyString())).thenReturn(spec);
        when(spec.query(ArgumentMatchers.<RowMapper<Tenant>>any())).thenReturn(query);
        when(query.list()).thenAnswer(call -> {
            reads.incrementAndGet();
            List<Tenant> list = rows.get();
            if (list == null) {
                throw new DataAccessResourceFailureException("uzildi");
            }
            return list;
        });
        return jdbc;
    }

    @Test
    void lastKnownCompaniesSurviveReadFailureUntilStale() {
        TenantContext.setStrict(true);
        AtomicReference<List<Tenant>> rows = new AtomicReference<>(List.of(Tenant.DEFAULT, SECOND));
        AtomicInteger reads = new AtomicInteger();
        AtomicLong clock = new AtomicLong();
        Tenants tenants = new Tenants(companies(rows, reads), clock::get);
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT, SECOND);

        rows.set(null);
        clock.set(61 * SECOND_NANOS);
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT, SECOND);
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT, SECOND);
        assertThat(reads).as("xatodan keyin har chaqiruvda bazaga urinilmaydi").hasValue(2);

        clock.set(Tenants.STALE_NANOS - 1);
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT, SECOND);
        clock.set(Tenants.STALE_NANOS);
        assertUnknown(tenants);

        rows.set(List.of(Tenant.DEFAULT));
        assertThat(tenants.active()).as("baza tiklandi — toʻxtatilgan kompaniya yoʻq").containsExactly(Tenant.DEFAULT);
    }

    @Test
    void recoveredDatabaseIsReadSoonAfterFailure() {
        TenantContext.setStrict(true);
        AtomicReference<List<Tenant>> rows = new AtomicReference<>(List.of(Tenant.DEFAULT, SECOND));
        AtomicLong clock = new AtomicLong();
        Tenants tenants = new Tenants(companies(rows, new AtomicInteger()), clock::get);
        tenants.active();
        rows.set(null);
        clock.set(61 * SECOND_NANOS);
        tenants.active();
        rows.set(List.of(Tenant.DEFAULT));
        clock.addAndGet(Tenants.RETRY_NANOS + 1);
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT);
    }

    /** Hech qachon oʻqilmagan yoki toʻxtatish / qoʻshishdan keyin bekor qilingan: eski roʻyxat ham, 1-kompaniya ham emas. */
    @Test
    void unknownCompaniesFailClosedInStrictMode() {
        TenantContext.setStrict(true);
        AtomicReference<List<Tenant>> rows = new AtomicReference<>();
        Tenants tenants = new Tenants(companies(rows, new AtomicInteger()), () -> 0);
        assertUnknown(tenants);
        int[] runs = new int[1];
        assertThatThrownBy(() -> tenants.forEachActive("t", () -> runs[0]++)).isInstanceOf(YuzplusException.class);
        assertThat(runs[0]).as("rejali ish faqat 1-kompaniyada yurmaydi").isZero();
        new TenantIsolationCheck(tenants, null).check(); // ilova ishga tushishi toʻxtamaydi

        rows.set(List.of(Tenant.DEFAULT, SECOND));
        assertThat(tenants.active()).hasSize(2);
        rows.set(null);
        tenants.invalidate();
        assertUnknown(tenants);
    }

    /** Oʻqish paytida kompaniya toʻxtatilsa (invalidate), oʻsha oʻqishning eski natijasi keshda qolmaydi. */
    @Test
    void resultReadBeforeInvalidateIsNotCached() {
        AtomicReference<Tenants> self = new AtomicReference<>();
        AtomicReference<List<Tenant>> rows = new AtomicReference<>(List.of(Tenant.DEFAULT, SECOND));
        AtomicInteger ticks = new AtomicInteger();
        Tenants tenants = new Tenants(companies(rows, new AtomicInteger()), () -> {
            if (ticks.getAndIncrement() == 0) {
                self.get().invalidate();
            }
            return 0;
        });
        self.set(tenants);
        tenants.active();
        rows.set(List.of(Tenant.DEFAULT));
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT);
    }

    @Test
    void unknownCompaniesFallBackToFirstInLenientMode() {
        Tenants tenants = new Tenants(companies(new AtomicReference<>(), new AtomicInteger()), () -> 0);
        assertThat(tenants.active()).containsExactly(Tenant.DEFAULT);
    }

    private static void assertUnknown(Tenants tenants) {
        assertThatThrownBy(tenants::active).isInstanceOfSatisfying(YuzplusException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    /** Ulanishdagi search_path keshi toʻgʻri boʻlishi uchun: uni faqat {@code shared.tenant} oʻzgartiradi. */
    @Test
    void applicationCodeNeverChangesSearchPath() throws IOException {
        Path root = Path.of("src/main/java");
        try (Stream<Path> files = Files.walk(root)) {
            List<Path> offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().replace('\\', '/').contains("/shared/tenant/"))
                    .filter(p -> read(p).toLowerCase().matches("(?s).*(search_path|discard all|reset all|set role).*"))
                    .toList();
            assertThat(offenders).isEmpty();
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** P29: kompaniyasiz HTTP soʻrov belgisi — aniq kirish blokida oʻchadi, blokdan keyin (xato boʻlsa ham) tiklanadi. */
    @Test
    void unresolvedIsClearedInsideExplicitBlocksAndRestored() {
        try {
            TenantContext.set(Tenant.DEFAULT);
            TenantContext.setUnresolved(true);
            assertThat(TenantContext.unresolved()).isTrue();

            assertThat(TenantContext.callAs(Tenant.DEFAULT, TenantContext::unresolved)).as("callAs").isFalse();
            assertThat(TenantContext.unresolved()).isTrue();
            assertThat(TenantContext.callPlatform(TenantContext::unresolved)).as("callPlatform").isFalse();
            assertThat(TenantContext.unresolved()).isTrue();
            assertThatThrownBy(() -> TenantContext.runAs(Tenant.DEFAULT, () -> {
                throw new IllegalStateException("x");
            })).hasMessage("x");
            assertThat(TenantContext.unresolved()).as("xatodan keyin ham tiklanadi").isTrue();

            TenantContext.Scope scope = TenantContext.enter(new Tenant(2, "c_0002"));
            try {
                assertThat(TenantContext.unresolved()).as("enter").isFalse();
            } finally {
                scope.close();
            }
            assertThat(TenantContext.unresolved()).isTrue();
            assertThat(TenantContext.current()).contains(Tenant.DEFAULT);

            // wrap: belgi ishga tushirgan oqimdan olinadi, bajaruvchi oqimning oʻz belgisi keyin tiklanadi
            java.util.function.Supplier<Boolean> captured = TenantContext.wrap(TenantContext::unresolved);
            boolean[] ran = new boolean[1];
            Runnable capturedRun = TenantContext.wrap(() -> {
                ran[0] = TenantContext.unresolved();
            });
            TenantContext.setUnresolved(false);
            assertThat(captured.get()).as("wrap(Supplier)").isTrue();
            assertThat(TenantContext.unresolved()).isFalse();
            capturedRun.run();
            assertThat(ran[0]).as("wrap(Runnable)").isTrue();
            assertThat(TenantContext.unresolved()).isFalse();

            java.util.function.Supplier<Boolean> resolved = TenantContext.wrap(TenantContext::unresolved);
            TenantContext.setUnresolved(true);
            assertThat(resolved.get()).as("kompaniyali oqimdan olingan vazifa").isFalse();
            assertThat(TenantContext.unresolved()).isTrue();
        } finally {
            TenantContext.clear();
        }
        assertThat(TenantContext.unresolved()).isFalse();
    }
}
