package uz.yuzplus.notification;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.notification.MessageModels.Assignee;
import uz.yuzplus.notification.MessageModels.Audience;
import uz.yuzplus.notification.MessageModels.BranchOption;
import uz.yuzplus.notification.MessageModels.Created;
import uz.yuzplus.notification.MessageModels.DocCard;
import uz.yuzplus.notification.MessageModels.DocComments;
import uz.yuzplus.notification.MessageModels.DocLink;
import uz.yuzplus.notification.MessageModels.Mention;
import uz.yuzplus.notification.MessageModels.ReplyPreview;
import uz.yuzplus.notification.MessageModels.SearchHit;
import uz.yuzplus.notification.MessageModels.SearchResult;
import uz.yuzplus.notification.MessageModels.FileData;
import uz.yuzplus.notification.MessageModels.FileInfo;
import uz.yuzplus.notification.MessageModels.MessageItem;
import uz.yuzplus.notification.MessageModels.MessageKind;
import uz.yuzplus.notification.MessageModels.NewThreadRequest;
import uz.yuzplus.notification.MessageModels.Person;
import uz.yuzplus.notification.MessageModels.ReadReceipt;
import uz.yuzplus.notification.MessageModels.Recipients;
import uz.yuzplus.notification.MessageModels.RoleOption;
import uz.yuzplus.notification.MessageModels.SendRequest;
import uz.yuzplus.notification.MessageModels.TaskItem;
import uz.yuzplus.notification.MessageModels.TaskScope;
import uz.yuzplus.notification.MessageModels.TaskStatus;
import uz.yuzplus.notification.MessageModels.ThreadDetail;
import uz.yuzplus.notification.MessageModels.ThreadKind;
import uz.yuzplus.notification.MessageModels.ThreadList;
import uz.yuzplus.notification.MessageModels.ThreadSummary;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.docs.DocRef;
import uz.yuzplus.shared.docs.DocType;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.BranchStaff;
import uz.yuzplus.shared.tenant.Tenants;
import uz.yuzplus.shared.text.SearchText;

/**
 * O12: ichki xabarlar va topshiriqlar. Har xodim o'z filialidagi har kimga (va barcha filiallar doirasidagi rahbarlarga)
 * yozadi; barcha filiallar doirasi — hammaga. Rol yoki butun filialga — faqat {@code messages.broadcast}. Har amalda
 * qatnashchilik serverda tekshiriladi: suhbat, xabar va fayl faqat qatnashchilarga ko'rinadi (aks holda — 404).
 */
@Service
class Messages {

    static final String SSE_EVENT = "messages";
    static final Duration EDIT_WINDOW = Duration.ofMinutes(15);
    static final int MAX_FILE_BYTES = 20 * 1024 * 1024;
    static final int MAX_FILES = 10;
    /** XV-14: biriktirilmagan fayllar kvotasi (xodimga). */
    static final int MAX_PENDING_FILES = 30;
    static final long MAX_PENDING_BYTES = 200L * 1024 * 1024;
    private static final java.util.regex.Pattern MIME = java.util.regex.Pattern.compile("^[a-z]+/[a-z0-9][a-z0-9.+\\-]{0,100}(;[ -~]*)?$");
    private static final int PAGE = 50;

    /** Xodim joriy xodimga ko'rinadimi (filial doirasi) — {@code e} va {@code r} taxalluslari bilan. */
    private static final String VISIBLE = """
            e.status = 'ACTIVE' AND (:all OR e.branch_id = :b OR r.code IN ('DIRECTOR', 'ADMIN') OR e.all_branches)
            AND (NOT :drv OR (r.code IN ('WAREHOUSE_MANAGER', 'OPERATOR', 'BRANCH_MANAGER') AND e.branch_id = :b))""";

    /** CHT-6 (egasi 11.12.2026): haydovchi faqat oʻz filialidagi Ombor mudiri, Operator va Filial rahbariga yozadi. */
    private boolean driver(long me) {
        return jdbc.sql("SELECT r.code = 'DRIVER' FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e")
                .param("e", me).query(Boolean.class).optional().orElse(false);
    }

    private final JdbcClient jdbc;
    private final NotificationStream stream;
    private final Notifications notifications;
    private final AuditLog audit;
    private final DocAccess docs;
    private final PushSender push;

    private final Tenants tenants;

    Messages(Tenants tenants, JdbcClient jdbc, NotificationStream stream, Notifications notifications, AuditLog audit, DocAccess docs, PushSender push) {
        this.tenants = tenants;
        this.docs = docs;
        this.push = push;
        this.jdbc = jdbc;
        this.stream = stream;
        this.notifications = notifications;
        this.audit = audit;
    }

    private static Long branchOf(Actor a) {
        return a.branchId() == null ? -1L : a.branchId();
    }

    // ---------------------------------------------------------------- qabul qiluvchilar

    @Transactional(readOnly = true)
    Recipients recipients(Actor a, boolean canBroadcast) {
        List<Person> people = jdbc.sql("""
                SELECT e.id, e.full_name, r.code AS role_code, r.name AS role_name, e.branch_id, b.name AS branch_name
                FROM employee e JOIN role r ON r.id = e.role_id LEFT JOIN branch b ON b.id = e.branch_id
                WHERE e.id <> :me""" + " AND " + VISIBLE + " ORDER BY e.full_name, e.id LIMIT 1000")
                .param("me", a.employeeId())
                .param("all", a.allBranches())
                .param("b", branchOf(a))
                .param("drv", driver(a.employeeId()))
                .query(Messages::person)
                .list();
        List<RoleOption> roles = canBroadcast
                ? jdbc.sql("SELECT code, name FROM role ORDER BY name").query((rs, n) -> new RoleOption(rs.getString(1), rs.getString(2))).list()
                : List.of();
        List<BranchOption> branches = canBroadcast
                ? jdbc.sql("SELECT id, name FROM branch WHERE :all OR id = :b ORDER BY name")
                        .param("all", a.allBranches())
                        .param("b", branchOf(a))
                        .query((rs, n) -> new BranchOption(rs.getLong(1), rs.getString(2)))
                        .list()
                : List.of();
        return new Recipients(people, roles, branches, canBroadcast);
    }

    // ---------------------------------------------------------------- suhbatlar

    @Transactional(readOnly = true)
    ThreadList threads(Actor a, String q) {
        // XV-13: % va _ — oddiy belgi (PostgreSQL LIKE standart ekranlash belgisi — \\)
        String like = q == null || q.isBlank() ? null : "%" + SearchText.likeEscape(q.strip().toLowerCase(Locale.ROOT)) + "%";
        List<Long> ids = jdbc.sql("""
                SELECT t.id FROM msg_thread t JOIN msg_participant p ON p.thread_id = t.id AND p.employee_id = :me
                WHERE CAST(:q AS text) IS NULL
                   OR EXISTS (SELECT 1 FROM msg_participant o JOIN employee e ON e.id = o.employee_id
                              WHERE o.thread_id = t.id AND o.employee_id <> :me AND lower(e.full_name) LIKE :q)
                   OR EXISTS (SELECT 1 FROM msg_message m WHERE m.thread_id = t.id AND m.deleted_at IS NULL
                              AND (lower(m.body) LIKE :q OR lower(m.task_title) LIKE :q))
                   OR EXISTS (SELECT 1 FROM role r WHERE r.code = t.audience_role AND lower(r.name) LIKE :q)
                   OR EXISTS (SELECT 1 FROM branch b WHERE b.id = t.audience_branch_id AND lower(b.name) LIKE :q)
                ORDER BY t.last_message_at DESC, t.id DESC LIMIT 200""")
                .param("me", a.employeeId())
                .param("q", like)
                .query(Long.class)
                .list();
        List<ThreadSummary> items = summaries(a.employeeId(), ids);
        long unread = unreadTotal(a.employeeId());
        return new ThreadList(items, unread);
    }

    long unreadTotal(long me) {
        return jdbc.sql("""
                SELECT count(*) FROM msg_participant p JOIN msg_message m ON m.thread_id = p.thread_id
                WHERE p.employee_id = :me AND m.id > p.last_read_id AND m.sender_id <> :me AND m.deleted_at IS NULL""")
                .param("me", me)
                .query(Long.class)
                .single();
    }

    long openTasks(long me) {
        return jdbc.sql("SELECT count(*) FROM msg_task_assignee WHERE employee_id = :me AND status IN ('NEW', 'IN_PROGRESS')")
                .param("me", me)
                .query(Long.class)
                .single();
    }

    private List<ThreadSummary> summaries(long me, List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Person>> others = new HashMap<>();
        Map<Long, Integer> counts = new HashMap<>();
        jdbc.sql("""
                SELECT p.thread_id, e.id, e.full_name, r.code AS role_code, r.name AS role_name, e.branch_id, b.name AS branch_name
                FROM msg_participant p JOIN employee e ON e.id = p.employee_id JOIN role r ON r.id = e.role_id
                LEFT JOIN branch b ON b.id = e.branch_id
                WHERE p.thread_id IN (:ids) ORDER BY p.thread_id, e.full_name, e.id""")
                .param("ids", ids)
                .query(rs -> {
                    long t = rs.getLong("thread_id");
                    counts.merge(t, 1, Integer::sum);
                    if (rs.getLong("id") != me) {
                        List<Person> list = others.computeIfAbsent(t, k -> new ArrayList<>());
                        if (list.size() < 5) {
                            list.add(person(rs, 0));
                        }
                    }
                });
        return jdbc.sql("""
                SELECT t.id, t.kind, t.audience, t.audience_role, ar.name AS role_name, ab.name AS branch_name, t.last_message_at,
                       t.doc_type, t.doc_id, t.doc_number,
                       lm.kind AS last_kind, lm.body AS last_body, lm.task_title AS last_title, lm.deleted_at AS last_deleted,
                       ls.full_name AS last_sender,
                       CASE WHEN p.employee_id IS NULL THEN 0 ELSE
                       (SELECT count(*) FROM msg_message m WHERE m.thread_id = t.id AND m.id > p.last_read_id
                          AND m.sender_id <> :me AND m.deleted_at IS NULL) END AS unread
                FROM msg_thread t LEFT JOIN msg_participant p ON p.thread_id = t.id AND p.employee_id = :me
                LEFT JOIN role ar ON ar.code = t.audience_role
                LEFT JOIN branch ab ON ab.id = t.audience_branch_id
                LEFT JOIN LATERAL (SELECT * FROM msg_message m WHERE m.thread_id = t.id ORDER BY m.id DESC LIMIT 1) lm ON true
                LEFT JOIN employee ls ON ls.id = lm.sender_id
                WHERE t.id IN (:ids) ORDER BY t.last_message_at DESC, t.id DESC""")
                .param("me", me)
                .param("ids", ids)
                .query((rs, n) -> {
                    long t = rs.getLong("id");
                    String kind = rs.getString("last_kind");
                    String text = rs.getTimestamp("last_deleted") != null ? null
                            : "TASK".equals(kind) ? rs.getString("last_title") : rs.getString("last_body");
                    return new ThreadSummary(t, ThreadKind.valueOf(rs.getString("kind")), Audience.valueOf(rs.getString("audience")),
                            rs.getString("audience_role"), rs.getString("role_name"), rs.getString("branch_name"),
                            others.getOrDefault(t, List.of()), counts.getOrDefault(t, 0),
                            text == null ? null : clip(text, 140), kind == null ? null : MessageKind.valueOf(kind),
                            rs.getString("last_sender"), rs.getTimestamp("last_message_at").toInstant(), rs.getLong("unread"),
                            rs.getString("doc_type") == null ? null
                                    : new DocLink(DocType.valueOf(rs.getString("doc_type")), rs.getLong("doc_id"), rs.getString("doc_number")));
                })
                .list();
    }

    private void requireParticipant(long me, long threadId) {
        boolean ok = jdbc.sql("SELECT EXISTS (SELECT 1 FROM msg_participant WHERE thread_id = :t AND employee_id = :me)")
                .param("t", threadId)
                .param("me", me)
                .query(Boolean.class)
                .single();
        if (!ok) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    private record ThreadHead(String kind, String docType, long docId) {}

    private ThreadHead head(long threadId) {
        return jdbc.sql("SELECT kind, doc_type, coalesce(doc_id, 0) FROM msg_thread WHERE id = :t")
                .param("t", threadId)
                .query((rs, n) -> new ThreadHead(rs.getString(1), rs.getString(2), rs.getLong(3)))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    /** CHT-1: oddiy suhbat — qatnashchi; hujjat izohlari — hujjatni ko'rish huquqi (aks holda 404). */
    private ThreadHead requireAccess(Actor a, long threadId) {
        ThreadHead h = head(threadId);
        if ("DOC".equals(h.kind())) {
            docs.find(DocType.valueOf(h.docType()), h.docId(), a).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        } else {
            requireParticipant(a.employeeId(), threadId);
        }
        return h;
    }

    private List<Long> participants(long threadId) {
        return jdbc.sql("SELECT employee_id FROM msg_participant WHERE thread_id = :t ORDER BY employee_id")
                .param("t", threadId)
                .query(Long.class)
                .list();
    }

    @Transactional(readOnly = true)
    ThreadDetail thread(Actor a, long threadId, Long beforeId) {
        long me = a.employeeId();
        requireAccess(a, threadId);
        ThreadSummary summary = summaries(me, List.of(threadId)).getFirst();
        List<Person> people = jdbc.sql("""
                SELECT e.id, e.full_name, r.code AS role_code, r.name AS role_name, e.branch_id, b.name AS branch_name
                FROM msg_participant p JOIN employee e ON e.id = p.employee_id JOIN role r ON r.id = e.role_id
                LEFT JOIN branch b ON b.id = e.branch_id WHERE p.thread_id = :t ORDER BY e.full_name, e.id""")
                .param("t", threadId)
                .query(Messages::person)
                .list();
        List<Long> ids = jdbc.sql("""
                SELECT id FROM msg_message WHERE thread_id = :t AND (CAST(:before AS bigint) IS NULL OR id < :before)
                ORDER BY id DESC LIMIT :n""")
                .param("t", threadId)
                .param("before", beforeId)
                .param("n", PAGE + 1)
                .query(Long.class)
                .list();
        boolean more = ids.size() > PAGE;
        List<Long> page = new ArrayList<>(more ? ids.subList(0, PAGE) : ids);
        java.util.Collections.reverse(page);
        return new ThreadDetail(summary, people, items(me, page), more);
    }

    private List<MessageItem> items(long me, List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, List<FileInfo>> files = new HashMap<>();
        jdbc.sql("SELECT id, message_id, file_name, content_type, size_bytes FROM msg_file WHERE message_id IN (:ids) ORDER BY id")
                .param("ids", ids)
                .query(rs -> {
                    files.computeIfAbsent(rs.getLong("message_id"), k -> new ArrayList<>())
                            .add(new FileInfo(rs.getLong("id"), rs.getString("file_name"), rs.getString("content_type"),
                                    rs.getInt("size_bytes"), isImage(rs.getString("content_type")), isAudio(rs.getString("content_type"))));
                });
        Map<Long, List<Assignee>> assignees = assigneesOf(ids);
        Map<Long, List<Mention>> mentions = new HashMap<>();
        jdbc.sql("""
                SELECT x.message_id, e.id, e.full_name FROM msg_mention x JOIN employee e ON e.id = x.employee_id
                WHERE x.message_id IN (:ids) ORDER BY x.message_id, e.full_name""")
                .param("ids", ids)
                .query(rs -> {
                    mentions.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new Mention(rs.getLong(2), rs.getString(3)));
                });
        Instant editFrom = Instant.now().minus(EDIT_WINDOW);
        return jdbc.sql("""
                SELECT m.*, s.full_name AS sender_name, rm.id AS r_id, rm.kind AS r_kind, rm.body AS r_body, rm.task_title AS r_title,
                       rm.deleted_at AS r_deleted, rs.full_name AS r_sender,
                       (SELECT count(*) FROM msg_participant p WHERE p.thread_id = m.thread_id AND p.employee_id <> m.sender_id) AS recipients,
                       (SELECT count(*) FROM msg_participant p WHERE p.thread_id = m.thread_id AND p.employee_id <> m.sender_id
                          AND p.last_read_id >= m.id) AS reads
                FROM msg_message m JOIN employee s ON s.id = m.sender_id
                LEFT JOIN msg_message rm ON rm.id = m.reply_to_id LEFT JOIN employee rs ON rs.id = rm.sender_id
                WHERE m.id IN (:ids) ORDER BY m.id""")
                .param("ids", ids)
                .query((rs, n) -> {
                    long id = rs.getLong("id");
                    Instant created = rs.getTimestamp("created_at").toInstant();
                    Instant deleted = instant(rs.getTimestamp("deleted_at"));
                    boolean own = rs.getLong("sender_id") == me;
                    long rid = rs.getLong("r_id");
                    ReplyPreview reply = null;
                    if (!rs.wasNull()) {
                        boolean rDeleted = rs.getTimestamp("r_deleted") != null;
                        String rText = rDeleted ? null : "TASK".equals(rs.getString("r_kind")) ? rs.getString("r_title") : rs.getString("r_body");
                        reply = new ReplyPreview(rid, rs.getString("r_sender"), rText == null ? null : clip(rText, 160), rDeleted);
                    }
                    return new MessageItem(id, rs.getLong("thread_id"), rs.getLong("sender_id"), rs.getString("sender_name"),
                            MessageKind.valueOf(rs.getString("kind")), deleted == null ? rs.getString("body") : null,
                            rs.getString("task_title"), instant(rs.getTimestamp("due_at")), created, instant(rs.getTimestamp("edited_at")),
                            deleted, deleted == null ? files.getOrDefault(id, List.of()) : List.of(), assignees.getOrDefault(id, List.of()),
                            rs.getInt("reads"), rs.getInt("recipients"), own && deleted == null && created.isAfter(editFrom), reply,
                            mentions.getOrDefault(id, List.of()));
                })
                .list();
    }

    private Map<Long, List<Assignee>> assigneesOf(Collection<Long> messageIds) {
        Map<Long, List<Assignee>> out = new HashMap<>();
        if (messageIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT a.message_id, a.employee_id, e.full_name, a.status, a.updated_at, a.done_at
                FROM msg_task_assignee a JOIN employee e ON e.id = a.employee_id
                WHERE a.message_id IN (:ids) ORDER BY a.message_id, e.full_name, e.id""")
                .param("ids", messageIds)
                .query(rs -> {
                    out.computeIfAbsent(rs.getLong("message_id"), k -> new ArrayList<>())
                            .add(new Assignee(rs.getLong("employee_id"), rs.getString("full_name"), TaskStatus.valueOf(rs.getString("status")),
                                    rs.getTimestamp("updated_at").toInstant(), instant(rs.getTimestamp("done_at"))));
                });
        return out;
    }

    @Transactional(readOnly = true)
    List<ReadReceipt> reads(Actor a, long messageId) {
        long me = a.employeeId();
        long threadId = threadOf(messageId);
        requireAccess(a, threadId);
        return jdbc.sql("""
                SELECT e.id, e.full_name, p.last_read_id >= m.id AS read
                FROM msg_message m JOIN msg_participant p ON p.thread_id = m.thread_id AND p.employee_id <> m.sender_id
                JOIN employee e ON e.id = p.employee_id WHERE m.id = :m ORDER BY read, e.full_name""")
                .param("m", messageId)
                .query((rs, n) -> new ReadReceipt(rs.getLong(1), rs.getString(2), rs.getBoolean(3)))
                .list();
    }

    private long threadOf(long messageId) {
        return jdbc.sql("SELECT thread_id FROM msg_message WHERE id = :m")
                .param("m", messageId)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    // ---------------------------------------------------------------- yuborish

    @Transactional
    Created start(Actor a, NewThreadRequest r, boolean canBroadcast) {
        long me = a.employeeId();
        Audience audience = r.audience();
        List<Long> ids = r.employeeIds() == null ? List.of() : r.employeeIds().stream().distinct().filter(id -> id != me).toList();
        if ((audience == Audience.PERSON || audience == Audience.PEOPLE) && ids.size() == 1) {
            long other = ids.getFirst();
            requireVisible(a, List.of(other));
            long thread = directThread(me, other);
            return new Created(thread, send(a, thread, r.message()));
        }
        Set<Long> members;
        String role = null;
        Long branch = null;
        switch (audience) {
            case PERSON, PEOPLE -> {
                if (ids.isEmpty()) {
                    throw YuzplusException.badRequest("messages.noRecipients");
                }
                requireVisible(a, ids);
                members = new LinkedHashSet<>(ids);
                audience = Audience.PEOPLE;
            }
            case ROLE -> {
                if (!canBroadcast) {
                    throw YuzplusException.forbidden("messages.broadcastDenied");
                }
                role = Optional.ofNullable(r.roleCode()).filter(c -> !c.isBlank()).orElseThrow(() -> YuzplusException.badRequest("messages.noRecipients"));
                branch = r.branchId();
                if (branch == null ? !a.allBranches() : !a.canAccessBranch(branch)) {
                    throw YuzplusException.forbidden("messages.branchDenied");
                }
                members = new LinkedHashSet<>(jdbc.sql(BranchStaff.sql("""
                        SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id
                        WHERE e.status = 'ACTIVE' AND r.code = :role AND (CAST(:b AS bigint) IS NULL OR e.branch_id = :b OR {ALL_BRANCHES}) AND e.id <> :me
                        ORDER BY e.id"""))
                        .param("role", role)
                        .param("b", branch)
                        .param("me", me)
                        .query(Long.class)
                        .list());
            }
            case BRANCH -> {
                if (!canBroadcast) {
                    throw YuzplusException.forbidden("messages.broadcastDenied");
                }
                branch = Optional.ofNullable(r.branchId()).orElseThrow(() -> YuzplusException.badRequest("messages.noRecipients"));
                if (!a.canAccessBranch(branch)) {
                    throw YuzplusException.forbidden("messages.branchDenied");
                }
                members = new LinkedHashSet<>(jdbc.sql(BranchStaff.sql("SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id"
                                + " WHERE e.status = 'ACTIVE' AND (e.branch_id = :b OR {ALL_BRANCHES}) AND e.id <> :me ORDER BY e.id"))
                        .param("b", branch)
                        .param("me", me)
                        .query(Long.class)
                        .list());
            }
            default -> throw new IllegalStateException();
        }
        if (members.isEmpty()) {
            throw YuzplusException.badRequest("messages.noRecipients");
        }
        long thread = jdbc.sql("""
                INSERT INTO msg_thread (kind, audience, audience_role, audience_branch_id, created_by)
                VALUES ('GROUP', :aud, :role, :b, :me) RETURNING id""")
                .param("aud", audience.name())
                .param("role", role)
                .param("b", branch)
                .param("me", me)
                .query(Long.class)
                .single();
        members.add(me);
        for (long e : members) {
            jdbc.sql("INSERT INTO msg_participant (thread_id, employee_id) VALUES (:t, :e)").param("t", thread).param("e", e).update();
        }
        return new Created(thread, send(a, thread, r.message()));
    }

    /** Ikki xodim orasidagi yagona suhbat; parallel yaratishda ham bitta (direct_key UNIQUE). */
    private long directThread(long me, long other) {
        String key = Math.min(me, other) + ":" + Math.max(me, other);
        Optional<Long> created = jdbc.sql("""
                INSERT INTO msg_thread (kind, audience, direct_key, created_by) VALUES ('DIRECT', 'PERSON', :k, :me)
                ON CONFLICT (direct_key) DO NOTHING RETURNING id""")
                .param("k", key)
                .param("me", me)
                .query(Long.class)
                .optional();
        if (created.isPresent()) {
            for (long e : List.of(me, other)) {
                jdbc.sql("INSERT INTO msg_participant (thread_id, employee_id) VALUES (:t, :e)").param("t", created.get()).param("e", e).update();
            }
            return created.get();
        }
        return jdbc.sql("SELECT id FROM msg_thread WHERE direct_key = :k").param("k", key).query(Long.class).single();
    }

    private void requireVisible(Actor a, List<Long> ids) {
        long visible = jdbc.sql("SELECT count(*) FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id IN (:ids) AND " + VISIBLE)
                .param("ids", ids)
                .param("all", a.allBranches())
                .param("b", branchOf(a))
                .param("drv", driver(a.employeeId()))
                .query(Long.class)
                .single();
        if (visible != ids.size()) {
            throw YuzplusException.forbidden("messages.recipientDenied");
        }
    }

    @Transactional
    long send(Actor a, long threadId, SendRequest r) {
        long me = a.employeeId();
        ThreadHead head = requireAccess(a, threadId);
        boolean doc = "DOC".equals(head.kind());
        if (doc && r.kind() == MessageKind.TASK) {
            throw YuzplusException.badRequest("messages.docNoTask");
        }
        if (r.replyToId() != null) {
            boolean sameThread = jdbc.sql("SELECT EXISTS (SELECT 1 FROM msg_message WHERE id = :m AND thread_id = :t)")
                    .param("m", r.replyToId()).param("t", threadId).query(Boolean.class).single();
            if (!sameThread) {
                throw YuzplusException.badRequest("messages.replyMissing");
            }
        }
        List<Long> mentioned = mentionable(a, threadId, doc, r.mentionIds());
        if (doc) {
            jdbc.sql("INSERT INTO msg_participant (thread_id, employee_id) VALUES (:t, :e) ON CONFLICT DO NOTHING")
                    .param("t", threadId).param("e", me).update();
        }
        List<Long> fileIds = r.fileIds() == null ? List.of() : r.fileIds().stream().distinct().toList();
        if (fileIds.size() > MAX_FILES) {
            throw YuzplusException.badRequest("messages.tooManyFiles", MAX_FILES);
        }
        String body = r.body() == null || r.body().isBlank() ? null : r.body().strip();
        String title = r.taskTitle() == null || r.taskTitle().isBlank() ? null : r.taskTitle().strip();
        boolean task = r.kind() == MessageKind.TASK;
        if (task && title == null) {
            throw YuzplusException.badRequest("messages.taskTitleRequired");
        }
        if (!task && body == null && fileIds.isEmpty()) {
            throw YuzplusException.badRequest("messages.empty");
        }
        if (task && r.dueAt() != null && r.dueAt().isBefore(Instant.now().minus(Duration.ofMinutes(1)))) {
            throw YuzplusException.badRequest("messages.duePast");
        }
        List<Long> others = participants(threadId).stream().filter(id -> id != me).toList();
        if (task && others.isEmpty()) {
            throw YuzplusException.badRequest("messages.noRecipients");
        }
        long id = jdbc.sql("""
                INSERT INTO msg_message (thread_id, sender_id, kind, body, task_title, due_at, reply_to_id)
                VALUES (:t, :me, :k, :body, :title, :due, :reply) RETURNING id""")
                .param("reply", r.replyToId())
                .param("t", threadId)
                .param("me", me)
                .param("k", r.kind().name())
                .param("body", body)
                .param("title", task ? title : null)
                .param("due", task && r.dueAt() != null ? Timestamp.from(r.dueAt()) : null)
                .query(Long.class)
                .single();
        if (!fileIds.isEmpty()) {
            int attached = jdbc.sql("UPDATE msg_file SET message_id = :m WHERE id IN (:ids) AND uploaded_by = :me AND message_id IS NULL")
                    .param("m", id)
                    .param("ids", fileIds)
                    .param("me", me)
                    .update();
            if (attached != fileIds.size()) {
                throw YuzplusException.badRequest("messages.fileMissing");
            }
        }
        if (task) {
            for (long e : others) {
                jdbc.sql("INSERT INTO msg_task_assignee (message_id, employee_id) VALUES (:m, :e)").param("m", id).param("e", e).update();
            }
            audit.record(new AuditEntry("task.create", "msg_message", Long.toString(id), null,
                    Map.of("title", title, "assignees", others, "dueAt", r.dueAt() == null ? "" : r.dueAt().toString()), null), a);
        }
        for (long e : mentioned) {
            jdbc.sql("INSERT INTO msg_mention (message_id, employee_id) VALUES (:m, :e) ON CONFLICT DO NOTHING").param("m", id).param("e", e).update();
            if (doc) {
                jdbc.sql("INSERT INTO msg_participant (thread_id, employee_id) VALUES (:t, :e) ON CONFLICT DO NOTHING")
                        .param("t", threadId).param("e", e).update();
            }
            jdbc.sql("INSERT INTO msg_reminder (kind, message_id, employee_id) VALUES ('MENTION', :m, :e) ON CONFLICT DO NOTHING")
                    .param("m", id).param("e", e).update();
        }
        notifyNew(a, threadId, head, id, body == null ? (title == null ? "" : title) : body, mentioned);
        jdbc.sql("UPDATE msg_thread SET last_message_at = now() WHERE id = :t").param("t", threadId).update();
        jdbc.sql("UPDATE msg_participant SET last_read_id = :m WHERE thread_id = :t AND employee_id = :me")
                .param("m", id)
                .param("t", threadId)
                .param("me", me)
                .update();
        stream.signalAfterCommit(participants(threadId), SSE_EVENT);
        return id;
    }

    /**
     * CHT-2: belgilash mumkin bo'lganlar — oddiy suhbatda qatnashchilar, hujjat izohida — ko'rinadigan xodimlar (filial doirasi).
     * Ruxsatsizlari jimgina tashlab yuboriladi emas — xato (UI faqat ro'yxatdagilarni taklif qiladi).
     */
    private List<Long> mentionable(Actor a, long threadId, boolean doc, List<Long> requested) {
        long me = a.employeeId();
        List<Long> ids = requested == null ? List.of() : requested.stream().distinct().filter(x -> x != me).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        if (ids.size() > 20) {
            throw YuzplusException.badRequest("messages.mentionDenied");
        }
        if (doc) {
            requireVisible(a, ids);
        } else if (!participants(threadId).containsAll(ids)) {
            throw YuzplusException.badRequest("messages.mentionDenied");
        }
        return ids;
    }

    /**
     * Bildirishnomalar: belgilanganlarga — «sizni belgiladi»; hujjat izohida — hujjat egalari va izoh qatnashchilariga
     * «yangi izoh» (o'zidan va belgilanganlardan tashqari).
     */
    private void notifyNew(Actor a, long threadId, ThreadHead head, long messageId, String text, List<Long> mentioned) {
        long me = a.employeeId();
        String meName = jdbc.sql("SELECT full_name FROM employee WHERE id = :e").param("e", me).query(String.class).single();
        String snippet = clip(text, 200);
        boolean doc = "DOC".equals(head.kind());
        String link = doc ? DocAccess.link(DocType.valueOf(head.docType()), head.docId()) : "/messages?thread=" + threadId + "&m=" + messageId;
        String where = doc ? jdbc.sql("SELECT doc_number FROM msg_thread WHERE id = :t").param("t", threadId).query(String.class).single() : "";
        if (!mentioned.isEmpty()) {
            notifications.notifyEmployees(mentioned, notifications.message("CHAT", doc ? "chat.mentionDoc" : "chat.mention", link,
                    "mention-" + messageId, meName, snippet, where));
        }
        if (doc) {
            java.util.Set<Long> to = new LinkedHashSet<>(participants(threadId));
            docs.find(DocType.valueOf(head.docType()), head.docId(), a).ifPresent(d -> to.addAll(d.owners()));
            to.remove(me);
            to.removeAll(mentioned);
            if (!to.isEmpty()) {
                notifications.notifyEmployees(to, notifications.message("CHAT", "chat.comment", link, "comment-" + messageId, where, meName, snippet));
            }
        } else {
            // CHT-6: mobil ilova (haydovchi) — yangi xabar push'i (bildirishnoma yozuvisiz; qurilma tokeni bo'lganlarga).
            List<Long> to = participants(threadId).stream().filter(e -> e != me && !mentioned.contains(e)).toList();
            if (!to.isEmpty()) {
                push.afterCommit(to, meName, snippet.isEmpty() ? "📎" : snippet, link);
            }
        }
    }

    // ---------------------------------------------------------------- CHT-1: hujjat izohlari

    private Optional<Long> docThreadId(DocType type, long docId) {
        return jdbc.sql("SELECT id FROM msg_thread WHERE doc_type = :d AND doc_id = :i").param("d", type.name()).param("i", docId)
                .query(Long.class).optional();
    }

    @Transactional(readOnly = true)
    DocComments docComments(Actor a, DocType type, long docId, Long beforeId) {
        DocRef ref = docs.find(type, docId, a).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        DocLink link = new DocLink(type, ref.id(), ref.number());
        Optional<Long> thread = docThreadId(type, docId);
        if (thread.isEmpty()) {
            return new DocComments(link, null, List.of(), false, 0);
        }
        ThreadDetail d = thread(a, thread.get(), beforeId);
        long count = jdbc.sql("SELECT count(*) FROM msg_message WHERE thread_id = :t AND deleted_at IS NULL").param("t", thread.get())
                .query(Long.class).single();
        return new DocComments(link, thread.get(), d.messages(), d.hasMore(), count);
    }

    /** Izohlar soni (karta tabi uchun «Izohlar · N»). Ko'rish huquqi bo'lmasa — 404. */
    @Transactional(readOnly = true)
    long docCount(Actor a, DocType type, long docId) {
        docs.find(type, docId, a).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        return docThreadId(type, docId).map(t -> jdbc.sql("SELECT count(*) FROM msg_message WHERE thread_id = :t AND deleted_at IS NULL")
                .param("t", t).query(Long.class).single()).orElse(0L);
    }

    @Transactional
    Created comment(Actor a, DocType type, long docId, SendRequest r) {
        DocRef ref = docs.find(type, docId, a).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        long thread = docThreadId(type, docId).orElseGet(() -> {
            Optional<Long> created = jdbc.sql("""
                    INSERT INTO msg_thread (kind, audience, doc_type, doc_id, doc_number, doc_branch_id, created_by)
                    VALUES ('DOC', 'DOC', :d, :i, :n, :b, :me) ON CONFLICT (doc_type, doc_id) DO NOTHING RETURNING id""")
                    .param("d", type.name()).param("i", docId).param("n", ref.number()).param("b", ref.branchId())
                    .param("me", a.employeeId()).query(Long.class).optional();
            created.ifPresent(t -> {
                for (long owner : ref.owners()) {
                    jdbc.sql("INSERT INTO msg_participant (thread_id, employee_id) VALUES (:t, :e) ON CONFLICT DO NOTHING")
                            .param("t", t).param("e", owner).update();
                }
            });
            return created.orElseGet(() -> docThreadId(type, docId).orElseThrow());
        });
        return new Created(thread, send(a, thread, r));
    }

    /** CHT-2: @ bilan belgilash ro'yxati. */
    @Transactional(readOnly = true)
    List<Person> mentionables(Actor a, Long threadId, DocType type, Long docId) {
        boolean doc;
        if (threadId != null) {
            doc = "DOC".equals(requireAccess(a, threadId).kind());
        } else if (type != null && docId != null) {
            docs.find(type, docId, a).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            doc = true;
        } else {
            throw YuzplusException.badRequest("messages.noRecipients");
        }
        if (doc) {
            return recipients(a, false).people();
        }
        return jdbc.sql("""
                SELECT e.id, e.full_name, r.code AS role_code, r.name AS role_name, e.branch_id, b.name AS branch_name
                FROM msg_participant p JOIN employee e ON e.id = p.employee_id JOIN role r ON r.id = e.role_id
                LEFT JOIN branch b ON b.id = e.branch_id WHERE p.thread_id = :t AND e.id <> :me AND e.status = 'ACTIVE'
                ORDER BY e.full_name, e.id""")
                .param("t", threadId).param("me", a.employeeId()).query(Messages::person).list();
    }

    /** CHT-2: matndagi hujjat raqamlari kartochkalari — faqat ko'ra oladiganlari. */
    @Transactional(readOnly = true)
    List<DocCard> cards(Actor a, List<String> numbers) {
        List<DocCard> out = new ArrayList<>();
        numbers.stream().filter(n -> n != null && n.matches(DOC_NUMBER)).distinct().limit(20).forEach(n -> docs.findByNumber(n, a)
                .ifPresent(d -> out.add(new DocCard(d.type(), d.id(), d.number(), d.title(), d.amount(), d.status(), d.statusSince(),
                        DocAccess.link(d.type(), d.id()).replace("&tab=comments", "").replace("?tab=comments", "")))));
        return out;
    }

    static final String DOC_NUMBER = "(BY|KR|KK)-[A-Z]{2,6}-\\d{3,12}";

    // ---------------------------------------------------------------- CHT-4: qidiruv

    private record Hit(long messageId, long threadId, long senderId, String senderName, Instant createdAt, String text, String kind,
            String docType, long docId) {}

    @Transactional(readOnly = true)
    SearchResult search(Actor a, String q) {
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        if (needle.length() < 2) {
            return new SearchResult(List.of(), List.of());
        }
        String like = "%" + SearchText.likeEscape(needle) + "%";
        List<Hit> raw = jdbc.sql("""
                SELECT m.id, m.thread_id, m.sender_id, s.full_name, m.created_at, coalesce(m.task_title || ' — ' || m.body, m.task_title, m.body) AS text,
                       t.kind, t.doc_type, coalesce(t.doc_id, 0) AS doc_id
                FROM msg_message m JOIN msg_thread t ON t.id = m.thread_id JOIN employee s ON s.id = m.sender_id
                LEFT JOIN msg_participant p ON p.thread_id = t.id AND p.employee_id = :me
                WHERE m.deleted_at IS NULL AND (p.employee_id IS NOT NULL OR t.kind = 'DOC')
                  AND (lower(m.body) LIKE :q OR lower(m.task_title) LIKE :q OR lower(s.full_name) LIKE :q OR lower(t.doc_number) LIKE :q)
                ORDER BY m.id DESC LIMIT 300""")
                .param("me", a.employeeId())
                .param("q", like)
                .query((rs, n) -> new Hit(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getTimestamp(5).toInstant(),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getLong(9)))
                .list();
        Map<Long, Boolean> docVisible = new HashMap<>();
        List<SearchHit> hits = new ArrayList<>();
        List<Long> threads = new ArrayList<>();
        for (Hit h : raw) {
            if ("DOC".equals(h.kind()) && !docVisible.computeIfAbsent(h.threadId(),
                    t -> docs.find(DocType.valueOf(h.docType()), h.docId(), a).isPresent())) {
                continue;
            }
            hits.add(new SearchHit(h.messageId(), h.threadId(), h.senderId(), h.senderName(), h.createdAt(), snippet(h.text(), needle)));
            if (!threads.contains(h.threadId())) {
                threads.add(h.threadId());
            }
            if (hits.size() >= 50) {
                break;
            }
        }
        return new SearchResult(hits, summaries(a.employeeId(), threads));
    }

    /** Topilgan so'z atrofidagi parcha (≈ 120 belgi). */
    static String snippet(String text, String needle) {
        if (text == null) {
            return "";
        }
        String one = text.replaceAll("\\s+", " ").strip();
        int i = one.toLowerCase(Locale.ROOT).indexOf(needle);
        if (i < 0 || one.length() <= 120) {
            return clip(one, 120);
        }
        int from = Math.max(0, i - 40);
        int to = Math.min(one.length(), from + 120);
        return (from > 0 ? "…" : "") + one.substring(from, to) + (to < one.length() ? "…" : "");
    }

    // ---------------------------------------------------------------- tahrirlash, o'chirish, o'qildi

    private record Own(long threadId, String kind, Instant createdAt, Instant deletedAt, long senderId) {}

    private Own own(Actor a, long messageId) {
        long me = a.employeeId();
        Own m = jdbc.sql("SELECT thread_id, kind, created_at, deleted_at, sender_id FROM msg_message WHERE id = :m FOR UPDATE")
                .param("m", messageId)
                .query((rs, n) -> new Own(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant(), instant(rs.getTimestamp(4)), rs.getLong(5)))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        requireAccess(a, m.threadId());
        if (m.senderId() != me) {
            throw YuzplusException.forbidden("messages.notOwn");
        }
        if (m.deletedAt() != null) {
            throw YuzplusException.conflict("messages.deleted");
        }
        if (m.createdAt().isBefore(Instant.now().minus(EDIT_WINDOW))) {
            throw YuzplusException.conflict("messages.editExpired");
        }
        return m;
    }

    @Transactional
    void edit(Actor a, long messageId, String body) {
        Own m = own(a, messageId);
        String text = body == null || body.isBlank() ? null : body.strip();
        boolean hasFiles = jdbc.sql("SELECT EXISTS (SELECT 1 FROM msg_file WHERE message_id = :m)").param("m", messageId).query(Boolean.class).single();
        if ("MESSAGE".equals(m.kind()) && text == null && !hasFiles) {
            throw YuzplusException.badRequest("messages.empty");
        }
        jdbc.sql("UPDATE msg_message SET body = :b, edited_at = now() WHERE id = :m").param("b", text).param("m", messageId).update();
        stream.signalAfterCommit(participants(m.threadId()), SSE_EVENT);
    }

    @Transactional
    void delete(Actor a, long messageId) {
        Own m = own(a, messageId);
        if ("TASK".equals(m.kind())) {
            throw YuzplusException.conflict("messages.taskNoDelete");
        }
        jdbc.sql("DELETE FROM msg_file WHERE message_id = :m").param("m", messageId).update();
        jdbc.sql("UPDATE msg_message SET body = NULL, deleted_at = now() WHERE id = :m").param("m", messageId).update();
        stream.signalAfterCommit(participants(m.threadId()), SSE_EVENT);
    }

    @Transactional
    void markRead(Actor a, long threadId, long upTo) {
        long me = a.employeeId();
        requireAccess(a, threadId);
        int n = jdbc.sql("""
                UPDATE msg_participant SET last_read_id = LEAST(:m, (SELECT coalesce(max(id), 0) FROM msg_message WHERE thread_id = :t))
                WHERE thread_id = :t AND employee_id = :me AND last_read_id < :m""")
                .param("m", upTo)
                .param("t", threadId)
                .param("me", me)
                .update();
        if (n > 0) {
            stream.signalAfterCommit(participants(threadId), SSE_EVENT);
        }
    }

    // ---------------------------------------------------------------- topshiriqlar

    private record TaskHead(long threadId, long senderId, String title) {}

    @Transactional
    void setStatus(Actor a, long messageId, TaskStatus status) {
        long me = a.employeeId();
        TaskHead t = jdbc.sql("SELECT thread_id, sender_id, task_title FROM msg_message WHERE id = :m AND kind = 'TASK'")
                .param("m", messageId)
                .query((rs, n) -> new TaskHead(rs.getLong(1), rs.getLong(2), rs.getString(3)))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        requireParticipant(me, t.threadId());
        String link = "/messages?thread=" + t.threadId();
        String meName = jdbc.sql("SELECT full_name FROM employee WHERE id = :e").param("e", me).query(String.class).single();
        if (status == TaskStatus.IN_PROGRESS || status == TaskStatus.DONE) {
            List<String> from = status == TaskStatus.IN_PROGRESS ? List.of("NEW") : List.of("NEW", "IN_PROGRESS");
            int n = jdbc.sql("""
                    UPDATE msg_task_assignee SET status = :s, updated_at = now(), done_at = CASE WHEN :s = 'DONE' THEN now() END
                    WHERE message_id = :m AND employee_id = :me AND status IN (:from)""")
                    .param("s", status.name())
                    .param("m", messageId)
                    .param("me", me)
                    .param("from", from)
                    .update();
            if (n == 0) {
                throw YuzplusException.conflict("messages.taskStatus");
            }
            if (t.senderId() != me) {
                String text = status == TaskStatus.DONE ? "task.done" : "task.inProgress";
                notifications.notifyEmployees(List.of(t.senderId()), notifications.message("TASK", text, link,
                        "task-" + messageId + "-" + me + "-" + status.name() + "-" + System.nanoTime(), t.title(), meName));
            }
        } else {
            if (t.senderId() != me) {
                throw YuzplusException.forbidden("messages.notOwn");
            }
            List<String> from = status == TaskStatus.NEW ? List.of("DONE", "CANCELLED") : List.of("NEW", "IN_PROGRESS", "DONE");
            List<Long> changed = jdbc.sql("""
                    UPDATE msg_task_assignee SET status = :s, updated_at = now(), done_at = NULL
                    WHERE message_id = :m AND status IN (:from) RETURNING employee_id""")
                    .param("s", status.name())
                    .param("m", messageId)
                    .param("from", from)
                    .query(Long.class)
                    .list();
            if (changed.isEmpty()) {
                throw YuzplusException.conflict("messages.taskStatus");
            }
            String text = status == TaskStatus.NEW ? "task.reopened" : "task.cancelled";
            notifications.notifyEmployees(changed, notifications.message("TASK", text, link,
                    "task-" + messageId + "-" + status.name() + "-" + System.nanoTime(), t.title(), meName));
        }
        audit.record(new AuditEntry("task.status", "msg_message", Long.toString(messageId), null, Map.of("status", status.name()), null), a);
        stream.signalAfterCommit(participants(t.threadId()), SSE_EVENT);
    }

    @Transactional(readOnly = true)
    List<TaskItem> tasks(Actor a, TaskScope scope, TaskStatus status, boolean overdueOnly) {
        long me = a.employeeId();
        List<Long> ids = scope == TaskScope.MINE
                ? jdbc.sql("""
                        SELECT m.id FROM msg_message m JOIN msg_task_assignee x ON x.message_id = m.id AND x.employee_id = :me
                        ORDER BY (x.status IN ('NEW', 'IN_PROGRESS')) DESC, m.due_at NULLS LAST, m.id DESC LIMIT 500""")
                        .param("me", me).query(Long.class).list()
                : jdbc.sql("SELECT id FROM msg_message WHERE kind = 'TASK' AND sender_id = :me ORDER BY id DESC LIMIT 500")
                        .param("me", me).query(Long.class).list();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Assignee>> assignees = assigneesOf(ids);
        Instant now = Instant.now();
        List<TaskItem> out = new ArrayList<>();
        jdbc.sql("""
                SELECT m.id, m.thread_id, m.task_title, m.body, m.due_at, m.created_at, m.sender_id, s.full_name
                FROM msg_message m JOIN employee s ON s.id = m.sender_id WHERE m.id IN (:ids)""")
                .param("ids", ids)
                .query(rs -> {
                    long id = rs.getLong("id");
                    List<Assignee> list = assignees.getOrDefault(id, List.of());
                    TaskStatus st = scope == TaskScope.MINE
                            ? list.stream().filter(x -> x.employeeId() == me).map(Assignee::status).findFirst().orElse(TaskStatus.NEW)
                            : overall(list);
                    Instant due = instant(rs.getTimestamp("due_at"));
                    boolean overdue = due != null && due.isBefore(now) && (st == TaskStatus.NEW || st == TaskStatus.IN_PROGRESS);
                    if ((status == null || status == st) && (!overdueOnly || overdue)) {
                        out.add(new TaskItem(id, rs.getLong("thread_id"), rs.getString("task_title"), rs.getString("body"), due,
                                rs.getTimestamp("created_at").toInstant(), rs.getLong("sender_id"), rs.getString("full_name"), st, overdue, list));
                    }
                });
        Map<Long, Integer> order = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            order.put(ids.get(i), i);
        }
        out.sort(java.util.Comparator.comparingInt(t -> order.get(t.messageId())));
        return out;
    }

    /** Guruh topshirig'i umumiy holati: hammasi bekor → bekor; qolganlari bajarilgan → bajarildi; aks holda eng orqadagi. */
    static TaskStatus overall(List<Assignee> list) {
        List<TaskStatus> live = list.stream().map(Assignee::status).filter(s -> s != TaskStatus.CANCELLED).toList();
        if (live.isEmpty()) {
            return TaskStatus.CANCELLED;
        }
        if (live.contains(TaskStatus.NEW)) {
            return live.stream().allMatch(s -> s == TaskStatus.NEW) ? TaskStatus.NEW : TaskStatus.IN_PROGRESS;
        }
        return live.contains(TaskStatus.IN_PROGRESS) ? TaskStatus.IN_PROGRESS : TaskStatus.DONE;
    }

    // ---------------------------------------------------------------- fayllar

    @Transactional
    MessageModels.MessageFile upload(Actor a, String fileName, String contentType, byte[] data) {
        if (data.length == 0) {
            throw YuzplusException.badRequest("messages.fileEmpty");
        }
        if (data.length > MAX_FILE_BYTES) {
            throw YuzplusException.badRequest("messages.fileSize");
        }
        if (isAudio(contentType) && data.length > MAX_AUDIO_BYTES) {
            throw YuzplusException.badRequest("messages.audioSize");
        }
        // XV-14: xodimga kvota — xabarga biriktirilmagan (kutishdagi) fayllar soni va hajmi cheklangan
        record Pending(long count, long bytes) {}
        Pending pending = jdbc.sql("""
                SELECT count(*), coalesce(sum(size_bytes), 0) FROM msg_file WHERE uploaded_by = :me AND message_id IS NULL""")
                .param("me", a.employeeId())
                .query((rs, n) -> new Pending(rs.getLong(1), rs.getLong(2)))
                .single();
        if (pending.count() >= MAX_PENDING_FILES || pending.bytes() + data.length > MAX_PENDING_BYTES) {
            throw YuzplusException.badRequest("messages.fileQuota");
        }
        String name = fileName == null || fileName.isBlank() ? "fayl" : fileName.replaceAll("[\\\\/\\p{Cntrl}]", "_").strip();
        if (name.length() > 200) {
            name = name.substring(name.length() - 200);
        }
        // XV-14: tur faqat «tur/kichik-tur[;parametrlar]» koʻrinishida (boshqaruv belgilarisiz, kichik harf) — aks holda application/octet-stream
        String type = contentType == null || contentType.length() > 120 ? "" : contentType.strip().toLowerCase(Locale.ROOT);
        type = MIME.matcher(type).matches() ? type : "application/octet-stream";
        long id = jdbc.sql("""
                INSERT INTO msg_file (uploaded_by, file_name, content_type, size_bytes, data) VALUES (:me, :n, :t, :s, :d) RETURNING id""")
                .param("me", a.employeeId())
                .param("n", name)
                .param("t", type)
                .param("s", data.length)
                .param("d", data)
                .query(Long.class)
                .single();
        return new MessageModels.MessageFile(id, name, type, data.length, isImage(type), isAudio(type));
    }

    /** Faylni yuklab olish: faqat yuklagan xodim yoki suhbat qatnashchisi; o'chirilgan xabar fayli — yo'q. */
    @Transactional(readOnly = true)
    FileData file(Actor a, long fileId) {
        record Meta(Long threadId, long uploadedBy, boolean deleted) {}
        Meta meta = jdbc.sql("""
                SELECT m.thread_id, f.uploaded_by, m.deleted_at IS NOT NULL FROM msg_file f LEFT JOIN msg_message m ON m.id = f.message_id
                WHERE f.id = :f""")
                .param("f", fileId)
                .query((rs, n) -> {
                    long t = rs.getLong(1);
                    return new Meta(rs.wasNull() ? null : t, rs.getLong(2), rs.getBoolean(3));
                })
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (meta.threadId() == null ? meta.uploadedBy() != a.employeeId() : meta.deleted()) {
            throw YuzplusException.notFound("error.notFound");
        }
        if (meta.threadId() != null) {
            requireAccess(a, meta.threadId());
        }
        return jdbc.sql("SELECT file_name, content_type, data FROM msg_file WHERE id = :f")
                .param("f", fileId)
                .query((rs, n) -> new FileData(rs.getString(1), rs.getString(2), rs.getBytes(3)))
                .single();
    }

    /** Yuklangan, lekin xabarga biriktirilmagan fayllar bir kundan keyin o'chiriladi. */
    @Scheduled(cron = "0 15 3 * * *", zone = "Asia/Tashkent")
    public void dropOrphanFiles() {
        // SA0-1: bitta DELETE — tranzaksiyasiz ham atomar; kompaniya konteksti ulanishdan OLDIN oʻrnatiladi
        tenants.forEachActive("Messages.dropOrphanFiles",
                () -> jdbc.sql("DELETE FROM msg_file WHERE message_id IS NULL AND created_at < now() - interval '1 day'").update());
    }

    // ---------------------------------------------------------------- yordamchi

    static final int MAX_AUDIO_BYTES = 5 * 1024 * 1024;

    /** CHT-6: ovozli xabar (m4a/aac, webm/opus, mp4, ogg, mpeg). */
    static boolean isAudio(String contentType) {
        if (contentType == null) {
            return false;
        }
        String t = contentType.toLowerCase(Locale.ROOT);
        int semi = t.indexOf(';');
        t = semi < 0 ? t : t.substring(0, semi).strip();
        return Set.of("audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/webm", "audio/ogg", "audio/mpeg", "audio/wav")
                .contains(t);
    }

    static boolean isImage(String contentType) {
        return contentType != null && Set.of("image/png", "image/jpeg", "image/webp", "image/gif").contains(contentType.toLowerCase(Locale.ROOT));
    }

    private static Person person(ResultSet rs, int n) throws SQLException {
        long b = rs.getLong("branch_id");
        Long branch = rs.wasNull() ? null : b;
        return new Person(rs.getLong("id"), rs.getString("full_name"), rs.getString("role_code"), rs.getString("role_name"), branch,
                rs.getString("branch_name"));
    }

    private static String clip(String s, int max) {
        String one = s.replaceAll("\\s+", " ").strip();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
