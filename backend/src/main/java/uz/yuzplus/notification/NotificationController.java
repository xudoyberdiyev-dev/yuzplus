package uz.yuzplus.notification;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.security.LiveSessionCheck;
import uz.yuzplus.shared.text.Texts;

/** Xodimning o'z bildirishnomalari (har kim faqat o'zinikini ko'radi — alohida ruxsat kaliti kerak emas). */
@RestController
@RequestMapping("/api/notifications")
@Tag(name = "notifications", description = "Bildirishnomalar")
public class NotificationController {

    public record NotificationItem(long id, String kind, String title, @Schema(nullable = true) String body, @Schema(nullable = true) String link,
            Instant createdAt, @Schema(nullable = true) Instant readAt) {}

    public record NotificationList(List<NotificationItem> items, long unread) {}

    private final JdbcClient jdbc;
    private final CurrentActor currentActor;
    private final NotificationStream stream;
    private final Notifications notifications;

    private final ObjectProvider<LiveSessionCheck> sessionCheck;

    NotificationController(JdbcClient jdbc, CurrentActor currentActor, NotificationStream stream, Notifications notifications,
            ObjectProvider<LiveSessionCheck> sessionCheck) {
        this.sessionCheck = sessionCheck;
        this.jdbc = jdbc;
        this.currentActor = currentActor;
        this.stream = stream;
        this.notifications = notifications;
    }

    private long me() {
        return currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized")).employeeId();
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    @Operation(summary = "Oxirgi 50 ta bildirishnoma va o'qilmaganlar soni")
    public NotificationList list() {
        if (AuditLog.inSupportSession()) {
            // SA5-2: yordam seansida ruxsat bergan xodimning shaxsiy bildirishnomalari koʻrsatilmaydi (/api/shell ham shu metod orqali)
            return new NotificationList(List.of(), 0);
        }
        long e = me();
        Locale locale = Texts.requestLocale();
        List<NotificationItem> items = jdbc.sql("""
                SELECT id, kind, title, body, link, created_at, read_at, text_key, text_args FROM notification WHERE employee_id = :e
                ORDER BY (read_at IS NULL) DESC, created_at DESC, id DESC LIMIT 50""")
                .param("e", e)
                .query((rs, n) -> {
                    var text = notifications.render(rs.getString("text_key"), rs.getString("text_args"), rs.getString("title"),
                            rs.getString("body"), locale);
                    return new NotificationItem(rs.getLong("id"), rs.getString("kind"), text.title(), text.body(), rs.getString("link"),
                            rs.getTimestamp("created_at").toInstant(), instant(rs.getTimestamp("read_at")));
                })
                .list();
        long unread = jdbc.sql("SELECT count(*) FROM notification WHERE employee_id = :e AND read_at IS NULL").param("e", e)
                .query(Long.class).single();
        return new NotificationList(items, unread);
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Real vaqt signallari (SSE): «notifications» — bildirishnomalar; «orders», «trips», «receipts» — shu filialda hujjat o'zgardi")
    SseEmitter stream(HttpServletRequest request, HttpServletResponse response) {
        if (AuditLog.inSupportSession(request)) {
            // SA5-2: filtr ham rad etadi — bu ikkinchi himoya qatlami (yoʻl qanday yozilganidan qatʼi nazar)
            throw YuzplusException.forbidden("supportAccess.readOnly");
        }
        // Proksi (Next.js rewrites, nginx) siqmasin va bufer qilmasin — hodisa darhol yetib borsin.
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        var actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        // seans/token va doira izi — heartbeat’da tekshiriladi (xodimning oʻzi boshlagan oʻzgarishlar, rol doirasi, kompaniya)
        // Tekshiruv bor-u iz olinmasa (seans/token yoʻq yoki xodim topilmadi) — oqim izsiz ochilmaydi: izsiz oqim faqat hodisa
        // bilan yopiladi va heartbeat tekshiruvidan chetda qoladi.
        LiveSessionCheck check = sessionCheck.getIfAvailable();
        if (check == null) {
            return stream.subscribe(actor, null);
        }
        LiveSessionCheck.Ticket ticket = check.capture(request, actor.employeeId())
                .orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        return stream.subscribe(actor, ticket);
    }

    @PostMapping("/{id}/read")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    @Operation(summary = "O'qildi deb belgilash")
    void read(@PathVariable long id) {
        jdbc.sql("UPDATE notification SET read_at = now() WHERE id = :id AND employee_id = :e AND read_at IS NULL")
                .param("id", id)
                .param("e", me())
                .update();
        stream.changedAfterCommit(List.of(me()));
    }

    @PostMapping("/read-all")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    @Operation(summary = "Hammasini o'qildi deb belgilash")
    void readAll() {
        long e = me();
        jdbc.sql("UPDATE notification SET read_at = now() WHERE employee_id = :e AND read_at IS NULL").param("e", e).update();
        stream.changedAfterCommit(List.of(e));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
