package uz.yuzplus.shared.tenant;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Ulanish hovuzidan olingan har bir ulanishni joriy kompaniya «xonasi»ga yoʻnaltiradi: {@code search_path = <sxema>, ext}
 * (SA0-1, reja 2.2). Kompaniya aniqlanmagan boʻlsa — {@link TenantContext#effective()} qoidasi (qatʼiy rejimda boʻsh sxema).
 *
 * <p>Tezlik: haqiqiy (fizik) ulanishga oxirgi oʻrnatilgan qiymat eslab qolinadi — bitta kompaniyada {@code SET} har
 * ulanishga faqat bir marta yuboriladi. Shuning uchun ilova kodida {@code search_path} ni oʻzgartirish taqiqlanadi
 * ({@code TenantSearchPathGuardTest}). Flyway oʻz ishidan keyin asl qiymatni tiklaydi; baribir migratsiyadan keyin
 * {@link #forgetAll()} chaqiriladi.
 *
 * <p>{@code SET} avtomatik commit rejimida yuboriladi (hovuz sozlamasi boshqacha boʻlsa — darhol commit): PostgreSQL da
 * bekor qilingan tranzaksiya ichidagi {@code SET} ham bekor boʻladi, bu esa eslab qolingan qiymatni yolgʻon qilardi.
 *
 * <p><b>Ikkinchi qavat</b> (SA0-4, {@code yuzplus.tenant.db-roles=true}): sxema bilan birga kompaniya baza roli
 * ({@link TenantRoles}) oʻrnatiladi — kodda xato boʻlsa ham baza boshqa kompaniya jadvalini bermaydi.
 */
public class TenantDataSource extends DelegatingDataSource {

    private final Map<Connection, String> applied = Collections.synchronizedMap(new WeakHashMap<>());
    /** Ikkinchi qavat (SA0-4): ulanishda kompaniya baza roli ({@code yuzplus.tenant.db-roles}). */
    private final boolean roles;

    public TenantDataSource(DataSource target) {
        this(target, false);
    }

    public TenantDataSource(DataSource target, boolean roles) {
        super(target);
        this.roles = roles;
    }

    /** Kompaniya baza rollari yoqilganmi. */
    public boolean roles() {
        return roles;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return route(obtainTargetDataSource().getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return route(obtainTargetDataSource().getConnection(username, password));
    }

    /** Boshqa hovuzni (masalan, hujjat raqamlash hovuzi) ham xuddi shu qoida bilan oʻrash. */
    public TenantDataSource wrapSibling(DataSource other) {
        return new TenantDataSource(other, roles);
    }

    /** Eslab qolingan qiymatlarni unutish — keyingi olishda {@code SET} qayta yuboriladi. */
    public void forgetAll() {
        applied.clear();
    }

    private Connection route(Connection c) throws SQLException {
        try {
            apply(c, TenantContext.effective());
            return c;
        } catch (SQLException | RuntimeException e) {
            try {
                c.close();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    private void apply(Connection c, Tenant tenant) throws SQLException {
        Connection physical = c.unwrap(Connection.class);
        String path = tenant.searchPath();
        // Rol har doim oʻrnatiladi: ikkinchi qavat oʻchiq boʻlsa — «none» (ulanish foydalanuvchisining oʻzi). Flyway oʻz ishidan
        // keyin ulanishda {@code SET ROLE '<foydalanuvchi>'} qoldiradi — u «none» emas, kompaniya doirasidagi platforma
        // funksiyalari (P14) uni notanish rol deb rad etadi. Shuning uchun rol ham kalitda va har yangi kalitda qayta yoziladi.
        String role = roles ? roleFor(tenant) : "none"; // oʻchiq qavat: «none» — ulanish foydalanuvchisi, SET ROLE yoʻq
        String key = path + "|" + role;
        if (key.equals(applied.get(physical))) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT set_config('search_path', ?, false), set_config('role', ?, false)")) {
            ps.setString(1, path);
            ps.setString(2, role);
            ps.execute();
        }
        if (!c.getAutoCommit()) {
            c.commit();
        }
        applied.put(physical, key);
    }

    /** Imtiyozli blokda va boʻsh sxemada — rolsiz ({@code none}); aks holda kompaniya roli. */
    static String roleFor(Tenant tenant) {
        String role = tenant.dbRole();
        return TenantContext.elevated() || role == null ? "none" : role;
    }
}
