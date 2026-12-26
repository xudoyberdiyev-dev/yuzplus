package uz.yuzplus.identity.company;

import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.UzTranslit;

/**
 * SA6-6: hujjat versiyalari (docs/v2/SA6-reja.md; dizayn «Sozlamalar 12b» F–J2; Qoidalar «Hujjat versiyalari»). Super admin versiyani
 * eʼlon qiladi (kuchga kirishidan ≥ 30 kun oldin; eʼlon qilingani oʻzgarmaydi), kompaniya administratori ERP’da qabul qiladi (yozuv
 * faqat qoʻshiladi). Kuchga kirgunicha — «Keyinroq» mumkin, keyin — qabul qilmaguncha administrator ERP’da ishlay olmaydi (ERP oynasi).
 * Matnni super admin kiritadi — kodda hech qanday versiya yoʻq. Har eʼlon va qabul platforma auditiga (SA6-1 zanjiri).
 */
@Component
class PlatformLegal {

    enum Kind { OFFER, PRIVACY, PERSONAL_DATA }

    enum Status { CURRENT, PLANNED, ARCHIVED }

    static final int NOTICE_DAYS = 30;
    static final int SUMMARY_MAX = 2000;
    static final int BODY_MAX = 200_000;
    static final int VERSION_MAX = 20;
    static final String VERSION_PATTERN = "^[0-9]{1,4}(\\.[0-9]{1,4}){0,2}$";
    private static final String WORKING = "('ACTIVE', 'TRIAL')";

    record LegalVersion(long id, Kind kind, String version, Status status, LocalDate effectiveOn, Instant publishedAt, String author,
            String summaryLatn, @Schema(nullable = true) String summaryRu,
            @Schema(description = "Qabul qilgan ishlayotgan kompaniyalar soni") int accepted) {}

    record LegalKind(Kind kind, @Schema(nullable = true) String current, @Schema(description = "Amaldagi versiyani qabul qilganlar") int acceptedCurrent,
            List<LegalVersion> versions) {}

    record LegalOverview(@Schema(description = "Ishlayotgan kompaniyalar soni (Faol + Sinov)") int companies,
            @Schema(description = "Eng erta kuchga kirish sanasi (bugun + 30 kun)") LocalDate earliestEffective, List<LegalKind> kinds) {}

    record LegalDocumentText(long id, Kind kind, String version, LocalDate effectiveOn, String summaryLatn, @Schema(nullable = true) String summaryRu,
            String bodyLatn, @Schema(nullable = true) String bodyRu) {}

    record NotAccepted(long companyId, String name, String status) {}

    record NewLegalVersion(Kind kind, @Schema(maxLength = VERSION_MAX, pattern = VERSION_PATTERN) String version, LocalDate effectiveOn,
            @Schema(maxLength = SUMMARY_MAX, description = "Oʻzgarishlar qisqacha (har qator — bitta band)") String summaryLatn,
            @Schema(nullable = true, maxLength = SUMMARY_MAX) String summaryRu, @Schema(maxLength = BODY_MAX) String bodyLatn,
            @Schema(nullable = true, maxLength = BODY_MAX) String bodyRu) {}

    /** ERP: qabul kutilayotgan versiya (foydalanuvchi tilida). {@code blocking} — kuchga kirgan: «Keyinroq» yoʻq. */
    record PendingLegal(long id, Kind kind, String version, LocalDate effectiveOn, boolean blocking, List<String> changes, String body) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformAdmins admins;

    PlatformLegal(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.admins = admins;
    }

    /** Toshkent boʻyicha bugun (bazadan — testlar va server soati bir xil). */
    private LocalDate today() {
        return jdbc.sql("SELECT (now() AT TIME ZONE 'Asia/Tashkent')::date").query(Date.class).single().toLocalDate();
    }

    /** Har tur uchun: amaldagi — kuchga kirganlarning eng oxirgisi; undan keyingilari — rejalashtirilgan; oldingilari — arxiv. */
    private static final String STATUS = """
            CASE WHEN d.effective_on > (now() AT TIME ZONE 'Asia/Tashkent')::date THEN 'PLANNED'
                 WHEN d.effective_on = (SELECT max(x.effective_on) FROM platform.legal_document x
                                        WHERE x.kind = d.kind AND x.effective_on <= (now() AT TIME ZONE 'Asia/Tashkent')::date)
                 THEN 'CURRENT' ELSE 'ARCHIVED' END""";

    LegalOverview overview() {
        return TenantContext.callPlatform(() -> {
            List<LegalVersion> rows = jdbc.sql("""
                            SELECT d.id, d.kind, d.version, %s AS st, d.effective_on, d.published_at, COALESCE(pa.full_name, ac.login),
                                   d.summary_latn, d.summary_ru,
                                   (SELECT count(*) FROM platform.legal_acceptance a JOIN platform.company c ON c.id = a.company_id
                                    WHERE a.document_id = d.id AND c.status IN %s)
                            FROM platform.legal_document d
                            JOIN platform.account ac ON ac.id = d.published_by
                            LEFT JOIN platform.platform_admin pa ON pa.account_id = d.published_by
                            ORDER BY d.kind, d.effective_on DESC""".formatted(STATUS, WORKING))
                    .query((rs, n) -> new LegalVersion(rs.getLong(1), Kind.valueOf(rs.getString(2)), rs.getString(3),
                            Status.valueOf(rs.getString(4)), rs.getDate(5).toLocalDate(), instant(rs, 6), rs.getString(7), rs.getString(8),
                            rs.getString(9), rs.getInt(10)))
                    .list();
            int companies = jdbc.sql("SELECT count(*) FROM platform.company WHERE status IN " + WORKING).query(Integer.class).single();
            List<LegalKind> kinds = new ArrayList<>();
            for (Kind k : Kind.values()) {
                List<LegalVersion> vs = rows.stream().filter(r -> r.kind() == k).toList();
                LegalVersion cur = vs.stream().filter(r -> r.status() == Status.CURRENT).findFirst().orElse(null);
                kinds.add(new LegalKind(k, cur == null ? null : cur.version(), cur == null ? 0 : cur.accepted(), vs));
            }
            return new LegalOverview(companies, today().plusDays(NOTICE_DAYS), kinds);
        });
    }

    LegalDocumentText text(long id) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id, kind, version, effective_on, summary_latn, summary_ru, body_latn, body_ru
                        FROM platform.legal_document WHERE id = :id""")
                .param("id", id)
                .query((rs, n) -> new LegalDocumentText(rs.getLong(1), Kind.valueOf(rs.getString(2)), rs.getString(3),
                        rs.getDate(4).toLocalDate(), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8)))
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound")));
    }

    /** Versiyani qabul qilmagan ishlayotgan kompaniyalar (dizayn G — «Qabul qilmaganlar»). */
    List<NotAccepted> notAccepted(long id) {
        return TenantContext.callPlatform(() -> {
            exists(id);
            return jdbc.sql("""
                            SELECT c.id, c.name, c.status FROM platform.company c
                            WHERE c.status IN %s
                              AND NOT EXISTS (SELECT 1 FROM platform.legal_acceptance a WHERE a.document_id = :id AND a.company_id = c.id)
                            ORDER BY c.name, c.id LIMIT 1000""".formatted(WORKING))
                    .param("id", id)
                    .query((rs, n) -> new NotAccepted(rs.getLong(1), rs.getString(2), rs.getString(3)))
                    .list();
        });
    }

    /** Eʼlon: kuchga kirish ≥ bugun + 30 kun (400), versiya va sana shu turda oxirgisidan katta (409). Auditga yoziladi. */
    long publish(NewLegalVersion in, long me, String ip) {
        if (in.kind() == null) {
            throw YuzplusException.badRequest("legal.kindRequired");
        }
        String version = in.version() == null ? "" : in.version().strip();
        if (version.length() > VERSION_MAX || !version.matches(VERSION_PATTERN)) {
            throw YuzplusException.badRequest("legal.version");
        }
        String summary = PlatformAnnouncements.clean(in.summaryLatn());
        String summaryRu = PlatformAnnouncements.clean(in.summaryRu());
        String body = body(in.bodyLatn());
        String bodyRu = body(in.bodyRu());
        if (summary == null || body == null) {
            throw YuzplusException.badRequest("legal.textRequired");
        }
        if (summary.length() > SUMMARY_MAX || (summaryRu != null && summaryRu.length() > SUMMARY_MAX) || body.length() > BODY_MAX
                || (bodyRu != null && bodyRu.length() > BODY_MAX)) {
            throw YuzplusException.badRequest("legal.tooLong", SUMMARY_MAX, BODY_MAX);
        }
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('platform.legal_document'))").query((rs, n) -> 1).single();
            LocalDate earliest = today().plusDays(NOTICE_DAYS);
            if (in.effectiveOn() == null || in.effectiveOn().isBefore(earliest)) {
                throw YuzplusException.badRequest("legal.tooEarly", NOTICE_DAYS, earliest.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")));
            }
            record Last(String version, LocalDate on) {}
            List<Last> last = jdbc.sql("SELECT version, effective_on FROM platform.legal_document WHERE kind = :k ORDER BY effective_on DESC")
                    .param("k", in.kind().name()).query((rs, n) -> new Last(rs.getString(1), rs.getDate(2).toLocalDate())).list();
            if (last.stream().anyMatch(l -> l.version().equals(version))) {
                throw YuzplusException.conflict("legal.versionExists", version);
            }
            if (!last.isEmpty() && (!in.effectiveOn().isAfter(last.get(0).on()) || compare(version, last.get(0).version()) <= 0)) {
                throw YuzplusException.conflict("legal.notAfterLast", last.get(0).version());
            }
            long id = jdbc.sql("""
                            INSERT INTO platform.legal_document (kind, version, summary_latn, summary_ru, body_latn, body_ru, effective_on, published_by)
                            VALUES (:k, :v, :s, :sr, :b, :br, :e, :me) RETURNING id""")
                    .param("k", in.kind().name()).param("v", version).param("s", summary).param("sr", summaryRu).param("b", body)
                    .param("br", bodyRu).param("e", Date.valueOf(in.effectiveOn())).param("me", me)
                    .query(Long.class).single();
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("document", id);
            details.put("kind", in.kind().name());
            details.put("version", version);
            details.put("effectiveOn", in.effectiveOn().toString());
            admins.audit(me, "platform.legalPublish", null, details, ip);
            return id;
        }));
    }

    /**
     * ERP: shu kompaniya qabul qilmagan versiyalar — har tur uchun amaldagi (kuchga kirgan → {@code blocking}) va eng oxirgi
     * rejalashtirilgan. Faqat administrator (Direktor / Bosh administrator) uchun chaqiriladi.
     */
    List<PendingLegal> pending(long companyId, Locale locale) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT * FROM (
                          SELECT d.id, d.kind, d.version, d.effective_on, d.summary_latn, d.summary_ru, d.body_latn, d.body_ru, %s AS st,
                                 row_number() OVER (PARTITION BY d.kind, d.effective_on > (now() AT TIME ZONE 'Asia/Tashkent')::date
                                                    ORDER BY d.effective_on DESC) AS rn
                          FROM platform.legal_document d) x
                        WHERE x.st IN ('CURRENT', 'PLANNED') AND x.rn = 1
                          AND NOT EXISTS (SELECT 1 FROM platform.legal_acceptance a WHERE a.document_id = x.id AND a.company_id = :c)
                        ORDER BY x.st = 'PLANNED', x.effective_on, x.id""".formatted(STATUS))
                .param("c", companyId)
                .query((rs, n) -> localized(rs, locale))
                .list());
    }

    /**
     * Qabul: kompaniya — sessiyadan (soʻrovdan emas); versiya amaldagi yoki rejalashtirilgan boʻlishi kerak (arxiv — 409). Takror — jim
     * (kompaniya bir marta qabul qiladi). Auditga yoziladi.
     */
    void accept(long companyId, long employeeId, String fullName, long id, String ip, String userAgent) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            String status = jdbc.sql("SELECT %s FROM platform.legal_document d WHERE d.id = :id".formatted(STATUS)).param("id", id)
                    .query(String.class).optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
            if (Status.valueOf(status) == Status.ARCHIVED) {
                throw YuzplusException.conflict("legal.archived");
            }
            int added = jdbc.sql("""
                            INSERT INTO platform.legal_acceptance (document_id, company_id, employee_id, full_name, ip, user_agent)
                            VALUES (:d, :c, :e, :n, :ip, :ua) ON CONFLICT (document_id, company_id) DO NOTHING""")
                    .param("d", id).param("c", companyId).param("e", employeeId).param("n", cut(fullName, 200))
                    .param("ip", cut(ip, 64)).param("ua", cut(userAgent, 300)).update();
            if (added > 0) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("document", id);
                details.put("employee", employeeId);
                details.put("name", cut(fullName, 200));
                admins.audit(null, "platform.legalAccept", companyId, details, ip);
            }
        }));
    }

    private void exists(long id) {
        if (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.legal_document WHERE id = :id)").param("id", id).query(Boolean.class).single()) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    private static PendingLegal localized(ResultSet rs, Locale locale) throws SQLException {
        String summary = rs.getString(5);
        String body = rs.getString(7);
        if ("ru".equals(locale.getLanguage()) && rs.getString(6) != null) {
            summary = rs.getString(6);
        } else if ("Cyrl".equals(locale.getScript())) {
            summary = UzTranslit.toCyrl(summary);
        }
        if ("ru".equals(locale.getLanguage()) && rs.getString(8) != null) {
            body = rs.getString(8);
        } else if ("Cyrl".equals(locale.getScript())) {
            body = UzTranslit.toCyrl(body);
        }
        List<String> changes = Arrays.stream(summary.split("\\R")).map(s -> s.replaceFirst("^[\\s•\\-*]+", "").strip())
                .filter(s -> !s.isEmpty()).toList();
        return new PendingLegal(rs.getLong(1), Kind.valueOf(rs.getString(2)), rs.getString(3), rs.getDate(4).toLocalDate(),
                "CURRENT".equals(rs.getString(9)), changes, body);
    }

    /** Hujjat matni — qatorlar saqlanadi (TAB va yangi qatordan boshqa boshqaruv belgilari tashlanadi). */
    private static String body(String s) {
        if (s == null) {
            return null;
        }
        String t = s.replace("\r\n", "\n").replaceAll("[\\p{Cntrl}\\p{Cf}&&[^\\n\\t]]", "").strip();
        return t.isEmpty() ? null : t;
    }

    /** «2.10» > «2.9»: raqamlar boʻyicha solishtirish. */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }

    private static String cut(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}
