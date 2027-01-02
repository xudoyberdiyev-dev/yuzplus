package uz.yuzplus.identity.company;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.Feature;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.PlatformDirectory;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA5-2: «Kompaniya nomidan kirish» (egasi qarori 27.12.2026 #7) — faqat kompaniya ruxsati bilan, 1 soatga, muddat tugasa oʻzi yopiladi,
 * har harakat auditda (kompaniya {@code audit_log} va {@code platform.platform_audit}).
 *
 * <ul>
 *   <li>Ruxsat ({@code platform.support_access_grant}) — kompaniya Direktori yoki Bosh administratori beradi, 1 soat; erta bekor qilish
 *       mumkin; bir vaqtda bittasi (kompaniya qatori qulfi bilan).</li>
 *   <li>Kirish ({@code platform.support_session}) — {@code impersonate.view} ruxsatli platforma xodimi faol ruxsat boʻyicha bir martalik
 *       token oladi (2 daqiqa, bazada faqat xeshi). Token ERP’da alohida kompaniya seansiga almashtiriladi — platforma seansi bilan bitta
 *       sessiyada hech qachon birga boʻlmaydi. Seans faqat koʻrish uchun (yozuvchi soʻrovlar 403, {@code SupportSessionFilter}).</li>
 *   <li>Har soʻrovda: ruxsat muddati, bekor qilinmagani, xodim faol va ruxsati borligi, kompaniya mosligi — aks holda seans yopiladi.</li>
 * </ul>
 */
@Service
public class SupportAccess {

    private static final Logger log = LoggerFactory.getLogger(SupportAccess.class);

    /** Sessiya atributi — {@code support_session.id} (Long). Platforma atributi emas (prefiks {@code YUZPLUS_PLATFORM_} yoʻq). */
    public static final String SESSION_ATTR = AuditLog.SUPPORT_SESSION_ATTR;
    /** Seansda auditga yozilgan API guruhlari (har guruh birinchi marta — bir yozuv). */
    public static final String GROUPS_ATTR = "yuzplus.supportSession.groups";

    static final Duration GRANT = Duration.ofHours(1);
    static final Duration TOKEN = Duration.ofMinutes(2);
    /** Ruxsat beradigan rollar. */
    static final java.util.Set<String> GRANT_ROLES = java.util.Set.of("DIRECTOR", "ADMIN");
    static final String PERMISSION = "impersonate.view";
    /**
     * Nomidan kirish seansining faolsizlik muddati (daqiqa) — Spring sessiyasi shu muddatda oʻzi tugaydi (qator yopilmaydi). Tarixda bunday
     * seans tugagan deb koʻrsatiladi: {@code ended_at ?? least(ruxsat muddati, oxirgi soʻrov + 30 daq)}.
     */
    public static final int IDLE_MINUTES = 30;

    public record SupportGrant(long id, String grantedByName, Instant grantedAt, Instant expiresAt) {}

    public record SupportSessionRow(long id, String adminName, String reason, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Long ticketId, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant startedAt,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant lastSeenAt, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant endedAt, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String endReason, int requestCount, int deniedCount) {}

    public record SupportGrantRow(long id, String grantedByName, Instant grantedAt, Instant expiresAt, @io.swagger.v3.oas.annotations.media.Schema(nullable = true) Instant revokedAt,
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String revokedByName) {}

    /** Bir martalik token (faqat shu javobda) va uning muddati. */
    public record Issued(long sessionId, String token, Instant tokenExpiresAt, Instant accessExpiresAt) {}

    /** Token almashtirilgandan keyin: seans, kompaniya, ruxsat bergan xodim (seans uning koʻrish ruxsatlari bilan). */
    public record Redeemed(long sessionId, Tenant tenant, long grantedBy, long accountId, String adminName, Instant expiresAt) {}

    /** Joriy seans holati (banner uchun). */
    public record Live(long sessionId, long companyId, long accountId, String adminName, Instant expiresAt) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    /** Har doim yangi tranzaksiya — soʻrov auditi tashqi (faqat oʻqish) tranzaksiyaga qoʻshilmasin. */
    private final TransactionTemplate ownTx;
    private final PlatformAdmins admins;
    private final AuditLog audit;
    private final Features features;
    private final PlatformDirectory directory;
    private final SecureRandom random = new SecureRandom();

    SupportAccess(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, AuditLog audit, Features features, PlatformDirectory directory) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.ownTx = new TransactionTemplate(java.util.Objects.requireNonNull(tx.getTransactionManager()));
        this.ownTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.admins = admins;
        this.audit = audit;
        this.features = features;
        this.directory = directory;
    }

    // ===== kompaniya tomoni =====

    public Optional<SupportGrant> active(long companyId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id, granted_by_name, granted_at, expires_at FROM platform.support_access_grant
                        WHERE company_id = :c AND revoked_at IS NULL AND expires_at > now() ORDER BY id DESC LIMIT 1""")
                .param("c", companyId)
                .query((rs, n) -> new SupportGrant(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant()))
                .optional());
    }

    /** Ruxsat berish (joriy kompaniya kontekstida chaqiriladi). Faol ruxsat bor — 409. */
    public SupportGrant grant(Actor actor, String name, String ip) {
        long companyId = TenantContext.effective().companyId();
        SupportGrant g = TenantContext.callPlatform(() -> tx.execute(st -> {
            lockCompany(companyId);
            boolean exists = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM platform.support_access_grant
                                   WHERE company_id = :c AND revoked_at IS NULL AND expires_at > now())""")
                    .param("c", companyId).query(Boolean.class).single();
            if (exists) {
                throw YuzplusException.conflict("supportAccess.active");
            }
            return jdbc.sql("""
                            INSERT INTO platform.support_access_grant (company_id, granted_by, granted_by_name, expires_at)
                            VALUES (:c, :e, :n, now() + interval '1 hour')
                            RETURNING id, granted_by_name, granted_at, expires_at""")
                    .param("c", companyId).param("e", actor.employeeId()).param("n", name)
                    .query((rs, n) -> new SupportGrant(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant()))
                    .single();
        }));
        tx.executeWithoutResult(st -> audit.record(AuditEntry.of("supportAccess.grant", "support_access_grant", g.id())
                .change(null, Map.of("expiresAt", g.expiresAt().toString())), actor));
        admins.audit(null, "supportAccess.grant", companyId, Map.of("grant", g.id(), "by", name, "expiresAt", g.expiresAt()), ip);
        return g;
    }

    /** Faol ruxsatni bekor qilish — ochiq seanslar darhol yopiladi. Faol ruxsat yoʻq — 404. */
    public void revoke(Actor actor, String name, String ip) {
        long companyId = TenantContext.effective().companyId();
        record Done(long grant, List<Long> sessions) {}
        Done d = TenantContext.callPlatform(() -> tx.execute(st -> {
            lockCompany(companyId);
            Long id = jdbc.sql("""
                    UPDATE platform.support_access_grant SET revoked_at = now(), revoked_by = :e, revoked_by_name = :n
                    WHERE company_id = :c AND revoked_at IS NULL AND expires_at > now() RETURNING id""")
                    .param("c", companyId).param("e", actor.employeeId()).param("n", name).query(Long.class).optional()
                    .orElseThrow(() -> YuzplusException.notFound("supportAccess.none"));
            List<Long> ended = jdbc.sql("""
                    UPDATE platform.support_session SET ended_at = now(), end_reason = 'REVOKED', token_hash = NULL
                    WHERE grant_id = :g AND ended_at IS NULL RETURNING id""").param("g", id).query(Long.class).list();
            return new Done(id, ended);
        }));
        tx.executeWithoutResult(st -> audit.record(AuditEntry.of("supportAccess.revoke", "support_access_grant", d.grant())
                .change(null, Map.of("sessions", d.sessions().size())), actor));
        admins.audit(null, "supportAccess.revoke", companyId, Map.of("grant", d.grant(), "by", name, "sessions", d.sessions().size()), ip);
    }

    public List<SupportSessionRow> sessions(long companyId, int limit) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT s.id, s.admin_name, s.reason, s.ticket_id, s.started_at, s.last_seen_at,
                               COALESCE(s.ended_at, CASE WHEN x.lazy_end <= now() THEN x.lazy_end END),
                               COALESCE(s.end_reason, CASE WHEN x.lazy_end <= now()
                                                           THEN CASE WHEN g.expires_at <= x.idle_end THEN 'EXPIRED' ELSE 'IDLE' END END),
                               s.request_count, s.denied_count
                        FROM platform.support_session s JOIN platform.support_access_grant g ON g.id = s.grant_id
                        CROSS JOIN LATERAL (SELECT COALESCE(s.last_seen_at, s.started_at) + make_interval(mins => :idle) AS idle_end) y
                        CROSS JOIN LATERAL (SELECT least(g.expires_at, y.idle_end) AS lazy_end, y.idle_end) x
                        WHERE s.company_id = :c AND s.started_at IS NOT NULL ORDER BY s.id DESC LIMIT :l""")
                .param("c", companyId).param("l", limit).param("idle", IDLE_MINUTES)
                .query((rs, n) -> new SupportSessionRow(rs.getLong(1), rs.getString(2), rs.getString(3), (Long) rs.getObject(4),
                        instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7)), rs.getString(8), rs.getInt(9),
                        rs.getInt(10)))
                .list());
    }

    public List<SupportGrantRow> grants(long companyId, int limit) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id, granted_by_name, granted_at, expires_at, revoked_at, revoked_by_name FROM platform.support_access_grant
                        WHERE company_id = :c ORDER BY id DESC LIMIT :l""")
                .param("c", companyId).param("l", limit)
                .query((rs, n) -> new SupportGrantRow(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getTimestamp(4).toInstant(),
                        instant(rs.getTimestamp(5)), rs.getString(6)))
                .list());
    }

    // ===== platforma tomoni =====

    /** Kompaniyada «Yangi imkoniyatlar» kaliti yoqilganmi (faol kompaniya). */
    boolean featureOn(Tenant t) {
        return TenantContext.callAs(t, () -> features.isOn(Feature.NEW_FEATURES));
    }

    /** Faol ruxsat boʻyicha bir martalik token. Ruxsat yoʻq / kompaniya faol emas / kalit oʻchiq — 409. */
    Issued issue(long companyId, long accountId, String reason, Long ticketId, String ip) {
        Tenant tenant = directory.activeById(companyId).orElseThrow(() -> YuzplusException.conflict("supportAccess.companyInactive"));
        if (!featureOn(tenant)) {
            throw YuzplusException.conflict("supportAccess.none");
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Issued issued = TenantContext.callPlatform(() -> tx.execute(st -> {
            lockCompany(companyId);
            record G(long id, Instant expiresAt) {}
            G g = jdbc.sql("""
                    SELECT id, expires_at FROM platform.support_access_grant
                    WHERE company_id = :c AND revoked_at IS NULL AND expires_at > now() ORDER BY id DESC LIMIT 1""")
                    .param("c", companyId).query((rs, n) -> new G(rs.getLong(1), rs.getTimestamp(2).toInstant())).optional()
                    .orElseThrow(() -> YuzplusException.conflict("supportAccess.none"));
            if (ticketId != null && !jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.support_ticket WHERE id = :t AND company_id = :c)")
                    .param("t", ticketId).param("c", companyId).query(Boolean.class).single()) {
                throw YuzplusException.notFound("platform.support.notFound");
            }
            String name = adminName(accountId);
            // shu xodimning shu kompaniyadagi ishlatilmagan tokenlari bekor
            jdbc.sql("""
                    UPDATE platform.support_session SET ended_at = now(), end_reason = 'UNUSED', token_hash = NULL
                    WHERE company_id = :c AND account_id = :a AND started_at IS NULL AND ended_at IS NULL""")
                    .param("c", companyId).param("a", accountId).update();
            long id = jdbc.sql("""
                    INSERT INTO platform.support_session (grant_id, company_id, account_id, admin_name, reason, ticket_id, token_hash,
                                                          token_expires_at, ip)
                    VALUES (:g, :c, :a, :n, :r, :t, :h, now() + interval '2 minutes', :ip) RETURNING id""")
                    .param("g", g.id()).param("c", companyId).param("a", accountId).param("n", name).param("r", reason.strip())
                    .param("t", ticketId).param("h", hash(token)).param("ip", ip).query(Long.class).single();
            Instant tokenExpires = jdbc.sql("SELECT token_expires_at FROM platform.support_session WHERE id = :i").param("i", id)
                    .query(java.sql.Timestamp.class).single().toInstant();
            return new Issued(id, token, tokenExpires, g.expiresAt());
        }));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("session", issued.sessionId());
        details.put("reason", reason.strip());
        if (ticketId != null) {
            details.put("ticket", ticketId);
        }
        admins.audit(accountId, "supportAccess.issue", companyId, details, ip);
        return issued;
    }

    // ===== ERP: token → seans =====

    /** Tokenni almashtirish (bir marta). Yaroqsiz / ishlatilgan / muddati oʻtgan / ruxsat tugagan — 401 (sabab oshkor qilinmaydi). */
    public Redeemed redeem(String token, String ip) {
        // kompaniya sxemasidagi tekshiruvlar (kalit, ruxsat beruvchi) — platforma tranzaksiyasidan oldin: tranzaksiya ichida ulanish platformaniki
        record Pre(long companyId, long grantedBy) {}
        String refusedBefore = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT s.company_id, g.granted_by FROM platform.support_session s JOIN platform.support_access_grant g ON g.id = s.grant_id
                        WHERE s.token_hash = :h AND s.started_at IS NULL AND s.ended_at IS NULL""")
                .param("h", hash(token)).query((rs, n) -> new Pre(rs.getLong(1), rs.getLong(2))).optional())
                .flatMap(pre -> directory.activeById(pre.companyId())
                        .map(t -> !featureOn(t) ? "FEATURE_OFF" : !TenantContext.callAs(t, () -> granterAllowed(pre.grantedBy())) ? "GRANTER" : null))
                .orElse(null);
        Redeemed r = TenantContext.callPlatform(() -> tx.execute(st -> {
            record Row(long id, long companyId, long accountId, String name, boolean tokenAlive, long grantedBy, Instant expiresAt,
                    boolean grantAlive) {}
            Row row = jdbc.sql("""
                            SELECT s.id, s.company_id, s.account_id, s.admin_name, s.token_expires_at > now(), g.granted_by, g.expires_at,
                                   g.revoked_at IS NULL AND g.expires_at > now()
                            FROM platform.support_session s JOIN platform.support_access_grant g ON g.id = s.grant_id
                            WHERE s.token_hash = :h AND s.started_at IS NULL AND s.ended_at IS NULL FOR UPDATE OF s""")
                    .param("h", hash(token))
                    .query((rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getBoolean(5), rs.getLong(6),
                            rs.getTimestamp(7).toInstant(), rs.getBoolean(8)))
                    .optional().orElseThrow(() -> YuzplusException.unauthorized("supportAccess.tokenInvalid"));
            if (!row.tokenAlive() || !row.grantAlive() || !staffAllowed(row.accountId())) {
                jdbc.sql("UPDATE platform.support_session SET ended_at = now(), end_reason = 'UNUSED', token_hash = NULL WHERE id = :i")
                        .param("i", row.id()).update();
                return null;
            }
            Tenant tenant = directory.activeById(row.companyId()).orElse(null);
            String refused = tenant == null ? "COMPANY" : refusedBefore;
            if (refused != null) {
                jdbc.sql("UPDATE platform.support_session SET ended_at = now(), end_reason = :r, token_hash = NULL WHERE id = :i")
                        .param("i", row.id()).param("r", refused).update();
                return null;
            }
            jdbc.sql("""
                    UPDATE platform.support_session SET token_hash = NULL, started_at = now(), last_seen_at = now(), ip = :ip WHERE id = :i""")
                    .param("i", row.id()).param("ip", ip).update();
            return new Redeemed(row.id(), tenant, row.grantedBy(), row.accountId(), row.name(), row.expiresAt());
        }));
        if (r == null) {
            throw YuzplusException.unauthorized("supportAccess.tokenInvalid");
        }
        admins.audit(r.accountId(), "supportAccess.start", r.tenant().companyId(), Map.of("session", r.sessionId()), ip);
        companyAudit(r.tenant(), "supportAccess.start", r.sessionId(), Map.of("admin", r.adminName()), null);
        return r;
    }

    /**
     * Har soʻrovda: seans hali yaroqlimi. Yaroqsiz boʻlsa — yopiladi (sabab bilan, audit) va {@code empty}. {@code companyId} — sessiyadagi
     * kompaniya (seans boshqa kompaniyaniki boʻlsa — yaroqsiz).
     */
    public Optional<Live> check(long sessionId, long companyId, String ip) {
        record Row(long companyId, long accountId, String name, Instant expiresAt, boolean ended, boolean revoked, boolean expired,
                long grantedBy) {}
        Optional<Row> row = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT s.company_id, s.account_id, s.admin_name, g.expires_at, s.ended_at IS NOT NULL OR s.started_at IS NULL,
                               g.revoked_at IS NOT NULL, g.expires_at <= now(), g.granted_by
                        FROM platform.support_session s JOIN platform.support_access_grant g ON g.id = s.grant_id WHERE s.id = :i""")
                .param("i", sessionId)
                .query((rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getBoolean(5),
                        rs.getBoolean(6), rs.getBoolean(7), rs.getLong(8)))
                .optional());
        if (row.isEmpty() || row.get().ended()) {
            return Optional.empty();
        }
        Row r = row.get();
        String reason = null;
        if (r.companyId() != companyId) {
            reason = "COMPANY";
        } else if (r.revoked()) {
            reason = "REVOKED";
        } else if (r.expired()) {
            reason = "EXPIRED";
        } else if (!staffAllowed(r.accountId())) {
            reason = "STAFF";
        } else if (!features.isOn(Feature.NEW_FEATURES)) {
            // joriy (kompaniya) kontekstida: «Yangi imkoniyatlar» oʻchirildi — ochiq seanslar ham yopiladi
            reason = "FEATURE_OFF";
        } else if (!granterAllowed(r.grantedBy())) {
            // ruxsat bergan xodim bloklandi yoki endi Direktor/Bosh administrator emas
            reason = "GRANTER";
        }
        if (reason != null) {
            end(sessionId, reason, ip);
            return Optional.empty();
        }
        return Optional.of(new Live(sessionId, r.companyId(), r.accountId(), r.name(), r.expiresAt()));
    }

    /**
     * Seansni yopish (hali ochiq boʻlsa — audit bilan). Har qadam alohida tranzaksiyada — kompaniya tranzaksiyasi ichidan ham chaqirish
     * mumkin (masalan, «Boshqa sessiyalarni tugatish»).
     */
    public void end(long sessionId, String reason, String ip) {
        record Ended(long companyId, long accountId, int requests, int denied) {}
        Optional<Ended> e = TenantContext.callPlatform(() -> ownTx.execute(st -> jdbc.sql("""
                        UPDATE platform.support_session SET ended_at = now(), end_reason = :r
                        WHERE id = :i AND ended_at IS NULL AND started_at IS NOT NULL
                        RETURNING company_id, account_id, request_count, denied_count""")
                .param("i", sessionId).param("r", reason)
                .query((rs, n) -> new Ended(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getInt(4))).optional()));
        if (e == null || e.isEmpty()) {
            return;
        }
        Ended d = e.get();
        Map<String, Object> details = Map.of("session", sessionId, "reason", reason, "requests", d.requests(), "denied", d.denied());
        TenantContext.runPlatform(() -> ownTx.executeWithoutResult(st -> admins.audit(d.accountId(), "supportAccess.end", d.companyId(), details, ip)));
        Optional<Tenant> company;
        try {
            company = TenantContext.callPlatform(() -> ownTx.execute(st -> directory.activeById(d.companyId())));
        } catch (RuntimeException unknown) {
            // seans yopilgan va platforma auditida bor — chiqish / almashtirish kompaniyalar roʻyxati xatosi bilan yiqilmasin
            log.error("Yordam seansi {} yopilishi kompaniya auditiga yozilmadi: kompaniyalar roʻyxati nomaʼlum", sessionId, unknown);
            return;
        }
        if (company != null) {
            company.ifPresent(t -> TenantContext.runAs(t, () -> ownTx.executeWithoutResult(st -> audit.record(
                    AuditEntry.of("supportAccess.end", "support_session", sessionId).change(null, details), null))));
        }
    }

    /** Soʻrov hisobi; yangi API guruhi, eksport / fayl yuklab olish yoki rad etilgan yozuv — ikkala auditga. */
    public void record(Live live, String method, String path, String group, boolean newGroup, boolean denied, boolean export, String ip) {
        count(live, denied);
        if (!denied && !newGroup && !export) {
            return;
        }
        audit(live, method, path, group, denied, export, ip);
    }

    /** Seans qatoridagi soʻrovlar (va rad etilganlar) soni — har soʻrov uchun bir marta. */
    public void count(Live live, boolean denied) {
        TenantContext.runPlatform(() -> ownTx.executeWithoutResult(st -> jdbc.sql("""
                UPDATE platform.support_session SET request_count = request_count + 1, denied_count = denied_count + :d, last_seen_at = now()
                WHERE id = :i""").param("i", live.sessionId()).param("d", denied ? 1 : 0).update()));
    }

    /**
     * Ikkala auditga yozuv (koʻrish, eksport / yuklab olish yoki rad etilgan soʻrov). Alohida tranzaksiyada — soʻrovning (masalan, faqat
     * oʻqish) tranzaksiyasi ichida chaqirilsa ham; xato chaqiruvchiga uzatiladi (yuklab olishda javob yuborilmaydi).
     */
    public void audit(Live live, String method, String path, String group, boolean denied, boolean export, String ip) {
        String action = denied ? "supportAccess.denied" : export ? "supportAccess.export" : "supportAccess.view";
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("session", live.sessionId());
        details.put("group", group);
        if (denied || export) {
            details.put("method", method);
            details.put("path", path.length() > 200 ? path.substring(0, 200) : path);
        }
        TenantContext.runPlatform(() -> ownTx.executeWithoutResult(st -> admins.audit(live.accountId(), action, live.companyId(), details, ip)));
        TenantContext.current().ifPresent(t -> TenantContext.runAs(t, () -> ownTx.executeWithoutResult(st -> audit.record(
                AuditEntry.of(action, "support_session", live.sessionId()).change(null, details), null))));
    }

    // ===== ichki =====

    private void companyAudit(Tenant t, String action, long sessionId, Map<String, ?> details, Actor actor) {
        TenantContext.runAs(t, () -> tx.executeWithoutResult(st -> audit.record(
                AuditEntry.of(action, "support_session", sessionId).change(null, details), actor)));
    }

    /** Ruxsat bergan kompaniya xodimi hali faol va Direktor/Bosh administrator (joriy kompaniya kontekstida). */
    boolean granterAllowed(long employeeId) {
        return jdbc.sql("SELECT r.code FROM employee e JOIN role r ON r.id = e.role_id WHERE e.id = :e AND e.status = 'ACTIVE'")
                .param("e", employeeId).query(String.class).optional().filter(GRANT_ROLES::contains).isPresent();
    }

    /** Xodim (va hisobi) faol, roli {@code impersonate.view} ga ega. */
    boolean staffAllowed(long accountId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT p.role FROM platform.platform_admin p JOIN platform.account a ON a.id = p.account_id
                        WHERE p.account_id = :a AND p.status = 'ACTIVE' AND a.status = 'ACTIVE'""").param("a", accountId)
                .query(String.class).optional().map(r -> PlatformRole.valueOf(r).allows(PERMISSION)).orElse(false));
    }

    private String adminName(long accountId) {
        return jdbc.sql("""
                SELECT COALESCE(NULLIF(btrim(p.full_name), ''), a.login) FROM platform.account a
                LEFT JOIN platform.platform_admin p ON p.account_id = a.id WHERE a.id = :a""").param("a", accountId).query(String.class).single();
    }

    private void lockCompany(long companyId) {
        jdbc.sql("SELECT id FROM platform.company WHERE id = :c AND NOT technical FOR UPDATE").param("c", companyId).query(Long.class).optional()
                .orElseThrow(() -> YuzplusException.notFound("support.company"));
    }

    private static Instant instant(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    static String hash(String token) {
        return PlatformAdmins.hex(PlatformAdmins.sha256(token == null ? "" : token.strip()));
    }
}
