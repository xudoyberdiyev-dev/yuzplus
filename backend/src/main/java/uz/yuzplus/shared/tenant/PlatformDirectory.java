package uz.yuzplus.shared.tenant;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Kirishdan OLDIN kompaniyani aniqlash (SA0-3): «100+ ID» login → aʼzolik, mobil token → yoʻnaltirish. Faqat
 * {@code platform} sxemasi oʻqiladi (kompaniya kontekstiga bogʻliq emas).
 *
 * <p>Topilmasa — 1-kompaniya: eski (1-reliz) holatda ham kirish ishlayversin; login global noyob boʻlgani uchun
 * 1-kompaniyada faqat shu kompaniyaning oʻz xodimi topiladi.
 */
@Component
public class PlatformDirectory {

    private final JdbcClient jdbc;
    private final Tenants tenants;
    private final TenantRoles roles;

    PlatformDirectory(JdbcClient jdbc, Tenants tenants, TenantRoles roles) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.roles = roles;
    }

    /** Login boʻyicha kompaniya: faol aʼzoliklardan oxirgi foydalanilgani (SA0-3b da 2+ boʻlsa — tanlash sahifasi). */
    public Tenant forLogin(String login) {
        return roles.platform(() -> jdbc.sql("""
                        SELECT c.id, c.schema_name FROM platform.account a
                        JOIN platform.membership m ON m.account_id = a.id AND m.status = 'ACTIVE'
                        JOIN platform.company c ON c.id = m.company_id AND c.status <> 'SUSPENDED'
                        WHERE a.login = :l AND a.status = 'ACTIVE'
                        ORDER BY m.last_used_at DESC NULLS LAST, c.id
                        LIMIT 1""")
                .param("l", login)
                .query((rs, n) -> new Tenant(rs.getLong(1), rs.getString(2)))
                .optional()
                .orElse(Tenant.DEFAULT));
    }

    /** «100+ ID» hisobi bloklanganmi (faol emas) — kirish va mobil token rad etiladi; hisobi yoʻq login — bloklanmagan. */
    public boolean accountBlocked(String login) {
        return roles.platform(() -> jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.account WHERE login = :l AND status <> 'ACTIVE')")
                .param("l", login)
                .query(Boolean.class)
                .single());
    }

    /**
     * Mobil token xeshi → kompaniya. Yoʻnaltirish yoʻq — 1-kompaniya (eski tokenlar); yoʻnaltirish bor, lekin kompaniya
     * toʻxtatilgan — {@link Tenant#NONE} (boshqa kompaniyaga tushib ketmaydi, soʻrov rad etiladi).
     */
    public Tenant forDeviceToken(String tokenHash) {
        return roles.platform(() -> jdbc.sql("""
                        SELECT c.id, c.schema_name, c.status FROM platform.device_route r
                        JOIN platform.company c ON c.id = r.company_id
                        WHERE r.token_hash = :h""")
                .param("h", tokenHash)
                .query((rs, n) -> "SUSPENDED".equals(rs.getString(3)) ? Tenant.NONE : new Tenant(rs.getLong(1), rs.getString(2)))
                .optional()
                .orElse(Tenant.DEFAULT));
    }

    /** «100+ ID» aʼzoligi: kompaniya va undagi xodim. */
    public record Membership(Tenant tenant, String companyName, long employeeId, Instant lastUsedAt) {}

    /** Hisobning faol aʼzoliklari (toʻxtatilmagan kompaniyalarda), oxirgi foydalanilgani birinchi. */
    public List<Membership> memberships(String login) {
        return roles.platform(() -> jdbc.sql("""
                        SELECT c.id, c.schema_name, c.name, m.employee_id, m.last_used_at FROM platform.account a
                        JOIN platform.membership m ON m.account_id = a.id AND m.status = 'ACTIVE'
                        JOIN platform.company c ON c.id = m.company_id AND c.status <> 'SUSPENDED'
                        WHERE a.login = :l AND a.status = 'ACTIVE'
                        ORDER BY m.last_used_at DESC NULLS LAST, c.id""")
                .param("l", login)
                .query((rs, n) -> new Membership(new Tenant(rs.getLong(1), rs.getString(2)), rs.getString(3), rs.getLong(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant()))
                .list());
    }

    /** Sessiyadagi kompaniya: faol (toʻxtatilmagan) boʻlsa; roʻyxat nomaʼlum boʻlsa — 503 ({@link Tenants#active()}). */
    public Optional<Tenant> activeById(long companyId) {
        return tenants.active().stream().filter(t -> t.companyId() == companyId).findFirst();
    }

    /** Kompaniya tanlashda birinchi chiqishi uchun. */
    public void touch(String login, long companyId) {
        roles.platform(() -> jdbc.sql("""
                        UPDATE platform.membership m SET last_used_at = now()
                        FROM platform.account a WHERE a.id = m.account_id AND a.login = :l AND m.company_id = :c""")
                .param("l", login).param("c", companyId).update());
    }
}
