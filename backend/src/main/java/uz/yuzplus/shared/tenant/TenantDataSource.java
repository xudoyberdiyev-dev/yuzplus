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
 */
public class TenantDataSource extends DelegatingDataSource {

    private final Map<Connection, String> applied = Collections.synchronizedMap(new WeakHashMap<>());

    public TenantDataSource(DataSource target) {
        super(target);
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
        return new TenantDataSource(other);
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
        if (path.equals(applied.get(physical))) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT set_config('search_path', ?, false)")) {
            ps.setString(1, path);
            ps.execute();
        }
        if (!c.getAutoCommit()) {
            c.commit();
        }
        applied.put(physical, path);
    }
}
