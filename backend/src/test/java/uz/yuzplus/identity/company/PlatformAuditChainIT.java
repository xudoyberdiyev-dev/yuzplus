package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import org.springframework.transaction.support.TransactionTemplate;
import uz.yuzplus.TestcontainersConfig;

/**
 * SA6-1: platforma auditi yaxlitlik zanjiri — har yozuv oldingisining SHA-256 xeshiga bogʻlanadi; UPDATE/DELETE/TRUNCATE taqiqlangan;
 * parallel yozishda zanjir uzilmaydi (seq uzluksiz); oʻzgartirilgan yozuv tekshiruvda topiladi; jurnalni faqat Egasi koʻradi; filtrlar.
 */
// xossalar PlatformCompanyIT bilan bir xil — Spring konteksti qayta ishlatiladi (kesh 12 ta; yangi kontekst boshqasini siqib chiqaradi);
// oʻz Egasi — platform_admin orqali (sa-co-egasi PlatformCompanyIT niki)
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-co-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformAuditChainIT {

    private static final String PASSWORD = "Egasi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Autowired
    PlatformAdmins admins;

    @Autowired
    TransactionTemplate tx;

    @Test
    void appendOnlyTriggersForbidUpdateDeleteTruncate() {
        admins.audit(null, "platform.test", null, Map.of("k", "v"), "127.0.0.1");
        long id = jdbc.sql("SELECT max(id) FROM platform.platform_audit").query(Long.class).single();
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.platform_audit SET action = 'x' WHERE id = :i").param("i", id).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.platform_audit WHERE id = :i").param("i", id).update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE platform.platform_audit").update()).hasStackTraceContaining("faqat qoʻshiladi");
        // zanjir boshi: orqaga surib ham, oʻchirib ham boʻlmaydi
        assertThatThrownBy(() -> jdbc.sql("UPDATE platform.platform_audit_head SET seq = 1").update())
                .hasStackTraceContaining("faqat qoʻshiladi");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.platform_audit_head").update()).hasStackTraceContaining("faqat qoʻshiladi");
        // qoʻshishda seq, prev_hash va hash — trigger hisoblaydi (qoʻlda berilgani ustidan yoziladi)
        jdbc.sql("INSERT INTO platform.platform_audit (action, seq, prev_hash, hash) VALUES ('platform.test', 1, :z, :z)")
                .param("z", "f".repeat(64)).update();
        Map<String, Object> last = jdbc.sql("SELECT seq, prev_hash, hash FROM platform.platform_audit ORDER BY seq DESC LIMIT 1")
                .query().singleRow();
        assertThat((Long) last.get("seq")).isGreaterThan(1L);
        assertThat(last.get("hash")).isNotEqualTo("f".repeat(64));
        assertChainIntact();
    }

    @Test
    void parallelWritersKeepChainContiguous() throws Exception {
        long before = jdbc.sql("SELECT coalesce(max(seq), 0) FROM platform.platform_audit").query(Long.class).single();
        int threads = 8;
        int perThread = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> all = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int n = t;
                all.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        int k = i;
                        // ikki yozuv bitta tranzaksiyada — qulf commit’gacha ushlanadi
                        tx.executeWithoutResult(st -> {
                            admins.audit(null, "platform.test", null, Map.of("t", n, "i", k, "p", "a"), null);
                            admins.audit(null, "platform.test", null, Map.of("t", n, "i", k, "p", "b"), null);
                        });
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : all) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        long after = jdbc.sql("SELECT max(seq) FROM platform.platform_audit").query(Long.class).single();
        assertThat(after - before).isGreaterThanOrEqualTo((long) threads * perThread * 2);
        assertChainIntact();
    }

    @Test
    void tamperedRowIsDetectedAndOnlyOwnerSeesJournal() throws Exception {
        employee("sa-au-egasi");
        employee("sa-au-yordam");
        employee("sa-au-hisob");
        role("sa-au-egasi", "OWNER");
        Cookie owner = enroll("sa-au-egasi");
        role("sa-au-yordam", "SUPPORT");
        role("sa-au-hisob", "ACCOUNTANT");
        Cookie support = enroll("sa-au-yordam");
        Cookie accountant = enroll("sa-au-hisob");

        mvc.perform(get("/api/platform/audit/integrity").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intact").value(true))
                .andExpect(jsonPath("$.brokenId").doesNotExist());
        // Qoidalar: audit jurnali — faqat Egasi
        mvc.perform(get("/api/platform/audit/integrity").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/audit").cookie(support)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/audit").cookie(accountant)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/audit/integrity")).andExpect(status().is4xxClientError());

        // filtrlar: amal, qidiruv, sana
        admins.audit(null, "platform.test", null, Map.of("belgi", "zanjir-sinov-77"), "10.9.8.7");
        long id = jdbc.sql("SELECT max(id) FROM platform.platform_audit").query(Long.class).single();
        mvc.perform(get("/api/platform/audit").param("q", "zanjir-sinov-77").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].intact").value(true));
        mvc.perform(get("/api/platform/audit").param("q", "zanjir-sinov-77").param("actions", "platform.login,platform.staffBlock")
                .cookie(owner)).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/platform/audit").param("q", "zanjir-sinov-77").param("actions", "platform.login,platform.test")
                .cookie(owner)).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/platform/audit").param("q", "zanjir-sinov-77").param("to", "2020-01-01").cookie(owner))
                .andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/platform/audit").param("q", "%").param("limit", "1").cookie(owner)).andExpect(status().isOk());

        // yozuvni chetlab oʻzgartirish (trigger oʻchirilgan — maʼmur huquqi bilan) → tekshiruv topadi; keyin asl holiga qaytariladi
        try {
            jdbc.sql("ALTER TABLE platform.platform_audit DISABLE TRIGGER platform_audit_append_only").update();
            jdbc.sql("UPDATE platform.platform_audit SET ip = '6.6.6.6' WHERE id = :i").param("i", id).update();
            mvc.perform(get("/api/platform/audit/integrity").cookie(owner))
                    .andExpect(jsonPath("$.intact").value(false))
                    .andExpect(jsonPath("$.brokenId").value(id));
            mvc.perform(get("/api/platform/audit").param("q", "zanjir-sinov-77").cookie(owner))
                    .andExpect(jsonPath("$.items[0].intact").value(false));
        } finally {
            jdbc.sql("UPDATE platform.platform_audit SET ip = '10.9.8.7' WHERE id = :i").param("i", id).update();
            jdbc.sql("ALTER TABLE platform.platform_audit ENABLE TRIGGER platform_audit_append_only").update();
        }
        mvc.perform(get("/api/platform/audit/integrity").cookie(owner)).andExpect(jsonPath("$.intact").value(true));

        // oxirgi yozuvlarni chetlab oʻchirish → zanjir boshi bilan mos emas («oxirgi yozuvlar yetishmaydi»); keyin qaytariladi
        admins.audit(null, "platform.test", null, Map.of("dum", "1"), null);
        admins.audit(null, "platform.test", null, Map.of("dum", "2"), null);
        jdbc.sql("DROP TABLE IF EXISTS platform.audit_tail_test").update();
        jdbc.sql("""
                CREATE TABLE platform.audit_tail_test AS
                SELECT * FROM platform.platform_audit WHERE seq > (SELECT max(seq) - 2 FROM platform.platform_audit)""").update();
        try {
            jdbc.sql("ALTER TABLE platform.platform_audit DISABLE TRIGGER platform_audit_append_only").update();
            jdbc.sql("DELETE FROM platform.platform_audit WHERE id IN (SELECT id FROM platform.audit_tail_test)").update();
            mvc.perform(get("/api/platform/audit/integrity").cookie(owner))
                    .andExpect(jsonPath("$.intact").value(false))
                    .andExpect(jsonPath("$.tailMissing").value(true))
                    .andExpect(jsonPath("$.brokenId").doesNotExist());
        } finally {
            jdbc.sql("ALTER TABLE platform.platform_audit DISABLE TRIGGER platform_audit_chain").update();
            jdbc.sql("INSERT INTO platform.platform_audit OVERRIDING SYSTEM VALUE SELECT * FROM platform.audit_tail_test").update();
            jdbc.sql("ALTER TABLE platform.platform_audit ENABLE TRIGGER platform_audit_chain").update();
            jdbc.sql("ALTER TABLE platform.platform_audit ENABLE TRIGGER platform_audit_append_only").update();
            jdbc.sql("DROP TABLE platform.audit_tail_test").update();
        }
        mvc.perform(get("/api/platform/audit/integrity").cookie(owner))
                .andExpect(jsonPath("$.intact").value(true))
                .andExpect(jsonPath("$.tailMissing").value(false));
        assertChainIntact();
    }

    @Test
    void companyUserCannotReadPlatformAudit() throws Exception {
        employee("sa-au-direktor");
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"sa-au-direktor\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie erp = cookie(r);
        mvc.perform(get("/api/platform/audit").cookie(erp)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/audit/integrity").cookie(erp)).andExpect(status().isForbidden());
    }

    private void assertChainIntact() {
        Map<String, Object> r = jdbc.sql("SELECT checked, broken_id, last_seq, tail_ok FROM platform.audit_chain_break()")
                .query().singleRow();
        assertThat(r.get("broken_id")).isNull();
        assertThat(r.get("tail_ok")).isEqualTo(true);
        assertThat(r.get("checked")).isEqualTo(r.get("last_seq"));
    }

    private void employee(String login) {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
    }

    private void role(String login, String role) {
        jdbc.sql("""
                INSERT INTO platform.platform_admin (account_id, role)
                SELECT id, :r FROM platform.account WHERE login = :l ON CONFLICT DO NOTHING""").param("l", login).param("r", role).update();
    }

    private Cookie enroll(String login) throws Exception {
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", login).update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        String code = TotpCodes.next(secret);
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(ok);
    }

    private static Cookie cookie(MvcResult r) {
        for (String h : r.getResponse().getHeaders("Set-Cookie")) {
            if (h.startsWith("YUZPLUS_SESSION=")) {
                return new Cookie("YUZPLUS_SESSION", h.substring("YUZPLUS_SESSION=".length(), h.indexOf(';')));
            }
        }
        throw new AssertionError("seans cookie yoʻq");
    }
}
