package uz.yuzplus.shared.tenant;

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

    PlatformDirectory(JdbcClient jdbc, Tenants tenants) {
        this.jdbc = jdbc;
        this.tenants = tenants;
    }

    /** Login boʻyicha kompaniya: faol aʼzoliklardan oxirgi foydalanilgani (SA0-3b da 2+ boʻlsa — tanlash sahifasi). */
    public Tenant forLogin(String login) {
        return TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("""
                        SELECT c.id, c.schema_name FROM platform.account a
                        JOIN platform.membership m ON m.account_id = a.id AND m.status = 'ACTIVE'
                        JOIN platform.company c ON c.id = m.company_id AND c.status <> 'SUSPENDED'
                        WHERE a.login = :l
                        ORDER BY m.last_used_at DESC NULLS LAST, c.id
                        LIMIT 1""")
                .param("l", login)
                .query((rs, n) -> new Tenant(rs.getLong(1), rs.getString(2)))
                .optional()
                .orElse(Tenant.DEFAULT));
    }

    /** Mobil token xeshi → kompaniya. */
    public Tenant forDeviceToken(String tokenHash) {
        return TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("""
                        SELECT c.id, c.schema_name FROM platform.device_route r
                        JOIN platform.company c ON c.id = r.company_id AND c.status <> 'SUSPENDED'
                        WHERE r.token_hash = :h""")
                .param("h", tokenHash)
                .query((rs, n) -> new Tenant(rs.getLong(1), rs.getString(2)))
                .optional()
                .orElse(Tenant.DEFAULT));
    }

    /** Sessiyadagi kompaniya: faol (toʻxtatilmagan) boʻlsa. */
    public Optional<Tenant> activeById(long companyId) {
        return tenants.active().stream().filter(t -> t.companyId() == companyId).findFirst();
    }

    /** Kompaniya tanlashda birinchi chiqishi uchun. */
    public void touch(String login, long companyId) {
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("""
                        UPDATE platform.membership m SET last_used_at = now()
                        FROM platform.account a WHERE a.id = m.account_id AND a.login = :l AND m.company_id = :c""")
                .param("l", login).param("c", companyId).update());
    }
}
