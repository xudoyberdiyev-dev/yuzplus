package uz.yuzplus.identity.company;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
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
import org.springframework.test.web.servlet.ResultActions;
import uz.yuzplus.TestcontainersConfig;
import uz.yuzplus.shared.tenant.Tenant;
import uz.yuzplus.shared.tenant.TenantContext;
import uz.yuzplus.shared.tenant.TenantMigrations;
import uz.yuzplus.shared.tenant.Tenants;

/**
 * SA5-1: murojaatlar — ruxsatlar (ERP foydalanuvchisi 403; Sotuv javob bera oladi, lekin masʼul tayinlay / hal qila olmaydi), kompaniyalar
 * devori (A kompaniya B ning murojaatini id bilan ocha olmaydi — 404), «Yangi imkoniyatlar» kaliti, holat oʻtishlari (yangi → jarayonda →
 * kutish → mijoz yozdi → jarayonda → hal qilindi → mijoz yozdi → qayta ochildi → yopildi), eski versiya — 409, ichki eslatma kompaniyaga
 * koʻrinmaydi, SLA (muddat, buzilish bir marta), kutishda 3 kun — eslatma, 7 kun — avtomatik hal qilindi.
 */
// Kontekst PlatformMessageIT bilan bir xil (xuddi shu xususiyatlar): alohida kontekst kesh chegarasidan (12) oshib, umumiy kontekstni
// (va uning bazasini) chiqarib yuboradi — keyingi testlar boʻsh baza bilan qoladi. Egasi logini ishlatilmaydi (PlatformMessageIT niki).
@SpringBootTest(properties = {"yuzplus.platform.owner-login=sa-ms-egasi", "yuzplus.platform.secret-key=sinov-kaliti-2026"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PlatformSupportIT {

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
    PlatformSupport support;

    private final List<Tenant> created = new java.util.ArrayList<>();

    /**
     * Sinov kompaniyalari oʻchiriladi (CompanyScopeIT dagidek — boshqa testlar 1-kompaniya maʼlumotiga tayanadi). Murojaat xabarlari faqat
     * qoʻshiladigan jadvalda — sinov tozalashida trigger shu ulanish uchun oʻchiriladi.
     */
    @AfterEach
    void dropCompanies() {
        for (Tenant t : created) {
            TenantContext.runPlatform(() -> jdbc.sql("""
                    SET session_replication_role = replica;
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
    void wallFeatureAndPermissions() throws Exception {
        Tenant a = company(true);
        Tenant b = company(true);
        Tenant off = company(false);
        Cookie ca = director(a);
        Cookie cb = director(b);
        Cookie coff = director(off);

        mvc.perform(get("/api/support/tickets").cookie(coff)).andExpect(status().isForbidden());
        mvc.perform(post("/api/support/tickets").with(csrf()).cookie(coff).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"Mavzu\",\"body\":\"Matn\"}")).andExpect(status().isForbidden());

        long id = companyCreate(ca, "Qoldiq notoʻgʻri", "Paratsetamol qoldigʻi 120 quti, aslida 96");
        mvc.perform(get("/api/support/tickets").cookie(ca)).andExpect(status().isOk()).andExpect(jsonPath("$[*].id").value(hasItem((int) id)));
        // B kompaniya A ning murojaatini koʻrmaydi va id bilan ham ocha olmaydi
        mvc.perform(get("/api/support/tickets").cookie(cb)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) id))));
        mvc.perform(get("/api/support/tickets/" + id).cookie(cb)).andExpect(status().isNotFound());
        mvc.perform(post("/api/support/tickets/" + id + "/messages").with(csrf()).cookie(cb).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"begona\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.support_message WHERE ticket_id = :t AND body = 'begona'").param("t", id)
                .query(Long.class).single()).isZero();

        // ERP foydalanuvchisi — platforma API yopiq
        mvc.perform(get("/api/platform/support/tickets").cookie(ca)).andExpect(status().isForbidden());
        mvc.perform(get("/api/platform/support/tickets/" + id).cookie(ca)).andExpect(status().isForbidden());

        Cookie sales = staff("sa-sp-sotuv", "SALES");
        Cookie sup = staff("sa-sp-yordam", "SUPPORT");
        long supId = account("sa-sp-yordam");
        mvc.perform(get("/api/platform/support/tickets").cookie(sales)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tickets[*].id").value(hasItem((int) id)));
        long v = version(sales, id);
        mvc.perform(put("/api/platform/support/tickets/" + id + "/assignee").with(csrf()).cookie(sales).contentType(MediaType.APPLICATION_JSON)
                .content("{\"assigneeId\":" + supId + ",\"version\":" + v + "}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/platform/support/tickets/" + id + "/status").with(csrf()).cookie(sales).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"RESOLVED\",\"version\":" + v + "}")).andExpect(status().isForbidden());
        reply(sales, id, "Tekshiryapmiz", false, "RESOLVED").andExpect(status().isForbidden());
        // Sotuv javob bera oladi; Qoʻllab-quvvatlash masʼul tayinlaydi
        reply(sales, id, "Assalomu alaykum, tekshiryapmiz", false, null).andExpect(status().isOk());
        mvc.perform(put("/api/platform/support/tickets/" + id + "/assignee").with(csrf()).cookie(sup).contentType(MediaType.APPLICATION_JSON)
                .content("{\"assigneeId\":" + supId + ",\"version\":" + version(sup, id) + "}")).andExpect(status().isOk());
        mvc.perform(get("/api/platform/support/tickets").param("segment", "MINE").cookie(sup)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tickets[*].id").value(hasItem((int) id)));
        // ichki eslatma kompaniyaga koʻrinmaydi
        reply(sup, id, "Ichki: inventarizatsiya ikki marta oʻtgan", true, null).andExpect(status().isOk());
        mvc.perform(get("/api/support/tickets/" + id).cookie(ca)).andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].kind").value(not(hasItem("NOTE"))))
                .andExpect(jsonPath("$.messages[*].event").value(not(hasItem("ASSIGNED"))))
                .andExpect(jsonPath("$.messages[*].body").value(hasItem("Assalomu alaykum, tekshiryapmiz")));
        // platforma xodimi logini kompaniyaga berilmaydi
        mvc.perform(get("/api/support/tickets/" + id).cookie(ca)).andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].authorName").value(not(hasItem("sa-sp-sotuv"))));
        mvc.perform(get("/api/platform/support/tickets/" + id).cookie(sup)).andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].kind").value(hasItem("NOTE")));
        // bloklangan/nomaʼlum masʼul — 400
        mvc.perform(put("/api/platform/support/tickets/" + id + "/assignee").with(csrf()).cookie(sup).contentType(MediaType.APPLICATION_JSON)
                .content("{\"assigneeId\":-5,\"version\":" + version(sup, id) + "}")).andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.platform_audit WHERE action = 'platform.supportAssign' AND details->>'ticket' = :t")
                .param("t", String.valueOf(id)).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void statusFlow() throws Exception {
        Tenant a = company(true);
        Cookie ca = director(a);
        Cookie sup = staff("sa-sp-yordam", "SUPPORT");
        long id = companyCreate(ca, "Hisobot ikki marta", "Kunlik savdo ikki marta hisoblanmoqda");
        assertThat(ticketStatus(id)).isEqualTo("NEW");

        reply(sup, id, "Qaysi sana?", false, "WAITING").andExpect(status().isOk());
        assertThat(ticketStatus(id)).isEqualTo("WAITING");
        assertThat(jdbc.sql("SELECT first_response_at IS NOT NULL FROM platform.support_ticket WHERE id = :t").param("t", id)
                .query(Boolean.class).single()).isTrue();
        mvc.perform(get("/api/platform/support/tickets/" + id).cookie(sup)).andExpect(jsonPath("$.ticket.sla").value("MET"));

        customer(ca, id, "24.12 sanasi").andExpect(status().isOk());
        assertThat(ticketStatus(id)).isEqualTo("IN_PROGRESS");

        // ochiqdan toʻgʻridan-toʻgʻri yopib boʻlmaydi; eski versiya — 409
        long v = version(sup, id);
        setStatus(sup, id, "CLOSED", v).andExpect(status().isConflict());
        setStatus(sup, id, "RESOLVED", v - 1).andExpect(status().isConflict());
        setStatus(sup, id, "RESOLVED", v).andExpect(status().isOk());
        assertThat(ticketStatus(id)).isEqualTo("RESOLVED");

        customer(ca, id, "Yana farq bor").andExpect(status().isOk());
        assertThat(ticketStatus(id)).isEqualTo("IN_PROGRESS");
        assertThat(events(id)).contains("REOPENED");

        reply(sup, id, "Tuzatildi", false, "RESOLVED").andExpect(status().isOk());
        setStatus(sup, id, "CLOSED", version(sup, id)).andExpect(status().isOk());
        assertThat(ticketStatus(id)).isEqualTo("CLOSED");
        customer(ca, id, "Rahmat").andExpect(status().isConflict());
        reply(sup, id, "Yopilgan", false, null).andExpect(status().isConflict());
        setStatus(sup, id, "IN_PROGRESS", version(sup, id)).andExpect(status().isConflict());

        // xabarlar faqat qoʻshiladi
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM platform.support_message WHERE ticket_id = :t")
                .param("t", id).update()).isInstanceOf(RuntimeException.class);
    }

    @Test
    void createByStaffAndSla() throws Exception {
        Tenant a = company(true);
        Cookie owner = staff("sa-sp-yordam", "SUPPORT");
        Cookie sales = staff("sa-sp-sotuv", "SALES");
        String body = "{\"companyId\":" + a.companyId() + ",\"channel\":\"PHONE\",\"requesterName\":\"Aziz Saidov\","
                + "\"requesterContact\":\"+998 90 318 44 27\",\"subject\":\"Kassa cheki chiqmayapti\",\"body\":\"Printer\",\"priority\":\"HIGH\"";
        // masʼul bilan yaratish — faqat support.assign
        mvc.perform(post("/api/platform/support/tickets").with(csrf()).cookie(sales).contentType(MediaType.APPLICATION_JSON)
                .content(body + ",\"assigneeId\":" + account("sa-sp-yordam") + "}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/support/tickets").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("PHONE", "ERP") + "}")).andExpect(status().isBadRequest());
        MvcResult r = mvc.perform(post("/api/platform/support/tickets").with(csrf()).cookie(sales).contentType(MediaType.APPLICATION_JSON)
                .content(body + "}")).andExpect(status().isOk()).andReturn();
        long id = ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();

        record Times(Instant created, Instant due) {}
        Times t = jdbc.sql("SELECT created_at, first_response_due_at FROM platform.support_ticket WHERE id = :t").param("t", id)
                .query((rs, n) -> new Times(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2).toInstant())).single();
        assertThat(Duration.between(t.created(), t.due())).isEqualTo(Duration.ofHours(1));
        mvc.perform(get("/api/platform/support/tickets/" + id).cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.sla").value("OK"))
                .andExpect(jsonPath("$.ticket.channel").value("PHONE"))
                .andExpect(jsonPath("$.requesterContact").value("+998 90 318 44 27"));

        // ustuvorlik Past — muddat ish vaqti boʻyicha qayta hisoblanadi
        mvc.perform(put("/api/platform/support/tickets/" + id + "/priority").with(csrf()).cookie(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"priority\":\"LOW\",\"version\":" + version(owner, id) + "}")).andExpect(status().isOk());
        Instant low = jdbc.sql("SELECT first_response_due_at FROM platform.support_ticket WHERE id = :t").param("t", id)
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(low).isEqualTo(SupportRules.firstResponseDue(t.created(), SupportRules.Priority.LOW));

        // muddat oʻtdi — bitta SLA hodisasi (ikkinchi aylanishda takrorlanmaydi)
        support.sweep(low.plus(Duration.ofMinutes(1)));
        support.sweep(low.plus(Duration.ofMinutes(2)));
        assertThat(events(id).stream().filter("SLA_BREACHED"::equals).count()).isEqualTo(1);
        assertThat(SupportRules.sla(SupportRules.Status.NEW, low, null, low.plusSeconds(60))).isEqualTo(SupportRules.Sla.OVERDUE);
        assertThat(SupportRules.sla(SupportRules.Status.NEW, low, null, low.minusSeconds(600))).isEqualTo(SupportRules.Sla.SOON);
    }

    @Test
    void companyRateLimits() throws Exception {
        Tenant a = company(true);
        Cookie ca = director(a);
        // daqiqalik chegara: koʻpi bilan 2 oyna (daqiqa almashishi) ichida 429 keladi
        int created = untilLimited(() -> mvc.perform(post("/api/support/tickets").with(csrf()).cookie(ca)
                .contentType(MediaType.APPLICATION_JSON).content("{\"subject\":\"Savol\",\"body\":\"Matn\"}")).andReturn(),
                CompanySupportController.CREATE_PER_MINUTE);
        assertThat(created).isBetween(CompanySupportController.CREATE_PER_MINUTE, 2 * CompanySupportController.CREATE_PER_MINUTE);
        long id = jdbc.sql("SELECT min(id) FROM platform.support_ticket WHERE company_id = :c").param("c", a.companyId())
                .query(Long.class).single();
        untilLimited(() -> customer(ca, id, "Xabar").andReturn(), CompanySupportController.MESSAGE_PER_MINUTE);
        // kunlik chegara (kompaniya boʻyicha): boshqa xodim ham yarata olmaydi
        jdbc.sql("""
                INSERT INTO platform.support_ticket (company_id, channel, subject, priority, requester_employee_id, requester_name,
                                                     first_response_due_at)
                SELECT :c, 'ERP', 'Toʻldirish', 'LOW', 1, 'X', now() + interval '1 hour' FROM generate_series(1, :n)""")
                .param("c", a.companyId()).param("n", PlatformSupport.COMPANY_TICKETS_PER_DAY).update();
        Cookie other = director(a);
        mvc.perform(post("/api/support/tickets").with(csrf()).cookie(other).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"Kunlik\",\"body\":\"Matn\"}")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("support.tooMany"));
        assertThat(PlatformSupport.telegramSnippet("a".repeat(1500))).hasSize(PlatformSupport.TELEGRAM_SNIPPET);
        assertThat(PlatformSupport.telegramSnippet("qisqa")).isEqualTo("qisqa");
    }

    /** Daqiqalik chegara kompaniya boʻyicha: ikki kompaniyada bir xil xodim id — biri chegaraga yetsa, ikkinchisi yarata oladi. */
    @Test
    void rateLimitSameEmployeeIdOtherCompany() throws Exception {
        Tenant a = company(true);
        Tenant b = company(true);
        long employeeId = 7_700_000 + ThreadLocalRandom.current().nextInt(99_999);
        Cookie ca = director(a, employeeId);
        Cookie cb = director(b, employeeId);
        untilLimited(() -> mvc.perform(post("/api/support/tickets").with(csrf()).cookie(ca)
                .contentType(MediaType.APPLICATION_JSON).content("{\"subject\":\"Savol\",\"body\":\"Matn\"}")).andReturn(),
                CompanySupportController.CREATE_PER_MINUTE);
        mvc.perform(post("/api/support/tickets").with(csrf()).cookie(cb).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"Boshqa kompaniya\",\"body\":\"Matn\"}")).andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.support_ticket WHERE company_id = :c AND requester_employee_id = :e")
                .param("c", b.companyId()).param("e", employeeId).query(Long.class).single()).isEqualTo(1);
    }

    interface Call {
        MvcResult run() throws Exception;
    }

    /** 429 gacha yuboradi (koʻpi bilan 2 daqiqalik oyna); muvaffaqiyatli soʻrovlar soni qaytadi. */
    private static int untilLimited(Call call, int perMinute) throws Exception {
        int ok = 0;
        for (int i = 0; i <= 2 * perMinute; i++) {
            int st = call.run().getResponse().getStatus();
            if (st == 429) {
                assertThat(ok).isGreaterThanOrEqualTo(perMinute);
                return ok;
            }
            assertThat(st).isEqualTo(200);
            ok++;
        }
        throw new AssertionError("429 kelmadi");
    }

    /** Egasi qarori 27.12.2026: murojaatni faqat yozgan xodim, Direktor va Bosh administrator koʻradi va yozadi. */
    @Test
    void visibleOnlyToRequesterDirectorAndAdmin() throws Exception {
        Tenant a = company(true);
        Tenant b = company(true);
        Cookie op1 = employee(a, "OPERATOR");
        Cookie op2 = employee(a, "OPERATOR");
        Cookie dir = director(a);
        Cookie adm = employee(a, "ADMIN");
        Cookie otherDir = director(b);

        long own = companyCreate(op1, "Hisobot ochilmayapti", "Kunlik sotuv hisoboti xato beradi");
        long byDir = companyCreate(dir, "Tarif savoli", "Keyingi oy tarifi");

        // boshqa oddiy xodim: roʻyxatda yoʻq, id bilan ocholmaydi, yoza olmaydi
        mvc.perform(get("/api/support/tickets").cookie(op2)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) own)))).andExpect(jsonPath("$[*].id").value(not(hasItem((int) byDir))));
        mvc.perform(get("/api/support/tickets/" + own).cookie(op2)).andExpect(status().isNotFound());
        customer(op2, own, "begona xodim").andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM platform.support_message WHERE ticket_id = :t AND body = 'begona xodim'").param("t", own)
                .query(Long.class).single()).isZero();

        // yozgan xodim — faqat oʻziniki
        mvc.perform(get("/api/support/tickets").cookie(op1)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(hasItem((int) own))).andExpect(jsonPath("$[*].id").value(not(hasItem((int) byDir))));
        mvc.perform(get("/api/support/tickets/" + byDir).cookie(op1)).andExpect(status().isNotFound());
        customer(op1, own, "Qoʻshimcha maʼlumot").andExpect(status().isOk());

        // Direktor va Bosh administrator — hammasi
        for (Cookie top : List.of(dir, adm)) {
            mvc.perform(get("/api/support/tickets").cookie(top)).andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].id").value(hasItem((int) own))).andExpect(jsonPath("$[*].id").value(hasItem((int) byDir)));
            mvc.perform(get("/api/support/tickets/" + own).cookie(top)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.messages[*].body").value(hasItem("Qoʻshimcha maʼlumot")));
        }
        customer(adm, own, "Admin ham koʻrdi").andExpect(status().isOk());

        // boshqa kompaniya direktori — koʻrmaydi
        mvc.perform(get("/api/support/tickets").cookie(otherDir)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(not(hasItem((int) own))));
        mvc.perform(get("/api/support/tickets/" + own).cookie(otherDir)).andExpect(status().isNotFound());
    }

    @Test
    void waitingReminderThenAutoResolve() throws Exception {
        Tenant a = company(true);
        Cookie ca = director(a);
        Cookie sup = staff("sa-sp-yordam", "SUPPORT");
        long id = companyCreate(ca, "Toʻlov oʻtmadi", "Payme rad etdi");
        reply(sup, id, "Boshqa karta bilan urinib koʻring", false, "WAITING").andExpect(status().isOk());
        Instant since = jdbc.sql("SELECT waiting_since FROM platform.support_ticket WHERE id = :t").param("t", id)
                .query(java.sql.Timestamp.class).single().toInstant();

        support.sweep(since.plus(Duration.ofDays(2)));
        assertThat(events(id)).doesNotContain("WAITING_REMINDED");
        support.sweep(since.plus(Duration.ofDays(3)).plusSeconds(60));
        support.sweep(since.plus(Duration.ofDays(4)));
        assertThat(events(id).stream().filter("WAITING_REMINDED"::equals).count()).isEqualTo(1);
        assertThat(ticketStatus(id)).isEqualTo("WAITING");
        support.sweep(since.plus(Duration.ofDays(7)).plusSeconds(60));
        assertThat(ticketStatus(id)).isEqualTo("RESOLVED");
        assertThat(events(id)).contains("AUTO_RESOLVED");
        // kompaniya koʻradi
        mvc.perform(get("/api/support/tickets/" + id).cookie(ca)).andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.messages[*].event").value(hasItem("AUTO_RESOLVED")));
    }

    // ===== yordamchi =====

    private long companyCreate(Cookie c, String subject, String body) throws Exception {
        MvcResult r = mvc.perform(post("/api/support/tickets").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\":\"" + subject + "\",\"body\":\"" + body + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private ResultActions reply(Cookie c, long id, String body, boolean note, String next) throws Exception {
        return mvc.perform(post("/api/platform/support/tickets/" + id + "/messages").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"" + body + "\",\"note\":" + note + (next == null ? "" : ",\"next\":\"" + next + "\"") + "}"));
    }

    private ResultActions customer(Cookie c, long id, String body) throws Exception {
        return mvc.perform(post("/api/support/tickets/" + id + "/messages").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"body\":\"" + body + "\"}"));
    }

    private ResultActions setStatus(Cookie c, long id, String to, long version) throws Exception {
        return mvc.perform(put("/api/platform/support/tickets/" + id + "/status").with(csrf()).cookie(c).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"" + to + "\",\"version\":" + version + "}"));
    }

    private long version(Cookie c, long id) throws Exception {
        MvcResult r = mvc.perform(get("/api/platform/support/tickets/" + id).cookie(c)).andExpect(status().isOk()).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.version")).longValue();
    }

    private String ticketStatus(long id) {
        return jdbc.sql("SELECT status FROM platform.support_ticket WHERE id = :t").param("t", id).query(String.class).single();
    }

    private List<String> events(long id) {
        return jdbc.sql("SELECT event FROM platform.support_message WHERE ticket_id = :t AND kind = 'SYSTEM' ORDER BY id").param("t", id)
                .query(String.class).list();
    }

    private long account(String login) {
        return jdbc.sql("SELECT id FROM platform.account WHERE login = :l").param("l", login).query(Long.class).single();
    }

    /** Alohida kompaniya (sxema, migratsiyalar); {@code features} — «Yangi imkoniyatlar» yoqilgan. */
    private Tenant company(boolean features) {
        long id = 9_400_000 + ThreadLocalRandom.current().nextInt(99_999);
        Tenant t = new Tenant(id, Tenant.schemaFor(id));
        jdbc.sql("INSERT INTO platform.company (id, name, schema_name, status) VALUES (:i, :n, :s, 'ACTIVE')")
                .param("i", id).param("n", "Murojaat " + id).param("s", t.schema()).update();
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
