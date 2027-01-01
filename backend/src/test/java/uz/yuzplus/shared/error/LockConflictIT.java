package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Haqiqiy PostgreSQL: boshqa tranzaksiya qulfni ushlab turganda soʻrov qulf kutish vaqtidan (55P03) oshadi — Spring tarjima qilgan
 * xato umumiy ishlovchida 409 «qayta urining» boʻladi, tranzaksiyada yozilgan qator orqaga qaytadi (bazada qolmaydi).
 * (Alohida test kontrolleri yoʻq — umumiy test konteksti qayta ishlatiladi.)
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class LockConflictIT {

    static final String PATH = "/sinov-qulf/yozuv";
    static final long KEY = 917_217_001L;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    GlobalExceptionHandler handler;

    @BeforeEach
    @AfterEach
    void clean() {
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("DELETE FROM system_error WHERE path = :p").param("p", PATH).update());
    }

    private long rows() {
        return TenantContext.callAs(Tenant.DEFAULT,
                () -> jdbc.sql("SELECT count(*) FROM system_error WHERE path = :p").param("p", PATH).query(Long.class).single());
    }

    /** Hujjat oʻtkazishga oʻxshash: avval yozadi, soʻng band qulfni kutadi. */
    private void writeThenLock() {
        TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(s -> {
            jdbc.sql("INSERT INTO system_error (method, path, exception, message, anonymous) VALUES ('GET', :p, 'sinov', 'sinov', true)")
                    .param("p", PATH)
                    .update();
            jdbc.sql("SET LOCAL lock_timeout = '300ms'").update();
            jdbc.sql("SELECT pg_advisory_xact_lock(:k)").param("k", KEY).query((rs, i) -> 1).list();
        }));
    }

    @Test
    void lockTimeoutAnswers409AndRollsBack() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> TenantContext.runAs(Tenant.DEFAULT, () -> tx.executeWithoutResult(s -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(:k)").param("k", KEY).query((rs, i) -> 1).list();
            locked.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        })));
        holder.start();
        RuntimeException failure = null;
        try {
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
            try {
                writeThenLock();
            } catch (RuntimeException e) {
                failure = e;
            }
        } finally {
            release.countDown();
            holder.join(30_000);
        }
        assertThat(failure).as("qulf kutish vaqti oshdi").isNotNull();
        assertThat(GlobalExceptionHandler.lockConflict(failure)).as(failure.toString()).isTrue();
        ProblemDetail pd = handler.unexpected(failure, new MockHttpServletRequest("POST", "/api/sinov"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("code", GlobalExceptionHandler.LOCK_CONFLICT);
        assertThat(rows()).as("tranzaksiya toʻliq orqaga qaytdi").isZero();

        // qulf boʻshagach xuddi shu amal oʻtadi
        writeThenLock();
        assertThat(rows()).isEqualTo(1);
    }
}
