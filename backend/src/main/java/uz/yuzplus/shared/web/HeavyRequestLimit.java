package uz.yuzplus.shared.web;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * XV-15: ogʻir soʻrovlar ({@link HeavyRequest} bilan belgilangan handlerlar: Excel/ZIP/PDF eksport, hisobot fayllari, Excel
 * importlari, koʻchirish ustasi) — foydalanuvchiga daqiqasiga
 * {@value #PER_MINUTE} tagacha va bir vaqtda {@value #CONCURRENT} tagacha (keyingisi darhol 429 {@code error.heavyBusy}).
 * Oddiy ishda yetarli (bitta hujjatni chop etish — 1 soʻrov), lekin skript yoki parallel soʻrovlar bilan serverni band qilib boʻlmaydi.
 * <p>Oʻrin {@link #afterCompletion} da (xato/istisno boʻlsa ham) boʻshatiladi; async soʻrovda — async yakunida (redispatch yoki
 * {@link AsyncListener}), bir marta.
 */
class HeavyRequestLimit implements AsyncHandlerInterceptor {

    static final int PER_MINUTE = 60;
    static final int CONCURRENT = 2;
    static final String PERMIT = HeavyRequestLimit.class.getName() + ".permit";

    private final RateLimits limits;
    private final HeavyConcurrency concurrency;

    HeavyRequestLimit(RateLimits limits) {
        this(limits, new HeavyConcurrency(CONCURRENT));
    }

    HeavyRequestLimit(RateLimits limits, HeavyConcurrency concurrency) {
        this.limits = limits;
        this.concurrency = concurrency;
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
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return true;
        }
        if (!limits.tryAcquire("heavy", auth.getName(), PER_MINUTE)) {
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "error.tooManyRequests");
        }
        // SA0-1: kalitda kompaniya — xodim login/id lari kompaniyalar orasida takrorlanishi mumkin
        String key = TenantContext.effective().companyId() + "|" + auth.getName();
        HeavyConcurrency.Permit permit = concurrency.tryAcquire(key)
                .orElseThrow(() -> new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "error.heavyBusy", CONCURRENT));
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
