package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.UzTranslit;

/**
 * SA6-4: platforma eʼlonlari (docs/v2/SA6-reja.md; dizayn «Sozlamalar» A–D, J–M). Kanal — faqat ERP banneri. Qabul qiluvchi — ishlayotgan
 * kompaniyalar (ACTIVE — faol va toʻlov kutilmoqda, TRIAL — sinovda). Kompaniya tomoni — faqat soʻrov kompaniyasi (sessiyadan) boʻyicha.
 * Matn oddiy matn: server HTML ni tozalamaydi va talqin qilmaydi, frontend uni matn tugunlari sifatida koʻrsatadi.
 */
@Component
class PlatformAnnouncements {

    enum Tone { INFO, WARNING, DANGER }

    enum Audience { ALL, SELECTED }

    enum Status { DRAFT, PLANNED, ACTIVE, ENDED }

    static final int TITLE_MAX = 120;
    static final int BODY_MAX = 1000;
    static final int COMPANIES_MAX = 500;
    static final Duration PERIOD_MAX = Duration.ofDays(366);
    static final int LIST_LIMIT = 200;
    /** ERP’da bir vaqtda koʻrsatiladigan eʼlonlar. */
    static final int LIVE_LIMIT = 5;

    /** Ishlayotgan kompaniya holatlari (SQL ichida). */
    private static final String WORKING = "('ACTIVE', 'TRIAL')";

    record AnnouncementCompany(long id, String name) {}

    record AnnouncementRow(long id, String titleLatn, String bodyLatn, @Schema(nullable = true) String titleRu,
            @Schema(nullable = true) String bodyRu, Tone tone, boolean dismissible, Audience audience,
            @Schema(description = "Faqat «Tanlangan kompaniyalar»") List<AnnouncementCompany> companies,
            @Schema(description = "Hozir koʻradigan ishlayotgan kompaniyalar soni") int recipients,
            @Schema(nullable = true, description = "NULL — «Darhol» (qoralama)") Instant startsAt, Instant endsAt,
            @Schema(nullable = true) Instant publishedAt, Status status, Instant createdAt, String author) {}

    record AnnouncementList(@Schema(description = "Barcha ishlayotgan kompaniyalar soni") int recipients, int active, int trial,
            List<AnnouncementRow> announcements) {}

    record NewAnnouncement(@Schema(maxLength = TITLE_MAX) String titleLatn, @Schema(maxLength = BODY_MAX) String bodyLatn,
            @Schema(nullable = true, maxLength = TITLE_MAX) String titleRu, @Schema(nullable = true, maxLength = BODY_MAX) String bodyRu,
            Tone tone, boolean dismissible, Audience audience,
            @Schema(nullable = true, description = "Faqat «Tanlangan kompaniyalar»") List<Long> companyIds,
            @Schema(nullable = true, description = "Boʻsh — «Darhol»") Instant startsAt, Instant endsAt,
            @Schema(description = "true — qoralama (ERP’da koʻrinmaydi)") boolean draft) {}

    @Schema(description = "ERP banneri — foydalanuvchi tilida (ruscha matn boʻlmasa — oʻzbekcha)")
    record CompanyAnnouncement(long id, String title, String body, Tone tone, boolean dismissible) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformAdmins admins;
    private final PlatformMaintenance maintenance;

    PlatformAnnouncements(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, PlatformMaintenance maintenance) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.admins = admins;
        this.maintenance = maintenance;
    }

    // ===== platforma tomoni =====

    AnnouncementList list() {
        return TenantContext.callPlatform(() -> {
            record Head(long id, String tl, String bl, String tr, String br, Tone tone, boolean dis, Audience aud, Instant s, Instant e,
                    Instant p, Status st, Instant c, String author, int selected) {}
            List<Head> heads = jdbc.sql("""
                            SELECT a.id, a.title_latn, a.body_latn, a.title_ru, a.body_ru, a.tone, a.dismissible, a.audience, a.starts_at,
                                   a.ends_at, a.published_at,
                                   CASE WHEN a.published_at IS NULL THEN 'DRAFT' WHEN a.ended_at IS NOT NULL OR a.ends_at <= now() THEN 'ENDED'
                                        WHEN a.starts_at > now() THEN 'PLANNED' ELSE 'ACTIVE' END AS st,
                                   a.created_at, COALESCE(pa.full_name, ac.login),
                                   (SELECT count(*) FROM platform.announcement_company x JOIN platform.company c ON c.id = x.company_id
                                    WHERE x.announcement_id = a.id AND c.status IN %s)
                            FROM platform.announcement a
                            JOIN platform.account ac ON ac.id = a.created_by
                            LEFT JOIN platform.platform_admin pa ON pa.account_id = a.created_by
                            WHERE a.removed_at IS NULL
                            ORDER BY CASE WHEN a.published_at IS NULL THEN 2 WHEN a.ended_at IS NOT NULL OR a.ends_at <= now() THEN 3
                                          WHEN a.starts_at > now() THEN 1 ELSE 0 END, a.created_at DESC, a.id DESC
                            LIMIT :lim""".formatted(WORKING))
                    .param("lim", LIST_LIMIT)
                    .query((rs, n) -> new Head(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            Tone.valueOf(rs.getString(6)), rs.getBoolean(7), Audience.valueOf(rs.getString(8)), instant(rs, 9), instant(rs, 10),
                            instant(rs, 11), Status.valueOf(rs.getString(12)), instant(rs, 13), rs.getString(14), rs.getInt(15)))
                    .list();
            record Counts(int active, int trial) {}
            Counts counts = jdbc.sql("""
                            SELECT count(*) FILTER (WHERE status = 'ACTIVE'), count(*) FILTER (WHERE status = 'TRIAL') FROM platform.company WHERE NOT technical""")
                    .query((rs, n) -> new Counts(rs.getInt(1), rs.getInt(2))).single();
            int all = counts.active() + counts.trial();
            Map<Long, List<AnnouncementCompany>> selected = companies(heads.stream()
                    .filter(h -> h.aud() == Audience.SELECTED).map(Head::id).toList());
            List<AnnouncementRow> rows = new ArrayList<>();
            for (Head h : heads) {
                List<AnnouncementCompany> companies = selected.getOrDefault(h.id(), List.of());
                rows.add(new AnnouncementRow(h.id(), h.tl(), h.bl(), h.tr(), h.br(), h.tone(), h.dis(), h.aud(), companies,
                        h.aud() == Audience.ALL ? all : h.selected(), h.s(), h.e(), h.p(), h.st(), h.c(), h.author()));
            }
            return new AnnouncementList(all, counts.active(), counts.trial(), rows);
        });
    }

    /** «Tanlangan kompaniyalar» — barcha eʼlonlar uchun bitta soʻrov (N+1 emas). */
    private Map<Long, List<AnnouncementCompany>> companies(List<Long> ids) {
        Map<Long, List<AnnouncementCompany>> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                        SELECT x.announcement_id, c.id, c.name FROM platform.announcement_company x
                        JOIN platform.company c ON c.id = x.company_id
                        WHERE x.announcement_id IN (:a) ORDER BY x.announcement_id, c.name, c.id""")
                .param("a", ids)
                .query((RowCallbackHandler) rs -> {
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new AnnouncementCompany(rs.getLong(2), rs.getString(3)));
                });
        return out;
    }

    long create(NewAnnouncement in, long me, String ip) {
        // Avval oʻlcham (katta roʻyxat bilan boshqa tekshiruvlarga resurs sarflanmasin)
        if (in.companyIds() != null && in.companyIds().size() > COMPANIES_MAX) {
            throw YuzplusException.badRequest("announcement.companies", COMPANIES_MAX);
        }
        String titleLatn = clean(in.titleLatn());
        String bodyLatn = clean(in.bodyLatn());
        String titleRu = clean(in.titleRu());
        String bodyRu = clean(in.bodyRu());
        if (titleLatn == null || bodyLatn == null) {
            throw YuzplusException.badRequest("announcement.textRequired");
        }
        if ((titleRu == null) != (bodyRu == null)) {
            throw YuzplusException.badRequest("announcement.ruPair");
        }
        if (titleLatn.length() > TITLE_MAX || (titleRu != null && titleRu.length() > TITLE_MAX)
                || bodyLatn.length() > BODY_MAX || (bodyRu != null && bodyRu.length() > BODY_MAX)) {
            throw YuzplusException.badRequest("announcement.tooLong", TITLE_MAX, BODY_MAX);
        }
        if (in.tone() == null || in.audience() == null || in.endsAt() == null) {
            throw YuzplusException.badRequest("announcement.period");
        }
        Set<Long> ids = new LinkedHashSet<>(in.companyIds() == null ? List.of() : in.companyIds());
        ids.remove(null);
        if (in.audience() == Audience.SELECTED && (ids.isEmpty() || ids.size() > COMPANIES_MAX)) {
            throw YuzplusException.badRequest("announcement.companies", COMPANIES_MAX);
        }
        if (in.audience() == Audience.ALL) {
            ids.clear();
        }
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            Instant now = jdbc.sql("SELECT now()").query(Timestamp.class).single().toInstant();
            Instant starts = in.startsAt();
            if (!in.draft() && (starts == null || starts.isBefore(now))) {
                starts = now;
            }
            Instant from = starts == null ? now : starts;
            if (!in.endsAt().isAfter(from) || !in.endsAt().isAfter(now) || Duration.between(from, in.endsAt()).compareTo(PERIOD_MAX) > 0) {
                throw YuzplusException.badRequest("announcement.period");
            }
            if (!ids.isEmpty()) {
                long known = jdbc.sql("SELECT count(*) FROM platform.company WHERE id IN (:ids) AND NOT technical")
                        .param("ids", List.copyOf(ids)).query(Long.class).single();
                if (known != ids.size()) {
                    throw YuzplusException.badRequest("announcement.companies", COMPANIES_MAX);
                }
            }
            long id = jdbc.sql("""
                            INSERT INTO platform.announcement (title_latn, body_latn, title_ru, body_ru, tone, dismissible, audience, starts_at,
                                                               ends_at, published_at, created_by)
                            VALUES (:tl, :bl, :tr, :br, :tone, :dis, :aud, :s, :e, :p, :me) RETURNING id""")
                    .param("tl", titleLatn).param("bl", bodyLatn).param("tr", titleRu).param("br", bodyRu)
                    .param("tone", in.tone().name()).param("dis", in.dismissible()).param("aud", in.audience().name())
                    .param("s", starts == null ? null : Timestamp.from(starts)).param("e", Timestamp.from(in.endsAt()))
                    .param("p", in.draft() ? null : Timestamp.from(now)).param("me", me)
                    .query(Long.class).single();
            for (Long c : ids) {
                jdbc.sql("INSERT INTO platform.announcement_company (announcement_id, company_id) VALUES (:a, :c)")
                        .param("a", id).param("c", c).update();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("announcement", id);
            details.put("title", titleLatn);
            details.put("tone", in.tone().name());
            details.put("audience", in.audience().name());
            details.put("companies", ids.size());
            details.put("draft", in.draft());
            details.put("endsAt", in.endsAt().toString());
            admins.audit(me, "platform.announcementCreate", null, details, ip);
            return id;
        }));
    }

    /** Qoralamani eʼlon qilish (boshlanish oʻtgan yoki yoʻq — hozirdan). Qoralama emas — 409. */
    void publish(long id, long me, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked a = lock(id);
            if (a.published()) {
                throw YuzplusException.conflict("announcement.state");
            }
            Instant now = jdbc.sql("SELECT now()").query(Timestamp.class).single().toInstant();
            Instant starts = a.startsAt() == null || a.startsAt().isBefore(now) ? now : a.startsAt();
            if (!a.endsAt().isAfter(starts)) {
                throw YuzplusException.badRequest("announcement.period");
            }
            jdbc.sql("UPDATE platform.announcement SET published_at = :now, starts_at = :s, version = version + 1 WHERE id = :id")
                    .param("now", Timestamp.from(now)).param("s", Timestamp.from(starts)).param("id", id).update();
            admins.audit(me, "platform.announcementPublish", null, Map.of("announcement", id, "title", a.title()), ip);
        }));
    }

    /**
     * Faol yoki rejalashtirilgan eʼlonni hozir yakunlash: {@code ended_at} belgilanadi. Faolida tugash vaqti — hozir; rejalashtirilganida
     * davr (boshlanish va tugash) oʻzgarmaydi — «hozir–hozir» boʻlib qolmaydi, holat {@code ended_at} boʻyicha. Boshqa holat — 409.
     */
    void end(long id, long me, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked a = lock(id);
            Instant now = jdbc.sql("SELECT now()").query(Timestamp.class).single().toInstant();
            if (!a.published() || a.ended() || !a.endsAt().isAfter(now)) {
                throw YuzplusException.conflict("announcement.state");
            }
            boolean planned = a.startsAt().isAfter(now);
            jdbc.sql("""
                            UPDATE platform.announcement SET ended_at = :now, ends_at = CASE WHEN :planned THEN ends_at ELSE :now END,
                                   version = version + 1
                            WHERE id = :id""")
                    .param("now", Timestamp.from(now)).param("planned", planned).param("id", id).update();
            admins.audit(me, "platform.announcementEnd", null, Map.of("announcement", id, "title", a.title()), ip);
        }));
    }

    /** Roʻyxatdan oʻchirish (yozuv qoladi): ERP’da darhol koʻrinmaydi. */
    void remove(long id, long me, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            Locked a = lock(id);
            jdbc.sql("UPDATE platform.announcement SET removed_at = now(), removed_by = :me, version = version + 1 WHERE id = :id")
                    .param("me", me).param("id", id).update();
            admins.audit(me, "platform.announcementDelete", null, Map.of("announcement", id, "title", a.title()), ip);
        }));
    }

    private record Locked(boolean published, boolean ended, Instant startsAt, Instant endsAt, String title) {}

    private Locked lock(long id) {
        return jdbc.sql("""
                        SELECT published_at IS NOT NULL, ended_at IS NOT NULL, starts_at, ends_at, title_latn FROM platform.announcement
                        WHERE id = :id AND removed_at IS NULL FOR UPDATE""")
                .param("id", id)
                .query((rs, n) -> new Locked(rs.getBoolean(1), rs.getBoolean(2), instant(rs, 3), instant(rs, 4), rs.getString(5)))
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
    }

    // ===== kompaniya tomoni (har soʻrovda kompaniya filtri) =====

    private static final String VISIBLE = """
            FROM platform.announcement a JOIN platform.company c ON c.id = :c
            WHERE a.published_at IS NOT NULL AND a.removed_at IS NULL AND a.ended_at IS NULL AND a.starts_at <= now() AND a.ends_at > now()
              AND c.status IN %s
              AND (a.audience = 'ALL' OR EXISTS (SELECT 1 FROM platform.announcement_company x
                                                 WHERE x.announcement_id = a.id AND x.company_id = :c))""".formatted(WORKING);

    /** SA6-5: birinchi — yaqinlashayotgan texnik ishlar banneri (24 soat oldin, yopib boʻlmaydi), keyin eʼlonlar. */
    List<CompanyAnnouncement> live(long companyId, long employeeId, Locale locale) {
        List<CompanyAnnouncement> out = new ArrayList<>();
        maintenance.banner(locale).ifPresent(out::add);
        out.addAll(announcements(companyId, employeeId, locale));
        return out;
    }

    private List<CompanyAnnouncement> announcements(long companyId, long employeeId, Locale locale) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT a.id, a.title_latn, a.body_latn, a.title_ru, a.body_ru, a.tone, a.dismissible
                        """ + VISIBLE + """

                          AND NOT EXISTS (SELECT 1 FROM platform.announcement_dismissal d
                                          WHERE d.announcement_id = a.id AND d.company_id = :c AND d.employee_id = :e)
                        ORDER BY CASE a.tone WHEN 'DANGER' THEN 0 WHEN 'WARNING' THEN 1 ELSE 2 END, a.starts_at DESC, a.id DESC
                        LIMIT :lim""")
                .param("c", companyId).param("e", employeeId).param("lim", LIVE_LIMIT)
                .query((rs, n) -> localized(rs, locale)).list());
    }

    /** Yopish: faqat shu kompaniyaga koʻrinayotgan va yopiladigan eʼlon; boshqasi — 404, yopilmaydigan — 409. Takror — jim. */
    void dismiss(long companyId, long employeeId, long id) {
        TenantContext.runPlatform(() -> {
            Boolean dismissible = jdbc.sql("SELECT a.dismissible " + VISIBLE + " AND a.id = :id")
                    .param("c", companyId).param("id", id).query(Boolean.class).optional()
                    .orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            if (!dismissible) {
                throw YuzplusException.conflict("announcement.notDismissible");
            }
            jdbc.sql("""
                    INSERT INTO platform.announcement_dismissal (announcement_id, company_id, employee_id) VALUES (:a, :c, :e)
                    ON CONFLICT DO NOTHING""").param("a", id).param("c", companyId).param("e", employeeId).update();
        });
    }

    private static CompanyAnnouncement localized(ResultSet rs, Locale locale) throws SQLException {
        String title = rs.getString(2);
        String body = rs.getString(3);
        String titleRu = rs.getString(4);
        if ("ru".equals(locale.getLanguage()) && titleRu != null) {
            title = titleRu;
            body = rs.getString(5);
        } else if ("Cyrl".equals(locale.getScript())) {
            title = UzTranslit.toCyrl(title);
            body = UzTranslit.toCyrl(body);
        }
        return new CompanyAnnouncement(rs.getLong(1), title, body, Tone.valueOf(rs.getString(6)), rs.getBoolean(7));
    }

    /**
     * Boʻsh joylar qirqiladi; boʻsh — null. Boshqaruv belgilari (yangi qatordan tashqari) va koʻrinmas format belgilari ({@code \p{Cf}}:
     * U+202E yoʻnalish almashtirish, U+200B nol kenglikdagi boʻsh joy va h.k.) olib tashlanadi.
     */
    static String clean(String s) {
        if (s == null) {
            return null;
        }
        String t = s.replaceAll("[\\p{Cntrl}\\p{Cf}&&[^\\n]]", "").strip();
        return t.isEmpty() ? null : t;
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}
