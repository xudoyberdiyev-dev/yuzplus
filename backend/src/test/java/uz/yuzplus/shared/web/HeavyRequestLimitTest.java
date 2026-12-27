package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** Ogʻir soʻrovlar: yangi yoʻllar (import/koʻchirish) va foydalanuvchi boʻyicha bir vaqtdagi semafor (≤ 2). */
class HeavyRequestLimitTest {

    private static final String KEY = Tenant.DEFAULT.companyId() + "|ali";

    private TenantContext.Scope scope;
    private HeavyConcurrency concurrency;
    private HeavyRequestLimit limit;

    @BeforeEach
    void setUp() {
        scope = TenantContext.enter(Tenant.DEFAULT);
        login("ali");
        concurrency = new HeavyConcurrency(HeavyRequestLimit.CONCURRENT);
        limit = new HeavyRequestLimit(new RateLimits(() -> 1_000_000_000L), concurrency);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        scope.close();
    }

    private static void login(String user) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
    }

    private static MockHttpServletRequest post(String uri) {
        return new MockHttpServletRequest("POST", uri);
    }

    private MockHttpServletRequest enter(String uri) {
        MockHttpServletRequest r = post(uri);
        assertThat(limit.preHandle(r, new MockHttpServletResponse(), new Object())).isTrue();
        return r;
    }

    private void leave(MockHttpServletRequest r, Exception ex) {
        limit.afterCompletion(r, new MockHttpServletResponse(), new Object(), ex);
    }

    private void assertBusy(String uri) {
        assertThatThrownBy(() -> limit.preHandle(post(uri), new MockHttpServletResponse(), new Object()))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.code()).isEqualTo("error.heavyBusy");
                });
    }

    @Test
    void newHeavyPaths() {
        assertThat(HeavyRequestLimit.heavy("POST", "/api/opening-import/preview")).isTrue();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/opening-import/apply")).isTrue();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/opening-balances/12/import")).isTrue();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/migration/runs/7/missing-products")).isTrue();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/migration/runs/7/errors")).isTrue();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/migration/runs/7/apply")).isTrue();
        // Oddiy roʻyxat va kartalar — ogʻir emas
        assertThat(HeavyRequestLimit.heavy("GET", "/api/opening-balances")).isFalse();
        assertThat(HeavyRequestLimit.heavy("GET", "/api/opening-balances/12")).isFalse();
        assertThat(HeavyRequestLimit.heavy("GET", "/api/opening-balances/12/history")).isFalse();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/opening-balances/12/post")).isFalse();
        assertThat(HeavyRequestLimit.heavy("GET", "/api/opening-import/template")).isFalse();
        assertThat(HeavyRequestLimit.heavy("GET", "/api/migration/runs/7/reconcile")).isFalse();
        assertThat(HeavyRequestLimit.heavy("GET", "/api/migration/runs")).isFalse();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/opening-balances/abc/import")).isFalse();
        assertThat(HeavyRequestLimit.heavy("POST", "/api/migration/runs/7/errors/x")).isFalse();
    }

    @Test
    void twoPassThirdRejectedThenFreed() {
        MockHttpServletRequest a = enter("/api/opening-import/preview");
        MockHttpServletRequest b = enter("/api/reports/sales/export");
        assertBusy("/api/migration/runs/7/errors");
        assertThat(concurrency.running(KEY)).isEqualTo(2);
        // Boshqa foydalanuvchi — alohida hisob
        login("vali");
        leave(enter("/api/opening-import/apply"), null);
        login("ali");
        // Oddiy soʻrov semaforga tegmaydi
        assertThat(limit.preHandle(new MockHttpServletRequest("GET", "/api/orders"), new MockHttpServletResponse(), new Object())).isTrue();
        leave(a, null);
        MockHttpServletRequest c = enter("/api/opening-balances/3/import");
        leave(b, null);
        leave(c, null);
        assertThat(concurrency.keys()).isZero();
    }

    @Test
    void releasedOnExceptionOnce() {
        MockHttpServletRequest a = enter("/api/opening-import/apply");
        MockHttpServletRequest b = enter("/api/opening-import/apply");
        leave(a, new IllegalStateException("yiqildi"));
        leave(a, null); // takror chaqiruv ikkinchi oʻrinni boʻshatmasin
        assertThat(concurrency.running(KEY)).isEqualTo(1);
        MockHttpServletRequest c = enter("/api/opening-import/apply");
        assertBusy("/api/opening-import/apply");
        leave(c, new RuntimeException("yiqildi"));
        leave(b, null);
        assertThat(concurrency.keys()).isZero();
    }

    @Test
    void asyncReleasedOnAsyncCompletion() {
        MockHttpServletRequest a = enter("/api/reports/sales/export");
        a.setAsyncSupported(true);
        a.startAsync();
        limit.afterConcurrentHandlingStarted(a, new MockHttpServletResponse(), new Object());
        // Redispatch: oʻrin qayta olinmaydi
        assertThat(limit.preHandle(a, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(concurrency.running(KEY)).isEqualTo(1);
        ((MockAsyncContext) a.getAsyncContext()).complete();
        assertThat(concurrency.keys()).isZero();
        leave(a, null); // redispatch yakuni — ortiqcha boʻshatish yoʻq
        assertThat(concurrency.keys()).isZero();
        MockHttpServletRequest b = enter("/api/reports/sales/export");
        MockHttpServletRequest c = enter("/api/reports/sales/export");
        leave(b, null);
        leave(c, null);
        assertThat(concurrency.keys()).isZero();
    }

    @Test
    void minuteLimitRejectionHoldsNoSlot() {
        HeavyRequestLimit strict = new HeavyRequestLimit(new RateLimits(() -> 1_000_000_000L) {
            @Override
            public boolean tryAcquire(String bucket, String user, int perMinute) {
                return false;
            }
        }, concurrency);
        assertThatThrownBy(() -> strict.preHandle(post("/api/opening-import/apply"), new MockHttpServletResponse(), new Object()))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.tooManyRequests"));
        assertThat(concurrency.keys()).isZero();
    }

    /** Parallel holat: 16 oqim bir vaqtda — har lahzada ≤ 2 tasi ichkarida, oxirida xarita boʻsh. */
    @Test
    void parallelNeverMoreThanTwo() throws Exception {
        HeavyConcurrency sem = new HeavyConcurrency(2);
        int threads = 16;
        int rounds = 200;
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        AtomicInteger passed = new AtomicInteger();
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        var permit = sem.tryAcquire("1|ali");
                        if (permit.isPresent()) {
                            try {
                                int now = inside.incrementAndGet();
                                maxInside.accumulateAndGet(now, Math::max);
                                passed.incrementAndGet();
                                Thread.onSpinWait();
                                inside.decrementAndGet();
                            } finally {
                                permit.get().close();
                            }
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(maxInside.get()).isBetween(1, 2);
        assertThat(passed.get()).isPositive();
        assertThat(sem.keys()).isZero();
    }

    /** Ikki soʻrov ichkarida turganda uchinchisi parallel oqimdan ham darhol rad etiladi (kutmaydi). */
    @Test
    void thirdFromAnotherThreadRejectedImmediately() throws Exception {
        MockHttpServletRequest a = enter("/api/opening-import/preview");
        MockHttpServletRequest b = enter("/api/opening-import/preview");
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger code = new AtomicInteger();
        Thread t = new Thread(() -> {
            TenantContext.Scope s = TenantContext.enter(Tenant.DEFAULT);
            try {
                login("ali");
                limit.preHandle(post("/api/opening-import/apply"), new MockHttpServletResponse(), new Object());
            } catch (YuzplusException e) {
                code.set(e.status().value());
            } finally {
                SecurityContextHolder.clearContext();
                s.close();
                done.countDown();
            }
        });
        t.start();
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(code.get()).isEqualTo(429);
        leave(a, null);
        leave(b, null);
        assertThat(concurrency.keys()).isZero();
    }
}
