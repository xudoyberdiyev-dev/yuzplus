package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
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

/**
 * SA1-2: platforma xodimlari — faqat Egasi boshqaradi; taklif (48 soat, bir martalik, bazada xesh), rol (sabab, oʻziniki — yoʻq),
 * bloklash (seanslar darhol tugaydi, qayta kira olmaydi), 2FA qayta oʻrnatish (keyingi kirish — SETUP), seanslar, audit;
 * ikki Egasi bir vaqtda bir-birining rolini olib tashlasa — kamida bitta faol Egasi qoladi.
 */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-st-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformStaffIT {

    private static final String PASSWORD = "Egasi-parol-2026";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Test
    void ownerManagesStaff() throws Exception {
        employee("sa-st-egasi");
        employee("sa-st-ikki");
        Session owner = enroll("sa-st-egasi");
        long ownerId = accountId("sa-st-egasi");
        long twoId = accountId("sa-st-ikki");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT') ON CONFLICT DO NOTHING").param("a", twoId).update();
        Session two = enroll("sa-st-ikki");

        // Qoʻllab-quvvatlash — xodimlarni koʻra olmaydi; «me» — rol va ruxsatlar
        mvc.perform(get("/api/platform/staff").cookie(two.cookie)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/me").cookie(two.cookie))
                .andExpect(jsonPath("$.role").value("SUPPORT"))
                .andExpect(jsonPath("$.permissions").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("staff.manage"))));
        mvc.perform(get("/api/platform/me").cookie(owner.cookie))
                .andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.permissions").value(org.hamcrest.Matchers.hasItem("staff.manage")));
        mvc.perform(get("/api/platform/staff").cookie(owner.cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staff[?(@.accountId == " + ownerId + ")].me").value(org.hamcrest.Matchers.contains(true)))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].role").value(org.hamcrest.Matchers.contains("SUPPORT")))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].totpEnabled").value(org.hamcrest.Matchers.contains(true)))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].activeSessions").value(org.hamcrest.Matchers.contains(1)));

        // taklif — havola bir marta koʻrsatiladi, bazada faqat xesh, 48 soat
        mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"a@b\",\"fullName\":\"X\",\"role\":\"SALES\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"notogri\",\"fullName\":\"X\",\"role\":\"SALES\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(two.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(invite("rad@100plus.uz"))).andExpect(status().isForbidden());
        MvcResult inv = mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content(invite("Yangi.Xodim@100plus.uz")))
                .andExpect(status().isOk())
                .andReturn();
        String path = JsonPath.read(inv.getResponse().getContentAsString(), "$.path");
        long inviteId = ((Number) JsonPath.read(inv.getResponse().getContentAsString(), "$.id")).longValue();
        assertThat(path).startsWith("/admin/invite/");
        String token = path.substring("/admin/invite/".length());
        assertThat(token).hasSizeGreaterThanOrEqualTo(40);
        String stored = jdbc.sql("SELECT token_hash FROM platform.platform_invite WHERE id = :i").param("i", inviteId).query(String.class).single();
        assertThat(stored).hasSize(64).isEqualTo(PlatformAdmins.hex(PlatformAdmins.sha256(token))).doesNotContain(token);
        Instant expires = jdbc.sql("SELECT expires_at FROM platform.platform_invite WHERE id = :i").param("i", inviteId)
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(Duration.between(Instant.now(), expires)).isBetween(Duration.ofHours(47), Duration.ofHours(49));
        assertThat(jdbc.sql("SELECT email FROM platform.platform_invite WHERE id = :i").param("i", inviteId).query(String.class).single())
                .isEqualTo("yangi.xodim@100plus.uz");
        mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(invite("yangi.xodim@100plus.uz"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("platform.staff.inviteExists"));
        mvc.perform(get("/api/platform/staff").cookie(owner.cookie))
                .andExpect(jsonPath("$.invites[?(@.id == " + inviteId + ")].role").value(org.hamcrest.Matchers.contains("SALES")))
                .andExpect(jsonPath("$.invites[?(@.id == " + inviteId + ")].expired").value(org.hamcrest.Matchers.contains(false)));
        // eskirgan taklif — yangi taklif uni bekor qiladi
        jdbc.sql("UPDATE platform.platform_invite SET created_at = now() - interval '3 days', expires_at = now() - interval '1 day' WHERE id = :i")
                .param("i", inviteId).update();
        MvcResult inv2 = mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content(invite("yangi.xodim@100plus.uz")))
                .andExpect(status().isOk()).andReturn();
        long invite2 = ((Number) JsonPath.read(inv2.getResponse().getContentAsString(), "$.id")).longValue();
        assertThat(jdbc.sql("SELECT revoked_at IS NOT NULL FROM platform.platform_invite WHERE id = :i").param("i", inviteId)
                .query(Boolean.class).single()).isTrue();
        // qayta yuborish — eski havola yaroqsiz, yangi havola boshqa
        MvcResult resent = mvc.perform(post("/api/platform/staff/invites/" + invite2 + "/resend").with(csrf()).cookie(owner.cookie))
                .andExpect(status().isOk()).andReturn();
        long invite3 = ((Number) JsonPath.read(resent.getResponse().getContentAsString(), "$.id")).longValue();
        assertThat((String) JsonPath.read(resent.getResponse().getContentAsString(), "$.path"))
                .isNotEqualTo(JsonPath.read(inv2.getResponse().getContentAsString(), "$.path"));
        mvc.perform(post("/api/platform/staff/invites/" + invite2 + "/resend").with(csrf()).cookie(owner.cookie)).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/staff/invites/" + invite3 + "/revoke").with(csrf()).cookie(owner.cookie)).andExpect(status().isNoContent());
        mvc.perform(post("/api/platform/staff/invites/" + invite3 + "/revoke").with(csrf()).cookie(owner.cookie)).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/staff").cookie(owner.cookie))
                .andExpect(jsonPath("$.invites[?(@.email == 'yangi.xodim@100plus.uz')]").isEmpty());

        // rol — sabab majburiy, oʻziniki — yoʻq; ruxsat darhol (keyingi soʻrovda) oʻzgaradi; auditda sabab
        mvc.perform(put("/api/platform/staff/" + ownerId + "/role").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"SALES\",\"reason\":\"sinov\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("platform.staff.self"));
        mvc.perform(put("/api/platform/staff/" + twoId + "/role").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"SALES\",\"reason\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/platform/staff/" + twoId + "/role").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"SALES\",\"reason\":\"Sotuv boʻlimiga oʻtdi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].role").value(org.hamcrest.Matchers.contains("SALES")));
        mvc.perform(get("/api/platform/me").cookie(two.cookie)).andExpect(jsonPath("$.role").value("SALES"));
        mvc.perform(get("/api/platform/staff/" + ownerId + "/audit").cookie(owner.cookie))
                .andExpect(jsonPath("$[0].action").value("platform.staffRole"))
                .andExpect(jsonPath("$[0].details").value(org.hamcrest.Matchers.containsString("reason=Sotuv boʻlimiga oʻtdi")))
                .andExpect(jsonPath("$[0].details").value(org.hamcrest.Matchers.containsString("from=SUPPORT")));

        // seanslar — roʻyxat (oʻzinikida «shu seans»)
        mvc.perform(get("/api/platform/staff/" + twoId + "/sessions").cookie(owner.cookie))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].current").value(false))
                .andExpect(jsonPath("$[0].device").value("SinovBrauzer/1.0"));
        mvc.perform(get("/api/platform/staff/" + ownerId + "/sessions").cookie(owner.cookie))
                .andExpect(jsonPath("$[?(@.current == true)]").isNotEmpty());

        // bloklash — sabab majburiy, oʻzini — yoʻq; seans darhol tugaydi, qayta kira olmaydi; qayta yoqish
        mvc.perform(post("/api/platform/staff/" + ownerId + "/block").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"sinov\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/platform/staff/" + twoId + "/block").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/platform/staff/" + twoId + "/block").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Ishdan ketgan\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].status").value(org.hamcrest.Matchers.contains("BLOCKED")))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].blockedReason").value(org.hamcrest.Matchers.contains("Ishdan ketgan")))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].activeSessions").value(org.hamcrest.Matchers.contains(0)));
        mvc.perform(get("/api/platform/me").cookie(two.cookie)).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/platform/companies").cookie(two.cookie)).andExpect(status().is4xxClientError());
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("sa-st-ikki", now(two.secret)))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/platform/staff/" + twoId + "/block").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"yana\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("platform.staff.alreadyBlocked"));
        // kompaniyadagi «100+ ID» hisobi bloklanmaydi — faqat platforma xodimligi
        assertThat(jdbc.sql("SELECT status FROM platform.account WHERE id = :a").param("a", twoId).query(String.class).single()).isEqualTo("ACTIVE");
        mvc.perform(post("/api/platform/staff/" + twoId + "/unblock").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Qaytib keldi\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/platform/staff/" + twoId + "/unblock").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"yana\"}")).andExpect(status().isNotFound());
        two = login("sa-st-ikki", two.secret);
        mvc.perform(get("/api/platform/me").cookie(two.cookie)).andExpect(status().isOk());

        // seansni tugatish — darhol yaroqsiz
        long sid = ((Number) JsonPath.read(mvc.perform(get("/api/platform/staff/" + twoId + "/sessions").cookie(owner.cookie))
                .andReturn().getResponse().getContentAsString(), "$[0].id")).longValue();
        mvc.perform(post("/api/platform/staff/" + ownerId + "/sessions/" + sid + "/end").with(csrf()).cookie(owner.cookie))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/staff/" + twoId + "/sessions/" + sid + "/end").with(csrf()).cookie(owner.cookie))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/platform/me").cookie(two.cookie)).andExpect(status().is4xxClientError());

        // 2FA qayta oʻrnatish — sir oʻchadi, seanslar tugaydi, keyingi kirish — SETUP
        two = login("sa-st-ikki", two.secret);
        mvc.perform(post("/api/platform/staff/" + ownerId + "/totp-reset").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"sinov\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/platform/staff/" + twoId + "/totp-reset").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Telefonini yoʻqotgan\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.staff[?(@.accountId == " + twoId + ")].totpEnabled").value(org.hamcrest.Matchers.contains(false)));
        mvc.perform(get("/api/platform/me").cookie(two.cookie)).andExpect(status().is4xxClientError());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_backup_code WHERE account_id = :a").param("a", twoId)
                .query(Long.class).single()).isZero();
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("sa-st-ikki", null))).andExpect(jsonPath("$.status").value("SETUP"));

        // barcha seanslar: oʻzi uchun — joriydan tashqari
        Session ownerSecond = login("sa-st-egasi", owner.secret);
        mvc.perform(post("/api/platform/staff/" + ownerId + "/sessions/end-all").with(csrf()).cookie(owner.cookie))
                .andExpect(status().isOk());
        mvc.perform(get("/api/platform/me").cookie(ownerSecond.cookie)).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/platform/me").cookie(owner.cookie)).andExpect(status().isOk());

        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND action IN
                ('platform.staffInvite', 'platform.staffInviteResend', 'platform.staffInviteRevoke', 'platform.staffRole', 'platform.staffBlock',
                 'platform.staffUnblock', 'platform.staffSessionEnd', 'platform.staffTotpReset', 'platform.staffSessionEndAll')""")
                .param("a", ownerId).query(Long.class).single()).isGreaterThanOrEqualTo(9);

        // chiqish — seans yopiladi (LOGOUT)
        mvc.perform(post("/api/platform/logout").with(csrf()).cookie(owner.cookie)).andExpect(status().isNoContent());
        mvc.perform(get("/api/platform/me").cookie(owner.cookie)).andExpect(status().is4xxClientError());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_admin_session WHERE account_id = :a AND end_reason = 'LOGOUT'")
                .param("a", ownerId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void backupCodesIdleTimeoutAndEmailLogin() throws Exception {
        employee("sa-st-olti");
        long id = accountId("sa-st-olti");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role, email) VALUES (:a, 'SALES', 'Olti@100plus.uz') ON CONFLICT DO NOTHING")
                .param("a", id).update();
        // ilovani ulashga bir martalik ruxsat (Egasi 2FA’ni qayta oʻrnatgandek)
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", "sa-st-olti").update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body("sa-st-olti", null))).andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + now(secret) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupCodes.length()").value(10)).andReturn();
        List<String> codes = JsonPath.read(ok.getResponse().getContentAsString(), "$.backupCodes");
        assertThat(codes).allMatch(c -> c.matches("[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}")).doesNotHaveDuplicates();
        assertThat(jdbc.sql("SELECT string_agg(code_hash, ',') FROM platform.platform_backup_code WHERE account_id = :a").param("a", id)
                .query(String.class).single()).doesNotContain(codes.get(0)).doesNotContain(codes.get(0).replace("-", ""));
        Cookie c = cookie(ok);
        mvc.perform(get("/api/platform/me").cookie(c))
                .andExpect(jsonPath("$.backupCodesLeft").value(10)).andExpect(jsonPath("$.idleMinutes").value(30));

        // zaxira kod bilan kirish — bir martalik; kichik harf va chiziqsiz ham; email bilan ham kiriladi
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-st-olti", codes.get(0))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupCodesLeft").value(9));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-st-olti", codes.get(0))))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.loginWrong"));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(body("olti@100plus.uz", codes.get(1).replace("-", "").toLowerCase(java.util.Locale.ROOT))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupCodesLeft").value(8));
        mvc.perform(get("/api/platform/me").cookie(c)).andExpect(jsonPath("$.backupCodesLeft").value(8));

        // qayta yaratish — joriy ilova kodi bilan; eskilari ishlamaydi
        mvc.perform(post("/api/platform/backup-codes").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"000000\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/platform/backup-codes").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + now(secret) + "\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.codes.length()").value(10));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-st-olti", codes.get(2))))
                .andExpect(status().isUnauthorized());

        // 30 daqiqa harakatsizlik — seans yaroqsiz
        mvc.perform(get("/api/platform/me").cookie(c)).andExpect(status().isOk());
        jdbc.sql("UPDATE platform.platform_admin_session SET last_seen_at = now() - interval '31 minutes' WHERE account_id = :a AND ended_at IS NULL")
                .param("a", id).update();
        mvc.perform(get("/api/platform/me").cookie(c)).andExpect(status().is4xxClientError());
    }

    @Test
    void inviteAcceptanceAndPasswordReset() throws Exception {
        employee("sa-st-yetti");
        long ownerId = accountId("sa-st-yetti");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER') ON CONFLICT DO NOTHING").param("a", ownerId).update();
        Session owner = enroll("sa-st-yetti");
        MvcResult inv = mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"Madina.E@100plus.uz\",\"fullName\":\"Madina Ergasheva\",\"role\":\"SUPPORT\"}"))
                .andExpect(status().isOk()).andReturn();
        String token = ((String) JsonPath.read(inv.getResponse().getContentAsString(), "$.path")).substring("/admin/invite/".length());

        mvc.perform(get("/api/platform/invite/notogri-token")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("platform.invite.invalid"));
        mvc.perform(get("/api/platform/invite/" + token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("madina.e@100plus.uz"))
                .andExpect(jsonPath("$.fullName").value("Madina Ergasheva"))
                .andExpect(jsonPath("$.role").value("SUPPORT"));
        // qisqa / oson parol — rad
        mvc.perform(post("/api/platform/invite/" + token + "/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Qisqa-1\"}")).andExpect(status().isBadRequest());
        MvcResult acc = mvc.perform(post("/api/platform/invite/" + token + "/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"Madina-Yangi-2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.login").value("madina.e"))
                .andExpect(jsonPath("$.setup.status").value("SETUP"))
                .andReturn();
        String secret = JsonPath.read(acc.getResponse().getContentAsString(), "$.setup.secret");
        // havola bir martalik
        mvc.perform(post("/api/platform/invite/" + token + "/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Madina-Yangi-2026\"}")).andExpect(status().isNotFound());
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(acc)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + now(secret) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupCodes.length()").value(10)).andReturn();
        mvc.perform(get("/api/platform/me").cookie(cookie(ok))).andExpect(jsonPath("$.role").value("SUPPORT"));
        long madina = accountId("madina.e");
        mvc.perform(get("/api/platform/staff").cookie(owner.cookie))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + madina + ")].email").value(org.hamcrest.Matchers.contains("madina.e@100plus.uz")))
                .andExpect(jsonPath("$.invites[?(@.email == 'madina.e@100plus.uz')]").isEmpty());
        // email bilan kirish
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"madina.e@100plus.uz\",\"password\":\"Madina-Yangi-2026\",\"code\":\"" + now(secret) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OK"));

        // muddati oʻtgan taklif — 409
        MvcResult inv2 = mvc.perform(post("/api/platform/staff/invites").with(csrf()).cookie(owner.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"eski@100plus.uz\",\"fullName\":\"Eski\",\"role\":\"SALES\"}")).andReturn();
        String token2 = ((String) JsonPath.read(inv2.getResponse().getContentAsString(), "$.path")).substring("/admin/invite/".length());
        jdbc.sql("UPDATE platform.platform_invite SET created_at = now() - interval '3 days', expires_at = now() - interval '1 day' WHERE email = 'eski@100plus.uz'")
                .update();
        mvc.perform(get("/api/platform/invite/" + token2)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("platform.invite.expired"));

        // parolni tiklash: Egasi havola yaratadi (sabab bilan), 1 soat, bir martalik; seanslar tugaydi
        Cookie madinaCookie = cookie(ok);
        mvc.perform(post("/api/platform/password/forgot").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"yoq@100plus.uz\"}")).andExpect(status().isNoContent());
        mvc.perform(post("/api/platform/password/forgot").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"madina.e@100plus.uz\"}")).andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND action = 'platform.passwordForgot'")
                .param("a", madina).query(Long.class).single()).isEqualTo(1);
        MvcResult rl = mvc.perform(post("/api/platform/staff/" + madina + "/password-reset").with(csrf()).cookie(owner.cookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Parolni unutgan\"}"))
                .andExpect(status().isOk()).andReturn();
        String reset = ((String) JsonPath.read(rl.getResponse().getContentAsString(), "$.path")).substring("/admin/reset/".length());
        mvc.perform(post("/api/platform/password/reset/" + reset).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"qisqa\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/platform/password/reset/" + reset).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Madina-Boshqa-2027\"}")).andExpect(status().isNoContent());
        mvc.perform(post("/api/platform/password/reset/" + reset).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Madina-Uchinchi-2028\"}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/platform/me").cookie(madinaCookie)).andExpect(status().is4xxClientError());
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"madina.e\",\"password\":\"Madina-Boshqa-2027\",\"code\":\"" + now(secret) + "\"}"))
                .andExpect(status().isOk());
        // eskirgan tiklash havolasi
        MvcResult rl2 = mvc.perform(post("/api/platform/staff/" + madina + "/password-reset").with(csrf()).cookie(owner.cookie)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"sinov\"}")).andReturn();
        String reset2 = ((String) JsonPath.read(rl2.getResponse().getContentAsString(), "$.path")).substring("/admin/reset/".length());
        jdbc.sql("UPDATE platform.platform_password_reset SET created_at = now() - interval '2 hours', expires_at = now() - interval '1 hour' "
                + "WHERE account_id = :a AND used_at IS NULL AND revoked_at IS NULL").param("a", madina).update();
        mvc.perform(post("/api/platform/password/reset/" + reset2).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Madina-Uchinchi-2028\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("platform.reset.expired"));
    }

    @Test
    void sessionHasAbsoluteLifetime() throws Exception {
        employee("sa-st-muddat");
        long id = accountId("sa-st-muddat");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT') ON CONFLICT DO NOTHING").param("a", id).update();
        Session s = enroll("sa-st-muddat");
        mvc.perform(get("/api/platform/me").cookie(s.cookie)).andExpect(status().isOk());
        // faol ishlatilsa ham: 11 soatlik seans — ishlaydi
        jdbc.sql("UPDATE platform.platform_admin_session SET created_at = now() - interval '11 hours', last_seen_at = now() WHERE account_id = :a AND ended_at IS NULL")
                .param("a", id).update();
        mvc.perform(get("/api/platform/me").cookie(s.cookie)).andExpect(status().isOk());
        // 13 soatlik seans — harakat boʻlsa ham yaroqsiz, qayta kirish kerak
        jdbc.sql("UPDATE platform.platform_admin_session SET created_at = now() - interval '13 hours', last_seen_at = now() WHERE account_id = :a AND ended_at IS NULL")
                .param("a", id).update();
        mvc.perform(get("/api/platform/me").cookie(s.cookie)).andExpect(status().is4xxClientError());
    }

    @Test
    void companyLoginInSameBrowserEndsPlatformSession() throws Exception {
        employee("sa-st-besh");
        long id = accountId("sa-st-besh");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT') ON CONFLICT DO NOTHING").param("a", id).update();
        Session s = enroll("sa-st-besh");
        mvc.perform(get("/api/platform/me").cookie(s.cookie)).andExpect(status().isOk());
        // shu brauzerda kompaniyaga kirish — bitta sessiyada ikkala kirish qolmaydi: platforma seansi yopiladi
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).cookie(s.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"sa-st-besh\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie after = r.getResponse().getHeaders("Set-Cookie").stream().anyMatch(h -> h.startsWith("YUZPLUS_SESSION=")) ? cookie(r) : s.cookie;
        mvc.perform(get("/api/auth/me").cookie(after)).andExpect(status().isOk());
        mvc.perform(get("/api/platform/me").cookie(after)).andExpect(status().is4xxClientError());
        mvc.perform(get("/api/platform/me").cookie(s.cookie)).andExpect(status().is4xxClientError());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_admin_session WHERE account_id = :a AND ended_at IS NULL")
                .param("a", id).query(Long.class).single()).isZero();
    }

    @Test
    void platformLoginInSameBrowserEndsCompanyLogin() throws Exception {
        employee("sa-st-ikki-brauzer");
        long id = accountId("sa-st-ikki-brauzer");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'SUPPORT') ON CONFLICT DO NOTHING").param("a", id).update();
        Session first = enroll("sa-st-ikki-brauzer");
        mvc.perform(post("/api/platform/logout").with(csrf()).cookie(first.cookie)).andExpect(status().isNoContent());
        MvcResult erp = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"sa-st-ikki-brauzer\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        Cookie company = cookie(erp);
        mvc.perform(get("/api/auth/me").cookie(company)).andExpect(status().isOk());
        // shu brauzerda super adminga kirish — kompaniya kirishi sessiyadan olinadi
        MvcResult ok = mvc.perform(post("/api/platform/login").with(csrf()).cookie(company).contentType(MediaType.APPLICATION_JSON)
                        .content(body("sa-st-ikki-brauzer", now(first.secret))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OK")).andReturn();
        Cookie platform = cookie(ok);
        mvc.perform(get("/api/platform/me").cookie(platform)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(platform)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(company)).andExpect(status().isUnauthorized());
    }

    @Test
    void ownerAccountCannotBeResetByAnotherStaff() throws Exception {
        employee("sa-st-eg-a");
        employee("sa-st-eg-b");
        employee("sa-st-eg-c");
        long a = accountId("sa-st-eg-a");
        long b = accountId("sa-st-eg-b");
        long c = accountId("sa-st-eg-c");
        jdbc.sql("""
                INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER'), (:b, 'OWNER'), (:c, 'SUPPORT')
                ON CONFLICT DO NOTHING""").param("a", a).param("b", b).param("c", c).update();
        Session sa = enroll("sa-st-eg-a");
        enroll("sa-st-eg-b");
        enroll("sa-st-eg-c");
        String reason = "{\"reason\":\"sinov\"}";
        // boshqa Egasining 2FA va paroli — tiklanmaydi (havola soʻrovchiga qaytmaydi)
        mvc.perform(post("/api/platform/staff/" + b + "/totp-reset").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(reason)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("platform.staff.ownerReset"));
        mvc.perform(post("/api/platform/staff/" + b + "/password-reset").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(reason)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("platform.staff.ownerReset"));
        assertThat(jdbc.sql("SELECT totp_secret IS NOT NULL FROM platform.account WHERE id = :a").param("a", b).query(Boolean.class).single())
                .isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_password_reset WHERE account_id = :a").param("a", b)
                .query(Long.class).single()).isZero();
        // rolini tushirib tiklash — ham yoʻq: «Egasi boʻlgan» belgisi doimiy (muddatsiz; faqat texnik yordam)
        mvc.perform(put("/api/platform/staff/" + b + "/role").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"SUPPORT\",\"reason\":\"sinov\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.staff[?(@.accountId == " + b + ")].role").value(org.hamcrest.Matchers.contains("SUPPORT")))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + b + ")].resetLocked").value(org.hamcrest.Matchers.contains(true)))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + c + ")].resetLocked").value(org.hamcrest.Matchers.contains(false)))
                .andExpect(jsonPath("$.staff[?(@.accountId == " + a + ")].resetLocked").value(org.hamcrest.Matchers.contains(true)));
        assertThat(everOwner(b)).isTrue();
        // belgini qoʻlda olib tashlash ham ishlamaydi (trigger)
        jdbc.sql("UPDATE platform.platform_admin SET ever_owner = false WHERE account_id = :a").param("a", b).update();
        assertThat(everOwner(b)).isTrue();
        mvc.perform(post("/api/platform/staff/" + b + "/totp-reset").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(reason)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("platform.staff.ownerReset"));
        mvc.perform(post("/api/platform/staff/" + b + "/password-reset").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(reason)).andExpect(status().isForbidden());
        // quyi roldagi xodim — tiklanadi, auditga yoziladi
        mvc.perform(post("/api/platform/staff/" + c + "/totp-reset").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(reason)).andExpect(status().isOk());
        mvc.perform(post("/api/platform/staff/" + c + "/password-reset").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content(reason)).andExpect(status().isOk());
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND details ->> 'account' = CAST(:c AS text)
                  AND action IN ('platform.staffTotpReset', 'platform.staffPasswordReset')""")
                .param("a", a).param("c", c).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void twoOwnersDemotingEachOtherKeepOneOwner() throws Exception {
        employee("sa-st-uch");
        employee("sa-st-tort");
        long a = accountId("sa-st-uch");
        long b = accountId("sa-st-tort");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER'), (:b, 'OWNER') ON CONFLICT DO NOTHING")
                .param("a", a).param("b", b).update();
        Session sa = enroll("sa-st-uch");
        Session sb = enroll("sa-st-tort");
        for (int round = 0; round < 3; round++) {
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Future<Integer>> results = new ArrayList<>();
                results.add(pool.submit(() -> demote(go, sa, b)));
                results.add(pool.submit(() -> demote(go, sb, a)));
                go.countDown();
                List<Integer> codes = new ArrayList<>();
                for (Future<Integer> f : results) {
                    codes.add(f.get(30, TimeUnit.SECONDS));
                }
                assertThat(codes).containsExactlyInAnyOrder(200, 403);
                assertThat(jdbc.sql("""
                        SELECT count(*) FROM platform.platform_admin WHERE account_id IN (:a, :b) AND role = 'OWNER' AND status = 'ACTIVE'""")
                        .param("a", a).param("b", b).query(Long.class).single()).isEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
            jdbc.sql("UPDATE platform.platform_admin SET role = 'OWNER' WHERE account_id IN (:a, :b)").param("a", a).param("b", b).update();
        }
    }

    /**
     * Egasini tushirish va uning 2FA/parolini tiklash bir vaqtda (ikkala tartibda) — tiklash har doim rad etiladi:
     * belgi rol bilan bitta tranzaksiyada qoʻyiladi, tiklash esa xodim qatorlari qulfi ostida tekshiradi.
     */
    @Test
    void concurrentDemoteAndResetAlwaysRefusesReset() throws Exception {
        employee("sa-st-pr-a");
        long a = accountId("sa-st-pr-a");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER') ON CONFLICT DO NOTHING").param("a", a).update();
        Session sa = enroll("sa-st-pr-a");
        String[] kinds = {"totp-reset", "password-reset"};
        for (int round = 0; round < 4; round++) {
            String login = "sa-st-pr-t" + round;
            employee(login);
            long t = accountId(login);
            jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER') ON CONFLICT DO NOTHING").param("a", t).update();
            enroll(login);
            String kind = kinds[round % 2];
            boolean resetFirst = round >= 2;
            CountDownLatch go = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Integer> first;
                Future<Integer> second;
                if (resetFirst) {
                    first = pool.submit(() -> reset(go, sa, t, kind));
                    second = pool.submit(() -> demote(go, sa, t));
                } else {
                    first = pool.submit(() -> demote(go, sa, t));
                    second = pool.submit(() -> reset(go, sa, t, kind));
                }
                go.countDown();
                int r1 = first.get(30, TimeUnit.SECONDS);
                int r2 = second.get(30, TimeUnit.SECONDS);
                int demoted = resetFirst ? r2 : r1;
                int reset = resetFirst ? r1 : r2;
                assertThat(demoted).isEqualTo(200);
                assertThat(reset).isEqualTo(403);
            } finally {
                pool.shutdownNow();
            }
            assertThat(everOwner(t)).isTrue();
            assertThat(jdbc.sql("SELECT totp_secret IS NOT NULL FROM platform.account WHERE id = :a").param("a", t).query(Boolean.class).single())
                    .isTrue();
            assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_password_reset WHERE account_id = :a").param("a", t)
                    .query(Long.class).single()).isZero();
            // ketma-ket ham: tushirilgandan keyin — rad
            mvc.perform(post("/api/platform/staff/" + t + "/" + kind).with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"reason\":\"sinov\"}")).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("platform.staff.ownerReset"));
        }
    }

    /** Havola berilgandan keyin «Egasi» qilingan xodim — havola ishlamaydi (bekor qilinadi va ishlatishda qayta tekshiriladi). */
    @Test
    void resetLinkIssuedBeforePromotionStopsWorking() throws Exception {
        employee("sa-st-ko-a");
        employee("sa-st-ko-b");
        employee("sa-st-ko-c");
        long a = accountId("sa-st-ko-a");
        long b = accountId("sa-st-ko-b");
        long c = accountId("sa-st-ko-c");
        jdbc.sql("""
                INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, 'OWNER'), (:b, 'SUPPORT'), (:c, 'SUPPORT')
                ON CONFLICT DO NOTHING""").param("a", a).param("b", b).param("c", c).update();
        Session sa = enroll("sa-st-ko-a");
        enroll("sa-st-ko-b");
        enroll("sa-st-ko-c");
        MvcResult link = mvc.perform(post("/api/platform/staff/" + b + "/password-reset").with(csrf()).cookie(sa.cookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"sinov\"}"))
                .andExpect(status().isOk()).andReturn();
        String token = ((String) JsonPath.read(link.getResponse().getContentAsString(), "$.path")).substring("/admin/reset/".length());
        mvc.perform(put("/api/platform/staff/" + b + "/role").with(csrf()).cookie(sa.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"OWNER\",\"reason\":\"sinov\"}")).andExpect(status().isOk());
        assertThat(everOwner(b)).isTrue();
        assertThat(jdbc.sql("SELECT bool_and(revoked_at IS NOT NULL) FROM platform.platform_password_reset WHERE account_id = :a")
                .param("a", b).query(Boolean.class).single()).isTrue();
        String hash = jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a").param("a", b).query(String.class).single();
        mvc.perform(post("/api/platform/password/reset/" + token).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Yangi-parol-2026-x\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a").param("a", b).query(String.class).single())
                .isEqualTo(hash);

        // belgi bor, lekin ochiq havola qandaydir saqlanib qolgan boʻlsa ham — ishlatishda rad etiladi
        jdbc.sql("UPDATE platform.platform_admin SET ever_owner = true WHERE account_id = :a").param("a", c).update();
        String token2 = "sinov-havola-" + c + "-abcdefghijklmnopqrstuvwxyz0123456789";
        jdbc.sql("""
                INSERT INTO platform.platform_password_reset (token_hash, account_id, created_by, expires_at)
                VALUES (:h, :a, :b, now() + interval '1 hour')""")
                .param("h", PlatformAdmins.hex(PlatformAdmins.sha256(token2))).param("a", c).param("b", a).update();
        mvc.perform(post("/api/platform/password/reset/" + token2).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"Yangi-parol-2026-x\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_password_reset WHERE account_id = :a AND used_at IS NOT NULL")
                .param("a", c).query(Long.class).single()).isZero();
    }

    private boolean everOwner(long accountId) {
        return jdbc.sql("SELECT ever_owner FROM platform.platform_admin WHERE account_id = :a").param("a", accountId).query(Boolean.class).single();
    }

    private int reset(CountDownLatch go, Session actor, long target, String kind) throws Exception {
        go.await();
        return mvc.perform(post("/api/platform/staff/" + target + "/" + kind).with(csrf()).cookie(actor.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"parallel sinov\"}")).andReturn().getResponse().getStatus();
    }

    private int demote(CountDownLatch go, Session actor, long target) throws Exception {
        go.await();
        return mvc.perform(put("/api/platform/staff/" + target + "/role").with(csrf()).cookie(actor.cookie).contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"SUPPORT\",\"reason\":\"parallel sinov\"}")).andReturn().getResponse().getStatus();
    }

    @Test
    void platformLoginAttemptsCountedPerAccount() throws Exception {
        employee("sa-st-qulf");
        long id = accountId("sa-st-qulf");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role, email) VALUES (:a, 'SALES', 'qulf@100plus.uz') ON CONFLICT DO NOTHING")
                .param("a", id).update();
        enroll("sa-st-qulf");
        String wrongPassword = "{\"login\":\"sa-st-qulf\",\"password\":\"Boshqa-parol-1\"%s}";
        // Parol va kod xatolari bir xil javob
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(wrongPassword.formatted("")))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.codeWrong"));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-st-qulf", null)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.codeWrong"));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(wrongPassword.formatted(",\"code\":\"123456\"")))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.loginWrong"));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-st-qulf", "000000")))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.loginWrong"));
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-yoq-hisob", "000000")))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("platform.loginWrong"));

        // Parallel urinishlar (login va email — bitta hisoblagich)
        int n = 20;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        var go = new CountDownLatch(1);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < n; i++) {
                String who = i % 2 == 0 ? "sa-st-qulf" : "qulf@100plus.uz";
                futures.add(pool.submit(() -> {
                    go.await();
                    return mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(body(who, "000000")).with(r -> {
                                r.setRemoteAddr("203.0.113.21");
                                return r;
                            })).andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            for (var f : futures) {
                assertThat(f.get(60, java.util.concurrent.TimeUnit.SECONDS)).isIn(401, 429);
            }
        } finally {
            pool.shutdownNow();
        }
        long codeChecks = jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND action = 'platform.loginCodeWrong'")
                .param("a", id).query(Long.class).single();
        // yuqoridagi bitta kod xatosi — boshqa (ichki) manzildan, u qulf hisoblagichiga kirmaydi
        assertThat(codeChecks).isLessThanOrEqualTo(PlatformAdmins.LOGIN_MAX_ATTEMPTS + 1);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE account_id = :a AND action = 'platform.loginLocked'")
                .param("a", id).query(Long.class).single()).isPositive();
        mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body("sa-st-qulf", null))
                .with(r -> {
                    r.setRemoteAddr("203.0.113.21");
                    return r;
                })).andExpect(status().isTooManyRequests());
    }

    @Test
    void companyCannotResetPlatformAccount() throws Exception {
        employee("sa-st-ikki");
        long acc = accountId("sa-st-ikki");
        jdbc.sql("INSERT INTO platform.platform_admin (account_id, role, email) VALUES (:a, 'SALES', 'ikki@100plus.uz') ON CONFLICT DO NOTHING")
                .param("a", acc).update();
        employee("sa-st-dir-b");
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"sa-st-dir-b\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isOk()).andReturn();
        Cookie dir = cookie(r);
        long target = jdbc.sql("SELECT id FROM employee WHERE login = 'sa-st-ikki'").query(Long.class).single();
        String hash = jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a").param("a", acc).query(String.class).single();
        mvc.perform(post("/api/employees/" + target + "/reset-password").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temporaryPassword\":\"Yangi-parol-2026x\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("employee.platformAccount"));
        mvc.perform(post("/api/employees/" + target + "/block").with(csrf()).cookie(dir).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"sinov\"}"))
                .andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT password_hash FROM platform.account WHERE id = :a").param("a", acc).query(String.class).single())
                .isEqualTo(hash);
    }

    private record Session(Cookie cookie, String secret) {}

    private void employee(String login) {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
    }

    private long accountId(String login) {
        return jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
    }

    /** Birinchi kirish: ilovani ulash (SETUP → tasdiqlash). */
    private Session enroll(String login) throws Exception {
        // ilovani ulashga bir martalik ruxsat (Egasi 2FA’ni qayta oʻrnatgandek)
        jdbc.sql("""
                INSERT INTO platform.platform_audit (account_id, action, details)
                SELECT id, 'platform.staffTotpReset', jsonb_build_object('account', id::text) FROM platform.account WHERE login = :l""")
                .param("l", login).update();
        MvcResult setup = mvc.perform(post("/api/platform/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(body(login, null)))
                .andExpect(jsonPath("$.status").value("SETUP")).andReturn();
        String secret = JsonPath.read(setup.getResponse().getContentAsString(), "$.secret");
        MvcResult ok = mvc.perform(post("/api/platform/totp/confirm").with(csrf()).cookie(cookie(setup)).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + now(secret) + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return new Session(cookie(ok), secret);
    }

    private Session login(String login, String secret) throws Exception {
        MvcResult ok = mvc.perform(post("/api/platform/login").with(csrf()).header("User-Agent", "SinovBrauzer/1.0")
                        .contentType(MediaType.APPLICATION_JSON).content(body(login, now(secret))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OK")).andReturn();
        return new Session(cookie(ok), secret);
    }

    private static String invite(String email) {
        return "{\"email\":\"" + email + "\",\"fullName\":\"Yangi Xodim\",\"phone\":\"+998 90 000 00 00\",\"role\":\"SALES\"}";
    }

    private static String now(String secret) {
        return TotpCodes.next(secret);
    }

    private static String body(String login, String code) {
        return "{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"" + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}";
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
