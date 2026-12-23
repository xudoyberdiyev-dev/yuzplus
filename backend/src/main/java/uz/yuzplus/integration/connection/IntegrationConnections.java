package uz.yuzplus.integration.connection;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.integration.connection.AslBelgisiClient.KeyCheck;
import uz.yuzplus.integration.connection.AslBelgisiClient.ProviderException;
import uz.yuzplus.integration.connection.IntegrationModels.BranchIntegrations;
import uz.yuzplus.integration.connection.IntegrationModels.ConnectionView;
import uz.yuzplus.integration.connection.IntegrationModels.IntegrationsView;
import uz.yuzplus.integration.connection.IntegrationModels.Provider;
import uz.yuzplus.integration.connection.IntegrationModels.Status;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.Texts;

/**
 * INT-0: filialning tashqi xizmatlarga ulanishi — kalitni shifrlab saqlash, tekshirish, uzish (har biri auditda).
 *
 * <p>Tashqi soʻrov tranzaksiyadan tashqarida (xizmat sekin boʻlsa ham bazadagi qulf ushlanmaydi); natija {@code version}
 * bilan yoziladi — tekshiruv paytida kalit almashtirilgan boʻlsa, eski natija yangi kalit ustiga yozilmaydi.
 * Kalitning ochiq matni faqat xotirada, faqat tekshiruv soʻrovi uchun.
 */
@Service
class IntegrationConnections {

    private static final Logger log = LoggerFactory.getLogger(IntegrationConnections.class);

    /** Kalit: faqat koʻrinadigan ASCII (HTTP sarlavhasiga xavfsiz), 8–512 belgi. */
    static final Pattern KEY_PATTERN = Pattern.compile("^[\\x21-\\x7E]{8,512}$");

    /** INT-1: kalit muddati tugashiga shuncha kun (yoki kamroq) qolganda ogohlantiriladi (INT-reja 3-boʻlim). */
    static final int EXPIRY_WARN_DAYS = 14;

    static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final AuditLog audit;
    private final IntegrationKeyVault vault;
    private final AslBelgisiClient aslBelgisi;
    private final Texts texts;
    private final Clock clock;
    private final CheckThrottle throttle;
    /**
     * INT-1: qatʼiy rejimga ruxsat. Standart — oʻchiq: {@code public/codes} javobida kod egasining STIR’i kelishi rasmiy hujjat
     * (PDF) bilan tasdiqlanmagan; egasi nomaʼlum kod «tekshirib boʻlmadi» boʻladi va qatʼiy rejim maʼnosiz boʻlib qoladi.
     * Oʻchiq boʻlsa yoqib boʻlmaydi va bazada yoqilgan qiymat ham hisobga olinmaydi.
     */
    private volatile boolean strictCodesAllowed;

    IntegrationConnections(JdbcClient jdbc, TransactionTemplate tx, AuditLog audit, IntegrationKeyVault vault, AslBelgisiClient aslBelgisi,
            Texts texts, Clock clock, @Value("${yuzplus.integration.check-interval-seconds:60}") long intervalSeconds,
            @Value("${yuzplus.integration.asl-belgisi.strict-codes-allowed:false}") boolean strictCodesAllowed) {
        this.strictCodesAllowed = strictCodesAllowed;
        this.jdbc = jdbc;
        this.tx = tx;
        this.audit = audit;
        this.vault = vault;
        this.aslBelgisi = aslBelgisi;
        this.texts = texts;
        this.clock = clock;
        this.throttle = new CheckThrottle(Duration.ofSeconds(intervalSeconds));
    }

    private record Branch(long id, String name, String tin) {}

    private record Row(long id, Status status, byte[] cipher, String last4, Instant expiresAt, Instant checkedAt, String error,
            String connectedBy, Instant connectedAt, long version, boolean strictCodes) {}

    // --- oʻqish ---

    IntegrationsView list(Actor actor, Long requestedBranch) {
        List<Branch> branches;
        if (requestedBranch != null) {
            branches = List.of(branch(actor, requestedBranch));
        } else if (actor.allBranches()) {
            branches = jdbc.sql("SELECT id, name, tin FROM branch WHERE active ORDER BY id")
                    .query((rs, i) -> new Branch(rs.getLong("id"), rs.getString("name"), rs.getString("tin"))).list();
        } else if (actor.branchId() != null) {
            branches = List.of(branch(actor, actor.branchId()));
        } else {
            branches = List.of();
        }
        List<BranchIntegrations> out = new ArrayList<>();
        for (Branch b : branches) {
            List<ConnectionView> views = new ArrayList<>();
            for (Provider p : Provider.values()) {
                views.add(view(p, row(b.id(), p)));
            }
            out.add(new BranchIntegrations(b.id(), b.name(), b.tin(), views));
        }
        return new IntegrationsView(vault.cipher().isPresent(), out, strictCodesAllowed);
    }

    private Branch branch(Actor actor, long branchId) {
        if (!actor.canAccessBranch(branchId)) {
            throw YuzplusException.forbidden("integration.branchForbidden");
        }
        return jdbc.sql("SELECT id, name, tin FROM branch WHERE id = :id AND active")
                .param("id", branchId)
                .query((rs, i) -> new Branch(rs.getLong("id"), rs.getString("name"), rs.getString("tin")))
                .optional()
                .orElseThrow(() -> YuzplusException.notFound("integration.branchNotFound"));
    }

    private Optional<Row> row(long branchId, Provider p) {
        return row(branchId, p, "");
    }

    private Optional<Row> rowForUpdate(long branchId, Provider p) {
        return row(branchId, p, " FOR UPDATE OF c");
    }

    private Optional<Row> row(long branchId, Provider p, String lock) {
        return jdbc.sql("""
                SELECT c.id, c.status, c.key_cipher, c.key_last4, c.key_expires_at, c.last_checked_at, c.last_error, e.full_name AS connected_by,
                       c.connected_at, c.version, c.strict_codes
                FROM integration_connection c LEFT JOIN employee e ON e.id = c.connected_by
                WHERE c.branch_id = :b AND c.provider = :p""" + lock)
                .param("b", branchId)
                .param("p", p.name())
                .query((rs, i) -> new Row(rs.getLong("id"), Status.valueOf(rs.getString("status")), rs.getBytes("key_cipher"),
                        rs.getString("key_last4"), instant(rs.getTimestamp("key_expires_at")), instant(rs.getTimestamp("last_checked_at")),
                        rs.getString("last_error"), rs.getString("connected_by"), instant(rs.getTimestamp("connected_at")), rs.getLong("version"),
                        rs.getBoolean("strict_codes")))
                .optional();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private ConnectionView view(Provider p, Optional<Row> row) {
        if (row.isEmpty()) {
            return new ConnectionView(p, p.available(), Status.NOT_CONNECTED, null, null, null, null, null, null, null, false, null, false);
        }
        Row r = row.get();
        String error = r.error() == null ? null : texts.find(r.error()).orElse(texts.get("integration.providerError"));
        Instant now = clock.instant();
        boolean hasKey = r.cipher() != null;
        Integer days = hasKey ? daysLeft(r.expiresAt(), now) : null;
        boolean soon = hasKey && expiringSoon(r.expiresAt(), now);
        return new ConnectionView(p, p.available(), r.status(), r.last4(), r.expiresAt(), r.checkedAt(), error, r.error(), r.connectedBy(),
                r.connectedAt(), r.strictCodes(), days, soon);
    }

    /** Muddat tugashiga necha kalendar kun qoldi (Toshkent kuni boʻyicha: 01.01.2027 − 22.12.2026 = 10); muddat nomaʼlum — null. */
    static Integer daysLeft(Instant expiresAt, Instant now) {
        if (expiresAt == null) {
            return null;
        }
        LocalDate end = LocalDate.ofInstant(expiresAt, TASHKENT);
        LocalDate today = LocalDate.ofInstant(now, TASHKENT);
        return Math.toIntExact(ChronoUnit.DAYS.between(today, end));
    }

    /** Hali tugamagan, lekin ≤ 14 kun qolgan. */
    static boolean expiringSoon(Instant expiresAt, Instant now) {
        Integer d = daysLeft(expiresAt, now);
        return d != null && expiresAt.isAfter(now) && d <= EXPIRY_WARN_DAYS;
    }

    // --- yozish ---

    ConnectionView connect(Actor actor, Provider p, long branchId, String rawKey) {
        requireAvailable(p);
        Branch b = branch(actor, branchId);
        String key = rawKey == null ? "" : rawKey.strip();
        if (!KEY_PATTERN.matcher(key).matches()) {
            throw YuzplusException.badRequest("integration.keyInvalid");
        }
        if (digits(b.tin()).isEmpty()) {
            throw YuzplusException.conflict("integration.branchTinMissing");
        }
        KeyCipher cipher = vault.cipher().orElseThrow(() -> YuzplusException.conflict("integration.masterKeyMissing"));
        requireNotThrottled(b, p);
        byte[] enc = cipher.encrypt(key, IntegrationKeyVault.aad(b.id(), p));
        String last4 = key.substring(key.length() - 4);
        tx.executeWithoutResult(s -> {
            Optional<Row> before = row(b.id(), p);
            jdbc.sql("""
                    INSERT INTO integration_connection (branch_id, provider, status, key_cipher, key_last4, key_expires_at, last_checked_at, last_error,
                                                        connected_by, connected_at, updated_by, updated_at)
                    VALUES (:b, :p, 'ERROR', :c, :l4, NULL, NULL, 'integration.notChecked', :e, now(), :e, now())
                    ON CONFLICT (branch_id, provider) DO UPDATE SET
                        status = 'ERROR', key_cipher = EXCLUDED.key_cipher, key_last4 = EXCLUDED.key_last4, key_expires_at = NULL,
                        last_checked_at = NULL, last_error = 'integration.notChecked', connected_by = EXCLUDED.connected_by, connected_at = now(),
                        updated_by = EXCLUDED.updated_by, updated_at = now(), version = integration_connection.version + 1""")
                    .param("b", b.id())
                    .param("p", p.name())
                    .param("c", enc)
                    .param("l4", last4)
                    .param("e", actor.employeeId())
                    .update();
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("provider", p.name());
            after.put("branchId", b.id());
            after.put("keyLast4", last4);
            audit.record(AuditEntry.of("integration.connect", "integration_connection", b.id() + ":" + p.name())
                    .change(before.map(r -> Map.<String, Object>of("keyLast4", String.valueOf(r.last4()), "status", r.status().name())).orElse(null),
                            after),
                    actor);
        });
        log.info("Integratsiya ulandi: filial {}, {} (•••• {})", b.id(), p, last4);
        return runCheck(actor, p, b);
    }

    ConnectionView disconnect(Actor actor, Provider p, long branchId) {
        Branch b = branch(actor, branchId);
        tx.executeWithoutResult(s -> {
            Optional<Row> before = row(b.id(), p);
            if (before.isEmpty() || before.get().status() == Status.NOT_CONNECTED) {
                return;
            }
            jdbc.sql("""
                    UPDATE integration_connection SET status = 'NOT_CONNECTED', key_cipher = NULL, key_last4 = NULL, key_expires_at = NULL,
                        last_checked_at = NULL, last_error = NULL, connected_by = NULL, connected_at = NULL, updated_by = :e, updated_at = now(),
                        version = version + 1
                    WHERE id = :id""")
                    .param("e", actor.employeeId())
                    .param("id", before.get().id())
                    .update();
            audit.record(AuditEntry.of("integration.disconnect", "integration_connection", b.id() + ":" + p.name())
                    .change(Map.of("keyLast4", String.valueOf(before.get().last4()), "status", before.get().status().name()),
                            Map.of("status", Status.NOT_CONNECTED.name())),
                    actor);
        });
        return view(p, row(b.id(), p));
    }

    /** «Ulanishni tekshirish»: tashqi xizmatga bitta soʻrov; xato boʻlsa holat ERROR + sabab — ERP ishlashda davom etadi. */
    ConnectionView check(Actor actor, Provider p, long branchId) {
        requireAvailable(p);
        Branch b = branch(actor, branchId);
        requireNotThrottled(b, p);
        return runCheck(actor, p, b);
    }

    /** Asl Belgisi cheklovi (100 / sutka): filial × provayder boʻyicha daqiqasiga 1 ta tekshiruv (ulash ham hisobga kiradi). */
    private static String throttleKey(Branch b, Provider p) {
        return TenantContext.effective().companyId() + ":" + b.id() + ":" + p.name();
    }

    /** Oldindan koʻrish (hisobdan sarflamaydi): yaqinda tashqi soʻrov ketgan boʻlsa — 429 va necha soniya kutish kerakligi. */
    private void requireNotThrottled(Branch b, Provider p) {
        throttle.retryAfter(throttleKey(b, p), clock.instant()).ifPresent(TooOften::raise);
    }

    /** Tashqi soʻrovdan bevosita oldin — faqat shu yerda hisobdan sarflanadi. */
    private void consumeThrottle(Branch b, Provider p) {
        Instant now = clock.instant();
        if (!throttle.tryAcquire(throttleKey(b, p), now)) {
            throttle.retryAfter(throttleKey(b, p), now).ifPresentOrElse(TooOften::raise, () -> TooOften.raise(Duration.ofSeconds(1)));
        }
    }

    private static final class TooOften {
        private TooOften() {}

        static void raise(Duration wait) {
            long seconds = Math.max(1, (wait.toMillis() + 999) / 1000);
            throw new YuzplusException(HttpStatus.TOO_MANY_REQUESTS, "integration.checkTooOften", String.valueOf(seconds));
        }
    }

    private ConnectionView runCheck(Actor actor, Provider p, Branch b) {
        Row r = row(b.id(), p).filter(x -> x.cipher() != null).orElseThrow(() -> YuzplusException.conflict("integration.notConnected"));
        KeyCipher cipher = vault.cipher().orElseThrow(() -> YuzplusException.conflict("integration.masterKeyMissing"));

        Status status;
        String error = null;
        Instant expires = r.expiresAt();
        try {
            String key;
            try {
                key = cipher.decrypt(r.cipher(), IntegrationKeyVault.aad(b.id(), p));
            } catch (IllegalStateException e) {
                throw new KeyUnreadable();
            }
            consumeThrottle(b, p);
            KeyCheck result;
            try {
                result = aslBelgisi.check(key);
            } catch (ProviderException e) {
                throw e;
            } catch (RuntimeException e) {
                // kutilmagan xato (sarlavha, javob shakli …) — 500 emas, holat ERROR; logda faqat turi, kalit yoʻq
                log.warn("Asl Belgisi tekshiruvida kutilmagan xato: filial {}, {}", b.id(), e.getClass().getName());
                throw new ProviderException("integration.providerError", null);
            }
            expires = result.expiresAt().orElse(null);
            if (digits(b.tin()).isEmpty()) {
                status = Status.ERROR;
                error = "integration.branchTinMissing";
            } else if (result.tin().map(IntegrationConnections::digits).filter(t -> !t.isEmpty()).isEmpty()) {
                // javobda STIR yoʻq — kalit kimniki ekanini bilmaymiz: «Ulangan» deb hisoblanmaydi
                status = Status.ERROR;
                error = "integration.tinUnknown";
            } else if (!digits(result.tin().get()).equals(digits(b.tin()))) {
                status = Status.ERROR;
                error = "integration.tinMismatch";
            } else if (expires != null && !expires.isAfter(clock.instant())) {
                status = Status.ERROR;
                error = "integration.keyExpired";
            } else {
                status = Status.CONNECTED;
            }
        } catch (ProviderException e) {
            status = Status.ERROR;
            error = e.code();
        } catch (KeyUnreadable e) {
            // master-kalit almashgan yoki qiymat buzilgan — kalitni qayta kiritish kerak
            log.warn("Integratsiya kaliti ochilmadi: filial {}, {}", b.id(), p);
            status = Status.ERROR;
            error = "integration.keyUnreadable";
        }
        Status finalStatus = status;
        String finalError = error;
        Instant finalExpires = expires;
        tx.executeWithoutResult(s -> {
            int n = jdbc.sql("""
                    UPDATE integration_connection SET status = :s, key_expires_at = :x, last_checked_at = now(), last_error = :err,
                        version = version + 1
                    WHERE id = :id AND version = :v""")
                    .param("s", finalStatus.name())
                    .param("x", finalExpires == null ? null : Timestamp.from(finalExpires))
                    .param("err", finalError)
                    .param("id", r.id())
                    .param("v", r.version())
                    .update();
            if (n == 0) {
                return; // shu orada kalit almashtirildi yoki uzildi — eski natija yozilmaydi
            }
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("status", finalStatus.name());
            if (finalError != null) {
                after.put("error", finalError);
            }
            audit.record(AuditEntry.of("integration.check", "integration_connection", b.id() + ":" + p.name()).change(null, after), actor);
        });
        if (error != null) {
            log.info("Integratsiya tekshiruvi: filial {}, {} — {}", b.id(), p, error);
        }
        return view(p, row(b.id(), p));
    }

    /**
     * INT-1: qatʼiy rejimni yoqish/oʻchirish — faqat Asl Belgisi, faqat ulangan yoki xato holatdagi ulanishda; auditda. Yoqish
     * konfiguratsiya bayrogʻi ({@code strict-codes-allowed}) bilan; oʻchirish har doim mumkin.
     */
    ConnectionView setStrictCodes(Actor actor, Provider p, long branchId, boolean enabled) {
        if (p != Provider.ASL_BELGISI) {
            throw YuzplusException.badRequest("integration.codes.strictUnsupported");
        }
        requireAvailable(p);
        if (enabled && !strictCodesAllowed) {
            throw YuzplusException.conflict("integration.codes.strictUnavailable");
        }
        Branch b = branch(actor, branchId);
        tx.executeWithoutResult(s -> {
            // FOR UPDATE: parallel oʻzgartirishda auditdagi «oldingi qiymat» toʻgʻri boʻlsin
            Row r = rowForUpdate(b.id(), p).filter(x -> x.status() != Status.NOT_CONNECTED)
                    .orElseThrow(() -> YuzplusException.conflict("integration.notConnected"));
            if (r.strictCodes() == enabled) {
                return;
            }
            jdbc.sql("UPDATE integration_connection SET strict_codes = :v, updated_by = :e, updated_at = now(), version = version + 1 WHERE id = :id")
                    .param("v", enabled)
                    .param("e", actor.employeeId())
                    .param("id", r.id())
                    .update();
            audit.record(AuditEntry.of("integration.strictCodes", "integration_connection", b.id() + ":" + p.name())
                    .change(Map.of("strictCodes", r.strictCodes()), Map.of("strictCodes", enabled)), actor);
        });
        return view(p, row(b.id(), p));
    }

    /** Sinov uchun: bayroqni vaqtincha almashtirish. */
    void strictCodesAllowed(boolean allowed) {
        this.strictCodesAllowed = allowed;
    }

    boolean strictCodesAllowed() {
        return strictCodesAllowed;
    }

    /**
     * INT-1: kod tekshiruvida Asl Belgisi kalitni rad etdi (401/403) — ulanish «Xato» ga oʻtadi (INT-0 «tekshirish» kabi).
     * {@code version} bilan: shu orada kalit almashtirilgan boʻlsa, yangi kalit ustiga yozilmaydi.
     */
    void markKeyRejected(Actor actor, UsableKey key, String error) {
        tx.executeWithoutResult(s -> {
            int n = jdbc.sql("""
                    UPDATE integration_connection SET status = 'ERROR', last_checked_at = now(), last_error = :err, version = version + 1
                    WHERE id = :id AND version = :v AND status = 'CONNECTED'""")
                    .param("err", error)
                    .param("id", key.connectionId())
                    .param("v", key.version())
                    .update();
            if (n == 0) {
                return;
            }
            audit.record(AuditEntry.of("integration.check", "integration_connection", key.branchId() + ":" + Provider.ASL_BELGISI.name())
                    .change(Map.of("status", Status.CONNECTED.name()), Map.of("status", Status.ERROR.name(), "error", error)), actor);
        });
        log.info("Integratsiya: filial {}, {} — kod tekshiruvida {}", key.branchId(), Provider.ASL_BELGISI, error);
    }

    /** INT-1: tekshiruv uchun ochilgan kalit. Ochiq matn faqat xotirada; {@code toString} uni koʻrsatmaydi. */
    record UsableKey(String key, String branchTin, boolean strictCodes, long connectionId, long version, long branchId) {
        @Override
        public String toString() {
            return "UsableKey[key=••••, branchTin=" + branchTin + ", strictCodes=" + strictCodes + ", connection=" + connectionId + "]";
        }
    }

    /** INT-1: qatʼiy rejim yoqilganmi (faqat «Ulangan» holatda — xizmat ishlamasa/kalit xato boʻlsa buyurtma toʻxtamaydi). */
    boolean strictActive(long branchId) {
        return strictCodesAllowed && row(branchId, Provider.ASL_BELGISI).filter(r -> r.status() == Status.CONNECTED && r.strictCodes()).isPresent();
    }

    /**
     * INT-1: filialning Asl Belgisi kaliti — faqat «Ulangan», muddati oʻtmagan va ochiladigan boʻlsa. Aks holda
     * {@link ProviderException} (sababi — foydalanuvchiga koʻrsatiladigan i18n kaliti).
     */
    UsableKey usableKey(long branchId) {
        Provider p = Provider.ASL_BELGISI;
        Row r = row(branchId, p).filter(x -> x.cipher() != null).orElseThrow(() -> new ProviderException("integration.notConnected", null));
        if (r.status() != Status.CONNECTED) {
            throw new ProviderException(r.error() == null ? "integration.notConnected" : r.error(), null);
        }
        if (r.expiresAt() != null && !r.expiresAt().isAfter(clock.instant())) {
            throw new ProviderException("integration.keyExpired", null);
        }
        String tin = jdbc.sql("SELECT tin FROM branch WHERE id = :id").param("id", branchId).query(String.class).optional().map(IntegrationConnections::digits)
                .orElse("");
        if (tin.isEmpty()) {
            throw new ProviderException("integration.branchTinMissing", null);
        }
        KeyCipher cipher = vault.cipher().orElseThrow(() -> new ProviderException("integration.masterKeyMissing", null));
        try {
            return new UsableKey(cipher.decrypt(r.cipher(), IntegrationKeyVault.aad(branchId, p)), tin, r.strictCodes(), r.id(), r.version(), branchId);
        } catch (IllegalStateException e) {
            log.warn("Integratsiya kaliti ochilmadi: filial {}, {}", branchId, p);
            throw new ProviderException("integration.keyUnreadable", null);
        }
    }

    // --- INT-1: kalit muddati nazorati (AslKeyExpiryWatch — kunlik rejali vazifa) ---

    /**
     * Kunlik avtomatik tekshiruv: kaliti saqlangan Asl Belgisi ulanishlari (faol filiallar), oxirgi tekshiruvi {@code minInterval}
     * dan eski boʻlganlari — har biriga bitta {@code api-keys/check} soʻrovi (rasmiy cheklov 100 / sutka; qoʻlda tekshiruv ham
     * hisobga olinadi — yaqinda tekshirilgan boʻlsa soʻrov ketmaydi). Natija INT-0 «tekshirish» bilan bir xil yoziladi (auditda,
     * tizim nomidan). Qaytaradi — yuborilgan soʻrovlar soni.
     */
    int autoCheck(Duration minInterval) {
        Provider p = Provider.ASL_BELGISI;
        if (!p.available() || vault.cipher().isEmpty()) {
            return 0;
        }
        Instant now = clock.instant();
        Timestamp since = Timestamp.from(now.minus(minInterval));
        // muddati tugagan yoki ochilmaydigan kalit — soʻrov foydasiz (yangi kalit kiritilguncha), hisob sarflanmaydi
        List<Due> due = jdbc.sql("""
                SELECT c.id AS connection_id, b.id, b.name, b.tin FROM integration_connection c JOIN branch b ON b.id = c.branch_id
                WHERE c.provider = :p AND c.key_cipher IS NOT NULL AND b.active
                  AND (c.last_checked_at IS NULL OR c.last_checked_at < :since)
                  AND (c.key_expires_at IS NULL OR c.key_expires_at > :now)
                  AND (c.last_error IS NULL OR c.last_error NOT IN ('integration.keyExpired', 'integration.keyUnreadable'))
                ORDER BY b.id""")
                .param("p", p.name())
                .param("since", since)
                .param("now", Timestamp.from(now))
                .query((rs, i) -> new Due(rs.getLong("connection_id"), new Branch(rs.getLong("id"), rs.getString("name"), rs.getString("tin"))))
                .list();
        int sent = 0;
        for (Due d : due) {
            Branch b = d.branch();
            // band qilish: bir nechta nusxa ishlasa ham bitta ulanishga kuniga bitta soʻrov (versiya oʻzgarmaydi — runCheck yozadi)
            // RETURNING: band qilish vaqti va oldingi qiymat (xato boʻlsa qaytariladi — «oxirgi tekshiruv» chalgʻitmasin)
            Optional<Timestamp[]> claim = jdbc.sql("""
                    UPDATE integration_connection c SET last_checked_at = now()
                    FROM (SELECT id, last_checked_at AS old FROM integration_connection WHERE id = :id FOR UPDATE) o
                    WHERE c.id = o.id AND c.key_cipher IS NOT NULL AND (c.last_checked_at IS NULL OR c.last_checked_at < :since)
                    RETURNING c.last_checked_at AS claimed, o.old""")
                    .param("id", d.connectionId())
                    .param("since", since)
                    .query((rs, i) -> new Timestamp[] {rs.getTimestamp("claimed"), rs.getTimestamp("old")})
                    .optional();
            if (claim.isEmpty()) {
                continue;
            }
            try {
                runCheck(null, p, b);
                sent++;
            } catch (RuntimeException e) {
                // cheklov, shu orada uzilgan yoki kutilmagan xato — vazifa toʻxtamaydi; logda kalit yoʻq
                releaseClaim(d.connectionId(), claim.get()[0], claim.get()[1]);
                log.warn("Kalitni avtomatik tekshirish oʻtkazib yuborildi: filial {}, {} — {}", b.id(), p, e.getClass().getSimpleName());
            }
        }
        return sent;
    }

    /** Tekshiruv bajarilmadi — {@code last_checked_at} oldingi qiymatiga (faqat shu orada boshqa yozuv boʻlmagan boʻlsa). */
    int releaseClaim(long connectionId, Timestamp claimed, Timestamp old) {
        return jdbc.sql("UPDATE integration_connection SET last_checked_at = :old WHERE id = :id AND last_checked_at = :claimed")
                .param("old", old)
                .param("id", connectionId)
                .param("claimed", claimed)
                .update();
    }

    private record Due(long connectionId, Branch branch) {}

    private record Expired(long branchId, String provider) {}

    /**
     * Muddati oʻtgan, lekin hali «Ulangan» Asl Belgisi kalitlari — tashqi soʻrovsiz «Xato: kalit muddati tugagan» ga oʻtadi (auditda,
     * tizim nomidan). Qaytaradi — oʻtkazilganlar soni.
     */
    int markExpired() {
        Integer n = tx.execute(s -> {
            List<Expired> changed = jdbc.sql("""
                    UPDATE integration_connection SET status = 'ERROR', last_error = 'integration.keyExpired', version = version + 1
                    WHERE provider = 'ASL_BELGISI' AND status = 'CONNECTED' AND key_cipher IS NOT NULL AND key_expires_at IS NOT NULL
                      AND key_expires_at <= :now
                    RETURNING branch_id, provider""")
                    .param("now", Timestamp.from(clock.instant()))
                    .query((rs, i) -> new Expired(rs.getLong("branch_id"), rs.getString("provider")))
                    .list();
            for (Expired c : changed) {
                audit.record(AuditEntry.of("integration.check", "integration_connection", c.branchId() + ":" + c.provider())
                        .change(Map.of("status", Status.CONNECTED.name()), Map.of("status", Status.ERROR.name(), "error", "integration.keyExpired")),
                        null);
                log.info("Integratsiya: filial {}, {} — kalit muddati tugadi", c.branchId(), c.provider());
            }
            return changed.size();
        });
        return n == null ? 0 : n;
    }

    /** Muddati {@code EXPIRY_WARN_DAYS} kun ichida tugaydigan yoki tugagan saqlangan kalit (faol filial). */
    record ExpiringKey(long connectionId, long branchId, String branchName, Instant expiresAt) {}

    List<ExpiringKey> expiringKeys() {
        Instant now = clock.instant();
        return jdbc.sql("""
                SELECT c.id, c.branch_id, b.name, c.key_expires_at FROM integration_connection c JOIN branch b ON b.id = c.branch_id
                WHERE c.provider = :p AND c.key_cipher IS NOT NULL AND c.key_expires_at IS NOT NULL AND c.key_expires_at < :limit AND b.active
                ORDER BY c.key_expires_at, c.id""")
                .param("p", Provider.ASL_BELGISI.name())
                .param("limit", Timestamp.from(now.plus(Duration.ofDays(EXPIRY_WARN_DAYS + 1L))))
                .query((rs, i) -> new ExpiringKey(rs.getLong("id"), rs.getLong("branch_id"), rs.getString("name"),
                        rs.getTimestamp("key_expires_at").toInstant()))
                .list()
                .stream()
                .filter(k -> !k.expiresAt().isAfter(now) || daysLeft(k.expiresAt(), now) <= EXPIRY_WARN_DAYS)
                .toList();
    }

    Instant now() {
        return clock.instant();
    }

    /** Kalitni ochib boʻlmadi (master-kalit almashgan, boshqa qator yoki buzilgan qiymat). */
    private static final class KeyUnreadable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        KeyUnreadable() {
            super(null, null, false, false);
        }
    }

    /** STIR solishtirish: faqat raqamlar (boʻsh joy, defis va h.k. hisobga olinmaydi). */
    static String digits(String tin) {
        return tin == null ? "" : tin.replaceAll("[^0-9]", "");
    }

    private static void requireAvailable(Provider p) {
        if (!p.available()) {
            throw YuzplusException.conflict("integration.comingSoon");
        }
    }
}
