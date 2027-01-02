package uz.yuzplus.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.web.bind.annotation.RequestMapping;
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

    /** Super admin paneli controlleri. */
    @RequestMapping("/api/platform")
    static class PlatformFixture {
        @HeavyRequest
        public void export() {
            // sinov
        }
    }

    /** Nomi oʻxshash, lekin platforma emas. */
    @RequestMapping({"/api/platformx", "/api/platform"})
    static class LookAlike {
        @HeavyRequest
        public void export() {
            // sinov
        }
    }

    /** Ommaviy (SHARED) handlerlar. */
    static class SharedFixture {
        @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
        public void bulk() {
            // sinov
        }
    }

    @RequestMapping("/api/platform")
    static class PlatformShared {
        @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
        public void export() {
            // sinov
        }
    }

    @HeavyRequest(scope = HeavyRequest.Scope.SHARED)
    static class SharedType {
        @HeavyRequest
        public void single() {
            // sinov: metod annotatsiyasi ustun
        }

        public void any() {
            // sinov
        }
    }

    private static final HandlerMethod HEAVY = handler(new Fixture(), "heavy");
    private static final HandlerMethod SHARED = handler(new SharedFixture(), "bulk");
    private static final HandlerMethod PLATFORM_SHARED = handler(new PlatformShared(), "export");
    private static final HandlerMethod PLATFORM = handler(new PlatformFixture(), "export");
    private static final HandlerMethod LOOK_ALIKE = handler(new LookAlike(), "export");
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
    /** Sessiyadagi super admin hisobi (null — yoʻq). */
    private Long admin;

    @BeforeEach
    void setUp() {
        scope = TenantContext.enter(Tenant.DEFAULT);
        login("ali");
        concurrency = new HeavyConcurrency(HeavyRequestLimit.CONCURRENT);
        admin = null;
        limit = new HeavyRequestLimit(new RateLimits(() -> 1_000_000_000L), concurrency, this::admin);
    }

    private Optional<Long> admin(jakarta.servlet.http.HttpServletRequest request) {
        return Optional.ofNullable(admin);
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
        }, concurrency, this::admin);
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
        }, concurrency, this::admin);
        assertThatThrownBy(() -> strict.preHandle(post("/api/opening-import/apply"), new MockHttpServletResponse(), HEAVY))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.tooManyRequests"));
        assertThat(concurrency.keys()).isZero();
    }

    /** 429 da {@code Retry-After}: daqiqalik chegarada — oyna tugashigacha (sinov soati daqiqaning 40-soniyasida), bandlikda — 5. */
    @Test
    void rejectionTellsWhenToRetry() {
        HeavyRequestLimit fixed = new HeavyRequestLimit(new RateLimits(() -> 1_000_000_000L), new HeavyConcurrency(1), this::admin);
        MockHttpServletRequest first = post("/api/opening-import/apply");
        MockHttpServletResponse ok = new MockHttpServletResponse();
        assertThat(fixed.preHandle(first, ok, HEAVY)).isTrue();
        assertThat(ok.getHeader("Retry-After")).isNull();
        MockHttpServletResponse busy = new MockHttpServletResponse();
        assertThatThrownBy(() -> fixed.preHandle(post("/api/opening-import/apply"), busy, HEAVY))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.heavyBusy"));
        assertThat(busy.getHeader("Retry-After")).isEqualTo("5");
        fixed.afterCompletion(first, ok, HEAVY, null);

        MockHttpServletResponse limited = new MockHttpServletResponse();
        for (int i = 2; i < HeavyRequestLimit.PER_MINUTE; i++) {
            MockHttpServletRequest r = post("/api/opening-import/apply");
            assertThat(fixed.preHandle(r, limited, HEAVY)).isTrue();
            fixed.afterCompletion(r, limited, HEAVY, null);
        }
        assertThatThrownBy(() -> fixed.preHandle(post("/api/opening-import/apply"), limited, HEAVY))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.tooManyRequests"));
        assertThat(limited.getHeader("Retry-After")).isEqualTo("20");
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

    private MockHttpServletRequest enterPlatform(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/platform/audit/export");
        r.setRemoteAddr(ip);
        assertThat(limit.preHandle(r, new MockHttpServletResponse(), PLATFORM)).isTrue();
        return r;
    }

    private void assertPlatformBusy(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/platform/audit/export");
        r.setRemoteAddr(ip);
        assertThatThrownBy(() -> limit.preHandle(r, new MockHttpServletResponse(), PLATFORM))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.heavyBusy"));
    }

    private void leave(MockHttpServletRequest r) {
        limit.afterCompletion(r, new MockHttpServletResponse(), PLATFORM, null);
    }

    @Test
    void platformByHandlerClass() {
        assertThat(HeavyRequestLimit.platform(PLATFORM)).isTrue();
        assertThat(HeavyRequestLimit.platform(LOOK_ALIKE)).isFalse();
        assertThat(HeavyRequestLimit.platform(HEAVY)).isFalse();
        assertThat(HeavyRequestLimit.platform(null)).isFalse();
    }

    /**
     * Super admin yoʻli: kalit — sessiyadagi platforma hisobi; shu brauzerdagi ERP foydalanuvchisi yoki sessiyadagi kompaniya
     * kalitni oʻzgartirmaydi (kompaniya almashtirib chegarani chetlab oʻtib boʻlmaydi).
     */
    @Test
    void platformKeyedByAdminAccount() {
        admin = 5L;
        MockHttpServletRequest a = enterPlatform("10.0.0.1");
        login("vali"); // ERP sessiyasi ham bor — kalitga taʼsir qilmaydi
        TenantContext.Scope other = TenantContext.enter(new Tenant(2, "c_0002"));
        MockHttpServletRequest b;
        try {
            b = enterPlatform("10.0.0.2"); // boshqa IP ham — hisob bitta
            assertPlatformBusy("10.0.0.3");
        } finally {
            other.close();
        }
        assertThat(concurrency.running("platform|admin:5")).isEqualTo(2);
        // ERP foydalanuvchisi va boshqa super admin — alohida hisob
        login("ali");
        leave(enter("/api/reports/sales/export"), null);
        admin = 6L;
        leave(enterPlatform("10.0.0.1"));
        leave(a);
        leave(b);
        assertThat(concurrency.keys()).isZero();
    }

    /** Hisob aniqlanmagan platforma soʻrovi oʻrin olmaydi (IP boʻyicha ham): darhol 401, semafor boʻsh. */
    @Test
    void platformWithoutAccountRejected() {
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/platform/audit/export");
            r.setRemoteAddr("10.0.0.9");
            assertThatThrownBy(() -> limit.preHandle(r, new MockHttpServletResponse(), PLATFORM))
                    .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED));
        }
        assertThat(concurrency.keys()).isZero();
        admin = 5L;
        MockHttpServletRequest c = enterPlatform("10.0.0.9");
        assertThat(concurrency.running("platform|admin:5")).isEqualTo(1);
        leave(c);
        assertThat(concurrency.keys()).isZero();
    }

    /** ERP yoʻlida anonim — umumiy «anonymousUser» emas, IP boʻyicha alohida kalit. */
    @Test
    void erpAnonymousNotShared() {
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        MockHttpServletRequest r = post("/api/reports/sales/export");
        r.setRemoteAddr("10.0.0.7");
        assertThat(limit.preHandle(r, new MockHttpServletResponse(), HEAVY)).isTrue();
        assertThat(concurrency.running(Tenant.DEFAULT.companyId() + "|anonymousUser")).isZero();
        assertThat(concurrency.running(Tenant.DEFAULT.companyId() + "#ip:10.0.0.7")).isEqualTo(1);
        leave(r, null);
        assertThat(concurrency.keys()).isZero();
    }

    // ---- SHARED: kompaniya va server darajasi (yumshoq chegara + kafolatli oʻrin) ----

    private static final Tenant C2 = new Tenant(2, "c_0002");
    private static final Tenant C3 = new Tenant(3, "c_0003");
    private static final Tenant C4 = new Tenant(4, "c_0004");

    private static HeavyConcurrency defaults() {
        return new HeavyConcurrency(HeavyRequestLimit.DEFAULT_LIMITS);
    }

    private HeavyRequestLimit tiered(HeavyConcurrency sem) {
        return new HeavyRequestLimit(new RateLimits(() -> 1_000_000_000L), sem, this::admin);
    }

    private static MockHttpServletRequest enterAs(HeavyRequestLimit l, HandlerMethod h, Tenant tenant, String user,
            MockHttpServletResponse response) {
        TenantContext.Scope s = TenantContext.enter(tenant);
        try {
            login(user);
            MockHttpServletRequest r = post("/api/x");
            assertThat(l.preHandle(r, response, h)).isTrue();
            return r;
        } finally {
            s.close();
        }
    }

    private static MockHttpServletRequest enterAs(HeavyRequestLimit l, HandlerMethod h, Tenant tenant, String user) {
        return enterAs(l, h, tenant, user, new MockHttpServletResponse());
    }

    private static void assertBusyAs(HeavyRequestLimit l, HandlerMethod h, Tenant tenant, String user, String code) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThatThrownBy(() -> enterAs(l, h, tenant, user, response))
                .isInstanceOfSatisfying(YuzplusException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.code()).isEqualTo(code);
                });
        assertThat(response.getHeader("Retry-After")).isEqualTo(Integer.toString(HeavyRequestLimit.BUSY_RETRY_SECONDS));
    }

    private static void leaveAll(HeavyRequestLimit l, List<MockHttpServletRequest> in) {
        for (MockHttpServletRequest r : in) {
            l.afterCompletion(r, new MockHttpServletResponse(), HEAVY, null);
        }
        in.clear();
    }

    @Test
    void scopeFromMethodThenType() {
        assertThat(HeavyRequestLimit.scope(HEAVY)).isEqualTo(HeavyRequest.Scope.USER);
        assertThat(HeavyRequestLimit.scope(SHARED)).isEqualTo(HeavyRequest.Scope.SHARED);
        assertThat(HeavyRequestLimit.scope(handler(new SharedType(), "any"))).isEqualTo(HeavyRequest.Scope.SHARED);
        assertThat(HeavyRequestLimit.scope(handler(new SharedType(), "single"))).isEqualTo(HeavyRequest.Scope.USER);
    }

    /** Kompaniya 2 ta SHARED: 3-xodimga heavyBusyCompany; boshqa kompaniya oʻtadi; boʻshagach yana oʻtadi; oʻrin oqmaydi. */
    @Test
    void companyLimitForShared() {
        HeavyConcurrency sem = defaults();
        HeavyRequestLimit l = tiered(sem);
        List<MockHttpServletRequest> in = new ArrayList<>();
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "u1"));
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "u2"));
        assertBusyAs(l, SHARED, Tenant.DEFAULT, "u3", "error.heavyBusyCompany");
        assertThat(sem.running(Tenant.DEFAULT.companyId() + "|u3")).isZero();
        assertThat(sem.runningGroup("company:" + Tenant.DEFAULT.companyId())).isEqualTo(2);
        // Bitta hujjat fayli (USER) kompaniya bandligidan toʻxtamaydi
        MockHttpServletRequest single = enterAs(l, HEAVY, Tenant.DEFAULT, "u3");
        l.afterCompletion(single, new MockHttpServletResponse(), HEAVY, null);
        // Boshqa kompaniya — alohida
        in.add(enterAs(l, SHARED, C2, "u3"));
        l.afterCompletion(in.remove(0), new MockHttpServletResponse(), HEAVY, new IllegalStateException("yiqildi"));
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "u3"));
        leaveAll(l, in);
        assertThat(sem.keys()).isZero();
    }

    /** Foydalanuvchi darajasi USER va SHARED ga umumiy: 3-soʻrov heavyBusy {2}. */
    @Test
    void userLevelCodeForShared() {
        HeavyConcurrency sem = new HeavyConcurrency(new HeavyConcurrency.Limits(2, 5, 6, 12));
        HeavyRequestLimit l = tiered(sem);
        List<MockHttpServletRequest> in = new ArrayList<>();
        in.add(enterAs(l, HEAVY, Tenant.DEFAULT, "u1"));
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "u1"));
        assertBusyAs(l, SHARED, Tenant.DEFAULT, "u1", "error.heavyBusy");
        assertBusyAs(l, HEAVY, Tenant.DEFAULT, "u1", "error.heavyBusy");
        leaveAll(l, in);
        assertThat(sem.keys()).isZero();
    }

    /**
     * Server: 3 kompaniya × 2 = 6 (yumshoq chegara) — shu kompaniyalarga heavyBusyServer; 4-kompaniya (0 oʻrin) kafolatli
     * 1 oʻrin oladi, 2-sini ololmaydi; qattiq chegarada kafolat ham yoʻq; boʻshagach yana oʻtadi.
     */
    @Test
    void serverSoftLimitWithGuaranteedSlot() {
        HeavyConcurrency sem = new HeavyConcurrency(new HeavyConcurrency.Limits(2, 3, 4, 5));
        HeavyRequestLimit l = tiered(sem);
        List<MockHttpServletRequest> in = new ArrayList<>();
        // 2 kompaniya serverni (yumshoq 4) toʻldiradi
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "a1"));
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "a2"));
        in.add(enterAs(l, SHARED, C2, "b1"));
        in.add(enterAs(l, SHARED, C2, "b2"));
        assertThat(sem.runningTotal()).isEqualTo(4);
        // Oʻrni bor kompaniya yumshoq chegaradan oshira olmaydi
        assertBusyAs(l, SHARED, Tenant.DEFAULT, "a3", "error.heavyBusyServer");
        assertThat(sem.running(Tenant.DEFAULT.companyId() + "|a3")).isZero();
        // 3-kompaniya 1 kafolatli oʻrin oladi, 2-sini emas
        in.add(enterAs(l, SHARED, C3, "c1"));
        assertBusyAs(l, SHARED, C3, "c2", "error.heavyBusyServer");
        // Qattiq chegara (5) — 4-kompaniyaga ham kafolat yoʻq
        assertBusyAs(l, SHARED, C4, "d1", "error.heavyBusyServer");
        assertThat(sem.runningGroup("company:" + C4.companyId())).isZero();
        // USER soʻrovi server bandligidan toʻxtamaydi
        MockHttpServletRequest single = enterAs(l, HEAVY, C4, "d1");
        l.afterCompletion(single, new MockHttpServletResponse(), HEAVY, null);
        l.afterCompletion(in.remove(0), new MockHttpServletResponse(), HEAVY, null);
        in.add(enterAs(l, SHARED, C4, "d1"));
        leaveAll(l, in);
        assertThat(sem.keys()).isZero();
    }

    /** Standart qiymatlar: 3 kompaniya × 2 = 6 (yumshoq chegara) — 4-kompaniya baribir 1 oʻrin oladi, 2-sini emas. */
    @Test
    void defaultsGiveThirdCompanyASlot() {
        HeavyConcurrency sem = defaults();
        HeavyRequestLimit l = tiered(sem);
        List<MockHttpServletRequest> in = new ArrayList<>();
        Tenant[] full = {Tenant.DEFAULT, C2, C3};
        for (Tenant t : full) {
            in.add(enterAs(l, SHARED, t, "u1"));
            in.add(enterAs(l, SHARED, t, "u2"));
        }
        assertThat(sem.runningTotal()).isEqualTo(HeavyRequestLimit.SERVER_SOFT);
        in.add(enterAs(l, SHARED, C4, "u1"));
        assertBusyAs(l, SHARED, C4, "u2", "error.heavyBusyServer");
        leaveAll(l, in);
        assertThat(sem.keys()).isZero();
    }

    /** Super admin SHARED — oʻz guruhi (2), server hisobiga kirmaydi: server toʻla boʻlsa ham oʻtadi va kompaniyalarni siqmaydi. */
    @Test
    void platformGroupOutsideServer() {
        HeavyConcurrency sem = new HeavyConcurrency(new HeavyConcurrency.Limits(2, 2, 1, 1));
        HeavyRequestLimit l = tiered(sem);
        List<MockHttpServletRequest> in = new ArrayList<>();
        in.add(enterAs(l, SHARED, Tenant.DEFAULT, "u1"));
        assertThat(sem.runningTotal()).isEqualTo(1);
        for (long id = 1; id <= 2; id++) {
            admin = id;
            MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/platform/audit/export");
            assertThat(l.preHandle(r, new MockHttpServletResponse(), PLATFORM_SHARED)).isTrue();
            in.add(r);
        }
        assertThat(sem.runningTotal()).isEqualTo(1);
        assertThat(sem.runningGroup(HeavyRequestLimit.PLATFORM_GROUP)).isEqualTo(2);
        admin = 3L;
        assertThatThrownBy(() -> l.preHandle(new MockHttpServletRequest("GET", "/api/platform/audit/export"),
                new MockHttpServletResponse(), PLATFORM_SHARED))
                .isInstanceOfSatisfying(YuzplusException.class, e -> assertThat(e.code()).isEqualTo("error.heavyBusyCompany"));
        admin = null;
        leaveAll(l, in);
        assertThat(sem.keys()).isZero();
    }

    /** Anonim SHARED — umumiy «anon» guruhi, kompaniya hisobiga tushmaydi. */
    @Test
    void anonymousSharedGroup() {
        HeavyConcurrency sem = defaults();
        HeavyRequestLimit l = tiered(sem);
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        MockHttpServletRequest r = post("/api/x");
        r.setRemoteAddr("10.0.0.7");
        assertThat(l.preHandle(r, new MockHttpServletResponse(), SHARED)).isTrue();
        assertThat(sem.runningGroup(HeavyRequestLimit.ANON_GROUP)).isEqualTo(1);
        assertThat(sem.runningGroup("company:" + Tenant.DEFAULT.companyId())).isZero();
        l.afterCompletion(r, new MockHttpServletResponse(), SHARED, null);
        assertThat(sem.keys()).isZero();
    }

    @Test
    void limitsValidated() {
        assertThatThrownBy(() -> new HeavyConcurrency.Limits(2, 2, 6, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HeavyConcurrency.Limits(0, 2, 6, 12)).isInstanceOf(IllegalArgumentException.class);
    }

    /** Parallel: 24 oqim, 6 kompaniya — server ≤ qattiq, kompaniya ≤ 2; yumshoq chegaradan yuqorida faqat 0 oʻrinli kompaniya kiradi. */
    @Test
    void parallelTiersNeverExceeded() throws Exception {
        HeavyConcurrency sem = new HeavyConcurrency(new HeavyConcurrency.Limits(2, 2, 3, 5));
        int threads = 24;
        int rounds = 300;
        AtomicInteger maxServer = new AtomicInteger();
        AtomicInteger maxCompany = new AtomicInteger();
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int company = t % 6;
                String key = company + "|u" + t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        var permit = sem.acquire(key, "company:" + company, true).permit();
                        if (permit.isPresent()) {
                            try {
                                maxServer.accumulateAndGet(sem.runningTotal(), Math::max);
                                maxCompany.accumulateAndGet(sem.runningGroup("company:" + company), Math::max);
                                Thread.onSpinWait();
                            } finally {
                                permit.get().close();
                                permit.get().close(); // takror — ortiqcha boʻshatish yoʻq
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
        assertThat(maxServer.get()).isBetween(1, 5);
        assertThat(maxCompany.get()).isBetween(1, 2);
        assertThat(sem.keys()).isZero();
    }
}
