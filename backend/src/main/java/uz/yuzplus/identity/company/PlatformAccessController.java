package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.identity.security.PasswordPolicy;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * SA1-3: kirishdan oldingi super admin oqimlari (design/superadmin «Kirish va 2FA») — taklif havolasi boʻyicha birinchi kirish
 * (parol → telefon ilovasini ulash → zaxira kodlar), parolni tiklash havolasi (1 soat), «Parolni unutdim» soʻrovi.
 * Havola tokenlari bazada faqat SHA-256 xeshi; har biri bir martalik.
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformAccessController {

    /** Platforma xodimi paroli — kamida 12 belgi (kompaniya sozlamasidan qatʼi nazar). */
    static final int PASSWORD_MIN = PasswordPolicy.PLATFORM_MIN;

    record InviteInfo(String email, String fullName, PlatformRole role, Instant expiresAt) {}

    record AcceptInvite(@NotBlank @Size(max = 128) String password) {}

    record Accepted(@Schema(description = "Yangi «100+ ID» logini (kirishda email ham ishlaydi)") String login,
            PlatformController.PlatformLoginResult setup) {}

    record Forgot(@NotBlank @Size(max = 254) String email) {}

    record NewPassword(@NotBlank @Size(max = 128) String password) {}

    record ChangeOwnPassword(@NotBlank @Size(max = 128) String currentPassword, @NotBlank @Size(max = 128) String newPassword,
            @NotBlank @Size(max = 16) @Schema(description = "Telefon ilovasidagi joriy kod") String code) {}

    private final PlatformAdmins admins;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final java.time.Clock clock;

    PlatformAccessController(PlatformAdmins admins, JdbcClient jdbc, TransactionTemplate tx, PasswordEncoder encoder, PasswordPolicy policy,
            java.time.Clock clock) {
        this.clock = clock;
        this.admins = admins;
        this.jdbc = jdbc;
        this.tx = tx;
        this.encoder = encoder;
        this.policy = policy;
    }

    @GetMapping("/invite/{token}")
    @PreAuthorize("permitAll()")
    @Operation(summary = "SA1-3: taklif havolasi", description = "Notoʻgʻri/ishlatilgan/bekor qilingan — 404, muddati oʻtgan — 409.")
    InviteInfo invite(@PathVariable String token, HttpServletRequest request) {
        admins.throttle("invite", request.getRemoteAddr(), null, 30, 0);
        record Row(String email, String fullName, PlatformRole role, Instant expiresAt, boolean expired) {}
        Row r = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT email, full_name, role, expires_at, expires_at <= now() FROM platform.platform_invite
                        WHERE token_hash = :h AND used_at IS NULL AND revoked_at IS NULL""").param("h", hash(token))
                .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), PlatformRole.valueOf(rs.getString(3)),
                        rs.getTimestamp(4).toInstant(), rs.getBoolean(5)))
                .optional().orElseThrow(() -> YuzplusException.notFound("platform.invite.invalid")));
        if (r.expired()) {
            throw YuzplusException.conflict("platform.invite.expired");
        }
        return new InviteInfo(r.email(), r.fullName(), r.role(), r.expiresAt());
    }

    @PostMapping("/invite/{token}/accept")
    @PreAuthorize("permitAll()")
    @Operation(summary = "SA1-3: taklifni qabul qilish", description = "Parol oʻrnatiladi, hisob va platforma xodimi yaratiladi, havola yaroqsiz boʻladi. "
            + "Javob — SETUP: telefon ilovasini ulash (/totp/confirm), soʻng zaxira kodlar.")
    Accepted accept(@PathVariable String token, @Valid @RequestBody AcceptInvite body, HttpServletRequest request) {
        if (!admins.configured()) {
            throw YuzplusException.conflict("platform.keyMissing");
        }
        admins.throttle("invite", request.getRemoteAddr(), null, 30, 0);
        record Created(long accountId, String login, String email, String passwordHash) {}
        Created c = TenantContext.callPlatform(() -> tx.execute(st -> {
            record Inv(long id, String email, String fullName, String phone, String role, long invitedBy, boolean expired) {}
            Inv inv = jdbc.sql("""
                            SELECT id, email, full_name, phone, role, invited_by, expires_at <= now() FROM platform.platform_invite
                            WHERE token_hash = :h AND used_at IS NULL AND revoked_at IS NULL FOR UPDATE""").param("h", hash(token))
                    .query((rs, n) -> new Inv(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getLong(6), rs.getBoolean(7)))
                    .optional().orElseThrow(() -> YuzplusException.notFound("platform.invite.invalid"));
            if (inv.expired()) {
                throw YuzplusException.conflict("platform.invite.expired");
            }
            boolean taken = jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.platform_admin WHERE lower(email) = :e)")
                    .param("e", inv.email()).query(Boolean.class).single();
            if (taken) {
                throw YuzplusException.conflict("platform.staff.emailTaken");
            }
            String login = freeLogin(inv.email());
            checkPassword(body.password(), login, inv.email());
            String passwordHash = encoder.encode(body.password());
            long accountId;
            try {
                accountId = jdbc.sql("""
                    INSERT INTO platform.account (login, phone, password_hash, must_change_password) VALUES (:l, :p, :h, false) RETURNING id""")
                    .param("l", login).param("p", inv.phone()).param("h", passwordHash).query(Long.class).single();
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw YuzplusException.conflict("employee.loginTaken", login); // bir vaqtda shu login band qilindi — qayta urinish yetarli
            }
            jdbc.sql("""
                    INSERT INTO platform.platform_admin (account_id, role, full_name, email, phone, invited_by)
                    VALUES (:a, :r, :n, :e, :p, :b)""")
                    .param("a", accountId).param("r", inv.role()).param("n", inv.fullName()).param("e", inv.email())
                    .param("p", inv.phone()).param("b", inv.invitedBy()).update();
            jdbc.sql("UPDATE platform.platform_invite SET used_at = now(), account_id = :a WHERE id = :i")
                    .param("a", accountId).param("i", inv.id()).update();
            return new Created(accountId, login, inv.email(), passwordHash);
        }));
        admins.audit(c.accountId(), "platform.staffInviteAccept", null, Map.of("email", c.email()), request.getRemoteAddr());
        String fresh = admins.newSecret();
        // shu brauzerdagi boshqa platforma seansi (masalan Egasi havolani oʻzida ochgan) yangi xodimga oʻtib ketmasin
        var existing = request.getSession(false);
        if (existing != null) {
            admins.endSession(existing);
            existing.removeAttribute(PlatformAdmins.SESSION_ATTR);
            request.changeSessionId();
        }
        request.getSession(true).setAttribute(PlatformAdmins.PENDING_ATTR,
                PendingTotp.start(c.accountId(), fresh, c.passwordHash(), java.time.Instant.now()).encode());
        request.getSession().removeAttribute(PlatformAdmins.PENDING_ATTR + ".tries");
        return new Accepted(c.login(), new PlatformController.PlatformLoginResult(PlatformController.LoginStatus.SETUP,
                Totp.uri("100+", c.email(), fresh), fresh));
    }

    @PostMapping("/password/forgot")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "SA1-3: parolni unutdim", description = "Har doim 204 (email borligi oshkor qilinmaydi). Soʻrov auditga yoziladi — "
            + "pochta xizmati ulanmaguncha havolani Egasi xodim panelidan yaratadi.")
    void forgot(@Valid @RequestBody Forgot body, HttpServletRequest request) {
        String email = body.email().strip().toLowerCase(Locale.ROOT);
        admins.throttle("forgot", request.getRemoteAddr(), email, 10, 3);
        Long account = TenantContext.callPlatform(() -> jdbc.sql("""
                SELECT p.account_id FROM platform.platform_admin p WHERE lower(p.email) = :e AND p.status = 'ACTIVE'""")
                .param("e", email).query(Long.class).optional().orElse(null));
        if (account != null) {
            admins.audit(account, "platform.passwordForgot", null, Map.of(), request.getRemoteAddr());
        }
    }

    @PostMapping("/password/reset/{token}")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "SA1-3: yangi parol (tiklash havolasi boʻyicha)", description = "Havola 1 soat, bir martalik; barcha seanslar tugaydi. "
            + "«100+ ID» paroli — hisob bogʻlangan kompaniyalarda ham shu parol.")
    void reset(@PathVariable String token, @Valid @RequestBody NewPassword body, HttpServletRequest request) {
        admins.throttle("reset", request.getRemoteAddr(), null, 30, 0);
        long accountId = TenantContext.callPlatform(() -> tx.execute(st -> {
            record Rst(long id, long accountId, boolean expired, String login, String email) {}
            // faqat faol xodim va faol hisob (bloklangan xodimning havolasi ishlamaydi); havola berilgandan keyin Egasi boʻlgan
            // hisob uchun ham ishlamaydi (Egasi hisobini boshqa xodim tiklay olmaydi; shart ishlatilishda qayta tekshiriladi, Egasi berilganda P26 trigger havolani bekor qiladi)
            Rst r = jdbc.sql("""
                            SELECT r.id, r.account_id, r.expires_at <= now(), a.login, p.email FROM platform.platform_password_reset r
                            JOIN platform.account a ON a.id = r.account_id
                            JOIN platform.platform_admin p ON p.account_id = r.account_id
                            WHERE r.token_hash = :h AND r.used_at IS NULL AND r.revoked_at IS NULL
                              AND a.status = 'ACTIVE' AND p.status = 'ACTIVE' AND NOT %s FOR UPDATE OF r"""
                            .formatted(PlatformStaffController.RESET_LOCKED_SQL))
                    .param("h", hash(token)).param("owner", admins.ownerLogin())
                    .query((rs, n) -> new Rst(rs.getLong(1), rs.getLong(2), rs.getBoolean(3), rs.getString(4), rs.getString(5)))
                    .optional().orElseThrow(() -> YuzplusException.notFound("platform.reset.invalid"));
            if (r.expired()) {
                throw YuzplusException.conflict("platform.reset.expired");
            }
            checkPassword(body.password(), r.login(), r.email());
            jdbc.sql("UPDATE platform.account SET password_hash = :h, must_change_password = false, updated_at = now() WHERE id = :a")
                    .param("h", encoder.encode(body.password())).param("a", r.accountId()).update();
            jdbc.sql("UPDATE platform.platform_password_reset SET used_at = now() WHERE id = :i").param("i", r.id()).update();
            // kompaniyalardagi ochiq seanslar ham (parol hamma kompaniyada bitta)
            jdbc.sql("DELETE FROM platform.spring_session WHERE principal_name = :l").param("l", r.login()).update();
            jdbc.sql("SELECT platform.revoke_account_tokens(:a, 'REPLACED')").param("a", r.accountId()).query(Integer.class).single();
            jdbc.sql("""
                    UPDATE platform.platform_admin_session SET ended_at = now(), end_reason = 'ENDED'
                    WHERE account_id = :a AND ended_at IS NULL""").param("a", r.accountId()).update();
            return r.accountId();
        }));
        admins.audit(accountId, "platform.passwordReset", null, Map.of(), request.getRemoteAddr());
    }

    // ===== ichki =====

    @PostMapping("/password/change")
    @PreAuthorize("@platformAdmins.inSession()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Oʻz parolini almashtirish", description = "Joriy parol + telefon ilovasidagi kod. Shu seansdan boshqa barcha "
            + "super admin seanslari va kompaniyalardagi seanslar tugaydi. «100+ ID» paroli — hisob bogʻlangan kompaniyalarda ham shu parol.")
    void changeOwn(@Valid @RequestBody ChangeOwnPassword body, HttpServletRequest request) {
        long id = admins.currentAccountId();
        String ip = request.getRemoteAddr();
        admins.throttle("password-change", ip, "id:" + id, 30, 10);
        record Acc(String login, String hash, String secret, String email) {}
        Acc acc = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT a.login, a.password_hash, a.totp_secret, p.email FROM platform.account a
                        JOIN platform.platform_admin p ON p.account_id = a.id WHERE a.id = :a""")
                .param("a", id).query((rs, n) -> new Acc(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).single());
        Instant now = clock.instant();
        // yopiq hisob — parol ham tekshirilmaydi; javob notoʻgʻri parol/koddagi bilan bir xil
        if (admins.codeLocked(id, now)) {
            admins.audit(id, "platform.passwordChangeDenied", null, Map.of("reason", "locked"), ip);
            throw YuzplusException.unauthorized("platform.loginWrong");
        }
        // yangi parol siyosati — joriy parol/koddan mustaqil (hech narsani oshkor qilmaydi); kod behuda sarflanmasin
        if (body.newPassword().equals(body.currentPassword())) {
            throw YuzplusException.badRequest("auth.passwordSame");
        }
        checkPassword(body.newPassword(), acc.login(), acc.email());
        boolean passwordOk = encoder.matches(body.currentPassword(), acc.hash());
        boolean codeOk = passwordOk && acc.secret() != null
                && admins.useTotpStep(id, Totp.matchedStep(admins.decryptSecret(acc.secret()), body.code().strip(), now.getEpochSecond()));
        if (!codeOk) {
            // notoʻgʻri joriy parol ham, kod ham — bitta hisoblagich va bitta javob
            admins.codeFailed(id, now, ip);
            admins.audit(id, "platform.passwordChangeDenied", null, Map.of("reason", passwordOk ? "code" : "password"), ip);
            throw YuzplusException.unauthorized("platform.loginWrong");
        }
        String keep = admins.currentSessionHash();
        var session = request.getSession(false);
        String sessionId = session == null ? "" : session.getId();
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            // qulf bilan qayta tekshiruv: parallel almashtirish/bloklashda eski holat bilan yozilmasin
            boolean same = jdbc.sql("""
                            SELECT a.password_hash = :old AND a.status = 'ACTIVE' AND p.status = 'ACTIVE'
                            FROM platform.account a JOIN platform.platform_admin p ON p.account_id = a.id
                            WHERE a.id = :a FOR UPDATE OF a, p""")
                    .param("a", id).param("old", acc.hash()).query(Boolean.class).optional().orElse(false);
            if (!same) {
                throw YuzplusException.unauthorized("platform.loginWrong");
            }
            jdbc.sql("UPDATE platform.account SET password_hash = :h, must_change_password = false, updated_at = now() WHERE id = :a")
                    .param("h", encoder.encode(body.newPassword())).param("a", id).update();
            // ochiq tiklash havolalari endi kerak emas — bekor
            jdbc.sql("""
                    UPDATE platform.platform_password_reset SET revoked_at = now()
                    WHERE account_id = :a AND used_at IS NULL AND revoked_at IS NULL""").param("a", id).update();
            jdbc.sql("DELETE FROM platform.spring_session WHERE principal_name = :l AND session_id <> :s")
                    .param("l", acc.login()).param("s", sessionId).update();
            jdbc.sql("SELECT platform.revoke_account_tokens(:a, 'REPLACED')").param("a", id).query(Integer.class).single();
            jdbc.sql("""
                    UPDATE platform.platform_admin_session SET ended_at = now(), end_reason = 'ENDED'
                    WHERE account_id = :a AND ended_at IS NULL AND session_hash IS DISTINCT FROM CAST(:k AS text)""")
                    .param("a", id).param("k", keep).update();
            admins.audit(id, "platform.passwordChange", null, Map.of(), ip);
        }));
        if (session != null) {
            request.changeSessionId();
        }
    }

    private void checkPassword(String password, String login, String email) {
        if (password.length() < PASSWORD_MIN) {
            throw YuzplusException.badRequest("validation.password.min", String.valueOf(PASSWORD_MIN));
        }
        policy.check(password, login);
        if (email != null && password.strip().equalsIgnoreCase(email.strip())) {
            throw YuzplusException.badRequest("validation.password.common");
        }
    }

    /** Email boshidan «100+ ID» logini: kichik harf, ruxsat etilmagan belgi — nuqta; band boʻlsa — raqam qoʻshiladi. */
    private String freeLogin(String email) {
        String base = email.substring(0, email.indexOf('@')).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", ".");
        if (base.length() < 3) {
            base = base + "-xodim";
        }
        if (base.length() > 58) {
            base = base.substring(0, 58);
        }
        String candidate = base;
        for (int i = 2; exists(candidate); i++) {
            candidate = base + i;
        }
        return candidate;
    }

    private boolean exists(String login) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM platform.account WHERE login = :l) OR EXISTS (SELECT 1 FROM platform.reserved_login WHERE login = :l)""")
                .param("l", login).query(Boolean.class).single();
    }

    private static String hash(String token) {
        return PlatformAdmins.hex(PlatformAdmins.sha256(token == null ? "" : token.strip()));
    }
}
