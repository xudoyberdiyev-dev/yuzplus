package uz.yuzplus.catalog.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestTenants;
import uz.yuzplus.TestcontainersConfig;

/**
 * KOʻCH: ommaviy import nomlar maydonining eksklyuziv qulfini ushlab turganda yakka yaratish / tahrir — cheksiz kutmaydi (≈5 s dan
 * keyin 409 {@code product.importInProgress}) va qulf tartibi (avval nomlar maydoni, keyin qator) importning FOR KEY SHARE havolasi
 * bilan deadlock bermaydi.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ProductNameSpaceLockIT {

    private static final String PASSWORD = "Sinov-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Products products;

    @Autowired
    PlatformTransactionManager txManager;

    private Cookie loginAs(String role) throws Exception {
        String login = "pns" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :login, 'Sinov', id, :hash, false FROM role WHERE code = :role""")
                .param("login", login)
                .param("hash", encoder.encode(PASSWORD))
                .param("role", role)
                .update();
        MvcResult r = mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andReturn();
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yo'q");
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, Cookie session, String body) {
        return b.with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String body(String name) {
        long unit = jdbc.sql("SELECT id FROM unit WHERE short_name = 'dona'").query(Long.class).single();
        return "{\"name\":\"" + name + "\",\"unitId\":" + unit
                + ",\"barcodes\":[\"IT-" + UUID.randomUUID().toString().substring(0, 12) + "\"]"
                + ",\"controlled\":false,\"marked\":true,\"prescription\":false,\"vatRate\":\"12\",\"minQty\":2,\"maxQty\":100}";
    }

    private long create(Cookie s, String name) throws Exception {
        MvcResult r = mvc.perform(json(post("/api/products"), s, body(name))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        return Long.parseLong(r.getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*", "$1"));
    }

    /** «Import»: eksklyuziv nom qulfi — {@code acquired} dan keyin {@code release} kutiladi; {@code during} — qulf ostida. */
    private Future<Void> holdImportLock(ExecutorService pool, CountDownLatch acquired, CountDownLatch release, Runnable during) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        return pool.submit(() -> {
            tx.executeWithoutResult(st -> {
                products.lockNamesForImport();
                acquired.countDown();
                during.run();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            return null;
        });
    }

    @Test
    void singleEditDuringImportFailsFastWithImportInProgress() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        long id = create(purchaser, "Nomqulf " + tag);
        ExecutorService pool = TestTenants.pool(2);
        try {
            CountDownLatch acquired = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<Void> imp = holdImportLock(pool, acquired, release, () -> {});
            assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();

            long t0 = System.nanoTime();
            MvcResult upd = mvc.perform(json(put("/api/products/" + id), purchaser, body("Nomqulf " + tag + " 2"))).andReturn();
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            assertThat(upd.getResponse().getStatus()).isEqualTo(409);
            assertThat(upd.getResponse().getContentAsString()).contains("product.importInProgress");
            assertThat(ms).isBetween(4_500L, 8_000L);

            MvcResult crt = mvc.perform(json(post("/api/products"), purchaser, body("Nomqulf yangi " + tag))).andReturn();
            assertThat(crt.getResponse().getStatus()).isEqualTo(409);
            assertThat(crt.getResponse().getContentAsString()).contains("product.importInProgress");

            release.countDown();
            imp.get(30, TimeUnit.SECONDS);
            // Import tugadi — tahrir oʻtadi, oldingi urinish hech narsa oʻzgartirmagan
            assertThat(jdbc.sql("SELECT name FROM product WHERE id = :id").param("id", id).query(String.class).single())
                    .isEqualTo("Nomqulf " + tag);
            MvcResult ok = mvc.perform(json(put("/api/products/" + id), purchaser, body("Nomqulf " + tag + " 2"))).andReturn();
            assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Qulf tartibi: tahrir nomlar maydonini kutayotganda mahsulot qatorini (FOR UPDATE) ushlamaydi — import shu mahsulotga havola
     * qiluvchi qator (FOR KEY SHARE) qoʻshsa darhol oʻtadi; import tugagach tahrir muvaffaqiyatli.
     */
    @Test
    void editWaitsForNameSpaceBeforeRowLock() throws Exception {
        Cookie purchaser = loginAs("PURCHASER");
        String tag = UUID.randomUUID().toString().substring(0, 6);
        long id = create(purchaser, "Tartib " + tag);
        ExecutorService pool = TestTenants.pool(2);
        try {
            CountDownLatch acquired = new CountDownLatch(1);
            CountDownLatch editStarted = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicLong keyShareMs = new java.util.concurrent.atomic.AtomicLong(-1);
            Future<Void> imp = holdImportLock(pool, acquired, release, () -> {
                try {
                    assertThat(editStarted.await(10, TimeUnit.SECONDS)).isTrue();
                    Thread.sleep(1_000); // tahrir qulf kutishiga yetib borsin
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                long t0 = System.nanoTime();
                jdbc.sql("SELECT id FROM product WHERE id = :id FOR KEY SHARE").param("id", id).query(Long.class).single();
                keyShareMs.set((System.nanoTime() - t0) / 1_000_000L);
            });
            assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Integer> edit = pool.submit(() -> {
                editStarted.countDown();
                return mvc.perform(json(put("/api/products/" + id), purchaser, body("Tartib " + tag + " 2")))
                        .andReturn().getResponse().getStatus();
            });
            // FOR KEY SHARE tugagach importni yakunlaymiz (tahrir 5 s chegarasidan oldin)
            long until = System.nanoTime() + 4_000_000_000L;
            while (keyShareMs.get() < 0 && System.nanoTime() < until) {
                Thread.sleep(20);
            }
            release.countDown();
            imp.get(30, TimeUnit.SECONDS);
            assertThat(keyShareMs.get()).isBetween(0L, 1_500L);
            assertThat(edit.get(30, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
    }
}
