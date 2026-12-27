package uz.yuzplus.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.UrlPathHelper;
import uz.yuzplus.identity.company.SupportAccess;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA5-2: «Kompaniya nomidan kirish» seansi — markaziy himoya (har soʻrovda, controllerlardan oldin).
 * <ul>
 *   <li>Seans yaroqliligi: ruxsat muddati, bekor qilinmagani, platforma xodimi faol va {@code impersonate.view} ruxsati borligi, sessiyadagi
 *       kompaniya seans kompaniyasiga tengligi. Yaroqsiz — seans yopiladi (audit), sessiya bekor, javob 401 {@code supportAccess.ended}.</li>
 *   <li>Faqat koʻrish: GET/HEAD/OPTIONS dan boshqa har qanday soʻrov — 403 {@code supportAccess.readOnly} (audit, rad etilganlar soni).
 *       Yagona istisno — chiqish ({@code POST /api/auth/logout}): u Spring Security LogoutFilter’da (bu filtrdan oldin) bajariladi,
 *       seans {@link SupportLogoutHandler} orqali «LOGOUT» sababi bilan yopiladi.</li>
 *   <li>Real vaqt oqimi ({@code /api/notifications/stream}) — 403: u ruxsat bergan xodim nomidagi shaxsiy bildirishnomalarni uzatardi va
 *       30 daqiqa ochiq turardi.</li>
 *   <li>Ichki xabarlar ({@code /api/messages/**}) — 403 {@code supportAccess.privateMessages}; istisno — hujjat izohlari
 *       ({@code /docs/…}, {@code /doc-cards}).</li>
 *   <li>Audit: har API guruhi (masalan {@code sales/orders}) seansda birinchi marta — kompaniya {@code audit_log} va platforma auditiga;
 *       eksport ({@link #isExport}) va har fayl yuklab olish (javobdan keyin, {@link #isDownload}) — har safar {@code supportAccess.export}
 *       (yoʻli bilan); soʻrovlar soni seans qatorida.</li>
 *   <li>Seansni almashtirish ({@code POST /api/auth/support-session}) filtrdan oʻtkaziladi: controller oldingi seansni REPLACED bilan yopadi.</li>
 *   <li>Yoʻl qarorlari — dekodlangan va normallashtirilgan yoʻl boʻyicha ({@link #pathOf}): {@code /api/notifications/str%65am} ham oqim.</li>
 * </ul>
 */
class SupportSessionFilter extends OncePerRequestFilter {

    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");
    private static final int MAX_GROUPS = 200;
    /** Real vaqt oqimi (SSE) — ruxsat bergan xodimning shaxsiy bildirishnomalari va uzoq ulanish; seansda rad etiladi. */
    static final String STREAM = "/api/notifications/stream";
    /** Ichki xabarlar — ruxsat bergan xodimning shaxsiy suhbatlari; seansda faqat hujjat izohlari ochiq ({@link #isPrivateMessages}). */
    static final String MESSAGES = "/api/messages";

    private final SupportAccess access;
    private final HandlerExceptionResolver resolver;

    SupportSessionFilter(SupportAccess access, HandlerExceptionResolver resolver) {
        this.access = access;
        this.resolver = resolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        Object attr = session == null ? null : session.getAttribute(SupportAccess.SESSION_ATTR);
        if (!(attr instanceof Long sessionId)) {
            chain.doFilter(request, response);
            return;
        }
        String path = pathOf(request);
        if (path.equals(SecurityConfig.SUPPORT_REDEEM) && "POST".equalsIgnoreCase(request.getMethod())) {
            // yangi token bilan seansni almashtirish — oldingisi controllerda REPLACED bilan yopiladi
            chain.doFilter(request, response);
            return;
        }
        String ip = request.getRemoteAddr();
        long companyId = TenantContext.effective().companyId();
        Optional<SupportAccess.Live> live = access.check(sessionId, companyId, ip);
        if (live.isEmpty()) {
            try {
                session.invalidate();
            } catch (IllegalStateException ignored) {
                // allaqachon bekor qilingan
            }
            SecurityContextHolder.clearContext();
            resolver.resolveException(request, response, null, YuzplusException.unauthorized("supportAccess.ended"));
            return;
        }
        if (path.equals(STREAM) || path.startsWith(STREAM + "/")) {
            // hisobga olinmaydi (avtomatik soʻrov); frontend seansda oqimga ulanmaydi
            resolver.resolveException(request, response, null, YuzplusException.forbidden("supportAccess.readOnly"));
            return;
        }
        String group = group(path);
        if (isPrivateMessages(path)) {
            // ruxsat bergan xodimning shaxsiy suhbatlari koʻrish doirasiga kirmaydi (hujjat izohlari — kiradi)
            access.record(live.get(), request.getMethod(), path, group, false, true, false, ip);
            resolver.resolveException(request, response, null, YuzplusException.forbidden("supportAccess.privateMessages"));
            return;
        }
        boolean denied = !SAFE.contains(request.getMethod());
        boolean newGroup = false;
        if (!denied) {
            @SuppressWarnings("unchecked")
            Set<String> seen = session.getAttribute(SupportAccess.GROUPS_ATTR) instanceof Set<?> s ? (Set<String>) s : Set.of();
            if (!seen.contains(group) && seen.size() < MAX_GROUPS) {
                Set<String> next = new HashSet<>(seen);
                next.add(group);
                session.setAttribute(SupportAccess.GROUPS_ATTR, next);
                newGroup = true;
            }
        }
        if (denied) {
            access.record(live.get(), request.getMethod(), path, group, false, true, false, ip);
            resolver.resolveException(request, response, null, YuzplusException.forbidden("supportAccess.readOnly"));
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            // javobdan keyin: fayl yuklab olinganini javob sarlavhalari aniqlaydi (yoʻl qanday nomlanganidan qatʼi nazar)
            boolean export = isExport(path)
                    || isDownload(response.getStatus(), response.getContentType(), response.getHeader("Content-Disposition"));
            // DispatcherServlet soʻrov kontekstini tozalagan boʻlishi mumkin — audit (seans id, IP) uchun qayta oʻrnatiladi
            var previous = RequestContextHolder.getRequestAttributes();
            if (previous == null) {
                RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
            }
            try {
                access.record(live.get(), request.getMethod(), path, group, newGroup, false, export, ip);
            } finally {
                if (previous == null) {
                    RequestContextHolder.resetRequestAttributes();
                }
            }
        }
    }

    /** Ichki xabarlar ({@code /api/messages/**}) — hujjat izohlari va hujjat kartalaridan tashqari hammasi shaxsiy. */
    static boolean isPrivateMessages(String path) {
        if (!(path.equals(MESSAGES) || path.startsWith(MESSAGES + "/"))) {
            return false;
        }
        return !(path.startsWith(MESSAGES + "/docs/") || path.equals(MESSAGES + "/doc-cards"));
    }

    /**
     * Fayl yuklab olish: muvaffaqiyatli javob va {@code Content-Disposition} bor yoki turi JSON ham, real vaqt oqimi ham emas
     * (xlsx, pdf, zip, rasm …). Boʻsh turdagi javob (204, HEAD) — yuklab olish emas.
     */
    static boolean isDownload(int status, String contentType, String disposition) {
        if (status < 200 || status >= 300) {
            return false;
        }
        if (disposition != null && !disposition.isBlank()) {
            return true;
        }
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        String type = contentType.toLowerCase(java.util.Locale.ROOT);
        return !type.contains("json") && !type.startsWith(org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE);
    }

    private static final UrlPathHelper PATHS = UrlPathHelper.defaultInstance; // dekodlaydi, «;…» ni olib tashlaydi

    /** Ilova ichidagi yoʻl: dekodlangan, «;» parametrlarisiz, takroriy va oxirgi «/» siz — Spring MVC moslashtiradigan yoʻlga mos. */
    static String pathOf(HttpServletRequest request) {
        return normalize(PATHS.getPathWithinApplication(request));
    }

    static String normalize(String raw) {
        String p = raw == null || raw.isEmpty() ? "/" : raw;
        p = p.replaceAll("/{2,}", "/");
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p.startsWith("/") ? p : "/" + p;
    }

    private static final Set<String> EXPORT_SEGMENTS = Set.of("export", "pdf", "download", "xlsx", "csv", "file");

    /** Eksport / fayl yuklab olish: oxirgi boʻlak {@code export}, {@code pdf} … yoki {@code .xlsx/.pdf/.csv} kengaytmali. */
    static boolean isExport(String path) {
        String last = path.substring(path.lastIndexOf('/') + 1).toLowerCase(java.util.Locale.ROOT);
        return EXPORT_SEGMENTS.contains(last) || last.endsWith(".xlsx") || last.endsWith(".pdf") || last.endsWith(".csv");
    }

    /** {@code /api/sales/orders/123/lines} → {@code sales/orders}: raqamli va uzun boʻlaklarsiz birinchi ikki boʻlak. */
    static String group(String path) {
        String p = path.startsWith("/api/") ? path.substring(5) : path.startsWith("/") ? path.substring(1) : path;
        StringBuilder sb = new StringBuilder();
        int parts = 0;
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || seg.chars().allMatch(Character::isDigit) || seg.length() > 40) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(seg.replaceAll("[^A-Za-z0-9._-]", "_"));
            if (++parts == 2) {
                break;
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
