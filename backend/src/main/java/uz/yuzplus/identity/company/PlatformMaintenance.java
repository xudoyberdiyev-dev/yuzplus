package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.Texts;
import uz.yuzplus.shared.text.UzTranslit;

/**
 * SA6-5: texnik ishlar rejimi (docs/v2/SA6-reja.md; dizayn «Sozlamalar» F–I; Qoidalar «Eʼlonlar va texnik ishlar»). Rejalashtirish,
 * «Hozir yoqish» (tasdiq soʻzi bilan), bekor qilish / oʻchirish. Kirish yopilishi — {@link MaintenanceGate} + identity.security
 * {@code MaintenanceFilter}; 24 soat oldingi banner — {@link #banner(Locale)} (SA6-4 eʼlonlar bannerida birinchi boʻlib).
 * Har amal platforma auditiga (SA6-1 zanjiri).
 */
@Component
class PlatformMaintenance {

    enum Status { PLANNED, ACTIVE, ENDED, CANCELLED }

    static final int MESSAGE_MAX = 500;
    static final int REASON_MAX = 300;
    /** Bitta davr — koʻpi bilan 3 sutka. */
    static final Duration PERIOD_MAX = Duration.ofHours(72);
    /** Rejalashtirish — koʻpi bilan 1 yil oldin. */
    static final Duration AHEAD_MAX = Duration.ofDays(366);
    /** Banner boshlanishdan shuncha oldin chiqadi (Qoidalar: 24 soat, oʻchirib boʻlmaydi). */
    static final Duration BANNER_BEFORE = Duration.ofHours(24);
    static final int RECENT_LIMIT = 20;
    /** «Hozir yoqish» tasdiq soʻzi (dizayn: «Texnik ishlar» deb yozing) — interfeys tiliga qarab. */
    static final Set<String> CONFIRM_WORDS = Set.of("texnik ishlar", "техник ишлар", "технические работы");

    private static final ZoneId TASHKENT = ZoneId.of("Asia/Tashkent");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final String WORKING = "('ACTIVE', 'TRIAL')";

    record MaintenanceRow(long id, Instant startsAt, Instant endsAt, String messageLatn, @Schema(nullable = true) String messageRu,
            @Schema(nullable = true, description = "Ichki sabab — kompaniyalar koʻrmaydi") String reason, boolean emergency,
            Status status, Instant createdAt, String author, @Schema(nullable = true) Instant endedAt,
            @Schema(nullable = true) String endedBy) {}

    record MaintenanceList(@Schema(description = "Ishlayotgan kompaniyalar soni (kira olmaydiganlar)") int companies,
            @Schema(nullable = true) MaintenanceRow active, List<MaintenanceRow> planned,
            @Schema(description = "Oxirgi tugagan / bekor qilinganlar") List<MaintenanceRow> recent) {}

    record NewMaintenance(Instant startsAt, Instant endsAt, @Schema(maxLength = MESSAGE_MAX) String messageLatn,
            @Schema(nullable = true, maxLength = MESSAGE_MAX) String messageRu,
            @Schema(nullable = true, maxLength = REASON_MAX) String reason) {}

    record MaintenanceNow(@Schema(minimum = "5", maximum = "720", description = "Taxminiy davomiylik, daqiqa") int minutes,
            @Schema(maxLength = MESSAGE_MAX) String messageLatn, @Schema(nullable = true, maxLength = MESSAGE_MAX) String messageRu,
            @Schema(nullable = true, maxLength = REASON_MAX) String reason,
            @Schema(description = "Tasdiq soʻzi: «Texnik ishlar»") String confirm) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformAdmins admins;
    private final MaintenanceGate gate;
    private final Texts texts;

    PlatformMaintenance(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, MaintenanceGate gate, Texts texts) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.admins = admins;
        this.gate = gate;
        this.texts = texts;
    }

    private static final String STATUS = """
            CASE WHEN m.ended_at IS NOT NULL AND m.ended_at < m.starts_at THEN 'CANCELLED'
                 WHEN m.ended_at IS NOT NULL OR m.ends_at <= now() THEN 'ENDED'
                 WHEN m.starts_at > now() THEN 'PLANNED' ELSE 'ACTIVE' END""";

    MaintenanceList list() {
        return TenantContext.callPlatform(() -> {
            List<MaintenanceRow> rows = jdbc.sql("""
                            SELECT * FROM (
                              SELECT m.id, m.starts_at, m.ends_at, m.message_latn, m.message_ru, m.reason, m.emergency, %s AS st,
                                     m.created_at, COALESCE(pa.full_name, ac.login) AS author, m.ended_at,
                                     COALESCE(pe.full_name, ae.login) AS ender
                              FROM platform.maintenance m
                              JOIN platform.account ac ON ac.id = m.created_by
                              LEFT JOIN platform.platform_admin pa ON pa.account_id = m.created_by
                              LEFT JOIN platform.account ae ON ae.id = m.ended_by
                              LEFT JOIN platform.platform_admin pe ON pe.account_id = m.ended_by) x
                            WHERE st IN ('ACTIVE', 'PLANNED') OR x.id IN (
                              SELECT id FROM platform.maintenance m2 WHERE m2.ended_at IS NOT NULL OR m2.ends_at <= now()
                              ORDER BY COALESCE(LEAST(m2.ended_at, m2.ends_at), m2.ends_at) DESC, id DESC LIMIT :lim)
                            ORDER BY x.starts_at, x.id""".formatted(STATUS))
                    .param("lim", RECENT_LIMIT)
                    .query((rs, n) -> new MaintenanceRow(rs.getLong(1), instant(rs, 2), instant(rs, 3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getBoolean(7), Status.valueOf(rs.getString(8)), instant(rs, 9), rs.getString(10),
                            instant(rs, 11), rs.getString(12)))
                    .list();
            int companies = jdbc.sql("SELECT count(*) FROM platform.company WHERE NOT technical AND status IN " + WORKING).query(Integer.class).single();
            MaintenanceRow active = rows.stream().filter(r -> r.status() == Status.ACTIVE).findFirst().orElse(null);
            List<MaintenanceRow> planned = rows.stream().filter(r -> r.status() == Status.PLANNED).toList();
            List<MaintenanceRow> recent = rows.stream().filter(r -> r.status() == Status.ENDED || r.status() == Status.CANCELLED)
                    .sorted((a, b) -> ended(b).compareTo(ended(a))).toList();
            return new MaintenanceList(companies, active, planned, recent);
        });
    }

    private static Instant ended(MaintenanceRow r) {
        return r.endedAt() != null && r.endedAt().isBefore(r.endsAt()) ? r.endedAt() : r.endsAt();
    }

    /** Rejalashtirish: boshlanish kelajakda, davr ≤ 72 soat, boshqa ochiq davr bilan kesishmaydi. */
    long plan(NewMaintenance in, long me, String ip) {
        Texts3 t = texts(in.messageLatn(), in.messageRu(), in.reason());
        if (in.startsAt() == null || in.endsAt() == null) {
            throw YuzplusException.badRequest("maintenance.period", PERIOD_MAX.toHours());
        }
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            lockAll();
            Instant now = now();
            if (!in.startsAt().isAfter(now) || !in.endsAt().isAfter(in.startsAt())
                    || Duration.between(in.startsAt(), in.endsAt()).compareTo(PERIOD_MAX) > 0
                    || Duration.between(now, in.startsAt()).compareTo(AHEAD_MAX) > 0) {
                throw YuzplusException.badRequest("maintenance.period", PERIOD_MAX.toHours());
            }
            boolean overlaps = jdbc.sql("""
                            SELECT EXISTS (SELECT 1 FROM platform.maintenance
                                           WHERE ended_at IS NULL AND ends_at > :s AND starts_at < :e)""")
                    .param("s", Timestamp.from(in.startsAt())).param("e", Timestamp.from(in.endsAt())).query(Boolean.class).single();
            if (overlaps) {
                throw YuzplusException.conflict("maintenance.overlap");
            }
            long id = insert(in.startsAt(), in.endsAt(), t, false, me);
            Map<String, Object> details = details(id, t, in.startsAt(), in.endsAt());
            admins.audit(me, "platform.maintenancePlan", null, details, ip);
            return id;
        }));
    }

    /** «Hozir yoqish» — tasdiq soʻzi bilan; boshqa yoqilgan davr boʻlsa — 409. */
    long startNow(MaintenanceNow in, long me, String ip) {
        String word = in.confirm() == null ? "" : in.confirm().strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (!CONFIRM_WORDS.contains(word)) {
            throw YuzplusException.badRequest("maintenance.confirm");
        }
        if (in.minutes() < 5 || in.minutes() > 720) {
            throw YuzplusException.badRequest("maintenance.minutes", 5, 720);
        }
        Texts3 t = texts(in.messageLatn(), in.messageRu(), in.reason());
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            lockAll();
            boolean active = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM platform.maintenance WHERE ended_at IS NULL AND starts_at <= now() AND ends_at > now())""")
                    .query(Boolean.class).single();
            if (active) {
                throw YuzplusException.conflict("maintenance.alreadyOn");
            }
            Instant now = now();
            Instant ends = now.plus(Duration.ofMinutes(in.minutes()));
            // Rejalashtirilgan davr bilan kesishsa — avval uni bekor qilish yoki qisqaroq davr tanlash kerak
            boolean overlaps = jdbc.sql("""
                            SELECT EXISTS (SELECT 1 FROM platform.maintenance
                                           WHERE ended_at IS NULL AND ends_at > :now AND starts_at < :e)""")
                    .param("now", Timestamp.from(now)).param("e", Timestamp.from(ends)).query(Boolean.class).single();
            if (overlaps) {
                throw YuzplusException.conflict("maintenance.overlap");
            }
            long id = insert(now, ends, t, true, me);
            admins.audit(me, "platform.maintenanceNow", null, details(id, t, now, ends), ip);
            return id;
        }));
    }

    /** Rejalashtirilganni bekor qilish yoki yoqilganini oʻchirish — kirish darhol ochiladi. Tugaganini — 409. */
    void end(long id, long me, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            record Locked(Instant starts, Instant ends, boolean ended, String message) {}
            Locked m = jdbc.sql("""
                            SELECT starts_at, ends_at, ended_at IS NOT NULL, message_latn FROM platform.maintenance WHERE id = :id FOR UPDATE""")
                    .param("id", id)
                    .query((rs, n) -> new Locked(instant(rs, 1), instant(rs, 2), rs.getBoolean(3), rs.getString(4)))
                    .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            Instant now = now();
            if (m.ended() || !m.ends().isAfter(now)) {
                throw YuzplusException.conflict("maintenance.state");
            }
            boolean planned = m.starts().isAfter(now);
            // Yoqilganida tugash vaqti — hozir (tarixda haqiqiy davr); rejalashtirilganida davr oʻzgarmaydi (holat — «Bekor qilindi»)
            jdbc.sql("""
                            UPDATE platform.maintenance SET ended_at = :now, ended_by = :me,
                                   ends_at = CASE WHEN :planned THEN ends_at ELSE GREATEST(:now, starts_at + interval '1 millisecond') END,
                                   version = version + 1
                            WHERE id = :id""")
                    .param("now", Timestamp.from(now)).param("me", me).param("planned", planned).param("id", id).update();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("maintenance", id);
            details.put("state", planned ? "CANCELLED" : "ENDED");
            details.put("startsAt", m.starts().toString());
            details.put("endsAt", (planned ? m.ends() : now).toString());
            details.put("message", m.message());
            admins.audit(me, "platform.maintenanceEnd", null, details, ip);
            afterCommit();
        }));
    }

    /**
     * ERP banneri: boshlanishiga ≤ 24 soat qolgan rejalashtirilgan davr (yoqilganida ERP yopiq — banner kerak emas). Yopib boʻlmaydi.
     * Id — manfiy (eʼlonlar id si bilan toʻqnashmaydi; yopish soʻrovi 404).
     */
    Optional<PlatformAnnouncements.CompanyAnnouncement> banner(Locale locale) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id, starts_at, ends_at, message_latn, message_ru FROM platform.maintenance
                        WHERE ended_at IS NULL AND starts_at > now() AND starts_at <= now() + make_interval(secs => :before)
                        ORDER BY starts_at, id LIMIT 1""")
                .param("before", BANNER_BEFORE.toSeconds())
                .query((rs, n) -> {
                    ZonedDateTime s = instant(rs, 2).atZone(TASHKENT);
                    ZonedDateTime e = instant(rs, 3).atZone(TASHKENT);
                    String to = s.toLocalDate().equals(e.toLocalDate()) ? TIME.format(e) : DATE_TIME.format(e);
                    String body = rs.getString(4);
                    String ru = rs.getString(5);
                    if ("ru".equals(locale.getLanguage()) && ru != null) {
                        body = ru;
                    } else if ("Cyrl".equals(locale.getScript())) {
                        body = UzTranslit.toCyrl(body);
                    }
                    String title = texts.getIn(locale, "maintenance.bannerTitle", DATE_TIME.format(s), to);
                    return new PlatformAnnouncements.CompanyAnnouncement(-rs.getLong(1), title, body, PlatformAnnouncements.Tone.WARNING,
                            false);
                })
                .optional());
    }

    private long insert(Instant starts, Instant ends, Texts3 t, boolean emergency, long me) {
        long id = jdbc.sql("""
                        INSERT INTO platform.maintenance (starts_at, ends_at, message_latn, message_ru, reason, emergency, created_by)
                        VALUES (:s, :e, :ml, :mr, :r, :em, :me) RETURNING id""")
                .param("s", Timestamp.from(starts)).param("e", Timestamp.from(ends)).param("ml", t.latn()).param("mr", t.ru())
                .param("r", t.reason()).param("em", emergency).param("me", me)
                .query(Long.class).single();
        afterCommit();
        return id;
    }

    /** Kirish filtri keshi — commit’dan keyin (oldin yangilansa, eski holat qayta oʻqilishi mumkin). */
    private void afterCommit() {
        gate.invalidate();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    gate.invalidate();
                }
            });
        }
    }

    /** Bir vaqtda faqat bitta yozuvchi (kesishishni tekshirish poygasiz). */
    private void lockAll() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('platform.maintenance'))").query((rs, n) -> 1).single();
    }

    private Instant now() {
        return jdbc.sql("SELECT now()").query(Timestamp.class).single().toInstant();
    }

    private record Texts3(String latn, String ru, String reason) {}

    private static Texts3 texts(String latn, String ru, String reason) {
        String l = PlatformAnnouncements.clean(latn);
        String r = PlatformAnnouncements.clean(ru);
        String why = PlatformAnnouncements.clean(reason);
        if (l == null) {
            throw YuzplusException.badRequest("maintenance.textRequired");
        }
        if (l.length() > MESSAGE_MAX || (r != null && r.length() > MESSAGE_MAX) || (why != null && why.length() > REASON_MAX)) {
            throw YuzplusException.badRequest("maintenance.tooLong", MESSAGE_MAX, REASON_MAX);
        }
        return new Texts3(l, r, why);
    }

    private static Map<String, Object> details(long id, Texts3 t, Instant starts, Instant ends) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("maintenance", id);
        details.put("startsAt", starts.toString());
        details.put("endsAt", ends.toString());
        details.put("message", t.latn());
        if (t.reason() != null) {
            details.put("reason", t.reason());
        }
        return details;
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}
