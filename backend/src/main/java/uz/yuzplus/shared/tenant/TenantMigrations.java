package uz.yuzplus.shared.tenant;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;

/**
 * Ikki darajali migratsiya (SA0-2, reja 2.4): avval {@code platform} sxemasi ({@code db/platform}, P-migratsiyalar, tarix
 * {@code platform.flyway_history}), keyin har kompaniya sxemasi ({@code db/migration}, V-migratsiyalar — 1-kompaniya
 * {@code public} da Spring Boot sozlamalari va callback’lari bilan, qolganlari xuddi shu sozlamalar bilan oʻz sxemasida),
 * oxirida 1-kompaniyani platformada roʻyxatga olish va hisoblar sinxroni ({@link CompanyOneSync}).
 *
 * <p>Bitta kompaniyada xato boʻlsa — istisno tashlanadi va dastur ishga tushmaydi (yarim holatda ishlamaydi).
 */
public class TenantMigrations implements FlywayMigrationStrategy {

    private static final Logger log = LoggerFactory.getLogger(TenantMigrations.class);

    private final boolean roles;
    private final boolean technicalCompanyOne;

    public TenantMigrations() {
        this(false);
    }

    public TenantMigrations(boolean roles) {
        this(roles, false);
    }

    /** @param technicalCompanyOne toza (boʻsh) bazada 1-kompaniya texnik joy boʻladi (P28) — mavjud bazaga taʼsir qilmaydi */
    public TenantMigrations(boolean roles, boolean technicalCompanyOne) {
        this.roles = roles;
        this.technicalCompanyOne = technicalCompanyOne;
    }

    @Override
    public void migrate(Flyway flyway) {
        Configuration base = flyway.getConfiguration();
        DataSource ds = base.getDataSource();
        // imtiyozli: migratsiyalar ulanish foydalanuvchisi nomidan (kompaniya roli emas) — jadvallar egasi oʻzgarmaydi
        TenantContext.runElevated(Tenant.DEFAULT, () -> {
            platform(ds).migrate();
            flyway.migrate();
            List<Tenant> all = companies(ds);
            for (Tenant t : all) {
                if (!t.equals(Tenant.DEFAULT)) {
                    migrateCompany(base, t);
                }
            }
            CompanyOneSync.run(ds, technicalCompanyOne);
            if (roles) {
                // SA0-4: rollar va ruxsatlar — yangi migratsiyalardagi jadvallar ham (har ishga tushishda)
                TenantRoles.ensureAll(ds, companies(ds));
            }
        });
        forget(ds);
    }

    /** Bitta kompaniya sxemasiga V-migratsiyalar (yangi kompaniya yaratishda ham). */
    public static void migrateCompany(Configuration base, Tenant t) {
        TenantContext.runElevated(t, () -> {
            var result = Flyway.configure()
                    .configuration(base)
                    .schemas(t.schema())
                    .defaultSchema(t.schema())
                    .createSchemas(false)
                    .load()
                    .migrate();
            log.info("Kompaniya {} ({}) migratsiyalari: {} ta qoʻllandi", t.companyId(), t.schema(), result.migrationsExecuted);
        });
        // Flyway ishlatgan ulanishlar hovuzga qaytadi (rol/sxema Flyway qoldirgan holatda) — keyingi olishda qayta oʻrnatiladi
        forget(base.getDataSource());
    }

    static Flyway platform(DataSource ds) {
        return Flyway.configure()
                .dataSource(ds)
                .schemas("platform")
                .defaultSchema("platform")
                .createSchemas(true)
                .table("flyway_history")
                .locations("classpath:db/platform")
                .sqlMigrationPrefix("P")
                .load();
    }

    /** Platformada roʻyxatdagi barcha kompaniya sxemalari (toʻxtatilganlari ham — sxema bir xil boʻlib qolsin). */
    static List<Tenant> companies(DataSource ds) {
        List<Tenant> out = new ArrayList<>();
        try (Connection c = ds.getConnection();
                Statement st = c.createStatement();
                var rs = st.executeQuery("SELECT id, schema_name FROM platform.company ORDER BY id")) {
            while (rs.next()) {
                out.add(new Tenant(rs.getLong(1), rs.getString(2)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("platform.company oʻqilmadi", e);
        }
        return out;
    }

    private static void forget(DataSource ds) {
        try {
            if (ds.isWrapperFor(TenantDataSource.class)) {
                ds.unwrap(TenantDataSource.class).forgetAll();
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
