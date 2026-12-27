package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA1-2: platforma xodimlari (design/superadmin «Xodimlar va rollar», docs/v2/SA1-reja.md) — faqat {@code staff.manage} (Egasi).
 * Roʻyxat va takliflar (havola 48 soat, bir martalik; bazada faqat xesh), rolni oʻzgartirish, bloklash/qayta yoqish,
 * 2FA’ni qayta oʻrnatish (sabab majburiy), seanslar. Qoidalar: kamida bitta faol Egasi qoladi; oʻzini bloklay olmaydi,
 * oʻz rolini oʻzgartira olmaydi va oʻz 2FA’sini qayta oʻrnata olmaydi. Hamma amal platforma auditiga (sabab bilan).
 * Taklifni qabul qilish (parol + 2FA sozlash) — SA1-3.
 */
@RestController
@RequestMapping("/api/platform/staff")
@Tag(name = "platform", description = "Super admin")
class PlatformStaffController {

    static final Duration INVITE_TTL = Duration.ofHours(48);
    static final Duration RESET_TTL = Duration.ofHours(1);
    /** Seans faol hisoblanadi: tugatilmagan va oxirgi faollik harakatsizlik chegarasidan (30 daqiqa) yangi. */
    static final String SESSION_ALIVE = PlatformAdmins.SESSION_ALIVE;

    enum StaffStatus { ACTIVE, BLOCKED }

    record StaffRow(long accountId, String login, @Schema(nullable = true) String fullName, @Schema(nullable = true) String email,
            @Schema(nullable = true) String phone, PlatformRole role, StaffStatus status,
            @Schema(description = "Telefon ilovasi (2FA) ulanganmi") boolean totpEnabled,
            @Schema(nullable = true) Instant lastLoginAt, @Schema(nullable = true) Instant blockedAt,
            @Schema(nullable = true) String blockedReason, long activeSessions,
            @Schema(description = "Shu roʻyxatni koʻrayotgan xodimning oʻzi") boolean me,
            @Schema(description = "2FA/parolni bu yerdan tiklab boʻlmaydi (Egasi hisobi — hozir yoki ilgari; faqat texnik yordam)")
            boolean resetLocked) {}

    record InviteRow(long id, String email, String fullName, @Schema(nullable = true) String phone, PlatformRole role,
            @Schema(nullable = true) String invitedBy, Instant createdAt, Instant expiresAt,
            @Schema(description = "Muddati oʻtgan — qayta yuborish kerak") boolean expired) {}

    record StaffList(List<StaffRow> staff, List<InviteRow> invites) {}

    record NewInvite(@NotBlank @Email(regexp = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$") @Size(max = 254) String email, @NotBlank @Size(max = 200) String fullName,
            @Schema(nullable = true) @Size(max = 32) String phone, @NotNull PlatformRole role) {}

    record InviteCreated(long id,
            @Schema(description = "Taklif havolasining yoʻli (masalan «/admin/invite/…») — faqat shu javobda, bir marta") String path,
            Instant expiresAt) {}

    record RoleChange(@NotNull PlatformRole role, @NotBlank @Size(max = 500) String reason) {}

    record Reason(@NotBlank @Size(max = 500) String reason) {}

    record SessionRow(long id, @Schema(nullable = true) String device, @Schema(nullable = true) String ip, Instant createdAt,
            Instant lastSeenAt, @Schema(description = "Shu soʻrov yuborilgan seans") boolean current) {}

    private final PlatformAdmins admins;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    PlatformStaffController(PlatformAdmins admins, JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
        this.admins = admins;
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
    }

    @GetMapping
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: platforma xodimlari", description = "Xodimlar (faol va bloklangan) va ochiq takliflar.")
    StaffList list() {
        long me = admins.currentAccountId();
        return TenantContext.callPlatform(() -> new StaffList(jdbc.sql("""
                        SELECT a.id, a.login, p.full_name, p.email, p.phone, p.role, p.status, a.totp_secret IS NOT NULL,
                               (SELECT max(x.created_at) FROM platform.platform_admin_session x WHERE x.account_id = a.id),
                               p.blocked_at, p.blocked_reason,
                               (SELECT count(*) FROM platform.platform_admin_session x WHERE x.account_id = a.id AND %s),
                               %s
                        FROM platform.platform_admin p JOIN platform.account a ON a.id = p.account_id
                        ORDER BY p.status, p.role, coalesce(p.full_name, a.login)""".formatted(SESSION_ALIVE, RESET_LOCKED_SQL))
                .param("owner", admins.ownerLogin())
                .query((rs, n) -> new StaffRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        PlatformRole.valueOf(rs.getString(6)), StaffStatus.valueOf(rs.getString(7)), rs.getBoolean(8), instant(rs, 9),
                        instant(rs, 10), rs.getString(11), rs.getLong(12), rs.getLong(1) == me, rs.getBoolean(13)))
                .list(), jdbc.sql("""
                        SELECT i.id, i.email, i.full_name, i.phone, i.role, a.login, i.created_at, i.expires_at, i.expires_at <= now()
                        FROM platform.platform_invite i LEFT JOIN platform.account a ON a.id = i.invited_by
                        WHERE i.used_at IS NULL AND i.revoked_at IS NULL ORDER BY i.created_at DESC""")
                .query((rs, n) -> new InviteRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        PlatformRole.valueOf(rs.getString(5)), rs.getString(6), rs.getTimestamp(7).toInstant(), rs.getTimestamp(8).toInstant(),
                        rs.getBoolean(9)))
                .list()));
    }

    @PostMapping("/invites")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: xodimni taklif qilish", description = "Havola 48 soat amal qiladi, bir marta ishlatiladi. Email band boʻlsa — 409. "
            + "Xat yuborish — pochta xizmati ulangach (hozircha havola Egasiga koʻrsatiladi).")
    InviteCreated invite(@Valid @RequestBody NewInvite body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        String email = body.email().strip().toLowerCase(Locale.ROOT);
        String phone = body.phone() == null || body.phone().isBlank() ? null : body.phone().strip();
        InviteCreated created = TenantContext.callPlatform(() -> tx.execute(st -> {
            boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.platform_admin WHERE lower(email) = :e)")
                    .param("e", email).query(Boolean.class).single();
            if (taken) {
                throw YuzplusException.conflict("platform.staff.emailTaken");
            }
            // eskirgan ochiq taklif — bekor qilinadi (yangisiga joy); amaldagisi — 409 (qayta yuborish alohida)
            jdbc.sql("""
                    UPDATE platform.platform_invite SET revoked_at = now()
                    WHERE lower(email) = :e AND used_at IS NULL AND revoked_at IS NULL AND expires_at <= now()""")
                    .param("e", email).update();
            boolean open = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM platform.platform_invite WHERE lower(email) = :e AND used_at IS NULL AND revoked_at IS NULL)""")
                    .param("e", email).query(Boolean.class).single();
            if (open) {
                throw YuzplusException.conflict("platform.staff.inviteExists");
            }
            try {
                return issue(email, body.fullName().strip(), phone, body.role(), me);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw YuzplusException.conflict("platform.staff.inviteExists"); // parallel taklif (bitta email — bitta ochiq)
            }
        }));
        admins.audit(me, "platform.staffInvite", null, Map.of("email", email, "role", body.role().name()), request.getRemoteAddr());
        return created;
    }

    @PostMapping("/invites/{id}/resend")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: taklifni qayta yuborish", description = "Eski havola darhol yaroqsiz, yangisi 48 soat.")
    InviteCreated resend(@PathVariable long id, HttpServletRequest request) {
        long me = admins.currentAccountId();
        record Old(String email, String fullName, String phone, PlatformRole role) {}
        InviteCreated created = TenantContext.callPlatform(() -> tx.execute(st -> {
            Old old = jdbc.sql("""
                    UPDATE platform.platform_invite SET revoked_at = now() WHERE id = :i AND used_at IS NULL AND revoked_at IS NULL
                    RETURNING email, full_name, phone, role""").param("i", id)
                    .query((rs, n) -> new Old(rs.getString(1), rs.getString(2), rs.getString(3), PlatformRole.valueOf(rs.getString(4))))
                    .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            return issue(old.email(), old.fullName(), old.phone(), old.role(), me);
        }));
        admins.audit(me, "platform.staffInviteResend", null, Map.of("invite", id), request.getRemoteAddr());
        return created;
    }

    @PostMapping("/invites/{id}/revoke")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "SA1-2: taklifni bekor qilish")
    void revoke(@PathVariable long id, HttpServletRequest request) {
        int n = TenantContext.callPlatform(() -> jdbc.sql("""
                UPDATE platform.platform_invite SET revoked_at = now() WHERE id = :i AND used_at IS NULL AND revoked_at IS NULL""")
                .param("i", id).update());
        if (n == 0) {
            throw YuzplusException.notFound("error.notFound");
        }
        admins.audit(admins.currentAccountId(), "platform.staffInviteRevoke", null, Map.of("invite", id), request.getRemoteAddr());
    }

    @PutMapping("/{accountId}/role")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: rolni oʻzgartirish", description = "Sabab majburiy. Oʻz rolini va oxirgi faol Egasining rolini oʻzgartirib boʻlmaydi.")
    StaffList role(@PathVariable long accountId, @Valid @RequestBody RoleChange body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        if (accountId == me) {
            throw YuzplusException.conflict("platform.staff.self");
        }
        String from = TenantContext.callPlatform(() -> tx.execute(st -> {
            Map<Long, String[]> all = lockAll(me);
            String[] target = all.get(accountId);
            if (target == null) {
                throw YuzplusException.notFound("error.notFound");
            }
            if (target[0].equals(body.role().name())) {
                return null;
            }
            if (isActiveOwner(target) && activeOwners(all) <= 1) {
                throw YuzplusException.conflict("platform.staff.lastOwner");
            }
            // «Egasi» berilsa — doimiy belgi shu UPDATE’da (P26 trigger ham kafolatlaydi va ochiq tiklash havolalarini bekor qiladi)
            jdbc.sql("""
                    UPDATE platform.platform_admin SET updated_at = now(), role = :r, ever_owner = ever_owner OR :r = 'OWNER'
                    WHERE account_id = :a""")
                    .param("r", body.role().name()).param("a", accountId).update();
            return target[0];
        }));
        if (from != null) {
            admins.audit(me, "platform.staffRole", null, Map.of("account", accountId, "from", from, "to", body.role().name(),
                    "reason", body.reason().strip()), request.getRemoteAddr());
        }
        return list();
    }

    @PostMapping("/{accountId}/block")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: bloklash", description = "Sabab majburiy; barcha seanslar darhol tugaydi. Oʻzini va oxirgi faol Egasini bloklab boʻlmaydi.")
    StaffList block(@PathVariable long accountId, @Valid @RequestBody Reason body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        if (accountId == me) {
            throw YuzplusException.conflict("platform.staff.self");
        }
        long ended = TenantContext.callPlatform(() -> tx.execute(st -> {
            Map<Long, String[]> all = lockAll(me);
            String[] target = all.get(accountId);
            if (target == null) {
                throw YuzplusException.notFound("error.notFound");
            }
            if (target[1].equals("BLOCKED")) {
                throw YuzplusException.conflict("platform.staff.alreadyBlocked");
            }
            if (isActiveOwner(target) && activeOwners(all) <= 1) {
                throw YuzplusException.conflict("platform.staff.lastOwner");
            }
            jdbc.sql("""
                    UPDATE platform.platform_admin SET status = 'BLOCKED', blocked_at = now(), blocked_reason = :w, updated_at = now()
                    WHERE account_id = :a""").param("w", body.reason().strip()).param("a", accountId).update();
            jdbc.sql("""
                    UPDATE platform.platform_password_reset SET revoked_at = now()
                    WHERE account_id = :a AND used_at IS NULL AND revoked_at IS NULL""").param("a", accountId).update();
            return (long) endSessions(accountId, null, "BLOCKED");
        }));
        admins.audit(me, "platform.staffBlock", null, Map.of("account", accountId, "reason", body.reason().strip(), "sessions", ended),
                request.getRemoteAddr());
        return list();
    }

    @PostMapping("/{accountId}/unblock")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: qayta yoqish", description = "Sabab majburiy.")
    StaffList unblock(@PathVariable long accountId, @Valid @RequestBody Reason body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        int n = TenantContext.callPlatform(() -> jdbc.sql("""
                UPDATE platform.platform_admin SET status = 'ACTIVE', blocked_at = NULL, blocked_reason = NULL, updated_at = now()
                WHERE account_id = :a AND status = 'BLOCKED'""").param("a", accountId).update());
        if (n == 0) {
            throw YuzplusException.notFound("error.notFound");
        }
        admins.audit(me, "platform.staffUnblock", null, Map.of("account", accountId, "reason", body.reason().strip()), request.getRemoteAddr());
        return list();
    }

    @PostMapping("/{accountId}/totp-reset")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: 2FA’ni qayta oʻrnatish", description = "Sabab majburiy. Telefon ilovasi uziladi, seanslar tugaydi — "
            + "keyingi kirishda ilova qayta ulanadi. Oʻzinikini bu yerda qayta oʻrnatib boʻlmaydi.")
    StaffList totpReset(@PathVariable long accountId, @Valid @RequestBody Reason body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        if (accountId == me) {
            throw YuzplusException.conflict("platform.staff.self");
        }
        long ended = TenantContext.callPlatform(() -> tx.execute(st -> {
            lockAll(me);
            guardOwnerAccount(accountId);
            int n = jdbc.sql("""
                    UPDATE platform.account SET totp_secret = NULL, updated_at = now()
                    WHERE id = :a AND EXISTS (SELECT 1 FROM platform.platform_admin WHERE account_id = :a)""").param("a", accountId).update();
            if (n == 0) {
                throw YuzplusException.notFound("error.notFound");
            }
            jdbc.sql("DELETE FROM platform.platform_backup_code WHERE account_id = :a").param("a", accountId).update();
            return (long) endSessions(accountId, null, "TOTP_RESET");
        }));
        admins.audit(me, "platform.staffTotpReset", null, Map.of("account", accountId, "reason", body.reason().strip(), "sessions", ended),
                request.getRemoteAddr());
        return list();
    }

    record ResetLink(@Schema(description = "Parolni tiklash havolasining yoʻli («/admin/reset/…») — faqat shu javobda, bir marta") String path,
            Instant expiresAt) {}

    @PostMapping("/{accountId}/password-reset")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-3: parolni tiklash havolasi", description = "1 soat, bir martalik; avvalgi ochiq havolalar bekor qilinadi. Sabab majburiy. "
            + "Pochta xizmati ulanmaguncha havolani Egasi xodimga oʻzi yetkazadi.")
    ResetLink passwordReset(@PathVariable long accountId, @Valid @RequestBody Reason body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant expires = clock.instant().plus(RESET_TTL);
        TenantContext.callPlatform(() -> tx.execute(st -> {
            lockAll(me);
            guardOwnerAccount(accountId);
            boolean staff = jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.platform_admin WHERE account_id = :a AND status = 'ACTIVE')")
                    .param("a", accountId).query(Boolean.class).single();
            if (!staff) {
                throw YuzplusException.notFound("error.notFound");
            }
            jdbc.sql("""
                    UPDATE platform.platform_password_reset SET revoked_at = now()
                    WHERE account_id = :a AND used_at IS NULL AND revoked_at IS NULL""").param("a", accountId).update();
            return jdbc.sql("""
                    INSERT INTO platform.platform_password_reset (token_hash, account_id, created_by, expires_at) VALUES (:h, :a, :b, :x)""")
                    .param("h", PlatformAdmins.hex(PlatformAdmins.sha256(token))).param("a", accountId).param("b", me)
                    .param("x", java.sql.Timestamp.from(expires)).update();
        }));
        admins.audit(me, "platform.staffPasswordReset", null, Map.of("account", accountId, "reason", body.reason().strip()), request.getRemoteAddr());
        return new ResetLink("/admin/reset/" + token, expires);
    }

    @GetMapping("/{accountId}/sessions")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: xodimning faol seanslari", description = "Tugatilmagan va oxirgi 30 daqiqada faol, yangidan eskiga.")
    List<SessionRow> sessions(@PathVariable long accountId) {
        String current = admins.currentSessionHash();
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT x.id, x.user_agent, x.ip, x.created_at, x.last_seen_at, x.session_hash
                        FROM platform.platform_admin_session x WHERE x.account_id = :a AND %s
                        ORDER BY x.last_seen_at DESC""".formatted(SESSION_ALIVE)).param("a", accountId)
                .query((rs, n) -> new SessionRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(),
                        rs.getTimestamp(5).toInstant(), rs.getString(6).equals(current)))
                .list());
    }

    @PostMapping("/{accountId}/sessions/{sessionId}/end")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "SA1-2: seansni tugatish", description = "Seans darhol yaroqsiz boʻladi.")
    void endOne(@PathVariable long accountId, @PathVariable long sessionId, HttpServletRequest request) {
        int n = TenantContext.callPlatform(() -> endSessions(accountId, sessionId, "ENDED"));
        if (n == 0) {
            throw YuzplusException.notFound("error.notFound");
        }
        admins.audit(admins.currentAccountId(), "platform.staffSessionEnd", null, Map.of("account", accountId, "session", sessionId),
                request.getRemoteAddr());
    }

    @PostMapping("/{accountId}/sessions/end-all")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: barcha seanslarni tugatish", description = "Oʻzi uchun — joriy seansdan tashqari hammasi. Tugatilganlar soni.")
    long endAll(@PathVariable long accountId, HttpServletRequest request) {
        long me = admins.currentAccountId();
        String keep = accountId == me ? admins.currentSessionHash() : null;
        int n = TenantContext.callPlatform(() -> jdbc.sql("""
                UPDATE platform.platform_admin_session SET ended_at = now(), end_reason = 'ENDED'
                WHERE account_id = :a AND ended_at IS NULL AND session_hash IS DISTINCT FROM CAST(:k AS text)""")
                .param("a", accountId).param("k", keep).update());
        if (n > 0) {
            admins.audit(me, "platform.staffSessionEndAll", null, Map.of("account", accountId, "sessions", n), request.getRemoteAddr());
        }
        return n;
    }

    @GetMapping("/{accountId}/audit")
    @PreAuthorize("@platformAdmins.can('staff.manage')")
    @Operation(summary = "SA1-2: xodimning oxirgi 5 harakati")
    List<PlatformController.PlatformAuditRow> recent(@PathVariable long accountId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT p.id, p.occurred_at, a.login, p.action, p.company_id, c.name,\
                        """ + PlatformController.DETAILS_SQL + ", p.ip," + PlatformController.INTACT_SQL + """
                        , p.result

                        FROM platform.platform_audit p
                        LEFT JOIN platform.account a ON a.id = p.account_id
                        LEFT JOIN platform.company c ON c.id = p.company_id
                        WHERE p.account_id = :a ORDER BY p.id DESC LIMIT 5""").param("a", accountId)
                .query((rs, n) -> new PlatformController.PlatformAuditRow(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                        rs.getString(4), rs.getObject(5) == null ? null : rs.getLong(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9),
                        rs.getString(10)))
                .list());
    }

    // ===== ichki =====

    /** Tranzaksiya ichida: yangi token (32 bayt), bazaga faqat SHA-256 xeshi. */
    private InviteCreated issue(String email, String fullName, String phone, PlatformRole role, long by) {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant expires = clock.instant().plus(INVITE_TTL);
        long id = jdbc.sql("""
                INSERT INTO platform.platform_invite (token_hash, email, full_name, phone, role, invited_by, expires_at)
                VALUES (:h, :e, :n, :p, :r, :b, :x) RETURNING id""")
                .param("h", PlatformAdmins.hex(PlatformAdmins.sha256(token))).param("e", email).param("n", fullName).param("p", phone)
                .param("r", role.name()).param("b", by).param("x", java.sql.Timestamp.from(expires))
                .query(Long.class).single();
        return new InviteCreated(id, "/admin/invite/" + token, expires);
    }

    /**
     * Tranzaksiya ichida: barcha xodim qatorlari qulflanadi (jadval kichik) — «kamida bitta faol Egasi» parallel
     * oʻzgarishlarda ham buzilmaydi. Qulfdan keyin amal qiluvchi hali faol Egasi ekani qayta tekshiriladi.
     * Qiymat: accountId → [rol, holat].
     */
    private Map<Long, String[]> lockAll(long actor) {
        Map<Long, String[]> all = new java.util.HashMap<>();
        jdbc.sql("SELECT account_id, role, status FROM platform.platform_admin ORDER BY account_id FOR UPDATE")
                .query((rs, n) -> Map.entry(rs.getLong(1), new String[] {rs.getString(2), rs.getString(3)}))
                .list().forEach(e -> all.put(e.getKey(), e.getValue()));
        String[] me = all.get(actor);
        if (me == null || !PlatformRole.valueOf(me[0]).allows("staff.manage") || !me[1].equals("ACTIVE")) {
            throw YuzplusException.forbidden("auth.forbidden");
        }
        return all;
    }

    /**
     * Egasi hisobi (muhitdagi asosiy Egasi yoki qachondir «Egasi» boʻlgan xodim — {@code ever_owner}, doimiy) — 2FA va parolni
     * boshqa xodim tiklay olmaydi: tiklash havolasi soʻrovchiga qaytadi, parol esa shu odamning ERP hisobi bilan umumiy.
     * Bunday hisob faqat texnik yordam orqali tiklanadi. Chaqiruvchi {@link #lockAll} bilan qatorlarni qulflagan boʻlishi shart —
     * parallel rol oʻzgarishi qulf ostida koʻrinadi. {@code p}/{@code a} taxalluslari va {@code :owner} parametri kerak.
     */
    static final String RESET_LOCKED_SQL = "(p.ever_owner OR p.role = 'OWNER' OR a.login = :owner)";

    private void guardOwnerAccount(long accountId) {
        boolean owner = jdbc.sql("SELECT " + RESET_LOCKED_SQL
                        + " FROM platform.account a JOIN platform.platform_admin p ON p.account_id = a.id WHERE a.id = :a")
                .param("owner", admins.ownerLogin()).param("a", accountId)
                .query(Boolean.class).optional().orElse(false);
        if (owner) {
            throw YuzplusException.forbidden("platform.staff.ownerReset");
        }
    }

    private static boolean isActiveOwner(String[] row) {
        return row[0].equals("OWNER") && row[1].equals("ACTIVE");
    }

    private static long activeOwners(Map<Long, String[]> all) {
        return all.values().stream().filter(PlatformStaffController::isActiveOwner).count();
    }

    private int endSessions(long accountId, Long sessionId, String reason) {
        return jdbc.sql("""
                UPDATE platform.platform_admin_session SET ended_at = now(), end_reason = :r
                WHERE account_id = :a AND ended_at IS NULL AND (CAST(:s AS BIGINT) IS NULL OR id = :s)""")
                .param("r", reason).param("a", accountId).param("s", sessionId).update();
    }

    private static Instant instant(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        java.sql.Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}
