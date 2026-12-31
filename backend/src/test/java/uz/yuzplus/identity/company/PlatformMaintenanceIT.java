package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.ResultActions;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA6-5: texnik ishlar rejimi — ruxsat (faqat {@code settings.manage}: ERP foydalanuvchisi va Sotuv — 403), tasdiq soʻzi, davr
 * tekshiruvi va kesishish (409), 24 soat oldingi banner (yopib boʻlmaydi), rejim davomida ERP (ochiq sessiya, yangi kirish), haydovchi
 * ilovasi (kirish va Bearer token) — 503 foydalanuvchi tilida, super admin paneli ochiq; oʻchirilgach va muddat tugagach — darhol ochiladi;
 * har amal auditda.
 */
// Kontekst PlatformAnnouncementIT / PlatformSupportIT bilan bir xil (xuddi shu xususiyatlar) — kontekst keshi oshib ketmasin.
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ms-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformMaintenanceIT {

    private static final String PASSWORD = "Egasi-parol-2026";
    private static final Map<String, Cookie> SESSIONS = new ConcurrentHashMap<>();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    Flyway flyway;

    @Autowired
    Tenants tenants;

    @Autowired
    MaintenanceGate gate;

    @Autowired
    PlatformMaintenance maintenance;

    private Tenant tenant;

    @AfterEach
    void cleanup() {
        // Boshqa testlar texnik ishlarsiz ishlasin
        jdbc.sql("DELETE FROM platform.maintenance").update();
        gate.invalidate();
        if (tenant != null) {
            TenantContext.runPlatform(() -> jdbc.sql("""
                    DELETE FROM platform.device_route WHERE company_id = %1$d;
                    DELETE FROM platform.membership WHERE company_id = %1$d;
                    DELETE FROM platform.company WHERE id = %1$d;
                    DROP SCHEMA %2$s CASCADE""".formatted(tenant.companyId(), tenant.schema())).update());
            tenant = null;
        }
        tenants.invalidate();
    }

    @Test
    void permissionsValidationAndBanner() throws Exception {
        String login = director(company());
        Cookie ca = cookie(login(login).andExpect(status().isOk()).andReturn());
        Cookie sales = staff("sa-mt-sotuv", "SALES");
        Cookie owner = staff("sa-mt-egasi", "OWNER");
        Instant from = Instant.now().plus(Duration.ofHours(2));

        // ERP foydalanuvchisi va Sotuv — yopiq
        mvc.perform(get("/api/platform/maintenance").cookie(ca)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/maintenance").cookie(sales)).andExpect(status().isForbidden());
        plan(sales, from, from.plus(Duration.ofHours(2)), "Matn").andExpect(status().isForbidden());
        now(sales, "Texnik ishlar", 30).andExpect(status().isForbidden());
        now(ca, "Texnik ishlar", 30).andExpect(status().isForbidden());

        // tekshiruvlar
        now(owner, "texnik", 30).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("maintenance.confirm"));
        now(owner, "Texnik ishlar", 1).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("maintenance.minutes"));
        plan(owner, Instant.now().minus(Duration.ofMinutes(5)), from, "Matn").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("maintenance.period"));
        plan(owner, from, from.plus(Duration.ofHours(73)), "Matn").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("maintenance.period"));
        plan(owner, from, from.plus(Duration.ofHours(2)), " ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("maintenance.textRequired"));
        assertThat(count()).isZero();

        // rejalashtirish → kesishgan davr — 409
        long id = id(plan(owner, from, from.plus(Duration.ofHours(2)), "Tizim yangilanadi"));
        plan(owner, from.plus(Duration.ofHours(1)), from.plus(Duration.ofHours(3)), "Yana").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("maintenance.overlap"));
        mvc.perform(get("/api/platform/maintenance").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").doesNotExist())
                .andExpect(jsonPath("$.planned[0].id").value(id))
                .andExpect(jsonPath("$.planned[0].status").value("PLANNED"))
                .andExpect(jsonPath("$.planned[0].reason").value("Ichki sabab"));

        // 24 soat oldin — ERP’da banner (birinchi, yopib boʻlmaydi); kirish hali ochiq
        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(-id))
                .andExpect(jsonPath("$[0].dismissible").value(false))
                .andExpect(jsonPath("$[0].tone").value("WARNING"))
                .andExpect(jsonPath("$[0].body").value("Tizim yangilanadi"));
        mvc.perform(post("/api/announcements/" + (-id) + "/dismiss").with(csrf()).cookie(ca)).andExpect(status().isNotFound());
        mvc.perform(get("/api/announcements").cookie(ca).cookie(new Cookie("YUZPLUS_LOCALE", "ru"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].body").value("Система обновится"))
                .andExpect(jsonPath("$[0].title").value(containsString("Технические работы")));
        mvc.perform(get("/api/auth/me").cookie(ca)).andExpect(status().isOk());

        // bekor qilish → banner yoʻq, takror — 409
        end(owner, id).andExpect(status().isOk());
        end(owner, id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("maintenance.state"));
        mvc.perform(get("/api/announcements").cookie(ca)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + (-id) + ")]").isEmpty());
        mvc.perform(get("/api/platform/maintenance").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.recent[0].status").value("CANCELLED"));

        assertThat(jdbc.sql("""
                        SELECT action FROM platform.platform_audit WHERE action LIKE 'platform.maintenance%'
                          AND (details ->> 'maintenance')::bigint = :id ORDER BY seq""")
                .param("id", id).query(String.class).list())
                .containsExactly("platform.maintenancePlan", "platform.maintenanceEnd");
    }

    @Test
    void accessClosedDuringMaintenanceAndReopens() throws Exception {
        String login = director(company());
        Cookie session = cookie(login(login).andExpect(status().isOk()).andReturn());
        Cookie owner = staff("sa-mt-egasi", "OWNER");

        long id = id(now(owner, "Texnik ishlar", 30));
        // Ochiq sessiya, yangi kirish, haydovchi ilovasi (kirish va token), televizor — 503; xato matni tilda
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("maintenance.active")).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.maintenance.message").value("Shoshilinch ishlar"))
                .andExpect(jsonPath("$.maintenance.startsAt").exists())
                .andExpect(jsonPath("$.maintenance.endsAt").exists());
        login(login).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("maintenance.active"));
        // Brauzer oynasida (fayl havolasi) — 503 uchun alohida HTML sahifa
        mvc.perform(get("/api/auth/me").cookie(session).header("Sec-Fetch-Mode", "navigate")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"))
                .andExpect(status().isServiceUnavailable()).andExpect(header().exists("Retry-After"))
                .andExpect(header().string("Content-Type", containsString("text/html")))
                .andExpect(content().string(containsString("Xizmat vaqtincha ishlamayapti")));
        mvc.perform(post("/api/auth/login").with(csrf()).cookie(new Cookie("YUZPLUS_LOCALE", "ru")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value(containsString("технические работы")));
        mvc.perform(post("/api/auth/login").with(csrf()).cookie(new Cookie("YUZPLUS_LOCALE", "uz-Cyrl"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value(containsString("техник ишлар")))
                .andExpect(jsonPath("$.maintenance.message").value("Шошилинч ишлар"));
        mvc.perform(post("/api/mobile/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("maintenance.active"));
        mvc.perform(get("/api/mobile/deliveries").header("Authorization", "Bearer " + UUID.randomUUID()))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/screen/board").header("X-Screen-Key", "x")).andExpect(status().isServiceUnavailable());
        // Yoʻl hiylalari ham yopiq (katta harf, ikki qiya chiziq)
        mvc.perform(get("/API/platform/maintenance").cookie(session)).andExpect(status().isServiceUnavailable());
        // Super admin paneli va holat tekshiruvi — ochiq; ikkinchi «Hozir yoqish» — 409
        mvc.perform(get("/api/platform/maintenance").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.active.id").value(id))
                .andExpect(jsonPath("$.active.emergency").value(true))
                .andExpect(jsonPath("$.active.status").value("ACTIVE"));
        now(owner, "Texnik ishlar", 30).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("maintenance.alreadyOn"));

        // Rejimni oʻchirish — darhol ochiladi (oʻsha sessiya ham)
        end(owner, id).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isOk());
        login(login).andExpect(status().isOk());
        mvc.perform(get("/api/platform/maintenance").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").doesNotExist())
                .andExpect(jsonPath("$.recent[0].status").value("ENDED"));

        // Muddat tugashi bilan (oʻchirilmasa ham) — kesh kutmasdan ochiladi
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-mt-egasi'").query(Long.class).single();
        jdbc.sql("""
                INSERT INTO platform.maintenance (starts_at, ends_at, message_latn, created_by)
                VALUES (now() - interval '1 minute', now() + interval '3 seconds', 'Qisqa', :a)""").param("a", account).update();
        gate.invalidate();
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isServiceUnavailable());
        Thread.sleep(3_500);
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isOk());

        assertThat(jdbc.sql("""
                        SELECT action FROM platform.platform_audit WHERE action LIKE 'platform.maintenance%'
                          AND (details ->> 'maintenance')::bigint = :id ORDER BY seq""")
                .param("id", id).query(String.class).list())
                .containsExactly("platform.maintenanceNow", "platform.maintenanceEnd");
    }

    @Test
    void startNowRespectsPlannedAndParallelWritersConflict() throws Exception {
        Cookie owner = staff("sa-mt-egasi", "OWNER");
        long me = jdbc.sql("SELECT id FROM platform.account WHERE login = 'sa-mt-egasi'").query(Long.class).single();
        Instant soon = Instant.now().plus(Duration.ofMinutes(10));
        id(plan(owner, soon, soon.plus(Duration.ofHours(1)), "Reja"));
        // «Hozir yoqish» rejalashtirilgan davrga tushsa — 409; undan oldin tugasa — mumkin
        now(owner, "Texnik ishlar", 30).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("maintenance.overlap"));
        assertThat(count()).isEqualTo(1);
        jdbc.sql("DELETE FROM platform.maintenance").update();
        gate.invalidate();

        // Ikki parallel kesishgan reja va ikki parallel «Hozir yoqish» — bittadan muvaffaqiyat, bazada bitta yozuv
        Instant from = Instant.now().plus(Duration.ofHours(5));
        assertThat(parallel(() -> maintenance.plan(new PlatformMaintenance.NewMaintenance(from, from.plus(Duration.ofHours(2)), "Parallel",
                null, null), me, "127.0.0.1"))).isEqualTo(1);
        assertThat(count()).isEqualTo(1);
        jdbc.sql("DELETE FROM platform.maintenance").update();
        gate.invalidate();
        assertThat(parallel(() -> maintenance.startNow(new PlatformMaintenance.MaintenanceNow(30, "Parallel", null, null, "Texnik ishlar"),
                me, "127.0.0.1"))).isEqualTo(1);
        assertThat(count()).isEqualTo(1);
    }

    /** Ikki oqim bir vaqtda; muvaffaqiyatlar soni (qolgani — 409 conflict boʻlishi shart). */
    private static int parallel(java.util.function.LongSupplier call) throws Exception {
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<Boolean>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    try {
                        call.getAsLong();
                        return true;
                    } catch (uz.yuzplus.shared.error.YuzplusException e) {
                        assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
                        return false;
                    }
                }));
            }
            int ok = 0;
            for (var f : results) {
                ok += f.get(30, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0;
            }
            return ok;
        } finally {
            pool.shutdownNow();
        }
    }

    private long count() {
        return jdbc.sql("SELECT count(*) FROM platform.maintenance").query(Long.class).single();
    }

    private ResultActions plan(Cookie c, Instant s, Instant e, String message) throws Exception {
        String ru = "Tizim yangilanadi".equals(message) ? ",\"messageRu\":\"Система обновится\"" : "";
        return mvc.perform(post("/api/platform/maintenance").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"startsAt\":\"" + s + "\",\"endsAt\":\"" + e + "\",\"messageLatn\":\"" + message + "\"" + ru
                        + ",\"reason\":\"Ichki sabab\"}"));
    }

    private ResultActions now(Cookie c, String confirm, int minutes) throws Exception {
        return mvc.perform(post("/api/platform/maintenance/now").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"minutes\":" + minutes + ",\"messageLatn\":\"Shoshilinch ishlar\",\"confirm\":\"" + confirm + "\"}"));
    }

    private ResultActions end(Cookie c, long id) throws Exception {
        return mvc.perform(post("/api/platform/maintenance/" + id + "/end").with(csrf()).cookie(c));
    }

    private static long id(ResultActions r) throws Exception {
        MvcResult res = r.andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(res.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private ResultActions login(String login) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"));
    }

    private Tenant company() {
        long id = 9_600_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, 'ACTIVE')")
                .param("i", id).param("n", "Texnik " + id).param("s", t.schema()).update();
        jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        TenantContext.runAs(t, () -> jdbc.sql("INSERT INTO company (name) VALUES ('Texnik')").update());
        tenant = t;
        return t;
    }

    /** Kompaniya direktori (login qaytariladi). */
    private String director(Tenant t) {
        String login = "mt-d" + UUID.randomUUID().toString().substring(0, 8);
        TenantContext.runAs(t, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Rustam Xolmatov', id, :h, false FROM role WHERE code = 'DIRECTOR'""")
                .param("l", login).param("h", encoder.encode(PASSWORD)).update());
        return login;
    }

    /** Platforma xodimi (1-kompaniya ERP hisobi → platform.account), rol, 2FA ulash (PlatformAnnouncementIT dagidek). */
    private Cookie staff(String login, String role) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
        long account = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                .param("a", account).param("r", role).update();
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", login).update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + TotpCodes.next(secret) + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie session = cookie(ok);
        SESSIONS.put(login, session);
        return session;
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("sessiya yoʻq");
    }
}
