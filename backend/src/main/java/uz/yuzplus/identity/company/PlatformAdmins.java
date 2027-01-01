package uz.yuzplus.identity.company;

import jakarta.servlet.http.HttpSession;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Super admin (SA0-5): kim platforma egasi, sessiya belgisi, TOTP sirini shifrlash, platforma auditi.
 *
 * <p>Egasi — {@code yuzplus.platform.owner-login} (env {@code YUZPLUS_PLATFORM_OWNER_LOGIN}) dagi «100+ ID»; birinchi
 * kirishda {@code platform.platform_admin} ga yoziladi. TOTP siri bazada AES-GCM bilan shifrlangan, kalit —
 * {@code YUZPLUS_PLATFORM_SECRET_KEY} (faqat env; berilmagan boʻlsa super admin kira olmaydi).
 */
@Component("platformAdmins")
public class PlatformAdmins implements org.springframework.boot.ApplicationRunner {

    static final String SESSION_ATTR = "YUZPLUS_PLATFORM_ADMIN";
    static final String PENDING_ATTR = "YUZPLUS_PLATFORM_TOTP_PENDING";
    /** SA1-2: seans kaliti (tasodifiy) — sessiya id siga bogʻlanmaydi (kompaniyaga kirishda id almashadi). Bazada faqat xeshi. */
    static final String KEY_ATTR = "YUZPLUS_PLATFORM_SESSION_KEY";
    /** SA1-3: harakatsizlik chegarasi — shundan keyin seans yaroqsiz (UI 1 daqiqa oldin ogohlantiradi). */
    static final int IDLE_MINUTES = 30;
    /** Seansning mutlaq umri — faol ishlatilsa ham shundan keyin qayta kirish (parol + 2FA) kerak. */
    static final int MAX_SESSION_HOURS = 12;
    /** Faol seans sharti ({@code x} — {@code platform_admin_session}). */
    static final String SESSION_ALIVE = "x.ended_at IS NULL AND x.last_seen_at > now() - interval '" + IDLE_MINUTES + " minutes'"
            + " AND x.created_at > now() - interval '" + MAX_SESSION_HOURS + " hours'";
    static final int BACKUP_CODES = 10;
    private static final String BACKUP_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

    record Admin(long accountId, String login, String passwordHash, String totpSecret) {}

    private final JdbcClient jdbc;
    private final String ownerLogin;
    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    private final uz.yuzplus.shared.web.RateLimits limits;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    PlatformAdmins(JdbcClient jdbc, @Value("${yuzplus.platform.owner-login:}") String ownerLogin,
            @Value("${yuzplus.platform.secret-key:}") String secretKey, uz.yuzplus.shared.web.RateLimits limits,
            org.springframework.transaction.support.TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.limits = limits;
        this.tx = tx;
        this.ownerLogin = ownerLogin == null ? "" : ownerLogin.strip().toLowerCase(java.util.Locale.ROOT);
        this.key = secretKey == null || secretKey.isBlank() ? null : sha256(secretKey);
    }

    /**
     * Ishga tushishda: Egasi logini platformaga ajratiladi (boshqa kompaniyada xodim boʻla olmaydi) va hisob mavjud boʻlsa —
     * {@code platform_admin} qatori yaratiladi (kirish maʼlumotlari kompaniya ichida tiklanmaydi).
     */
    @Override
    public void run(org.springframework.boot.ApplicationArguments args) {
        if (ownerLogin.isEmpty()) {
            return;
        }
        TenantContext.runPlatform(() -> {
            jdbc.sql("INSERT INTO platform.reserved_login (login) VALUES (:l) ON CONFLICT (login) DO NOTHING").param("l", ownerLogin).update();
            ensureOwnerRow();
        });
    }

    /** Egasi hisobi (faqat 1-kompaniya aʼzosi) → {@code platform_admin}. */
    private void ensureOwnerRow() {
        jdbc.sql("""
                INSERT INTO platform.platform_admin (account_id) SELECT a.id FROM platform.account a WHERE a.login = :l
                  AND EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = a.id AND m.company_id = 1)
                  AND NOT EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = a.id AND m.company_id <> 1)
                ON CONFLICT (account_id) DO NOTHING""").param("l", ownerLogin).update();
    }

    /** Sozlamadagi Egasi logini (kichik harf; berilmagan — boʻsh). */
    public String ownerLogin() {
        return ownerLogin;
    }

    boolean configured() {
        return key != null;
    }

    /** {@code @PreAuthorize("@platformAdmins.inSession()")} — super admin sessiyasi (2FA dan oʻtgan, seans tugatilmagan). */
    public boolean inSession() {
        return sessionRole().isPresent();
    }

    /** SA1-1: {@code @PreAuthorize("@platformAdmins.can('companies.create')")} — sessiya + rol ruxsati (har soʻrovda bazadan). */
    public boolean can(String permission) {
        return sessionRole().map(r -> r.allows(permission)).orElse(false);
    }

    /**
     * SA1-2: joriy soʻrov seansining roli — sessiyada xodim belgisi bor, seans {@code platform_admin_session} da ochiq
     * (tugatilgan/bloklangan/2FA qayta oʻrnatilgan seans darhol yaroqsiz), xodim va hisob faol. Oxirgi faollik — daqiqada bir marta.
     */
    private Optional<PlatformRole> sessionRole() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return Optional.empty();
        }
        HttpSession s = attrs.getRequest().getSession(false);
        Object id = s == null ? null : s.getAttribute(SESSION_ATTR);
        if (!(id instanceof Long accountId) || !(s.getAttribute(KEY_ATTR) instanceof String key)) {
            return Optional.empty();
        }
        String hash = hex(sha256(key));
        return TenantContext.callPlatform(() -> {
            Optional<String> role = jdbc.sql("""
                    SELECT p.role FROM platform.platform_admin_session x
                    JOIN platform.platform_admin p ON p.account_id = x.account_id
                    JOIN platform.account a ON a.id = p.account_id
                    WHERE x.session_hash = :h AND x.account_id = :a AND %s
                      AND p.status = 'ACTIVE' AND a.status = 'ACTIVE'""".formatted(SESSION_ALIVE)).param("h", hash).param("a", accountId)
                    .query(String.class).optional();
            role.ifPresent(r -> jdbc.sql("""
                    UPDATE platform.platform_admin_session SET last_seen_at = now()
                    WHERE session_hash = :h AND last_seen_at < now() - interval '1 minute'""").param("h", hash).update());
            return role.map(PlatformRole::valueOf);
        });
    }

    /** SA1-2: kirish (2FA dan keyin) — yangi seans kaliti sessiyaga, uning xeshi (IP, qurilma bilan) bazaga yoziladi. */
    void startSession(long accountId, HttpSession session, String ip, String userAgent) {
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        session.setAttribute(KEY_ATTR, key);
        String ua = userAgent == null || userAgent.isBlank() ? null : userAgent.strip();
        String device = ua != null && ua.length() > 160 ? ua.substring(0, 160) : ua;
        TenantContext.runPlatform(() -> jdbc.sql("""
                INSERT INTO platform.platform_admin_session (session_hash, account_id, ip, user_agent) VALUES (:h, :a, :ip, :ua)
                ON CONFLICT (session_hash) DO NOTHING""")
                .param("h", hex(sha256(key))).param("a", accountId).param("ip", ip).param("ua", device).update());
    }

    /** Chiqish — shu seans yopiladi. */
    void endSession(HttpSession session) {
        if (!(session.getAttribute(KEY_ATTR) instanceof String key)) {
            return;
        }
        session.removeAttribute(KEY_ATTR);
        TenantContext.runPlatform(() -> jdbc.sql("""
                UPDATE platform.platform_admin_session SET ended_at = now(), end_reason = 'LOGOUT'
                WHERE session_hash = :h AND ended_at IS NULL""").param("h", hex(sha256(key))).update());
    }

    /** Sessiya atributlaridan platforma (super admin) ga tegishlilari shu prefiks bilan boshlanadi. */
    static final String ATTR_PREFIX = "YUZPLUS_PLATFORM_";

    /**
     * Kompaniyaga (ERP) kirishda: shu brauzer sessiyasidagi platforma seansi yopiladi va platforma atributlari olib tashlanadi —
     * bitta sessiya hech qachon ikkala kirishni birga saqlamaydi.
     */
    public void detach(HttpSession session) {
        if (session == null) {
            return;
        }
        endSession(session);
        for (String name : java.util.Collections.list(session.getAttributeNames())) {
            if (name.startsWith(ATTR_PREFIX)) {
                session.removeAttribute(name);
            }
        }
    }

    /**
     * Platformaga kirishda: shu sessiyadagi kompaniya (ERP) kirishi va uning atributlari olib tashlanadi — {@link #ATTR_PREFIX}
     * bilan boshlanmagan <b>hamma</b> atribut: Spring Security konteksti ({@code SPRING_SECURITY_CONTEXT}), tanlangan kompaniya
     * ({@code YUZPLUS_COMPANY}), meros seans yoshi ({@code yuzplus.inheritedAgeMs}), ruxsatlar shtampi ({@code yuzplus.permStamp})
     * va boshqa ERP atributlari (CSRF tokeni cookie’da — sessiyada emas). Platforma atributlari ({@code YUZPLUS_PLATFORM_*}: kirish, kalit, kutilayotgan 2FA) qoladi.
     * Yangi platforma atributi qoʻshilsa — u albatta shu prefiks bilan nomlanishi shart, aks holda bu yerda oʻchib ketadi.
     */
    static void dropCompanyLogin(HttpSession session) {
        for (String name : java.util.Collections.list(session.getAttributeNames())) {
            if (!name.startsWith(ATTR_PREFIX)) {
                session.removeAttribute(name);
            }
        }
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    /** Joriy soʻrov seansining xeshi (xodim panelida «shu seans» belgisi uchun); sessiya yoʻq — null. */
    String currentSessionHash() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return null;
        }
        HttpSession s = attrs.getRequest().getSession(false);
        return s != null && s.getAttribute(KEY_ATTR) instanceof String key ? hex(sha256(key)) : null;
    }

    static String hex(byte[] b) {
        return java.util.HexFormat.of().formatHex(b);
    }

    long currentAccountId() {
        var attrs = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
        return (Long) attrs.getRequest().getSession().getAttribute(SESSION_ATTR);
    }

    Optional<Admin> find(String login) {
        return TenantContext.callPlatform(() -> {
            if (!ownerLogin.isEmpty() && ownerLogin.equals(login)) {
                ensureOwnerRow();
            }
            Optional<Admin> found = jdbc.sql("""
                    SELECT a.id, a.login, a.password_hash, a.totp_secret FROM platform.account a
                    JOIN platform.platform_admin p ON p.account_id = a.id
                    WHERE (a.login = :l OR lower(p.email) = :l) AND a.status = 'ACTIVE' AND p.status = 'ACTIVE'""")
                    .param("l", login)
                    .query((rs, n) -> new Admin(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                    .optional();
            // platforma hisobi 1-kompaniyadan boshqa kompaniyada ham aʼzo — kirish rad etiladi (egasi koʻrib chiqadi)
            if (found.isPresent() && jdbc.sql(
                    "SELECT EXISTS (SELECT 1 FROM platform.membership m WHERE m.account_id = :a AND m.company_id <> 1)")
                    .param("a", found.get().accountId()).query(Boolean.class).single()) {
                org.slf4j.LoggerFactory.getLogger(PlatformAdmins.class)
                        .error("Super admin kirishi rad etildi: hisob boshqa kompaniyada ham aʼzo (hisob {})", found.get().accountId());
                return Optional.<Admin>empty();
            }
            return found;
        });
    }

    /** SA1-3: yangi zaxira kodlar (eskilari oʻchadi) — faqat shu javobda koʻrsatiladi. */
    java.util.List<String> newBackupCodes(long accountId) {
        java.util.List<String> codes = new java.util.ArrayList<>();
        while (codes.size() < BACKUP_CODES) {
            StringBuilder b = new StringBuilder(9);
            for (int i = 0; i < 8; i++) {
                if (i == 4) {
                    b.append('-');
                }
                b.append(BACKUP_ALPHABET.charAt(random.nextInt(BACKUP_ALPHABET.length())));
            }
            if (!codes.contains(b.toString())) {
                codes.add(b.toString());
            }
        }
        // bitta tranzaksiya, hisob qatori qulflanadi — parallel qayta yaratishda ham faqat bitta 10 talik toʻplam qoladi
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            jdbc.sql("SELECT id FROM platform.account WHERE id = :a FOR UPDATE").param("a", accountId).query(Long.class).list();
            jdbc.sql("DELETE FROM platform.platform_backup_code WHERE account_id = :a").param("a", accountId).update();
            for (String c : codes) {
                jdbc.sql("INSERT INTO platform.platform_backup_code (account_id, code_hash) VALUES (:a, :h)")
                        .param("a", accountId).param("h", backupHash(c)).update();
            }
        }));
        return codes;
    }

    /** Zaxira kod formati: «XXXX-XXXX» (chiziqsiz va kichik harf ham qabul qilinadi). */
    static boolean looksLikeBackupCode(String code) {
        return code != null && code.strip().toUpperCase(java.util.Locale.ROOT).matches("[" + BACKUP_ALPHABET + "]{4}-?[" + BACKUP_ALPHABET + "]{4}");
    }

    /** Zaxira kodni ishlatish (bir martalik, parallel ikki soʻrovdan faqat bittasi oʻtadi); qolgan kodlar soni yoki boʻsh. */
    Optional<Long> useBackupCode(long accountId, String code) {
        String c = code.strip().toUpperCase(java.util.Locale.ROOT).replace("-", "");
        String normalized = c.substring(0, 4) + "-" + c.substring(4);
        return TenantContext.callPlatform(() -> {
            int n = jdbc.sql("""
                    UPDATE platform.platform_backup_code SET used_at = now()
                    WHERE account_id = :a AND code_hash = :h AND used_at IS NULL""")
                    .param("a", accountId).param("h", backupHash(normalized)).update();
            return n == 0 ? Optional.<Long>empty() : Optional.of(backupCodesLeft(accountId));
        });
    }

    long backupCodesLeft(long accountId) {
        return TenantContext.callPlatform(() -> jdbc.sql(
                "SELECT count(*) FROM platform.platform_backup_code WHERE account_id = :a AND used_at IS NULL")
                .param("a", accountId).query(Long.class).single());
    }

    private String backupHash(String code) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return hex(mac.doFinal(("backup:" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * SA1-3: kirishdan oldingi endpointlar chastotasi — tashqi IP boʻyicha (lokal/ichki manzillar chetda, XH-3 dagidek) va
     * kalit (login/email/token) boʻyicha, bir daqiqalik oyna. Oshsa — 429.
     */
    void throttle(String bucket, String ip, String key, int perIpPerMinute, int perKeyPerMinute) {
        boolean ok = (!uz.yuzplus.identity.security.LoginIpThrottle.limited(ip) || limits.tryAcquire("platform." + bucket + ".ip", ip, perIpPerMinute))
                && (key == null || limits.tryAcquire("platform." + bucket + ".key", key.strip().toLowerCase(java.util.Locale.ROOT), perKeyPerMinute));
        if (!ok) {
            throw new uz.yuzplus.shared.error.YuzplusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "error.tooManyRequests");
        }
    }

    /** Super admin kirishi: hisob va IP boʻyicha urinishlar (login, email, parol, kod — bitta hisoblagich). */
    static final int LOGIN_MAX_ATTEMPTS = 10;
    static final java.time.Duration LOGIN_LOCK = java.time.Duration.ofMinutes(15);

    /** Hisob (yoki notanish login) va IP juftligi — boshqa manzildan urinishlar Egasini yopib qoʻya olmaydi. */
    static String throttleKey(Optional<Admin> admin, String login, String ip) {
        String subject = admin.map(a -> "id:" + a.accountId()).orElseGet(() -> "login:" + login.strip().toLowerCase(java.util.Locale.ROOT));
        return uz.yuzplus.identity.security.ThrottleKeys.of("platform-login", subject, ip == null ? "" : ip);
    }

    /** Ichki manzildan: hisob (yoki login) va manzil boʻyicha daqiqasiga urinishlar (qulf oʻrniga). */
    static final int LOGIN_PER_MINUTE = 20;
    /** Hisob boʻyicha umumiy xatolar (1 soat ichida) — chegarada faqat ogohlantirish (qulf emas). */
    static final int LOGIN_ALERT_FAILURES = 50;

    /**
     * Har notoʻgʻri urinish (barcha manzillar) hisob boʻyicha sanaladi; {@value #LOGIN_ALERT_FAILURES} ga yetganda — audit va
     * jurnalda ogohlantirish. Hisob topilmasa ham bir xil yozuv bajariladi (javob vaqti bir xil).
     */
    void noteLoginFailure(Long accountId, java.time.Instant now, String ip) {
        String k = uz.yuzplus.identity.security.ThrottleKeys.of("platform-login-total", accountId == null ? "none" : "id:" + accountId);
        int failed = TenantContext.callPlatform(() -> jdbc.sql("""
                INSERT INTO platform.login_throttle AS t (login, failed_count, updated_at) VALUES (:k, 1, :now)
                ON CONFLICT (login) DO UPDATE SET
                    failed_count = CASE WHEN t.updated_at < :since THEN 1 ELSE t.failed_count + 1 END, updated_at = :now
                RETURNING failed_count""")
                .param("k", k).param("now", java.sql.Timestamp.from(now))
                .param("since", java.sql.Timestamp.from(now.minus(java.time.Duration.ofHours(1))))
                .query(Integer.class).single());
        if (accountId != null && failed == LOGIN_ALERT_FAILURES) {
            audit(accountId, "platform.loginManyFailures", null, Map.of("count", failed), ip);
            org.slf4j.LoggerFactory.getLogger(PlatformAdmins.class)
                    .warn("Super admin hisobiga koʻp notoʻgʻri kirish urinishi (hisob {}, {} ta / 1 soat)", accountId, failed);
        }
    }

    /** Ilovani ulash davomida tasdiqlash kodi urinishlari (bitta kutilayotgan sir uchun). */
    static final int TOTP_CONFIRM_MAX_ATTEMPTS = 5;

    /**
     * Telefon ilovasi ulanmagan hisobga kirishda ulash (SETUP) beriladimi: faqat (a) muhitdagi Egasi hisobi hali hech qachon
     * ulamagan boʻlsa (va parolni oʻzi oʻrnatgan — vaqtinchalik parol bilan emas), yoki (b) soʻnggi 48 soatda taklif qabul qilingan yoki Egasi 2FA’ni qayta oʻrnatgan va shundan keyin
     * ilova hali ulanmagan boʻlsa (bir martalik ruxsat).
     */
    boolean setupAllowed(Admin admin) {
        boolean owner = !ownerLogin.isEmpty() && ownerLogin.equals(admin.login());
        return TenantContext.callPlatform(() -> jdbc.sql("""
                WITH g AS (
                    SELECT max(t) AS at FROM (
                        SELECT i.used_at AS t FROM platform.platform_invite i WHERE i.account_id = :a AND i.used_at IS NOT NULL
                        UNION ALL
                        SELECT x.occurred_at FROM platform.platform_audit x
                        WHERE x.action = 'platform.staffTotpReset' AND x.details ->> 'account' = CAST(:a AS text)) s),
                e AS (SELECT max(occurred_at) AS at FROM platform.platform_audit WHERE account_id = :a AND action = 'platform.totpEnrolled')
                SELECT CASE
                    WHEN CAST(:owner AS boolean) AND e.at IS NULL
                        THEN NOT (SELECT a.must_change_password FROM platform.account a WHERE a.id = :a)
                    WHEN g.at IS NULL OR g.at <= now() - interval '48 hours' THEN false
                    ELSE e.at IS NULL OR e.at < g.at END
                FROM g, e""").param("a", admin.accountId()).param("owner", owner).query(Boolean.class).single());
    }

    /** Tekshiruvdan OLDIN urinishni atomik hisoblaydi; yopiq boʻlsa yoki chegaradan oshsa — 429. */
    void loginAcquire(String key, java.time.Instant now, Long accountId, String ip) {
        var until = TenantContext.callPlatform(() -> {
            var row = jdbc.sql("""
                    INSERT INTO platform.login_throttle AS t (login, failed_count, updated_at) VALUES (:k, 1, :now)
                    ON CONFLICT (login) DO UPDATE SET
                        failed_count = CASE WHEN t.locked_until > :now THEN t.failed_count ELSE t.failed_count + 1 END,
                        updated_at = :now
                    RETURNING failed_count, locked_until""")
                    .param("k", key).param("now", java.sql.Timestamp.from(now))
                    .query((rs, i) -> new Object[] {rs.getInt(1), rs.getTimestamp(2)})
                    .single();
            java.sql.Timestamp t = (java.sql.Timestamp) row[1];
            if (t != null && t.toInstant().isAfter(now)) {
                return t.toInstant();
            }
            if ((Integer) row[0] > LOGIN_MAX_ATTEMPTS) {
                locked(accountId, ip);
                return lockLogin(key, now);
            }
            return null;
        });
        if (until != null) {
            throw lockedError(until, now);
        }
    }

    /** Muvaffaqiyatsiz urinish: chegaraga yetsa — hisob yopiladi (auditga yoziladi). */
    void loginFailed(String key, java.time.Instant now, Long accountId, String ip) {
        Integer failed = TenantContext.callPlatform(() -> jdbc.sql("SELECT failed_count FROM platform.login_throttle WHERE login = :k")
                .param("k", key).query(Integer.class).optional().orElse(0));
        if (failed >= LOGIN_MAX_ATTEMPTS) {
            TenantContext.runPlatform(() -> lockLogin(key, now));
            locked(accountId, ip);
        }
    }

    private void locked(Long accountId, String ip) {
        audit(accountId, "platform.loginLocked", null, Map.of("minutes", LOGIN_LOCK.toMinutes()), ip);
        org.slf4j.LoggerFactory.getLogger(PlatformAdmins.class).warn("Super admin kirishi yopildi: koʻp notoʻgʻri urinish (hisob {})", accountId);
    }

    void loginSucceeded(String key) {
        TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.login_throttle WHERE login = :k").param("k", key).update());
    }

    /**
     * Kod bosqichi (parol toʻgʻri, kod/zaxira kod notoʻgʻri) — IP’siz, hisob boʻyicha umumiy hisoblagich: oxirgi xatodan
     * {@link #CODE_WINDOW} ichida {@value #CODE_MAX_FAILURES} ta xato — hisobning kod bosqichi {@link #CODE_LOCK} yopiq
     * (koʻp manzildan terib boʻlmasin). Muvaffaqiyatli kirish hisoblagichni nolga tushirmaydi.
     */
    static final int CODE_MAX_FAILURES = 30;
    static final java.time.Duration CODE_WINDOW = java.time.Duration.ofHours(1);
    static final java.time.Duration CODE_LOCK = java.time.Duration.ofHours(1);

    static String codeThrottleKey(long accountId) {
        return uz.yuzplus.identity.security.ThrottleKeys.of("platform-code", "id:" + accountId);
    }

    /** Hisobning kod bosqichi hozir yopiqmi. */
    boolean codeLocked(long accountId, java.time.Instant now) {
        return TenantContext.callPlatform(() -> jdbc.sql(
                        "SELECT EXISTS (SELECT 1 FROM platform.login_throttle WHERE login = :k AND locked_until > :now)")
                .param("k", codeThrottleKey(accountId)).param("now", java.sql.Timestamp.from(now))
                .query(Boolean.class).single());
    }

    /** Kod bosqichidagi xato: chegaraga yetsa — kod bosqichi yopiladi (auditga va jurnalga yoziladi). */
    void codeFailed(long accountId, java.time.Instant now, String ip) {
        String k = codeThrottleKey(accountId);
        boolean lockedNow = TenantContext.callPlatform(() -> {
            int failed = jdbc.sql("""
                    INSERT INTO platform.login_throttle AS t (login, failed_count, updated_at) VALUES (:k, 1, :now)
                    ON CONFLICT (login) DO UPDATE SET
                        failed_count = CASE WHEN t.updated_at < :since THEN 1 ELSE t.failed_count + 1 END,
                        updated_at = :now
                    RETURNING failed_count""")
                    .param("k", k).param("now", java.sql.Timestamp.from(now))
                    .param("since", java.sql.Timestamp.from(now.minus(CODE_WINDOW)))
                    .query(Integer.class).single();
            if (failed < CODE_MAX_FAILURES) {
                return false;
            }
            jdbc.sql("UPDATE platform.login_throttle SET failed_count = 0, locked_until = :u, updated_at = :now WHERE login = :k")
                    .param("k", k).param("u", java.sql.Timestamp.from(now.plus(CODE_LOCK))).param("now", java.sql.Timestamp.from(now))
                    .update();
            return true;
        });
        if (lockedNow) {
            audit(accountId, "platform.loginCodeLocked", null, Map.of("minutes", CODE_LOCK.toMinutes()), ip);
            org.slf4j.LoggerFactory.getLogger(PlatformAdmins.class)
                    .warn("Super admin kod bosqichi yopildi: koʻp notoʻgʻri kod (hisob {})", accountId);
        }
    }

    private java.time.Instant lockLogin(String key, java.time.Instant now) {
        java.time.Instant until = now.plus(LOGIN_LOCK);
        jdbc.sql("""
                INSERT INTO platform.login_throttle AS t (login, failed_count, locked_until, updated_at) VALUES (:k, 0, :u, :now)
                ON CONFLICT (login) DO UPDATE SET failed_count = 0, locked_until = :u, updated_at = :now""")
                .param("k", key).param("u", java.sql.Timestamp.from(until)).param("now", java.sql.Timestamp.from(now)).update();
        return until;
    }

    private static uz.yuzplus.shared.error.YuzplusException lockedError(java.time.Instant until, java.time.Instant now) {
        long minutes = Math.max(1, (java.time.Duration.between(now, until).toSeconds() + 59) / 60);
        return new uz.yuzplus.shared.error.YuzplusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "auth.locked", minutes);
    }

    String newSecret() {
        return Totp.newSecret(random);
    }

    /**
     * Telefon ilovasini ulash: xodim va hisob qatorlari qulflanib, faollik, ulash ruxsati va parol (ulash boshlangandagi) qayta
     * tekshiriladi; ilova allaqachon ulangan boʻlsa almashtirilmaydi. Shart bajarilmasa — {@code false}, hech narsa yozilmaydi.
     */
    boolean enroll(PendingTotp pending, long usedStep) {
        long id = pending.accountId();
        return Boolean.TRUE.equals(TenantContext.callPlatform(() -> tx.execute(st -> {
            // qulf tartibi — xodimlarni boshqarishdagidek: avval platform_admin, keyin account
            if (jdbc.sql("SELECT account_id FROM platform.platform_admin WHERE account_id = :a AND status = 'ACTIVE' FOR UPDATE")
                    .param("a", id).query(Long.class).optional().isEmpty()) {
                return false;
            }
            Optional<Admin> admin = jdbc.sql("""
                    SELECT id, login, password_hash, totp_secret FROM platform.account WHERE id = :a AND status = 'ACTIVE' FOR UPDATE""")
                    .param("a", id)
                    .query((rs, n) -> new Admin(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                    .optional();
            if (admin.isEmpty() || !pending.samePassword(admin.get().passwordHash()) || !setupAllowed(admin.get())) {
                return false;
            }
            return jdbc.sql("UPDATE platform.account SET totp_secret = :s, totp_last_step = :t WHERE id = :a AND totp_secret IS NULL")
                    .param("s", encrypt(pending.secret())).param("t", usedStep).param("a", id).update() == 1;
        })));
    }

    /** Ilova kodi qadami bir marta: shu yoki oldingi qadam ishlatilgan boʻlsa — false (parallel ikki soʻrovdan bittasi oʻtadi). */
    boolean useTotpStep(long accountId, long step) {
        return step >= 0 && TenantContext.callPlatform(() -> jdbc.sql("""
                UPDATE platform.account SET totp_last_step = :t WHERE id = :a AND (totp_last_step IS NULL OR totp_last_step < :t)""")
                .param("t", step).param("a", accountId).update()) == 1;
    }

    String decryptSecret(String stored) {
        return decrypt(stored);
    }

    String secretOf(Admin a) {
        return a.totpSecret() == null ? null : decrypt(a.totpSecret());
    }

    /** SA6-2: audit yozuvi natijasi (P21: {@code platform_audit.result} tafsilotdagi «result» kalitidan hisoblanadi). */
    enum AuditResult {
        DONE("done"), DENIED("denied"), FAILED("failed");

        final String code;

        AuditResult(String code) {
            this.code = code;
        }
    }

    /**
     * SA6-2: natija bilan — tafsilotga «result» kaliti qoʻshiladi (xesh ichida: natijani keyin oʻzgartirib boʻlmaydi). {@code DONE} —
     * kalitsiz (standart).
     */
    void audit(Long accountId, String action, Long companyId, Map<String, ?> details, String ip, AuditResult result) {
        if (result == AuditResult.DONE) {
            audit(accountId, action, companyId, details, ip);
            return;
        }
        Map<String, Object> withResult = new java.util.LinkedHashMap<>(details);
        withResult.put("result", result.code);
        audit(accountId, action, companyId, withResult, ip);
    }

    void audit(Long accountId, String action, Long companyId, Map<String, ?> details, String ip) {
        TenantContext.runPlatform(() -> jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, company_id, details, ip)
                VALUES (:a, :x, :c, CAST(:d AS jsonb), :ip)""")
                .param("a", accountId).param("x", action).param("c", companyId)
                .param("d", json(details)).param("ip", ip).update());
    }

    static String json(Map<String, ?> m) {
        StringBuilder sb = new StringBuilder("{");
        m.forEach((k, v) -> {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append('"');
            escape(sb, k);
            sb.append("\":\"");
            escape(sb, String.valueOf(v));
            sb.append('"');
        });
        return sb.append('}').toString();
    }

    /** JSON satri: qoʻshtirnoq, teskari chiziq va boshqaruv belgilari (TAB, yangi qator …) ekranlanadi; NUL tashlanadi (jsonb uni qabul qilmaydi). */
    static void escape(StringBuilder sb, String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') {
                sb.append('\\').append(ch);
            } else if (ch == 0) {
                continue;
            } else if (ch < 0x20) {
                sb.append(String.format("\\u%04x", (int) ch));
            } else {
                sb.append(ch);
            }
        }
    }

    private String encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return "v1:" + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private String decrypt(String stored) {
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(3));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("TOTP siri ochilmadi (kalit oʻzgarganmi?)", e);
        }
    }

    static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
