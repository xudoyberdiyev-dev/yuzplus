package uz.yuzplus.shared.error;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.ErrorResponse;
import tools.jackson.databind.exc.InvalidFormatException;
import uz.yuzplus.shared.money.Money;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.web.PlatformPrincipal;
import uz.yuzplus.shared.web.SafePaths;

/**
 * Barcha API xatolari RFC 9457 ProblemDetail ko'rinishida: {@code detail} — foydalanuvchi tilidagi matn
 * (nima bo'ldi + nima qilish kerak; til — {@code YUZPLUS_LOCALE} cookie), {@code code} — i18n kaliti, {@code errors} — maydon xatolari.
 * Texnik tafsilot faqat jurnalga yoziladi.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final MessageSource messages;
    private final SystemErrors systemErrors;
    /** Super admin (platforma paneli) — Spring {@code Authentication} emas, sessiya atributi; bean boʻlmasa — hech kim. */
    private final PlatformPrincipal platform;

    @Autowired
    public GlobalExceptionHandler(MessageSource messages, SystemErrors systemErrors, ObjectProvider<PlatformPrincipal> platform) {
        // har soʻrovda (RateLimitConfig kabi) — bean yaratish tartibiga bogʻliq emas
        this(messages, systemErrors, (PlatformPrincipal) r -> platform.getIfAvailable(() -> x -> Optional.empty()).currentAccount(r));
    }

    GlobalExceptionHandler(MessageSource messages, SystemErrors systemErrors) {
        this(messages, systemErrors, (PlatformPrincipal) r -> Optional.empty());
    }

    GlobalExceptionHandler(MessageSource messages, SystemErrors systemErrors, PlatformPrincipal platform) {
        this.messages = messages;
        this.systemErrors = systemErrors;
        this.platform = platform;
    }

    @ExceptionHandler(YuzplusException.class)
    ProblemDetail yuzplus(YuzplusException e) {
        ProblemDetail pd = problem(e.status(), e.code(), e.args());
        if (e.refType() != null) {
            pd.setProperty("ref", Map.of("type", e.refType(), "id", e.refId()));
        }
        e.properties().forEach(pd::setProperty);
        return pd;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(MethodArgumentNotValidException e) {
        ProblemDetail pd = problem(HttpStatus.BAD_REQUEST, "validation.failed");
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError fe : e.getBindingResult().getFieldErrors()) {
            errors.putIfAbsent(fe.getField(), messages.getMessage(fe, locale()));
        }
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler({AccessDeniedException.class, AuthorizationDeniedException.class})
    ProblemDetail accessDenied(RuntimeException e) {
        return problem(HttpStatus.FORBIDDEN, "auth.forbidden");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, fractionInWholeNumber(e) ? "error.request.wholeNumber" : "error.request");
    }

    /** Butun son (dona) maydoniga kasr son keldi — {@code spring.jackson.deserialization.accept-float-as-int: false}. */
    static boolean fractionInWholeNumber(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof InvalidFormatException f && f.getValue() instanceof Number) {
                Class<?> c = f.getTargetType();
                if (c == int.class || c == Integer.class || c == long.class || c == Long.class || c == short.class || c == Short.class) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Yo'l yoki so'rov parametri noto'g'ri turda (masalan, mavjud bo'lmagan ma'lumotnoma turi). */
    @ExceptionHandler(org.springframework.beans.TypeMismatchException.class)
    ProblemDetail typeMismatch(org.springframework.beans.TypeMismatchException e) {
        return problem(HttpStatus.BAD_REQUEST, "error.request");
    }

    /** Kiritilgan summa bazadagi NUMERIC(18,2) ga sigʻmaydi (|summa| ≥ 10^16) — ushlanmagan joylar uchun umumiy javob. */
    @ExceptionHandler(Money.OutOfRange.class)
    ProblemDetail moneyOutOfRange(Money.OutOfRange e) {
        return problem(HttpStatus.BAD_REQUEST, NUMBER_OUT_OF_RANGE);
    }

    /** Mijoz ulanishni uzdi (SSE varaq yopildi va h.k.) — javob yozib bo'lmaydi, xato emas. */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    void clientGone(AsyncRequestNotUsableException e) {
        log.debug("Mijoz ulanishi uzildi: {}", e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e, HttpServletRequest request) {
        if (numericOverflow(e)) {
            // Oxirgi himoya: tekshiruvdan oʻtib ketgan juda katta son bazada «numeric field overflow» berdi.
            // Tranzaksiya allaqachon bekor qilingan — hujjat yaratilmagan; foydalanuvchiga 500 emas, tushunarli 400.
            log.warn("Son bazadagi ustunga sigʻmadi: {} {} ({})", request.getMethod(), SafePaths.safeUri(request.getRequestURI()), e.getClass().getName());
            return problem(HttpStatus.BAD_REQUEST, NUMBER_TOO_LARGE);
        }
        if (lockConflict(e)) {
            // Deadlock / serializatsiya / qulf kutish vaqti: tranzaksiya bazada butunlay orqaga qaytgan — hech narsa yozilmagan;
            // foydalanuvchiga 500 emas, «qayta urining» (409). Optimistik (@Version) xato bu yerga tushmaydi — avvalgidek.
            log.warn("Qulf toʻqnashuvi: {} {} ({})", request.getMethod(), SafePaths.safeUri(request.getRequestURI()), e.getClass().getName());
            return problem(HttpStatus.CONFLICT, LOCK_CONFLICT);
        }
        if (e instanceof ErrorResponse er) {
            // Spring MVC'ning standart xatolari: 404, 405, 415, noto'g'ri parametr.
            HttpStatus status = HttpStatus.resolve(er.getStatusCode().value());
            if (status != null && status.is4xxClientError()) {
                return problem(status, status == HttpStatus.NOT_FOUND ? "error.notFound" : "error.request");
            }
        }
        log.error("Kutilmagan xato", e);
        // Kirgan foydalanuvchi — Spring Security soʻrov oʻramida principal bor (anonim tokenda null) yoki super admin sessiyasi
        // (platforma yoʻllari permitAll — principal yoʻq); kirishsiz — chegaralanadi
        boolean authenticated = request.getUserPrincipal() != null || platformSession(request);
        systemErrors.record(request.getMethod(), SafePaths.pathTemplate(request.getRequestURI()), e, authenticated);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "error.unexpected");
    }

    private boolean platformSession(HttpServletRequest request) {
        try {
            return platform.currentAccount(request).isPresent();
        } catch (RuntimeException ex) {
            // sessiyani oʻqib boʻlmadi (masalan, sessiya bazasi) — kirishsiz deb hisoblanadi, xato javobi buzilmaydi
            return false;
        }
    }

    public ProblemDetail problem(HttpStatus status, String code, Object... args) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, messages.getMessage(code, args, code, locale()));
        pd.setProperty("code", code);
        return pd;
    }

    static final String NUMBER_OUT_OF_RANGE = "error.numberOutOfRange";
    /** Bazadagi istalgan son ustuniga sigʻmagan qiymat (pul boʻlishi shart emas — miqdor, foiz va h.k.). */
    static final String NUMBER_TOO_LARGE = "error.numberTooLarge";

    /** PostgreSQL SQLSTATE 22003 (numeric_value_out_of_range) sabablar zanjirining istalgan joyida. */
    static boolean numericOverflow(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof java.sql.SQLException sql && "22003".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /** Bir vaqtda ishlash tufayli bazadagi qulf toʻqnashuvi — foydalanuvchi bir ozdan keyin qayta urinadi. */
    static final String LOCK_CONFLICT = "error.lockConflict";

    /** PostgreSQL: 40P01 deadlock_detected, 40001 serialization_failure, 55P03 lock_not_available. */
    private static final java.util.Set<String> LOCK_SQL_STATES = java.util.Set.of("40P01", "40001", "55P03");

    /**
     * Sabablar zanjirida pessimistik qulf xatosi (Spring {@code PessimisticLockingFailureException} — {@code CannotAcquireLockException},
     * {@code CannotSerializeTransactionException}, deadlock; JPA {@code PessimisticLockException}/{@code LockTimeoutException})
     * yoki 40P01/40001/55P03 SQLSTATE bormi. Optimistik qulf ({@code @Version}) zanjirda boʻlsa — yoʻq (uning ishlovi oʻzgarmaydi).
     */
    static boolean lockConflict(Throwable e) {
        boolean found = false;
        int depth = 0;
        for (Throwable t = e; t != null && depth < 32; t = t.getCause() == t ? null : t.getCause(), depth++) {
            if (t instanceof org.springframework.dao.OptimisticLockingFailureException
                    || t instanceof jakarta.persistence.OptimisticLockException) {
                return false;
            }
            if (t instanceof org.springframework.dao.PessimisticLockingFailureException
                    || t instanceof jakarta.persistence.PessimisticLockException
                    || t instanceof jakarta.persistence.LockTimeoutException
                    || t instanceof java.sql.SQLException sql && sql.getSQLState() != null && LOCK_SQL_STATES.contains(sql.getSQLState())) {
                found = true;
            }
        }
        return found;
    }

    private static Locale locale() {
        return Texts.requestLocale();
    }
}
