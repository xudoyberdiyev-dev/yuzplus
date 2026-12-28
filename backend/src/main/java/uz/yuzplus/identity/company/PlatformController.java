package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.feature.Features;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantRoles;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * Super admin API (SA0-5, minimal): kirish (parol + telefon ilovasi kodi, birinchi marta — ilovaga ulash), kompaniyalar
 * roʻyxati (faqat umumiy holat — kompaniya ichidagi savdo, qarz, mijoz koʻrinmaydi), yangi kompaniya, toʻxtatish/yoqish.
 * Super admin sessiyasi kompaniya ichki API’siga kira olmaydi (u yerda kompaniya xodimi sifatida kirilmagan).
 */
@RestController
@RequestMapping("/api/platform")
@Tag(name = "platform", description = "Super admin")
class PlatformController {

    enum LoginStatus { OK, SETUP }

    record PlatformLogin(@NotBlank @Size(max = 254) String login, @NotBlank @Size(max = 128) String password,
            @Schema(nullable = true) @Size(max = 16) String code) {}

    record PlatformLoginResult(LoginStatus status,
            @Schema(nullable = true, description = "Faqat SETUP: ilovaga qoʻshish havolasi (bir marta)") String otpauthUri,
            @Schema(nullable = true, description = "Faqat SETUP: qoʻlda kiritish uchun sir") String secret,
            @Schema(nullable = true, description = "SA1-3: ilova ulanganda — 10 ta zaxira kod (faqat shu javobda, bir marta)") List<String> backupCodes,
            @Schema(nullable = true, description = "SA1-3: zaxira kod bilan kirilganda — qolgan kodlar soni") Long backupCodesLeft) {
        PlatformLoginResult(LoginStatus status, String otpauthUri, String secret) {
            this(status, otpauthUri, secret, null, null);
        }
    }

    record BackupRegenerate(@NotBlank String code) {}

    record BackupCodes(@Schema(description = "Yangi 10 ta kod — faqat shu javobda; eskilari endi ishlamaydi") List<String> codes) {}

    record TotpConfirm(@NotBlank @Size(max = 16) String code) {}

    record PlatformMe(String login,
            @Schema(nullable = true, description = "Toʻliq ism (menyu va avatar uchun); kiritilmagan boʻlsa — null") String fullName,
            @Schema(description = "SA1-2: platforma roli") PlatformRole role,
            @Schema(description = "SA1-2: roli ruxsatlari (masalan «staff.manage») — faqat koʻrinish uchun, tekshiruv serverda") List<String> permissions,
            @Schema(description = "SA1-3: ishlatilmagan zaxira kodlar soni (kam qolsa — ogohlantirish)") long backupCodesLeft,
            @Schema(description = "SA1-3: harakatsizlikda seans tugashi, daqiqa") int idleMinutes) {}

    record CompanyRow(long id, String name, @Schema(nullable = true) String tin, String industry, String status, Instant createdAt,
            long employees, @Schema(nullable = true) Instant lastActivity,
            @Schema(description = "SA2: tarif kodi (START, BUSINESS, CORPORATE …)") String tariff,
            @Schema(nullable = true, description = "SA2: sinov tugashi (faqat «Sinov» holatida)") Instant trialEndsAt,
            @Schema(nullable = true, description = "SA2: faol filiallar (kompaniya «xonasi»dan; oʻqib boʻlmasa — null)") Long branches,
            @Schema(nullable = true, description = "SA2: faol omborlar") Long warehouses,
            @Schema(nullable = true, description = "SA3-2: «Toʻlov kutilmoqda» — eng eski muddati oʻtgan ochiq hisob-fakturadan beri kun "
                    + "(14 da avto-toʻxtatish); qarz muddati oʻtmagan — null") Long paymentOverdueDays) {}

    record CompanyList(List<CompanyRow> companies,
            @Schema(description = "Ikkinchi qavat himoyasi (cheklangan baza foydalanuvchisi) yoqilganmi — oʻchiq boʻlsa ogohlantirish") boolean secondLayer) {}

    record NewCompany(@NotBlank String name, @Schema(nullable = true) String tin, @NotNull CompanyProvisioner.Industry industry,
            @NotBlank String directorName,
            @Schema(nullable = true, description = "SA2: tarif kodi; null — Korporativ") String tariff,
            @Schema(nullable = true, description = "SA2: sinov kuni, 14–30; null — 14") Integer trialDays,
            @Schema(nullable = true, description = "SA6-6b: ustada mijoz tanishtirilgan amaldagi hujjat versiyalari (GET /api/platform/legal/current) — "
                    + "kompaniya nomidan qabul qilinadi. Amaldagi versiya boʻlsa majburiy (yoʻq — 400, eskirgan — 409)") List<Long> legalAccepted) {}

    record CreatedCompany(long id, String directorLogin,
            @Schema(description = "Vaqtinchalik parol — faqat shu javobda, bir marta") String temporaryPassword) {}

    record PlatformAuditRow(long id, Instant occurredAt, @Schema(nullable = true) String actor, String action,
            @Schema(nullable = true) Long companyId, @Schema(nullable = true) String companyName,
            @Schema(nullable = true, description = "Tafsilot: «kalit=qiymat, …»") String details, @Schema(nullable = true) String ip,
            @Schema(description = "SA6-1: yaxlitlik belgisi — xesh qayta hisoblanganda mos va oldingi yozuvga bogʻlangan") boolean intact,
            @Schema(description = "SA6-2: natija — done (Bajarildi), denied (Rad etildi), failed (Muvaffaqiyatsiz — tizim nosozligi)",
                    allowableValues = {"done", "denied", "failed"}) String result) {}

    record AuditField(String key, String value) {}

    record PlatformAuditDetail(PlatformAuditRow row,
            @Schema(description = "Tafsilot kalitlari (alifbo tartibida; natija kaliti kirmaydi)") List<AuditField> fields,
            @Schema(nullable = true, description = "Qurilma — shu xodimning shu IP’dan ochiq seansi brauzeri (topilmasa — null)") String device,
            @Schema(nullable = true, description = "Xodim roli (tizim yozuvida — null)") String actorRole) {}

    record AuditIntegrity(@Schema(description = "Zanjirda uzilish topilmadi (xesh, bogʻlanish, seq va zanjir boshi mos)") boolean intact,
            @Schema(description = "Tekshirilgan yozuvlar soni") long checked,
            @Schema(nullable = true, description = "Birinchi buzilgan yozuv id (topilmasa — null)") Long brokenId,
            @Schema(description = "Oxirgi yozuv(lar) yetishmaydi — zanjir boshi saqlagan oxirgi yozuvga mos emas") boolean tailMissing,
            Instant checkedAt) {}

    record PlatformAuditPage(List<PlatformAuditRow> items,
            @Schema(nullable = true, description = "Keyingi sahifa uchun beforeId (yoʻq boʻlsa — oxiri)") Long nextBeforeId,
            @Schema(description = "SA6-2: filtr boʻyicha jami yozuvlar soni") long total) {}

    record CompanyCard(CompanyRow company, String schema, @Schema(nullable = true) String createdBy,
            @Schema(nullable = true, description = "Filiallar soni (kompaniya «xonasi»dan; oʻqib boʻlmasa — null)") Long branches,
            @Schema(nullable = true) Long activeBranches, List<PlatformAuditRow> recentAudit) {}

    record CompanyModuleRow(@Schema(description = "Modul kaliti, masalan «mod_marking»") String key, boolean enabled,
            @Schema(description = "false — «tez orada»: hali qurilmagan, yoqib boʻlmaydi") boolean available,
            @Schema(description = "SA2: kompaniya tarifiga kiritilganmi (false — yoqib boʻlmaydi, tarifni oshirish kerak)") boolean inTariff) {}

    record ModuleChange(@NotNull Boolean enabled) {}

    record CompanyTerm(@Schema(nullable = true, description = "Oʻrnatilgan atama; null — avtomatik (farmatsevtika moduli boʻyicha)",
            allowableValues = {"dori", "tovar", "mahsulot"}) String term,
            @Schema(description = "Amaldagi atama", allowableValues = {"dori", "tovar", "mahsulot"}) String effective) {}

    record TermChange(@Schema(nullable = true, description = "null — avtomatik", allowableValues = {"dori", "tovar", "mahsulot"}) String term) {}

    record StatusChange(@NotNull Status status,
            @Schema(nullable = true, description = "SA2-4: sabab (kartadan majburiy; auditga yoziladi)") @Size(max = 500) String reason) {
        enum Status { ACTIVE, SUSPENDED }
    }

    private final PlatformAdmins admins;
    private final PasswordEncoder encoder;
    private final CompanyProvisioner provisioner;
    private final JdbcClient jdbc;
    private final Tenants tenants;
    private final Clock clock;
    private final TenantRoles roles;
    private final Features features;
    private final TransactionTemplate tx;
    private final PlatformLegal legal;

    PlatformController(PlatformAdmins admins, PasswordEncoder encoder, CompanyProvisioner provisioner, JdbcClient jdbc, Tenants tenants,
            Clock clock, TenantRoles roles, Features features, TransactionTemplate tx, PlatformLegal legal) {
        this.legal = legal;
        this.features = features;
        this.tx = tx;
        this.roles = roles;
        this.admins = admins;
        this.encoder = encoder;
        this.provisioner = provisioner;
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.clock = clock;
        this.dummyHash = encoder.encode("yuzplus-platform-dummy");
    }

    private final String dummyHash;

    @PostMapping("/login")
    @PreAuthorize("permitAll()")
    @Operation(summary = "Super admin kirishi", description = "Login + parol + telefon ilovasi kodi. Birinchi marta — SETUP: ilovaga ulash.")
    PlatformLoginResult login(@Valid @RequestBody PlatformLogin body, HttpServletRequest request) {
        if (!admins.configured()) {
            throw YuzplusException.conflict("platform.keyMissing");
        }
        String login = body.login().strip().toLowerCase(java.util.Locale.ROOT);
        String ip = request.getRemoteAddr();
        admins.throttle("login", ip, null, 30, 0);
        var now = clock.instant();
        var found = admins.find(login);
        String key = PlatformAdmins.throttleKey(found, login, ip);
        Long accountId = found.map(PlatformAdmins.Admin::accountId).orElse(null);
        // ichki/proksi manzil (hamma uchun bir xil boʻlishi mumkin) — qulf yoʻq, faqat daqiqalik chastota
        boolean lockable = uz.yuzplus.identity.security.LoginIpThrottle.limited(ip);
        if (lockable) {
            admins.loginAcquire(key, now, accountId, ip);
        } else {
            admins.throttle("loginAccount", ip, key, 30, PlatformAdmins.LOGIN_PER_MINUTE);
        }
        // Login topilmasa ham parol tekshiruvi (javob vaqti bir xil)
        boolean passwordOk = encoder.matches(body.password(), found.map(PlatformAdmins.Admin::passwordHash).orElse(dummyHash));
        var admin = found.filter(a -> passwordOk).orElse(null);
        String secret = admin == null ? null : admins.secretOf(admin);
        if (admin != null && secret == null) {
            if (!admins.setupAllowed(admin)) {
                // ilovani ulashga ruxsat yoʻq — Egasi 2FA’ni qayta oʻrnatishi kerak; javob notoʻgʻri koddagidek
                admins.audit(admin.accountId(), "platform.totpSetupDenied", null, Map.of(), ip);
                loginFailed(lockable, key, now, accountId, ip);
                boolean withCode = body.code() != null && !body.code().isBlank();
                throw YuzplusException.unauthorized(withCode ? "platform.loginWrong" : "platform.codeWrong");
            }
            admins.loginSucceeded(key);
            String fresh = admins.newSecret();
            request.getSession(true).setAttribute(PlatformAdmins.PENDING_ATTR,
                    PendingTotp.start(admin.accountId(), fresh, admin.passwordHash(), now).encode());
            request.getSession().removeAttribute(PlatformAdmins.PENDING_ATTR + ".tries");
            return new PlatformLoginResult(LoginStatus.SETUP, Totp.uri("100+", login, fresh), fresh);
        }
        String code = body.code() == null ? "" : body.code().strip();
        if (code.isEmpty()) {
            // Kod bosqichiga — parol toʻgʻri-notoʻgʻriligi bildirilmaydi
            loginFailed(lockable, key, now, accountId, ip);
            throw YuzplusException.unauthorized("platform.codeWrong");
        }
        if (admin == null) {
            // kod bosqichidagi xato bilan bir xil ish hajmi (audit yozuvi) — javob vaqti parol toʻgʻriligini bildirmasin
            admins.audit(accountId, "platform.loginPasswordWrong", null, Map.of(), ip);
            loginFailed(lockable, key, now, accountId, ip);
            throw YuzplusException.unauthorized("platform.loginWrong");
        }
        if (admins.codeLocked(admin.accountId(), now)) {
            // hisobning kod bosqichi yopiq — kod tekshirilmaydi, javob notoʻgʻri koddagidek
            loginFailed(lockable, key, now, accountId, ip);
            throw YuzplusException.unauthorized("platform.loginWrong");
        }
        if (PlatformAdmins.looksLikeBackupCode(code)) {
            Long left = admins.useBackupCode(admin.accountId(), code).orElse(null);
            if (left == null) {
                admins.audit(admin.accountId(), "platform.loginBackupWrong", null, Map.of(), ip);
                admins.codeFailed(admin.accountId(), now, ip);
                loginFailed(lockable, key, now, accountId, ip);
                throw YuzplusException.unauthorized("platform.loginWrong");
            }
            admins.loginSucceeded(key);
            establish(request, admin.accountId());
            admins.audit(admin.accountId(), "platform.loginBackup", null, Map.of("left", left), ip);
            return new PlatformLoginResult(LoginStatus.OK, null, null, null, left);
        }
        if (!admins.useTotpStep(admin.accountId(), Totp.matchedStep(secret, code, now.getEpochSecond()))) {
            admins.audit(admin.accountId(), "platform.loginCodeWrong", null, Map.of(), ip);
            admins.codeFailed(admin.accountId(), now, ip);
            loginFailed(lockable, key, now, accountId, ip);
            throw YuzplusException.unauthorized("platform.loginWrong");
        }
        admins.loginSucceeded(key);
        establish(request, admin.accountId());
        return new PlatformLoginResult(LoginStatus.OK, null, null);
    }

    private void loginFailed(boolean lockable, String key, java.time.Instant now, Long accountId, String ip) {
        if (lockable) {
            admins.loginFailed(key, now, accountId, ip);
        }
        admins.noteLoginFailure(accountId, now, ip);
    }

    @PostMapping("/totp/confirm")
    @PreAuthorize("permitAll()")
    @Operation(summary = "Telefon ilovasini ulashni tasdiqlash", description = "Kirishdagi SETUP dan keyin ilova koʻrsatgan kod bilan.")
    PlatformLoginResult confirm(@Valid @RequestBody TotpConfirm body, HttpServletRequest request) {
        var session = request.getSession(false);
        var now = clock.instant();
        PendingTotp pending = PendingTotp.parse(session == null ? null : session.getAttribute(PlatformAdmins.PENDING_ATTR)).orElse(null);
        if (pending == null || pending.expired(now)) {
            if (session != null) {
                dropPending(session);
            }
            throw YuzplusException.unauthorized("auth.unauthorized");
        }
        long accountId = pending.accountId();
        String secret = pending.secret();
        admins.throttle("totpConfirm", request.getRemoteAddr(), "account:" + accountId, 30, 10);
        long step = Totp.matchedStep(secret, body.code(), now.getEpochSecond());
        if (step < 0) {
            int tries = session.getAttribute(PlatformAdmins.PENDING_ATTR + ".tries") instanceof Integer n ? n + 1 : 1;
            if (tries >= PlatformAdmins.TOTP_CONFIRM_MAX_ATTEMPTS) {
                // urinishlar tugadi — ulash qaytadan (kirish orqali) boshlanadi
                dropPending(session);
            } else {
                session.setAttribute(PlatformAdmins.PENDING_ATTR + ".tries", tries);
            }
            throw YuzplusException.unauthorized("platform.codeWrong");
        }
        dropPending(session);
        if (!admins.enroll(pending, step)) {
            admins.audit(accountId, "platform.totpSetupDenied", null, Map.of(), request.getRemoteAddr());
            throw YuzplusException.unauthorized("auth.unauthorized");
        }
        admins.audit(accountId, "platform.totpEnrolled", null, Map.of(), request.getRemoteAddr());
        List<String> codes = admins.newBackupCodes(accountId);
        establish(request, accountId);
        return new PlatformLoginResult(LoginStatus.OK, null, null, codes, null);
    }

    private static void dropPending(jakarta.servlet.http.HttpSession session) {
        session.removeAttribute(PlatformAdmins.PENDING_ATTR);
        session.removeAttribute(PlatformAdmins.PENDING_ATTR + ".tries");
    }

    @PostMapping("/backup-codes")
    @PreAuthorize("@platformAdmins.inSession()")
    @Operation(summary = "SA1-3: zaxira kodlarni qayta yaratish", description = "Telefon ilovasidagi joriy kod bilan tasdiqlanadi; eski kodlar ishlamay qoladi.")
    BackupCodes backupCodes(@Valid @RequestBody BackupRegenerate body, HttpServletRequest request) {
        long id = admins.currentAccountId();
        String secret = TenantContext.callPlatform(() -> jdbc.sql("SELECT totp_secret FROM platform.account WHERE id = :a").param("a", id)
                .query(String.class).optional().orElse(null));
        if (secret == null
                || !admins.useTotpStep(id, Totp.matchedStep(admins.decryptSecret(secret), body.code(), clock.instant().getEpochSecond()))) {
            throw YuzplusException.unauthorized("platform.codeWrong");
        }
        List<String> codes = admins.newBackupCodes(id);
        admins.audit(id, "platform.backupRegenerate", null, Map.of(), request.getRemoteAddr());
        return new BackupCodes(codes);
    }

    @GetMapping("/me")
    @PreAuthorize("@platformAdmins.inSession()")
    @Operation(summary = "Super admin")
    PlatformMe me() {
        long id = admins.currentAccountId();
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT a.login, p.role, NULLIF(btrim(p.full_name), '')
                        FROM platform.account a JOIN platform.platform_admin p ON p.account_id = a.id WHERE a.id = :a""")
                .param("a", id).query((rs, n) -> {
                    PlatformRole role = PlatformRole.valueOf(rs.getString(2));
                    return new PlatformMe(rs.getString(1), rs.getString(3), role, role.keys(), admins.backupCodesLeft(id), PlatformAdmins.IDLE_MINUTES);
                }).single());
    }

    @PostMapping("/logout")
    @PreAuthorize("permitAll()")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Super admin chiqishi")
    void logout(HttpServletRequest request) {
        var s = request.getSession(false);
        if (s != null) {
            admins.endSession(s);
            s.removeAttribute(PlatformAdmins.SESSION_ATTR);
        }
    }

    @GetMapping("/companies")
    @PreAuthorize("@platformAdmins.can('companies.view')")
    @Operation(summary = "Kompaniyalar", description = "Faqat umumiy holat: xodimlar soni (faol aʼzoliklar), oxirgi faollik. "
            + "SA-KARKAS: «sort» — ruxsat etilgan ustunlardan biri (name, tin, tariff, status, branches, users, lastActivity, createdAt), "
            + "«dir» — asc/desc; boʻsh qiymatlar doim oxirida. Nomaʼlum ustun — 400.")
    public CompanyList companies(
            @Parameter(schema = @Schema(allowableValues = {"name", "tin", "tariff", "status", "branches", "users", "lastActivity", "createdAt"}))
            @RequestParam(required = false) String sort,
            @Parameter(schema = @Schema(allowableValues = {"asc", "desc"})) @RequestParam(required = false) String dir) {
        companyOrder(sort, dir, Map.of()); // nomaʼlum ustun/yoʻnalish — 400, bazaga bormasdan
        record Raw(CompanyRow row, String schema, int tariffRank) {}
        boolean billing = admins.can(BILLING_VIEW);
        List<Raw> raw = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT c.id, c.name, c.tin, c.industry, c.status, c.created_at,
                               count(m.id) FILTER (WHERE m.status = 'ACTIVE'), max(m.last_used_at),
                               t.code, CASE WHEN c.status = 'TRIAL' THEN c.trial_ends_at END, c.schema_name,
                               t.sort_order, (SELECT CAST(:today AS date) - min(i.due_date) FROM platform.billing_invoice i
                                WHERE i.company_id = c.id AND i.due_date < CAST(:today AS date)
                                  AND NOT EXISTS (SELECT 1 FROM platform.billing_invoice_cancel x WHERE x.invoice_id = i.id)
                                  AND i.amount > coalesce((SELECT sum(a.amount) FROM platform.billing_allocation a WHERE a.invoice_id = i.id), 0))
                        FROM platform.company c JOIN platform.tariff t ON t.id = c.tariff_id
                        LEFT JOIN platform.membership m ON m.company_id = c.id
                        WHERE %s
                        GROUP BY c.id, t.code, t.sort_order ORDER BY c.id""".formatted(TechnicalCompany.VISIBLE))
                .param("today", LocalDate.now(clock.withZone(ZoneId.of("Asia/Tashkent"))))
                .query((rs, n) -> new Raw(new CompanyRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getTimestamp(6).toInstant(), rs.getLong(7), rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant(),
                        rs.getString(9), rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant(), null, null,
                        !billing || rs.getObject(13) == null ? null : rs.getLong(13)), rs.getString(11), rs.getInt(12)))
                .list());
        Map<String, Integer> tariffRank = new java.util.HashMap<>();
        raw.forEach(r -> tariffRank.put(r.row().tariff(), r.tariffRank()));
        Comparator<CompanyRow> order = companyOrder(sort, dir, tariffRank);
        List<CompanyRow> rows = raw.stream().map(r -> {
            CompanyRow c = r.row();
            long[] counts = usage(new Tenant(c.id(), r.schema()));
            return counts == null ? c : new CompanyRow(c.id(), c.name(), c.tin(), c.industry(), c.status(), c.createdAt(), c.employees(),
                    c.lastActivity(), c.tariff(), c.trialEndsAt(), counts[0], counts[1], c.paymentOverdueDays());
        }).sorted(order).toList();
        return new CompanyList(rows, roles.secondLayer());
    }

    /** «status» saralash tartibi — hayot yoʻli boʻyicha (Faol → Sinov → Toʻxtatilgan), alifbo emas; nomaʼlumi — oxirida. */
    static final Map<String, Integer> STATUS_ORDER = Map.of("ACTIVE", 0, "TRIAL", 1, "SUSPENDED", 2);

    /**
     * SA-KARKAS: roʻyxatni saralash ustunlari — faqat shu roʻyxat (whitelist); qiymati yoʻqlar doim oxirida, teng boʻlsa — id boʻyicha.
     * «tariff» — tarif darajasi ({@code platform.tariff.sort_order}: Start → Biznes → Korporativ), alifbo emas — {@link #companyOrder}.
     */
    private static final Map<String, Function<CompanyRow, Comparable<?>>> COMPANY_SORT = Map.of(
            "name", c -> c.name().toLowerCase(Locale.ROOT),
            "tin", c -> c.tin(),
            "tariff", c -> c.tariff(),
            "status", c -> STATUS_ORDER.getOrDefault(c.status(), Integer.MAX_VALUE),
            "branches", c -> c.branches(),
            "users", c -> c.employees(),
            "lastActivity", c -> c.lastActivity(),
            "createdAt", c -> c.createdAt());

    private record TariffKey(int rank, String code) implements Comparable<TariffKey> {
        @Override
        public int compareTo(TariffKey o) {
            int r = Integer.compare(rank, o.rank);
            return r != 0 ? r : code.compareTo(o.code);
        }
    }

    /** @param tariffRank tarif kodi → {@code sort_order}; roʻyxatda yoʻq kod — darajalilardan keyin (alifbo boʻyicha). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Comparator<CompanyRow> companyOrder(String sort, String dir, Map<String, Integer> tariffRank) {
        Comparator<CompanyRow> byId = Comparator.comparingLong(CompanyRow::id);
        if (sort == null || sort.isBlank()) {
            return byId;
        }
        Function<CompanyRow, Comparable<?>> key = "tariff".equals(sort)
                ? c -> c.tariff() == null ? null : new TariffKey(tariffRank.getOrDefault(c.tariff(), Integer.MAX_VALUE), c.tariff())
                : COMPANY_SORT.get(sort);
        if (key == null) {
            throw YuzplusException.badRequest("platform.sortUnknown");
        }
        boolean desc;
        if (dir == null || dir.isBlank() || "asc".equals(dir)) {
            desc = false;
        } else if ("desc".equals(dir)) {
            desc = true;
        } else {
            throw YuzplusException.badRequest("platform.sortUnknown");
        }
        Comparator<Comparable> natural = desc ? Comparator.<Comparable>reverseOrder() : Comparator.<Comparable>naturalOrder();
        Comparator<CompanyRow> main = Comparator.comparing(c -> (Comparable) key.apply(c), Comparator.nullsLast(natural));
        return main.thenComparing(byId);
    }

    @PostMapping("/companies")
    @PreAuthorize("@platformAdmins.can('companies.create')")
    @Operation(summary = "Yangi kompaniya", description = "Boʻsh «xona», Direktor logini va vaqtinchalik parol (bir marta koʻrsatiladi).")
    CreatedCompany create(@Valid @RequestBody NewCompany body, HttpServletRequest request) {
        long me = admins.currentAccountId();
        int trial = body.trialDays() == null ? CompanyProvisioner.DEFAULT_TRIAL_DAYS : body.trialDays();
        List<Long> accepted = legal.checkOnboarding(body.legalAccepted());
        // SA6-6b: audit va ustadagi qabul — kompaniya yaratishning oxirgi qadami, bitta platforma tranzaksiyasida; yiqilsa provisioner
        // kompaniyani ham orqaga qaytaradi (sxema/Flyway tranzaksiyaga sigʻmaydi — kompensatsiya). Yarim holat («kompaniya bor, qabul yoʻq») qolmaydi.
        var created = provisioner.create(body.name(), body.tin(), body.industry(), body.directorName(), me, body.tariff(), trial,
                c -> legal.acceptOnboarding(new Tenant(c.companyId(), c.schema()), c.directorLogin(), accepted, me, request.getRemoteAddr(),
                        request.getHeader("User-Agent"), () -> admins.audit(me, "platform.companyCreate", c.companyId(),
                                Map.of("name", body.name().strip(), "tariff", body.tariff() == null ? "CORPORATE" : body.tariff(), "trialDays", trial),
                                request.getRemoteAddr())));
        return new CreatedCompany(created.companyId(), created.directorLogin(), created.temporaryPassword());
    }

    @PostMapping("/companies/{id}/status")
    @PreAuthorize("@platformAdmins.can('companies.suspend')")
    @Operation(summary = "Kompaniyani toʻxtatish yoki yoqish", description = "1-kompaniyani toʻxtatib boʻlmaydi.")
    CompanyList status(@PathVariable long id, @Valid @RequestBody StatusChange body, HttpServletRequest request) {
        if (id == Tenant.DEFAULT.companyId() && body.status() == StatusChange.Status.SUSPENDED) {
            throw YuzplusException.conflict("platform.mainCompany");
        }
        if (body.status() != StatusChange.Status.SUSPENDED) {
            provisioner.checkResume(id);
        }
        String reason = body.reason() == null ? "" : body.reason().strip();
        long me = admins.currentAccountId();
        // holat va audit — bitta tranzaksiyada (audit yozilmasa holat ham oʻzgarmaydi)
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            // SA3-2: qoʻlda qayta yoqilsa (SUSPENDED → ACTIVE/TRIAL) — 14 kun avto-toʻxtatish imtiyozi (darhol qayta toʻxtatilmasin)
            int n = jdbc.sql("""
                    UPDATE platform.company SET status = :s, updated_at = now(), version = version + 1,
                        billing_suspend_not_before = CASE WHEN status = 'SUSPENDED' AND :s IN ('ACTIVE', 'TRIAL')
                            THEN greatest(billing_suspend_not_before, CAST(:grace AS date)) ELSE billing_suspend_not_before END
                    WHERE id = :c AND NOT technical""")
                    .param("s", body.status().name()).param("c", id)
                    .param("grace", LocalDate.now(clock.withZone(PlatformBilling.TASHKENT)).plusDays(BillingDebtors.SUSPEND_GRACE_DAYS))
                    .update();
            if (n == 0) {
                throw YuzplusException.notFound("error.notFound");
            }
            admins.audit(me, "platform.companyStatus", id,
                    reason.isEmpty() ? Map.of("status", body.status().name()) : Map.of("status", body.status().name(), "reason", reason),
                    request.getRemoteAddr());
        }));
        tenants.invalidate();
        return companies(null, null);
    }

    @GetMapping("/companies/{id}")
    @PreAuthorize("@platformAdmins.can('companies.view')")
    @Operation(summary = "Kompaniya kartasi", description = "Umumiy holat: xodimlar, filiallar, oxirgi faollik, platforma amallari. "
            + "Savdo, qarz, mijoz maʼlumoti yoʻq.")
    CompanyCard company(@PathVariable long id) {
        CompanyRow row = companies(null, null).companies().stream().filter(c -> c.id() == id).findFirst()
                .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        record Meta(String schema, String createdBy) {}
        Meta meta = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT c.schema_name, a.login FROM platform.company c LEFT JOIN platform.account a ON a.id = c.created_by
                        WHERE c.id = :c""").param("c", id)
                .query((rs, n) -> new Meta(rs.getString(1), rs.getString(2))).single());
        Long branches = null;
        Long active = null;
        try {
            long[] counts = TenantContext.callAs(new Tenant(id, meta.schema()), () -> jdbc.sql(
                            "SELECT count(*), count(*) FILTER (WHERE active) FROM branch")
                    .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single());
            branches = counts[0];
            active = counts[1];
        } catch (RuntimeException e) {
            // kompaniya «xonasi» hali tayyor emas yoki oʻqib boʻlmadi — karta baribir ochiladi
        }
        return new CompanyCard(row, meta.schema(), meta.createdBy(), branches, active,
                // oxirgi amallar — faqat auditni koʻrish huquqi borlarga (boshqalarga boʻsh roʻyxat)
                admins.can(AUDIT_VIEW) ? auditRows(AuditFilter.company(id), null, 20, admins.can(BILLING_VIEW)) : List.of());
    }

    @GetMapping("/audit")
    @PreAuthorize("@platformAdmins.can('audit.view')")
    @Operation(summary = "Platforma auditi", description = "Super admin amallari, yangidan eskiga; beforeId — sahifalash. "
            + "SA6-1 filtrlari: q — amal, xodim logini, kompaniya nomi yoki tafsilot boʻyicha qidiruv; actions — amallar (vergul bilan); "
            + "from/to — sana oraligʻi (Toshkent, ikkalasi ham kiradi). SA6-2: results — natijalar (done,denied,failed); "
            + "accountId — xodim (0 — tizim, avtomatik harakatlar); companyId — kompaniya; total — filtr boʻyicha jami.")
    PlatformAuditPage audit(@RequestParam(required = false) Long beforeId,
            @RequestParam(required = false) Long companyId,
            @RequestParam(required = false) Long accountId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String actions,
            @RequestParam(required = false) String results,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        int size = Math.clamp(limit, 1, 200);
        AuditFilter f = new AuditFilter(null, companyId, accountId, blankToNull(q), blankToNull(actions), blankToNull(results), from, to);
        boolean billing = admins.can(BILLING_VIEW);
        List<PlatformAuditRow> rows = auditRows(f, beforeId, size + 1, billing);
        Long next = null;
        if (rows.size() > size) {
            rows = rows.subList(0, size);
            next = rows.get(size - 1).id();
        }
        return new PlatformAuditPage(List.copyOf(rows), next, auditCount(f, billing));
    }

    @GetMapping("/audit/{id}")
    @PreAuthorize("@platformAdmins.can('audit.view')")
    @Operation(summary = "SA6-2: audit yozuvi tafsiloti", description = "Yon panel: kim, IP, qurilma, obyekt, tafsilot kalitlari (oldin → keyin, sabab).")
    PlatformAuditDetail auditDetail(@PathVariable long id) {
        boolean billing = admins.can(BILLING_VIEW);
        List<PlatformAuditRow> rows = auditRows(new AuditFilter(id, null, null, null, null, null, null, null), null, 1, billing);
        if (rows.isEmpty()) {
            throw YuzplusException.notFound("platform.auditNotFound");
        }
        PlatformAuditRow row = rows.getFirst();
        boolean hidden = !billing && "platform.autoSuspend".equals(row.action());
        return TenantContext.callPlatform(() -> {
            List<AuditField> fields = hidden ? List.of() : jdbc.sql("""
                            SELECT e.key, e.value FROM platform.platform_audit p, jsonb_each_text(p.details) e
                            WHERE p.id = :i AND e.key <> 'result' ORDER BY e.key""").param("i", id)
                    .query((rs, n) -> new AuditField(rs.getString(1), rs.getString(2))).list();
            // qurilma — shu xodimning shu IP’dan yozuv vaqtida ochiq boʻlgan (yoki oʻsha zahoti ochilgan) seansi brauzeri
            Map<String, Object> who = jdbc.sql("""
                            SELECT (SELECT s.user_agent FROM platform.platform_admin_session s
                                    WHERE s.account_id = p.account_id AND s.ip IS NOT DISTINCT FROM p.ip
                                      AND s.created_at <= p.occurred_at + INTERVAL '5 seconds'
                                      AND (s.ended_at IS NULL OR s.ended_at >= p.occurred_at)
                                    ORDER BY s.created_at DESC LIMIT 1) AS device,
                                   (SELECT r.role FROM platform.platform_admin r WHERE r.account_id = p.account_id) AS role
                            FROM platform.platform_audit p WHERE p.id = :i""").param("i", id)
                    .query().singleRow();
            return new PlatformAuditDetail(row, fields, (String) who.get("device"), (String) who.get("role"));
        });
    }

    @GetMapping("/audit/integrity")
    @PreAuthorize("@platformAdmins.can('audit.view')")
    @Operation(summary = "SA6-1: audit zanjirini tekshirish",
            description = "Barcha yozuvlar xeshi qayta hisoblanadi (SHA-256) va oldingi yozuvga bogʻlanishi tekshiriladi.")
    AuditIntegrity auditIntegrity() {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT checked, broken_id, tail_ok FROM platform.audit_chain_break()")
                .query((rs, n) -> {
                    Long broken = rs.getObject(2) == null ? null : rs.getLong(2);
                    boolean tailMissing = !rs.getBoolean(3);
                    return new AuditIntegrity(broken == null && !tailMissing, rs.getLong(1), broken, tailMissing, clock.instant());
                })
                .single());
    }

    /** id — bitta yozuv; accountId = 0 — tizim (xodimsiz) yozuvlari; actions/results — vergul bilan. */
    record AuditFilter(Long id, Long companyId, Long accountId, String q, String actions, String results, LocalDate from, LocalDate to) {
        static AuditFilter company(Long companyId) {
            return new AuditFilter(null, companyId, null, null, null, null, null, null);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** SA6-1: yozuv yaxlitligi (p — platform_audit taxallusi): xesh qayta hisoblanadi va oldingi yozuv xeshiga bogʻlanishi tekshiriladi. */
    static final String INTACT_SQL = """
            (p.hash = platform.audit_hash(p.seq, p.occurred_at, p.account_id, p.action, p.company_id, p.details, p.ip, p.prev_hash)
             AND p.prev_hash = coalesce((SELECT x.hash FROM platform.platform_audit x WHERE x.seq = p.seq - 1), repeat('0', 64)))""";

    /** Roʻyxatdagi tafsilot satri «kalit=qiymat, …» (natija kaliti — alohida ustunda). */
    static final String DETAILS_SQL =
            "(SELECT string_agg(e.key || '=' || e.value, ', ' ORDER BY e.key) FROM jsonb_each_text(p.details) e WHERE e.key <> 'result')";

    /** Hisob-kitob amallari (summalar bilan) — faqat {@code billing.view} egalariga. */
    static final List<String> BILLING_ACTIONS = List.of("platform.invoiceCreate", "platform.invoiceAuto", "platform.invoiceCancel",
            "platform.paymentManual", "platform.paymentRefund", "platform.billingExport");

    private static final String BILLING_VIEW = "billing.view";
    private static final String AUDIT_VIEW = "audit.view";

    private static final String AUDIT_FROM = """

            FROM platform.platform_audit p
            LEFT JOIN platform.account a ON a.id = p.account_id
            LEFT JOIN platform.company c ON c.id = p.company_id
            WHERE (CAST(:id AS BIGINT) IS NULL OR p.id = :id)
              AND (CAST(:c AS BIGINT) IS NULL OR p.company_id = :c)
              AND (CAST(:acc AS BIGINT) IS NULL OR (CAST(:acc AS BIGINT) = 0 AND p.account_id IS NULL) OR p.account_id = :acc)
              AND (CAST(:b AS BIGINT) IS NULL OR p.id < :b)
              AND (:billing OR p.action NOT IN (:billingActions))
              AND (CAST(:actions AS TEXT) IS NULL OR p.action = ANY (string_to_array(CAST(:actions AS TEXT), ',')))
              AND (CAST(:results AS TEXT) IS NULL OR p.result = ANY (string_to_array(CAST(:results AS TEXT), ',')))
              AND (CAST(:fromAt AS TIMESTAMPTZ) IS NULL OR p.occurred_at >= CAST(:fromAt AS TIMESTAMPTZ))
              AND (CAST(:toAt AS TIMESTAMPTZ) IS NULL OR p.occurred_at < CAST(:toAt AS TIMESTAMPTZ))
              AND (CAST(:like AS TEXT) IS NULL OR p.action ILIKE CAST(:like AS TEXT) OR a.login ILIKE CAST(:like AS TEXT)
                   OR c.name ILIKE CAST(:like AS TEXT)
                   OR ((:billing OR p.action <> 'platform.autoSuspend') AND p.details::text ILIKE CAST(:like AS TEXT)))""";

    /** Filtr parametrlari — roʻyxat, son va eksport uchun bitta qoida. */
    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, AuditFilter f, Long beforeId, boolean billing) {
        ZoneId tz = ZoneId.of("Asia/Tashkent");
        Instant fromAt = f.from() == null ? null : f.from().atStartOfDay(tz).toInstant();
        Instant toAt = f.to() == null ? null : f.to().plusDays(1).atStartOfDay(tz).toInstant();
        String like = f.q() == null ? null : "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return spec.param("id", f.id()).param("c", f.companyId()).param("acc", f.accountId()).param("b", beforeId)
                .param("billing", billing).param("billingActions", BILLING_ACTIONS)
                .param("actions", f.actions())
                .param("results", f.results())
                .param("fromAt", fromAt == null ? null : java.sql.Timestamp.from(fromAt))
                .param("toAt", toAt == null ? null : java.sql.Timestamp.from(toAt))
                .param("like", like);
    }

    /** SA6-2: filtr boʻyicha jami (sahifa «1–50 / N» va eksport chegarasi). */
    public long auditCount(AuditFilter f, boolean billing) {
        return TenantContext.callPlatform(() -> bind(jdbc.sql("SELECT count(*)" + AUDIT_FROM), f, null, billing).query(Long.class).single());
    }

    /** billing=false — hisob-kitob amallari chiqarilmaydi, avto-toʻxtatish tafsiloti (qarz summasi) — yashiriladi. */
    public List<PlatformAuditRow> auditRows(AuditFilter f, Long beforeId, int limit, boolean billing) {
        return TenantContext.callPlatform(() -> bind(jdbc.sql("""
                        SELECT p.id, p.occurred_at, a.login, p.action, p.company_id, c.name,
                               CASE WHEN :billing OR p.action <> 'platform.autoSuspend' THEN""" + " " + DETAILS_SQL + """
                         END,
                               p.ip,""" + INTACT_SQL + """
                        , p.result""" + AUDIT_FROM + """

                        ORDER BY p.id DESC LIMIT :l"""), f, beforeId, billing).param("l", limit)
                .query((rs, n) -> new PlatformAuditRow(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4),
                        rs.getObject(5) == null ? null : rs.getLong(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9),
                        rs.getString(10)))
                .list());
    }

    private void establish(HttpServletRequest request, long accountId) {
        PlatformAdmins.dropCompanyLogin(request.getSession(true));
        request.changeSessionId();
        request.getSession().setAttribute(PlatformAdmins.SESSION_ATTR, accountId);
        admins.startSession(accountId, request.getSession(), request.getRemoteAddr(), request.getHeader("User-Agent"));
        admins.audit(accountId, "platform.login", null, Map.of(), request.getRemoteAddr());
    }

    // ===== KS1: kompaniya modullari =====

    /** SA2: faol filiallar va omborlar soni; «xona» hali tayyor boʻlmasa — null (roʻyxat baribir ochiladi). */
    private long[] usage(Tenant tenant) {
        try {
            return TenantContext.callAs(tenant, () -> jdbc.sql(
                            "SELECT (SELECT count(*) FROM branch WHERE active), (SELECT count(*) FROM warehouse WHERE active)")
                    .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2)}).single());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Tenant tenantOf(long id) {
        String schema = TenantContext.callPlatform(() -> jdbc.sql("SELECT schema_name FROM platform.company WHERE id = :c AND NOT technical")
                .param("c", id).query(String.class).optional().orElse(null));
        if (schema == null) {
            throw YuzplusException.notFound("error.notFound");
        }
        return new Tenant(id, schema);
    }

    /** SA2: kompaniya tarifiga kiritilgan modul kalitlari. */
    private List<String> tariffModules(long companyId) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT unnest(t.modules) FROM platform.company c JOIN platform.tariff t ON t.id = c.tariff_id WHERE c.id = :c""")
                .param("c", companyId).query(String.class).list());
    }

    private List<CompanyModuleRow> moduleRows(Tenant tenant) {
        Map<String, Boolean> on = TenantContext.callAs(tenant, () -> jdbc.sql("SELECT key, enabled FROM company_feature WHERE left(key, 4) = 'mod_'")
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getBoolean(2))).list().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        List<String> tariff = tariffModules(tenant.companyId());
        return java.util.Arrays.stream(CompanyModule.values())
                .map(m -> new CompanyModuleRow(m.key(), m.available() && on.getOrDefault(m.key(), false), m.available(),
                        tariff.contains(m.key())))
                .toList();
    }

    @GetMapping("/companies/{id}/modules")
    @PreAuthorize("@platformAdmins.can('companies.view')")
    @Operation(summary = "KS1: kompaniya modullari", description = "Umumiy yadro — modul emas, doim bor. «Tez orada» modullar yoqilmaydi.")
    List<CompanyModuleRow> modules(@PathVariable long id) {
        return moduleRows(tenantOf(id));
    }

    // ===== KS3: kompaniya atamasi =====

    private CompanyTerm termOf(Tenant tenant) {
        return TenantContext.callAs(tenant, () -> new CompanyTerm(
                jdbc.sql("SELECT term FROM company").query(String.class).optional().orElse(null), features.term()));
    }

    @GetMapping("/companies/{id}/term")
    @PreAuthorize("@platformAdmins.can('companies.view')")
    @Operation(summary = "KS3: kompaniya atamasi", description = "«Dori» / «Tovar» / «Mahsulot» — ilova matnlarida.")
    CompanyTerm term(@PathVariable long id) {
        return termOf(tenantOf(id));
    }

    @PutMapping("/companies/{id}/term")
    @PreAuthorize("@platformAdmins.can('companies.modules')")
    @Operation(summary = "KS3: kompaniya atamasini oʻrnatish", description = "null — avtomatik. Platforma auditiga yoziladi.")
    CompanyTerm termSet(@PathVariable long id, @RequestBody TermChange body, HttpServletRequest request) {
        String value = body.term();
        if (value != null && !Features.TERMS.contains(value)) {
            throw YuzplusException.badRequest("company.termUnknown");
        }
        Tenant tenant = tenantOf(id);
        boolean changed = TenantContext.callAs(tenant, () -> jdbc.sql("UPDATE company SET term = CAST(:t AS text) WHERE term IS DISTINCT FROM CAST(:t AS text)")
                .param("t", value).update() > 0);
        if (changed) {
            admins.audit(admins.currentAccountId(), "platform.companyTerm", id, Map.of("term", value == null ? "auto" : value),
                    request.getRemoteAddr());
        }
        return termOf(tenant);
    }

    @PutMapping("/companies/{id}/modules/{key}")
    @PreAuthorize("@platformAdmins.can('companies.modules')")
    @Operation(summary = "KS1: modulni yoqish yoki oʻchirish", description = "Oʻchirilgan modulning maʼlumoti oʻchmaydi — faqat yashiriladi. "
            + "Platforma auditiga yoziladi.")
    List<CompanyModuleRow> moduleSet(@PathVariable long id, @PathVariable String key, @Valid @RequestBody ModuleChange body,
            HttpServletRequest request) {
        CompanyModule m = CompanyModule.byKey(key).orElseThrow(() -> YuzplusException.notFound("module.unknown"));
        Tenant tenant = tenantOf(id);
        boolean value = body.enabled();
        if (value && !m.available()) {
            throw YuzplusException.conflict("module.soon");
        }
        if (value && !tariffModules(id).contains(m.key())) {
            throw YuzplusException.conflict("module.notInTariff");
        }
        boolean changed = TenantContext.callAs(tenant, () -> {
            // KS1-2: markirovka bosqichidagi buyurtmalar bor ekan — modulni oʻchirib boʻlmaydi (ular toʻxtab qoladi)
            if (!value && m == CompanyModule.MARKING) {
                long busy = jdbc.sql("SELECT count(*) FROM sales_order WHERE status = 'MARKING'").query(Long.class).single();
                if (busy > 0) {
                    throw YuzplusException.conflict("module.markingBusy", busy);
                }
            }
            // Bitta soʻrov: qator faqat yangi yozilganda yoki qiymat haqiqatan oʻzgarganda qaytadi (parallel bosishda audit takrorlanmaydi)
            return !jdbc.sql("""
                    INSERT INTO company_feature (key, enabled, updated_at) VALUES (:k, :v, now())
                    ON CONFLICT (key) DO UPDATE SET enabled = EXCLUDED.enabled, updated_by = NULL, updated_at = now()
                    WHERE company_feature.enabled IS DISTINCT FROM EXCLUDED.enabled
                    RETURNING key""")
                    .param("k", m.key()).param("v", value).query(String.class).list().isEmpty();
        });
        if (changed) {
            admins.audit(admins.currentAccountId(), "platform.companyModule", id, Map.of("module", m.key(), "enabled", value),
                    request.getRemoteAddr());
        }
        return moduleRows(tenant);
    }
}
