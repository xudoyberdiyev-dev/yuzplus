package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * SA4-1: xabar shablonlari — faqat Egasi (settings.manage); Qoʻllab-quvvatlash, Buxgalter va ERP foydalanuvchisi — 403; standart matnlar faqat
 * ruxsat etilgan oʻzgaruvchilar bilan va kanallar kod bilan bir xil; notoʻgʻri oʻzgaruvchi / kanalsiz / mavzusiz — 400; eski versiya — 409;
 * standart bilan bir xil matn — standart; standartga qaytarish kanallarni saqlaydi; audit; SMS — «provayder ulanmagan», avto-yuborish oʻchiq.
 */
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ms-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformMessageIT {

    private static final String PASSWORD = "Egasi-parol-2026";

    /** Platforma xodimi bir marta 2FA ulaydi — sessiya testlar orasida qayta ishlatiladi. */
    private static final Map<String, Cookie> SESSIONS = new java.util.concurrent.ConcurrentHashMap<>();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PasswordEncoder encoder;

    @Test
    void defaultsMatchCode() {
        for (MessageTemplate t : MessageTemplate.values()) {
            List<String> channels = jdbc.sql("SELECT channel FROM platform.message_template_text WHERE template_code = :c ORDER BY channel")
                    .param("c", t.name()).query(String.class).list();
            assertThat(channels).as(t.name()).containsExactlyInAnyOrderElementsOf(t.channels.stream().map(Enum::name).toList());
            List<String> texts = jdbc.sql("""
                            SELECT concat_ws(' ', default_subject_latn, default_subject_ru, default_body_latn, default_body_ru)
                            FROM platform.message_template_text WHERE template_code = :c""")
                    .param("c", t.name()).query(String.class).list();
            for (String text : texts) {
                assertThat(MessageTexts.unknownVariables(text, t.variables)).as(t.name()).isEmpty();
            }
            // lotin va rus matnida oʻzgaruvchilar bir xil; toʻlov shablonida har bir standart matnda toʻlov havolasi bor
            List<String[]> pairs = jdbc.sql("""
                            SELECT channel, coalesce(default_subject_latn, ''), coalesce(default_subject_ru, ''), default_body_latn, default_body_ru
                            FROM platform.message_template_text WHERE template_code = :c""")
                    .param("c", t.name())
                    .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)})
                    .list();
            for (String[] p : pairs) {
                String at = t.name() + "/" + p[0];
                assertThat(variables(p[1])).as(at + " mavzu").isEqualTo(variables(p[2]));
                assertThat(variables(p[3])).as(at + " matn").isEqualTo(variables(p[4]));
                if (t.payment) {
                    assertThat(p[3]).as(at + " latn").contains("{tolov_havolasi}");
                    assertThat(p[4]).as(at + " ru").contains("{tolov_havolasi}");
                }
            }
        }
        assertThat(jdbc.sql("SELECT count(*) FROM platform.message_template").query(Long.class).single())
                .isEqualTo(MessageTemplate.values().length);
    }

    @Test
    void templatesOwnerOnly() throws Exception {
        Cookie owner = staff("sa-ms-egasi", null);
        Cookie support = staff("sa-ms-yordam", "SUPPORT");
        Cookie accountant = staff("sa-ms-buxgalter", "ACCOUNTANT");
        // ERP foydalanuvchisi (platforma xodimi emas) — kompaniyaga kirgan, lekin platforma API’si yopiq
        erpEmployee("sa-ms-erp");
        Cookie erp = erpLogin("sa-ms-erp");

        mvc.perform(get("/api/platform/message-templates")).andExpect(status().is4xxClientError());
        for (Cookie c : new Cookie[] {support, accountant, erp}) {
            mvc.perform(get("/api/platform/message-templates").cookie(c)).andExpect(status().isForbidden());
            mvc.perform(get("/api/platform/message-templates/SUSPEND_WARNING").cookie(c)).andExpect(status().isForbidden());
            mvc.perform(post("/api/platform/message-templates/SUSPEND_WARNING/reset").param("version", "0").with(csrf()).cookie(c))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                    .content(update(0, text("SMS", true, null, null, "{summa}", null, "{summa}")))).andExpect(status().isForbidden());
        }

        mvc.perform(get("/api/platform/message-templates").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.autoSend").value(false))
                .andExpect(jsonPath("$.channelStates[?(@.channel == 'SMS')].state").value(contains("NOT_CONNECTED")))
                .andExpect(jsonPath("$.channelStates[?(@.channel == 'EMAIL')].state").value(contains("NOT_CONFIGURED")))
                .andExpect(jsonPath("$.templates.length()").value(MessageTemplate.values().length))
                .andExpect(jsonPath("$.templates[0].code").value("INVOICE_ISSUED"))
                .andExpect(jsonPath("$.templates[0].group").value("BILLING"))
                .andExpect(jsonPath("$.templates[0].channels[?(@.channel == 'SMS')].enabled").value(contains(false)));
        mvc.perform(get("/api/platform/message-templates/NOPE").cookie(owner)).andExpect(status().isNotFound());

        MvcResult got = mvc.perform(get("/api/platform/message-templates/SUSPEND_WARNING").cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.variables").value(hasItem("toxtatish_sanasi")))
                .andExpect(jsonPath("$.payment").value(true))
                .andExpect(jsonPath("$.sample.hisob_faktura_raqami").value("HF-2026-0412"))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].custom").value(contains(false)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].bodyCyrlAuto").value(contains(true)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].subjectCyrlAuto").value(contains(true)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].bodyCyrl").value(contains(containsString("{toxtatish_sanasi} куни ERP"))))
                .andReturn();
        String json = got.getResponse().getContentAsString();
        long version = ((Number) JsonPath.read(json, "$.version")).longValue();
        String tgLatn = first(JsonPath.read(json, "$.texts[?(@.channel == 'TELEGRAM')].bodyLatn"));
        String tgRu = first(JsonPath.read(json, "$.texts[?(@.channel == 'TELEGRAM')].bodyRu"));
        String smsRu = first(JsonPath.read(json, "$.texts[?(@.channel == 'SMS')].bodyRu"));
        String tg = text("TELEGRAM", true, null, null, tgLatn, null, tgRu);

        // notoʻgʻri oʻzgaruvchi — 400, hech narsa oʻzgarmaydi
        mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(version, text("SMS", true, null, null, "{kompaniya_nomi}: qarz {sumaa} soʻm.", null, smsRu), tg)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("msgTemplate.unknownVariable"));
        // barcha kanallar oʻchiq — 400
        mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(version, text("SMS", false, null, null, "{summa}", null, smsRu),
                                text("TELEGRAM", false, null, null, tgLatn, null, tgRu))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("msgTemplate.noChannel"));
        // kanal yetishmaydi / shablonda yoʻq kanal — 400
        mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(version, tg)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("msgTemplate.channelUnknown"));
        mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(version, tg, text("EMAIL", true, "Mavzu", "Тема", "{summa}", null, "{summa}"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("msgTemplate.channelUnknown"));

        // saqlash: SMS oʻzgardi, Telegram oʻchirildi, Telegram matni standart bilan bir xil — standart boʻlib qoladi
        String mine = "{kompaniya_nomi}: {summa} soʻm qarz. {toxtatish_sanasi} kuni ERP toʻxtaydi. {tolov_havolasi}";
        mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(version, text("SMS", true, null, null, mine, " ", smsRu),
                                text("TELEGRAM", false, null, null, tgLatn, null, tgRu))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(version + 1))
                .andExpect(jsonPath("$.updatedBy").value("sa-ms-egasi"))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].bodyLatn").value(contains(mine)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].custom").value(contains(true)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].bodyCyrlAuto").value(contains(true)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'TELEGRAM')].enabled").value(contains(false)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'TELEGRAM')].custom").value(contains(false)));
        assertThat(jdbc.sql("SELECT body_latn IS NULL AND body_ru IS NULL FROM platform.message_template_text "
                + "WHERE template_code = 'SUSPEND_WARNING' AND channel = 'TELEGRAM'").query(Boolean.class).single()).isTrue();
        // eski versiya bilan — 409
        mvc.perform(put("/api/platform/message-templates/SUSPEND_WARNING").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(version, text("SMS", true, null, null, mine, null, smsRu), tg)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("msgTemplate.stale"));
        mvc.perform(get("/api/platform/message-templates").cookie(owner))
                .andExpect(jsonPath("$.templates[?(@.code == 'SUSPEND_WARNING')].custom").value(contains(true)))
                .andExpect(jsonPath("$.templates[?(@.code == 'SUSPEND_WARNING')].updatedBy").value(contains("sa-ms-egasi")));

        // auditda — oʻzgargan kanal va tillar (avtomatik kirill lotincha bilan birga oʻzgaradi)
        assertThat(jdbc.sql("""
                SELECT details->>'changed' FROM platform.platform_audit
                WHERE action = 'platform.templateUpdate' AND details->>'template' = 'SUSPEND_WARNING'""")
                .query(String.class).single()).isEqualTo("SMS:latn,cyrl;TELEGRAM:enabled");

        // standartga qaytarish eski versiya bilan — 409, hech narsa oʻzgarmaydi
        mvc.perform(post("/api/platform/message-templates/SUSPEND_WARNING/reset").param("version", String.valueOf(version))
                        .with(csrf()).cookie(owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("msgTemplate.stale"));
        assertThat(jdbc.sql("SELECT body_latn FROM platform.message_template_text WHERE template_code = 'SUSPEND_WARNING' AND channel = 'SMS'")
                .query(String.class).single()).isEqualTo(mine);
        // standartga qaytarish — matnlar standart, Telegram oʻchiqligicha qoladi
        mvc.perform(post("/api/platform/message-templates/SUSPEND_WARNING/reset").param("version", String.valueOf(version + 1))
                        .with(csrf()).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(version + 2))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].custom").value(contains(false)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'SMS')].bodyLatn").value(contains(containsString("Hoziroq toʻlang"))))
                .andExpect(jsonPath("$.texts[?(@.channel == 'TELEGRAM')].enabled").value(contains(false)));

        // Email — mavzu majburiy (oʻzbekcha va ruscha)
        MvcResult suspended = mvc.perform(get("/api/platform/message-templates/COMPANY_SUSPENDED").cookie(owner)).andReturn();
        String sj = suspended.getResponse().getContentAsString();
        long sv = ((Number) JsonPath.read(sj, "$.version")).longValue();
        List<String> parts = new ArrayList<>();
        for (String ch : new String[] {"EMAIL", "SMS", "TELEGRAM"}) {
            String latn = first(JsonPath.read(sj, "$.texts[?(@.channel == '" + ch + "')].bodyLatn"));
            String ru = first(JsonPath.read(sj, "$.texts[?(@.channel == '" + ch + "')].bodyRu"));
            parts.add(ch.equals("EMAIL") ? text(ch, true, " ", "Тема", latn, null, ru) : text(ch, true, null, null, latn, null, ru));
        }
        mvc.perform(put("/api/platform/message-templates/COMPANY_SUSPENDED").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(sv, parts.toArray(String[]::new))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("msgTemplate.subjectRequired"));

        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.platform_audit
                WHERE action IN ('platform.templateUpdate', 'platform.templateReset') AND details->>'template' = 'SUSPEND_WARNING'""")
                .query(Long.class).single()).isEqualTo(2);

        emailSubjectCyrlManualBodyCyrlStaysAuto(owner);
    }

    /** Email: mavzu kirilchasi qoʻlda, matn kirilchasi avtomatik — lotincha matn oʻzgarsa, eski avtomatik kirill saqlanib qolmaydi. */
    private void emailSubjectCyrlManualBodyCyrlStaysAuto(Cookie owner) throws Exception {
        String path = "/api/platform/message-templates/DOC_VERSION";
        String j = mvc.perform(get(path).cookie(owner)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long v = ((Number) JsonPath.read(j, "$.version")).longValue();
        String sLatn = first(JsonPath.read(j, "$.texts[?(@.channel == 'EMAIL')].subjectLatn"));
        String sRu = first(JsonPath.read(j, "$.texts[?(@.channel == 'EMAIL')].subjectRu"));
        String bLatn = first(JsonPath.read(j, "$.texts[?(@.channel == 'EMAIL')].bodyLatn"));
        String bRu = first(JsonPath.read(j, "$.texts[?(@.channel == 'EMAIL')].bodyRu"));
        String tg = text("TELEGRAM", true, null, null, first(JsonPath.read(j, "$.texts[?(@.channel == 'TELEGRAM')].bodyLatn")), null,
                first(JsonPath.read(j, "$.texts[?(@.channel == 'TELEGRAM')].bodyRu")));
        String subjectCyrl = "«{hujjat_nomi}» — {versiya} таҳрир";

        mvc.perform(put(path).with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(v, email(sLatn, subjectCyrl, sRu, bLatn, bRu), tg)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.texts[?(@.channel == 'EMAIL')].subjectCyrlAuto").value(contains(false)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'EMAIL')].bodyCyrlAuto").value(contains(true)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'EMAIL')].subjectCyrl").value(contains(subjectCyrl)));

        // ekran avtomatik matn kirilchasini yubormaydi (bodyCyrlAuto), lotinchasi oʻzgardi
        String newLatn = bLatn + " Savollar boʻlsa, yozing.";
        mvc.perform(put(path).with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content(update(v + 1, email(sLatn, subjectCyrl, sRu, newLatn, bRu), tg)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.texts[?(@.channel == 'EMAIL')].bodyCyrlAuto").value(contains(true)))
                .andExpect(jsonPath("$.texts[?(@.channel == 'EMAIL')].bodyCyrl").value(contains(MessageTexts.toCyrl(newLatn))));
        assertThat(jdbc.sql("""
                SELECT body_cyrl IS NULL AND subject_cyrl = :sc FROM platform.message_template_text
                WHERE template_code = 'DOC_VERSION' AND channel = 'EMAIL'""").param("sc", subjectCyrl).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("""
                SELECT details->>'changed' FROM platform.platform_audit
                WHERE action = 'platform.templateUpdate' AND details->>'template' = 'DOC_VERSION' ORDER BY id""")
                .query(String.class).list()).containsExactly("EMAIL:cyrl", "EMAIL:latn,cyrl");
    }

    /** SA4-2: avtomatik yuborish oʻchiq (standart) — hisob-faktura yaratilganda xabar yuborilmaydi va jurnalga yozilmaydi. */
    @Test
    void autoSendOffWritesNothing() throws Exception {
        Cookie owner = staff("sa-ms-egasi", null);
        String tin = String.valueOf(400000000L + (System.nanoTime() % 99999999L));
        MvcResult made = mvc.perform(post("/api/platform/companies").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Xabarsiz\",\"tin\":\"" + tin + "\",\"industry\":\"PHARMA\",\"directorName\":\"Direktor\","
                                + "\"tariff\":\"BUSINESS\",\"trialDays\":14}"))
                .andExpect(status().isOk()).andReturn();
        long company = ((Number) JsonPath.read(made.getResponse().getContentAsString(), "$.id")).longValue();
        java.time.LocalDate start = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tashkent")).withDayOfMonth(1);
        mvc.perform(post("/api/platform/companies/" + company + "/invoices").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"periodStart\":\"" + start + "\",\"dueDate\":\"" + start.plusDays(10) + "\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.message_log WHERE company_id = :c").param("c", company).query(Long.class).single())
                .isZero();
    }

    private static String email(String subjectLatn, String subjectCyrl, String subjectRu, String bodyLatn, String bodyRu) {
        String base = text("EMAIL", true, subjectLatn, subjectRu, bodyLatn, null, bodyRu);
        return base.substring(0, base.length() - 1) + ",\"subjectCyrl\":\"" + subjectCyrl.replace("\"", "\\\"") + "\"}";
    }

    private static java.util.Set<String> variables(String text) {
        java.util.Set<String> out = new java.util.TreeSet<>();
        java.util.regex.Matcher m = MessageTexts.VARIABLE.matcher(text);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String first(List<String> values) {
        return values.getFirst();
    }

    private static String update(long version, String... texts) {
        return "{\"version\":" + version + ",\"texts\":[" + String.join(",", texts) + "]}";
    }

    private static String text(String channel, boolean enabled, String subjectLatn, String subjectRu, String bodyLatn, String bodyCyrl,
            String bodyRu) {
        StringBuilder sb = new StringBuilder("{\"channel\":\"").append(channel).append("\",\"enabled\":").append(enabled);
        for (Map.Entry<String, String> e : new java.util.LinkedHashMap<>(Map.of(
                "subjectLatn", n(subjectLatn), "subjectRu", n(subjectRu), "bodyLatn", n(bodyLatn), "bodyCyrl", n(bodyCyrl),
                "bodyRu", n(bodyRu))).entrySet()) {
            if (!e.getValue().isEmpty()) {
                sb.append(",\"").append(e.getKey()).append("\":\"").append(e.getValue().replace("\\", "\\\\").replace("\"", "\\\""))
                        .append('"');
            }
        }
        return sb.append('}').toString();
    }

    private static String n(String s) {
        return s == null ? "" : s;
    }

    private void erpEmployee(String login) {
        jdbc.sql("""
                INSERT INTO employee (login, full_name, role_id, password_hash, must_change_password)
                SELECT :l, :l, id, :h, false FROM role WHERE code = 'DIRECTOR'
                ON CONFLICT DO NOTHING""").param("l", login).param("h", encoder.encode(PASSWORD)).update();
    }

    private Cookie erpLogin(String login) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"" + login + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return cookie(r);
    }

    /** Platforma xodimi: ERP hisobi (→ platform.account), rol (Egasi — sozlamadan), birinchi kirish (2FA ulash). */
    private Cookie staff(String login, String role) throws Exception {
        Cookie known = SESSIONS.get(login);
        if (known != null) {
            return known;
        }
        erpEmployee(login);
        if (role != null) {
            long accountId = jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
            jdbc.sql("INSERT INTO platform.platform_admin (account_id, role) VALUES (:a, :r) ON CONFLICT DO NOTHING")
                    .param("a", accountId).param("r", role).update();
        }
        // ilovani ulashga bir martalik ruxsat (Egasi 2FA’ni qayta oʻrnatgandek)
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
