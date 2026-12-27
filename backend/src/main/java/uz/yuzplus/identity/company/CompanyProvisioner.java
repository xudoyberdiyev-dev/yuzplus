package uz.yuzplus.identity.company;

import java.security.SecureRandom;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import uz.yuzplus.shared.error.YuzplusException;
import uz.yuzplus.shared.feature.CompanyModule;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.TenantRoles;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * Yangi kompaniya (SA0-4, reja 2.5): {@code platform.company} → boʻsh sxema {@code c_NNNN} → barcha V-migratsiyalar →
 * kompaniya nomi va Direktor xodimi (login va vaqtinchalik parolni dastur yaratadi — egasi 17.12, 6-javob; birinchi kirishda
 * Direktor oʻz parolini oʻrnatadi). Xodim → «100+ ID» hisobi va aʼzolik — V159/V160 triggerlari.
 *
 * <p>Biror qadam yiqilsa — sxema va kompaniya yozuvi oʻchiriladi (yarim kompaniya qolmaydi). Super admin API — SA0-5.
 */
@Service
public class CompanyProvisioner {

    /**
     * KS2: soha shablonlari — yangi kompaniyada yoqiladigan modullar (qolgan modullar oʻchiq; umumiy yadro doim bor).
     * {@code ready = false} — soha hali yaratilmaydi («Tez kunda»): qurilish va boshqa ulgurji uchun partiya muddatini
     * ixtiyoriy qilish (KS4) va kasr miqdor (KS5) kerak. Frontend nusxasi: {@code features/platform/industry.ts}.
     */
    public enum Industry {
        PHARMA(true, CompanyModule.BATCH_EXPIRY, CompanyModule.MARKING, CompanyModule.DRIVER_APP, CompanyModule.PHARMA),
        FMCG(true, CompanyModule.BATCH_EXPIRY, CompanyModule.MARKING, CompanyModule.DRIVER_APP),
        HOUSEHOLD(true, CompanyModule.BATCH_EXPIRY, CompanyModule.MARKING, CompanyModule.DRIVER_APP),
        BUILDING(false, CompanyModule.DRIVER_APP),
        OTHER(false, CompanyModule.DRIVER_APP);

        private final boolean ready;
        private final Set<CompanyModule> modules;

        Industry(boolean ready, CompanyModule... modules) {
            this.ready = ready;
            this.modules = Set.of(modules);
        }

        public boolean ready() {
            return ready;
        }

        public Set<CompanyModule> modules() {
            return modules;
        }
    }

    /** Yaratilgan kompaniya: Direktorga bir marta koʻrsatiladigan login va vaqtinchalik parol (bazada faqat xeshi). */
    public record Created(long companyId, String schema, String directorLogin, String temporaryPassword) {}

    private static final Logger log = LoggerFactory.getLogger(CompanyProvisioner.class);
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final JdbcClient jdbc;
    private final Flyway flyway;
    private final PasswordEncoder encoder;
    private final Tenants tenants;
    private final TenantRoles roles;
    private final SecureRandom random = new SecureRandom();

    /** Yangi kompaniya faqat qatʼiy rejim va kompaniya baza rollari yoqilganda ({@code yuzplus.tenant.require-isolation}). */
    private final boolean requireIsolation;

    CompanyProvisioner(JdbcClient jdbc, Flyway flyway, PasswordEncoder encoder, Tenants tenants, TenantRoles roles,
            @org.springframework.beans.factory.annotation.Value("${yuzplus.tenant.require-isolation:true}") boolean requireIsolation) {
        this.requireIsolation = requireIsolation;
        this.jdbc = jdbc;
        this.flyway = flyway;
        this.encoder = encoder;
        this.tenants = tenants;
        this.roles = roles;
    }

    /** Kompaniyalar ajratilishi toʻliq yoqilganmi: qatʼiy rejim ({@code yuzplus.tenant.strict}) va baza rollari ({@code yuzplus.tenant.db-roles}). */
    public static boolean isolationReady(TenantRoles roles) {
        return TenantContext.strict() && roles.enabled();
    }

    /**
     * Toʻxtatilgan kompaniyani qayta yoqish ham yangi kompaniya kabi: ajratish toʻliq yoqilmagan boʻlsa — 409 (aks holda qayta
     * yoqilgan kompaniya himoyasiz ishlaydi). Toʻxtatilmagan kompaniya — tekshirilmaydi.
     */
    public void checkResume(long companyId) {
        if (!requireIsolation || isolationReady(roles)) {
            return;
        }
        boolean suspended = TenantContext.callPlatform(() -> jdbc.sql("SELECT status = 'SUSPENDED' FROM platform.company WHERE id = :c")
                .param("c", companyId).query(Boolean.class).optional().orElse(false));
        if (suspended) {
            throw YuzplusException.conflict("company.isolationOffResume");
        }
    }

    /** SA2 gacha chaqiruvlar: tarif — baza standarti (Korporativ), sinov 14 kun. */
    public Created create(String name, String tin, Industry industry, String directorName, Long createdBy) {
        return create(name, tin, industry, directorName, createdBy, null, DEFAULT_TRIAL_DAYS);
    }

    /** Sinov muddati: yaratishda 14–30 kun (Qoidalar «Sinov»). */
    public static final int DEFAULT_TRIAL_DAYS = 14;
    public static final int MAX_TRIAL_DAYS = 30;

    /**
     * SA2: tarif ({@code tariffCode}, null — standart) va sinov kuni bilan. Soha shablonidagi modullardan faqat tarifga kiritilganlari yoqiladi.
     * Bir STIR bilan ikkinchi kompaniya ochilmaydi.
     */
    public Created create(String name, String tin, Industry industry, String directorName, Long createdBy, String tariffCode, int trialDays) {
        return create(name, tin, industry, directorName, createdBy, tariffCode, trialDays, null);
    }

    /**
     * SA6-6b: {@code finish} — yaratishning oxirgi qadami (masalan, ustada hujjatlarni qabul qilish va audit). U yiqilsa kompaniya ham
     * orqaga qaytariladi (sxema, yozuv, rol oʻchiriladi) — «kompaniya bor, qabul yoʻq» yarim holati qolmaydi. Sxema va Flyway
     * migratsiyalari bitta tranzaksiyaga sigʻmaydi, shuning uchun bu yerda ham boshqa qadamlardagi kabi kompensatsiya ishlatiladi;
     * {@code finish} oʻz yozuvlarini bitta tranzaksiyada qilishi kerak (yiqilsa — oʻzi ham hech narsa qoldirmaydi).
     */
    public Created create(String name, String tin, Industry industry, String directorName, Long createdBy, String tariffCode, int trialDays,
            java.util.function.Consumer<Created> finish) {
        if (requireIsolation && !isolationReady(roles)) {
            throw YuzplusException.conflict("company.isolationOff");
        }
        String clean = name == null ? "" : name.strip();
        if (trialDays < DEFAULT_TRIAL_DAYS || trialDays > MAX_TRIAL_DAYS) {
            throw YuzplusException.badRequest("company.trialDays", DEFAULT_TRIAL_DAYS, MAX_TRIAL_DAYS);
        }
        String tinClean = tin == null || tin.isBlank() ? null : tin.strip();
        record Plan(long id, java.util.List<String> modules, int maxWarehouses) {}
        Plan plan = TenantContext.callPlatform(() -> {
            if (tinClean != null) {
                String taken = jdbc.sql("SELECT name FROM platform.company WHERE tin = :t LIMIT 1").param("t", tinClean)
                        .query(String.class).optional().orElse(null);
                if (taken != null) {
                    throw YuzplusException.conflict("company.tinTaken", taken);
                }
            }
            return jdbc.sql("""
                            SELECT id, modules, max_warehouses FROM platform.tariff
                            WHERE CASE WHEN CAST(:c AS text) IS NULL THEN id = 3 ELSE code = CAST(:c AS text) AND status = 'ACTIVE' END""")
                    .param("c", tariffCode)
                    .query((rs, n) -> new Plan(rs.getLong(1), java.util.List.of((String[]) rs.getArray(2).getArray()), rs.getInt(3)))
                    .optional().orElseThrow(() -> YuzplusException.badRequest("company.tariffUnknown"));
        });
        if (clean.isEmpty() || directorName == null || directorName.isBlank()) {
            throw YuzplusException.badRequest("company.nameRequired");
        }
        // SA0: faqat tayyor sohalar (egasi 17.12, 3-javob); KS2: farmatsevtika, oziq-ovqat, xoʻjalik mollari — tayyor
        if (industry == null || !industry.ready()) {
            throw YuzplusException.badRequest("company.industrySoon");
        }
        long id = TenantContext.callPlatform(
                () -> jdbc.sql("SELECT nextval('platform.company_id_seq')").query(Long.class).single());
        Tenant tenant = new Tenant(id, Tenant.schemaFor(id));
        String login = "direktor" + id;
        String password = temporaryPassword();
        boolean finishing = false; // DuplicateKeyException faqat Direktor loginidan boʻlsa — «login band»
        try {
            TenantContext.runPlatform(() -> {
                jdbc.sql("""
                        INSERT INTO platform.company (id, name, tin, industry, schema_name, status, created_by, tariff_id, trial_ends_at)
                        VALUES (:id, :n, :t, :i, :s, 'TRIAL', :b, :tr, now() + make_interval(days => :d))""")
                        .param("id", id).param("n", clean).param("t", tinClean)
                        .param("i", industry.name()).param("s", tenant.schema()).param("b", createdBy)
                        .param("tr", plan.id()).param("d", trialDays).update();
                jdbc.sql("CREATE SCHEMA " + tenant.schema()).update();
            });
            TenantMigrations.migrateCompany(flyway.getConfiguration(), tenant);
            roles.ensure(tenant); // SA0-4: ikkinchi qavat (yoqilgan boʻlsa) — Direktor shu rol bilan yoziladi
            TenantContext.runAs(tenant, () -> {
                jdbc.sql("INSERT INTO company (name, max_warehouses) VALUES (:n, :w)").param("n", clean).param("w", plan.maxWarehouses()).update();
                jdbc.sql("""
                        INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                        SELECT :l, :f, id, :h, true FROM role WHERE code = 'DIRECTOR'""")
                        .param("l", login).param("f", directorName.strip()).param("h", encoder.encode(password)).update();
                // KS2: soha shabloni — modullar (V179 hammasini yoqadi; shablonda yoʻqlari oʻchiriladi)
                for (CompanyModule m : CompanyModule.values()) {
                    jdbc.sql("""
                            INSERT INTO company_feature (key, enabled, updated_at) VALUES (:k, :v, now())
                            ON CONFLICT (key) DO UPDATE SET enabled = EXCLUDED.enabled, updated_at = now()""")
                            .param("k", m.key())
                            .param("v", m.available() && industry.modules().contains(m) && plan.modules().contains(m.key())).update();
                }
            });
            if (finish != null) {
                finishing = true;
                finish.accept(new Created(id, tenant.schema(), login, password));
            }
        } catch (RuntimeException e) {
            log.error("Kompaniya {} yaratilmadi — orqaga qaytarilmoqda", id, e);
            rollback(tenant, e);
            if (e instanceof DuplicateKeyException && !finishing) {
                throw YuzplusException.conflict("employee.loginTaken", login);
            }
            throw e;
        } finally {
            tenants.invalidate();
        }
        log.info("Kompaniya {} ({}) yaratildi, sxema {}", id, clean, tenant.schema());
        return new Created(id, tenant.schema(), login, password);
    }

    /**
     * Yaratish yiqilganda — kompaniya izlarini oʻchirish. Bu yerdagi xato logga yoziladi (kompaniya raqami bilan, maxfiy maʼlumotsiz) va
     * asl xatoga {@link Throwable#addSuppressed qoʻshiladi}; foydalanuvchiga asl xato qaytadi.
     */
    void rollback(Tenant tenant, RuntimeException cause) {
        TenantContext.runPlatform(() -> {
            try {
                jdbc.sql("DELETE FROM platform.membership WHERE company_id = :c").param("c", tenant.companyId()).update();
                jdbc.sql("DROP SCHEMA IF EXISTS " + tenant.schema() + " CASCADE").update();
                jdbc.sql("DELETE FROM platform.company WHERE id = :c").param("c", tenant.companyId()).update();
                roles.drop(tenant);
            } catch (RuntimeException e) {
                log.error("Kompaniya {} (sxema {}) orqaga qaytarilmadi — qoʻlda tekshiring", tenant.companyId(), tenant.schema(), e);
                if (cause != e) {
                    cause.addSuppressed(e);
                }
            }
        });
    }

    String temporaryPassword() {
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 11; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        sb.append((char) ('2' + random.nextInt(8))); // kamida bitta raqam (parol talabi: harf + raqam)
        return sb.toString();
    }
}
