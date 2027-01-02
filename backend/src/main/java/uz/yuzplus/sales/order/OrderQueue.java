package uz.yuzplus.sales.order;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.notification.Notifications;
import uz.yuzplus.sales.order.OrderModels.OrderStatus;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.db.Rows;
import uz.yuzplus.shared.error.SystemErrors;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.BranchStaff;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * NQ — buyurtma navbati tartibi (egasi 04.12.2026): qatʼiy navbat (Yigʻuvchi «Keyingisini olish» — shoshilinch, keyin eng eski),
 * «Navbatsiz berish» (Ombor mudiri), «Shoshilinch» (Filial rahbari / Direktor), kutish chegaralari (filial boʻyicha, sariq/qizil),
 * toʻxtatish sababi, qizil chegaradan oshganda eskalatsiya va «Turib qolgan buyurtmalar» hisoboti. Kutish — buyurtma yuborilgan
 * paytdan ({@code submitted_at}, boʻlmasa yaratilgan) yoʻlga chiqquncha.
 */
@Service
public class OrderQueue {

    static final int DEFAULT_WARN_HOURS = 24;
    static final int DEFAULT_ALERT_HOURS = 48;

    /** Kutayotgan (yoʻlga chiqmagan) holatlar — kutish vaqti shular uchun koʻrsatiladi. */
    static final List<String> WAITING = List.of("PENDING_APPROVAL", "QUEUED", "PICKING", "MARKING", "CHECKING", "DOCUMENTING", "LOADING");

    /** Toʻxtatish yoki toʻxtatishdan davom ettirish mumkin boʻlgan holatlar (yigʻish boshlanmagan). */
    private static final Set<OrderStatus> HOLDABLE = Set.of(OrderStatus.PENDING_APPROVAL, OrderStatus.QUEUED);

    /** Kutish darajasi: NORMAL — chegaragacha, WARN — sariq, ALERT — qizil. */
    public enum Level { NORMAL, WARN, ALERT }

    /**
     * Toʻxtatish sababi: qoʻlda — NO_STOCK (Ombor mudiri / Yigʻuvchi), CUSTOMER_ASKED (Operator), OTHER (izoh majburiy);
     * avtomatik — DEBT_LIMIT (tasdiqqa qarz/limit sababli), APPROVAL (boshqa tasdiq).
     */
    public enum StopReason { NO_STOCK, CUSTOMER_ASKED, OTHER, DEBT_LIMIT, APPROVAL }

    /** Qoʻlda tanlanadigan sabablar. */
    public enum HoldReason { NO_STOCK, CUSTOMER_ASKED, OTHER }

    @Schema(description = "NQ: navbat va kutish holati (faqat yoʻlga chiqmagan buyurtmalar uchun)")
    public record QueueInfo(
            @Schema(description = "Kutish boshlangan payt (yuborilgan)") Instant waitingSince,
            @Schema(description = "Kutish, daqiqa") long waitingMinutes,
            Level level,
            boolean urgent,
            @Schema(nullable = true) String urgentReason,
            @Schema(nullable = true) StopReason stopReason,
            @Schema(nullable = true, description = "Qoʻlda toʻxtatilgan boʻlsa izoh") String stopNote,
            @Schema(nullable = true, description = "Navbatsiz berilgan yigʻuvchi") Long assignedPickerId,
            @Schema(nullable = true) String assignedPicker,
            @Schema(nullable = true) String assignedReason,
            @Schema(description = "Filial chegaralari, soat") int warnHours,
            int alertHours) {}

    public record Sla(int warnHours, int alertHours) {
        static final Sla DEFAULT = new Sla(DEFAULT_WARN_HOURS, DEFAULT_ALERT_HOURS);
    }

    @Schema(description = "Filial kutish chegaralari")
    public record BranchSla(long branchId, String branch, int warnHours, int alertHours, @Schema(description = "Standartdan farqlimi") boolean custom) {}

    /** Turib qolgan buyurtmalar hisoboti: sabab boʻyicha guruh. */
    public record StuckGroup(@Schema(nullable = true, description = "null — sababsiz (navbatda/jarayonda)") StopReason reason, int count,
            @Schema(description = "Oʻrtacha kutish, kun (1 xona)") String avgDays, @Schema(description = "Eng uzoq, soat") long maxHours) {}

    public record StuckOrder(long id, String number, long branchId, String branch, String customer, OrderStatus status, Instant waitingSince,
            long waitingHours, Level level, boolean urgent, @Schema(nullable = true) StopReason reason, @Schema(nullable = true) String note) {}

    public record StuckReport(List<StuckGroup> groups, List<StuckOrder> orders, int total) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Notifications notifications;
    private final SystemErrors system;
    private final Clock clock;

    private final Tenants tenants;

    OrderQueue(Tenants tenants, JdbcClient jdbc, AuditLog audit, Notifications notifications, SystemErrors system, Clock clock) {
        this.tenants = tenants;
        this.jdbc = jdbc;
        this.audit = audit;
        this.notifications = notifications;
        this.system = system;
        this.clock = clock;
    }

    // ---------- Hisob (sof) ----------

    /** Kutish darajasi: {@code waited < warn} — NORMAL, {@code < alert} — WARN, aks holda ALERT. */
    static Level level(Duration waited, Sla sla) {
        long minutes = waited.toMinutes();
        if (minutes >= sla.alertHours() * 60L) {
            return Level.ALERT;
        }
        return minutes >= sla.warnHours() * 60L ? Level.WARN : Level.NORMAL;
    }

    /** Samarali toʻxtatish sababi: qoʻlda belgilangani ustun; tasdiqdagi buyurtma — qarz/limit yoki oddiy tasdiq. */
    static StopReason stopReason(OrderStatus status, String hold, boolean approvalDebt) {
        if (hold != null) {
            return StopReason.valueOf(hold);
        }
        if (status == OrderStatus.PENDING_APPROVAL) {
            return approvalDebt ? StopReason.DEBT_LIMIT : StopReason.APPROVAL;
        }
        return null;
    }

    // ---------- Chegaralar ----------

    Map<Long, Sla> slas() {
        Map<Long, Sla> out = new HashMap<>();
        jdbc.sql("SELECT branch_id, warn_hours, alert_hours FROM branch_queue_sla")
                .query(rs -> {
                    out.put(rs.getLong("branch_id"), new Sla(rs.getInt("warn_hours"), rs.getInt("alert_hours")));
                });
        return out;
    }

    @Transactional(readOnly = true)
    public List<BranchSla> branchSlas(Actor actor) {
        Map<Long, Sla> slas = slas();
        return jdbc.sql("SELECT id, name FROM branch WHERE active ORDER BY id")
                .query((rs, n) -> {
                    long id = rs.getLong("id");
                    if (!actor.canAccessBranch(id)) {
                        return null;
                    }
                    Sla s = slas.getOrDefault(id, Sla.DEFAULT);
                    return new BranchSla(id, rs.getString("name"), s.warnHours(), s.alertHours(), slas.containsKey(id));
                })
                .list()
                .stream()
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    @Transactional
    public BranchSla saveSla(Actor actor, long branchId, int warnHours, int alertHours) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
        if (warnHours < 1 || alertHours > 720 || alertHours <= warnHours) {
            throw YuzplusException.badRequest("queue.slaInvalid");
        }
        Sla before = slas().getOrDefault(branchId, Sla.DEFAULT);
        jdbc.sql("""
                INSERT INTO branch_queue_sla (branch_id, warn_hours, alert_hours, updated_by) VALUES (:b, :w, :a, :by)
                ON CONFLICT (branch_id) DO UPDATE SET warn_hours = :w, alert_hours = :a, updated_by = :by, updated_at = now()""")
                .param("b", branchId)
                .param("w", warnHours)
                .param("a", alertHours)
                .param("by", actor.employeeId())
                .update();
        audit.record(AuditEntry.of("branch.queueSla", "branch", branchId)
                .change(Map.of("warn", before.warnHours(), "alert", before.alertHours()), Map.of("warn", warnHours, "alert", alertHours)));
        return branchSlas(actor).stream().filter(b -> b.branchId() == branchId).findFirst().orElseThrow();
    }

    // ---------- Holat (roʻyxat, karta, yigʻuvchi) ----------

    /** Berilgan buyurtmalarning navbat holati; yoʻlga chiqqan / yakunlangan / qoralama — xaritada yoʻq. */
    @Transactional(readOnly = true)
    public Map<Long, QueueInfo> infos(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, Sla> slas = slas();
        Instant now = clock.instant();
        Map<Long, QueueInfo> out = new HashMap<>();
        jdbc.sql("""
                SELECT o.id, o.branch_id, o.status, coalesce(o.submitted_at, o.created_at) AS since, o.urgent, o.urgent_reason, o.hold_reason,
                       o.hold_note, o.approval_debt, o.assigned_picker_id, ap.full_name AS assigned_picker, o.assigned_reason
                FROM sales_order o LEFT JOIN employee ap ON ap.id = o.assigned_picker_id
                WHERE o.id IN (:ids) AND o.status IN (:waiting)""")
                .param("ids", ids)
                .param("waiting", WAITING)
                .query(rs -> {
                    Sla sla = slas.getOrDefault(rs.getLong("branch_id"), Sla.DEFAULT);
                    Instant since = rs.getTimestamp("since").toInstant();
                    Duration waited = Duration.between(since, now);
                    if (waited.isNegative()) {
                        waited = Duration.ZERO;
                    }
                    OrderStatus status = OrderStatus.valueOf(rs.getString("status"));
                    out.put(rs.getLong("id"), new QueueInfo(since, waited.toMinutes(), level(waited, sla), rs.getBoolean("urgent"),
                            rs.getString("urgent_reason"), stopReason(status, rs.getString("hold_reason"), rs.getBoolean("approval_debt")),
                            rs.getString("hold_note"), (Long) rs.getObject("assigned_picker_id"), rs.getString("assigned_picker"),
                            rs.getString("assigned_reason"), sla.warnHours(), sla.alertHours()));
                });
        return out;
    }

    public Optional<QueueInfo> info(long id) {
        return Optional.ofNullable(infos(List.of(id)).get(id));
    }

    // ---------- Qatʼiy navbat ----------

    /**
     * Yigʻuvchi uchun navbat boshi (qulfsiz koʻrish): avval unga navbatsiz berilgani, keyin shoshilinch, keyin eng eski
     * ({@code queued_at}); toʻxtatilgan va boshqa yigʻuvchiga berilgani — oʻtkazib yuboriladi. {@code lock} — parallel
     * «Keyingisi»da ikki yigʻuvchi bir buyurtmani olmasin ({@code FOR UPDATE SKIP LOCKED}).
     */
    Optional<Long> head(Actor actor, boolean lock) {
        if (!actor.allBranches() && actor.branchId() == null) {
            return Optional.empty();
        }
        return jdbc.sql("""
                SELECT o.id FROM sales_order o
                WHERE o.status = 'QUEUED' AND o.pick_minutes IS NOT NULL AND o.hold_reason IS NULL
                  AND (o.assigned_picker_id IS NULL OR o.assigned_picker_id = :me)
                  AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                ORDER BY (o.assigned_picker_id IS NOT NULL) DESC, o.urgent DESC, o.queued_at, o.id
                LIMIT 1""" + (lock ? " FOR UPDATE OF o SKIP LOCKED" : ""))
                .param("me", actor.employeeId())
                .param("b", actor.allBranches() ? null : actor.branchId())
                .query(Long.class)
                .optional();
    }

    /** Navbatda (vaqt berilgan, toʻxtatilmagan) buyurtmalar soni — yigʻuvchi panelida «Navbatda: N ta». */
    @Transactional(readOnly = true)
    public int waitingCount(Actor actor) {
        if (!actor.allBranches() && actor.branchId() == null) {
            return 0;
        }
        return jdbc.sql("""
                SELECT count(*) FROM sales_order o
                WHERE o.status = 'QUEUED' AND o.pick_minutes IS NOT NULL AND o.hold_reason IS NULL
                  AND (o.assigned_picker_id IS NULL OR o.assigned_picker_id = :me)
                  AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)""")
                .param("me", actor.employeeId())
                .param("b", actor.allBranches() ? null : actor.branchId())
                .query(Integer.class)
                .single();
    }

    /**
     * Yigʻuvchi oʻzi tanlab boshlashi mumkinmi: faqat unga navbatsiz berilgan buyurtma yoki navbat boshi. Toʻxtatilgan
     * yoki boshqa yigʻuvchiga berilgan — yoʻq.
     */
    void checkMayStart(Actor actor, long id) {
        record R(String hold, Long assigned) {}
        R r = jdbc.sql("SELECT hold_reason, assigned_picker_id FROM sales_order WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new R(rs.getString("hold_reason"), (Long) rs.getObject("assigned_picker_id")))
                .single();
        if (r.hold() != null) {
            throw YuzplusException.conflict("queue.onHold");
        }
        if (r.assigned() != null) {
            if (r.assigned() != actor.employeeId()) {
                throw YuzplusException.conflict("queue.assignedOther");
            }
            return;
        }
        if (head(actor, false).filter(h -> h == id).isEmpty()) {
            throw YuzplusException.conflict("queue.notNext");
        }
    }

    // ---------- Shoshilinch / navbatsiz / toʻxtatish ----------

    private record Head(long id, String number, long branchId, OrderStatus status, Integer pickMinutes, boolean urgent, String hold,
            Long assigned) {}

    private Head lock(Actor actor, long id) {
        return jdbc.sql("""
                SELECT id, number, branch_id, status, pick_minutes, urgent, hold_reason, assigned_picker_id FROM sales_order WHERE id = :id
                FOR UPDATE""")
                .param("id", id)
                .query((rs, n) -> new Head(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"),
                        OrderStatus.valueOf(rs.getString("status")), Rows.intOrNull(rs, "pick_minutes"), rs.getBoolean("urgent"),
                        rs.getString("hold_reason"), (Long) rs.getObject("assigned_picker_id")))
                .optional()
                .filter(h -> actor.canAccessBranch(h.branchId()))
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private static String reason(String text) {
        String r = text == null ? "" : text.strip();
        if (r.isEmpty()) {
            throw YuzplusException.badRequest("queue.reasonRequired");
        }
        return r.length() > 300 ? r.substring(0, 300) : r;
    }

    /** «Shoshilinch» belgisi (Filial rahbari / Direktor): navbat boshiga oʻtadi; olib tashlash ham sabab bilan. */
    @Transactional
    public void urgent(Actor actor, long id, boolean urgent, String why) {
        Head h = lock(actor, id);
        if (!HOLDABLE.contains(h.status())) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        String r = reason(why);
        if (h.urgent() == urgent) {
            return;
        }
        jdbc.sql("""
                UPDATE sales_order SET urgent = :u, urgent_by = :by, urgent_at = now(), urgent_reason = :r, updated_at = now(), version = version + 1
                WHERE id = :id""")
                .param("u", urgent)
                .param("by", urgent ? actor.employeeId() : null)
                .param("r", urgent ? r : null)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of(urgent ? "order.urgent" : "order.urgentOff", "sales_order", id).withReason(r));
    }

    /**
     * «Navbatsiz berish» (Ombor mudiri): navbatdagi (vaqt berilgan, toʻxtatilmagan) buyurtma tanlangan yigʻuvchiga — uning
     * «Keyingisi»da birinchi chiqadi. Yigʻuvchi faol, shu filialda va yigʻish ruxsati bilan boʻlishi shart.
     */
    @Transactional
    public void assignPicker(Actor actor, long id, long pickerId, String why) {
        Head h = lock(actor, id);
        if (h.status() != OrderStatus.QUEUED) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        if (h.pickMinutes() == null) {
            throw YuzplusException.conflict("order.noTime");
        }
        if (h.hold() != null) {
            throw YuzplusException.conflict("queue.onHold");
        }
        String r = reason(why);
        boolean picker = jdbc.sql(BranchStaff.sql("""
                SELECT EXISTS (SELECT 1 FROM employee e JOIN role_permission rp ON rp.role_id = e.role_id AND rp.permission_key = 'picking.do'
                               JOIN role r ON r.id = e.role_id
                               WHERE e.id = :p AND e.status = 'ACTIVE' AND (e.branch_id = :b OR {ALL_BRANCHES}))"""))
                .param("p", pickerId)
                .param("b", h.branchId())
                .query(Boolean.class)
                .single();
        if (!picker) {
            throw YuzplusException.badRequest("queue.notPicker");
        }
        jdbc.sql("""
                UPDATE sales_order SET assigned_picker_id = :p, assigned_by = :by, assigned_at = now(), assigned_reason = :r, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("p", pickerId)
                .param("by", actor.employeeId())
                .param("r", r)
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.outOfQueue", "sales_order", id)
                .change(h.assigned() == null ? null : Map.of("picker", h.assigned()), Map.of("picker", pickerId))
                .withReason(r));
        notifications.notifyEmployees(List.of(pickerId), notifications.message("ORDER_ASSIGNED", "queue.assigned", "/picking",
                "order-assigned-" + id + "-" + pickerId + "-" + clock.millis(), h.number()));
    }

    /** Navbatsiz berishni bekor qilish (Ombor mudiri) — buyurtma umumiy navbatga qaytadi. */
    @Transactional
    public void unassignPicker(Actor actor, long id) {
        Head h = lock(actor, id);
        if (h.assigned() == null) {
            return;
        }
        if (h.status() != OrderStatus.QUEUED) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        jdbc.sql("""
                UPDATE sales_order SET assigned_picker_id = NULL, assigned_by = NULL, assigned_at = NULL, assigned_reason = NULL, updated_at = now(),
                       version = version + 1 WHERE id = :id""")
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.outOfQueueOff", "sales_order", id).change(Map.of("picker", h.assigned()), null));
    }

    /**
     * Toʻxtatish (sabab majburiy): Ombor mudiri / Yigʻuvchi — «Tovar yoʻq / yetmayapti», Operator — «Mijoz soʻradi», hammasi —
     * «Boshqa» (izoh majburiy). Toʻxtatilgan buyurtma navbatda joyini saqlaydi, lekin yigʻuvchiga berilmaydi.
     */
    @Transactional
    public void hold(Actor actor, long id, HoldReason reason, String note, boolean warehouse, boolean sales, boolean manage) {
        Head h = lock(actor, id);
        if (!HOLDABLE.contains(h.status())) {
            throw YuzplusException.conflict("order.badStatus", h.status().name());
        }
        boolean allowed = manage || switch (reason) {
            case NO_STOCK -> warehouse;
            case CUSTOMER_ASKED -> sales;
            case OTHER -> warehouse || sales;
        };
        if (!allowed) {
            throw YuzplusException.forbidden("queue.reasonNotAllowed");
        }
        String n = note == null || note.isBlank() ? null : note.strip();
        if (reason == HoldReason.OTHER && n == null) {
            throw YuzplusException.badRequest("queue.noteRequired");
        }
        if (n != null && n.length() > 300) {
            n = n.substring(0, 300);
        }
        jdbc.sql("""
                UPDATE sales_order SET hold_reason = :r, hold_note = :n, hold_by = :by, hold_at = now(), updated_at = now(), version = version + 1
                WHERE id = :id""")
                .param("r", reason.name())
                .param("n", n)
                .param("by", actor.employeeId())
                .param("id", id)
                .update();
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("reason", reason.name());
        if (n != null) {
            after.put("note", n);
        }
        audit.record(AuditEntry.of("order.hold", "sales_order", id).change(h.hold() == null ? null : Map.of("reason", h.hold()), after));
    }

    /** Toʻxtatishni olib tashlash — buyurtma navbatdagi joyiga qaytadi. */
    @Transactional
    public void release(Actor actor, long id) {
        Head h = lock(actor, id);
        if (h.hold() == null) {
            return;
        }
        jdbc.sql("""
                UPDATE sales_order SET hold_reason = NULL, hold_note = NULL, hold_by = NULL, hold_at = NULL, updated_at = now(), version = version + 1
                WHERE id = :id""")
                .param("id", id)
                .update();
        audit.record(AuditEntry.of("order.holdOff", "sales_order", id).change(Map.of("reason", h.hold()), null));
    }

    // ---------- Eskalatsiya ----------

    private record Late(long id, String number, long branchId, String branch, Instant since) {}

    @Scheduled(cron = "0 10 * * * *", zone = "Asia/Tashkent")
    void hourly() {
        tenants.forEachActive("OrderQueue.hourly", () -> escalate(clock.instant()));
    }

    /**
     * Qizil chegaradan oshgan buyurtmalar (bir marta): Direktor, Bosh administrator va shu filial rahbariga bildirishnoma, tizim
     * Telegram chatiga qisqa xulosa (raqam, filial, soat — mijoz nomisiz). Qaytaradi: eskalatsiya qilingan buyurtmalar soni.
     */
    @Transactional
    public int escalate(Instant now) {
        List<Late> late = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, b.name AS branch, coalesce(o.submitted_at, o.created_at) AS since
                FROM sales_order o JOIN branch b ON b.id = o.branch_id LEFT JOIN branch_queue_sla q ON q.branch_id = o.branch_id
                WHERE o.status IN (:waiting) AND o.queue_escalated_at IS NULL
                  AND coalesce(o.submitted_at, o.created_at) <= CAST(:now AS TIMESTAMPTZ) - make_interval(hours => coalesce(q.alert_hours, :def))
                ORDER BY since, o.id
                LIMIT 500""")
                .param("waiting", WAITING)
                .param("now", Timestamp.from(now))
                .param("def", DEFAULT_ALERT_HOURS)
                .query((rs, n) -> new Late(rs.getLong("id"), rs.getString("number"), rs.getLong("branch_id"), rs.getString("branch"),
                        rs.getTimestamp("since").toInstant()))
                .list();
        if (late.isEmpty()) {
            return 0;
        }
        Map<Long, List<Late>> byBranch = new LinkedHashMap<>();
        for (Late l : late) {
            byBranch.computeIfAbsent(l.branchId(), k -> new ArrayList<>()).add(l);
        }
        for (Map.Entry<Long, List<Late>> e : byBranch.entrySet()) {
            Set<Long> to = new LinkedHashSet<>(jdbc.sql("""
                    SELECT e.id FROM employee e JOIN role r ON r.id = e.role_id
                    WHERE e.status = 'ACTIVE' AND (r.code IN ('DIRECTOR', 'ADMIN') OR (r.code = 'BRANCH_MANAGER' AND e.branch_id = :b))""")
                    .param("b", e.getKey())
                    .query(Long.class)
                    .list());
            for (Late l : e.getValue()) {
                long hours = Duration.between(l.since(), now).toHours();
                notifications.notifyEmployees(to, notifications.message("ORDER_STUCK", "queue.stuck", "/orders/" + l.id(),
                        "order-stuck-" + l.id(), l.number(), hours, l.branch()));
            }
        }
        jdbc.sql("UPDATE sales_order SET queue_escalated_at = :now WHERE id IN (:ids)")
                .param("now", Timestamp.from(now))
                .param("ids", late.stream().map(Late::id).toList())
                .update();
        StringBuilder text = new StringBuilder("⏰ 100+: ").append(late.size()).append(" ta buyurtma chegaradan uzoq kutmoqda:");
        late.stream().limit(15).forEach(l -> text.append("\n• ").append(l.number()).append(" — ").append(l.branch()).append(", ")
                .append(Duration.between(l.since(), now).toHours()).append(" soat"));
        if (late.size() > 15) {
            text.append("\n… va yana ").append(late.size() - 15).append(" ta");
        }
        text.append("\nBatafsil: Hisobotlar → Turib qolgan buyurtmalar.");
        system.telegram(text.toString());
        return late.size();
    }

    // ---------- Hisobot ----------

    /**
     * «Turib qolgan buyurtmalar»: sariq chegaradan uzoq kutayotgan (yoʻlga chiqmagan) buyurtmalar — sabab × soni × oʻrtacha kun
     * va roʻyxat (eng uzoq kutgani birinchi, 500 tagacha).
     */
    @Transactional(readOnly = true)
    public StuckReport stuck(Actor actor) {
        Map<Long, Sla> slas = slas();
        Instant now = clock.instant();
        List<StuckOrder> all = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, b.name AS branch, c.name AS customer, o.status, coalesce(o.submitted_at, o.created_at) AS since,
                       o.urgent, o.hold_reason, o.hold_note, o.approval_debt
                FROM sales_order o JOIN branch b ON b.id = o.branch_id JOIN counterparty c ON c.id = o.customer_id
                LEFT JOIN branch_queue_sla q ON q.branch_id = o.branch_id
                WHERE o.status IN (:waiting) AND (CAST(:b AS BIGINT) IS NULL OR o.branch_id = :b)
                  AND coalesce(o.submitted_at, o.created_at) <= now() - make_interval(hours => coalesce(q.warn_hours, :def))
                ORDER BY since, o.id
                LIMIT 2000""")
                .param("waiting", WAITING)
                .param("b", actor.allBranches() ? null : actor.branchId() == null ? -1L : actor.branchId())
                .param("def", DEFAULT_WARN_HOURS)
                .query((rs, n) -> {
                    long branchId = rs.getLong("branch_id");
                    Instant since = rs.getTimestamp("since").toInstant();
                    Duration waited = Duration.between(since, now);
                    OrderStatus status = OrderStatus.valueOf(rs.getString("status"));
                    return new StuckOrder(rs.getLong("id"), rs.getString("number"), branchId, rs.getString("branch"), rs.getString("customer"),
                            status, since, Math.max(0, waited.toHours()), level(waited, slas.getOrDefault(branchId, Sla.DEFAULT)),
                            rs.getBoolean("urgent"), stopReason(status, rs.getString("hold_reason"), rs.getBoolean("approval_debt")),
                            rs.getString("hold_note"));
                })
                .list()
                .stream()
                .filter(o -> o.level() != Level.NORMAL)
                .toList();
        return new StuckReport(groups(all), all.stream().limit(500).toList(), all.size());
    }

    /** Sabab boʻyicha guruhlash: soni, oʻrtacha kutish (kun, 1 xona, HALF_UP), eng uzoq (soat); koʻpi birinchi. */
    static List<StuckGroup> groups(List<StuckOrder> orders) {
        Map<StopReason, List<StuckOrder>> by = new LinkedHashMap<>();
        List<StuckOrder> none = new ArrayList<>();
        for (StuckOrder o : orders) {
            if (o.reason() == null) {
                none.add(o);
            } else {
                by.computeIfAbsent(o.reason(), k -> new ArrayList<>()).add(o);
            }
        }
        List<StuckGroup> out = new ArrayList<>();
        by.forEach((r, list) -> out.add(group(r, list)));
        if (!none.isEmpty()) {
            out.add(group(null, none));
        }
        out.sort((a, b) -> Integer.compare(b.count(), a.count()));
        return out;
    }

    private static StuckGroup group(StopReason reason, List<StuckOrder> list) {
        long sumHours = list.stream().mapToLong(StuckOrder::waitingHours).sum();
        java.math.BigDecimal avg = java.math.BigDecimal.valueOf(sumHours)
                .divide(java.math.BigDecimal.valueOf(24L * list.size()), 1, java.math.RoundingMode.HALF_UP);
        long max = list.stream().mapToLong(StuckOrder::waitingHours).max().orElse(0);
        return new StuckGroup(reason, list.size(), avg.toPlainString(), max);
    }
}
