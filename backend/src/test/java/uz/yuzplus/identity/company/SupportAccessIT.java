package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA5-2: «Kompaniya nomidan kirish» — ruxsatsiz 403/409, ruxsat faqat Direktor / Bosh administrator, bir vaqtda bitta ruxsat, token bir
 * martalik, seans faqat koʻrish (yozuv 403), bekor qilinsa / muddati tugasa seans yopiladi, kompaniya devori, audit (ikkala jurnal),
 * chiqish, «Yangi imkoniyatlar» kaliti, bir brauzerda platforma seansi bilan aralashmaslik.
 */
// Kontekst PlatformSupportIT bilan bir xil (xuddi shu xususiyatlar) — kontekst keshi chegarasi. Egasi logini ishlatilmaydi.
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ms-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class SupportAccessIT {

    private static final String PASSWORD = "Egasi-parol-2026";
    private static final Map<String, Cookie> SESSIONS = new java.util.concurrent.ConcurrentHashMap<>();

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
    SupportAccess access;

    private final List<Tenant> created = new java.util.ArrayList<>();

    /**
     * Token almashtirish IP boʻyicha daqiqasiga {@link SupportSessionController#REDEEM_PER_MINUTE} ta («support-redeem» chelagi).
     * Klassda ~25 ta almashtirish bor va MockMvc da hammasi 127.0.0.1 dan — bir daqiqaga sigʻsa 21-chisi 429 olardi (beqarorlik).
     * Har test (JUnit har test uchun yangi nusxa) oʻz IP sidan keladi: chelaklar testlar orasida umumiy emas, production oʻzgarmaydi.
     */
    private static final java.util.concurrent.atomic.AtomicInteger IP_SEQ = new java.util.concurrent.atomic.AtomicInteger();

    private final org.springframework.test.web.servlet.request.RequestPostProcessor ownIp = withIp(IP_SEQ.incrementAndGet());

    private static org.springframework.test.web.servlet.request.RequestPostProcessor withIp(int n) {
        String ip = "10.77." + (n / 250) + "." + (n % 250 + 1);
        return r -> {
            r.setRemoteAddr(ip);
            return r;
        };
    }

    @AfterEach
    void dropCompanies() {
        for (Tenant t : created) {
            TenantContext.runPlatform(() -> jdbc.sql("""
                    SET session_replication_role = replica;
                    DELETE FROM platform.support_session WHERE company_id = %1$d;
                    DELETE FROM platform.support_access_grant WHERE company_id = %1$d;
                    DELETE FROM platform.support_message WHERE ticket_id IN (SELECT id FROM platform.support_ticket WHERE company_id = %1$d);
                    DELETE FROM platform.support_ticket WHERE company_id = %1$d;
                    DELETE FROM platform.device_route WHERE company_id = %1$d;
                    DELETE FROM platform.membership WHERE company_id = %1$d;
                    DELETE FROM platform.company WHERE id = %1$d;
                    SET session_replication_role = origin;
                    DROP SCHEMA %2$s CASCADE""".formatted(t.companyId(), t.schema())).update());
        }
        created.clear();
        tenants.invalidate();
    }

    @Test
    void grantRulesAndPermissions() throws Exception {
        Tenant a = company(true);
        Tenant off = company(false);
        Cookie director = director(a);
        Cookie manager = employee(a, "OPERATOR");
        Cookie offDirector = director(off);
        Cookie sup = staff("sa-na-yordam", "SUPPORT");

        // ruxsat yoʻq — tugma ishlamaydi
        mvc.perform(get(platformPath(a)).cookie(sup)).andExpect(status().isOk()).andExpect(jsonPath("$.grant").doesNotExist())
                .andExpect(jsonPath("$.featureOn").value(true));
        startSession(sup, a, "Qoldiq tekshiruvi").andExpect(status().isConflict());
        // ERP foydalanuvchisi platforma API sini ocha olmaydi; anonim ham
        mvc.perform(get(platformPath(a)).cookie(director)).andExpect(status().is4xxClientError());
        startSession(director, a, "x").andExpect(status().is4xxClientError());
        // ruxsatni faqat Direktor / Bosh administrator beradi
        mvc.perform(get("/api/support/access").cookie(manager)).andExpect(status().isForbidden());
        mvc.perform(post("/api/support/access").with(csrf()).cookie(manager)).andExpect(status().isForbidden());
        // «Yangi imkoniyatlar» oʻchiq — 403, platformada ham tugma yoʻq
        mvc.perform(post("/api/support/access").with(csrf()).cookie(offDirector)).andExpect(status().isForbidden());
        mvc.perform(get(platformPath(off)).cookie(sup)).andExpect(status().isOk()).andExpect(jsonPath("$.featureOn").value(false));
        startSession(sup, off, "x").andExpect(status().isConflict());

        mvc.perform(post("/api/support/access").with(csrf()).cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$.grantedByName").value("Rustam Xolmatov"));
        // bir vaqtda bitta
        mvc.perform(post("/api/support/access").with(csrf()).cookie(director)).andExpect(status().isConflict());
        Long minutes = jdbc.sql("""
                SELECT EXTRACT(EPOCH FROM expires_at - granted_at)::bigint / 60 FROM platform.support_access_grant WHERE company_id = :c""")
                .param("c", a.companyId()).query(Long.class).single();
        assertThat(minutes).isEqualTo(60L);
        mvc.perform(get(platformPath(a)).cookie(sup)).andExpect(status().isOk()).andExpect(jsonPath("$.grant.grantedByName").value("Rustam Xolmatov"));
        mvc.perform(get("/api/support/access").cookie(director)).andExpect(status().isOk()).andExpect(jsonPath("$.active.id").exists());
        assertThat(companyAudit(a, "supportAccess.grant")).isEqualTo(1);

        // boshqa kompaniya murojaati bilan — 404
        startSession(sup, a, "Sabab", 999_999_999L).andExpect(status().isNotFound());
        // bekor qilish
        mvc.perform(post("/api/support/access/revoke").with(csrf()).cookie(director)).andExpect(status().isNoContent());
        mvc.perform(post("/api/support/access/revoke").with(csrf()).cookie(director)).andExpect(status().isNotFound());
        startSession(sup, a, "Sabab").andExpect(status().isConflict());
    }

    @Test
    void readOnlySessionAuditAndLogout() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        Cookie sup = staff("sa-na-yordam", "SUPPORT");
        grant(director);

        String token = token(sup, a, "Hisobot notoʻgʻri");
        Cookie imp = redeem(token);
        // token bir martalik
        mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"notoʻgʻri\"}")).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/auth/support-session").cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.companyName").value("Nomidan " + a.companyId()));
        mvc.perform(get("/api/auth/support-session").cookie(director)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        // koʻrish — mumkin
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        mvc.perform(get("/api/support/tickets").cookie(imp)).andExpect(status().isOk());
        mvc.perform(get("/api/support/tickets").cookie(imp)).andExpect(status().isOk());
        // yozish — har qanday yozuvchi soʻrov 403 (ruxsatni oʻzi bekor qila olmaydi, kompaniya almashtira olmaydi, qayta kira olmaydi)
        mvc.perform(post("/api/support/tickets").with(csrf()).cookie(imp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"Mavzu\",\"body\":\"Matn\"}")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("supportAccess.readOnly"));
        mvc.perform(post("/api/support/access/revoke").with(csrf()).cookie(imp)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/company").with(csrf()).cookie(imp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"companyId\":1}")).andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/auth/password").with(csrf()).cookie(imp))
                .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/support/tickets/1").with(csrf()).cookie(imp))
                .andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.support_ticket WHERE company_id = :c")
                .param("c", a.companyId()).query(Long.class).single()).isZero();
        // platforma API si bu seansda yopiq
        mvc.perform(get(platformPath(a)).cookie(imp)).andExpect(status().is4xxClientError());

        long sessionId = sessionId(a);
        assertThat(jdbc.sql("SELECT denied_count FROM platform.support_session WHERE id = :i").param("i", sessionId).query(Integer.class)
                .single()).isGreaterThanOrEqualTo(4);
        assertThat(companyAudit(a, "supportAccess.start")).isEqualTo(1);
        assertThat(companyAudit(a, "supportAccess.denied")).isGreaterThanOrEqualTo(4);
        // har API guruhi bir marta
        assertThat(TenantContext.callAs(a, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'supportAccess.view' AND new_value ->> 'group' = 'support/tickets'""")
                .query(Long.class).single())).isEqualTo(1L);
        assertThat(platformAudit(a, "supportAccess.issue")).isEqualTo(1);
        assertThat(platformAudit(a, "supportAccess.start")).isEqualTo(1);
        assertThat(platformAudit(a, "supportAccess.view")).isGreaterThanOrEqualTo(1);

        // Direktor tarixni koʻradi
        mvc.perform(get("/api/support/access").cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions[0].reason").value("Hisobot notoʻgʻri"))
                .andExpect(jsonPath("$.sessions[0].endedAt").doesNotExist());

        // chiqish — seans «LOGOUT» bilan yopiladi
        mvc.perform(post("/api/auth/logout").with(csrf()).cookie(imp)).andExpect(status().isNoContent());
        assertThat(endReason(sessionId)).isEqualTo("LOGOUT");
        assertThat(companyAudit(a, "supportAccess.end")).isEqualTo(1);
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
    }

    @Test
    void revokeAndExpiryEndSession() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        Cookie sup = staff("sa-na-sotuv", "SALES");
        grant(director);

        Cookie imp = redeem(token(sup, a, "Birinchi"));
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        mvc.perform(post("/api/support/access/revoke").with(csrf()).cookie(director)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT end_reason FROM platform.support_session WHERE company_id = :c AND started_at IS NOT NULL")
                .param("c", a.companyId()).query(String.class).single()).isEqualTo("REVOKED");

        // muddat tugadi (ruxsat 2 soat oldin berilgan)
        grant(director);
        Cookie imp2 = redeem(token(sup, a, "Ikkinchi"));
        mvc.perform(get("/api/support/tickets").cookie(imp2)).andExpect(status().isOk());
        long s2 = sessionId(a);
        jdbc.sql("""
                UPDATE platform.support_access_grant SET granted_at = granted_at - interval '2 hours', expires_at = expires_at - interval '2 hours'
                WHERE company_id = :c AND revoked_at IS NULL""").param("c", a.companyId()).update();
        mvc.perform(get("/api/support/tickets").cookie(imp2)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("supportAccess.ended"));
        assertThat(endReason(s2)).isEqualTo("EXPIRED");
        mvc.perform(get("/api/auth/me").cookie(imp2)).andExpect(status().isUnauthorized());
        // muddati oʻtgan ruxsat bilan yangi token ham yoʻq
        startSession(sup, a, "Uchinchi").andExpect(status().isConflict());
    }

    @Test
    void companyWallAndStaffBlock() throws Exception {
        Tenant a = company(true);
        Tenant b = company(true);
        Cookie da = director(a);
        director(b);
        Cookie sup = staff("sa-na-buxgalter", "ACCOUNTANT");
        grant(da);
        // A ning ruxsati B uchun ishlamaydi
        startSession(sup, b, "B ni koʻrish").andExpect(status().isConflict());

        Cookie imp = redeem(token(sup, a, "A ni koʻrish"));
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        long id = sessionId(a);
        // sessiya kompaniyasi seans kompaniyasiga mos kelmasa — seans yopiladi
        assertThat(access.check(id, b.companyId(), null)).isEmpty();
        assertThat(endReason(id)).isEqualTo("COMPANY");
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());

        // platforma xodimi bloklansa — seans yopiladi
        Cookie imp2 = redeem(token(sup, a, "Yana"));
        long id2 = sessionId(a);
        jdbc.sql("UPDATE platform.platform_admin SET status = 'BLOCKED', blocked_at = now() WHERE account_id = :a").param("a", account("sa-na-buxgalter")).update();
        try {
            mvc.perform(get("/api/auth/me").cookie(imp2)).andExpect(status().isUnauthorized());
            assertThat(endReason(id2)).isEqualTo("STAFF");
        } finally {
            jdbc.sql("UPDATE platform.platform_admin SET status = 'ACTIVE', blocked_at = NULL WHERE account_id = :a").param("a", account("sa-na-buxgalter")).update();
            SESSIONS.remove("sa-na-buxgalter");
        }
    }

    @Test
    void sameBrowserDropsPlatformSession() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie sup = staff("sa-na-yordam2", "SUPPORT");
        String token = token(sup, a, "Shu brauzerda");
        MvcResult r = mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).cookie(sup).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}")).andExpect(status().isOk()).andReturn();
        SESSIONS.remove("sa-na-yordam2");
        Cookie imp = cookie(r);
        assertThat(imp.getValue()).isNotEqualTo(sup.getValue());
        // eski platforma sessiyasi bekor; yangi seansda platforma kirishi yoʻq
        mvc.perform(get(platformPath(a)).cookie(sup)).andExpect(status().is4xxClientError());
        mvc.perform(get(platformPath(a)).cookie(imp)).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.platform_admin_session WHERE account_id = :a AND ended_at IS NULL""")
                .param("a", account("sa-na-yordam2")).query(Long.class).single()).isZero();
    }

    @Test
    void featureOffEndsSessionsButDirectorCanRevoke() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        Cookie sup = staff("sa-na-kalit", "SUPPORT");
        Cookie sup2 = staff("sa-na-kalit2", "SUPPORT");
        grant(director);
        Cookie imp = redeem(token(sup, a, "Ochiq seans"));
        long open = sessionId(a);
        String unused = token(sup2, a, "Ishlatilmagan token");
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());

        TenantContext.runAs(a, () -> jdbc.sql("UPDATE company_feature SET enabled = false WHERE key = 'new_features'").update());
        // ochiq seans keyingi soʻrovda yopiladi
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
        assertThat(endReason(open)).isEqualTo("FEATURE_OFF");
        // berilgan token almashtirilmaydi
        mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + unused + "\"}")).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("""
                SELECT end_reason FROM platform.support_session WHERE company_id = :c AND account_id = :a ORDER BY id DESC LIMIT 1""")
                .param("c", a.companyId()).param("a", account("sa-na-kalit2")).query(String.class).single()).isEqualTo("FEATURE_OFF");
        // Direktor kalit oʻchiq boʻlsa ham tarixni koʻradi va ruxsatni bekor qiladi; yangi ruxsat — yoʻq
        mvc.perform(get("/api/support/access").cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").exists())
                .andExpect(jsonPath("$.sessions[0].endReason").value("FEATURE_OFF"));
        mvc.perform(post("/api/support/access/revoke").with(csrf()).cookie(director)).andExpect(status().isNoContent());
        mvc.perform(post("/api/support/access").with(csrf()).cookie(director)).andExpect(status().isForbidden());
        // boshqa rol — kalitdan qatʼi nazar 403
        mvc.perform(get("/api/support/access").cookie(employee(a, "ACCOUNTANT"))).andExpect(status().isForbidden());
    }

    @Test
    void streamRejectedAndAuditCarriesSession() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie sup = staff("sa-na-oqim", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Oqim"));
        long id = sessionId(a);
        mvc.perform(get("/api/notifications/stream").cookie(imp)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("supportAccess.readOnly"));
        // seans ochiq qoladi, oqim soʻrovi hisobga olinmaydi
        mvc.perform(get("/api/support/tickets").cookie(imp)).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT request_count FROM platform.support_session WHERE id = :i").param("i", id).query(Integer.class).single())
                .isEqualTo(1);
        assertThat(openReason(id)).isEqualTo("-");
        // seans ichidagi audit yozuvlarida seans id si
        assertThat(TenantContext.callAs(a, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'supportAccess.view' AND (new_value ->> 'supportSession')::bigint = :i""")
                .param("i", id).query(Long.class).single())).isEqualTo(1L);
    }

    @Test
    void encodedStreamPathPersonalDataAndExportsAudited() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        grant(director);
        long granter = TenantContext.callAs(a, () -> jdbc.sql("SELECT max(id) FROM employee WHERE full_name = 'Rustam Xolmatov'")
                .query(Long.class).single());
        TenantContext.runAs(a, () -> jdbc.sql("""
                INSERT INTO notification (employee_id, kind, title, dedup_key) VALUES (:e, 'SYSTEM', 'Shaxsiy xabar', 'sa5-2-test')""")
                .param("e", granter).update());
        Cookie sup = staff("sa-na-kodlangan", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Kodlangan yoʻl"));
        long id = sessionId(a);
        // foiz bilan kodlangan va oxirida «/» li oqim yoʻllari ham — 403, hisobga olinmaydi («;» va «//» ni firewall oʻzi rad etadi)
        for (String path : List.of("/api/notifications/str%65am", "/api/notifications/%73tream", "/api/notifications/stream/")) {
            mvc.perform(get(java.net.URI.create(path)).cookie(imp)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("supportAccess.readOnly"));
        }
        assertThat(jdbc.sql("SELECT request_count FROM platform.support_session WHERE id = :i").param("i", id).query(Integer.class).single())
                .isZero();
        // ruxsat beruvchining shaxsiy maʼlumotlari — berilmaydi
        mvc.perform(get("/api/notifications").cookie(director)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isNotEmpty());
        mvc.perform(get("/api/notifications").cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.unread").value(0));
        mvc.perform(get("/api/shell").cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$.notifications.items.length()").value(0));
        mvc.perform(get("/api/profile/sessions").cookie(director)).andExpect(status().isOk());
        mvc.perform(get("/api/profile/sessions").cookie(imp)).andExpect(status().isForbidden());
        // eksport — har safar auditda (yoʻli bilan), guruh allaqachon koʻrilgan boʻlsa ham
        mvc.perform(get("/api/audit").cookie(imp));
        mvc.perform(get("/api/audit/export").cookie(imp));
        mvc.perform(get("/api/audit/export").cookie(imp));
        assertThat(platformAudit(a, "supportAccess.export")).isEqualTo(2);
        assertThat(TenantContext.callAs(a, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'supportAccess.export' AND new_value ->> 'path' = '/api/audit/export'""")
                .query(Long.class).single())).isEqualTo(2L);
        assertThat(openReason(id)).isEqualTo("-");
    }

    @Test
    void privateMessagesClosedDocumentCommentsOpen() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        grant(director);
        Cookie sup = staff("sa-na-xabar", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Xabarlar"));
        long id = sessionId(a);
        mvc.perform(get("/api/messages/threads").cookie(director)).andExpect(status().isOk());
        for (String path : List.of("/api/messages/threads", "/api/messages/threads/1", "/api/messages/search?q=parol", "/api/messages/unread",
                "/api/messages/1/reads", "/api/messages/files/1", "/api/messages/tasks", "/api/m%65ssages/threads")) {
            mvc.perform(get(java.net.URI.create(path)).cookie(imp)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("supportAccess.privateMessages"));
        }
        // hujjat izohlari — kompaniya maʼlumoti, koʻrinadi
        mvc.perform(get("/api/messages/docs/ORDER/1/count").cookie(imp))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isNotEqualTo(403));
        mvc.perform(get("/api/messages/doc-cards").cookie(imp))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isNotEqualTo(403));
        assertThat(platformAudit(a, "supportAccess.denied")).isGreaterThanOrEqualTo(8);
        assertThat(openReason(id)).isEqualTo("-");
    }

    @Test
    void granterPersonalDataAndLoginDevicesHidden() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        grant(director);
        long granter = jdbc.sql("SELECT granted_by FROM platform.support_access_grant WHERE company_id = :c").param("c", a.companyId())
                .query(Long.class).single();
        String login = TenantContext.callAs(a, () -> {
            jdbc.sql("""
                    UPDATE employee SET phone = '+998901112233', email = 'direktor@sinov.uz', birth_date = DATE '1980-05-04', pin_set_at = now()
                    WHERE id = :e""").param("e", granter).update();
            jdbc.sql("INSERT INTO employee_telegram (employee_id, chat_id, username) VALUES (:e, :c, 'direktor_tg')")
                    .param("e", granter).param("c", 7_000_000_000L + granter).update();
            return jdbc.sql("SELECT login FROM employee WHERE id = :e").param("e", granter).query(String.class).single();
        });
        // qurilma bilan kirish — kirishlar jurnali va auditda «device»
        mvc.perform(post("/api/auth/login").with(csrf()).header("User-Agent", "SinovTelefon/2.0").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isOk());
        // oddiy seansda — koʻrinadi
        mvc.perform(get("/api/profile").cookie(director)).andExpect(status().isOk()).andExpect(jsonPath("$.phone").value("+998901112233"))
                .andExpect(jsonPath("$.lastLoginAt").exists());
        mvc.perform(get("/api/me/telegram").cookie(director)).andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.username").value("direktor_tg"));
        mvc.perform(get("/api/employees/" + granter + "/journal").cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$.logins[0].device").value("SinovTelefon/2.0"))
                .andExpect(jsonPath("$.logins[0].ip").exists());
        mvc.perform(get("/api/audit?q=SinovTelefon").cookie(director)).andExpect(status().isOk())
                .andExpect(r -> assertThat((Integer) JsonPath.read(r.getResponse().getContentAsString(), "$.total")).isPositive());

        Cookie sup = staff("sa-na-shaxsiy", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Shaxsiy"));
        mvc.perform(get("/api/profile").cookie(imp)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(granter))
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.birthDate").doesNotExist())
                .andExpect(jsonPath("$.lastLoginAt").doesNotExist())
                .andExpect(jsonPath("$.pinSetAt").doesNotExist());
        mvc.perform(get("/api/me/telegram").cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$.linked").value(false))
                .andExpect(jsonPath("$.username").doesNotExist());
        mvc.perform(get("/api/employees/" + granter + "/journal").cookie(imp)).andExpect(status().isOk())
                .andExpect(jsonPath("$.logins[0].result").value("OK"))
                .andExpect(jsonPath("$.logins[0].device").doesNotExist())
                .andExpect(jsonPath("$.logins[0].ip").doesNotExist())
                .andExpect(jsonPath("$.pinSetAt").doesNotExist());
        for (String path : List.of("/api/audit?category=LOGIN", "/api/audit/export?category=LOGIN")) {
            MvcResult r = mvc.perform(get(path).cookie(imp)).andExpect(status().isOk()).andReturn();
            String body = r.getResponse().getContentAsString();
            assertThat(body).contains("auth.login").doesNotContain("SinovTelefon").doesNotContain("127.0.0.1");
        }
        mvc.perform(get("/api/audit?q=SinovTelefon").cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void everyFileDownloadAudited() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie sup = staff("sa-na-fayl", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Fayl"));
        // yoʻl oxiri «export» emas — javob sarlavhasi boʻyicha aniqlanadi; har yuklab olish alohida yoziladi
        mvc.perform(get("/api/products/import-template").cookie(imp)).andExpect(status().isOk());
        mvc.perform(get("/api/products/import-template").cookie(imp)).andExpect(status().isOk());
        assertThat(platformAudit(a, "supportAccess.export")).isEqualTo(2);
        assertThat(TenantContext.callAs(a, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'supportAccess.export' AND new_value ->> 'path' = '/api/products/import-template'""")
                .query(Long.class).single())).isEqualTo(2L);
        // oddiy JSON roʻyxat — eksport emas
        mvc.perform(get("/api/products").cookie(imp)).andExpect(status().isOk());
        assertThat(platformAudit(a, "supportAccess.export")).isEqualTo(2);
    }

    @Test
    void redeemInSupportSessionReplacesIt() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie sup = staff("sa-na-almash", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Birinchi"));
        long first = sessionId(a);
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        String token = token(sup, a, "Ikkinchi");
        MvcResult r = mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).cookie(imp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true)).andReturn();
        Cookie imp2 = cookie(r);
        assertThat(endReason(first)).isEqualTo("REPLACED");
        assertThat(sessionId(a)).isNotEqualTo(first);
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(imp2)).andExpect(status().isOk());
    }

    @Test
    void granterRoleOrStatusChangeEndsSession() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        long granter = jdbc.sql("SELECT granted_by FROM platform.support_access_grant WHERE company_id = :c").param("c", a.companyId())
                .query(Long.class).single();
        Cookie sup = staff("sa-na-beruvchi", "SUPPORT");
        Cookie imp = redeem(token(sup, a, "Rol"));
        long id = sessionId(a);
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        TenantContext.runAs(a, () -> jdbc.sql("UPDATE employee SET role_id = (SELECT id FROM role WHERE code = 'ACCOUNTANT') WHERE id = :e")
                .param("e", granter).update());
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
        assertThat(endReason(id)).isEqualTo("GRANTER");
        // token: ruxsat bergan xodim Direktor emas — almashtirilmaydi
        String t = token(sup, a, "Yana");
        mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + t + "\"}")).andExpect(status().isUnauthorized());
        // bloklangan Direktor ham
        TenantContext.runAs(a, () -> jdbc.sql("""
                UPDATE employee SET role_id = (SELECT id FROM role WHERE code = 'DIRECTOR'), status = 'BLOCKED' WHERE id = :e""")
                .param("e", granter).update());
        String t2 = token(sup, a, "Bloklangan");
        mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + t2 + "\"}")).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT end_reason FROM platform.support_session WHERE company_id = :c ORDER BY id DESC LIMIT 1")
                .param("c", a.companyId()).query(String.class).single()).isEqualTo("GRANTER");
    }

    @Test
    void idleSessionShownEndedInHistory() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        grant(director);
        Cookie sup = staff("sa-na-faolsiz", "SUPPORT");
        redeem(token(sup, a, "Faolsiz"));
        long id = sessionId(a);
        jdbc.sql("""
                UPDATE platform.support_session SET started_at = now() - interval '40 minutes', last_seen_at = now() - interval '31 minutes'
                WHERE id = :i""").param("i", id).update();
        mvc.perform(get("/api/support/access").cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions[0].id").value(id))
                .andExpect(jsonPath("$.sessions[0].endReason").value("IDLE"))
                .andExpect(jsonPath("$.sessions[0].endedAt").exists());
        assertThat(openReason(id)).isEqualTo("-");
    }

    @Test
    void fakePathsDoNotHideNewGroupsFromAudit() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie imp = redeem(token(staff("sa-na-soxta", "SUPPORT"), a, "Soxta yoʻllar"));
        // mavjud boʻlmagan yoʻllar guruh hosil qilmaydi — koʻrilgan guruhlar toʻplamini toʻldira olmaydi
        for (int i = 0; i < 201; i++) {
            mvc.perform(get("/api/soxta" + i + "/yol").cookie(imp)).andExpect(status().is4xxClientError());
        }
        mvc.perform(get("/api/products").cookie(imp)).andExpect(status().isOk());
        mvc.perform(get("/api/products").cookie(imp)).andExpect(status().isOk());
        assertThat(TenantContext.callAs(a, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'supportAccess.view' AND new_value ->> 'group' = 'products'""")
                .query(Long.class).single())).isEqualTo(1L);
        assertThat(TenantContext.callAs(a, () -> jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE action = 'supportAccess.view' AND new_value ->> 'group' LIKE 'soxta%'""")
                .query(Long.class).single())).isZero();
    }

    @Test
    void downloadNotSentWithoutAuditViewAuditFailureHarmless() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie imp = redeem(token(staff("sa-na-auditxato", "SUPPORT"), a, "Audit xatosi"));
        long id = sessionId(a);
        // kompaniya auditi yozilmaydigan holat
        TenantContext.runAs(a, () -> jdbc.sql("""
                CREATE FUNCTION sinov_audit_xato() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.action IN ('supportAccess.export', 'supportAccess.view') THEN
                        RAISE EXCEPTION 'sinov: audit yozilmadi';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER sinov_audit_xato BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION sinov_audit_xato()""").update());
        // fayl (sarlavha boʻyicha aniqlanadi) — 5xx, tana va fayl sarlavhalari yoʻq
        for (String path : List.of("/api/products/import-template", "/api/audit/export")) {
            MvcResult r = mvc.perform(get(path).cookie(imp)).andExpect(status().is5xxServerError()).andReturn();
            assertThat(r.getResponse().getHeader("Content-Disposition")).as(path).isNull();
            assertThat(String.valueOf(r.getResponse().getContentType())).as(path).doesNotContain("spreadsheet");
            assertThat(r.getResponse().getContentAsString()).as(path).doesNotStartWith("PK");
        }
        // oddiy koʻrish — audit xatosi javobni buzmaydi
        mvc.perform(get("/api/support/tickets").cookie(imp)).andExpect(status().isOk());
        mvc.perform(get("/api/products").cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$").exists());
        assertThat(openReason(id)).isEqualTo("-");
    }

    @Test
    void granterContactsHiddenInEmployeesAuditAndShell() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        grant(director);
        long granter = jdbc.sql("SELECT granted_by FROM platform.support_access_grant WHERE company_id = :c").param("c", a.companyId())
                .query(Long.class).single();
        String login = TenantContext.callAs(a, () -> {
            jdbc.sql("UPDATE employee SET phone = '+998901112233', last_login_at = now() WHERE id = :e").param("e", granter).update();
            return jdbc.sql("SELECT login FROM employee WHERE id = :e").param("e", granter).query(String.class).single();
        });
        // oʻz maʼlumotini oʻzgartirish — auditda (employee yozuvi) eski/yangi telefon, email, tugʻilgan sana
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/profile").with(csrf()).cookie(director)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"login":"%s","lastName":"Xolmatov","firstName":"Rustam","phone":"+998901112233","email":"direktor@sinov.uz",
                         "birthDate":"1980-05-04"}""".formatted(login))).andExpect(status().isOk());
        mvc.perform(get("/api/employees").cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + granter + ")].email").value(org.hamcrest.Matchers.hasItem("direktor@sinov.uz")));
        mvc.perform(get("/api/audit?q=901112233").cookie(director)).andExpect(status().isOk())
                .andExpect(r -> assertThat((Integer) JsonPath.read(r.getResponse().getContentAsString(), "$.total")).isPositive());

        Cookie imp = redeem(token(staff("sa-na-kontakt", "SUPPORT"), a, "Kontaktlar"));
        MvcResult list = mvc.perform(get("/api/employees").cookie(imp)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + granter + ")]").isNotEmpty()).andReturn();
        String body = list.getResponse().getContentAsString();
        assertThat(body).doesNotContain("901112233").doesNotContain("direktor@sinov.uz").doesNotContain("1980-05-04");
        List<Object> lastLogin = JsonPath.read(body, "$[?(@.id == " + granter + ")].lastLoginAt");
        assertThat(lastLogin).allMatch(java.util.Objects::isNull);
        for (String path : List.of("/api/audit?q=901112233", "/api/audit?q=direktor@sinov", "/api/audit?q=1980-05-04")) {
            mvc.perform(get(path).cookie(imp)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        }
        for (String path : List.of("/api/audit", "/api/audit/export")) {
            String audit = mvc.perform(get(path).cookie(imp)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(audit).as(path).contains("profile.update").doesNotContain("901112233").doesNotContain("direktor@sinov.uz")
                    .doesNotContain("1980-05-04");
        }
        // qobiq: shaxsiy xabarlar va vazifalar soni — 0, bildirishnomalar boʻsh
        mvc.perform(get("/api/shell").cookie(imp)).andExpect(status().isOk())
                .andExpect(jsonPath("$.notifications.items.length()").value(0))
                .andExpect(r -> {
                    Map<String, Object> shell = JsonPath.read(r.getResponse().getContentAsString(), "$");
                    if (shell.get("unread") instanceof Map<?, ?> unread) {
                        assertThat(((Number) unread.get("messages")).longValue()).isZero();
                        assertThat(((Number) unread.get("openTasks")).longValue()).isZero();
                    }
                });
    }

    @Test
    void granterSeesSupportSessionAndEndsItWithOthers() throws Exception {
        Tenant a = company(true);
        Cookie director = director(a);
        grant(director);
        Cookie imp = redeem(token(staff("sa-na-sessiyalar", "SUPPORT"), a, "Sessiyalar"));
        long id = sessionId(a);
        mvc.perform(get("/api/profile/sessions").cookie(director)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.support == true)]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.current == true)].support").value(org.hamcrest.Matchers.contains(false)));
        mvc.perform(post("/api/profile/sessions/end-others").with(csrf()).cookie(director)).andExpect(status().isOk());
        assertThat(endReason(id)).isEqualTo("REVOKED");
        assertThat(companyAudit(a, "supportAccess.end")).isEqualTo(1);
        assertThat(platformAudit(a, "supportAccess.end")).isEqualTo(1);
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(director)).andExpect(status().isOk());
    }

    /** Yordam seansini yopish auditi yiqilsa ham chiqish 2xx va sessiya bekor (seans qatori yopiladi). */
    @Test
    void logoutWorksWhenSupportEndAuditFails() throws Exception {
        Tenant a = company(true);
        grant(director(a));
        Cookie imp = redeem(token(staff("sa-na-chiqishxato", "SUPPORT"), a, "Chiqish xatosi"));
        long id = sessionId(a);
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isOk());
        TenantContext.runAs(a, () -> jdbc.sql("""
                CREATE FUNCTION sinov_end_xato() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.action = 'supportAccess.end' THEN
                        RAISE EXCEPTION 'sinov: audit yozilmadi';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER sinov_end_xato BEFORE INSERT ON audit_log FOR EACH ROW EXECUTE FUNCTION sinov_end_xato()""").update());
        mvc.perform(post("/api/auth/logout").with(csrf()).cookie(imp)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(imp)).andExpect(status().isUnauthorized());
        assertThat(endReason(id)).isEqualTo("LOGOUT");
        assertThat(companyAudit(a, "supportAccess.end")).isZero();
    }

    // ===== yordamchilar =====

    private static String platformPath(Tenant t) {
        return "/api/platform/companies/" + t.companyId() + "/support-access";
    }

    private org.springframework.test.web.servlet.ResultActions startSession(Cookie c, Tenant t, String reason) throws Exception {
        return startSession(c, t, reason, null);
    }

    private org.springframework.test.web.servlet.ResultActions startSession(Cookie c, Tenant t, String reason, Long ticket) throws Exception {
        return mvc.perform(post(platformPath(t) + "/session").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"" + (ticket == null ? "" : ",\"ticketId\":" + ticket) + "}"));
    }

    private String token(Cookie c, Tenant t, String reason) throws Exception {
        MvcResult r = startSession(c, t, reason).andExpect(status().isOk()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.token");
    }

    private Cookie redeem(String token) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/support-session").with(csrf()).with(ownIp).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true)).andReturn();
        return cookie(r);
    }

    private void grant(Cookie director) throws Exception {
        mvc.perform(post("/api/support/access").with(csrf()).cookie(director)).andExpect(status().isOk());
    }

    private long sessionId(Tenant t) {
        return jdbc.sql("SELECT max(id) FROM platform.support_session WHERE company_id = :c AND started_at IS NOT NULL")
                .param("c", t.companyId()).query(Long.class).single();
    }

    private String endReason(long id) {
        return jdbc.sql("SELECT end_reason FROM platform.support_session WHERE id = :i").param("i", id).query(String.class).single();
    }

    /** Ochiq seans — «-». */
    private String openReason(long id) {
        return jdbc.sql("SELECT COALESCE(end_reason, '-') FROM platform.support_session WHERE id = :i").param("i", id).query(String.class)
                .single();
    }

    private long companyAudit(Tenant t, String action) {
        return TenantContext.callAs(t, () -> jdbc.sql("SELECT count(*) FROM audit_log WHERE action = :a").param("a", action)
                .query(Long.class).single());
    }

    private long platformAudit(Tenant t, String action) {
        return jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = :a AND company_id = :c").param("a", action)
                .param("c", t.companyId()).query(Long.class).single();
    }

    private long account(String login) {
        return jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
    }

    private Tenant company(boolean features) {
        long id = 9_500_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, 'ACTIVE')")
                .param("i", id).param("n", "Nomidan " + id).param("s", t.schema()).update();
        jdbc.sql("CREATE SCHEMA " + t.schema()).update();
        tenants.invalidate();
        TenantMigrations.migrateCompany(flyway.getConfiguration(), t);
        TenantContext.runAs(t, () -> {
            jdbc.sql("INSERT INTO company (name) VALUES ('Murojaat')").update();
            if (features) {
                jdbc.sql("INSERT INTO company_feature (key, enabled) VALUES ('new_features', true) ON CONFLICT (key) DO UPDATE SET enabled = true")
                        .update();
            }
        });
        created.add(t);
        return t;
    }

    private Cookie director(Tenant t) throws Exception {
        String login = "sp-d" + UUID.randomUUID().toString().substring(0, 8);
        TenantContext.runAs(t, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Rustam Xolmatov', id, :h, false FROM role WHERE code = 'DIRECTOR'""")
                .param("l", login).param("h", encoder.encode(PASSWORD)).update());
        return erpLogin(login);
    }

    /** Berilgan roldagi xodim (filialsiz). */
    private Cookie employee(Tenant t, String role) throws Exception {
        String login = "sp-e" + UUID.randomUUID().toString().substring(0, 8);
        TenantContext.runAs(t, () -> jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, 'Dilnoza Karimova', id, :h, false FROM role WHERE code = :r""")
                .param("l", login).param("h", encoder.encode(PASSWORD)).param("r", role).update());
        return erpLogin(login);
    }

    /** Belgilangan id li direktor — kompaniyalar orasida bir xil xodim id ni sinash uchun. */
    private Cookie director(Tenant t, long employeeId) throws Exception {
        String login = "sp-i" + UUID.randomUUID().toString().substring(0, 8);
        TenantContext.runAs(t, () -> jdbc.sql("""
                INSERT INTO employee (id, login, full_name, role_id, password_hash, must_change_password) OVERRIDING SYSTEM VALUE
                SELECT :i, :l, 'Rustam Xolmatov', id, :h, false FROM role WHERE code = 'DIRECTOR'""")
                .param("i", employeeId).param("l", login).param("h", encoder.encode(PASSWORD)).update());
        return erpLogin(login);
    }

    private Cookie erpLogin(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(r);
    }

    /** Platforma xodimi (1-kompaniya ERP hisobi → platform.account), rol (Egasi — sozlamadan), 2FA ulash. */
    private Cookie staff(String login, String role) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
        if (role != null) {
            jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                    .param("a", account(login)).param("r", role).update();
        }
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
