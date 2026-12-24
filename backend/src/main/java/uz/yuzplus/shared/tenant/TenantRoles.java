package uz.yuzplus.shared.tenant;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ikkinchi qavat himoyasi (SA0-4, reja 2.2 va 7a-11): har kompaniyaga alohida baza roli ({@link Tenant#dbRole()}), unga
 * faqat oʻz sxemasi, {@code ext} va platformaning ikki texnik jadvali (sessiyalar, kirish chegarasi — biznes maʼlumoti yoʻq).
 * {@link TenantDataSource} har ulanishda shu rolni oʻrnatadi: dastur kodida xato boʻlsa ham baza boshqa kompaniya jadvalini
 * bermaydi ({@code permission denied}).
 *
 * <p>{@code yuzplus.tenant.db-roles=false} (standart, 1-reliz) — hech narsa qilinmaydi. Yoqilganda rollar ishga tushishda
 * (migratsiyalardan keyin — yangi jadvallar ham) va yangi kompaniya yaratilganda yaratiladi/yangilanadi; ulanish
 * foydalanuvchisi jadvallar egasi boʻlishi va {@code CREATEROLE} huquqiga ega boʻlishi kerak (Railway’dagi hozirgi
 * foydalanuvchi — shunday).
 *
 * <p>Rol nomi {@link Tenant} da oq roʻyxat bilan tekshirilgan sxemadan yasaladi — SQL ga matn boʻlib qoʻyilishi xavfsiz.
 */
public final class TenantRoles {

    private static final Logger log = LoggerFactory.getLogger(TenantRoles.class);

    private final DataSource ds;
    private final boolean enabled;

    public TenantRoles(DataSource ds, boolean enabled) {
        this.ds = ds;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /**
     * Ikkinchi qavat yoqilganmi. Eslatma: {@code SET ROLE} dan keyin ruxsatlar rol boʻyicha tekshiriladi — ulanish
     * foydalanuvchisi superuser yoki jadvallar egasi boʻlsa ham (mahalliy PG16 va {@code TenantRolesIT} da tekshirilgan).
     * Himoya maqsadi — koddagi xato (boshqa sxemaga murojaat); SQL inyeksiyasiga qarshi emas ({@code RESET ROLE}).
     */
    public boolean secondLayer() {
        return enabled && TenantContext.strict();
    }

    /**
     * Platforma jadvallariga murojaat ({@link TenantContext#callPlatform}) — kompaniya tranzaksiyasi ichidan ham. Tranzaksiya
     * ulanishi (kompaniya roli bilan) band boʻlsa, shu ulanishda rol tranzaksiya oxirigacha emas, faqat shu blok uchun
     * olib tashlanadi ({@code set_config(…, true)} — tranzaksiya tugagach baribir asl holiga qaytadi) va keyin tiklanadi.
     * Ikkinchi ulanish olinmaydi (hovuz tugab qolish xavfi yoʻq).
     */
    public <T> T platform(Supplier<T> task) {
        Object bound = enabled ? TransactionSynchronizationManager.getResource(ds) : null;
        if (!(bound instanceof ConnectionHolder holder) || holder.getConnectionHandle() == null) {
            return TenantContext.callPlatform(task);
        }
        String back = TenantDataSource.roleFor(TenantContext.effective());
        Connection c = holder.getConnection();
        localRole(c, "none");
        try {
            return TenantContext.callPlatform(task);
        } finally {
            localRole(c, back);
        }
    }

    private static void localRole(Connection c, String role) {
        try (PreparedStatement ps = c.prepareStatement("SELECT set_config('role', ?, true)")) {
            ps.setString(1, role);
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("Baza roli almashtirilmadi", e);
        }
    }

    /** Kompaniya rolini yaratish va ruxsatlarini yangilash (takror xavfsiz). Oʻchiq boʻlsa — hech narsa. */
    public void ensure(Tenant tenant) {
        if (enabled) {
            ensure(ds, tenant);
        }
    }

    /** Kompaniya yaratish bekor qilinganda: rol va uning ruxsatlari. */
    public void drop(Tenant tenant) {
        if (!enabled || tenant.dbRole() == null || Tenant.DEFAULT.equals(tenant)) {
            return;
        }
        String r = tenant.dbRole();
        execute(ds, List.of(
                "DO $$ BEGIN IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + r + "') THEN "
                        + "EXECUTE 'DROP OWNED BY " + r + "'; EXECUTE 'DROP ROLE " + r + "'; END IF; END $$"));
    }

    static void ensureAll(DataSource ds, List<Tenant> tenants) {
        for (Tenant t : tenants) {
            ensure(ds, t);
        }
    }

    static void ensure(DataSource ds, Tenant tenant) {
        String r = tenant.dbRole();
        if (r == null) {
            return;
        }
        String s = tenant.schema();
        execute(ds, List.of(
                "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + r + "') THEN "
                        + "CREATE ROLE " + r + " NOLOGIN; END IF; END $$",
                // ulanish foydalanuvchisi rolga oʻta oladi, lekin uning huquqlarini meros olmaydi
                "GRANT " + r + " TO CURRENT_USER WITH INHERIT FALSE, SET TRUE",
                "GRANT USAGE ON SCHEMA " + s + ", " + Tenant.EXT_SCHEMA + " TO " + r,
                "GRANT SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER ON ALL TABLES IN SCHEMA " + s + " TO " + r,
                "GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA " + s + " TO " + r,
                "GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA " + s + ", " + Tenant.EXT_SCHEMA + " TO " + r,
                "GRANT USAGE ON SCHEMA platform TO " + r,
                // Spring Session soʻrov oqimida (kompaniya rolida) seansni oʻqiydi/saqlaydi/bekor qiladi — shuning uchun jadval
                // ruxsati qoladi; ilova kodi seanslarni faqat kompaniya boʻyicha funksiya orqali sanaydi/tugatadi (P14)
                "GRANT SELECT, INSERT, UPDATE, DELETE ON platform.spring_session, platform.spring_session_attributes, "
                        + "platform.login_throttle TO " + r,
                // P14: kompaniya doirasidagi platforma funksiyalari (PUBLIC dan olingan)
                "DO $$ BEGIN IF to_regprocedure('platform.company_sessions(text,bigint,text,boolean)') IS NOT NULL THEN "
                        + "EXECUTE 'GRANT EXECUTE ON FUNCTION platform.company_sessions(text, bigint, text, boolean), "
                        + "platform.revoke_account_tokens(bigint, text) TO " + r + "'; END IF; END $$"));
        log.info("Kompaniya {} baza roli {} tayyor", tenant.companyId(), r);
    }

    private static void execute(DataSource ds, List<String> sql) {
        for (int attempt = 1; ; attempt++) {
            try {
                executeOnce(ds, sql);
                return;
            } catch (IllegalStateException e) {
                // bir vaqtda ishga tushgan ikkinchi nusxa bilan toʻqnashuv (rol katalogi) — qayta urinish
                if (attempt >= 3) {
                    throw e;
                }
                log.warn("Baza roli sozlashda toʻqnashuv — qayta urinish ({})", attempt, e);
            }
        }
    }

    private static void executeOnce(DataSource ds, List<String> sql) {
        TenantContext.runPlatform(() -> {
            try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
                boolean auto = c.getAutoCommit();
                c.setAutoCommit(false);
                try {
                    for (String q : sql) {
                        st.execute(q);
                    }
                    c.commit();
                } catch (SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(auto);
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Kompaniya baza roli sozlanmadi", e);
            }
        });
    }
}
