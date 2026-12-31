package uz.yuzplus.identity.security;

import io.swagger.v3.oas.annotations.media.Schema;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uz.yuzplus.shared.audit.AuditEntry;
import uz.yuzplus.shared.audit.AuditLog;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.security.Actor;
import uz.yuzplus.shared.security.ScreenScope;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * TVM-1: «ekran kaliti» — televizor ekrani uchun faqat koʻrish tokeni. Token {@code tv1.<kompaniya>.<sir>} (256 bit sir) faqat
 * yaratilganda bir marta qaytariladi; bazada SHA-256 xeshi. Kalit {@code X-Screen-Key} sarlavhasida keladi ({@link ScreenKeyFilter})
 * va faqat {@code /api/screen/**} ga kiradi. Bekor qilingan kalit keyingi soʻrovdayoq ishlamaydi (har soʻrovda bazadan tekshiriladi).
 * Yaratish, bekor qilish va ishlatish (soatiga bir marta — ekran har 30 soniyada soʻraydi) auditga yoziladi.
 */
@Service
public class ScreenKeys {

    public static final String HEADER = "X-Screen-Key";
    public static final List<String> KINDS = List.of("WAREHOUSE", "MANAGER");
    private static final String PREFIX = "tv1.";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Schema(name = "ScreenKeyRow")
    public record Row(long id, String name, @Schema(allowableValues = {"WAREHOUSE", "MANAGER"}) String kind,
            @Schema(nullable = true, description = "null — butun kompaniya") Long branchId, @Schema(nullable = true) String branchName,
            String createdBy, Instant createdAt, @Schema(nullable = true) Instant lastUsedAt, @Schema(nullable = true) Instant revokedAt) {}

    @Schema(name = "ScreenKeyIssued")
    public record Issued(@Schema(description = "Ekran kaliti — faqat shu javobda bir marta koʻrsatiladi") String token, Row key) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;

    ScreenKeys(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /** Yangi kalit. Filial — xodim doirasida; butun kompaniya ({@code branchId = null}) — faqat barcha filiallarni koʻradigan. */
    @Transactional
    public Issued create(Actor actor, String name, String kind, Long branchId) {
        if (!KINDS.contains(kind)) {
            throw YuzplusException.badRequest("screen.kindInvalid");
        }
        checkScope(actor, branchId);
        String token = newToken(TenantContext.effective().companyId());
        long id = jdbc.sql("""
                INSERT INTO screen_key (name, kind, branch_id, token_hash, created_by)
                VALUES (:n, :k, :b, :h, :e) RETURNING id""")
                .param("n", name.strip())
                .param("k", kind)
                .param("b", branchId)
                .param("h", MobileTokens.hash(token))
                .param("e", actor.employeeId())
                .query(Long.class)
                .single();
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", name.strip());
        after.put("kind", kind);
        after.put("branch", branchId == null ? "ALL" : branchId);
        audit.record(AuditEntry.of("screen.keyCreated", "screen_key", id).change(null, after), actor);
        return new Issued(token, row(id).orElseThrow());
    }

    /** Roʻyxat: barcha filiallarni koʻradigan — hammasi; aks holda faqat oʻz filiali kalitlari. Xesh qaytarilmaydi. */
    @Transactional(readOnly = true)
    public List<Row> list(Actor actor) {
        return jdbc.sql(SELECT + " WHERE (:all OR k.branch_id = :b) ORDER BY k.revoked_at IS NOT NULL, k.created_at DESC, k.id DESC")
                .param("all", actor.allBranches())
                .param("b", actor.branchId() == null ? -1L : actor.branchId())
                .query(ScreenKeys::map)
                .list();
    }

    /** Bekor qilish — darhol (keyingi soʻrovdan) ishlamaydi. Allaqachon bekor qilingan — oʻzgarishsiz. */
    @Transactional
    public Row revoke(Actor actor, long id) {
        Row row = row(id).orElseThrow(() -> YuzplusException.notFound("error.notFound"));
        if (row.branchId() == null ? !actor.allBranches() : !actor.canAccessBranch(row.branchId())) {
            throw YuzplusException.notFound("error.notFound");
        }
        int n = jdbc.sql("UPDATE screen_key SET revoked_at = now(), revoked_by = :e WHERE id = :id AND revoked_at IS NULL")
                .param("e", actor.employeeId())
                .param("id", id)
                .update();
        if (n > 0) {
            audit.record(AuditEntry.of("screen.keyRevoked", "screen_key", id), actor);
        }
        return row(id).orElseThrow();
    }

    /**
     * Kalit haqiqiy, bekor qilinmagan va yaratuvchi xodim hali faol boʻlsa — ekran doirasi (bazaga hech narsa yozilmaydi). Rahbar
     * ekrani kaliti uchun yaratuvchida pul va qarz raqamlarini koʻrish ruxsati ({@code reports.all}/{@code reports.view} va
     * {@code cdebt.view}) hali ham boʻlishi shart — ruxsat olib tashlansa yoki xodim bloklansa, kalit keyingi soʻrovdayoq ishlamaydi.
     * Yaratuvchining hozirgi filial doirasi va {@code settings.security} ruxsati ham har soʻrovda tekshiriladi.
     * Kompaniya — chaqiruvchi tokendagi kompaniyaga oʻtgan boʻladi ({@link ScreenKeyFilter}).
     */
    @Transactional(readOnly = true)
    public Optional<ScreenScope> resolve(String token) {
        if (token == null || token.length() > 128 || !token.startsWith(PREFIX)) {
            return Optional.empty();
        }
        record Key(long id, String kind, Long branchId, String name, long roleId, String status, String roleCode, boolean grant,
                Long creatorBranch) {}
        var key = jdbc.sql("""
                SELECT k.id, k.kind, k.branch_id, k.name, e.role_id, e.status, r.code, (e.all_branches OR r.scope = 'all'), e.branch_id
                FROM screen_key k JOIN employee e ON e.id = k.created_by JOIN role r ON r.id = e.role_id
                WHERE k.token_hash = :h AND k.revoked_at IS NULL""")
                .param("h", MobileTokens.hash(token))
                .query((rs, i) -> new Key(rs.getLong(1), rs.getString(2), rs.getObject(3, Long.class), rs.getString(4), rs.getLong(5),
                        rs.getString(6), rs.getString(7), rs.getBoolean(8), rs.getObject(9, Long.class)))
                .optional();
        if (key.isEmpty() || !"ACTIVE".equals(key.get().status())) {
            return Optional.empty();
        }
        Key k = key.get();
        // Yaratuvchining HOZIRGI filial doirasi — yaratishdagi qoida (checkScope) bilan bir xil.
        Actor creator = new Actor(0L, k.creatorBranch(), YuzplusPrincipal.allBranches(k.roleCode(), k.grant()));
        if (k.branchId() == null ? !creator.allBranches() : !creator.canAccessBranch(k.branchId())) {
            return Optional.empty();
        }
        Set<String> perms = Set.copyOf(jdbc.sql("SELECT permission_key FROM role_permission WHERE role_id = :r")
                .param("r", k.roleId()).query(String.class).list());
        if (!perms.contains("settings.security") || ("MANAGER".equals(k.kind()) && !managerAllowed(perms))) {
            return Optional.empty();
        }
        return Optional.of(new ScreenScope(k.id(), k.kind(), k.branchId(), k.name(), perms));
    }

    /** Rahbar ekrani pul va qarz raqamlarini koʻrsatadi — yaratish va har ishlatishda bir xil qoida ({@link ScreenKeyController}). */
    static boolean managerAllowed(Set<String> perms) {
        return (perms.contains("reports.all") || perms.contains("reports.view")) && perms.contains("cdebt.view");
    }

    /**
     * Tekshiruvlardan (kalit, «Yangi imkoniyatlar» kaliti) oʻtgan ekran — autentifikatsiya. Ishlatish ({@code last_used_at} va
     * {@code screen.keyUsed} auditi) faqat shu yerda, soatiga bir marta (ekran har 30 soniyada soʻraydi).
     */
    @Transactional
    public UsernamePasswordAuthenticationToken use(ScreenScope s) {
        int used = jdbc.sql("""
                UPDATE screen_key SET last_used_at = now()
                WHERE id = :id AND (last_used_at IS NULL OR last_used_at < now() - interval '1 hour')""")
                .param("id", s.keyId())
                .update();
        if (used > 0) {
            audit.record(AuditEntry.of("screen.keyUsed", "screen_key", s.keyId()), null);
        }
        return new UsernamePasswordAuthenticationToken(s, null, List.of(new SimpleGrantedAuthority(s.authority())));
    }

    /** Tokendagi kompaniya ({@code tv1.<id>.<sir>}); notoʻgʻri koʻrinish — boʻsh. */
    static Optional<Long> companyOf(String token) {
        if (token == null || !token.startsWith(PREFIX)) {
            return Optional.empty();
        }
        int dot = token.indexOf('.', PREFIX.length());
        if (dot < 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(token.substring(PREFIX.length(), dot)));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    static String newToken(long companyId) {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return PREFIX + companyId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static void checkScope(Actor actor, Long branchId) {
        if (branchId == null ? !actor.allBranches() : !actor.canAccessBranch(branchId)) {
            throw YuzplusException.notFound("error.notFound");
        }
    }

    private static final String SELECT = """
            SELECT k.id, k.name, k.kind, k.branch_id, b.name AS branch_name, e.full_name AS created_by, k.created_at, k.last_used_at, k.revoked_at
            FROM screen_key k LEFT JOIN branch b ON b.id = k.branch_id JOIN employee e ON e.id = k.created_by""";

    private Optional<Row> row(long id) {
        return jdbc.sql(SELECT + " WHERE k.id = :id").param("id", id).query(ScreenKeys::map).optional();
    }

    private static Row map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Row(rs.getLong("id"), rs.getString("name"), rs.getString("kind"), rs.getObject("branch_id", Long.class),
                rs.getString("branch_name"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                instant(rs.getTimestamp("last_used_at")), instant(rs.getTimestamp("revoked_at")));
    }

    private static Instant instant(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
