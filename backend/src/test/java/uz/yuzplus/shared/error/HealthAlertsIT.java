package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * MON-2: server xatolari chegarasi va baza hajmi — bitta «🔴» xabar, takror yoʻq, tuzalganda bitta «✅».
 *
 * <p>Tekshiruv har doim kompaniya kontekstisiz alohida oqimda chaqiriladi — xuddi rejali ijrochidagidek (qatʼiy rejim:
 * kontekstsiz soʻrov boʻsh sxemaga tushadi). Baza rollari bilan — {@link HealthAlertsRolesIT}.
 */
@SpringBootTest(properties = "yuzplus.test.isolation=branch-admin")
@Import(TestcontainersConfig.class)
class HealthAlertsIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    SystemErrors errors;

    @Autowired
    Tenants tenants;

    /** Boshlangʻich son — tekshiruvning oʻzi bilan bir yoʻldan (barcha faol kompaniyalar, kontekstsiz oqim). */
    private long recent() {
        HealthAlerts.ErrorCount c = bare(alerts(Long.MAX_VALUE, 0)::recentErrors);
        assertThat(c.failed()).isZero();
        return c.total();
    }

    /** Faol kompaniyalar roʻyxatini test oʻzi boshqaradi (sanab boʻlmaydigan kompaniyani qoʻshish uchun). */
    static final class FixedTenants extends Tenants {
        volatile List<Tenant> list;

        FixedTenants(List<Tenant> list) {
            super(null);
            this.list = list;
        }

        @Override
        public List<Tenant> active() {
            return list;
        }
    }

    /** Rejali oqim kabi: kompaniya konteksti yoʻq (test metodi oqimidagi 1-kompaniya uzatilmaydi). */
    static <T> T bare(Supplier<T> task) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                assertThat(TenantContext.current()).isEmpty();
                return task.get();
            }, r -> Thread.ofPlatform().start(r)).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    private HealthAlerts alerts(long threshold, long sizeLimitMb) {
        return new HealthAlerts(jdbc, errors, tenants, true, 10, threshold, 100, sizeLimitMb, 85);
    }

    private static List<String> check(HealthAlerts alerts) {
        return bare(alerts::check);
    }

    @Test
    void strictWithoutContextHealthyDbNoFalseAlert() {
        // test haqiqatan qatʼiy rejimda: kontekstsiz toʻgʻridan-toʻgʻri soʻrov yiqiladi
        AtomicReference<RuntimeException> raw = new AtomicReference<>();
        bare(() -> {
            try {
                jdbc.sql("SELECT count(*) FROM system_error").query(Long.class).single();
            } catch (RuntimeException e) {
                raw.set(e);
            }
            return null;
        });
        assertThat(raw.get()).as("kontekstsiz soʻrov qatʼiy rejimda yiqilishi kerak").isNotNull();

        HealthAlerts alerts = alerts(Long.MAX_VALUE, 0);
        assertThat(check(alerts)).as("sogʻlom baza — «baza ishlamayapti» yoʻq").isEmpty();
        assertThat(check(alerts)).isEmpty();
        assertThat(check(alerts(Long.MAX_VALUE, Long.MAX_VALUE / 1000))).isEmpty();
    }

    @Test
    void errorsThresholdAlertsOnceAndRecovers() {
        String marker = "mon-it-" + UUID.randomUUID();
        // Boshqa testlar ham xato yozishi mumkin — chegara hozirgi sondan 5 ta yuqori
        HealthAlerts alerts = alerts(recent() + 5, 0);
        assertThat(check(alerts)).isEmpty();
        for (int i = 0; i < 5; i++) {
            jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/x', 'java.lang.IllegalStateException', :m)")
                    .param("m", marker)
                    .update();
        }
        assertThat(check(alerts)).singleElement().asString().startsWith("🔴").contains("server xatosi");
        assertThat(check(alerts)).isEmpty();
        jdbc.sql("DELETE FROM system_error WHERE message = :m").param("m", marker).update();
        assertThat(check(alerts)).singleElement().asString().startsWith("✅");
        assertThat(check(alerts)).isEmpty();
    }

    @Test
    void dbSizeOverLimitAlerts() {
        HealthAlerts alerts = alerts(Long.MAX_VALUE, 1);
        assertThat(check(alerts)).singleElement().asString().startsWith("🟠").contains("baza hajmi");
        assertThat(check(alerts)).isEmpty();
        assertThat(check(alerts(Long.MAX_VALUE, 0))).isEmpty();
    }

    @Test
    void companyCountFailureIsNotDbDownAndKeepsErrorsOpen() {
        String marker = "mon-it-" + UUID.randomUUID();
        FixedTenants fixed = new FixedTenants(List.of(Tenant.DEFAULT));
        HealthAlerts alerts = new HealthAlerts(jdbc, errors, fixed, true, 10, recent() + 3, 100, 0, 85);
        try {
            for (int i = 0; i < 3; i++) {
                jdbc.sql("INSERT INTO system_error (method, path, exception, message) VALUES ('GET', '/api/x', 'java.lang.IllegalStateException', :m)")
                        .param("m", marker)
                        .update();
            }
            assertThat(check(alerts)).singleElement().asString().startsWith("🔴").contains("server xatosi");

            // ikkinchi kompaniya sanalmaydi (sxemasi/roli yoʻq) va 1-kompaniyadagi xatolar oʻchdi — chala son: «✅» YOʻQ
            jdbc.sql("DELETE FROM system_error WHERE message = :m").param("m", marker).update();
            fixed.list = List.of(Tenant.DEFAULT, new Tenant(999_999, Tenant.schemaFor(999_999)));
            List<String> partial = check(alerts);
            assertThat(partial).singleElement().asString().startsWith("🟠").contains("1 ta kompaniyada").contains("sanalmadi")
                    .doesNotContain("999999").doesNotContain("baza javob bermayapti");
            assertThat(check(alerts)).isEmpty();

            // sanash tiklandi — avval «count» yopiladi, keyin haqiqiy son bilan «errors» ham
            fixed.list = List.of(Tenant.DEFAULT);
            assertThat(check(alerts)).hasSize(2).allMatch(m -> m.startsWith("✅"));
            assertThat(check(alerts)).isEmpty();
        } finally {
            jdbc.sql("DELETE FROM system_error WHERE message = :m").param("m", marker).update();
        }
    }

    /** Platforma jurnali (P29) — platforma darajasida (kompaniya roli bilan oʻqib boʻlmaydi). */
    long platformCount(String where, String p) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT coalesce(sum(1), 0) FROM platform.system_error WHERE " + where)
                .param("p", p).query(Long.class).single());
    }

    long platformOccurrences(String where, String p) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT coalesce(sum(occurrences), 0) FROM platform.system_error WHERE " + where)
                .param("p", p).query(Long.class).single());
    }

    void platformDelete(String where, String p) {
        TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.system_error WHERE " + where).param("p", p).update());
    }

    /**
     * Kompaniya kontekstisiz (rejali vazifa, NONE) kirgan/ichki xato kompaniyaga bogʻlanmagan platforma jurnaliga tushadi
     * (1-kompaniya jurnaliga EMAS — uning «Tizim holati» da koʻrinmaydi) va monitoring uni sanaydi.
     */
    @Test
    void contextlessRecordIsStoredAndCounted() {
        String marker = "/api/mon-kirishsiz-" + UUID.randomUUID();
        HealthAlerts alerts = alerts(recent() + 2, 0);
        errors.resetContextlessLimit();
        try {
            bare(() -> {
                errors.record("GET", marker, new IllegalStateException("maxfiy-matn"), true);
                return null;
            });
            bare(() -> {
                TenantContext.runAs(Tenant.NONE, () -> errors.recordScheduled(marker, new IllegalStateException("maxfiy-matn")));
                return null;
            });
            assertThat(platformCount("path = :p", marker)).as("platforma jurnalida").isEqualTo(2);
            assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> jdbc.sql("SELECT count(*) FROM system_error WHERE path = :p")
                    .param("p", marker).query(Long.class).single())).as("1-kompaniya jurnaliga tushmaydi").isZero();
            assertThat(TenantContext.callAs(Tenant.DEFAULT, errors::status).recent()).as("kompaniya «Tizim holati» da yoʻq")
                    .noneMatch(r -> marker.equals(r.path()));
            assertThat(platformCount("path = :p AND message LIKE '%maxfiy-matn%'", marker)).as("xom xato matni yozilmaydi").isZero();
            assertThat(check(alerts)).singleElement().asString().startsWith("🔴").contains("server xatosi");
        } finally {
            platformDelete("path = :p", marker);
        }
    }

    /**
     * Kirishsiz soʻrovlar platforma jurnalini cheksiz toʻldira olmaydi: bir xil (metod, yoʻl, istisno) takrori daqiqada bitta
     * yozuv, turli yoʻllar — daqiqada koʻpi bilan {@link ContextlessErrorLimit#DEFAULT_MAX} ta. Kompaniya kontekstidagi yozuv cheklanmaydi.
     */
    @Test
    void contextlessRecordsAreLimited() {
        String marker = "/api/mon-chegara-" + UUID.randomUUID();
        errors.resetContextlessLimit();
        platformDelete("path = '*' OR path = :p", "*");
        try {
            bare(() -> {
                for (int i = 0; i < 5; i++) {
                    errors.record("GET", marker, new IllegalStateException("takror"), false);
                }
                for (int i = 0; i < ContextlessErrorLimit.DEFAULT_MAX + 10; i++) {
                    errors.record("POST", marker + "/x" + i, new IllegalStateException("koʻp"), false);
                }
                return null;
            });
            assertThat(platformCount("path LIKE :p", marker + "%")).as("takror birlashadi, jami daqiqalik chegaradan oshmaydi")
                    .isEqualTo(ContextlessErrorLimit.DEFAULT_MAX);
            assertThat(platformCount("path = :p", marker)).as("bir xil takror — bitta yozuv").isEqualTo(1);
            bare(() -> {
                for (int i = 0; i < 3; i++) {
                    TenantContext.runAs(Tenant.DEFAULT, () -> errors.record("GET", marker + "/kirgan", new IllegalStateException("k"), true));
                }
                return null;
            });
            assertThat(jdbc.sql("SELECT count(*) FROM system_error WHERE path = :p").param("p", marker + "/kirgan").query(Long.class).single())
                    .as("kirgan foydalanuvchi yozuvi cheklanmaydi").isEqualTo(3);
            assertThat(platformOccurrences("path = :p", marker)).as("takrorlar sanaladi").isEqualTo(5);
            assertThat(platformOccurrences("path = :p AND anonymous", "*"))
                    .as("chegaradan ortiqlar (11 ta) yigʻma yozuvda sanaladi").isEqualTo(11);
        } finally {
            errors.resetContextlessLimit();
            platformDelete("path LIKE :p OR path = '*'", marker + "%");
            jdbc.sql("DELETE FROM system_error WHERE path LIKE :p").param("p", marker + "%").update();
        }
    }

    /** Kirishsiz 30 ta turli yoʻl xatosi 🔴 chaqirmaydi (alohida sanaladi); oʻz chegarasidan oshsa — faqat 🟠 «kirishsiz». */
    @Test
    void anonymousErrorsDoNotRaiseRedAlert() {
        String marker = "/api/mon-anonim-" + UUID.randomUUID();
        long anonBefore = bare(alerts(Long.MAX_VALUE, 0)::recentErrors).anonymous();
        HealthAlerts alerts = new HealthAlerts(jdbc, errors, tenants, true, 10, recent() + 1, anonBefore + 20, 0, 85);
        errors.resetContextlessLimit();
        try {
            bare(() -> {
                for (int i = 0; i < 30; i++) {
                    errors.record("GET", marker + "/p" + i, new IllegalStateException("x"), false);
                }
                return null;
            });
            assertThat(platformCount("path LIKE :p AND anonymous", marker + "%")).isEqualTo(30);
            List<String> out = check(alerts);
            assertThat(out).noneMatch(t -> t.startsWith("🔴"));
            assertThat(out).singleElement().asString().startsWith("🟠").contains("kirishsiz");
        } finally {
            errors.resetContextlessLimit();
            platformDelete("path LIKE :p", marker + "%");
        }
    }

    /**
     * Kunlik xulosa: birorta kompaniya qismi yiqilsa ham (forEachActive birinchi xatoni qayta tashlaydi) platforma jurnali
     * qismi — 30 kundan eski yozuvlarni tozalash va xulosa — baribir bajariladi.
     */
    @Test
    void dailySummaryPlatformPartRunsWhenCompanyFails() {
        String marker = "/api/mon-kunlik-" + UUID.randomUUID();
        int id = uz.yuzplus.UniqueCodes.nextInt(9_700_000, 9_799_999);
        Tenant broken = new Tenant(id, Tenant.schemaFor(id)); // sxemasi (va baza roli) yoʻq — kompaniya qismi yiqiladi
        SystemErrors daily = new SystemErrors(new FixedTenants(List.of(broken)), jdbc, "", "");
        TenantContext.runPlatform(() -> jdbc.sql("""
                INSERT INTO platform.system_error (occurred_at, method, path, exception, message)
                VALUES (now() - interval '40 days', 'GET', :p, 'x.Eski', 'eski'), (now(), 'GET', :p, 'x.Yangi', 'yangi')""")
                .param("p", marker).update());
        try {
            assertThatThrownBy(() -> bare(() -> {
                daily.dailySummary();
                return null;
            })).as("kompaniya xatosi yashirilmaydi (rejali ish xatosi sifatida yoziladi)").isInstanceOf(RuntimeException.class);
            assertThat(platformCount("path = :p AND exception = 'x.Eski'", marker)).as("platforma jurnali tozalandi").isZero();
            assertThat(platformCount("path = :p AND exception = 'x.Yangi'", marker)).as("yangi yozuv qoladi").isEqualTo(1);
        } finally {
            platformDelete("path = :p", marker);
        }
    }

    /** Haqiqiy uzilish (platforma soʻrovining oʻzi yiqiladi) — «baza javob bermayapti» hali ham ketadi. */
    @Test
    void realDbOutageStillAlerts() {
        DriverManagerDataSource dead = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/yoq?connectTimeout=2", "x", "x");
        JdbcClient deadJdbc = JdbcClient.create(dead);
        HealthAlerts alerts = new HealthAlerts(deadJdbc, errors, new Tenants(deadJdbc), true, 10, 1, 100, 1, 85);
        assertThat(check(alerts)).singleElement().asString().startsWith("🔴").contains("baza javob bermayapti");
        assertThat(check(alerts)).isEmpty();
        // faqat kompaniyalar roʻyxati nomaʼlum — sanash chala deb belgilanadi, jimgina 1-kompaniya bilan cheklanmaydi
        HealthAlerts unknownList = new HealthAlerts(jdbc, errors, new Tenants(deadJdbc), true, 10, 1, 100, 1, 85);
        assertThat(bare(unknownList::recentErrors).failed()).isEqualTo(1);
    }
}
