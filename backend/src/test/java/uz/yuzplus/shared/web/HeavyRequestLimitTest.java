package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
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
import org.springframework.web.method.HandlerMethod;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/** Ogʻir soʻrovlar: {@link HeavyRequest} handlerlar (URL yozilishidan qatʼi nazar) va foydalanuvchi boʻyicha semafor (≤ 2). */
class HeavyRequestLimitTest {

    private static final String KEY = Tenant.DEFAULT.companyId() + "|ali";

    /** Sinov controlleri: bitta ogʻir va bitta oddiy metod. */
    static class Fixture {
        @HeavyRequest
        public void heavy() {
            // sinov
        }

        public void light() {
            // sinov
        }
    }

    /** Klass darajasida belgilangan controller. */
    @HeavyRequest
    static class HeavyType {
        public void any() {
            // sinov
        }
    }

    private static final HandlerMethod HEAVY = handler(new Fixture(), "heavy");
    private static final HandlerMethod LIGHT = handler(new Fixture(), "light");
    private static final HandlerMethod HEAVY_TYPE = handler(new HeavyType(), "any");

    private static HandlerMethod handler(Object bean, String method) {
        try {
            return new HandlerMethod(bean, bean.getClass().getDeclaredMethod(method));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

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
        assertThat(limit.preHandle(r, new MockHttpServletResponse(), HEAVY)).isTrue();
        return r;
    }

    private void leave(MockHttpServletRequest r, Exception ex) {
        limit.afterCompletion(r, new MockHttpServletResponse(), HEAVY, ex);
    }

    private void assertBusy(String uri) {
        assertThatThrownBy(() -> limit.preHandle(post(uri), new MockHttpServletResponse(), HEAVY))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.code()).isEqualTo("error.heavyBusy");
                });
    }

    @Test
    void heavyByHandlerNotByUri() {
        assertThat(HeavyRequestLimit.heavy(HEAVY)).isTrue();
        assertThat(HeavyRequestLimit.heavy(HEAVY_TYPE)).isTrue();
        assertThat(HeavyRequestLimit.heavy(LIGHT)).isFalse();
        assertThat(HeavyRequestLimit.heavy(new Object())).isFalse();
        assertThat(HeavyRequestLimit.heavy(null)).isFalse();
    }

    /** URL harflari kodlangan boʻlsa ham (Spring MVC dekodlab shu handlerga yuboradi) — chegara ishlaydi. */
    @Test
    void encodedUriStillLimited() {
        MockHttpServletRequest a = enter("/api/reports/sale%73/export");
        MockHttpServletRequest b = enter("/api/%6Fpening-import/apply");
        assertBusy("/%61pi/opening-import/%61pply");
        assertThat(concurrency.running(KEY)).isEqualTo(2);
        leave(a, null);
        leave(b, null);
        assertThat(concurrency.keys()).isZero();
        HeavyRequestLimit strict = new HeavyRequestLimit(new RateLimits(() -> 1_000_000_000L) {
            @Override
            public boolean tryAcquire(String bucket, String user, int perMinute) {
                return false;
            }
        }, concurrency);
        assertThatThrownBy(() -> strict.preHandle(post("/api/reports/sale%73/export"), new MockHttpServletResponse(), HEAVY_TYPE))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.tooManyRequests"));
    }

    /** Belgilanmagan handler ogʻir koʻrinadigan URL bilan ham semaforga tegmaydi. */
    @Test
    void lightHandlerNotLimited() {
        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest r = post("/api/reports/sales/export");
            assertThat(limit.preHandle(r, new MockHttpServletResponse(), LIGHT)).isTrue();
            assertThat(r.getAttribute(HeavyRequestLimit.PERMIT)).isNull();
        }
        assertThat(concurrency.keys()).isZero();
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
        assertThat(limit.preHandle(new MockHttpServletRequest("GET", "/api/orders"), new MockHttpServletResponse(), LIGHT)).isTrue();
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
        limit.afterConcurrentHandlingStarted(a, new MockHttpServletResponse(), HEAVY);
        // Redispatch: oʻrin qayta olinmaydi
        assertThat(limit.preHandle(a, new MockHttpServletResponse(), HEAVY)).isTrue();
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

    private MockHttpServletRequest enterAsync() {
        MockHttpServletRequest a = enter("/api/reports/sales/export");
        a.setAsyncSupported(true);
        a.startAsync();
        limit.afterConcurrentHandlingStarted(a, new MockHttpServletResponse(), HEAVY);
        return a;
    }

    private static void fire(MockHttpServletRequest r, boolean error) throws Exception {
        MockAsyncContext ctx = (MockAsyncContext) r.getAsyncContext();
        for (AsyncListener l : List.copyOf(ctx.getListeners())) {
            AsyncEvent event = new AsyncEvent(ctx);
            if (error) {
                l.onError(event);
            } else {
                l.onTimeout(event);
            }
        }
    }

    /** Async xato (mijoz uzildi): onError da boʻshatiladi, keyingi onComplete ikkinchi marta boʻshatmaydi. */
    @Test
    void asyncErrorReleasedOnce() throws Exception {
        MockHttpServletRequest other = enter("/api/reports/sales/export");
        MockHttpServletRequest a = enterAsync();
        assertThat(concurrency.running(KEY)).isEqualTo(2);
        fire(a, true);
        assertThat(concurrency.running(KEY)).isEqualTo(1);
        ((MockAsyncContext) a.getAsyncContext()).complete();
        assertThat(concurrency.running(KEY)).isEqualTo(1);
        leave(other, null);
        assertThat(concurrency.keys()).isZero();
    }

    /** Async vaqt tugashi: onTimeout oʻrinni hali ushlab turadi, undan keyingi onComplete boʻshatadi. */
    @Test
    void asyncTimeoutReleasedOnComplete() throws Exception {
        MockHttpServletRequest a = enterAsync();
        fire(a, false);
        assertThat(concurrency.running(KEY)).isEqualTo(1);
        ((MockAsyncContext) a.getAsyncContext()).complete();
        assertThat(concurrency.keys()).isZero();
    }

    /** Zaxira: async boshlanmagan boʻlsa (listener qoʻyib boʻlmaydi) — oʻrin darhol boʻshatiladi. */
    @Test
    void concurrentStartedWithoutAsyncReleases() {
        MockHttpServletRequest a = enter("/api/reports/sales/export");
        limit.afterConcurrentHandlingStarted(a, new MockHttpServletResponse(), HEAVY);
        assertThat(a.getAttribute(HeavyRequestLimit.PERMIT)).isNull();
        assertThat(concurrency.keys()).isZero();
        leave(a, null);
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
        assertThatThrownBy(() -> strict.preHandle(post("/api/opening-import/apply"), new MockHttpServletResponse(), HEAVY))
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
                limit.preHandle(post("/api/opening-import/apply"), new MockHttpServletResponse(), HEAVY);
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
