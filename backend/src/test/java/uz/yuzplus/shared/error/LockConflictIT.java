package uz.yuzplus.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Haqiqiy PostgreSQL: boshqa tranzaksiya qulfni ushlab turganda soʻrov qulf kutish vaqtidan (55P03) oshadi — javob 409
 * «qayta urining», tranzaksiyada yozilgan qator orqaga qaytadi (bazada qolmaydi), tizim xatolari jurnaliga yozilmaydi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfig.class, LockConflictIT.LockController.class})
class LockConflictIT {

    static final String PREFIX = "/api/platform/sinov-qulf/";
    static final String WRITTEN = PREFIX + "yozuv";
    static final long KEY = 917_217_001L;

    @RestController
    static class LockController {
        private final JdbcClient jdbc;
        private final TransactionTemplate tx;

        LockController(JdbcClient jdbc, TransactionTemplate tx) {
            this.jdbc = jdbc;
            this.tx = tx;
        }

        @GetMapping(PREFIX + "yoz")
        @PreAuthorize("permitAll()")
        String write() {
            return TenantContext.callAs(Tenant.DEFAULT, () -> tx.execute(s -> {
                jdbc.sql("INSERT INTO system_error (method, path, exception, message, anonymous) VALUES ('GET', :p, 'sinov', 'sinov', true)")
                        .param("p", WRITTEN)
                        .update();
                jdbc.sql("SET LOCAL lock_timeout = '300ms'").update();
                jdbc.sql("SELECT pg_advisory_xact_lock(:k)").param("k", KEY).query((rs, i) -> 1).list();
                return "ok";
            }));
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @BeforeEach
    @AfterEach
    void clean() {
        TenantContext.runAs(Tenant.DEFAULT, () -> jdbc.sql("DELETE FROM system_error WHERE path LIKE :p").param("p", PREFIX + "%").update());
    }

    private long rows() {
        return TenantContext.callAs(Tenant.DEFAULT,
                () -> jdbc.sql("SELECT count(*) FROM system_error WHERE path LIKE :p").param("p", PREFIX + "%").query(Long.class).single());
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
        try {
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue();
            mvc.perform(get(PREFIX + "yoz"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value(GlobalExceptionHandler.LOCK_CONFLICT));
        } finally {
            release.countDown();
            holder.join(30_000);
        }
        assertThat(rows()).as("tranzaksiya toʻliq orqaga qaytdi, tizim xatosi yozilmadi").isZero();

        // qulf boʻshagach xuddi shu soʻrov oʻtadi
        mvc.perform(get(PREFIX + "yoz")).andExpect(status().isOk());
        assertThat(rows()).isEqualTo(1);
    }
}
