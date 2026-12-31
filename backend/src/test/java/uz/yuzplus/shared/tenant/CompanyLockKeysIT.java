package uz.yuzplus.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;

/**
 * Bir vaqtda ishlash qulflari (pg_advisory_xact_lock) kompaniya boʻyicha: bir kompaniyadagi qulf boshqa kompaniyadagi xuddi
 * shu id li obyektni kuttirmaydi, oʻz kompaniyasida esa navbat avvalgidek. Kalit ifodalari ishlab chiqarish kodidan olinadi.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CompanyLockKeysIT {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Flyway flyway;

    @Autowired
    TransactionTemplate tx;

    private Tenant other;

    @BeforeAll
    void createCompany() {
        long id = 9_300_000 + ThreadLocalRandom.current().nextInt(99_999);
        other = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("CREATE SCHEMA " + other.schema()).update();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), other);
    }

    @AfterAll
    void dropCompany() {
        jdbc.sql("DROP SCHEMA " + other.schema() + " CASCADE").update();
    }

    @Test
    void belowCostProbeLockIsPerCompany() throws Exception {
        assertPerCompany(key("uz.yuzplus.sales.order.Orders", "BELOW_COST_LOCK_KEY"), "e");
    }

    @Test
    void recallLockIsPerCompany() throws Exception {
        assertPerCompany(key("uz.yuzplus.inventory.recall.Recalls", "RECALL_LOCK_KEY"), "p");
    }

    private void assertPerCompany(String key, String param) throws Exception {
        assertThat(key).contains("yuzplus_lock_salt()");
        long objectId = 42;
        long inDefault = TenantContext.callAs(Tenant.DEFAULT, () -> keyValue(key, param, objectId));
        long inOther = TenantContext.callAs(other, () -> keyValue(key, param, objectId));
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> keyValue(key, param, objectId))).as("barqaror").isEqualTo(inDefault);
        assertThat(inOther).as("boshqa kompaniyada boshqa kalit").isNotEqualTo(inDefault);
        assertThat(TenantContext.callAs(Tenant.DEFAULT, () -> keyValue(key, param, objectId + 1))).isNotEqualTo(inDefault);

        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = TestTenants.pool(2);
        try {
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(t -> {
                jdbc.sql("SELECT pg_advisory_xact_lock(" + key + ")").param(param, objectId).query((rs, n) -> 1).list();
                held.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            boolean sameCompany = pool.submit(() -> tryLock(Tenant.DEFAULT, key, param, objectId)).get(10, TimeUnit.SECONDS);
            boolean otherCompany = pool.submit(() -> tryLock(other, key, param, objectId)).get(10, TimeUnit.SECONDS);
            assertThat(sameCompany).as("oʻz kompaniyasida — navbat").isFalse();
            assertThat(otherCompany).as("boshqa kompaniya kutmaydi").isTrue();
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private long keyValue(String key, String param, long objectId) {
        return jdbc.sql("SELECT " + key).param(param, objectId).query(Long.class).single();
    }

    private boolean tryLock(Tenant tenant, String key, String param, long objectId) {
        return TenantContext.callAs(tenant, () -> tx.execute(t -> jdbc.sql("SELECT pg_try_advisory_xact_lock(" + key + ")")
                .param(param, objectId).query(Boolean.class).single()));
    }

    private static String key(String className, String field) throws ReflectiveOperationException {
        Field f = Class.forName(className).getDeclaredField(field);
        f.setAccessible(true);
        return (String) f.get(null);
    }
}
