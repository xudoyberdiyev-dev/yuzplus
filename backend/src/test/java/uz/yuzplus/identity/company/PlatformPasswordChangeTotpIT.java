package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.TenantContext;

/**
 * Super admin oʻz parolini almashtirishda TOTP kodi bir martalik va atomar: kirishda ishlatilgan kod ham, parol almashtirishda
 * ishlatilgan kod ham qayta oʻtmaydi (kirishdagi «oxirgi ishlatilgan qadam» bilan bitta mexanizm); bir xil kod bilan ikkita parallel
 * soʻrovdan faqat bittasi oʻtadi, parol bir marta oʻzgaradi; qayta ishlatilgan kod — notoʻgʻri kod hisoblagichiga yoziladi.
 * Alohida kontekst — alohida (toza) baza. Kodlar qadam boʻyicha hisoblanadi ({@code totp_last_step} har ssenariy boshida
 * oʻrnatiladi) — 30 soniyalik qadamni kutish shart emas.
 */
@SpringBootTest(properties = {
    "yuzplus.tenant.db-roles=true",
    "yuzplus.tenant.require-isolation=true",
    "yuzplus.tenant.technical-company-one=true",
    "yuzplus.platform.owner-login=sa-tb-egasi",
    "yuzplus.platform.secret-key=sinov-kaliti-2026",
    "yuzplus.bootstrap.login=sa-tb-egasi",
    "yuzplus.bootstrap.password=Egasi-parol-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformPasswordChangeTotpIT {

    private static final String OWNER = "sa-tb-egasi";

    /** Joriy parol (testlar uni almashtiradi). */
    private static String password = "Egasi-parol-2026";

    /** Ochiq ilova siri (birinchi kirishda). */
    private static String secret;

    /** Egasining seansi (2FA bir marta ulanadi). */
    private static Cookie session;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    /**
     * Ketma-ket: kirishda ishlatilgan kod — rad; eskiroq (lekin oynadagi) qadam — rad; yangi qadam — oʻtadi; oʻsha kod bilan yana
     * almashtirish (yangi joriy parol bilan) — rad, parol ikkinchi marta oʻzgarmaydi. Har rad — kod hisoblagichiga +1.
     */
    @Test
    void codeIsSingleUseAcrossLoginAndPasswordChange() throws Exception {
        Cookie a = enrollOnce();
        long id = accountId();
        long cur = freshStep();
        setLastStep(id, cur - 2);
        clearCodeCounter(id);
        long denied = audits(id, "platform.passwordChangeDenied");

        // kirish (ikkinchi seans) kod bilan — shu qadam sarflandi
        String loginCode = Totp.code(secret, cur);
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + OWNER + "\",\"password\":\"" + password + "\",\"code\":\"" + loginCode + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OK"));
        assertThat(lastStep(id)).isEqualTo(cur);

        // 1) kirishdagi kod parol almashtirishda qayta oʻtmaydi
        String first = "Birinchi-yangi-parol-2027";
        mvc.perform(change(a, password, first, loginCode)).andExpect(status().isUnauthorized());
        assertThat(passwordIs(password)).isTrue();
        assertThat(codeFailures(id)).isEqualTo(1);

        // 2) oynadagi, lekin oxirgi ishlatilgandan eski qadam — ham rad (qadam faqat oldinga)
        mvc.perform(change(a, password, first, Totp.code(secret, cur - 1))).andExpect(status().isUnauthorized());
        assertThat(passwordIs(password)).isTrue();
        assertThat(codeFailures(id)).isEqualTo(2);
        assertThat(lastStep(id)).isEqualTo(cur);

        // 3) yangi qadam — oʻtadi
        String code = Totp.code(secret, cur + 1);
        MvcResult done = mvc.perform(change(a, password, first, code)).andExpect(status().isNoContent()).andReturn();
        a = cookieOr(done, a);
        session = a;
        assertThat(passwordIs(first)).isTrue();
        password = first;
        assertThat(lastStep(id)).isEqualTo(cur + 1);
        long changes = audits(id, "platform.passwordChange");

        // 4) oʻsha kod bilan yana almashtirish (yangi joriy parol bilan) — rad, parol oʻzgarmaydi
        mvc.perform(change(a, first, "Ikkinchi-yangi-parol-2027", code)).andExpect(status().isUnauthorized());
        assertThat(passwordIs(first)).isTrue();
        assertThat(audits(id, "platform.passwordChange")).isEqualTo(changes);
        assertThat(codeFailures(id)).isEqualTo(3);
        assertThat(audits(id, "platform.passwordChangeDenied")).isEqualTo(denied + 3);
    }

    /**
     * Parallel: ikki seansdan bir xil toʻgʻri kod bilan bir vaqtda ikki xil yangi parol — faqat bittasi 204, ikkinchisi 401
     * (notoʻgʻri kod javobi); bazadagi parol — gʻolibniki, almashtirish auditi bitta, qadam bir marta sarflangan.
     */
    @Test
    void parallelChangesWithSameCodeOnlyOneSucceeds() throws Exception {
        Cookie a = enrollOnce();
        long id = accountId();
        long cur = freshStep();
        setLastStep(id, cur - 2);
        clearCodeCounter(id);

        // ikkinchi seans (boshqa brauzer) — kirish qadami cur-1
        MvcResult login = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + OWNER + "\",\"password\":\"" + password + "\",\"code\":\""
                                + Totp.code(secret, cur - 1) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OK")).andReturn();
        Cookie b = cookie(login);
        long before = audits(id, "platform.passwordChange");

        String code = Totp.code(secret, cur);
        String current = password;
        List<String> targets = List.of("Parallel-birinchi-parol-2027", "Parallel-ikkinchi-parol-2027");
        List<Cookie> cookies = List.of(a, b);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<MvcResult>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 2; i++) {
                Cookie c = cookies.get(i);
                String target = targets.get(i);
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return mvc.perform(change(c, current, target, code)).andReturn();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            String winner = null;
            for (int i = 0; i < 2; i++) {
                MvcResult r = results.get(i).get(60, TimeUnit.SECONDS);
                int s = r.getResponse().getStatus();
                statuses.add(s);
                if (s == 204) {
                    winner = targets.get(i);
                    session = cookieOr(r, cookies.get(i));
                }
            }
            assertThat(statuses).containsExactlyInAnyOrder(204, 401);
            assertThat(winner).isNotNull();
            assertThat(passwordIs(winner)).isTrue();
            assertThat(passwordIs(current)).isFalse();
            assertThat(audits(id, "platform.passwordChange")).isEqualTo(before + 1);
            assertThat(lastStep(id)).isEqualTo(cur);
            // yutqazgan soʻrov odatda kod bosqichida rad (+1); seansi gʻolib tomonidan yopilgan boʻlsa — undan oldin
            assertThat(codeFailures(id)).isLessThanOrEqualTo(1);
            password = winner;
        } finally {
            pool.shutdownNow();
        }
    }

    // ===== yordamchi =====

    /** Joriy qadam; qadam oxiriga 5 soniyadan kam qolgan boʻlsa — keyingisini kutadi (ssenariy bitta qadamda boshlansin). */
    private static long freshStep() throws InterruptedException {
        long now = Instant.now().getEpochSecond();
        if (now % Totp.STEP_SECONDS >= Totp.STEP_SECONDS - 5) {
            Thread.sleep((Totp.STEP_SECONDS - now % Totp.STEP_SECONDS + 1) * 1000L);
        }
        return Instant.now().getEpochSecond() / Totp.STEP_SECONDS;
    }

    private org.springframework.test.web.servlet.RequestBuilder change(Cookie c, String current, String next, String code) {
        return post("/api/platform/password/change").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\",\"code\":\"" + code + "\"}");
    }

    private Cookie enrollOnce() throws Exception {
        if (session != null) {
            return session;
        }
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + OWNER + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + Totp.code(secret, Instant.now().getEpochSecond() / Totp.STEP_SECONDS) + "\"}"))
                .andExpect(status().isOk()).andReturn();
        session = cookie(ok);
        return session;
    }

    private long accountId() {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(Long.class).single());
    }

    private void setLastStep(long id, long step) {
        TenantContext.runPlatform(() -> jdbc.sql("UPDATE platform.account SET totp_last_step = :t WHERE id = :a")
                .param("t", step).param("a", id).update());
    }

    private long lastStep(long id) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT totp_last_step FROM platform.account WHERE id = :a").param("a", id)
                .query(Long.class).single());
    }

    private void clearCodeCounter(long id) {
        TenantContext.runPlatform(() -> jdbc.sql("DELETE FROM platform.login_throttle WHERE login = :k")
                .param("k", PlatformAdmins.codeThrottleKey(id)).update());
    }

    private int codeFailures(long id) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT failed_count FROM platform.login_throttle WHERE login = :k")
                .param("k", PlatformAdmins.codeThrottleKey(id)).query(Integer.class).optional().orElse(0));
    }

    private long audits(long id, String action) {
        return TenantContext.callPlatform(() -> jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND action = :x")
                .param("a", id).param("x", action).query(Long.class).single());
    }

    private boolean passwordIs(String raw) {
        String hash = TenantContext.callPlatform(() -> jdbc.sql("SELECT password_hash FROM platform.account WHERE login = :l").param("l", OWNER)
                .query(String.class).single());
        return encoder.matches(raw, hash);
    }

    private static Cookie cookieOr(MvcResult r, Cookie fallback) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        return fallback;
    }

    private static Cookie cookie(MvcResult r) {
        Cookie c = cookieOr(r, null);
        if (c == null) {
            throw new AssertionError("sessiya yoʻq");
        }
        return c;
    }
}
