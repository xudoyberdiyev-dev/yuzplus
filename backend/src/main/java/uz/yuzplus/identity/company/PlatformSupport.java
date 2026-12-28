package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.identity.company.SupportRules.Priority;
import uz.yuzplus.identity.company.SupportRules.Sla;
import uz.yuzplus.identity.company.SupportRules.Status;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA5-1: murojaatlar (tiketlar) — platforma tomoni va kompaniya tomoni uchun umumiy servis (docs/v2/SA5-reja.md).
 *
 * <p>Jadvallar — {@code platform.support_ticket}, {@code platform.support_message} (P18; xabarlar faqat qoʻshiladi). Har oʻzgarish —
 * bitta platforma tranzaksiyasi (murojaat + xabar/tizim hodisasi + audit + xabar navbati). Murojaat holati oʻzgarishi — {@code version}
 * bilan (eski versiya — 409 {@code support.stale}). Kompaniya tomoni har soʻrovda {@code company_id} bilan filtrlanadi: boshqa kompaniya
 * murojaati — 404 (mavjudligi ham bilinmaydi); kompaniya ichida oddiy xodim faqat oʻzi yozganlarini koʻradi (Direktor va Bosh administrator —
 * hammasini; egasi qarori 27.12.2026), boshqasi ham 404. Ichki eslatma (NOTE) va ichki tizim hodisalari kompaniyaga berilmaydi.
 */
@Component
class PlatformSupport {

    private static final Logger log = LoggerFactory.getLogger(PlatformSupport.class);
    private static final DateTimeFormatter DUE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(SupportRules.ZONE);
    /** Roʻyxatda hal qilingan/yopilganlar — oxirgi shuncha kun (dizayn «Oxirgi 7 kunda hal qilingan»). */
    static final int RECENT_DAYS = 7;
    static final int LIST_LIMIT = 500;

    enum Channel {
        ERP,
        PHONE,
        EMAIL,
        TELEGRAM,
        OTHER
    }

    enum Segment {
        MINE,
        UNASSIGNED,
        ALL
    }

    enum MessageKind {
        CUSTOMER,
        STAFF,
        NOTE,
        SYSTEM
    }

    /** Kompaniyaga koʻrinadigan tizim hodisalari (qolganlari — masʼul, ustuvorlik, SLA — faqat platformada). */
    static final List<String> PUBLIC_EVENTS = List.of("CREATED", "STATUS", "REOPENED", "WAITING_REMINDED", "AUTO_RESOLVED");

    record SupportTicketRow(long id, long companyId, String companyName, String subject, Priority priority, Status status, Channel channel,
            @Schema(nullable = true) Long assigneeId, @Schema(nullable = true) String assigneeName, String requesterName,
            Instant createdAt, Instant lastMessageAt, Instant firstResponseDueAt, @Schema(nullable = true) Instant firstResponseAt,
            @Schema(description = "OK, SOON (30 daqiqadan kam), OVERDUE, MET (muddatida javob), LATE (kech javob), NONE (javobsiz yopilgan)") Sla sla,
            @Schema(description = "Javob berilmagan ochiq murojaat: muddatgacha daqiqa (manfiy — oʻtib ketgan); boshqa holatda 0") long slaMinutes) {}

    record SupportCounts(@Schema(description = "Menga biriktirilgan ochiq") long mine,
            @Schema(description = "Masʼulsiz ochiq") long unassigned, @Schema(description = "Barcha ochiq") long all) {}

    record SupportTicketList(List<SupportTicketRow> tickets, SupportCounts counts) {}

    record SupportMessage(long id, MessageKind kind, @Schema(nullable = true) String body,
            @Schema(nullable = true, description = "Tizim hodisasi: CREATED, ASSIGNED, UNASSIGNED, STATUS, REOPENED, PRIORITY, SLA_BREACHED, "
                    + "WAITING_REMINDED, AUTO_RESOLVED") String event,
            @Schema(description = "Hodisa qiymatlari (masalan from/to, name)") Map<String, String> params,
            @Schema(nullable = true) String authorName, Instant createdAt) {}

    record SupportTicketDetail(SupportTicketRow ticket, @Schema(nullable = true) String requesterContact, long version,
            @Schema(description = "Kompaniya holati (ACTIVE, TRIAL, SUSPENDED …)") String companyStatus, List<SupportMessage> messages) {}

    record SupportStaff(long accountId, String name, String role) {}

    /** Kompaniya tomoni: oʻz murojaatlari roʻyxati. */
    record CompanyTicketRow(long id, String subject, Status status, Instant createdAt, Instant lastMessageAt) {}

    record CompanyTicketDetail(long id, String subject, Status status, Instant createdAt, List<SupportMessage> messages) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformAdmins admins;
    private final ApplicationEventPublisher events;
    private final boolean sweepEnabled;

    PlatformSupport(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, ApplicationEventPublisher events,
            @Value("${yuzplus.platform.support.sweep:true}") boolean sweepEnabled) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.admins = admins;
        this.events = events;
        this.sweepEnabled = sweepEnabled;
    }

    // ===== platforma tomoni =====

    SupportTicketList list(Segment segment, Status status, Priority priority, Channel channel, String q, long me, Instant now) {
        String query = q == null || q.isBlank() ? null : q.strip();
        Long idQuery = query != null && query.replace("#", "").matches("\\d{1,15}") ? Long.valueOf(query.replace("#", "")) : null;
        return TenantContext.callPlatform(() -> {
            List<SupportTicketRow> rows = jdbc.sql(SELECT_ROW + """
                            WHERE (t.status IN ('NEW', 'IN_PROGRESS', 'WAITING') OR t.updated_at > now() - make_interval(days => :recent))
                              AND (CAST(:seg AS text) = 'ALL' OR (CAST(:seg AS text) = 'MINE' AND t.assignee_account_id = :me)
                                   OR (CAST(:seg AS text) = 'UNASSIGNED' AND t.assignee_account_id IS NULL))
                              AND (CAST(:st AS text) IS NULL OR t.status = CAST(:st AS text))
                              AND (CAST(:pr AS text) IS NULL OR t.priority = CAST(:pr AS text))
                              AND (CAST(:ch AS text) IS NULL OR t.channel = CAST(:ch AS text))
                              AND (CAST(:q AS text) IS NULL OR t.id = :qid OR c.name ILIKE :like OR t.subject ILIKE :like)
                            ORDER BY (t.status IN ('NEW', 'IN_PROGRESS', 'WAITING')) DESC,
                                     CASE WHEN t.first_response_at IS NULL AND t.status IN ('NEW', 'IN_PROGRESS', 'WAITING')
                                          THEN t.first_response_due_at END NULLS LAST,
                                     t.last_message_at DESC
                            LIMIT :lim""")
                    .param("recent", RECENT_DAYS).param("seg", segment.name()).param("me", me)
                    .param("st", status == null ? null : status.name()).param("pr", priority == null ? null : priority.name())
                    .param("ch", channel == null ? null : channel.name()).param("q", query).param("qid", idQuery == null ? -1L : idQuery)
                    .param("like", query == null ? null : "%" + like(query) + "%").param("lim", LIST_LIMIT)
                    .query((rs, n) -> row(rs, now)).list();
            SupportCounts counts = jdbc.sql("""
                            SELECT count(*) FILTER (WHERE assignee_account_id = :me), count(*) FILTER (WHERE assignee_account_id IS NULL), count(*)
                            FROM platform.support_ticket WHERE status IN ('NEW', 'IN_PROGRESS', 'WAITING')""")
                    .param("me", me).query((rs, n) -> new SupportCounts(rs.getLong(1), rs.getLong(2), rs.getLong(3))).single();
            return new SupportTicketList(rows, counts);
        });
    }

    SupportTicketDetail detail(long id, Instant now) {
        return TenantContext.callPlatform(() -> {
            record Extra(String contact, long version, String companyStatus) {}
            SupportTicketRow row = jdbc.sql(SELECT_ROW + " WHERE t.id = :id").param("id", id).query((rs, n) -> row(rs, now)).optional()
                    .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            Extra x = jdbc.sql("""
                            SELECT t.requester_contact, t.version, c.status FROM platform.support_ticket t
                            JOIN platform.company c ON c.id = t.company_id WHERE t.id = :id""")
                    .param("id", id).query((rs, n) -> new Extra(rs.getString(1), rs.getLong(2), rs.getString(3))).single();
            return new SupportTicketDetail(row, x.contact(), x.version(), x.companyStatus(), messages(id, false));
        });
    }

    List<SupportStaff> staff() {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT p.account_id, coalesce(p.full_name, a.login), p.role FROM platform.platform_admin p
                        JOIN platform.account a ON a.id = p.account_id
                        WHERE p.status = 'ACTIVE' AND a.status = 'ACTIVE' ORDER BY coalesce(p.full_name, a.login)""")
                .query((rs, n) -> new SupportStaff(rs.getLong(1), rs.getString(2), rs.getString(3))).list());
    }

    long create(long companyId, Channel channel, String requesterName, String contact, String subject, String body, Priority priority,
            Long assignee, long actor, String ip) {
        if (channel == Channel.ERP) {
            throw YuzplusException.badRequest("support.channel");
        }
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            jdbc.sql("SELECT id FROM platform.company WHERE id = :c AND NOT technical").param("c", companyId).query(Long.class).optional()
                    .orElseThrow(() -> YuzplusException.badRequest("support.company"));
            if (assignee != null) {
                requireStaff(assignee);
            }
            Instant now = dbNow();
            long id = jdbc.sql("""
                            INSERT INTO platform.support_ticket (company_id, channel, subject, priority, requester_name, requester_contact,
                                                                 assignee_account_id, first_response_due_at, created_by, created_at, updated_at,
                                                                 last_message_at)
                            VALUES (:c, :ch, :s, :p, :rn, :rc, :as, :due, :by, :now, :now, :now) RETURNING id""")
                    .param("c", companyId).param("ch", channel.name()).param("s", subject.strip()).param("p", priority.name())
                    .param("rn", requesterName.strip()).param("rc", blankToNull(contact)).param("as", assignee)
                    .param("due", Timestamp.from(SupportRules.firstResponseDue(now, priority))).param("by", actor)
                    .param("now", Timestamp.from(now)).query(Long.class).single();
            system(id, "CREATED", Map.of("channel", channel.name()), actor);
            insertMessage(id, MessageKind.CUSTOMER, body.strip(), null, requesterName.strip());
            if (assignee != null) {
                system(id, "ASSIGNED", Map.of("name", staffName(assignee)), actor);
            }
            admins.audit(actor, "platform.supportCreate", companyId, Map.of("ticket", id, "channel", channel.name(), "priority", priority.name()), ip);
            return id;
        }));
    }

    /** Javob (mijozga) yoki ichki eslatma. Javobdan keyingi holat: berilmasa — yangi murojaat «Jarayonda»ga, boshqasi oʻzgarmaydi. */
    long reply(long id, boolean note, String body, Status next, long actor, String ip) {
        if (next != null && (next == Status.NEW || next == Status.CLOSED || note)) {
            throw YuzplusException.badRequest("support.transition");
        }
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            Locked t = lock(id);
            if (t.status() == Status.CLOSED) {
                throw YuzplusException.conflict("support.closed");
            }
            String clean = body.strip();
            long msg = insertStaffMessage(id, note ? MessageKind.NOTE : MessageKind.STAFF, clean, actor);
            if (note) {
                jdbc.sql("UPDATE platform.support_ticket SET updated_at = now() WHERE id = :id").param("id", id).update();
                admins.audit(actor, "platform.supportNote", t.companyId(), Map.of("ticket", id, "message", msg), ip);
                return msg;
            }
            Status to = next != null ? next : (t.status() == Status.NEW ? Status.IN_PROGRESS : t.status());
            if (to != t.status() && !SupportRules.allowed(t.status(), to)) {
                throw YuzplusException.conflict("support.transition");
            }
            jdbc.sql("""
                            UPDATE platform.support_ticket SET first_response_at = coalesce(first_response_at, now()), last_message_at = now(),
                                   updated_at = now(), version = version + 1 WHERE id = :id""").param("id", id).update();
            if (to != t.status()) {
                moveStatus(id, t.status(), to, actor);
            }
            admins.audit(actor, "platform.supportReply", t.companyId(), Map.of("ticket", id, "status", to.name()), ip);
            notifyRequester(t, MessageTemplate.SUPPORT_REPLY, "SUPPORT_REPLY:" + msg, Map.of("javob", telegramSnippet(clean)));
            return msg;
        }));
    }

    void setStatus(long id, Status to, long version, long actor, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked t = lockVersion(id, version);
            if (!SupportRules.allowed(t.status(), to)) {
                throw YuzplusException.conflict("support.transition");
            }
            bump(id);
            moveStatus(id, t.status(), to, actor);
            admins.audit(actor, "platform.supportStatus", t.companyId(), Map.of("ticket", id, "from", t.status().name(), "to", to.name()), ip);
        }));
    }

    void assign(long id, Long assignee, long version, long actor, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked t = lockVersion(id, version);
            if (!t.status().open()) {
                throw YuzplusException.conflict("support.closed");
            }
            if (assignee != null) {
                requireStaff(assignee);
            }
            jdbc.sql("UPDATE platform.support_ticket SET assignee_account_id = :a, updated_at = now(), version = version + 1 WHERE id = :id")
                    .param("a", assignee).param("id", id).update();
            if (assignee == null) {
                system(id, "UNASSIGNED", Map.of(), actor);
            } else {
                system(id, "ASSIGNED", Map.of("name", staffName(assignee)), actor);
            }
            admins.audit(actor, "platform.supportAssign", t.companyId(),
                    Map.of("ticket", id, "assignee", assignee == null ? "" : String.valueOf(assignee)), ip);
        }));
    }

    /** Ustuvorlik: javob hali berilmagan boʻlsa — birinchi javob muddati yaratilgan vaqtdan qayta hisoblanadi. */
    void setPriority(long id, Priority priority, long version, long actor, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked t = lockVersion(id, version);
            if (!t.status().open()) {
                throw YuzplusException.conflict("support.closed");
            }
            if (t.priority() == priority) {
                return;
            }
            jdbc.sql("""
                            UPDATE platform.support_ticket SET priority = :p, updated_at = now(), version = version + 1,
                                   first_response_due_at = CASE WHEN first_response_at IS NULL THEN :due ELSE first_response_due_at END,
                                   sla_alerted_at = CASE WHEN first_response_at IS NULL THEN NULL ELSE sla_alerted_at END
                            WHERE id = :id""")
                    .param("p", priority.name()).param("due", Timestamp.from(SupportRules.firstResponseDue(t.createdAt(), priority)))
                    .param("id", id).update();
            system(id, "PRIORITY", Map.of("from", t.priority().name(), "to", priority.name()), actor);
            admins.audit(actor, "platform.supportPriority", t.companyId(), Map.of("ticket", id, "to", priority.name()), ip);
        }));
    }

    // ===== kompaniya tomoni (har soʻrovda kompaniya filtri) =====

    /** Murojaatchi doirasi: {@code requester == null} — kompaniyaning barcha murojaatlari, aks holda faqat shu xodim yozganlari. */
    private static final String REQUESTER = " AND (CAST(:r AS bigint) IS NULL OR requester_employee_id = CAST(:r AS bigint))";

    List<CompanyTicketRow> companyList(long companyId, Long requester) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id, subject, status, created_at, last_message_at FROM platform.support_ticket
                        WHERE company_id = :c""" + REQUESTER
                        + " ORDER BY (status IN ('NEW', 'IN_PROGRESS', 'WAITING')) DESC, last_message_at DESC LIMIT :lim")
                .param("c", companyId).param("r", requester).param("lim", LIST_LIMIT)
                .query((rs, n) -> new CompanyTicketRow(rs.getLong(1), rs.getString(2), Status.valueOf(rs.getString(3)), instant(rs, 4),
                        instant(rs, 5)))
                .list());
    }

    CompanyTicketDetail companyDetail(long companyId, long id, Long requester) {
        return TenantContext.callPlatform(() -> {
            CompanyTicketRow r = jdbc.sql("""
                            SELECT id, subject, status, created_at, last_message_at FROM platform.support_ticket WHERE id = :id AND company_id = :c"""
                            + REQUESTER)
                    .param("id", id).param("c", companyId).param("r", requester)
                    .query((rs, n) -> new CompanyTicketRow(rs.getLong(1), rs.getString(2), Status.valueOf(rs.getString(3)), instant(rs, 4),
                            instant(rs, 5)))
                    .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            return new CompanyTicketDetail(r.id(), r.subject(), r.status(), r.createdAt(), messages(id, true));
        });
    }

    long companyCreate(long companyId, long employeeId, String name, String subject, String body) {
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            Instant now = dbNow();
            long id = jdbc.sql("""
                            INSERT INTO platform.support_ticket (company_id, channel, subject, priority, requester_employee_id, requester_name,
                                                                 first_response_due_at, created_at, updated_at, last_message_at)
                            VALUES (:c, 'ERP', :s, 'MEDIUM', :e, :n, :due, :now, :now, :now) RETURNING id""")
                    .param("c", companyId).param("s", subject.strip()).param("e", employeeId).param("n", name)
                    .param("due", Timestamp.from(SupportRules.firstResponseDue(now, Priority.MEDIUM))).param("now", Timestamp.from(now))
                    .query(Long.class).single();
            system(id, "CREATED", Map.of("channel", Channel.ERP.name()), null);
            insertCustomer(id, body.strip(), employeeId, name);
            admins.audit(null, "platform.supportCompanyCreate", companyId, Map.of("ticket", id, "employee", employeeId), null);
            return id;
        }));
    }

    /** Mijoz yozdi: kutish/hal qilingan — «Jarayonda» (hal qilingandan — «qayta ochildi» hodisasi); yopilgan — 409. */
    void companyMessage(long companyId, long id, Long requester, long employeeId, String name, String body) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked t = jdbc.sql(LOCK + " AND company_id = :c" + REQUESTER + " FOR UPDATE").param("id", id).param("c", companyId).param("r", requester)
                    .query(PlatformSupport::locked).optional()
                    .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            Status to = SupportRules.afterCustomerMessage(t.status());
            if (to == null) {
                throw YuzplusException.conflict("support.closed");
            }
            insertCustomer(id, body.strip(), employeeId, name);
            jdbc.sql("UPDATE platform.support_ticket SET last_message_at = now(), updated_at = now(), version = version + 1 WHERE id = :id")
                    .param("id", id).update();
            if (to != t.status()) {
                if (t.status() == Status.RESOLVED) {
                    system(id, "REOPENED", Map.of(), null);
                }
                moveStatus(id, t.status(), to, null);
            }
        }));
    }

    // ===== avtomatik: SLA buzilishi, kutish eslatmasi, avtomatik hal qilish =====

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT5M")
    void sweepScheduled() {
        if (!sweepEnabled) {
            return;
        }
        try {
            sweep(Instant.now());
        } catch (RuntimeException e) {
            log.warn("Murojaatlar: avtomatik tekshiruv bajarilmadi ({})", e.getClass().getSimpleName());
        }
    }

    /** Bitta aylanish; qaytaradi: [SLA ogohlantirishlari, eslatmalar, avtomatik hal qilinganlar]. */
    int[] sweep(Instant now) {
        int[] done = new int[3];
        Timestamp at = Timestamp.from(now);
        for (long id : TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id FROM platform.support_ticket WHERE status IN ('NEW', 'IN_PROGRESS', 'WAITING') AND first_response_at IS NULL
                          AND sla_alerted_at IS NULL AND first_response_due_at <= :now ORDER BY id LIMIT 100""")
                .param("now", at).query(Long.class).list())) {
            if (Boolean.TRUE.equals(TenantContext.callPlatform(() -> tx.execute(st -> slaBreach(id, at))))) {
                done[0]++;
            }
        }
        Timestamp remind = Timestamp.from(now.minus(Duration.ofDays(SupportRules.WAITING_REMIND_DAYS)));
        Timestamp resolve = Timestamp.from(now.minus(Duration.ofDays(SupportRules.WAITING_RESOLVE_DAYS)));
        for (long id : TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id FROM platform.support_ticket WHERE status = 'WAITING' AND waiting_since <= :r
                          AND (waiting_reminded_at IS NULL OR waiting_since <= :res) ORDER BY id LIMIT 100""")
                .param("r", remind).param("res", resolve).query(Long.class).list())) {
            int kind = TenantContext.callPlatform(() -> tx.execute(st -> waiting(id, remind, resolve)));
            if (kind > 0) {
                done[kind]++;
            }
        }
        return done;
    }

    private boolean slaBreach(long id, Timestamp now) {
        Optional<Locked> t = jdbc.sql(LOCK + " " + """
                         AND status IN ('NEW', 'IN_PROGRESS', 'WAITING') AND first_response_at IS NULL AND sla_alerted_at IS NULL
                         AND first_response_due_at <= :now FOR UPDATE""").param("id", id).param("now", now).query(PlatformSupport::locked).optional();
        if (t.isEmpty()) {
            return false;
        }
        jdbc.sql("UPDATE platform.support_ticket SET sla_alerted_at = :now WHERE id = :id").param("now", now).param("id", id).update();
        system(id, "SLA_BREACHED", Map.of("priority", t.get().priority().name()), null);
        // qabul qiluvchi: masʼul; masʼulsiz — barcha faol Egasi va Qoʻllab-quvvatlash xodimlari (1-kompaniyadagi xodim yozuvi orqali)
        List<Long> employees = jdbc.sql("""
                        SELECT m.employee_id FROM platform.platform_admin p
                        JOIN platform.membership m ON m.account_id = p.account_id AND m.company_id = :main AND m.status = 'ACTIVE'
                        WHERE p.status = 'ACTIVE'
                          AND (CAST(:a AS bigint) IS NULL AND p.role IN ('OWNER', 'SUPPORT') OR p.account_id = CAST(:a AS bigint))
                        ORDER BY m.employee_id""")
                .param("main", Tenant.DEFAULT.companyId()).param("a", t.get().assignee()).query(Long.class).list();
        Map<String, String> vals = Map.of("murojaat_raqami", String.valueOf(id), "mavzu", t.get().subject(),
                "ustuvorlik", priorityName(t.get().priority()), "muddat", DUE_FORMAT.format(t.get().due()));
        for (long e : employees) {
            events.publishEvent(new PlatformMessages.AutoMessage(MessageTemplate.SUPPORT_SLA_BREACH, t.get().companyId(),
                    "SUPPORT_SLA:" + id + ":" + t.get().due().toEpochMilli() + ":" + e, vals, new PlatformMessages.Recipient(Tenant.DEFAULT.companyId(), e)));
        }
        return true;
    }

    /** 1 — eslatma yuborildi, 2 — avtomatik hal qilindi, 0 — hech narsa. */
    private int waiting(long id, Timestamp remind, Timestamp resolve) {
        Optional<Locked> t = jdbc.sql(LOCK + " AND status = 'WAITING' FOR UPDATE").param("id", id).query(PlatformSupport::locked).optional();
        if (t.isEmpty() || t.get().waitingSince() == null) {
            return 0;
        }
        Instant since = t.get().waitingSince();
        if (!since.isAfter(resolve.toInstant())) {
            bump(id);
            system(id, "AUTO_RESOLVED", Map.of(), null);
            admins.audit(null, "platform.supportAutoResolve", t.get().companyId(), Map.of("ticket", id), null);
            moveStatus(id, Status.WAITING, Status.RESOLVED, null);
            notifyRequester(t.get(), MessageTemplate.SUPPORT_AUTO_RESOLVED, "SUPPORT_AUTO_RESOLVED:" + id + ":" + since.toEpochMilli(), Map.of());
            return 2;
        }
        if (!since.isAfter(remind.toInstant()) && t.get().remindedAt() == null) {
            jdbc.sql("UPDATE platform.support_ticket SET waiting_reminded_at = now() WHERE id = :id").param("id", id).update();
            system(id, "WAITING_REMINDED", Map.of(), null);
            notifyRequester(t.get(), MessageTemplate.SUPPORT_WAITING, "SUPPORT_WAITING:" + id + ":" + since.toEpochMilli(), Map.of());
            return 1;
        }
        return 0;
    }

    // ===== ichki =====

    private record Locked(long id, long companyId, Status status, Priority priority, Long assignee, Long requester, String subject,
            Instant createdAt, Instant due, Instant waitingSince, Instant remindedAt, long version) {}

    private static final String LOCK = """
            SELECT id, company_id, status, priority, assignee_account_id, requester_employee_id, subject, created_at, first_response_due_at,
                   waiting_since, waiting_reminded_at, version
            FROM platform.support_ticket WHERE id = :id""";

    private static Locked locked(ResultSet rs, int n) throws SQLException {
        return new Locked(rs.getLong(1), rs.getLong(2), Status.valueOf(rs.getString(3)), Priority.valueOf(rs.getString(4)),
                rs.getObject(5, Long.class), rs.getObject(6, Long.class), rs.getString(7), instant(rs, 8), instant(rs, 9), instant(rs, 10),
                instant(rs, 11), rs.getLong(12));
    }

    private Locked lock(long id) {
        return jdbc.sql(LOCK + " FOR UPDATE").param("id", id).query(PlatformSupport::locked).optional()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    private Locked lockVersion(long id, long version) {
        Locked t = lock(id);
        if (t.version() != version) {
            throw YuzplusException.conflict("support.stale");
        }
        return t;
    }

    private void bump(long id) {
        jdbc.sql("UPDATE platform.support_ticket SET updated_at = now(), version = version + 1 WHERE id = :id").param("id", id).update();
    }

    /** Holat va unga bogʻliq vaqtlar (kutish boshlangan, hal qilingan, yopilgan) + tizim hodisasi. */
    private void moveStatus(long id, Status from, Status to, Long actor) {
        jdbc.sql("""
                        UPDATE platform.support_ticket SET status = :to,
                               waiting_since = CASE WHEN :to = 'WAITING' THEN now() ELSE NULL END,
                               waiting_reminded_at = CASE WHEN :to = 'WAITING' THEN NULL ELSE waiting_reminded_at END,
                               resolved_at = CASE WHEN :to = 'RESOLVED' THEN now() ELSE resolved_at END,
                               closed_at = CASE WHEN :to = 'CLOSED' THEN now() ELSE NULL END
                        WHERE id = :id""").param("to", to.name()).param("id", id).update();
        system(id, "STATUS", Map.of("from", from.name(), "to", to.name()), actor);
    }

    private void notifyRequester(Locked t, MessageTemplate template, String key, Map<String, String> extra) {
        if (t.requester() == null) {
            return; // telefon/boshqa kanal — murojaatchi ERP xodimi emas (SMS — provayder ulanmagan)
        }
        Map<String, String> vals = new HashMap<>(extra);
        vals.put("murojaat_raqami", String.valueOf(t.id()));
        vals.put("mavzu", t.subject());
        events.publishEvent(new PlatformMessages.AutoMessage(template, t.companyId(), key, Map.copyOf(vals),
                new PlatformMessages.Recipient(t.companyId(), t.requester())));
    }

    private void requireStaff(long account) {
        boolean ok = Boolean.TRUE.equals(jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM platform.platform_admin p JOIN platform.account a ON a.id = p.account_id
                                       WHERE p.account_id = :a AND p.status = 'ACTIVE' AND a.status = 'ACTIVE')""")
                .param("a", account).query(Boolean.class).single());
        if (!ok) {
            throw YuzplusException.badRequest("support.assignee");
        }
    }

    private String staffName(long account) {
        return jdbc.sql("""
                        SELECT coalesce(p.full_name, a.login) FROM platform.account a LEFT JOIN platform.platform_admin p ON p.account_id = a.id
                        WHERE a.id = :a""").param("a", account).query(String.class).optional().orElse("—");
    }

    private void system(long ticket, String event, Map<String, ?> params, Long actor) {
        jdbc.sql("""
                        INSERT INTO platform.support_message (ticket_id, kind, event, params, author_account_id)
                        VALUES (:t, 'SYSTEM', :e, CAST(:p AS jsonb), :a)""")
                .param("t", ticket).param("e", event).param("p", PlatformAdmins.json(params)).param("a", actor).update();
    }

    private long insertStaffMessage(long ticket, MessageKind kind, String body, long actor) {
        return jdbc.sql("""
                        INSERT INTO platform.support_message (ticket_id, kind, body, author_account_id) VALUES (:t, :k, :b, :a) RETURNING id""")
                .param("t", ticket).param("k", kind.name()).param("b", body).param("a", actor).query(Long.class).single();
    }

    private void insertMessage(long ticket, MessageKind kind, String body, Long employee, String name) {
        jdbc.sql("""
                        INSERT INTO platform.support_message (ticket_id, kind, body, author_employee_id, author_name)
                        VALUES (:t, :k, :b, :e, :n)""")
                .param("t", ticket).param("k", kind.name()).param("b", body).param("e", employee).param("n", name).update();
    }

    private void insertCustomer(long ticket, String body, long employee, String name) {
        insertMessage(ticket, MessageKind.CUSTOMER, body, employee, name);
    }

    /** Suhbat; {@code forCompany} — ichki eslatma va ichki tizim hodisalarisiz, platforma xodimi — faqat ismi bilan. */
    private List<SupportMessage> messages(long ticket, boolean forCompany) {
        record Raw(SupportMessage m, String params) {}
        List<Raw> raw = new ArrayList<>();
        jdbc.sql("""
                        SELECT m.id, m.kind, m.body, m.event, m.params::text, coalesce(m.author_name, p.full_name, a.login), m.created_at,
                               coalesce(m.author_name, p.full_name)
                        FROM platform.support_message m
                        LEFT JOIN platform.account a ON a.id = m.author_account_id
                        LEFT JOIN platform.platform_admin p ON p.account_id = m.author_account_id
                        WHERE m.ticket_id = :t ORDER BY m.id""")
                .param("t", ticket)
                .query((rs, n) -> {
                    MessageKind kind = MessageKind.valueOf(rs.getString(2));
                    String event = rs.getString(4);
                    if (forCompany && (kind == MessageKind.NOTE || (kind == MessageKind.SYSTEM && !PUBLIC_EVENTS.contains(event)))) {
                        return null;
                    }
                    // kompaniyaga platforma xodimi logini berilmaydi — faqat toʻliq ismi (yoʻq boʻlsa null: UI «100+ qoʻllab-quvvatlash»)
                    String author = kind == MessageKind.SYSTEM && forCompany ? null : rs.getString(forCompany ? 8 : 6);
                    return new Raw(new SupportMessage(rs.getLong(1), kind, rs.getString(3), event, Map.of(), author, instant(rs, 7)),
                            rs.getString(5));
                })
                .list().forEach(r -> {
                    if (r != null) {
                        raw.add(r);
                    }
                });
        List<SupportMessage> out = new ArrayList<>(raw.size());
        for (Raw r : raw) {
            SupportMessage m = r.m();
            out.add("{}".equals(r.params()) ? m
                    : new SupportMessage(m.id(), m.kind(), m.body(), m.event(), params(r.params()), m.authorName(), m.createdAt()));
        }
        return out;
    }

    /** {@code {"k":"v"}} — faqat satr qiymatlari ({@link PlatformAdmins#json} yozgani). */
    private Map<String, String> params(String json) {
        Map<String, String> m = new HashMap<>();
        jdbc.sql("SELECT key, value FROM jsonb_each_text(CAST(:j AS jsonb))").param("j", json)
                .query((rs, n) -> m.put(rs.getString(1), rs.getString(2))).list();
        return m;
    }

    private static final String SELECT_ROW = """
            SELECT t.id, t.company_id, c.name, t.subject, t.priority, t.status, t.channel, t.assignee_account_id,
                   coalesce(p.full_name, a.login), t.requester_name, t.created_at, t.last_message_at, t.first_response_due_at, t.first_response_at
            FROM platform.support_ticket t
            JOIN platform.company c ON c.id = t.company_id
            LEFT JOIN platform.account a ON a.id = t.assignee_account_id
            LEFT JOIN platform.platform_admin p ON p.account_id = t.assignee_account_id
            """;

    private static SupportTicketRow row(ResultSet rs, Instant now) throws SQLException {
        Status status = Status.valueOf(rs.getString(6));
        Instant due = instant(rs, 13);
        Instant first = instant(rs, 14);
        Sla sla = SupportRules.sla(status, due, first, now);
        long minutes = first == null && status.open() ? Math.floorDiv(Duration.between(now, due).toSeconds(), 60) : 0;
        return new SupportTicketRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), Priority.valueOf(rs.getString(5)), status,
                Channel.valueOf(rs.getString(7)), rs.getObject(8, Long.class), rs.getString(9), rs.getString(10), instant(rs, 11),
                instant(rs, 12), due, first, sla, minutes);
    }

    private Instant dbNow() {
        return jdbc.sql("SELECT now()").query(Timestamp.class).single().toInstant();
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }

    /** Telegram xabari uchun javob qisqartmasi (toʻliq matn — ERP «Yordam»da). */
    static final int TELEGRAM_SNIPPET = 1000;

    static String telegramSnippet(String body) {
        if (body.codePointCount(0, body.length()) <= TELEGRAM_SNIPPET) {
            return body;
        }
        return body.substring(0, body.offsetByCodePoints(0, TELEGRAM_SNIPPET - 1)) + "…";
    }

    /** Kompaniya ERP’dan: kuniga yangi murojaatlar va xabarlar chegarasi (kompaniya boʻyicha). */
    static final int COMPANY_TICKETS_PER_DAY = 50;
    static final int COMPANY_MESSAGES_PER_DAY = 500;

    /** Oxirgi 24 soatda chegaradan oshdimi: {@code messages} — mijoz xabarlari, aks holda ERP murojaatlari. */
    boolean companyDailyExceeded(long companyId, boolean messages) {
        return TenantContext.callPlatform(() -> messages
                ? jdbc.sql("""
                        SELECT count(*) FROM platform.support_message m JOIN platform.support_ticket t ON t.id = m.ticket_id
                        WHERE t.company_id = :c AND m.kind = 'CUSTOMER' AND m.created_at > now() - interval '1 day'""")
                        .param("c", companyId).query(Long.class).single() >= COMPANY_MESSAGES_PER_DAY
                : jdbc.sql("""
                        SELECT count(*) FROM platform.support_ticket
                        WHERE company_id = :c AND channel = 'ERP' AND created_at > now() - interval '1 day'""")
                        .param("c", companyId).query(Long.class).single() >= COMPANY_TICKETS_PER_DAY);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String like(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String priorityName(Priority p) {
        return switch (p) {
            case HIGH -> "Yuqori";
            case MEDIUM -> "Oʻrta";
            case LOW -> "Past";
        };
    }
}
