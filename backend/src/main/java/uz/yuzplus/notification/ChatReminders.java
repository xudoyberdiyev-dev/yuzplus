package uz.yuzplus.notification;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.notification.MessageModels.MessageKind;
import uz.yuzplus.notification.MessageModels.TaskStatus;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.CurrentActor;
import uz.yuzplus.shared.settings.SettingKey;
import uz.yuzplus.shared.settings.SystemSettings;
import uz.yuzplus.shared.telegram.TelegramNotifier;
import uz.yuzplus.shared.telegram.TelegramTaskActions;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * CHT-5 (egasi 11.12.2026): chat eslatmalari Telegramga — oʻqilmagan xabar ({@link SettingKey#chatRemindMin} daqiqadan keyin,
 * suhbatdagi oʻqilmagan «toʻplam» uchun bir marta), @belgilash, topshiriq muddati yaqin (1 soat) va oʻtgan. Har xabar/topshiriq
 * uchun bir xodimga bir marta ({@code msg_reminder} kaliti). Jim soatlar 22:00–08:00 — navbatda turadi, ertalab yuboriladi.
 * Telegram bogʻlanmagan yoki bot sozlanmagan boʻlsa — yuborilmaydi (dastur ichidagi bildirishnoma baribir bor).
 */
@Service
class ChatReminders implements TelegramTaskActions {

    private static final Logger log = LoggerFactory.getLogger(ChatReminders.class);
    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    static final int QUIET_FROM = 22;
    static final int QUIET_TO = 8;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DMHM = DateTimeFormatter.ofPattern("dd.MM HH:mm");

    private final JdbcClient jdbc;
    private final SystemSettings settings;
    private final List<TelegramNotifier> telegram;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Messages messages;
    private final CurrentActor currentActor;

    private final Tenants tenants;

    ChatReminders(Tenants tenants, JdbcClient jdbc, SystemSettings settings, List<TelegramNotifier> telegram, TransactionTemplate tx, Clock clock,
            Messages messages, CurrentActor currentActor) {
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.settings = settings;
        this.telegram = telegram;
        this.tx = tx;
        this.clock = clock;
        this.messages = messages;
        this.currentActor = currentActor;
    }

    static boolean quiet(ZonedDateTime t) {
        int h = t.withZoneSameInstant(TASHKENT).getHour();
        return h >= QUIET_FROM || h < QUIET_TO;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void tick() {
        try {
            tenants.forEachActive("ChatReminders.tick", () -> {
                enqueue();
                if (!quiet(ZonedDateTime.now(clock))) {
                    deliver();
                }
            });
        } catch (RuntimeException e) {
            log.warn("Chat eslatmalari: {}", e.getMessage());
        }
    }

    /** Navbatga qoʻyish (idempotent — ON CONFLICT DO NOTHING). Faqat Telegram bogʻlagan faol xodimlarga. */
    void enqueue() {
        int minutes = settings.intValue(SettingKey.chatRemindMin);
        tx.executeWithoutResult(s -> {
            // Oʻqilmagan: suhbatdagi oxirgi oʻqilmagan xabar N daqiqadan eski va shu «toʻplam» uchun hali eslatilmagan.
            jdbc.sql("""
                    INSERT INTO msg_reminder (kind, message_id, employee_id)
                    SELECT 'UNREAD', x.mid, x.employee_id FROM (
                        SELECT p.employee_id, p.thread_id, p.last_read_id, max(m.id) AS mid
                        FROM msg_participant p JOIN msg_message m ON m.thread_id = p.thread_id
                        JOIN employee_telegram tg ON tg.employee_id = p.employee_id
                        JOIN employee e ON e.id = p.employee_id AND e.status = 'ACTIVE'
                        WHERE m.id > p.last_read_id AND m.sender_id <> p.employee_id AND m.deleted_at IS NULL
                          AND m.created_at > now() - interval '1 day'
                        GROUP BY p.employee_id, p.thread_id, p.last_read_id) x
                    JOIN msg_message lm ON lm.id = x.mid
                    WHERE lm.created_at <= now() - make_interval(mins => :min)
                      AND NOT EXISTS (SELECT 1 FROM msg_reminder r JOIN msg_message rm ON rm.id = r.message_id
                                      WHERE r.kind = 'UNREAD' AND r.employee_id = x.employee_id AND rm.thread_id = x.thread_id
                                        AND rm.id > x.last_read_id)
                    ON CONFLICT DO NOTHING""")
                    .param("min", minutes)
                    .update();
            // Topshiriq muddati: 1 soat qoldi / oʻtdi (oxirgi bir kun ichida).
            jdbc.sql("""
                    INSERT INTO msg_reminder (kind, message_id, employee_id)
                    SELECT CASE WHEN m.due_at > now() THEN 'DUE_SOON' ELSE 'OVERDUE' END, m.id, a.employee_id
                    FROM msg_message m JOIN msg_task_assignee a ON a.message_id = m.id
                    JOIN employee_telegram tg ON tg.employee_id = a.employee_id
                    WHERE m.kind = 'TASK' AND a.status IN ('NEW', 'IN_PROGRESS')
                      AND m.due_at BETWEEN now() - interval '1 day' AND now() + interval '1 hour'
                    ON CONFLICT DO NOTHING""")
                    .update();
        });
    }

    private record Pending(String kind, long messageId, long employeeId, long threadId, String body, String title, String sender,
            java.time.Instant dueAt, String docNumber, String docType, long docId, boolean stillUnread, String taskStatus) {}

    /** Navbatdagilarni yuborish (jim soatdan tashqari). Eskirgan (oʻqilgan, bajarilgan) — yuborilmaydi, belgilanadi. */
    void deliver() {
        List<Pending> list = tx.execute(s -> jdbc.sql("""
                SELECT r.kind, r.message_id, r.employee_id, m.thread_id, m.body, m.task_title, se.full_name, m.due_at,
                       t.doc_number, t.doc_type, coalesce(t.doc_id, 0) AS doc_id,
                       coalesce((SELECT p.last_read_id < m.id FROM msg_participant p WHERE p.thread_id = m.thread_id
                                 AND p.employee_id = r.employee_id), false) AS unread,
                       (SELECT a.status FROM msg_task_assignee a WHERE a.message_id = m.id AND a.employee_id = r.employee_id) AS task_status
                FROM msg_reminder r JOIN msg_message m ON m.id = r.message_id JOIN msg_thread t ON t.id = m.thread_id
                JOIN employee se ON se.id = m.sender_id
                WHERE r.sent_at IS NULL ORDER BY r.created_at LIMIT 100 FOR UPDATE OF r SKIP LOCKED""")
                .query((rs, n) -> new Pending(rs.getString("kind"), rs.getLong("message_id"), rs.getLong("employee_id"),
                        rs.getLong("thread_id"), rs.getString("body"), rs.getString("task_title"), rs.getString("full_name"),
                        rs.getTimestamp("due_at") == null ? null : rs.getTimestamp("due_at").toInstant(), rs.getString("doc_number"),
                        rs.getString("doc_type"), rs.getLong("doc_id"), rs.getBoolean("unread"), rs.getString("task_status")))
                .list());
        if (list == null) {
            return;
        }
        for (Pending p : list) {
            boolean relevant = switch (p.kind()) {
                case "UNREAD" -> p.stillUnread();
                case "DUE_SOON", "OVERDUE" -> "NEW".equals(p.taskStatus()) || "IN_PROGRESS".equals(p.taskStatus());
                default -> true;
            };
            if (relevant) {
                String text = text(p);
                String path = p.docType() != null
                        ? DocAccess.link(uz.yuzplus.shared.docs.DocType.valueOf(p.docType()), p.docId())
                        : "/messages?thread=" + p.threadId() + "&m=" + p.messageId();
                Long task = p.kind().equals("DUE_SOON") || p.kind().equals("OVERDUE") ? p.messageId() : null;
                for (TelegramNotifier t : telegram) {
                    t.personal(p.employeeId(), text, path, task);
                }
            }
            jdbc.sql("UPDATE msg_reminder SET sent_at = now() WHERE kind = :k AND message_id = :m AND employee_id = :e")
                    .param("k", p.kind()).param("m", p.messageId()).param("e", p.employeeId()).update();
        }
    }

    static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replaceAll("\\s+", " ").strip();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    private String text(Pending p) {
        String where = p.docNumber() == null ? "" : " (" + p.docNumber() + ")";
        return switch (p.kind()) {
            case "MENTION" -> "@ 100+: " + p.sender() + " sizni belgiladi" + where + ":\n" + clip(p.body(), 300);
            case "DUE_SOON" -> "⏰ 100+: topshiriq muddati yaqin — " + HM.format(p.dueAt().atZone(TASHKENT)) + "\n" + clip(p.title(), 200);
            case "OVERDUE" -> "⚠️ 100+: topshiriq muddati oʻtdi — " + DMHM.format(p.dueAt().atZone(TASHKENT)) + "\n" + clip(p.title(), 200);
            default -> "💬 100+: oʻqilmagan xabar" + where + "\n" + p.sender() + ": "
                    + clip(p.title() != null ? p.title() : p.body() == null ? "📎" : p.body(), 300);
        };
    }

    // ===== Telegram «✓ Bajarildi» =====

    @Override
    public String done(long messageId) {
        var actor = currentActor.current().orElseThrow(() -> YuzplusException.unauthorized("auth.unauthorized"));
        String title = jdbc.sql("SELECT task_title FROM msg_message WHERE id = :m AND kind = :k").param("m", messageId)
                .param("k", MessageKind.TASK.name()).query(String.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        messages.setStatus(actor, messageId, TaskStatus.DONE);
        return title;
    }
}
