package uz.yuzplus.shared.web;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * XV-15: ogʻir soʻrovlar ({@link HeavyRequest} bilan belgilangan handlerlar: Excel/ZIP/PDF eksport, hisobot fayllari, Excel
 * importlari, koʻchirish ustasi) — foydalanuvchiga daqiqasiga
 * {@value #PER_MINUTE} tagacha va bir vaqtda {@value #CONCURRENT} tagacha; bundan tashqari bir kompaniyada bir vaqtda
 * {@value #COMPANY_CONCURRENT} tagacha va butun serverda {@value #SERVER_CONCURRENT} tagacha (keyingisi darhol 429
 * {@code error.heavyBusy}) — bir kompaniyaning koʻp xodimi yoki koʻp kompaniya birgalikda serverni band qila olmaydi.
 * Oddiy ishda yetarli (bitta hujjatni chop etish — 1 soʻrov), lekin skript yoki parallel soʻrovlar bilan serverni band qilib boʻlmaydi.
 * <p>429 javobida {@code Retry-After} (soniya): daqiqalik chegarada — oyna tugashigacha, bandlikda — {@value #BUSY_RETRY_SECONDS}.
 * <p>Oʻrin {@link #afterCompletion} da (xato/istisno boʻlsa ham) boʻshatiladi; async soʻrovda — async yakunida (redispatch yoki
 * {@link AsyncListener}), bir marta.
 * <p><b>Kalit</b> (kim): ERP yoʻllarida — kompaniya + kirgan foydalanuvchi; super admin yoʻllarida ({@code /api/platform/**},
 * handler klassi boʻyicha) — platforma hisobi ({@link PlatformPrincipal}, kompaniyaga bogʻliq emas). Shaxs aniqlanmasa (anonim) —
 * alohida IP hisobi: umumiy «anonymousUser» chelagi yoʻq, boshqalarning oʻrnini band qilib boʻlmaydi.
 * <p><b>Guruh</b> (kompaniya darajasi): ERP yoʻllarida — kompaniya; super admin yoʻllari — umumiy «platform» guruhi; anonim
 * soʻrovlar — umumiy «anon» guruhi (kompaniya xodimlarining oʻrnini ham, serverning hammasini ham egallay olmaydi).
 */
class HeavyRequestLimit implements AsyncHandlerInterceptor {

    static final int PER_MINUTE = 60;
    static final int CONCURRENT = 2;
    /** Bitta kompaniya (yoki platforma / anonim guruhi) boʻyicha bir vaqtdagi ogʻir soʻrovlar. */
    static final int COMPANY_CONCURRENT = 3;
    /** Butun server nusxasi boʻyicha bir vaqtdagi ogʻir soʻrovlar. */
    static final int SERVER_CONCURRENT = 5;
    /** Bir vaqtdagi oʻrinlar band: qachon boʻshashi nomaʼlum — shuncha soniyadan keyin qayta urinish tavsiya qilinadi. */
    static final int BUSY_RETRY_SECONDS = 5;
    static final String PERMIT = HeavyRequestLimit.class.getName() + ".permit";

    static final String PLATFORM_PREFIX = "/api/platform";
    private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();

    private final RateLimits limits;
    private final HeavyConcurrency concurrency;
    private final PlatformPrincipal platform;

    HeavyRequestLimit(RateLimits limits, PlatformPrincipal platform) {
        this(limits, new HeavyConcurrency(CONCURRENT, COMPANY_CONCURRENT, SERVER_CONCURRENT), platform);
    }

    HeavyRequestLimit(RateLimits limits, HeavyConcurrency concurrency, PlatformPrincipal platform) {
        this.limits = limits;
        this.concurrency = concurrency;
        this.platform = platform;
    }

    /** Super admin paneli handleri: controller klassining barcha yoʻllari {@code /api/platform} ostida (URL emas, handler boʻyicha). */
    static boolean platform(Object handler) {
        if (!(handler instanceof HandlerMethod hm)) {
            return false;
        }
        RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), RequestMapping.class);
        return rm != null && rm.path().length > 0
                && Arrays.stream(rm.path()).allMatch(p -> p.equals(PLATFORM_PREFIX) || p.startsWith(PLATFORM_PREFIX + "/"));
    }

    /** Chegara kaliti: daqiqalik hisob va bir vaqtdagi oʻrinlar shu kalit boʻyicha. */
    record Key(boolean platformAccount, String bucket, String who, String concurrency, String group) {}

    static final String PLATFORM_GROUP = "platform";
    static final String ANON_GROUP = "anon";

    Key key(HttpServletRequest request, Object handler) {
        String ip = "ip:" + request.getRemoteAddr();
        if (platform(handler)) {
            Optional<Long> account = platform.currentAccount(request);
            return account.map(id -> new Key(true, "heavy", "admin:" + id, "platform|admin:" + id, PLATFORM_GROUP))
                    .orElseGet(() -> new Key(true, "heavy", ip, "platform|" + ip, PLATFORM_GROUP));
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        // SA0-1: kalitda kompaniya — xodim login/id lari kompaniyalar orasida takrorlanishi mumkin
        long company = TenantContext.effective().companyId();
        if (auth == null || !auth.isAuthenticated() || TRUST.isAnonymous(auth)) {
            return new Key(false, "heavy-anon", ip, company + "#" + ip, ANON_GROUP);
        }
        return new Key(false, "heavy", auth.getName(), company + "|" + auth.getName(), "company:" + company);
    }

    /** Ogʻir handler: metod yoki uning klassi {@link HeavyRequest} bilan belgilangan (URL qanday yozilganidan qatʼi nazar). */
    static boolean heavy(Object handler) {
        return handler instanceof HandlerMethod hm
                && (hm.hasMethodAnnotation(HeavyRequest.class) || AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), HeavyRequest.class));
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getAttribute(PERMIT) != null) {
            return true; // async redispatch — oʻrin birinchi dispatch'da olingan
        }
        if (!heavy(handler)) {
            return true;
        }
        Key key = key(request, handler);
        boolean ok = key.platformAccount()
                ? limits.tryAcquirePlatform(key.bucket(), key.who(), PER_MINUTE)
                : limits.tryAcquire(key.bucket(), key.who(), PER_MINUTE);
        if (!ok) {
            response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(limits.secondsToNextWindow()));
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "error.tooManyRequests");
        }
        HeavyConcurrency.Permit permit = concurrency.tryAcquire(key.concurrency(), key.group()).orElseThrow(() -> {
            response.setHeader(HttpHeaders.RETRY_AFTER, Integer.toString(BUSY_RETRY_SECONDS));
            return new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "error.heavyBusy", CONCURRENT);
        });
        request.setAttribute(PERMIT, permit);
        return true;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(request.getAttribute(PERMIT) instanceof HeavyConcurrency.Permit permit)) {
            return;
        }
        if (!request.isAsyncStarted()) {
            // Zaxira: async boshlanmagan boʻlsa listener qoʻyib boʻlmaydi va afterCompletion kelmaydi — oʻrin shu yerda boʻshatiladi
            request.removeAttribute(PERMIT);
            permit.close();
            return;
        }
        // Redispatch boʻlmasa ham (vaqt tugashi, mijoz uzilishi) async yakunida boʻshatiladi; Permit takror boʻshatilmaydi
        request.getAsyncContext().addListener(new AsyncListener() {
            @Override
            public void onComplete(AsyncEvent event) {
                permit.close();
            }

            @Override
            public void onTimeout(AsyncEvent event) {
                // vaqt tugashidan keyin onComplete albatta keladi
            }

            @Override
            public void onError(AsyncEvent event) {
                permit.close();
            }

            @Override
            public void onStartAsync(AsyncEvent event) {
                // qayta startAsync — redispatch'dagi afterCompletion boʻshatadi
            }
        });
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (request.getAttribute(PERMIT) instanceof HeavyConcurrency.Permit permit) {
            request.removeAttribute(PERMIT);
            permit.close();
        }
    }
}
