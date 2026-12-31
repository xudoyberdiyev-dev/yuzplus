package uz.yuzplus.shared.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.CurrentActor;

/**
 * Audit jurnali (SPEC 13): faqat qo'shiladi (bazada trigger UPDATE/DELETE ni taqiqlaydi).
 * Chaqiruvchining tranzaksiyasida yoziladi — hujjat o'tkazilmasa, audit ham yozilmaydi.
 */
@Service
public class AuditLog {

    /**
     * SA5-2: «Kompaniya nomidan kirish» seansi id si (sessiya atributi, {@code identity} moduli yozadi). Seans ichidagi har audit yozuviga
     * {@code new_value.supportSession} qoʻshiladi — kim nomidan emas, qaysi yordam seansida bajarilgani koʻrinsin.
     */
    public static final String SUPPORT_SESSION_ATTR = "yuzplus.supportSession";

    /** SA5-2: soʻrov «kompaniya nomidan kirish» seansidami (shaxsiy maʼlumot — bildirishnomalar, sessiyalar — berilmaydi). */
    public static boolean inSupportSession() {
        return currentRequest().map(AuditLog::inSupportSession).orElse(false);
    }

    /** SA5-2: seansni boshlashda ruxsat bergan xodim id si (sessiya atributi, {@code identity} moduli yozadi). */
    public static final String SUPPORT_GRANTER_ATTR = "yuzplus.supportSession.granter";

    /**
     * SA5-2: shu xodimning shaxsiy maʼlumoti (telefon, email, tugʻilgan sana, kirishlar, Telegram) joriy soʻrovda yashirilishi kerakmi —
     * yordam seansida ruxsat bergan xodim uchun. Seansda ruxsat beruvchi nomaʼlum boʻlsa — har kim uchun (xavfsiz tomonga).
     */
    public static boolean hidesPersonalOf(long employeeId) {
        return currentRequest().map(r -> hidesPersonalOf(r, employeeId)).orElse(false);
    }

    /**
     * SA5-2: yordam seansida ruxsat bergan xodim id si. Seansda emas — boʻsh; seansda, lekin nomaʼlum — {@code -1} (hamma uchun yashirish,
     * {@link #hidesPersonalOf(long)} kabi xavfsiz tomonga).
     */
    public static Optional<Long> supportGranter() {
        return currentRequest().filter(AuditLog::inSupportSession).map(r -> {
            try {
                return r.getSession(false).getAttribute(SUPPORT_GRANTER_ATTR) instanceof Long g ? g : -1L;
            } catch (IllegalStateException | NullPointerException e) {
                return -1L;
            }
        });
    }

    /** {@link #hidesPersonalOf(long)} — berilgan soʻrov uchun. */
    public static boolean hidesPersonalOf(HttpServletRequest request, long employeeId) {
        if (!inSupportSession(request)) {
            return false;
        }
        try {
            return !(request.getSession(false).getAttribute(SUPPORT_GRANTER_ATTR) instanceof Long granter) || granter == employeeId;
        } catch (IllegalStateException | NullPointerException e) {
            return true;
        }
    }

    /** {@link #inSupportSession()} — berilgan soʻrov uchun. */
    public static boolean inSupportSession(HttpServletRequest request) {
        jakarta.servlet.http.HttpSession s = request == null ? null : request.getSession(false);
        if (s == null) {
            return false;
        }
        try {
            return s.getAttribute(SUPPORT_SESSION_ATTR) instanceof Long;
        } catch (IllegalStateException e) {
            return false; // sessiya bekor qilingan
        }
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final CurrentActor currentActor;

    AuditLog(JdbcClient jdbc, JsonMapper json, CurrentActor currentActor) {
        this.jdbc = jdbc;
        this.json = json;
        this.currentActor = currentActor;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEntry entry) {
        record(entry, currentActor.current().orElse(null));
    }

    /** Xodim hali sessiyada bo'lmagan holatlar uchun (masalan, login). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEntry entry, Actor actor) {
        Optional<HttpServletRequest> request = currentRequest();
        jdbc.sql("""
                INSERT INTO audit_log (employee_id, branch_id, action, entity_type, entity_id, old_value, new_value, reason,
                                       ip_address, request_id)
                VALUES (:employee, :branch, :action, :type, :id, CAST(:old AS jsonb), CAST(:new AS jsonb), :reason,
                        CAST(:ip AS inet), :requestId)""")
                .param("employee", actor == null ? null : actor.employeeId())
                .param("branch", actor == null ? null : actor.branchId())
                .param("action", entry.action())
                .param("type", entry.entityType())
                .param("id", entry.entityId())
                .param("old", toJson(entry.oldValue()))
                .param("new", toJson(withSupportSession(entry.newValue(), request)))
                .param("reason", entry.reason())
                .param("ip", request.map(HttpServletRequest::getRemoteAddr).orElse(null))
                .param("requestId", request.map(r -> r.getHeader("X-Request-Id")).map(AuditLog::limit).orElse(null))
                .update();
    }

    private static Map<String, ?> withSupportSession(Map<String, ?> value, Optional<HttpServletRequest> request) {
        Object id = request.map(r -> r.getSession(false)).map(s -> {
            try {
                return s.getAttribute(SUPPORT_SESSION_ATTR);
            } catch (IllegalStateException e) {
                return null; // sessiya bekor qilingan
            }
        }).orElse(null);
        if (!(id instanceof Long) || (value != null && value.containsKey("supportSession"))) {
            return value;
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        if (value != null) {
            out.putAll(value);
        }
        out.put("supportSession", id);
        return out;
    }

    private String toJson(Map<String, ?> value) {
        return value == null ? null : json.writeValueAsString(value);
    }

    private static String limit(String value) {
        return value.length() > 64 ? value.substring(0, 64) : value;
    }

    private static Optional<HttpServletRequest> currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                ? Optional.of(attrs.getRequest())
                : Optional.empty();
    }
}
