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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.pdf.PdfDocument;
import uz.yuzplus.shared.pdf.PdfFormat;
import uz.yuzplus.shared.pdf.PdfRenderer;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.text.Texts;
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
            List<LegalVersion> versions,
            @Schema(nullable = true, description = "SA6-6b: ochiq qoralama (eʼlon qilinmagan; hech kimga koʻrinmaydi)") LegalDraft draft) {}

    /** SA6-6b: qoralama — roʻyxatda «Qoralama» holati bilan. */
    record LegalDraft(long id, @Schema(nullable = true) String version, @Schema(nullable = true) LocalDate effectiveOn,
            @Schema(nullable = true) String summaryLatn, Instant updatedAt, String author) {}

    /** SA6-6b: qoralamani tahrirlash uchun toʻliq matn. {@code rowVersion} — saqlashda qaytariladi (optimistik qulf). */
    record LegalDraftText(long id, Kind kind, @Schema(nullable = true) String version, @Schema(nullable = true) LocalDate effectiveOn,
            @Schema(nullable = true) String summaryLatn, @Schema(nullable = true) String summaryRu, @Schema(nullable = true) String bodyLatn,
            @Schema(nullable = true) String bodyRu, long rowVersion, Instant updatedAt) {}

    /** SA6-6b: qoralama maydonlari — hammasi ixtiyoriy (tur — yaratishda majburiy, keyin oʻzgarmaydi); toʻliq tekshiruv — eʼlonda. */
    record LegalDraftInput(@Schema(nullable = true, description = "Faqat yaratishda") Kind kind,
            @Schema(nullable = true, maxLength = VERSION_MAX, pattern = VERSION_PATTERN) String version,
            @Schema(nullable = true) LocalDate effectiveOn, @Schema(nullable = true, maxLength = SUMMARY_MAX) String summaryLatn,
            @Schema(nullable = true, maxLength = SUMMARY_MAX) String summaryRu, @Schema(nullable = true, maxLength = BODY_MAX) String bodyLatn,
            @Schema(nullable = true, maxLength = BODY_MAX) String bodyRu,
            @Schema(nullable = true, description = "Tahrirlashda — oʻqilgan rowVersion (boshqa oynada oʻzgargan boʻlsa — 409)") Long rowVersion) {}

    /** SA6-6b: yangi kompaniya ustasi — amaldagi versiyalar (ustada qabul qilinadi). */
    record CurrentLegal(long id, Kind kind, String version, LocalDate effectiveOn) {}

    record LegalOverview(@Schema(description = "Ishlayotgan kompaniyalar soni (Faol + Sinov)") int companies,
            @Schema(description = "Eng erta kuchga kirish sanasi (bugun + 30 kun)") LocalDate earliestEffective, List<LegalKind> kinds) {}

    record LegalDocumentText(long id, Kind kind, String version, LocalDate effectiveOn, String summaryLatn, @Schema(nullable = true) String summaryRu,
            String bodyLatn, @Schema(nullable = true) String bodyRu) {}

    record NotAccepted(long companyId, String name, String status,
            @Schema(nullable = true, description = "SA6-6b: kompaniya administratori (Direktor / Bosh administrator; oxirgi kirgani)") String adminName,
            @Schema(nullable = true, description = "SA6-6b: administratorning oxirgi kirishi; null — hali kirmagan yoki oʻqib boʻlmadi")
            Instant adminLastLoginAt) {}

    record NewLegalVersion(Kind kind, @Schema(maxLength = VERSION_MAX, pattern = VERSION_PATTERN) String version, LocalDate effectiveOn,
            @Schema(maxLength = SUMMARY_MAX, description = "Oʻzgarishlar qisqacha (har qator — bitta band)") String summaryLatn,
            @Schema(nullable = true, maxLength = SUMMARY_MAX) String summaryRu, @Schema(maxLength = BODY_MAX) String bodyLatn,
            @Schema(nullable = true, maxLength = BODY_MAX) String bodyRu) {}

    /** ERP: qabul kutilayotgan versiya (foydalanuvchi tilida). {@code blocking} — kuchga kirgan: «Keyinroq» yoʻq. */
    record PendingLegal(long id, Kind kind, String version, LocalDate effectiveOn, boolean blocking, List<String> changes, String body) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PlatformAdmins admins;
    private final PdfRenderer pdf;
    private final Texts texts;
    /** SA6-6b: eʼlon qilingan versiyalar PDF keshi (xotirada, cheklangan). */
    private final LegalPdfCache pdfCache = new LegalPdfCache();

    PlatformLegal(JdbcClient jdbc, TransactionTemplate tx, PlatformAdmins admins, PdfRenderer pdf, Texts texts) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.admins = admins;
        this.pdf = pdf;
        this.texts = texts;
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
            int companies = jdbc.sql("SELECT count(*) FROM platform.company WHERE NOT technical AND status IN " + WORKING).query(Integer.class).single();
            record KindDraft(Kind kind, LegalDraft draft) {}
            List<KindDraft> drafts = jdbc.sql("""
                            SELECT d.id, d.kind, d.version, d.effective_on, d.summary_latn, d.updated_at, COALESCE(pa.full_name, ac.login)
                            FROM platform.legal_draft d
                            JOIN platform.account ac ON ac.id = d.updated_by
                            LEFT JOIN platform.platform_admin pa ON pa.account_id = d.updated_by
                            WHERE d.published_document_id IS NULL""")
                    .query((rs, n) -> new KindDraft(Kind.valueOf(rs.getString(2)), new LegalDraft(rs.getLong(1), rs.getString(3),
                            date(rs, 4), rs.getString(5), instant(rs, 6), rs.getString(7))))
                    .list();
            List<LegalKind> kinds = new ArrayList<>();
            for (Kind k : Kind.values()) {
                List<LegalVersion> vs = rows.stream().filter(r -> r.kind() == k).toList();
                LegalVersion cur = vs.stream().filter(r -> r.status() == Status.CURRENT).findFirst().orElse(null);
                LegalDraft draft = drafts.stream().filter(d -> d.kind() == k).map(KindDraft::draft).findFirst().orElse(null);
                kinds.add(new LegalKind(k, cur == null ? null : cur.version(), cur == null ? 0 : cur.accepted(), vs, draft));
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

    /**
     * Versiyani qabul qilmagan ishlayotgan kompaniyalar (dizayn G — «Qabul qilmaganlar»). SA6-6b: har biriga — administrator
     * (faol, {@code settings.security} ruxsatli: Direktor / Bosh administrator; bir nechta boʻlsa — oxirgi kirgani) ismi va oxirgi kirishi
     * (kompaniya «xonasi»dan; oʻqib boʻlmasa — null, roʻyxat baribir chiqadi).
     */
    List<NotAccepted> notAccepted(long id) {
        record Row(long id, String name, String status, String schema) {}
        List<Row> rows = TenantContext.callPlatform(() -> {
            exists(id);
            return jdbc.sql("""
                            SELECT c.id, c.name, c.status, c.schema_name FROM platform.company c
                            WHERE c.status IN %s AND NOT c.technical
                              AND NOT EXISTS (SELECT 1 FROM platform.legal_acceptance a WHERE a.document_id = :id AND a.company_id = c.id)
                            ORDER BY c.name, c.id LIMIT 1000""".formatted(WORKING))
                    .param("id", id)
                    .query((rs, n) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                    .list();
        });
        Map<Long, CompanyAdmin> found = companyAdmins(rows.stream().map(r -> new Tenant(r.id(), r.schema())).toList());
        return rows.stream().map(r -> {
            CompanyAdmin a = found.get(r.id());
            return new NotAccepted(r.id(), r.name(), r.status(), a == null ? null : a.name(), a == null ? null : a.lastLoginAt());
        }).toList();
    }

    record CompanyAdmin(String name, Instant lastLoginAt) {}

    /** Bitta soʻrovdagi kompaniyalar soni (UNION ALL qismlari). */
    static final int ADMIN_BATCH = 100;

    /**
     * Koʻp kompaniya administratori — N+1 oʻrniga partiyalab: har {@link #ADMIN_BATCH} ta kompaniyaga bitta {@code UNION ALL} soʻrovi
     * (sxema nomi bilan: {@code c_0002.employee}; platforma kontekstida — ulanish foydalanuvchisi barcha sxemalarni oʻqiydi). Sxema nomi
     * {@link Tenant} konstruktorida qatʼiy naqsh bilan tekshirilgan, kompaniya id — son, shuning uchun SQL ga matn sifatida qoʻyiladi.
     * Partiya yiqilsa (masalan, bitta sxema yoʻq yoki migratsiyasi orqada) — shu partiya eski usulda, har kompaniya alohida
     * ({@link #admin}; oʻqib boʻlmagani — null): natija avvalgidek, roʻyxat baribir chiqadi. Topilmagan kompaniya — kalit yoʻq.
     */
    Map<Long, CompanyAdmin> companyAdmins(List<Tenant> tenants) {
        Map<Long, CompanyAdmin> out = new LinkedHashMap<>();
        for (int from = 0; from < tenants.size(); from += ADMIN_BATCH) {
            List<Tenant> part = tenants.subList(from, Math.min(tenants.size(), from + ADMIN_BATCH));
            try {
                out.putAll(adminBatch(part));
            } catch (RuntimeException e) {
                for (Tenant t : part) {
                    CompanyAdmin a = admin(t);
                    if (a != null) {
                        out.put(t.companyId(), a);
                    }
                }
            }
        }
        return out;
    }

    private Map<Long, CompanyAdmin> adminBatch(List<Tenant> part) {
        StringBuilder sql = new StringBuilder();
        for (Tenant t : part) {
            if (!sql.isEmpty()) {
                sql.append("\nUNION ALL\n");
            }
            String s = t.schema();
            sql.append("""
                    (SELECT CAST(%d AS bigint), e.full_name, e.last_login_at FROM %s.employee e
                     WHERE e.status = 'ACTIVE'
                       AND EXISTS (SELECT 1 FROM %s.role_permission rp WHERE rp.role_id = e.role_id AND rp.permission_key = :p)
                     ORDER BY e.last_login_at DESC NULLS LAST, e.id LIMIT 1)""".formatted(t.companyId(), s, s));
        }
        record Found(long companyId, CompanyAdmin admin) {}
        List<Found> rows = TenantContext.callPlatform(() -> jdbc.sql(sql.toString())
                .param("p", CompanyLegalController.ADMIN)
                .query((rs, n) -> new Found(rs.getLong(1), new CompanyAdmin(rs.getString(2), instant(rs, 3))))
                .list());
        Map<Long, CompanyAdmin> out = new LinkedHashMap<>();
        rows.forEach(f -> out.put(f.companyId(), f.admin()));
        return out;
    }

    /** Kompaniya administratori: faol, {@code settings.security} ruxsatli; oxirgi kirgani (hali kirmagan — eng birinchisi). */
    private CompanyAdmin admin(Tenant tenant) {
        try {
            return TenantContext.callAs(tenant, () -> jdbc.sql("""
                            SELECT e.full_name, e.last_login_at FROM employee e
                            WHERE e.status = 'ACTIVE'
                              AND EXISTS (SELECT 1 FROM role_permission rp WHERE rp.role_id = e.role_id AND rp.permission_key = :p)
                            ORDER BY e.last_login_at DESC NULLS LAST, e.id LIMIT 1""")
                    .param("p", CompanyLegalController.ADMIN)
                    .query((rs, n) -> new CompanyAdmin(rs.getString(1), instant(rs, 2)))
                    .optional().orElse(null));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Eʼlon: kuchga kirish ≥ bugun + 30 kun (400), versiya va sana shu turda oxirgisidan katta (409). Auditga yoziladi. */
    long publish(NewLegalVersion in, long me, String ip) {
        Clean c = clean(in);
        return TenantContext.callPlatform(() -> tx.execute(st -> insert(c, me, ip, null)));
    }

    /** Tekshirilgan eʼlon maydonlari. */
    private record Clean(Kind kind, String version, LocalDate effectiveOn, String summary, String summaryRu, String body, String bodyRu) {}

    private static Clean clean(NewLegalVersion in) {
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
        tooLong(summary, summaryRu, body, bodyRu);
        return new Clean(in.kind(), version, in.effectiveOn(), summary, summaryRu, body, bodyRu);
    }

    private static void tooLong(String summary, String summaryRu, String body, String bodyRu) {
        if ((summary != null && summary.length() > SUMMARY_MAX) || (summaryRu != null && summaryRu.length() > SUMMARY_MAX)
                || (body != null && body.length() > BODY_MAX) || (bodyRu != null && bodyRu.length() > BODY_MAX)) {
            throw YuzplusException.badRequest("legal.tooLong", SUMMARY_MAX, BODY_MAX);
        }
    }

    /** Tranzaksiya ichida: qulf, sana va tartib qoidalari, yozuv, audit ({@code draft} — qaysi qoralamadan). */
    private long insert(Clean in, long me, String ip, Long draft) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('platform.legal_document'))").query((rs, n) -> 1).single();
        LocalDate earliest = today().plusDays(NOTICE_DAYS);
        if (in.effectiveOn() == null || in.effectiveOn().isBefore(earliest)) {
            throw YuzplusException.badRequest("legal.tooEarly", NOTICE_DAYS, earliest.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")));
        }
        record Last(String version, LocalDate on) {}
        List<Last> last = jdbc.sql("SELECT version, effective_on FROM platform.legal_document WHERE kind = :k ORDER BY effective_on DESC")
                .param("k", in.kind().name()).query((rs, n) -> new Last(rs.getString(1), rs.getDate(2).toLocalDate())).list();
        if (last.stream().anyMatch(l -> l.version().equals(in.version()))) {
            throw YuzplusException.conflict("legal.versionExists", in.version());
        }
        if (!last.isEmpty() && (!in.effectiveOn().isAfter(last.get(0).on()) || compare(in.version(), last.get(0).version()) <= 0)) {
            throw YuzplusException.conflict("legal.notAfterLast", last.get(0).version());
        }
        long id = jdbc.sql("""
                        INSERT INTO platform.legal_document (kind, version, summary_latn, summary_ru, body_latn, body_ru, effective_on, published_by)
                        VALUES (:k, :v, :s, :sr, :b, :br, :e, :me) RETURNING id""")
                .param("k", in.kind().name()).param("v", in.version()).param("s", in.summary()).param("sr", in.summaryRu()).param("b", in.body())
                .param("br", in.bodyRu()).param("e", Date.valueOf(in.effectiveOn())).param("me", me)
                .query(Long.class).single();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("document", id);
        details.put("kind", in.kind().name());
        details.put("version", in.version());
        details.put("effectiveOn", in.effectiveOn().toString());
        if (draft != null) {
            details.put("draft", draft);
        }
        admins.audit(me, "platform.legalPublish", null, details, ip);
        return id;
    }

    // ---- SA6-6b: qoralama ----

    /** Qoralama yaratish: tur majburiy; shu turda ochiq qoralama boʻlsa — 409. Auditga yoziladi. */
    long createDraft(LegalDraftInput in, long me, String ip) {
        if (in.kind() == null) {
            throw YuzplusException.badRequest("legal.kindRequired");
        }
        DraftFields f = draftFields(in);
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            long id;
            try {
                id = jdbc.sql("""
                                INSERT INTO platform.legal_draft (kind, version, summary_latn, summary_ru, body_latn, body_ru, effective_on,
                                                                  created_by, updated_by)
                                VALUES (:k, :v, :s, :sr, :b, :br, :e, :me, :me) RETURNING id""")
                        .param("k", in.kind().name()).param("v", f.version()).param("s", f.summary()).param("sr", f.summaryRu())
                        .param("b", f.body()).param("br", f.bodyRu()).param("e", f.effectiveOn() == null ? null : Date.valueOf(f.effectiveOn()))
                        .param("me", me).query(Long.class).single();
            } catch (DuplicateKeyException e) {
                throw YuzplusException.conflict("legal.draftExists");
            }
            admins.audit(me, "platform.legalDraftSave", null, draftDetails(id, in.kind(), f.version()), ip);
            return id;
        }));
    }

    /** Qoralamani saqlash: eʼlon qilingani — 409 ({@code legal.draftPublished}), boshqa oynada oʻzgargani — 409 ({@code legal.draftStale}). */
    void updateDraft(long id, LegalDraftInput in, long me, String ip) {
        DraftFields f = draftFields(in);
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            DraftHead h = lockDraft(id);
            if (in.rowVersion() != null && in.rowVersion() != h.rowVersion()) {
                throw YuzplusException.conflict("legal.draftStale");
            }
            jdbc.sql("""
                            UPDATE platform.legal_draft SET version = :v, summary_latn = :s, summary_ru = :sr, body_latn = :b, body_ru = :br,
                                   effective_on = :e, updated_by = :me, updated_at = now(), row_version = row_version + 1
                            WHERE id = :id""")
                    .param("v", f.version()).param("s", f.summary()).param("sr", f.summaryRu()).param("b", f.body()).param("br", f.bodyRu())
                    .param("e", f.effectiveOn() == null ? null : Date.valueOf(f.effectiveOn())).param("me", me).param("id", id).update();
            admins.audit(me, "platform.legalDraftSave", null, draftDetails(id, h.kind(), f.version()), ip);
        }));
    }

    /** Qoralama matni (faqat ochiq qoralama; eʼlon qilingani — 404, u endi versiyalar roʻyxatida). */
    LegalDraftText draft(long id) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT id, kind, version, effective_on, summary_latn, summary_ru, body_latn, body_ru, row_version, updated_at
                        FROM platform.legal_draft WHERE id = :id AND published_document_id IS NULL""")
                .param("id", id)
                .query((rs, n) -> new LegalDraftText(rs.getLong(1), Kind.valueOf(rs.getString(2)), rs.getString(3), date(rs, 4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getLong(9), instant(rs, 10)))
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound")));
    }

    /** Ochiq qoralamani oʻchirish (eʼlon qilingani — 409). Auditga yoziladi. */
    void deleteDraft(long id, long me, String ip) {
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            DraftHead h = lockDraft(id);
            jdbc.sql("DELETE FROM platform.legal_draft WHERE id = :id").param("id", id).update();
            admins.audit(me, "platform.legalDraftDelete", null, draftDetails(id, h.kind(), h.version()), ip);
        }));
    }

    /**
     * Qoralamadan eʼlon: eʼlon qoidalari (≥ 30 kun, tartib, matn) toʻliq tekshiriladi; versiya yoziladi va qoralama unga bogʻlanib qotadi —
     * bitta tranzaksiyada. {@code rowVersion} berilsa va mos kelmasa — 409 (koʻrilmagan oʻzgarish eʼlon qilinmasin).
     */
    long publishDraft(long id, Long rowVersion, long me, String ip) {
        return TenantContext.callPlatform(() -> tx.execute(st -> {
            DraftHead h = lockDraft(id);
            if (rowVersion != null && rowVersion != h.rowVersion()) {
                throw YuzplusException.conflict("legal.draftStale");
            }
            LegalDraftText d = draft(id);
            Clean c = clean(new NewLegalVersion(d.kind(), d.version(), d.effectiveOn(), d.summaryLatn(), d.summaryRu(), d.bodyLatn(), d.bodyRu()));
            long doc = insert(c, me, ip, id);
            jdbc.sql("UPDATE platform.legal_draft SET published_document_id = :d, published_at = now() WHERE id = :id")
                    .param("d", doc).param("id", id).update();
            return doc;
        }));
    }

    private record DraftFields(String version, LocalDate effectiveOn, String summary, String summaryRu, String body, String bodyRu) {}

    private record DraftHead(Kind kind, String version, long rowVersion) {}

    /** Qoralama maydonlari: boʻsh — null; versiya berilsa — format; uzunlik. */
    private static DraftFields draftFields(LegalDraftInput in) {
        String version = in.version() == null || in.version().isBlank() ? null : in.version().strip();
        if (version != null && (version.length() > VERSION_MAX || !version.matches(VERSION_PATTERN))) {
            throw YuzplusException.badRequest("legal.version");
        }
        String summary = PlatformAnnouncements.clean(in.summaryLatn());
        String summaryRu = PlatformAnnouncements.clean(in.summaryRu());
        String body = body(in.bodyLatn());
        String bodyRu = body(in.bodyRu());
        tooLong(summary, summaryRu, body, bodyRu);
        return new DraftFields(version, in.effectiveOn(), summary, summaryRu, body, bodyRu);
    }

    /** Ochiq qoralamani qulflash (tranzaksiya ichida): yoʻq — 404, eʼlon qilingan — 409. */
    private DraftHead lockDraft(long id) {
        record Row(DraftHead head, boolean published) {}
        Row r = jdbc.sql("SELECT kind, version, row_version, published_document_id IS NOT NULL FROM platform.legal_draft WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Row(new DraftHead(Kind.valueOf(rs.getString(1)), rs.getString(2), rs.getLong(3)), rs.getBoolean(4)))
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (r.published()) {
            throw YuzplusException.conflict("legal.draftPublished");
        }
        return r.head();
    }

    private static Map<String, Object> draftDetails(long id, Kind kind, String version) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draft", id);
        details.put("kind", kind.name());
        if (version != null) {
            details.put("version", version);
        }
        return details;
    }

    // ---- SA6-6b: yangi kompaniya ustasi ----

    /** Har tur uchun amaldagi (kuchga kirgan) versiya — ustada koʻrsatiladi va qabul qilinadi. */
    List<CurrentLegal> current() {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT d.id, d.kind, d.version, d.effective_on FROM platform.legal_document d
                        WHERE (%s) = 'CURRENT' ORDER BY d.kind""".formatted(STATUS))
                .query((rs, n) -> new CurrentLegal(rs.getLong(1), Kind.valueOf(rs.getString(2)), rs.getString(3), rs.getDate(4).toLocalDate()))
                .list());
    }

    /**
     * Kompaniya yaratishdan OLDIN: ustada belgilangan versiyalar aynan hozirgi amaldagilar boʻlishi shart. Amaldagi versiya boʻlsa-yu,
     * roʻyxat berilmasa — 400 ({@code legal.onboardingRequired}); farq qilsa (oraliqda yangi versiya kuchga kirgan) — 409
     * ({@code legal.onboardingStale}). Amaldagi versiya yoʻq boʻlsa — tekshiruv yoʻq.
     */
    List<Long> checkOnboarding(List<Long> accepted) {
        List<Long> cur = current().stream().map(CurrentLegal::id).sorted().toList();
        if (cur.isEmpty()) {
            return List.of();
        }
        if (accepted == null || accepted.isEmpty()) {
            throw YuzplusException.badRequest("legal.onboardingRequired");
        }
        if (!accepted.stream().distinct().sorted().toList().equals(cur)) {
            throw YuzplusException.conflict("legal.onboardingStale");
        }
        return cur;
    }

    /**
     * Ustada qabul: yangi kompaniya nomidan (uning Direktori — {@code employeeLogin}) qabul yozuvi va audit (kim — super admin).
     * Mavjud qabul mexanizmi bilan bir xil jadval; takror — jim.
     */
    void acceptOnboarding(Tenant tenant, String employeeLogin, List<Long> ids, long me, String ip, String userAgent) {
        acceptOnboarding(tenant, employeeLogin, ids, me, ip, userAgent, null);
    }

    /**
     * Xuddi shunday, {@code sameTx} (masalan, «kompaniya yaratildi» auditi) — qabul yozuvlari bilan BITTA platforma tranzaksiyasida:
     * biri yiqilsa, hech biri yozilmaydi. Kompaniya xodimi tranzaksiyadan OLDIN oʻqiladi — tranzaksiyaga bogʻlangan ulanish platforma
     * sxemasida, uning ichida kompaniya sxemasiga oʻtib boʻlmaydi.
     */
    void acceptOnboarding(Tenant tenant, String employeeLogin, List<Long> ids, long me, String ip, String userAgent, Runnable sameTx) {
        if (ids.isEmpty() && sameTx == null) {
            return;
        }
        record Emp(long id, String name) {}
        Emp e = ids.isEmpty() ? null : TenantContext.callAs(tenant, () -> jdbc.sql("SELECT id, full_name FROM employee WHERE login = :l")
                .param("l", employeeLogin).query((rs, n) -> new Emp(rs.getLong(1), rs.getString(2))).single());
        TenantContext.runPlatform(() -> tx.executeWithoutResult(st -> {
            if (sameTx != null) {
                sameTx.run();
            }
            for (long id : ids) {
                int added = jdbc.sql("""
                                INSERT INTO platform.legal_acceptance (document_id, company_id, employee_id, full_name, ip, user_agent)
                                VALUES (:d, :c, :e, :n, :ip, :ua) ON CONFLICT (document_id, company_id) DO NOTHING""")
                        .param("d", id).param("c", tenant.companyId()).param("e", e.id()).param("n", cut(e.name(), 200))
                        .param("ip", cut(ip, 64)).param("ua", cut(userAgent, 300)).update();
                if (added > 0) {
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("document", id);
                    details.put("employee", e.id());
                    details.put("name", cut(e.name(), 200));
                    details.put("onboarding", true);
                    admins.audit(me, "platform.legalAccept", tenant.companyId(), details, ip);
                }
            }
        }));
    }

    // ---- SA6-6b: PDF ----

    /** Eʼlon qilingan versiya PDF (A4): sarlavha, kuchga kirish, oʻzgarishlar, toʻliq matn — berilgan tilda (ruscha yoʻq — oʻzbekcha). */
    PdfDocument pdf(long id, Locale locale) {
        record Doc(PendingLegal text, Instant publishedAt) {}
        Doc d = TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT d.id, d.kind, d.version, d.effective_on, d.summary_latn, d.summary_ru, d.body_latn, d.body_ru, 'ARCHIVED',
                               d.published_at
                        FROM platform.legal_document d WHERE d.id = :id""")
                .param("id", id)
                .query((rs, n) -> new Doc(localized(rs, locale), instant(rs, 10)))
                .optional().orElseThrow(() -> YuzplusException.notFound("error.notFound")));
        PendingLegal p = d.text();
        // eʼlon qilingan versiya oʻzgarmaydi — PDF keshdan (kalit: id + til + matn xeshi; LegalPdfCache)
        return pdfCache.get(p.id(), locale.toLanguageTag(), () -> render(p, d.publishedAt(), locale), p.kind().name(), p.version(),
                p.effectiveOn().toString(), d.publishedAt().toString(), String.join("\n", p.changes()), p.body());
    }

    private PdfDocument render(PendingLegal p, Instant publishedAt, Locale locale) {
        String kind = texts.getIn(locale, "legal.pdf.kind." + p.kind().name());
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("title", kind);
        v.put("version", texts.getIn(locale, "legal.pdf.version", p.version()));
        v.put("effective", texts.getIn(locale, "legal.pdf.effective", PdfFormat.date(p.effectiveOn())));
        v.put("published", texts.getIn(locale, "legal.pdf.published", PdfFormat.date(LocalDate.ofInstant(publishedAt, PdfFormat.TASHKENT))));
        v.put("changesTitle", texts.getIn(locale, "legal.pdf.changes"));
        v.put("changes", p.changes());
        v.put("paragraphs", Arrays.stream(p.body().split("\\n")).map(String::stripTrailing).toList());
        return new PdfDocument(slug(p.kind()) + "-" + p.version(), pdf.render("legal-document", v));
    }

    /** Testlar uchun: keshdagi PDF lar soni. */
    int pdfCached() {
        return pdfCache.size();
    }

    private static String slug(Kind k) {
        return switch (k) {
            case OFFER -> "oferta";
            case PRIVACY -> "maxfiylik-siyosati";
            case PERSONAL_DATA -> "shaxsiy-malumotlar";
        };
    }

    /**
     * ERP: shu kompaniya qabul qilmagan versiyalar — har tur uchun amaldagi (bittagina; kuchga kirgan → {@code blocking}) va qabul
     * qilinmagan BARCHA rejalashtirilganlar ({@code effective_on} oʻsish tartibida: v2 01.02 va v3 01.03 boʻlsa — ikkalasi ham, avval v2,
     * aks holda 01.02 da v2 kutilmaganda bloklaydi). Arxiv koʻrsatilmaydi. Faqat administrator (Direktor / Bosh administrator) uchun.
     */
    List<PendingLegal> pending(long companyId, Locale locale) {
        return TenantContext.callPlatform(() -> jdbc.sql("""
                        SELECT * FROM (
                          SELECT d.id, d.kind, d.version, d.effective_on, d.summary_latn, d.summary_ru, d.body_latn, d.body_ru, %s AS st
                          FROM platform.legal_document d) x
                        WHERE x.st IN ('CURRENT', 'PLANNED')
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

    private static LocalDate date(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }

    private static Instant instant(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}
